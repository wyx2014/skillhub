import { createApp } from 'vue'
import App from './App.vue'
import router from './router.ts'
import './styles.css'
import './plugins.css'
import { initI18n } from './lib/i18n'

initI18n()
const app = createApp(App)
app.use(router)
app.mount('#app')
