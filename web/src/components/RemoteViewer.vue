<template>
  <section class="flex h-full min-h-0 min-w-0 flex-1 select-none flex-col overflow-hidden overscroll-none bg-[#050608] text-[#f7f9fc]">
    <div
				ref="screenAreaEl"
				class="relative min-h-0 flex-1 overflow-hidden overscroll-none bg-[#050608] m-2"
		>
      <video
					ref="videoEl" @playing="firstFrame" @loadeddata="firstFrame"
					class="block h-full w-full touch-none bg-[#050608] object-contain"
					autoplay
					playsinline
					muted
			></video>
      <canvas ref="canvasEl" v-show="relay" class="absolute inset-0 h-full w-full bg-[#050608] object-contain"></canvas>
      <div v-if="!visible" role="status" class="absolute inset-0 grid place-items-center text-sm text-slate-200">{{ status }}</div>
      <div
					ref="touchLayerEl"
					class="absolute inset-0 cursor-crosshair touch-none select-none [-webkit-touch-callout:none] [-webkit-user-select:none]"
					:data-channel="controlChannelLabel"
					@contextmenu.prevent="preventNativeGesture"
					@dragstart.prevent="preventNativeGesture"
					@selectstart.prevent="preventNativeGesture"
					@touchstart.prevent="preventNativeGesture"
					@touchmove.prevent="preventNativeGesture"
					@pointerdown="handlePointerDown"
					@pointermove="handlePointerMove"
					@pointerup="handlePointerUp"
					@pointercancel="handlePointerCancel"
					@wheel="handleWheel"
			></div>

      <div
					v-if="!statusPanelCollapsed"
					data-floating-panel="status"
					class="pointer-events-none absolute z-10"
					:style="panelStyle('status')"
			>
        <div class="flex flex-col gap-0.5 text-xs text-slate-300">
          <div class="max-w-max grid grid-cols-[auto_minmax(0,1fr)] items-baseline gap-2 px-2 py-1 rounded-lg bg-[#0e1116]/30 shadow-2xl backdrop-blur overflow-hidden whitespace-nowrap">
						<span>状态</span>
						<strong class="min-w-0 break-words font-semibold text-white overflow-ellipsis line-clamp-1">{{ status }}</strong>
					</div>
          <div class="max-w-max grid grid-cols-[auto_minmax(0,1fr)] items-baseline gap-2 px-2 py-1 rounded-lg bg-[#0e1116]/30 shadow-2xl backdrop-blur overflow-hidden whitespace-nowrap">
						<span>输入</span>
						<strong class="min-w-0 break-words font-semibold text-white overflow-ellipsis line-clamp-1">{{ controlStatus }}</strong>
					</div>
          <div class="w-max grid grid-cols-[auto_minmax(0,1fr)] items-baseline gap-2 px-2 py-1 rounded-lg bg-[#0e1116]/30 shadow-2xl backdrop-blur">
						<span>延时</span>
						<strong class="min-w-0 break-words font-semibold text-white">{{ latency }}</strong>
					</div>
          <div class="w-max grid grid-cols-[auto_minmax(0,1fr)] items-baseline gap-2 px-2 py-1 rounded-lg bg-[#0e1116]/30 shadow-2xl backdrop-blur">
						<span>线路</span>
						<strong class="min-w-0 break-words font-semibold text-white">{{ routeMode }}</strong>
					</div>
          <div class="w-max grid grid-cols-[auto_minmax(0,1fr)] items-baseline gap-2 px-2 py-1 rounded-lg bg-[#0e1116]/30 shadow-2xl backdrop-blur">
						<span>{{ relay ? '直连' : '候选' }}</span>
						<strong class="min-w-0 break-words font-semibold text-white">{{ routeDetail }}</strong>
					</div>
        </div>
      </div>

      <div
					v-if="!controlPanelCollapsed"
					ref="controlPanelEl"
					data-floating-panel="control"
					class="absolute z-10 w-max max-w-[calc(100%-24px)] overflow-auto rounded-2xl bg-[#0e1116]/75 shadow-2xl backdrop-blur"
					:style="controlPanelStyle()"
			>
        <div class="grid gap-2 p-2 text-xs text-slate-300">
          <button
							class="tool-button tool-button-panel tool-button-control-request"
							:class="{ 'is-enabled': controlEnabled }"
							type="button"
							@click="requestControlPermission"
					>
            <ShieldCheck class="w-4 h-4" />
            <span>{{ controlEnabled ? '控制权限已开启' : '申请控制' }}</span>
          </button>

          <div class="grid grid-cols-3 gap-1">
            <button
								v-for="option in qualityOptions"
								:key="option.value"
								class="tool-button tool-button-panel tool-button-quality"
								:class="{ 'is-active': qualityMode === option.value }"
								type="button"
								@click="setQualityMode(option.value, true)"
						>
              {{ option.label }}
            </button>
          </div>
        </div>
      </div>
    </div>

    <nav
				class="w-max flex flex-none items-center justify-center gap-2 mx-auto mb-[max(10px,env(safe-area-inset-bottom))]"
				aria-label="系统导航"
		>
      <button
					class="tool-button tool-button-nav"
					type="button"
					title="连接监控"
					@click="togglePanel('status')"
			>
        <Activity class="w-3 h-3" />
      </button>
      <div class="flex">
				<button
						class="tool-button tool-button-nav tool-button-nav-left"
						type="button"
						title="返回"
						@click="sendControl({ action: 'back' })"
				>
					<ChevronLeft class="w-5 h-5" />
				</button>
				<button
						class="tool-button tool-button-nav tool-button-nav-middle"
						type="button"
						title="主页"
						@click="sendControl({ action: 'home' })"
				>
					<Home class="w-4 h-4" />
				</button>
				<button
						class="tool-button tool-button-nav tool-button-nav-right"
						type="button"
						title="后台"
						@click="sendControl({ action: 'recents' })"
				>
					<GalleryHorizontalEnd class="w-4 h-4" />
				</button>
			</div>
      <button
					ref="controlButtonEl"
					class="tool-button tool-button-nav"
					type="button"
					title="控制设置"
					@click="togglePanel('control')"
			>
        <SlidersHorizontal class="w-3 h-3" />
      </button>
    </nav>
  </section>
