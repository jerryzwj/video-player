import { createApp } from 'vue'
import './style.css'
import App from './App.vue'
import { router } from './router'
import { requestPersistentStorage } from './db'
import { applyTheme } from './store/theme'

// 挂载前先落主题，避免首屏闪一下默认配色
applyTheme()

// 请求浏览器将本站点存储标记为持久化，降低被自动回收概率
void requestPersistentStorage()

createApp(App).use(router).mount('#app')