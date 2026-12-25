// One access unit per message. Integers are big-endian, timestamps in microseconds.
export function unpack(buffer) {
  if (buffer.byteLength <= 18) throw Error('empty frame')
  const h = new DataView(buffer)
  return { jpeg: h.getUint8(0) === 2, key: !!h.getUint8(1), seq: h.getUint32(2),
    timestamp: h.getUint32(6) * 4294967296 + h.getUint32(10), width: h.getUint16(14), height: h.getUint16(16),
    data: new Uint8Array(buffer, 18) }
}

async function bitmap(blob) {
  if (window.createImageBitmap) return createImageBitmap(blob)
  const url = URL.createObjectURL(blob)
  try {
    const img = new Image()
    img.src = url
    await img.decode()
    return img
  } finally { URL.revokeObjectURL(url) }
}

export function mediaReceiver(canvas, signal, rendered) {
  let socket, decoder, size, timer, retry, jpegBusy = false, pendingJpeg, jpegOnly = false, generation = 0
  const context = canvas.getContext('2d', { alpha: false })
  function fallback() {
    if (jpegOnly) return
    jpegOnly = true
    release()
    signal({type: 'jpeg'})
  }
  function release() {
    if (decoder && decoder.state !== 'closed') decoder.close()
    decoder = null
  }
  function paint(frame, width, height, mode) {
    if (canvas.width !== width || canvas.height !== height) {
      canvas.width = width
      canvas.height = height
    }
    context.drawImage(frame, 0, 0, width, height)
    clearTimeout(timer)
    rendered(mode)
  }
  async function receive(buffer, epoch) {
    const f = unpack(buffer)
    if (f.jpeg) {
      pendingJpeg = f
      if (jpegBusy) return
      jpegBusy = true
      try {
        while (pendingJpeg && epoch === generation) {
          const latest = pendingJpeg
          pendingJpeg = null
          const img = await bitmap(new Blob([latest.data], {type:'image/jpeg'}))
          try { if (epoch === generation) paint(img, latest.width, latest.height, 'JPEG') }
          finally { img.close?.() }
        }
      } finally { if (epoch === generation) jpegBusy = false }
      return
    }
    if (jpegOnly) return
    if (size !== f.width + 'x' + f.height) release()
    if (!decoder) {
      if (!f.key) return
      size = f.width + 'x' + f.height
      decoder = new VideoDecoder({
        output(frame) {
          try { if (epoch === generation && !jpegOnly) paint(frame, frame.displayWidth, frame.displayHeight, 'H.264') }
          finally { frame.close() }
        }, error: () => { if (epoch === generation) fallback() },
      })
      decoder.configure({codec:'avc1.42E028', optimizeForLatency:true})
    }
    if (decoder.decodeQueueSize > 3) {
      release()
      signal({type:'keyframe'})
      return
    }
    decoder.decode(new EncodedVideoChunk({type:f.key?'key':'delta', timestamp:f.timestamp, data:f.data}))
  }
  function close() {
    generation++
    jpegBusy = jpegOnly = false
    pendingJpeg = null
    clearTimeout(timer)
    clearTimeout(retry)
    if (socket) { socket.onclose = null; socket.close(); socket = null }
    release()
  }
  return { close, async open({url, ticket}) {
    close()
    const epoch = generation
    try {
      const support = await VideoDecoder.isConfigSupported({codec:'avc1.42E028', optimizeForLatency:true})
      if (!support.supported && epoch === generation) fallback()
    } catch { if (epoch === generation) fallback() }
    if (epoch !== generation) return
    socket = new WebSocket(url)
    socket.binaryType = 'arraybuffer'
    socket.onopen = () => {
      if (epoch !== generation) return
      socket.send(JSON.stringify({token:ticket}))
      timer = setTimeout(fallback, 3000)
    }
    socket.onmessage = event => {
      if (epoch === generation) receive(event.data, epoch).catch(() => { if (epoch === generation) fallback() })
    }
    socket.onclose = () => {
      if (epoch !== generation) return
      clearTimeout(timer)
      release()
      rendered(null)
      retry = setTimeout(() => signal({type:'relay'}), 1500)
    }
  }}
}