</template>

<script setup>
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
	Activity,
	ChevronLeft,
	GalleryHorizontalEnd,
	Home,
	ShieldCheck,
	SlidersHorizontal,
} from 'lucide-vue-next'
import { mediaReceiver } from '../relay.js'
const canvasEl = ref(null)
const relay = ref(false)
const visible = ref(false)
let receiver, deadline, disconnected, pingTimer, ended = false
let iceDeadline, directAllowed = false
let localMapped = false, remoteMapped = false
const token = location.hash.match(/^#\/r\/([A-Za-z0-9_-]{43})$/)?.[1]
const resumeKey = 'lead-resume:' + token
let resume = ''
let approved = false
let reconnectUntil = 0
let reconnectTimer, expiryTimer, responseTimer
let retryDelay = 1000
const reconnectWindow = 15 * 60 * 1000
let candidates = []
const videoEl = ref(null)
const touchLayerEl = ref(null)
const screenAreaEl = ref(null)
const controlPanelEl = ref(null)
const controlButtonEl = ref(null)
const status = ref('正在连接')
const latency = ref('RTT -- ms')
const routeMode = ref('--')
const routeDetail = ref('--')
const controlStatus = ref('--')
const controlEnabled = ref(false)
const qualityMode = ref('balanced')
const controlChannelLabel = ref('WebSocket')
const statusPanelCollapsed = ref(true)
const controlPanelCollapsed = ref(true)
const panelPositions = ref({
	status: {x: 12, y: 12},
	control: {x: 12, y: 12},
})

const qualityOptions = [
	{value: 'quality', label: '画质'},
	{value: 'balanced', label: '均衡'},
	{value: 'speed', label: '速度'},
]

let socket
let peerConnection
let controlChannel
let controlSequence = 0
let ackTimer, lastWheel = -Infinity
let preferSocketUntil = 0
let iceServers = []
let statsTimer
let activePointers = new Map()
let gesturePointers = new Map()
let longPressTimer
let longPressPointerId
let longPressSent = false
let controlPanelDismissListenersActive = false
let controlPanelSafePoint

watch(controlPanelCollapsed, async (collapsed) => {
	if (collapsed) {
		removeControlPanelDismissListeners()
		return
	}
	await nextTick()
	updateControlPanelPosition()
	addControlPanelDismissListeners()
})

onMounted(() => {
  try { qualityMode.value = localStorage.getItem('lead-quality-mode') || 'balanced' } catch {}
  restoreOnReload()
  connectSignaling()
  window.addEventListener('pagehide', leavePage)
  window.addEventListener('online', retryOnline)
	window.addEventListener('keydown', handleKeydown)
	window.addEventListener('resize', resetPanelPositions)
	nextTick(resetPanelPositions)
})

onBeforeUnmount(() => {
  window.removeEventListener('pagehide', leavePage)
  window.removeEventListener('online', retryOnline)
	window.removeEventListener('keydown', handleKeydown)
	window.removeEventListener('resize', resetPanelPositions)
	removeControlPanelDismissListeners()
	shutdown()
})

function panelStyle(panel) {
	const position = panelPositions.value[panel]
	return {
		left: `${position.x}px`,
		right: `12px`,
		top: `${position.y}px`,
	}
}

function controlPanelStyle() {
	const position = panelPositions.value.control
	return {
		left: `${position.x}px`,
		top: `${position.y}px`,
	}
}

function togglePanel(panel) {
	if (panel === 'status') {
		statusPanelCollapsed.value = !statusPanelCollapsed.value
		nextTick(() => clampPanel(panel))
	} else {
		controlPanelCollapsed.value = !controlPanelCollapsed.value
	}
}

function resetPanelPositions() {
	const screenRect = screenAreaEl.value?.getBoundingClientRect()
	if (!screenRect?.width) return
	panelPositions.value = {
		status: {x: 12, y: 12},
		control: {x: 12, y: 12},
	}
	if (!controlPanelCollapsed.value) nextTick(updateControlPanelPosition)
}

function updateControlPanelPosition() {
	const screenRect = screenAreaEl.value?.getBoundingClientRect()
	const buttonRect = controlButtonEl.value?.getBoundingClientRect()
	const panelRect = controlPanelEl.value?.getBoundingClientRect()
	if (!screenRect || !buttonRect || !panelRect) return

	const inset = 12
	const gap = 8
	const panelWidth = Math.min(panelRect.width, Math.max(0, screenRect.width - inset * 2))
	const buttonCenterX = buttonRect.left + buttonRect.width / 2 - screenRect.left
	const maxX = Math.max(inset, screenRect.width - panelWidth - inset)
	const desiredX = buttonCenterX - panelWidth / 2
	const desiredY = buttonRect.top - screenRect.top - panelRect.height - gap
	const maxY = Math.max(inset, screenRect.height - panelRect.height - inset)

	panelPositions.value = {
		...panelPositions.value,
		control: {
			x: Math.round(Math.max(inset, Math.min(maxX, desiredX))),
			y: Math.round(Math.max(inset, Math.min(maxY, desiredY))),
		},
	}
	rememberControlPanelSafePoint()
}

function addControlPanelDismissListeners() {
	if (controlPanelDismissListenersActive) return
	document.addEventListener('pointerdown', handleControlPanelPointerDown, true)
	window.addEventListener('mousemove', handleControlPanelMouseMove)
	controlPanelDismissListenersActive = true
}

function removeControlPanelDismissListeners() {
	if (!controlPanelDismissListenersActive) return
	document.removeEventListener('pointerdown', handleControlPanelPointerDown, true)
	window.removeEventListener('mousemove', handleControlPanelMouseMove)
	controlPanelDismissListenersActive = false
	controlPanelSafePoint = undefined
}

function handleControlPanelPointerDown(event) {
	if (controlPanelCollapsed.value || event.pointerType === 'mouse') return
	if (isControlPanelTarget(event.target)) return
	controlPanelCollapsed.value = true
}

function handleControlPanelMouseMove(event) {
	if (controlPanelCollapsed.value || !hasFinePointer()) return
	if (isPointInControlPanelFocusArea(event.clientX, event.clientY)) return
	controlPanelCollapsed.value = true
}

function isControlPanelTarget(target) {
	return controlPanelEl.value?.contains(target) || controlButtonEl.value?.contains(target)
}

function isPointInControlPanelFocusArea(x, y) {
	const panelRect = controlPanelEl.value?.getBoundingClientRect()
	const buttonRect = controlButtonEl.value?.getBoundingClientRect()
	if (!panelRect || !buttonRect) return true
	if (rectContainsPoint(panelRect, x, y, 2)) return true
	if (rectContainsPoint(buttonRect, x, y, 2)) {
		controlPanelSafePoint = {x, y}
		return true
	}

	const anchor = controlPanelSafePoint || {
		x: buttonRect.left + buttonRect.width / 2,
		y: buttonRect.top,
	}
	return pointInTriangle(
			{x, y},
			anchor,
			{x: panelRect.left - 8, y: panelRect.bottom},
			{x: panelRect.right + 8, y: panelRect.bottom},
	)
}

function rememberControlPanelSafePoint() {
	const buttonRect = controlButtonEl.value?.getBoundingClientRect()
	if (!buttonRect) return
	controlPanelSafePoint = {
		x: buttonRect.left + buttonRect.width / 2,
		y: buttonRect.top,
	}
}

function rectContainsPoint(rect, x, y, padding = 0) {
	return x >= rect.left - padding && x <= rect.right + padding && y >= rect.top - padding && y <= rect.bottom + padding
}

function pointInTriangle(point, a, b, c) {
	const area = triangleArea(a, b, c)
	if (area === 0) return false
	const area1 = triangleArea(point, b, c)
	const area2 = triangleArea(a, point, c)
	const area3 = triangleArea(a, b, point)
	return Math.abs(area - (area1 + area2 + area3)) <= 0.5
}

function triangleArea(a, b, c) {
	return Math.abs((a.x * (b.y - c.y) + b.x * (c.y - a.y) + c.x * (a.y - b.y)) / 2)
}

function hasFinePointer() {
	return window.matchMedia?.('(hover: hover) and (pointer: fine)').matches ?? true
}

function setPanelPosition(panel, x, y) {
	const next = {...panelPositions.value}
	next[panel] = clampPanelPosition(panel, x, y)
	panelPositions.value = next
}

function clampPanel(panel) {
	const current = panelPositions.value[panel]
	setPanelPosition(panel, current.x, current.y)
}

function clampPanelPosition(panel, x, y) {
	const screenRect = screenAreaEl.value?.getBoundingClientRect()
	const panelEl = screenAreaEl.value?.querySelector(`[data-floating-panel="${panel}"]`)
	if (!screenRect || !panelEl) return {x, y}

	const panelRect = panelEl.getBoundingClientRect()
	const maxX = Math.max(0, screenRect.width - panelRect.width)
	const maxY = Math.max(0, screenRect.height - panelRect.height)

	return {
		x: Math.round(Math.max(0, Math.min(maxX, x))),
		y: Math.round(Math.max(0, Math.min(maxY, y))),
	}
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
  if (reload && token) {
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
    status.value = '重连超时，协助已结束'
    shutdown()
  }, until - Date.now())
}

