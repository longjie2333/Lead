// node --experimental-vm-modules --test web/tests/control.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import vm from 'node:vm'
import { frameAssembler } from '../src/relay.js'

async function fixture() {
  let now = 10000, nextTimer = 1, view
  const timers = new Map(), sockets = [], peers = [], saved = new Map()
  class Events {
    listeners = new Map()
    addEventListener(type, handler) {
      if (!this.listeners.has(type)) this.listeners.set(type, new Set())
      this.listeners.get(type).add(handler)
    }
    removeEventListener(type, handler) { this.listeners.get(type)?.delete(handler) }
    emit(type, data = {}) { for (const handler of this.listeners.get(type) || []) handler(data) }
  }
  class Socket {
    static OPEN = 1
    readyState = 1
    sent = []
    constructor(url) { this.url = url; sockets.push(this) }
    send(raw) { this.sent.push(JSON.parse(raw)) }
    close() { this.readyState = 3 }
  }
  class Peer extends Events {
    connectionState = 'connected'
    constructor() { super(); peers.push(this) }
    async setRemoteDescription(value) { this.remoteDescription = value }
    async createAnswer() { return { sdp: 'answer' } }
    async setLocalDescription() {}
    async addIceCandidate() {}
    async getStats() { return new Map() }
    close() { this.connectionState = 'closed' }
  }
  const video = new Events(), layer = new Events(), window = new Events(), document = new Events()
  document.visibilityState = 'visible'
  const callbacks = new Map()
  Object.assign(video, {
    videoWidth: 720, videoHeight: 1280, readyState: 2,
    play: async () => {},
    requestVideoFrameCallback(handler) { const id = nextTimer++; callbacks.set(id, handler); return id },
    cancelVideoFrameCallback(id) { callbacks.delete(id) },
    getBoundingClientRect: () => ({left: 0, top: 0, width: 360, height: 640}),
  })
  layer.setPointerCapture = () => {}
  const canvas = { width: 720, height: 1280, getBoundingClientRect: video.getBoundingClientRect,
    getContext: () => ({clearRect() {}, drawImage() {}}) }
  const schedule = (callback, delay, interval = 0) => {
    const id = nextTimer++
    timers.set(id, { callback, at: now + delay, interval })
    return id
  }
  class Clock extends Date { static now() { return 1800000000000 + now } }
  const storage = { getItem: key => saved.get(key), setItem: (key, value) => saved.set(key, value), removeItem: key => saved.delete(key) }
  const context = vm.createContext({
    console, ArrayBuffer, Date: Clock, performance: { now: () => now, getEntriesByType: () => [] },
    window, document, location: { host: 'lead.example.com' }, navigator: {userAgent: 'iPhone', platform: '', maxTouchPoints: 1},
    localStorage: storage, sessionStorage: storage, WebSocket: Socket, RTCPeerConnection: Peer, MediaStream: class {},
    setTimeout: (callback, delay) => schedule(callback, delay), clearTimeout: id => timers.delete(id),
    setInterval: (callback, delay) => schedule(callback, delay, delay), clearInterval: id => timers.delete(id),
    Blob, URL: {createObjectURL: () => 'blob:test', revokeObjectURL() {}}, Image: class { async decode() {} },
  })
  const modules = new Map()
  async function load(url) {
    if (modules.has(url.href)) return modules.get(url.href)
    const module = new vm.SourceTextModule(await readFile(url, 'utf8'), {context, identifier: url.href})
    modules.set(url.href, module)
    await module.link((specifier, parent) => load(new URL(specifier, parent.identifier)))
    return module
  }
  const module = await load(new URL('../src/session.js', import.meta.url))
  await module.evaluate()
  const session = module.namespace.startSession('t'.repeat(43), {video, canvas, layer}, value => { view = value })
  const flush = async () => { for (let i = 0; i < 15; i++) await Promise.resolve() }
  const deliver = async data => { sockets[0].onmessage({data: JSON.stringify(data)}); await flush() }
  const tick = async duration => {
    const end = now + duration
    while (true) {
      const next = [...timers].filter(([, timer]) => timer.at <= end).sort((a, b) => a[1].at - b[1].at)[0]
      if (!next) break
      const [id, timer] = next
      now = timer.at
      if (timer.interval) timer.at += timer.interval
      else timers.delete(id)
      timer.callback()
      await flush()
    }
    now = end
    await flush()
  }
  const info = (patch = {}) => deliver({type: 'stream-info', stateSynced: true, controlEpoch: 'e1', controlEnabled: true,
    geometryId: 'g1', geometrySinceUs: 0, width: 720, height: 1280, ...patch})
  const lease = () => deliver({type: 'control-context', controlEpoch: 'e1', contextId: 'lease-' + now, phoneTimeMs: now})
  const frame = (patch = {}) => {
    const [id, callback] = callbacks.entries().next().value || []
    assert(callback, 'video callback is registered')
    callbacks.delete(id)
    callback(now, {captureTime: now, width: 720, height: 1280, ...patch})
  }
  const controls = () => sockets.flatMap(socket => socket.sent.filter(message => message.type === 'control'))
  const pointer = (type, patch = {}) => layer.emit(type, {pointerId: 1, button: 0, clientX: 90, clientY: 160, preventDefault() {}, ...patch})
  const ack = (patch = {}) => deliver({type: 'control-ack', controlEpoch: 'e1', requestId: 1, action: 'tap', ok: true, result: 'completed', ...patch})
  async function ready() {
    await deliver({type: 'config', iceServers: [], resume: 'resume-key'})
    await info()
    await lease()
    await deliver({type: 'offer', sdp: 'offer'})
    peers[0].emit('track', {streams: [{}]})
    frame()
  }
  return {session, video, layer, document, sockets, peers, saved, deliver, info, lease, frame, controls, pointer, ack, ready, tick, flush, get view() { return view }}
}

