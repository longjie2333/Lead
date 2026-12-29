// Run after vite build. Requires Playwright Core, a Chromium executable and ffmpeg.
import { readFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { createRequire } from 'node:module'
import assert from 'node:assert/strict'
import { unpack } from '../src/relay.js'
const { chromium, devices } = createRequire(import.meta.url)('playwright-core')
const browser = await chromium.launch({executablePath:process.env.BROWSER_BIN, headless:true})
const origin = 'https://lead.example.com'
const phoneNow = () => performance.now()
const streamInfo = (patch = {}) => ({type:'stream-info',stateSynced:true,controlEpoch:'test-epoch',geometryId:'test-geometry',
  geometrySinceUs:0,width:128,height:96,...patch})
function contextReply(ws) {
  ws.send(JSON.stringify({type:'control-context',controlEpoch:'test-epoch',contextId:'test-context',phoneTimeMs:phoneNow()}))
}
function keepFramesFresh(page, ws, packet) {
  const send = () => {
    const updated = Buffer.from(packet)
    updated.writeBigUInt64BE(BigInt(Math.floor(phoneNow() * 1000)),6)
    ws.send(updated)
  }
  send()
  const timer = setInterval(send,750)
  page.once('close', () => clearInterval(timer))
}
async function sendDirectFrame(page, packet) {
  await page.evaluate(encoded => {
    const packet = Uint8Array.from(atob(encoded), character => character.charCodeAt(0))
    const id = new DataView(packet.buffer).getUint32(2)
    for (let offset = 0; offset < packet.length; offset += 16372) {
      const payload = packet.subarray(offset, offset + 16372)
      const fragment = new Uint8Array(12 + payload.length)
      const header = new DataView(fragment.buffer)
      header.setUint32(0, id)
      header.setUint32(4, packet.length)
      header.setUint32(8, offset)
      fragment.set(payload, 12)
      frameChannel.send(fragment)
    }
  }, packet.toString('base64'))
}
const frame = (jpeg, color = 'red', sequence = 0) => {
  const args = jpeg ? ['-f','mjpeg'] : ['-c:v','libx264','-profile:v','baseline','-level','4.0','-f','h264']
  const data = execFileSync(process.env.FFMPEG_BIN || 'ffmpeg',['-loglevel','error','-f','lavfi','-i','color=c='+color+':s=128x96','-frames:v','1',...args,'pipe:1'])
  const header = Buffer.alloc(18)
  header[0] = jpeg ? 2 : 1
  header[1] = 1
  header.writeUInt32BE(sequence,2)
  header.writeUInt32BE(sequence * 125000,10)
  header.writeUInt16BE(128,14)
  header.writeUInt16BE(96,16)
  const packet = Buffer.concat([header,data])
  assert.equal(unpack(new Uint8Array(packet).buffer).width,128)
  return packet
}
async function expectColor(page, channel) {
  await page.locator('canvas').waitFor({state:'visible',timeout:10000})
  await page.waitForFunction(index => {
    const pixel = document.querySelector('canvas').getContext('2d').getImageData(50,50,1,1).data
    return pixel[index] > 180
  }, channel, {timeout:6000})
}
async function expectPointerSwipe(page, videoMode) {
  await page.evaluate(() => {
    const command = commandMessages[0]
    channel.send(JSON.stringify({type:'control-ack', requestId:command.requestId, controlEpoch:command.controlEpoch,
      action:command.action, result:'completed', ok:true}))
  })
  await page.locator('[title="连接监控"]').click()
  await page.getByText('主页', {exact:true}).waitFor({timeout:3000})
  await page.locator('[title="连接监控"]').click()
  const bounds = await page.locator('[data-channel]').boundingBox()
  const x = bounds.x + bounds.width / 2
  const y = bounds.y + bounds.height / 2
  await page.mouse.move(x, y + 30)
  await page.mouse.down()
  await page.mouse.move(x, y)
  await page.waitForTimeout(237)
  await page.mouse.move(x, y - 30)
  await page.mouse.up()
  await page.waitForFunction(() => commandMessages.length === 2, null, {timeout:3000})
  const command = await page.evaluate(() => commandMessages[1])
  assert.equal(command.action, 'swipe')
  assert.equal(command.videoMode, videoMode)
  assert.equal(command.geometryId, 'test-geometry')
  assert(Number.isInteger(command.durationMs), 'pointer duration must satisfy the phone integer contract')
  assert(command.durationMs >= 60 && command.durationMs <= 900)
  assert(command.startY > command.endY)
}
try {
  for (const mode of ["invitation","p2p","upgrade","capture-metadata","capture-jpeg","capture-upgrade","no-frame-callback","iphone","ipad","h264","jpeg","expiry"]) {
    const timestamped = mode.startsWith('capture-') || mode === 'no-frame-callback'
    const lateDirect = mode === 'upgrade' || mode === 'capture-upgrade'
    const jpeg = mode === "jpeg"
    const ios = mode === 'iphone' || mode === 'ipad'
    const device = mode === 'iphone' ? devices['iPhone 15'] : {viewport:{width:390,height:844},hasTouch:true}
    const page = await browser.newPage(device)
    if (!timestamped) await page.addInitScript(() => {
      const callback = HTMLVideoElement.prototype.requestVideoFrameCallback
      HTMLVideoElement.prototype.requestVideoFrameCallback = function(handler) {
        // The loopback canvas sender has no absolute capture-time extension.
        // Supply fixture-owned capture evidence for the capable-direct branch.
        return callback.call(this, (now, metadata) => handler(now, {...metadata, captureTime:metadata.receiveTime}))
      }
    })
    if (mode === 'no-frame-callback') await page.addInitScript(() => { delete HTMLVideoElement.prototype.requestVideoFrameCallback })
    const errors = []
    page.on('pageerror',e => errors.push(e.message))
    if (jpeg || mode === 'capture-jpeg') await page.addInitScript(() => { delete window.VideoDecoder })
    if (ios) await page.addInitScript(ipad => {
      if (ipad) {
        // iPadOS can identify itself as a desktop Mac.
        Object.defineProperty(navigator, 'platform', {value:'MacIntel'})
        Object.defineProperty(navigator, 'maxTouchPoints', {value:5})
      }
      window.codecProbed = false
      VideoDecoder.isConfigSupported = async () => {
        window.codecProbed = true
        return {supported:true}
      }
    }, mode === 'ipad')
    await page.route(origin+'/**',route => {
      const path = new URL(route.request().url()).pathname
      const file = new URL('../../core/public'+(path==='/'?'/index.html':path),import.meta.url)
      return route.fulfill({body:readFileSync(file),contentType:path.endsWith('.js')?'text/javascript':path.endsWith('.css')?'text/css':'text/html'})
    })
    if (mode === 'invitation') {
      const tokens = []
      await page.routeWebSocket('wss://lead.example.com/ws', ws => ws.onMessage(raw => {
        tokens.push(JSON.parse(raw).token)
        ws.send(JSON.stringify({type:'waiting'}))
      }))
      await page.setViewportSize({width: 740, height: 350})
      await page.goto(origin)
      const input = page.getByRole('textbox', {name: '邀请链接'})
      const start = page.getByRole('button', {name: '开始连接'})
      const bounds = await start.boundingBox()
      assert(bounds.y >= 0 && bounds.y + bounds.height <= 350, 'connect button outside landscape viewport')
      const fragment = '/#/r/' + 'a'.repeat(43)
      await input.fill('https://other.example.com' + fragment)
      await start.click()
      await page.getByRole('alert').waitFor()
      assert.deepEqual(tokens, [])
      await input.fill(origin + fragment)
      await input.press('Enter')
      await page.getByText('等待手机确认').waitFor({timeout:3000})
      assert.equal(page.url(), origin + fragment)
      assert.deepEqual(tokens, ['a'.repeat(43)])
      assert.deepEqual(errors, [])
      console.log('Landscape invitation form and same-origin validation passed')
      await page.close()
      continue
    }
    if (mode === 'p2p' || mode === 'upgrade' || timestamped) {
      let linked, controls = [], upgraded = false, offer
      const settings = []
      let media, directTimer, directRequested = false, jpegRequested = false, relayExpected = lateDirect
      page.once('close', () => clearInterval(directTimer))
      const preview = frame(false)
      await page.routeWebSocket('wss://media.lead.example.com/video', ws => ws.onMessage(() => {
        media = ws
        page.evaluate(() => { window.relayOpened = true }).catch(() => {})
        keepFramesFresh(page, ws, preview)
      }))
      await page.routeWebSocket('wss://lead.example.com/ws', ws => {
        linked = ws
        ws.onMessage(async raw => {
          const m = JSON.parse(raw)
          if (m.token) {
            ws.send(JSON.stringify({type:'config',iceServers:[]}))
            ws.send(JSON.stringify(streamInfo(!lateDirect ? {width:320,height:160} : {})))
            offer = await page.evaluate(async () => {
              const pc = window.sender = new RTCPeerConnection({iceServers:[]})
              const canvas = document.createElement('canvas')
              canvas.width=320; canvas.height=160
              const stream = canvas.captureStream(10)
              pc.addTrack(stream.getVideoTracks()[0],stream)
              setInterval(() => {const c=canvas.getContext('2d'); c.fillStyle='red'; c.fillRect(0,0,320,160)},100)
              window.channel = pc.createDataChannel('control')
              window.frameChannel = pc.createDataChannel('video')
              window.commands = []
              window.commandMessages = []
              channel.onmessage = e => { const message = JSON.parse(e.data); commands.push(message.action); commandMessages.push(message) }
              await pc.setLocalDescription(await pc.createOffer())
              if (pc.iceGatheringState!=='complete') await new Promise(resolve => pc.onicegatheringstatechange = () => { if (pc.iceGatheringState==='complete') resolve() })
              return pc.localDescription.toJSON()
            })
            ws.send(JSON.stringify({type:'candidate', candidate:'invalid', sdpMid:'0', sdpMLineIndex:0}))
            if (!lateDirect) ws.send(JSON.stringify(offer))
          } else if (m.type==='answer') await page.evaluate(answer => sender.setRemoteDescription(answer),m)
          else if (m.type==='control-context-request') contextReply(ws)
          else if (m.type==='control') controls.push(m.action)
          else if (m.type==='quality-mode' || m.type==='control-permission-request') settings.push(m)
          else if (m.type==='direct') {
            upgraded = true
            if (m.frames) await page.evaluate(() => { window.timestampedConfirmed = true })
          }
          else if (m.type==='direct-frames') {
            directRequested = true
            ws.send(JSON.stringify(streamInfo({controlEnabled:true})))
            const packet = frame(jpegRequested)
            let sequence = 0
            const send = async () => {
              const current = Buffer.from(packet)
              current.writeUInt32BE(sequence++, 2)
              current.writeBigUInt64BE(BigInt(Math.floor(phoneNow() * 1000)), 6)
              await sendDirectFrame(page, current)
            }
            await send()
            directTimer = setInterval(() => send().catch(() => {}), 750)
          }
          else if (m.type==='relay') {
            if (!relayExpected) errors.push('unexpected relay')
            ws.send(JSON.stringify({type:'relay-ready',ticket:'preview',url:'wss://media.lead.example.com/video'}))
          }
          else if (m.type==='jpeg') {
            jpegRequested = true
            if (media && !directRequested) media.send(frame(true, 'blue', 2))
          }
          else if (m.type==='keyframe' && media && !directRequested) media.send(frame(true, 'lime', 4))
        })
      })
      await page.goto(origin+'/#/r/'+'a'.repeat(43))
      if (mode === 'capture-upgrade') {
        await expectColor(page, 0)
        linked.send(JSON.stringify(streamInfo({width:320,height:160})))
        linked.send(JSON.stringify(offer))
      }
      if (timestamped) {
        await page.waitForFunction(() => window.timestampedConfirmed, null, {timeout:12000})
        await expectColor(page, 0)
        await page.waitForFunction(() => frameChannel.readyState === 'open', null, {timeout:3000})
        await page.locator('[title="主页"]').click()
        await page.waitForFunction(() => commands.includes('home'), null, {timeout:3000})
        assert.equal(directRequested, true)
        assert.equal(upgraded, true)
        assert.equal(!!media, lateDirect)
        assert.deepEqual(controls, [])
        assert.deepEqual(await page.evaluate(() => commands), ['home'])
        const command = await page.evaluate(() => commandMessages[0])
        assert.equal(command.videoMode, 'direct-frames')
        assert(command.frameTimeUs > 0)
        assert.equal(command.frameAgeMs, undefined)
        if (mode === 'capture-metadata') {
          await expectPointerSwipe(page, 'direct-frames')
          assert.deepEqual(controls, [])
          relayExpected = true
          clearInterval(directTimer)
          await page.evaluate(() => frameChannel.close())
          await page.waitForFunction(() => window.relayOpened, null, {timeout:5000})
          await expectColor(page, 0)
          assert(media, 'closed direct video must recover through relay')
        }
        assert.deepEqual(errors, [])
        console.log(mode + ': timestamped WebRTC video and authorized direct control passed')
        await page.close()
        continue
      }
      if (mode === 'upgrade') {
        await expectColor(page, 0)
        linked.send(JSON.stringify(streamInfo({width:320,height:160})))
        linked.send(JSON.stringify(offer))
        await page.locator('canvas').waitFor({state:'hidden',timeout:10000})
      }
      await page.waitForFunction(() => document.querySelector('video')?.videoWidth>0 && window.channel?.readyState==='open',null,{timeout:12000})
      assert.equal(upgraded, mode === 'upgrade')
      await page.locator('[title="主页"]').click()
      assert.deepEqual(await page.evaluate(() => commands),[])
      assert.deepEqual(controls,[])
      if (mode === 'p2p') {
        await page.getByRole('button',{name:'申请控制'}).click()
        await page.getByText('等待手机授权').waitFor()
        await page.getByText('均衡').click()
        await page.getByText('高清').click()
        await page.getByText('等待手机授权').waitFor()
        assert.deepEqual(settings, [{type:'control-permission-request'}, {type:'quality-mode', mode:'quality'}])
      }
      linked.send(JSON.stringify({type:'control-permission-status',enabled:true,controlEpoch:'test-epoch'}))
      await page.getByText('控制权限已开启').waitFor({timeout:3000})
      // Dismissing settings over the video must consume the touch locally.
      await page.touchscreen.tap(195,384)
      await page.locator('[data-floating-panel="control"]').waitFor({state:'hidden'})
      await page.locator('[title="主页"]').click()
      await page.waitForFunction(() => commands.includes('home'),null,{timeout:3000})
      assert.deepEqual(await page.evaluate(() => commands),['home'])
      if (mode === 'p2p') {
        await expectPointerSwipe(page, 'direct')
        assert.deepEqual(controls, [])
      }
      if (mode === 'upgrade') {
        await page.locator('[title="连接监控"]').click()
        await page.getByText('操作未确认').waitFor({timeout:4000})
        await page.locator('[title="返回"]').click()
        assert.deepEqual(controls,[])
        linked.send(JSON.stringify({type:'control-ack',requestId:1,controlEpoch:'test-epoch',action:'home',result:'completed',ok:true}))
        await page.getByText('主页', {exact:true}).waitFor({timeout:3000})
        await page.locator('[title="返回"]').click()
        assert.deepEqual(controls,['back'])
        assert.deepEqual(await page.evaluate(() => commands),['home'])
      } else {
        relayExpected = true
        linked.send(JSON.stringify(streamInfo({forceRelay:true,controlEnabled:true})))
        await expectColor(page, 0)
        // A decoder can accept new input but stop producing frames after the first one.
        await page.evaluate(() => {
          VideoDecoder.prototype.decode = () => {}
          window.createImageBitmap = async () => { throw new DOMException('Unsupported bitmap', 'NotSupportedError') }
        })
        media.send(frame(false, 'blue', 1))
        await expectColor(page, 2)
        // The screen can become idle immediately after a damaged update.
        media.send(frame(true, 'lime', 3).subarray(0, 20))
        await expectColor(page, 1)
        console.log('WebRTC to relay, stalled H.264 and successive JPEG frames passed')
      }
      assert.deepEqual(errors,[])
      console.log(mode === 'upgrade' ? 'WSS preview, late WebRTC upgrade and ACK timeout passed' : 'WebRTC + authorized DataChannel passed')
      await page.close()
      continue
    }
    if (mode === 'expiry') {
      const start = Date.now()
      const minute = 60000
      const handshakes = []
      // Playwright's clock also mocks performance, hiding real reload navigations.
      await page.addInitScript(start => {
        Date.now = () => Number(localStorage.getItem('test-now')) || start
        if (!localStorage.getItem('test-now')) {
          // A new tab may inherit sessionStorage from its opener.
          sessionStorage.setItem('lead-resume:' + 'a'.repeat(43), JSON.stringify({resume:'copied',until:start + 60000}))
        }
      }, start)
      await page.routeWebSocket('wss://lead.example.com/ws', ws => ws.onMessage(raw => {
        const m = JSON.parse(raw)
        if (!m.token) return
        handshakes.push(m.resume)
        if (handshakes.length === 1) ws.send(JSON.stringify({type:'config',resume:'original',iceServers:[]}))
        else if (m.resume) ws.close({code:4001})
        else ws.send(JSON.stringify({type:'waiting'}))
      }))
      await page.goto(origin+'/#/r/'+'a'.repeat(43))
      await page.waitForFunction(() => JSON.parse(sessionStorage.getItem('lead-resume:' + 'a'.repeat(43)))?.resume === 'original', null, {timeout:3000})
      // The stream itself can be older than the reconnect window.
      for (const minutes of [20, 34, 36]) {
        await page.evaluate(now => localStorage.setItem('test-now', now), start + minutes * minute)
        await page.reload()
        const status = minutes < 35 ? '连接中断，正在重连' : '等待手机确认'
        await page.getByText(status).waitFor({timeout:3000})
      }
      assert.deepEqual(handshakes,[undefined,'original','original',undefined])
      assert.deepEqual(errors,[])
      console.log('Long session and fixed reconnect deadline across reloads passed')
      await page.close()
      continue
    }
    if (mode === 'h264') {
      await page.addInitScript(() => {
        for (const storage of ['localStorage','sessionStorage']) {
          Object.defineProperty(window, storage, {get() { throw new DOMException('Blocked', 'SecurityError') }})
        }
      })
    }
    const packet = frame(jpeg || ios)
    let requestedJpeg = false
    let main, media, attempts = 0
    const handshakes = []
    const controls = []
    await page.routeWebSocket('wss://lead.example.com/ws',ws => ws.onMessage(raw => {
      const m = JSON.parse(raw)
      if (m.token) {
        main = ws
        attempts++
        handshakes.push(m.resume)
        if (attempts > 1 && attempts <= 5 && m.resume !== 'session-test') {
          return ws.send(JSON.stringify({type:'error',message:'设备忙碌'}))
        }
        if (attempts > 5) return ws.send(JSON.stringify({type:'waiting'}))
        if (attempts === 2) return ws.close({code:4001})
        ws.send(JSON.stringify({type:'config',iceServers:[],resume:'session-test'}))
        ws.send(JSON.stringify(streamInfo({forceRelay:jpeg || ios,controlEnabled:attempts < 5})))
      }
      if (m.type==='control-context-request') contextReply(ws)
      if (m.type==='control') {
        controls.push(m.action)
        ws.send(JSON.stringify({type:'control-ack',requestId:m.requestId,controlEpoch:m.controlEpoch,action:m.action,result:'completed',ok:true}))
      }
      if (m.type==='relay') ws.send(JSON.stringify({type:'relay-ready',ticket:'test',url:'wss://media.lead.example.com/video'}))
      if (m.type==='jpeg') requestedJpeg = true
    }))
    await page.routeWebSocket('wss://media.lead.example.com/video',ws => ws.onMessage(() => {
      media = ws
      keepFramesFresh(page, ws, packet)
    }))
    await page.goto(origin+'/#/r/'+'a'.repeat(43))
    await expectColor(page, 0)
    assert.equal(requestedJpeg,jpeg || ios)
    if (ios) {
      assert.equal(await page.evaluate(() => window.codecProbed), false)
      await page.locator('[title="连接监控"]').click()
      await page.getByText('GOST WSS · JPEG').waitFor({timeout:3000})
      media.send(frame(true, 'blue', 1))
      await expectColor(page, 2)
      assert.deepEqual(errors,[])
      console.log(mode, 'selected JPEG despite advertised H.264 support and displayed successive frames')
      await page.close()
      continue
    }
    if (jpeg) {
      // Refresh while the old socket is still being released (4001).
      await page.reload()
      await page.getByText(/连接中断，正在重连|设备忙碌/).waitFor({timeout:3000})
      assert.equal(handshakes[1], 'session-test', 'reload lost the approved session')
      await page.getByText('连接中断，正在重连').waitFor({timeout:3000})
      await page.locator('[title="主页"]').click()
      assert.deepEqual(controls,[])
      await page.waitForFunction(() => document.querySelector('canvas').getContext('2d').getImageData(50,50,1,1).data[0]>180, null,{timeout:10000})
      assert.equal(attempts,3)
      await page.locator('[title="主页"]').click()
      await page.locator('[title="连接监控"]').click()
      await page.getByText('主页', {exact:true}).waitFor({timeout:3000})
      await page.locator('[title="连接监控"]').click()
      assert.deepEqual(controls,['home'])
      await main.close({code:1011})
      await page.getByText('连接中断，正在重连').waitFor({timeout:3000})
      await page.getByRole('status').waitFor({state:'hidden',timeout:10000})
      assert.equal(attempts,4)
      // Refresh again while reconnecting. Control was revoked on the phone.
      await main.close({code:1011})
      await page.getByText('连接中断，正在重连').waitFor({timeout:3000})
      await page.reload()
      await page.getByRole('status').waitFor({state:'hidden',timeout:10000})
      assert.equal(attempts,5)
      await page.locator('[title="控制设置"]').click()
      await page.getByText('申请控制', {exact:true}).waitFor({timeout:3000})
      await page.locator('[title="主页"]').click()
      assert.deepEqual(controls,['home'])
      await main.close({code:4000})
      await page.getByText('协助已结束').waitFor({timeout:3000})
      await page.reload()
      await page.getByText('等待手机确认').waitFor({timeout:3000})
      assert.equal(handshakes[5], undefined, 'stopped session survived reload')
      console.log('Reload, signaling reconnect, permission restore, revocation and stop passed')
    }
    assert.deepEqual(errors,[])
    console.log(jpeg?'JPEG fallback passed':'H.264 WebCodecs passed')
    await page.close()
  }
} finally {await browser.close()}