function shutdown() {
  ended = true
  approved = false
  resume = ''
  saveResume()
  clearTimeout(expiryTimer)
  clearTimeout(reconnectTimer)
  closeTransport()
}

function closeTransport() {
  preferSocketUntil = 0
  lastWheel = -Infinity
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
  relay.value = false
  visible.value = false
  routeMode.value = routeDetail.value = latency.value = controlStatus.value = '--'
  updateControlPermission(false)
  canvasEl.value?.getContext('2d')?.clearRect(0,0,canvasEl.value.width,canvasEl.value.height)
}

function cleanupPeer() {
	clearTimeout(disconnected)
	disconnected = null
	clearInterval(statsTimer)
	clearTimeout(longPressTimer)
	statsTimer = undefined
	activePointers = new Map()
	gesturePointers = new Map()
	controlChannel = undefined
	controlChannelLabel.value = 'WebSocket'
	if (peerConnection) {
		peerConnection.close()
		peerConnection = undefined
	}
	if (videoEl.value) videoEl.value.srcObject = null
}

function signal(data) {
  if (socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify(data))
}
function retryOnline() {
  if (!ended && reconnectTimer) {
    clearTimeout(reconnectTimer)
    connectSignaling()
  }
}

function lostConnection(code) {
  if (ended) return
  if (!resume || code === 4000 || code === 4003) {
    status.value = code === 4003 ? '对方已拒绝' : code === 4000 ? '协助已结束' : '协助已断开'
    shutdown()
    return
  }
  closeTransport()
  status.value = '连接中断，正在重连'
  startReconnectWindow()
  reconnectTimer = setTimeout(connectSignaling, retryDelay)
  retryDelay = Math.min(retryDelay * 2, 10000)
}

