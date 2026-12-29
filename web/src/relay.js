// One access unit per message. Integers are big-endian, timestamps in microseconds.
export function unpack(buffer) {
  if (buffer.byteLength <= 18) throw Error('empty frame')
  const h = new DataView(buffer)
  return { jpeg: h.getUint8(0) === 2, key: !!h.getUint8(1), seq: h.getUint32(2),
    timestamp: h.getUint32(6) * 4294967296 + h.getUint32(10), width: h.getUint16(14), height: h.getUint16(16),
    data: new Uint8Array(buffer, 18) }
}

const avcConfig = {codec:'avc1.42E028', optimizeForLatency:true}

export function frameAssembler() {
  let frame, sequence, offset = 0
  return buffer => {
    if (!(buffer instanceof ArrayBuffer) || buffer.byteLength <= 12 || buffer.byteLength > 16384) throw Error('invalid fragment')
    const header = new DataView(buffer)
    const id = header.getUint32(0), length = header.getUint32(4), position = header.getUint32(8)
    const payload = new Uint8Array(buffer, 12)
    if (length <= 18 || length > 2 * 1024 * 1024 || position + payload.length > length) throw Error('invalid frame size')
    if (position === 0) {
      frame = new Uint8Array(length)
      sequence = id
      offset = 0
    }
    if (!frame || id !== sequence || length !== frame.length || position !== offset) throw Error('fragment gap')
    frame.set(payload, offset)
    offset += payload.length
    if (offset !== length) return
    const complete = frame.buffer
    frame = undefined
    return complete
  }
}

async function supportsH264Relay() {
  // iOS can report AVC support and complete drawImage while the canvas
  // still shows the first frame. iPadOS desktop mode reports MacIntel.
  const { userAgent, platform, maxTouchPoints } = navigator
  const touchMac = maxTouchPoints > 1 && (platform === 'MacIntel' || userAgent.includes('Macintosh'))
  if (touchMac || /iPhone|iPad|iPod/i.test(userAgent)) return false
  try {
    const support = await VideoDecoder.isConfigSupported(avcConfig)
    return support.supported
  } catch { return false }
}

export function mediaReceiver(canvas, signal, rendered) {
  let socket, decoder, size, timer, retry, generation = 0
  let channel, channelMessage, channelClosed
  let pendingFrames = 0
  let jpegBusy = false, pendingJpeg, jpegOnly = false, jpegRetry = false
  const context = canvas.getContext('2d', { alpha: false })
  // Start with the first outstanding input. More packets must not postpone
  // recovery, and a fully rendered static screen can stay idle indefinitely.
  function waitForFrame() {
    timer ??= setTimeout(fallback, 3000)
  }
  function stopWaiting() {
    clearTimeout(timer)
    timer = undefined
  }
  function useJpeg() {
    stopWaiting()
    jpegOnly = true
    release()
  }
  function fallback() {
    if (jpegOnly) return
    useJpeg()
    signal({type: 'jpeg'})
  }
  function release() {
    if (decoder && decoder.state !== 'closed') decoder.close()
    decoder = null
    pendingFrames = 0
  }
  function paint(frame, width, height, mode, timestamp) {
    if (canvas.width !== width || canvas.height !== height) {
      canvas.width = width
      canvas.height = height
    }
    context.drawImage(frame, 0, 0, width, height)
    rendered(mode, { timestamp, width, height })
  }
  async function paintJpeg(frame, epoch) {
    // WebKit may expose createImageBitmap but reject JPEG blobs.
    const url = URL.createObjectURL(new Blob([frame.data], {type:'image/jpeg'}))
    try {
      const image = new Image()
      image.src = url
      await image.decode()
      if (epoch !== generation) return
      paint(image, frame.width, frame.height, 'JPEG', frame.timestamp)
      jpegRetry = false
    } finally { URL.revokeObjectURL(url) }
  }
  async function receive(buffer, epoch) {
    const f = unpack(buffer)
    if (f.jpeg) {
      // Android can also initiate the switch after an encoder failure.
      if (!jpegOnly) useJpeg()
      pendingJpeg = f
      if (jpegBusy) return
      jpegBusy = true
      try {
        while (pendingJpeg && epoch === generation) {
          const latest = pendingJpeg
          pendingJpeg = null
          try { await paintJpeg(latest, epoch) }
          catch {
            // A failed decode must not strand a newer frame on an idle screen.
            if (epoch === generation && !pendingJpeg && !jpegRetry) {
              jpegRetry = true
              signal({type:'keyframe'})
            }
          }
        }
      } finally { if (epoch === generation) jpegBusy = false }
      return
    }
    if (jpegOnly) return
    waitForFrame()
    if (size !== f.width + 'x' + f.height) release()
    if (!decoder) {
      if (!f.key) return
      size = f.width + 'x' + f.height
      const active = new VideoDecoder({
        output(frame) {
          try {
            if (decoder !== active) return
            paint(frame, frame.displayWidth, frame.displayHeight, 'H.264', frame.timestamp)
            pendingFrames--
            stopWaiting()
            if (pendingFrames > 0) waitForFrame()
          } catch { fallback() }
          finally { frame.close() }
        },
        error: () => { if (decoder === active) fallback() },
      })
      decoder = active
      decoder.configure(avcConfig)
    }
    if (decoder.decodeQueueSize > 3) {
      release()
      signal({type:'keyframe'})
      return
    }
    pendingFrames++
    decoder.decode(new EncodedVideoChunk({type:f.key?'key':'delta', timestamp:f.timestamp, data:f.data}))
  }
  function close() {
    generation++
    jpegBusy = jpegOnly = jpegRetry = false
    pendingJpeg = null
    stopWaiting()
    clearTimeout(retry)
    if (channel) {
      channel.removeEventListener('message', channelMessage)
      channel.removeEventListener('close', channelClosed)
      channel.removeEventListener('error', channelClosed)
      channel = undefined
    }
    if (socket) { socket.onclose = null; socket.close(); socket = null }
    release()
  }
  return { close, async open({url, ticket, channel: directChannel}) {
    close()
    const epoch = generation
    const h264 = await supportsH264Relay()
    if (epoch !== generation) return
    if (!h264) fallback()
    if (directChannel) {
      channel = directChannel
      const assemble = frameAssembler()
      channel.binaryType = 'arraybuffer'
      channelMessage = event => {
        if (epoch !== generation) return
        try {
          const packet = assemble(event.data)
          if (packet) receive(packet, epoch).catch(() => { if (epoch === generation) fallback() })
        } catch { signal({type:'keyframe'}) }
      }
      channelClosed = () => {
        if (epoch !== generation) return
        close()
        rendered(null)
        signal({type:'direct-video-failed'})
      }
      channel.addEventListener('message', channelMessage)
      channel.addEventListener('close', channelClosed)
      channel.addEventListener('error', channelClosed)
      if (channel.readyState !== 'open') channelClosed()
      return
    }
    socket = new WebSocket(url)
    socket.binaryType = 'arraybuffer'
    socket.onopen = () => {
      if (epoch !== generation) return
      socket.send(JSON.stringify({token:ticket}))
      if (!jpegOnly) waitForFrame()
    }
    socket.onmessage = event => {
      if (epoch === generation) receive(event.data, epoch).catch(() => { if (epoch === generation) fallback() })
    }
    socket.onclose = () => {
      if (epoch !== generation) return
      close()
      rendered(null)
      retry = setTimeout(() => signal({type:'relay'}), 1500)
    }
  }}
}
