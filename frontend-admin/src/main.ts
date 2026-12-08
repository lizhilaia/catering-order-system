import { createApp } from 'vue'
import { createPinia } from 'pinia'
// 模板组件由 unplugin-vue-components 按需注册；这里只补函数式 API 与指令的样式。
// 全量 element-plus/dist/index.css（364 KB）已移除。
import 'element-plus/theme-chalk/el-message.css'
import 'element-plus/theme-chalk/el-message-box.css'
import 'element-plus/theme-chalk/el-loading.css'
// 设计 token 与全局基础样式：放在 element-plus 样式之后引入；
// tokens.css 用 html:root 覆盖主色，特异性高于 base.css 的 :root，不依赖注入顺序。
import './styles/tokens.css'
import './styles/base.css'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from './api/http'

const app = createApp(App)

app.use(createPinia())
// v-loading 指令：深路径注册，避免引入整包
app.directive('loading', ElLoadingDirective)
app.use(router)

// 令牌失效时清状态并回登录页，保留当前地址便于登录后跳回
setUnauthorizedHandler(() => {
  if (router.currentRoute.value.path !== '/login') {
    router.replace({ path: '/login', query: { redirect: router.currentRoute.value.fullPath } })
  }
})

/**
 * 全局兜底：组件渲染/生命周期异常与未处理的 Promise 拒绝。
 *
 * 只记录不弹提示——接口错误已由 http 拦截器统一提示，这里再弹会重复；
 * 记录下来的目的是让「白屏 / 按钮无反应」有据可查，而不是静默丢失。
 * dev 构建额外暴露 window.__appErrors，供证据脚本断言（生产构建被摇树删除）。
 */
const appErrors: unknown[] = []

app.config.errorHandler = (error, _instance, info) => {
  appErrors.push(error)
  console.error('[app] 组件异常', info, error)
}

window.addEventListener('unhandledrejection', (event) => {
  appErrors.push(event.reason)
  console.error('[app] 未处理的 Promise 拒绝', event.reason)
})

if (import.meta.env.DEV) {
  ;(window as unknown as Record<string, unknown>).__appErrors = () => appErrors
}

app.mount('#app')