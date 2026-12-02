import { createApp } from 'vue'
import './style.css'
import App from './App.vue'
import { router } from './router'
import { requestPersistentStorage } from './db'

// 请求浏览器将本站点存储标记为持久化，降低被自动回收概率
void requestPersistentStorage()

createApp(App).use(router).mount('#app')
