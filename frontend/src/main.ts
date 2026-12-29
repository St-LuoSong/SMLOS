import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import 'vue-element-plus-x/styles/index.css'
import 'katex/dist/katex.min.css'

import '@/styles/tokens.css'
import '@/styles/themes.css'
import '@/styles/common.css'
import '@/styles/dark-overrides.css'
import '@/styles/global.css'
import '@/styles/desktop-subpages.css'

import App from './App.vue'
import { router } from './router'
import { useThemeStore } from './stores/theme'
import { installScrollbarHotzone } from './utils/scrollbarHotzone'

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)
app.use(ElementPlus)

useThemeStore(pinia).init()
installScrollbarHotzone()

app.mount('#app')
