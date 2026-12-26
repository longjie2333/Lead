import { useRef, useState } from 'react'
import { Icon } from './Icon.jsx'

export function inviteToken(hash) {
  return hash.match(/^#\/r\/([A-Za-z0-9_-]{43})$/)?.[1]
}

export function SessionScreen({ title, hint, busy = false, children }) {
  return (
    <section className="flex min-h-0 flex-1 flex-col">
      <div className="flex flex-1 flex-col overflow-y-auto overscroll-contain">
        <div className="session-content m-auto flex w-full max-w-[520px] flex-col items-center gap-[36px] p-[16px] text-center">
          <div aria-hidden="true" className="session-icon grid size-[168px] place-items-center rounded-full bg-primary/5">
            <div className="relative grid size-[136px] place-items-center rounded-full bg-primary/10">
              {busy && (
                <div className="absolute inset-0 animate-spin rounded-full border-[3px] border-transparent border-r-primary border-t-primary" />
              )}
              <div className="grid size-[104px] place-items-center rounded-full bg-gradient-to-b from-primary-container to-primary text-white">
                <Icon name="ScreenMirroring" className="size-[56px]" />
              </div>
            </div>
          </div>
          <div role="status">
            <h1 className="text-headline font-semibold">{title}</h1>
            {hint && <p className="mt-2.5 text-hint text-summary">{hint}</p>}
          </div>
          {children}
        </div>
      </div>
    </section>
  )
}

export function Invitation({ onConnect }) {
  const input = useRef(null)
  const [link, setLink] = useState('')
  const [error, setError] = useState(location.hash ? '请打开完整邀请链接' : '')

  function changeLink(value) {
    setLink(value)
    setError('')
  }

  async function paste() {
    try {
      const text = await navigator.clipboard.readText()
      changeLink(text.trim())
    } catch {
      setError('请在输入框内手动粘贴邀请链接')
    }
    input.current?.focus()
  }

  function connect(event) {
    event.preventDefault()
    let url
    try { url = new URL(link.trim()) } catch {}
    const token = url && inviteToken(url.hash)
    if (!token || url.pathname !== '/' || url.username || url.password) {
      setError('请粘贴完整的邀请链接')
    } else if (url.origin !== location.origin) {
      setError('链接来自其他设备，请在浏览器地址栏直接打开')
    } else {
      onConnect(token)
      return
    }
    input.current.focus()
  }

  return (
    <SessionScreen title="远程协助" hint="对方确认后即可查看手机屏幕">
      <form className="w-full" onSubmit={connect}>
        <div className="flex min-h-[60px] items-center gap-[12px] rounded-2xl bg-card pl-[16px] pr-[8px] focus-within:ring-2 focus-within:ring-primary">
          <Icon name="Link" className="size-[24px] shrink-0 text-primary" />
          <input
            ref={input}
            aria-label="邀请链接"
            aria-invalid={!!error}
            aria-describedby={error ? 'link-error' : undefined}
            placeholder="邀请链接"
            className="min-w-0 flex-1 bg-transparent py-[16px] text-main caret-primary outline-none placeholder:text-summary"
            autoComplete="off"
            autoCapitalize="none"
            spellCheck={false}
            inputMode="url"
            enterKeyHint="go"
            value={link}
            onChange={event => changeLink(event.target.value)}
          />
          {link ? (
            <button type="button" className="icon-button text-summary" aria-label="清空" onClick={() => {
              changeLink('')
              input.current.focus()
            }}>
              <Icon name="Close" className="size-[20px]" />
            </button>
          ) : (
            <button type="button" className="icon-button text-primary" title="粘贴" aria-label="粘贴" onClick={paste}>
              <Icon name="Paste" />
            </button>
          )}
        </div>
        {error && <p id="link-error" role="alert" className="mt-2 px-4 text-left text-sm text-error">{error}</p>}
        <button type="submit" className="text-button mt-[16px] min-h-[54px]">开始连接</button>
      </form>
    </SessionScreen>
  )
}
