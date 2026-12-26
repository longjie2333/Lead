import { useEffect, useRef, useState } from 'react'
import { qualityOptions } from '../session.js'
import { Icon } from './Icon.jsx'

function Monitor({ view }) {
  const metrics = [
    ['状态', view.status],
    ['输入', view.controlStatus],
    ['延时', view.latency],
    ['线路', view.routeMode],
    [view.relay ? '直连' : '候选', view.routeDetail],
  ]
  return (
    <dl
      data-floating-panel="status"
      aria-label="连接监控"
      className="absolute left-[12px] top-[12px] max-h-[calc(100%-100px)] max-w-[calc(100%-24px)] overflow-auto rounded-2xl bg-card px-[16px] py-[8px] text-sm shadow-toolbar"
    >
      {metrics.map(([label, value]) => (
        <div key={label} className="flex justify-between gap-5 py-1">
          <dt className="shrink-0 text-summary">{label}</dt>
          <dd className="min-w-0 break-words text-right tabular-nums">{value}</dd>
        </div>
      ))}
    </dl>
  )
}

function ToolButton({ title, children, ...props }) {
  return (
    <button type="button" className="icon-button" title={title} aria-label={title} {...props}>
      {children}
    </button>
  )
}

function QualityList({ selected, onSelect }) {
  return (
    <div role="group" aria-label="画质" className="w-[200px] max-w-full py-2">
      {Object.entries(qualityOptions).map(([mode, label]) => (
        <button
          key={mode}
          type="button"
          className="list-row flex min-h-12 w-full items-center justify-between px-5 py-3 font-medium aria-pressed:text-primary"
          aria-pressed={selected === mode}
          autoFocus={selected === mode}
          onClick={() => onSelect(mode)}
        >
          {label}
          {selected === mode && <Icon name="Check" className="size-5" />}
        </button>
      ))}
    </div>
  )
}

function ControlSettings({ view, session, onQuality }) {
  const { controlEnabled, controlPending, qualityMode } = view
  let label = '申请控制'
  if (controlPending) label = '等待手机授权'
  if (controlEnabled) label = '控制权限已开启'

  return (
    <div className="w-[312px] max-w-full p-[12px]">
      <button
        type="button"
        autoFocus
        className="list-row mb-2 flex min-h-14 w-full items-center justify-between rounded-2xl px-3 text-main font-medium"
        onClick={onQuality}
      >
        画质
        <span className="flex items-center gap-2 text-sm font-normal text-summary">
          {qualityOptions[qualityMode]}
          <Icon name="ArrowUpDown" className="h-4 w-2.5" />
        </span>
      </button>
      <button
        type="button"
        className="text-button"
        disabled={controlEnabled || controlPending}
        aria-live="polite"
        onClick={() => session.current.requestControlPermission()}
      >
        {controlEnabled && <Icon name="Check" className="size-[20px] shrink-0" />}
        {label}
      </button>
    </div>
  )
}

export function ViewerControls({ view, session }) {
  const [monitor, setMonitor] = useState(false)
  const [panel, setPanel] = useState(null)
  const settingsButton = useRef(null)

  function closePanel() {
    setPanel(null)
    settingsButton.current?.focus()
  }

  useEffect(() => {
    function handleKeydown(event) {
      if (event.defaultPrevented || event.repeat) return
      if (event.key === 'Escape' && panel) {
        if (panel === 'quality') setPanel('control')
        else closePanel()
        return
      }
      if (event.key === 'Escape') session.current.sendControl({ action: 'back' })
      if (event.ctrlKey && event.key.toLowerCase() === 'h') session.current.sendControl({ action: 'home' })
      if (event.ctrlKey && event.key.toLowerCase() === 'r') session.current.sendControl({ action: 'recents' })
    }
    window.addEventListener('keydown', handleKeydown)
    return () => window.removeEventListener('keydown', handleKeydown)
  }, [panel, session])

  function navigate(action) {
    if (!view.visible) return
    if (!view.controlEnabled) {
      setPanel('control')
      return
    }
    setPanel(null)
    session.current.sendControl({ action })
  }

  return (
    <>
      {monitor && !panel && <Monitor view={view} />}
      {panel && (
        <div className="absolute inset-0 flex items-end justify-center px-[12px] pb-[76px] pt-2" onClick={closePanel}>
          <div
            className="popup max-h-full max-w-full"
            data-floating-panel="control"
            onClick={event => event.stopPropagation()}
          >
            {panel === 'quality' ? (
              <QualityList selected={view.qualityMode} onSelect={mode => {
                session.current.setQualityMode(mode)
                setPanel('control')
              }} />
            ) : (
              <ControlSettings view={view} session={session} onQuality={() => setPanel('quality')} />
            )}
          </div>
        </div>
      )}
      <nav
        aria-label="系统导航"
        className="relative mx-auto my-[8px] flex h-[60px] w-[312px] max-w-[calc(100%-24px)] shrink-0 items-center justify-between rounded-full bg-card px-[8px] shadow-toolbar"
      >
        <ToolButton title="连接监控" aria-expanded={monitor} onClick={() => {
          setPanel(null)
          setMonitor(!monitor)
        }}>
          <Icon name="Info" />
        </ToolButton>
        <div className="divider h-6 w-px bg-divider" />
        <div className={`flex items-center gap-[8px] ${view.controlEnabled ? '' : 'text-summary'}`}>
          <ToolButton title="返回" onClick={() => navigate('back')}>
            <Icon name="ChevronBackward" className="size-[20px]" />
          </ToolButton>
          <ToolButton title="主页" onClick={() => navigate('home')}>
            <span className="size-[18px] rounded-full border-2 border-current" />
          </ToolButton>
          <ToolButton title="后台" onClick={() => navigate('recents')}>
            <span className="size-[17px] rounded-[5px] border-2 border-current" />
          </ToolButton>
        </div>
        <div className="divider h-6 w-px bg-divider" />
        <ToolButton
          ref={settingsButton}
          title="控制设置"
          aria-expanded={!!panel}
          disabled={!view.visible}
          onClick={() => setPanel(panel ? null : 'control')}
        >
          <Icon name="Settings" />
        </ToolButton>
      </nav>
    </>
  )
}
