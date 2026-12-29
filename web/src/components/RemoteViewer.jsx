import { useEffect, useRef, useState } from 'react'
import { initialView, startSession } from '../session.js'
import { Invitation, inviteToken, SessionScreen } from './SessionScreen.jsx'
import { ViewerControls } from './ViewerControls.jsx'

export default function RemoteViewer() {
  const [token, setToken] = useState(() => inviteToken(location.hash))

  useEffect(() => {
    const readInvitation = () => setToken(inviteToken(location.hash))
    window.addEventListener('hashchange', readInvitation)
    return () => window.removeEventListener('hashchange', readInvitation)
  }, [])

  function openInvitation(nextToken) {
    history.replaceState(null, '', nextToken ? '/#/r/' + nextToken : '/')
    setToken(nextToken)
  }

  return (
    <main className="relative flex h-full min-w-0 flex-col overflow-hidden">
      {token
        ? <Session key={token} token={token} onReturn={() => openInvitation(null)} />
        : <Invitation onConnect={openInvitation} />}
    </main>
  )
}

function Session({ token, onReturn }) {
  const video = useRef(null)
  const canvas = useRef(null)
  const layer = useRef(null)
  const session = useRef(null)
  const [view, setView] = useState(initialView)

  useEffect(() => {
    session.current = startSession(token, {
      video: video.current,
      canvas: canvas.current,
      layer: layer.current,
    }, setView)
    return () => session.current.dispose()
  }, [token])

  return (
    <>
      <div className={view.visible ? 'relative min-h-0 flex-1 select-none' : 'invisible absolute inset-0'}>
        <video
          ref={video}
          aria-label="手机屏幕"
          className="block size-full object-contain"
          autoPlay
          playsInline
          muted
        />
        <canvas
          ref={canvas}
          aria-label="手机屏幕"
          hidden={!view.relay && !view.directCanvas}
          className="absolute inset-0 size-full object-contain"
        />
        <div
          ref={layer}
          data-channel={view.controlChannelLabel}
          className="absolute inset-0 touch-none cursor-crosshair [-webkit-touch-callout:none]"
        />
      </div>
      {!view.visible && (
        <SessionScreen
          title={view.status}
          busy={!view.ended}
          hint={view.status === '等待手机确认' && '请对方在 Lead 中允许共享屏幕'}
        >
          {view.ended && (
            <button type="button" className="text-button" onClick={onReturn}>返回</button>
          )}
        </SessionScreen>
      )}
      {(view.visible || view.reconnecting) && (
        <ViewerControls key={view.visible} view={view} session={session} />
      )}
    </>
  )
}