test('C10 pointer swipes send integer milliseconds across fractional clocks and duration bounds', async () => {
  for (const [elapsed, expected] of [[20.375, 60], [237.375, 237], [899.75, 900], [1200.125, 900]]) {
    const f = await fixture()
    try {
      await f.ready()
      f.pointer('pointerdown')
      f.pointer('pointermove', {clientY:400})
      await f.tick(elapsed)
      await f.lease()
      f.pointer('pointerup', {clientY:400})
      const [command] = f.controls()
      assert.equal(f.controls().length, 1)
      assert.equal(command.action, 'swipe')
      assert.equal(command.durationMs, expected)
      assert(Number.isInteger(command.durationMs))
      assert.equal(command.startY, 0.25)
      assert.equal(command.endY, 0.625)
    } finally { f.session.dispose() }
  }
})

test('C10 multi-pointer swipes round the longest fractional duration and preserve every stroke', async () => {
  for (const [elapsed, expected] of [[20.375, 80], [283.5, 284], [899.75, 900], [1200.125, 900]]) {
    const f = await fixture()
    try {
      await f.ready()
      f.pointer('pointerdown')
      f.pointer('pointerdown', {pointerId:2, clientX:180})
      f.pointer('pointermove', {clientY:400})
      f.pointer('pointermove', {pointerId:2, clientX:180, clientY:400})
      await f.tick(elapsed)
      await f.lease()
      f.pointer('pointerup', {clientY:400})
      await f.tick(0.125)
      f.pointer('pointerup', {pointerId:2, clientX:180, clientY:400})
      const [command] = f.controls()
      assert.equal(f.controls().length, 1)
      assert.equal(command.action, 'multiSwipe')
      assert.equal(command.durationMs, expected)
      assert(Number.isInteger(command.durationMs))
      assert.equal(command.pointers.length, 2)
      assert.deepEqual(Array.from(command.pointers, stroke => stroke.startX), [0.25, 0.5])
      assert(command.pointers.every(stroke => stroke.startY === 0.25 && stroke.endY === 0.625))
    } finally { f.session.dispose() }
  }
})

test('C10 tap, scheduled long press and wheel keep their fixed integer durations', async () => {
  const f = await fixture()
  try {
    await f.ready()
    f.pointer('pointerdown')
    await f.tick(83.375)
    f.pointer('pointerup')
    await f.ack()
    f.pointer('pointerdown')
    await f.tick(650)
    f.pointer('pointerup')
    await f.ack({requestId:2, action:'longPress'})
    f.layer.emit('wheel', {clientX:90, clientY:160, deltaY:100, preventDefault() {}})
    assert.deepEqual(f.controls().map(command => [command.action, command.durationMs]),
      [['tap', 70], ['longPress', 650], ['swipe', 160]])
  } finally { f.session.dispose() }
})

test('C01/C08 missing epoch or expired context cannot send', async () => {
  const f = await fixture()
  await f.ready()
  await f.info({controlEpoch: ''})
  f.frame()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  await f.info()
  f.frame()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  await f.lease()
  await f.tick(1000)
  f.frame()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  f.session.dispose()
})

test('C07/C09 a pending direct action blocks a later socket action until matching terminal ACK', async () => {
  const f = await fixture()
  await f.ready()
  const channel = new f.video.constructor()
  Object.assign(channel, {label: 'control', readyState: 'open', bufferedAmount: 0, sent: [], send(raw) { this.sent.push(JSON.parse(raw)) }})
  f.peers[0].emit('datachannel', {channel})
  f.session.sendControl({action: 'tap', x: 0.5, y: 0.5, durationMs: 70})
  channel.bufferedAmount = 8192
  f.session.sendControl({action: 'home'})
  assert.equal(channel.sent.length, 1)
  assert.equal(f.controls().length, 0)
  await f.ack({requestId: undefined})
  await f.ack({controlEpoch: 'old'})
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  await f.ack()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls()[0].requestId, 2)
  await f.ack({requestId: 1, ok: false, result: 'rejected', message: 'duplicate old rejection'})
  assert.equal(f.view.controlStatus, '等待确认')
  f.session.dispose()
})

