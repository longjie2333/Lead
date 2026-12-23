import { createApp } from 'vue'
import RemoteViewer from './components/RemoteViewer.vue'
import './assets/main.css'

if ('serviceWorker' in navigator) {
  navigator.serviceWorker.getRegistration().then(reg => {
    if (reg?.active?.scriptURL.endsWith('/lead-sw.js')) return reg.unregister()
  }).catch(() => {})
}
createApp(RemoteViewer).mount('#app')
