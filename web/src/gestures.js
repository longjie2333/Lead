// The control surface covers the entire player. Only the object-contain image
// maps to the phone's coordinate space.
export function bindGestures(layer, getMedia, sendControl) {
  const activePointers = new Map()
  const gesturePointers = new Map()
  let lastWheel = -Infinity
  let longPressTimer
  let longPressPointerId
  let longPressSent = false

  const events = {
    contextmenu: preventNativeGesture,
    dragstart: preventNativeGesture,
    selectstart: preventNativeGesture,
    touchstart: preventNativeGesture,
    touchmove: preventNativeGesture,
    pointerdown: handlePointerDown,
    pointermove: handlePointerMove,
    pointerup: handlePointerUp,
    pointercancel: handlePointerCancel,
    wheel: handleWheel,
  }
  for (const [type, handler] of Object.entries(events)) {
    layer.addEventListener(type, handler, { passive: false })
  }

  function reset() {
    clearTimeout(longPressTimer)
    activePointers.clear()
    gesturePointers.clear()
    lastWheel = -Infinity
  }

  function preventNativeGesture(event) {
    event.preventDefault()
  }

  function handlePointerDown(event) {
    if (event.button !== undefined && event.button !== 0) return
    const point = videoPoint(event)
    if (!point) return
    event.preventDefault()
    layer.setPointerCapture(event.pointerId)
    const pointer = {
      mediaWidth: point.mediaWidth,
      mediaHeight: point.mediaHeight,
      mapping: point.mapping,
      x: point.x,
      y: point.y,
      startX: point.x,
      startY: point.y,
      time: performance.now(),
    }
    activePointers.set(event.pointerId, pointer)
    gesturePointers.set(event.pointerId, {...pointer})

    if (activePointers.size === 1) {
      longPressSent = false
      longPressPointerId = event.pointerId
      clearTimeout(longPressTimer)
      longPressTimer = setTimeout(() => {
        const current = activePointers.get(longPressPointerId)
        if (!current || activePointers.size !== 1) return
        const media = getMedia()
        if (!media || (media.videoWidth || media.width) !== current.mediaWidth || (media.videoHeight || media.height) !== current.mediaHeight) return reset()
        const point = videoPoint(event)
        if (!point || point.mapping !== current.mapping) return reset()
        longPressSent = true
        sendControl({action: 'longPress', x: current.x, y: current.y, durationMs: 650})
      }, 650)
    } else {
      clearTimeout(longPressTimer)
    }
  }

  function handlePointerMove(event) {
    if (event.button !== undefined && event.buttons && (event.buttons & 1) !== 1) return
    const pointer = activePointers.get(event.pointerId)
    if (!pointer) return
    const point = videoPoint(event)
    if (!point) return
    if (point.mapping !== pointer.mapping) return reset()
    event.preventDefault()
    if (Math.hypot(point.x-pointer.startX,point.y-pointer.startY) > 0.015) clearTimeout(longPressTimer)
    pointer.x = point.x
    pointer.y = point.y
  }

  function handlePointerUp(event) {
    if (event.button !== undefined && event.button !== 0) return
    const pointer = activePointers.get(event.pointerId)
    if (!pointer) return
    const point = videoPoint(event)
    if (!point || point.mapping !== pointer.mapping) return reset()
    event.preventDefault()
    pointer.x = point.x
    pointer.y = point.y
    activePointers.delete(event.pointerId)
    clearTimeout(longPressTimer)

    const record = gesturePointers.get(event.pointerId)
    if (record) {
      record.endX = pointer.x
      record.endY = pointer.y
      record.durationMs = performance.now() - record.time
    }

    if (activePointers.size === 0) finishGesture()
  }

  function handlePointerCancel(event) {
    activePointers.delete(event.pointerId)
    clearTimeout(longPressTimer)
    if (activePointers.size === 0) gesturePointers.clear()
  }

  function handleWheel(event) {
    const point = videoPoint(event)
    if (!point) return
    event.preventDefault()
    const now = performance.now()
    if (!event.deltaY || now - lastWheel < 180) return
    lastWheel = now
    const delta = Math.sign(event.deltaY) * 0.18
    sendControl({
      action: 'swipe',
      startX: point.x,
      startY: clamp(point.y + delta),
      endX: point.x,
      endY: clamp(point.y - delta),
      durationMs: 160,
    })
  }

  function finishGesture() {
    const pointers = Array.from(gesturePointers.values())
    gesturePointers.clear()
    if (pointers.length === 0 || longPressSent) return

    if (pointers.length > 1) {
      const longestDuration = Math.max(...pointers.map((pointer) => pointer.durationMs || 80))
      const durationMs = Math.round(Math.max(80, Math.min(900, longestDuration)))
      sendControl({
        action: 'multiSwipe',
        durationMs,
        pointers: pointers.map((pointer) => ({
          startX: pointer.startX,
          startY: pointer.startY,
          endX: pointer.endX ?? pointer.x,
          endY: pointer.endY ?? pointer.y,
        })),
      })
      return
    }

    const pointer = pointers[0]
    const endX = pointer.endX ?? pointer.x
    const endY = pointer.endY ?? pointer.y
    const dx = endX - pointer.startX
    const dy = endY - pointer.startY
    const distance = Math.hypot(dx, dy)
    const durationMs = Math.round(Math.max(60, Math.min(900, pointer.durationMs || 80)))
    if (distance < 0.015 && durationMs < 550) {
      sendControl({action: 'tap', x: endX, y: endY, durationMs: 70})
      return
    }
    sendControl({
      action: 'swipe',
      startX: pointer.startX,
      startY: pointer.startY,
      endX,
      endY,
      durationMs,
    })
  }

  function videoPoint(event) {
    const video = getMedia()
    if (!video) return null
    const rect = video.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return null

    let content = rect
    if ((video.videoWidth || video.width) > 0 && (video.videoHeight || video.height) > 0) {
      const videoRatio = (video.videoWidth || video.width) / (video.videoHeight || video.height)
      const boxRatio = rect.width / rect.height
      let width = rect.width
      let height = rect.height
      let left = rect.left
      let top = rect.top
      if (boxRatio > videoRatio) {
        width = rect.height * videoRatio
        left = rect.left + (rect.width - width) / 2
      } else {
        height = rect.width / videoRatio
        top = rect.top + (rect.height - height) / 2
      }
      content = {left, top, width, height}
    }

    const x = (event.clientX - content.left) / content.width
    const y = (event.clientY - content.top) / content.height
    if (x < 0 || x > 1 || y < 0 || y > 1) return null
    const mediaWidth = video.videoWidth || video.width
    const mediaHeight = video.videoHeight || video.height
    const mapping = [mediaWidth, mediaHeight, content.left, content.top, content.width, content.height].join('/')
    return {x: clamp(x), y: clamp(y), mediaWidth, mediaHeight, mapping}
  }

  return {
    reset,
    dispose() {
      reset()
      for (const [type, handler] of Object.entries(events)) {
        layer.removeEventListener(type, handler)
      }
    },
  }
}

function clamp(value) {
  return Math.max(0, Math.min(1, value))
}