test('C09 missing ACK remains unknown and prevents subsequent actions', async () => {
  const f = await fixture()
  await f.ready()
  f.session.sendControl({action: 'tap', x: 0.5, y: 0.5, durationMs: 70})
  await f.tick(2100)
  assert.equal(f.view.controlStatus, '操作未确认')
  await f.lease()
  f.frame()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 1)
  await f.ack()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 2)
  f.session.dispose()
})

test('C09 throwing send remains unknown without replay onto the other channel', async () => {
  const f = await fixture()
  await f.ready()
  const channel = new f.video.constructor()
  Object.assign(channel, {label:'control', readyState:'open', bufferedAmount:0, send() { throw Error('send failure') }})
  f.peers[0].emit('datachannel', {channel})
  f.session.sendControl({action:'tap', x:0.5, y:0.5, durationMs:70})
  assert.equal(f.view.controlStatus, '操作未确认')
  assert.equal(f.controls().length, 0)
  f.session.sendControl({action:'home'})
  assert.equal(f.controls().length, 0)
  f.session.dispose()
})

test('C12 stalled and hidden pages discard input and scheduled long press', async () => {
  const f = await fixture()
  await f.ready()
  f.video.emit('stalled')
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  assert(f.sockets[0].sent.some(message => message.type === 'input-reset'))
  await f.lease()
  f.frame()
  f.pointer('pointerdown')
  f.document.visibilityState = 'hidden'
  f.document.emit('visibilitychange')
  await f.tick(700)
  assert.equal(f.controls().length, 0)
  f.document.visibilityState = 'visible'
  await f.lease()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  f.frame()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 1)
  f.session.dispose()
})

test('C12 an old direct capture and replayed relay timestamp cannot refresh control', async () => {
  const f = await fixture()
  await f.ready()
  await f.tick(2100)
  await f.lease()
  f.frame({captureTime: 10000})
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  await f.info({forceRelay: true})
  await f.deliver({type: 'relay-ready', url: 'wss://media.example.com/video', ticket: 'ticket'})
  const packet = new ArrayBuffer(19), header = new DataView(packet)
  header.setUint8(0, 2)
  header.setBigUint64(6, 10000000n)
  header.setUint16(14, 720)
  header.setUint16(16, 1280)
  f.sockets[1].onmessage({data: packet})
  await f.flush()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  header.setBigUint64(6, 12100000n)
  f.sockets[1].onmessage({data: packet})
  await f.flush()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 1)
  f.session.dispose()
})

test('C13 rotation cancels an unfinished gesture and rejects buffered old geometry', async () => {
  const f = await fixture()
  await f.ready()
  f.pointer('pointerdown')
  await f.info({geometryId: 'g2', geometrySinceUs: 10000000, width: 1280, height: 720})
  f.video.videoWidth = 1280
  f.video.videoHeight = 720
  f.pointer('pointerup', {clientX: 180, clientY: 320})
  assert.equal(f.controls().length, 0)
  await f.lease()
  f.frame()
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 0)
  await f.lease()
  f.frame({width: 1280, height: 720})
  f.session.sendControl({action: 'home'})
  assert.equal(f.controls().length, 1)
  assert.equal(f.controls()[0].geometryId, 'g2')
  f.session.dispose()
})

test('C11 config-only partial recovery preserves the original outage deadline', async () => {
  const f = await fixture()
  await f.ready()
  f.sockets[0].onclose({code: 1006})
  const original = JSON.parse(f.saved.get('lead-resume:' + 't'.repeat(43))).until
  await f.tick(1000)
  const second = f.sockets.at(-1)
  second.onmessage({data: JSON.stringify({type: 'config', iceServers: [], resume: 'resume-key'})})
  await f.flush()
  second.onclose({code: 1006})
  assert.equal(JSON.parse(f.saved.get('lead-resume:' + 't'.repeat(43))).until, original)
  f.session.dispose()
})

function fragment(packet, offset = 0, length = packet.byteLength - offset, sequence = 1) {
  const buffer = new ArrayBuffer(12 + length)
  const header = new DataView(buffer)
  header.setUint32(0, sequence)
  header.setUint32(4, packet.byteLength)
  header.setUint32(8, offset)
  new Uint8Array(buffer, 12).set(new Uint8Array(packet, offset, length))
  return buffer
}

