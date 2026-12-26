import { createRoot } from 'react-dom/client'
import RemoteViewer from './components/RemoteViewer.jsx'
import './assets/main.css'

if ('serviceWorker' in navigator) {
  navigator.serviceWorker.getRegistration().then(reg => {
    if (reg?.active?.scriptURL.endsWith('/lead-sw.js')) return reg.unregister()
  }).catch(() => {})
}
createRoot(document.getElementById('app')).render(<RemoteViewer />)
