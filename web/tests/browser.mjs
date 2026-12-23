// Run after vite build. Requires Playwright Core, a Chromium executable and ffmpeg.
import { readFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { createRequire } from 'node:module'
import assert from 'node:assert/strict'
import { unpack } from '../src/relay.js'
const { chromium } = createRequire(import.meta.url)('playwright-core')
const browser = await chromium.launch({executablePath:process.env.BROWSER_BIN, headless:true})
const origin = 'https://lead.example.com'
const frame = (jpeg) => {
  const args = jpeg ? ['-f','mjpeg'] : ['-c:v','libx264','-profile:v','baseline','-level','4.0','-f','h264']
  const data = execFileSync(process.env.FFMPEG_BIN || 'ffmpeg',['-loglevel','error','-f','lavfi','-i','color=c=red:s=128x96','-frames:v','1',...args,'pipe:1'])
  const header = Buffer.alloc(18)
  header[0] = jpeg ? 2 : 1
  header[1] = 1
  header.writeUInt16BE(128,14)
  header.writeUInt16BE(96,16)
  const packet = Buffer.concat([header,data])
  assert.equal(unpack(new Uint8Array(packet).buffer).width,128)
  return packet
}
try {
  for (const mode of ["p2p","h264","jpeg"]) {
    const jpeg = mode === "jpeg"
    const page = await browser.newPage({viewport:{width:390,height:844},hasTouch:true})
    const errors = []
    page.on('pageerror',e => errors.push(e.message))
    if (jpeg) await page.addInitScript(() => { delete window.VideoDecoder })
    await page.route(origin+'/**',route => {
      const path = new URL(route.request().url()).pathname
      const file = new URL('../../core/public'+(path==='/'?'/index.html':path),import.meta.url)
      return route.fulfill({body:readFileSync(file),contentType:path.endsWith('.js')?'text/javascript':path.endsWith('.css')?'text/css':'text/html'})
    })
    if (mode === 'p2p') {
      let linked, controls = []
      await page.routeWebSocket('wss://lead.example.com/ws', ws => {
        linked = ws
        ws.onMessage(async raw => {
          const m = JSON.parse(raw)
          if (m.token) {
            ws.send(JSON.stringify({type:'config',iceServers:[]}))
            const offer = await page.evaluate(async () => {
              const pc = window.sender = new RTCPeerConnection({iceServers:[]})
              const canvas = document.createElement('canvas')
              canvas.width=320; canvas.height=160
              const stream = canvas.captureStream(10)
              pc.addTrack(stream.getVideoTracks()[0],stream)
              setInterval(() => {const c=canvas.getContext('2d'); c.fillStyle='red'; c.fillRect(0,0,320,160)},100)
              window.channel = pc.createDataChannel('control')
              window.commands = []
              channel.onmessage = e => commands.push(JSON.parse(e.data).action)
              await pc.setLocalDescription(await pc.createOffer())
              if (pc.iceGatheringState!=='complete') await new Promise(resolve => pc.onicegatheringstatechange = () => { if (pc.iceGatheringState==='complete') resolve() })
              return pc.localDescription.toJSON()
            })
            ws.send(JSON.stringify(offer))
          } else if (m.type==='answer') await page.evaluate(answer => sender.setRemoteDescription(answer),m)
          else if (m.type==='control') controls.push(m.action)
          else if (m.type==='relay') errors.push('unexpected relay')
        })
      })
      await page.goto(origin+'/#/r/'+'a'.repeat(43))
      await page.waitForFunction(() => document.querySelector('video')?.videoWidth>0 && window.channel?.readyState==='open',null,{timeout:12000})
      await page.locator('[title="主页"]').click()
      assert.deepEqual(await page.evaluate(() => commands),[])
      assert.deepEqual(controls,[])
      linked.send(JSON.stringify({type:'control-permission-status',enabled:true}))
      await page.locator('[title="主页"]').click()
      await page.waitForFunction(() => commands.includes('home'),null,{timeout:3000})
      assert.deepEqual(errors,[])
      console.log('WebRTC + authorized DataChannel passed')
      await page.close()
      continue
    }
    const packet = frame(jpeg)
    let requestedJpeg = false
    await page.routeWebSocket('wss://lead.example.com/ws',ws => ws.onMessage(raw => {
      const m = JSON.parse(raw)
      if (m.token) {
        ws.send(JSON.stringify({type:'config',iceServers:[]}))
        ws.send(JSON.stringify({type:'stream-info',forceRelay:jpeg}))
      }
      if (m.type==='relay') ws.send(JSON.stringify({type:'relay-ready',ticket:'test',url:'wss://media.lead.example.com/video'}))
      if (m.type==='jpeg') requestedJpeg = true
    }))
    await page.routeWebSocket('wss://media.lead.example.com/video',ws => ws.onMessage(() => ws.send(packet)))
    await page.goto(origin+'/#/r/'+'a'.repeat(43))
    await page.waitForFunction(() => document.querySelector('canvas')?.getContext('2d').getImageData(50,50,1,1).data[0]>180, null,{timeout:10000})
    assert.equal(requestedJpeg,jpeg)
    assert.deepEqual(errors,[])
    console.log(jpeg?'JPEG fallback passed':'H.264 WebCodecs passed')
    await page.close()
  }
} finally {await browser.close()}