test('C12 idle native capture pauses input and resumes only with a fresh source frame', async () => {
  const f = await fixture()
  await f.ready()
  await f.tick(2100)
  await f.lease()
  f.session.sendControl({action:'home'})
  assert.equal(f.controls().length, 0)
  f.frame({captureTime:10000})
  f.session.sendControl({action:'home'})
  assert.equal(f.controls().length, 0)
  assert.equal(f.view.visible, true)
  assert(!f.sockets[0].sent.some(message => ['direct-frames', 'relay-only', 'relay'].includes(message.type)))
  f.frame()
  await f.lease()
  f.session.sendControl({action:'home'})
  assert.equal(f.controls().length, 1)
  assert.equal(f.controls()[0].videoMode, 'direct')
  f.session.dispose()
})

test('C12 transiently missing capture metadata preserves the native video route', async () => {
  const f = await fixture()
  await f.ready()
  f.frame({captureTime:undefined})
  assert.equal(f.view.visible, true)
  await f.tick(1000)
  f.frame()
  await f.lease()
  f.session.sendControl({action:'home'})
  assert.equal(f.controls()[0].videoMode, 'direct')
  assert(!f.sockets[0].sent.some(message => ['direct-frames', 'relay-only', 'relay'].includes(message.type)))
  f.session.dispose()
})

test('C12 video fragments reassemble at boundaries and a new frame replaces incomplete input', () => {
  const packet = new Uint8Array(32750).map((_, index) => index % 251).buffer
  const assemble = frameAssembler()
  assert.equal(assemble(fragment(packet, 0, 16372)), undefined)
  assert.equal(assemble(fragment(packet, 16372, 16372)), undefined)
  assert.deepEqual(assemble(fragment(packet, 32744, 6)), packet)
  assemble(fragment(packet, 0, 16372))
  const next = new ArrayBuffer(19)
  assert.deepEqual(assemble(fragment(next, 0, 19, 2)), next)
})

test('C12 video fragments reject oversized frames, gaps and mismatched identities', () => {
  const packet = new ArrayBuffer(100)
  const assemble = frameAssembler()
  assert.throws(() => assemble(new ArrayBuffer(12)))
  const oversized = fragment(packet)
  new DataView(oversized).setUint32(4, 2 * 1024 * 1024 + 1)
  assert.throws(() => assemble(oversized))
  assert.throws(() => assemble(fragment(packet, 1, 10)))
  assemble(fragment(packet, 0, 50))
  assert.throws(() => assemble(fragment(packet, 50, 50, 2)))
  assert.deepEqual(assemble(fragment(packet)), packet)
})

test('C12 missing capture metadata keeps direct timestamped video and rejects stale, hidden and old geometry input', async () => {
  const f = await fixture()
  await f.ready()
  const channel = new f.video.constructor()
  Object.assign(channel, {label:'video', readyState:'open'})
  f.peers[0].emit('datachannel', {channel})
  f.frame({captureTime:undefined})
  await f.tick(2000)
  f.frame({captureTime:undefined})
  await f.flush()
  assert(f.sockets[0].sent.some(message => message.type === 'direct-frames'))
  assert(!f.sockets[0].sent.some(message => message.type === 'relay-only' || message.type === 'relay'))
  const packet = new ArrayBuffer(19), header = new DataView(packet)
  header.setUint8(0, 2)
  header.setBigUint64(6, 12000000n)
  header.setUint16(14, 720)
  header.setUint16(16, 1280)
  const paint = async () => { channel.emit('message', {data:fragment(packet)}); await f.flush() }
  await paint()
  await f.lease()
  f.session.sendControl({action:'home'})
  assert.equal(f.controls()[0].videoMode, 'direct-frames')
  assert.equal(f.controls()[0].frameTimeUs, 12000000)
  assert.equal(f.controls()[0].frameAgeMs, undefined)
  assert.equal(f.view.directCanvas, true)
  assert.equal(f.view.relay, false)
  await f.ack({action:'home'})
  await f.tick(2100)
  await f.lease()
  await paint()
  f.session.sendControl({action:'home'})
  assert.equal(f.controls().length, 1)
  f.document.visibilityState = 'hidden'
  f.document.emit('visibilitychange')
  header.setBigUint64(6, 14100000n)
  await paint()
  await f.lease()
  f.session.sendControl({action:'home'})
  assert.equal(f.controls().length, 1)
  f.document.visibilityState = 'visible'
  f.document.emit('visibilitychange')
  await f.info({geometrySinceUs:14200000, geometryId:'g2'})
  await paint()
  await f.lease()
  f.session.sendControl({action:'home'})
  assert.equal(f.controls().length, 1)
  channel.emit('close')
  assert.equal(f.view.relay, true)
  assert.equal(f.peers[0].connectionState, 'closed')
  f.session.dispose()
})
