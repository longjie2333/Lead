import { bindGestures } from './gestures.js'
import { mediaReceiver } from './relay.js'

export const qualityOptions = { speed: '流畅', balanced: '均衡', quality: '高清' }

export const initialView = {
  visible: false,
  relay: false,
  directCanvas: false,
  ended: false,
  reconnecting: false,
  status: '正在连接',
  latency: '--',
  routeMode: '--',
  routeDetail: '--',
  controlStatus: '--',
  controlEnabled: false,
  controlPending: false,
  qualityMode: 'balanced',
  controlChannelLabel: 'WebSocket',
}

export function startSession(token, { video, canvas, layer }, onChange) {
  let view = initialView
  let receiver, deadline, disconnected, pingTimer
  let iceDeadline, directAllowed = false
  let localMapped = false, remoteMapped = false
  const resumeKey = 'lead-resume:' + token
  let resume = ''
  let approved = false
  let reconnectUntil = 0
  let reconnectTimer, expiryTimer, responseTimer
  let retryDelay = 1000
  const reconnectWindow = 15 * 60 * 1000
  let candidates = []
  let socket
  let peerConnection
  let controlChannel
  let videoChannel, directReceiver, timestampedRequested = false, directFramesStarted = false, directFrameDeadline
  let missingCaptureSince
  let controlSequence = 0
  let controlEpoch = ''
  let pendingControl = 0
  const controlResults = new Map()
  let controlContext
  let frameEvidence
  let geometryId = ''
  let geometrySinceUs = Infinity
  let geometryReceivedAt = Infinity
  let streamWidth = 0, streamHeight = 0
  let videoFrameCallback
  const freshnessTimer = setInterval(checkFreshness, 100)
  const contextTimer = setInterval(requestControlContext, 250)
  let preferSocketUntil = 0
  let iceServers = []
  let relayProvider = 'GOST'
  let statsTimer
  const gestures = bindGestures(layer, () => {
    if (!view.visible || !view.controlEnabled || !freshFrame()) return null
    return view.relay || view.directCanvas ? canvas : video
  }, sendControl)

  // Transport callbacks need the latest permissions synchronously. Publish a
  // snapshot only when the UI changes, even when the relay paints every frame.
  function update(patch) {
    if (!Object.keys(patch).some(key => view[key] !== patch[key])) return
    view = { ...view, ...patch }
    onChange(view)
  }

  function saveResume() {
    try {
      if (approved && resume) {
        const until = reconnectUntil || Date.now() + reconnectWindow
        sessionStorage.setItem(resumeKey, JSON.stringify({resume, until}))
      } else {
        sessionStorage.removeItem(resumeKey)
      }
    } catch {
      // In restricted browsers the current page can still reconnect in memory.
    }
  }

  function restoreOnReload() {
    // A newly opened tab can inherit a copy of its opener's sessionStorage.
    const reload = performance.getEntriesByType('navigation')[0]?.type === 'reload'
    if (reload) {
      try {
        const saved = JSON.parse(sessionStorage.getItem(resumeKey))
        if (typeof saved?.resume === 'string' && saved.resume && Number.isFinite(saved.until) && saved.until > Date.now()) {
          resume = saved.resume
          approved = true
          startReconnectWindow(saved.until)
          return
        }
      } catch {}
    }
    saveResume()
  }

  function leavePage() {
    // Start the grace period at disconnect even after a long-running stream.
    if (approved && !reconnectUntil) saveResume()
    socket?.close()
  }

  function startReconnectWindow(until = Date.now() + reconnectWindow) {
    if (reconnectUntil) return
    reconnectUntil = until
    saveResume()
    expiryTimer = setTimeout(() => {
      shutdown('重连超时，协助已结束')
    }, until - Date.now())
  }

  function shutdown(status) {
    update({ status, ended: true, reconnecting: false })
    approved = false
    resume = ''
    saveResume()
    clearTimeout(expiryTimer)
    clearTimeout(reconnectTimer)
    closeTransport()
  }

  function closeTransport() {
    invalidateFrame()
    controlContext = undefined
    pendingControl = 0
    controlSequence = 0
    controlEpoch = ''
    preferSocketUntil = 0
    clearTimeout(responseTimer)
    clearTimeout(deadline)
    clearTimeout(iceDeadline)
    directAllowed = false
    clearInterval(pingTimer)
    receiver?.close()
    cleanupPeer()
    const previous = socket
    socket = undefined
    previous?.close()
    candidates = []
    clearControlResults()
    update({
      relay: false,
      directCanvas: false,
      visible: false,
      routeMode: '--',
      routeDetail: '--',
      latency: '--',
      controlStatus: '--',
      controlEnabled: false,
      controlPending: false,
    })
    canvas.getContext('2d')?.clearRect(0, 0, canvas.width, canvas.height)
  }

  function cleanupPeer() {
    clearTimeout(directFrameDeadline)
    timestampedRequested = false
    directFramesStarted = false
    missingCaptureSince = undefined
    videoChannel = undefined
    directReceiver?.close()
    if (videoFrameCallback !== undefined) video.cancelVideoFrameCallback?.(videoFrameCallback)
    videoFrameCallback = undefined
    clearTimeout(disconnected)
    disconnected = null
    clearInterval(statsTimer)
    gestures.reset()
    controlChannel = undefined
    update({ controlChannelLabel: 'WebSocket' })
    if (peerConnection) {
      peerConnection.close()
      peerConnection = undefined
    }
    video.srcObject = null
  }

  function signal(data) {
    if (socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify(data))
  }

  function retryOnline() {
    if (!view.ended && reconnectTimer) {
      clearTimeout(reconnectTimer)
      connectSignaling()
    }
  }

  function lostConnection(code) {
    if (view.ended) return
    if (!resume || code === 4000 || code === 4003) {
      if (code === 4003) return shutdown('对方已拒绝')
      if (code === 4000) return shutdown('协助已结束')
      return shutdown('协助已断开')
    }
    closeTransport()
    update({ status: '连接中断，正在重连', reconnecting: true })
    startReconnectWindow()
    reconnectTimer = setTimeout(connectSignaling, retryDelay)
    retryDelay = Math.min(retryDelay * 2, 10000)
  }

  function connectSignaling() {
    reconnectTimer = undefined
    const ws = socket = new WebSocket('wss://' + location.host + '/ws')
    receiver = mediaReceiver(canvas, data => {
      if (ws === socket) signal(data)
    }, (mode, frame) => {
      if (ws !== socket || !view.relay) return
      if (mode) frameEvidence = { mode: 'relay', timestamp: frame.timestamp, width: frame.width, height: frame.height, paintedAt: performance.now() }
      else invalidateFrame()
      update({
        visible: !!mode,
        routeMode: mode ? relayProvider + ' WSS · ' + mode : '中继重连中',
        status: mode ? '正在协助' : '正在恢复画面',
        reconnecting: false,
      })
    })
    directReceiver = mediaReceiver(canvas, data => {
      if (ws !== socket) return
      if (data.type === 'direct-video-failed') finishOnRelay('直连视频通道中断')
      else signal(data)
    }, (mode, frame) => {
      if (ws !== socket || !timestampedRequested || !peerConnection) return
      if (!mode) return invalidateFrame()
      if (!view.directCanvas) {
        invalidateFrame()
        clearTimeout(deadline)
        clearTimeout(iceDeadline)
        clearTimeout(directFrameDeadline)
        receiver.close()
        update({ relay: false, directCanvas: true, routeMode: 'WebRTC 直连', routeDetail: '--' })
        signal({type:'direct', frames:true})
        renderControlChannel()
        updateStats()
      }
      frameEvidence = { mode: 'direct-frames', timestamp: frame.timestamp, width: frame.width, height: frame.height, paintedAt: performance.now() }
      update({ visible: true, status: '正在协助', reconnecting: false })
    })
    if (resume) responseTimer = setTimeout(lostConnection, 15000)
    ws.onopen = () => {
      if (ws === socket) signal(resume ? {token, resume} : {token})
    }
    let queue = Promise.resolve()
    ws.onmessage = event => {
      if (ws !== socket) return
      clearTimeout(responseTimer)
      responseTimer = setTimeout(lostConnection, 35000)
      queue = queue.then(() => {
        if (ws === socket) return handleSignal(JSON.parse(event.data))
      }).catch(error => { if (ws === socket) console.warn('信令处理失败', error.name) })
    }
    ws.onclose = event => {
      if (ws === socket) lostConnection(event.code)
    }
  }

  function startRelay() {
    if (view.relay || view.ended) return
    clearTimeout(deadline)
    gestures.reset()
    update({ visible: false, relay: true, directCanvas: false, status: '正在切换中继' })
    if (directAllowed) update({ routeDetail: '协商中' })
    signal({type:'relay'})
  }

  function finishOnRelay(reason) {
    if (!directAllowed || view.ended) return
    directAllowed = false
    clearTimeout(iceDeadline)
    cleanupPeer()
    candidates = []
    update({ routeDetail: reason })
    signal({type:'relay-only'})
    startRelay()
  }

  function iceTimeout() {
    if (!peerConnection) return finishOnRelay('未收到 offer')
    if (peerConnection.connectionState === 'connected') return finishOnRelay('已连接，无首帧')
    finishOnRelay(iceFailure('ICE 超时'))
  }

  function iceFailure(reason) {
    const missing = [!localMapped && '浏览器', !remoteMapped && '手机'].filter(Boolean)
    return missing.length ? missing.join('、') + '无 srflx' : reason
  }

  async function handleSignal(data) {
    if (data.type === 'control-context' && data.controlEpoch === controlEpoch) {
      controlContext = { id: data.contextId, phoneTimeMs: data.phoneTimeMs, receivedAt: performance.now() }
    }
    if (data.type === 'error') return shutdown(data.message)
    if (data.type === 'waiting') {
      resume = data.resume || ''
      clearTimeout(responseTimer)
      update({ status: '等待手机确认' })
    }
    if (data.type === 'config') {
      approved = true
      resume = data.resume || ''
      saveResume()
      retryDelay = 1000
      pingTimer = setInterval(() => signal({type:'ping', time:performance.now()}), 2000)
      iceServers = data.iceServers
      relayProvider = data.provider === 'cloudflare' ? 'Cloudflare' : 'GOST'
      update({ status: '正在连接' })
      directAllowed = true
      localMapped = remoteMapped = false
      deadline = setTimeout(startRelay, 4000)
      iceDeadline = setTimeout(iceTimeout, 15000)
    }
    if (data.type === 'stream-info') {
      if (data.stateSynced === true) {
        reconnectUntil = 0
        clearTimeout(expiryTimer)
        expiryTimer = undefined
        saveResume()
      }
      if (geometryId !== data.geometryId || streamWidth !== data.width || streamHeight !== data.height) {
        invalidateFrame()
        geometryReceivedAt = performance.now()
      }
      geometryId = data.geometryId || ''
      geometrySinceUs = data.geometrySinceUs
      streamWidth = data.width
      streamHeight = data.height
      if (controlEpoch !== data.controlEpoch) resetControlSequence()
      controlEpoch = data.controlEpoch || ''
      if (data.qualityMode) setQualityMode(data.qualityMode, false)
      // Rotation and quality changes also send stream-info while the phone
      // is still displaying the permission prompt.
      if (data.controlEnabled || view.controlEnabled) updateControlPermission(data.controlEnabled)
      if (data.forceRelay) finishOnRelay('仅使用中继')
    }
    if (view.relay && data.type === 'relay-ready') {
      clearTimeout(deadline)
      receiver.open(data)
    }
    if (view.relay && data.type === 'relay-error') {
      update({ status: '正在恢复视频隧道', visible: false })
      receiver.close()
      clearTimeout(deadline)
      deadline = setTimeout(() => signal({type:'relay'}), 2000)
      return
    }
    if (view.relay && data.type === 'pong') update({ latency: Math.round(performance.now() - data.time) + ' ms' })
    if (directAllowed && data.type === 'offer' && !peerConnection) {
      remoteMapped ||= data.sdp.includes(' typ srflx')
      clearTimeout(iceDeadline)
      iceDeadline = setTimeout(iceTimeout, 15000)
      const current = socket
      try { await acceptOffer(data.sdp) }
      catch { if (current === socket) finishOnRelay('协商失败') }
    }
    if (directAllowed && data.type === 'candidate') {
      if (data.candidate?.includes(' typ srflx')) remoteMapped = true
      if (peerConnection?.remoteDescription) await addCandidate(peerConnection, data)
      else candidates.push(data)
    }
    if (!view.relay && data.type === 'route') renderRoute(data.localType,data.remoteType)
    if (data.type === 'control-permission-status') {
      if (controlEpoch !== data.controlEpoch) resetControlSequence()
      controlEpoch = data.controlEpoch || ''
      updateControlPermission(data.enabled)
      update({ controlStatus: data.message || (data.enabled ? '控制权限已开启' : '未授权') })
      return
    }

    if (data.type === 'control-ack') renderControlAck(data)
  }

  async function addCandidate(pc, candidate) {
    // One unusable address must not abort negotiation of the remaining pairs.
    try { await pc.addIceCandidate(candidate) }
    catch (error) { if (pc === peerConnection) console.warn('ICE 候选不可用', error.name) }
  }

  async function acceptOffer(sdp) {
    const pc = peerConnection = new RTCPeerConnection({iceServers})
    peerConnection.addEventListener('datachannel', (event) => {
      if (pc !== peerConnection) return
      if (event.channel.label === 'video') {
        videoChannel = event.channel
        videoChannel.addEventListener('open', () => {
          if (pc === peerConnection && timestampedRequested) startDirectFrames(pc)
        })
        if (videoChannel.readyState === 'open' && timestampedRequested) startDirectFrames(pc)
        return
      }
      if (event.channel.label !== 'control') return
      controlChannel = event.channel
      controlChannel.addEventListener('open', renderControlChannel)
      controlChannel.addEventListener('close', renderControlChannel)
      controlChannel.addEventListener('error', renderControlChannel)
      controlChannel.addEventListener('message', (message) => {
        if (pc === peerConnection) renderControlAck(JSON.parse(message.data))
      })
      renderControlChannel()
    })

    peerConnection.addEventListener('track', (event) => {
      if (pc !== peerConnection) return
      video.srcObject = event.streams[0] || new MediaStream([event.track])
      video.play().catch(() => { if (pc === peerConnection) finishOnRelay('播放失败') })
      watchVideoFrames(pc)
    })

    peerConnection.addEventListener('icecandidate', (event) => {
      if (pc !== peerConnection || !event.candidate || socket?.readyState !== WebSocket.OPEN) return
      if (event.candidate.type === 'srflx') localMapped = true
      socket.send(JSON.stringify({
        type: 'candidate',
        candidate: event.candidate.candidate,
        sdpMid: event.candidate.sdpMid,
        sdpMLineIndex: event.candidate.sdpMLineIndex,
      }))
    })

    const check = () => {
      if (pc !== peerConnection) return
      const state = pc.connectionState || pc.iceConnectionState
      if (state === 'failed') finishOnRelay(view.visible && !view.relay ? '连接中断' : iceFailure('ICE 失败'))
      if (state === 'disconnected' && !disconnected) disconnected = setTimeout(() => finishOnRelay('连接中断'), 3000)
      if (state === 'connected' || state === 'completed') { clearTimeout(disconnected); disconnected = null }
    }
    pc.onconnectionstatechange = pc.oniceconnectionstatechange = check
    await pc.setRemoteDescription({type:'offer', sdp})
    if (pc !== peerConnection) return
    for (const candidate of candidates.splice(0)) await addCandidate(pc, candidate)
    const answer = await pc.createAnswer()
    await pc.setLocalDescription(answer)
    if (pc !== peerConnection) return
    signal({type:'answer', sdp:answer.sdp})
    statsTimer = setInterval(updateStats, 1000)
  }

  function firstFrame() {
    if (timestampedRequested) return
    if (!peerConnection || view.ended || !video.videoWidth || video.readyState < 2) return
    clearTimeout(deadline)
    clearTimeout(iceDeadline)
    if (view.relay) {
      gestures.reset()
      update({ relay: false, routeMode: 'WebRTC 直连', routeDetail: '--' })
      receiver.close()
      signal({type:'direct'})
      renderControlChannel()
      updateStats()
    }
    update({ visible: true, status: '正在协助', reconnecting: false })
  }

  function watchVideoFrames(pc) {
    if (!video.requestVideoFrameCallback) return requestDirectFrames(pc)
    videoFrameCallback = video.requestVideoFrameCallback((now, metadata) => {
      videoFrameCallback = undefined
      if (pc !== peerConnection || view.ended) return
      firstFrame()
      if (!Number.isFinite(metadata.captureTime)) {
        missingCaptureSince ??= performance.now()
        invalidateFrame()
        if (performance.now() - missingCaptureSince >= 2000) return requestDirectFrames(pc)
        watchVideoFrames(pc)
        return
      }
      missingCaptureSince = undefined
      if (metadata.captureTime >= geometryReceivedAt && matchesGeometry(metadata.width, metadata.height)) {
        frameEvidence = { mode: 'direct', capturedAt: metadata.captureTime, width: metadata.width, height: metadata.height, paintedAt: performance.now() }
      } else invalidateFrame()
      watchVideoFrames(pc)
    })
  }

  function requestDirectFrames(pc) {
    if (pc !== peerConnection || timestampedRequested) return
    timestampedRequested = true
    invalidateFrame()
    directFrameDeadline = setTimeout(() => {
      if (pc === peerConnection) finishOnRelay('直连视频通道无首帧')
    }, 15000)
    if (videoChannel?.readyState === 'open') startDirectFrames(pc)
  }

  async function startDirectFrames(pc) {
    if (directFramesStarted) return
    directFramesStarted = true
    await directReceiver.open({channel:videoChannel})
    if (pc === peerConnection && timestampedRequested) signal({type:'direct-frames'})
  }

  function freshFrame() {
    if (!frameEvidence || !geometryId || document.visibilityState === 'hidden') return false
    if (!matchesGeometry(frameEvidence.width, frameEvidence.height)) return false
    const now = performance.now()
    if (now - frameEvidence.paintedAt >= 2000) return false
    if (frameEvidence.mode === 'direct') {
      const age = now - frameEvidence.capturedAt
      return age >= 0 && age < 2000
    }
    if (!controlContext || !Number.isFinite(controlContext.phoneTimeMs)) return false
    if (frameEvidence.timestamp < geometrySinceUs) return false
    const age = now - controlContext.receivedAt + controlContext.phoneTimeMs - frameEvidence.timestamp / 1000
    return age < 2000
  }

  function matchesGeometry(width, height) {
    if (!(width > 0 && height > 0 && streamWidth > 0 && streamHeight > 0)) return false
    // Scaling can round each edge to an even pixel while preserving the mapping.
    return Math.abs(width * streamHeight - height * streamWidth) <= 2 * Math.max(width, height, streamWidth, streamHeight)
  }

  function invalidateFrame() {
    if (frameEvidence) {
      signal({ type: 'input-reset' })
      controlContext = undefined
    }
    frameEvidence = undefined
    gestures.reset()
  }

  function checkFreshness() {
    if (frameEvidence && !freshFrame()) {
      invalidateFrame()
      update({ controlStatus: '画面已过期，等待新画面' })
    }
  }

  function visibilityChanged() {
    invalidateFrame()
  }

  function videoUnavailable() {
    if (!timestampedRequested) invalidateFrame()
  }

  async function updateStats() {
    const pc = peerConnection
    if (!pc) return
    const stats = await pc.getStats().catch(() => null)
    if (!stats || pc !== peerConnection || view.relay) return
    let selectedPair
    let inbound

    for (const report of stats.values()) {
      if (report.type === 'candidate-pair' && report.nominated && report.state === 'succeeded') {
        selectedPair = report
      }
      if (report.type === 'inbound-rtp' && report.kind === 'video') inbound = report
    }

    if (selectedPair?.currentRoundTripTime !== undefined) {
      update({ latency: `RTT ${Math.round(selectedPair.currentRoundTripTime * 1000)} ms` })
    } else if (inbound?.jitter !== undefined) {
      update({ latency: `Jitter ${Math.round(inbound.jitter * 1000)} ms` })
    }

    if (selectedPair) {
      const local = stats.get(selectedPair.localCandidateId)
      const remote = stats.get(selectedPair.remoteCandidateId)
      renderRoute(local?.candidateType, remote?.candidateType)
    }
  }

  function sendControl(command) {
    if (!view.controlEnabled || !view.visible || !controlEpoch || socket?.readyState !== WebSocket.OPEN) return
    if (pendingControl) return
    if (!freshFrame()) return
    if (!controlContext || performance.now() - controlContext.receivedAt >= 1000) return
    const requestId = ++controlSequence
    pendingControl = requestId
    const result = { requestId, epoch: controlEpoch, action: command.action, result: 'pending' }
    controlResults.set(requestId, result)
    if (controlResults.size > 64) controlResults.delete(controlResults.keys().next().value)
    const frameAgeMs = frameEvidence.mode === 'direct' ? performance.now() - frameEvidence.capturedAt : undefined
    const message = JSON.stringify({...command, type: 'control', requestId, controlEpoch, contextId: controlContext.id,
      geometryId, videoMode: frameEvidence.mode, frameAgeMs, frameTimeUs: frameEvidence.timestamp})
    const sentDirect = !view.relay && peerConnection?.connectionState === 'connected' && controlChannel?.readyState === 'open'
      && performance.now() >= preferSocketUntil && controlChannel.bufferedAmount < 8192
    try {
      if (sentDirect) controlChannel.send(message)
      else socket.send(message)
    } catch {
      result.result = 'unknown'
      preferSocketUntil = performance.now() + 5000
      gestures.reset()
      update({ controlStatus: '操作未确认' })
      return
    }
    update({ controlChannelLabel: sentDirect ? 'DataChannel' : 'WebSocket', controlStatus: '等待确认' })
    result.timer = setTimeout(() => {
      // A late ACK can mean the action already ran. Only switch subsequent commands.
      if (sentDirect) preferSocketUntil = performance.now() + 5000
      result.result = 'unknown'
      gestures.reset()
      update({ controlStatus: '操作未确认' })
    }, 2000 + (command.durationMs || 0))
  }

  function renderControlAck(data) {
    if (!Number.isSafeInteger(data.requestId) || data.requestId <= 0 || data.controlEpoch !== controlEpoch) return
    const result = controlResults.get(data.requestId)
    if (!result || result.epoch !== data.controlEpoch || result.action !== data.action) return
    if (!['pending', 'unknown'].includes(result.result)) return
    if (!['completed', 'cancelled', 'rejected', 'unknown'].includes(data.result)) return
    if (data.ok !== (data.result === 'completed')) return
    clearTimeout(result.timer)
    result.result = data.result
    if (data.result !== 'unknown' && pendingControl === data.requestId) pendingControl = 0
    if (data.result === 'unknown') gestures.reset()
    update({ controlStatus: data.ok ? controlActionLabel(data.action) : data.message })
  }

  function renderControlChannel() {
    const ready = !view.relay && controlChannel?.readyState === 'open'
    update({ controlChannelLabel: ready ? 'DataChannel' : 'WebSocket' })
  }

  function resetControlSequence() {
    controlContext = undefined
    pendingControl = 0
    controlSequence = 0
    clearControlResults()
    gestures.reset()
  }

  function clearControlResults() {
    for (const result of controlResults.values()) clearTimeout(result.timer)
    controlResults.clear()
  }

  function controlActionLabel(action) {
    const labels = {
      back: '返回',
      home: '主页',
      recents: '最近任务',
      tap: '点击',
      longPress: '长按',
      swipe: '滑动',
      multiSwipe: '多指滑动',
      pointer: '触控',
    }
    return labels[action] || action || '控制'
  }

  function renderRoute(localType, remoteType) {
    const local = localType || '--'
    const remote = remoteType || '--'
    let routeMode = '--'
    if ([local, remote].some(type => type === 'srflx' || type === 'prflx')) {
      routeMode = '公网直连'
    } else if (local === 'host' || remote === 'host') {
      routeMode = 'WebRTC 直连'
    }
    update({ routeMode, routeDetail: `${local} → ${remote}` })
  }

  function setQualityMode(mode, notify = true) {
    const qualityMode = Object.keys(qualityOptions).includes(mode) ? mode : 'balanced'
    update({ qualityMode })
    try { localStorage.setItem('lead-quality-mode', qualityMode) } catch {}
    if (notify) signal({ type: 'quality-mode', mode: qualityMode })
  }

  function requestControlPermission() {
    if (!view.visible || view.controlEnabled || view.controlPending || socket?.readyState !== WebSocket.OPEN) return
    signal({ type: 'control-permission-request' })
    update({ controlPending: true, controlStatus: '等待手机授权' })
  }

  function updateControlPermission(enabled) {
    if (enabled && (!controlEpoch || !geometryId)) {
      update({ controlEnabled: false, controlPending: false, controlStatus: '控制协议已更新，请更新手机应用并刷新页面' })
      gestures.reset()
      return
    }
    update({ controlEnabled: Boolean(enabled), controlPending: false })
    if (!enabled) {
      clearControlResults()
      pendingControl = 0
      gestures.reset()
    }
    if (enabled) requestControlContext()
  }

  function requestControlContext() {
    if (view.controlEnabled && !view.ended) signal({ type: 'control-context-request' })
  }

  try {
    const savedMode = localStorage.getItem('lead-quality-mode')
    if (savedMode && Object.keys(qualityOptions).includes(savedMode)) update({ qualityMode: savedMode })
  } catch {}
  video.addEventListener('playing', firstFrame)
  video.addEventListener('loadeddata', firstFrame)
  for (const event of ['stalled', 'waiting', 'emptied', 'pause', 'error']) video.addEventListener(event, videoUnavailable)
  document.addEventListener('visibilitychange', visibilityChanged)
  window.addEventListener('pagehide', leavePage)
  window.addEventListener('online', retryOnline)
  restoreOnReload()
  connectSignaling()

  return {
    sendControl,
    setQualityMode,
    requestControlPermission,
    dispose() {
      clearInterval(contextTimer)
      clearInterval(freshnessTimer)
      document.removeEventListener('visibilitychange', visibilityChanged)
      for (const event of ['stalled', 'waiting', 'emptied', 'pause', 'error']) video.removeEventListener(event, videoUnavailable)
      window.removeEventListener('pagehide', leavePage)
      window.removeEventListener('online', retryOnline)
      video.removeEventListener('playing', firstFrame)
      video.removeEventListener('loadeddata', firstFrame)
      gestures.dispose()
      shutdown(view.status)
    },
  }
}