function connectSignaling() {
  reconnectTimer = undefined
  if (!token) { status.value = '请打开完整邀请链接'; shutdown(); return }
  const ws = socket = new WebSocket('wss://' + location.host + '/ws')
  receiver = mediaReceiver(canvasEl.value, data => {
    if (ws === socket) signal(data)
  }, mode => {
    if (ws !== socket || !relay.value) return
    visible.value = !!mode
    routeMode.value = mode ? 'GOST WSS · ' + mode : '中继重连中'
    status.value = mode ? '正在协助' : '正在恢复画面'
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
  if (relay.value || ended) return
  clearTimeout(deadline)
  visible.value = false
  relay.value = true
  if (directAllowed) routeDetail.value = '协商中'
  status.value = '正在切换中继'
  signal({type:'relay'})
}

function finishOnRelay(reason) {
  if (!directAllowed || ended) return
  directAllowed = false
  clearTimeout(iceDeadline)
  cleanupPeer()
  candidates = []
  routeDetail.value = reason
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
  if (data.type === 'error') { status.value = data.message; shutdown(); return }
  if (data.type === 'waiting') {
    resume = data.resume || ''
    clearTimeout(responseTimer)
    status.value = '等待手机确认'
  }
  if (data.type === 'config') {
    approved = true
    resume = data.resume || ''
    reconnectUntil = 0
    saveResume()
    clearTimeout(expiryTimer)
    expiryTimer = undefined
    retryDelay = 1000
    pingTimer = setInterval(() => signal({type:'ping', time:performance.now()}), 2000)
    iceServers = data.iceServers
    status.value = '正在连接'
    directAllowed = true
    localMapped = remoteMapped = false
    deadline = setTimeout(startRelay, 4000)
    iceDeadline = setTimeout(iceTimeout, 15000)
  }
  if (data.type === 'stream-info') {
    if (data.qualityMode) setQualityMode(data.qualityMode, false)
    updateControlPermission(data.controlEnabled)
    if (data.forceRelay) finishOnRelay('仅使用中继')
  }
  if (relay.value && data.type === 'relay-ready') {
    clearTimeout(deadline)
    receiver.open(data)
  }
  if (relay.value && data.type === 'relay-error') {
    status.value = '正在恢复视频隧道'
    visible.value = false
    receiver.close()
    clearTimeout(deadline)
    deadline = setTimeout(() => signal({type:'relay'}), 2000)
    return
  }
  if (relay.value && data.type === 'pong') latency.value = Math.round(performance.now()-data.time)+' ms'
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
  if (!relay.value && data.type === 'route') renderRoute(data.localType,data.remoteType)
	if (data.type === 'control-permission-status') {
		updateControlPermission(data.enabled)
		controlStatus.value = data.message || (data.enabled ? '控制权限已开启' : '等待安卓端授权')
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
		if (pc !== peerConnection || event.channel.label !== 'control') return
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
		videoEl.value.srcObject = event.streams[0] || new MediaStream([event.track])
		videoEl.value.play().catch(() => { if (pc === peerConnection) finishOnRelay('播放失败') })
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
    if (state === 'failed') finishOnRelay(visible.value && !relay.value ? '连接中断' : iceFailure('ICE 失败'))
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
  if (!peerConnection || ended || !videoEl.value?.videoWidth || videoEl.value.readyState < 2) return
  clearTimeout(deadline)
  clearTimeout(iceDeadline)
  if (relay.value) {
    relay.value = false
    receiver.close()
    signal({type:'direct'})
    routeMode.value = 'WebRTC 直连'
    routeDetail.value = '--'
    updateStats()
  }
  visible.value = true
  status.value = '正在协助'
}

async function updateStats() {
	const pc = peerConnection
	if (!pc) return
	const stats = await pc.getStats().catch(() => null)
	if (!stats || pc !== peerConnection || relay.value) return
	let selectedPair
	let inbound

	for (const report of stats.values()) {
		if (report.type === 'candidate-pair' && report.nominated && report.state === 'succeeded') {
			selectedPair = report
		}
		if (report.type === 'inbound-rtp' && report.kind === 'video') inbound = report
	}

	if (selectedPair?.currentRoundTripTime !== undefined) {
		latency.value = `RTT ${Math.round(selectedPair.currentRoundTripTime * 1000)} ms`
	} else if (inbound?.jitter !== undefined) {
		latency.value = `Jitter ${Math.round(inbound.jitter * 1000)} ms`
	}

	if (selectedPair) {
		const local = stats.get(selectedPair.localCandidateId)
		const remote = stats.get(selectedPair.remoteCandidateId)
		renderRoute(local?.candidateType, remote?.candidateType)
	}
}

function setQualityMode(mode, notify) {
	qualityMode.value = qualityOptions.some((option) => option.value === mode) ? mode : 'balanced'
	try { localStorage.setItem('lead-quality-mode', qualityMode.value) } catch {}
	if (notify) sendQualityMode()
}

function sendQualityMode() {
	if (socket?.readyState === WebSocket.OPEN) {
		socket.send(JSON.stringify({type: 'quality-mode', mode: qualityMode.value}))
	}
}

function requestControlPermission() {
	if (socket?.readyState !== WebSocket.OPEN) {
		controlStatus.value = '信令未连接，无法申请'
		return
	}
	socket.send(JSON.stringify({type: 'control-permission-request'}))
	controlStatus.value = '已向安卓端申请控制权限'
}

function handleKeydown(event) {
	if (event.defaultPrevented || event.repeat) return
	if (event.key === 'Escape') sendControl({action: 'back'})
	if (event.ctrlKey && event.key.toLowerCase() === 'h') sendControl({action: 'home'})
	if (event.ctrlKey && event.key.toLowerCase() === 'r') sendControl({action: 'recents'})
}

function updateControlPermission(enabled) {
	controlEnabled.value = Boolean(enabled)
	if (!controlEnabled.value) clearTimeout(ackTimer)
}

function preventNativeGesture(event) {
	event.preventDefault()
}

function handlePointerDown(event) {
	if (event.button !== undefined && event.button !== 0) return
	const point = videoPoint(event)
	if (!point) return
	event.preventDefault()
	touchLayerEl.value?.setPointerCapture(event.pointerId)
	const pointer = {
		id: event.pointerId,
		x: point.x,
		y: point.y,
		startX: point.x,
		startY: point.y,
		time: performance.now(),
		type: event.pointerType,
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
	event.preventDefault()
	if (Math.hypot(point.x-pointer.startX,point.y-pointer.startY) > 0.015) clearTimeout(longPressTimer)
	pointer.x = point.x
	pointer.y = point.y
}

function handlePointerUp(event) {
	if (event.button !== undefined && event.button !== 0) return
	const pointer = activePointers.get(event.pointerId)
	if (!pointer) return
	const point = videoPoint(event) || {x: pointer.x, y: pointer.y}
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
		gesturePointers.set(event.pointerId, record)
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
	gesturePointers = new Map()
	if (pointers.length === 0 || longPressSent) return

	if (pointers.length > 1) {
		const durationMs = Math.max(80, Math.min(900, Math.max(...pointers.map((pointer) => pointer.durationMs || 80))))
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
	const durationMs = Math.max(60, Math.min(900, pointer.durationMs || 80))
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

function sendControl(command) {
	if (!controlEnabled.value || !visible.value || socket?.readyState !== WebSocket.OPEN) return
	const requestId = ++controlSequence
	const message = JSON.stringify({type: 'control', requestId, ...command})
	let sentDirect = false
	if (!relay.value && peerConnection?.connectionState === 'connected' && controlChannel?.readyState === 'open'
		&& performance.now() >= preferSocketUntil && controlChannel.bufferedAmount < 8192) {
		try {
			controlChannel.send(message)
			sentDirect = true
		} catch { preferSocketUntil = performance.now() + 5000 }
	}
	if (!sentDirect) socket.send(message)
	controlChannelLabel.value = sentDirect ? 'DataChannel' : 'WebSocket'
	controlStatus.value = '等待确认'
	clearTimeout(ackTimer)
	ackTimer = setTimeout(() => {
		// A late ACK can mean the action already ran. Only switch subsequent commands.
		if (sentDirect) preferSocketUntil = performance.now() + 5000
		controlStatus.value = '操作未确认'
	}, 2000 + (command.durationMs || 0))
}

function renderControlAck(data) {
	if (!controlEnabled.value || (data.requestId && data.requestId !== controlSequence)) return
	clearTimeout(ackTimer)
	controlStatus.value = data.ok ? controlActionLabel(data.action) : data.message
}

function renderControlChannel() {
	const ready = !relay.value && controlChannel?.readyState === 'open'
	controlChannelLabel.value = ready ? 'DataChannel' : 'WebSocket'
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

function videoPoint(event) {
	const video = relay.value ? canvasEl.value : videoEl.value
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
	return {x: clamp(x), y: clamp(y)}
}

function renderRoute(localType, remoteType) {
	const local = localType || '--'
	const remote = remoteType || '--'
	routeDetail.value = `${local} -> ${remote}`
	if ([local, remote].some(type => type === 'srflx' || type === 'prflx')) {
		routeMode.value = '公网直连'
		return
	}
	if (local === 'host' || remote === 'host') {
		routeMode.value = 'WebRTC 直连'
		return
	}
	routeMode.value = '--'
}

function clamp(value) {
	return Math.max(0, Math.min(1, value))
}
</script>

<style scoped>
.tool-button {
	@apply inline-flex min-h-9 cursor-pointer items-center justify-center rounded-xl border border-white/15 bg-white/[0.07] font-semibold leading-none text-slate-200 hover:border-white/25 hover:text-white;
}

.tool-button.is-active {
	@apply border-white/60 bg-[#eef3f7] text-[#11151b];
}

.tool-button.is-enabled {
	@apply border-emerald-300/60 bg-emerald-900/80 text-emerald-100;
}

.tool-button-panel {
	@apply min-h-9;
}

.tool-button-control-request {
	@apply w-full gap-2 px-3;
}

.tool-button-quality {
	@apply px-3 text-xs;
}

.tool-button-nav {
	@apply px-3;
}

.tool-button-nav-left {
	@apply rounded-none rounded-bl-xl rounded-tl-xl;
}

.tool-button-nav-middle {
	@apply rounded-none border-x-0;
}

.tool-button-nav-right {
	@apply rounded-none rounded-br-xl rounded-tr-xl;
}
</style>
