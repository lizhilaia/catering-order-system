import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'


/**
 * 模板组件 → Element Plus 深路径（41 个组件落在 28 个目录）。
 *
 * 为什么不直接用 ElementPlusResolver：它注入的是 `import { ElButton } from 'element-plus/es'`，
 * 而该主入口是 91 个组件的 re-export，实测 rollup 无法摇树（构建后 vendor 仍 924 KB，与全量一致）。
 * 改为逐组件深路径后，未使用的组件不再进入依赖图。
 */
const EP_COMPONENT_PATHS: Record<string, string> = {
  ElButton: 'element-plus/es/components/button/index',
  ElCard: 'element-plus/es/components/card/index',
  ElForm: 'element-plus/es/components/form/index',
  ElFormItem: 'element-plus/es/components/form/index',
  ElInput: 'element-plus/es/components/input/index',
  ElResult: 'element-plus/es/components/result/index',
  ElSelect: 'element-plus/es/components/select/index',
  ElOption: 'element-plus/es/components/select/index',
  ElTable: 'element-plus/es/components/table/index',
  ElTableColumn: 'element-plus/es/components/table/index',
  ElPagination: 'element-plus/es/components/pagination/index',
  ElDialog: 'element-plus/es/components/dialog/index',
  ElDrawer: 'element-plus/es/components/drawer/index',
  ElTabs: 'element-plus/es/components/tabs/index',
  ElTabPane: 'element-plus/es/components/tabs/index',
  ElTag: 'element-plus/es/components/tag/index',
  ElUpload: 'element-plus/es/components/upload/index',
  ElImage: 'element-plus/es/components/image/index',
  ElSwitch: 'element-plus/es/components/switch/index',
  ElEmpty: 'element-plus/es/components/empty/index',
  ElDivider: 'element-plus/es/components/divider/index',
  ElDatePicker: 'element-plus/es/components/date-picker/index',
  ElDescriptions: 'element-plus/es/components/descriptions/index',
  ElDescriptionsItem: 'element-plus/es/components/descriptions/index',
  ElMenu: 'element-plus/es/components/menu/index',
  ElMenuItem: 'element-plus/es/components/menu/index',
  ElContainer: 'element-plus/es/components/container/index',
  ElAside: 'element-plus/es/components/container/index',
  ElHeader: 'element-plus/es/components/container/index',
  ElMain: 'element-plus/es/components/container/index',
  ElCheckbox: 'element-plus/es/components/checkbox/index',
  ElCheckboxGroup: 'element-plus/es/components/checkbox/index',
  ElRadioGroup: 'element-plus/es/components/radio/index',
  ElRadioButton: 'element-plus/es/components/radio/index',
  ElCollapse: 'element-plus/es/components/collapse/index',
  ElCollapseItem: 'element-plus/es/components/collapse/index',
  ElInputNumber: 'element-plus/es/components/input-number/index',
  ElIcon: 'element-plus/es/components/icon/index',
  ElTooltip: 'element-plus/es/components/tooltip/index',
  ElDropdown: 'element-plus/es/components/dropdown/index',
  ElDropdownItem: 'element-plus/es/components/dropdown/index'
}

/**
 * 组件入口目录与样式目录不一致的例外（I-26 根因修复）：
 * ElRadioButton 的组件入口在 radio/（radio/index.mjs 导出 ElRadioButton），
 * 但按钮专属样式在 radio-button/style/css（theme-chalk/el-radio-button.css）。
 * 此前按 from 推导只会引入 radio/style/css，全站 el-radio-button 因此没有按钮样式。
 */
const EP_STYLE_DIR_OVERRIDES: Record<string, string> = {
  ElRadioButton: 'radio-button'
}

/** 按需 resolver：组件与样式都走深路径；未登记的组件不自动导入（宁可构建报错也不静默拉全量）。 */
function elementPlusDeepResolver() {
  return {
    type: 'component' as const,
    resolve(name: string) {
      const from = EP_COMPONENT_PATHS[name]
      if (!from) {
        return undefined
      }
      const dir = EP_STYLE_DIR_OVERRIDES[name] ?? from.slice('element-plus/es/components/'.length).replace('/index', '')
      return { name, from, sideEffects: `element-plus/es/components/${dir}/style/css` }
    }
  }
}
export default defineConfig({
  plugins: [
    vue(),
    // Element Plus 按需：模板里的 el-* 自动注册并只引入用到的样式。
    // dts 放进 src/ 才能被 tsconfig include 覆盖到。
    Components({
      // 不生成 d.ts：深路径类型会让 el-table 插槽丢失泛型；全局类型改用 element-plus/global（仅类型，不影响打包）
      dts: false,
      // v-loading 指令不在自动导入范围：main.ts 用深路径手动注册
      resolvers: [elementPlusDeepResolver()]

    })
  ],
  // dev 期预构建 Element Plus：深路径按需后，vite 每发现一个新的 components/xxx
  // 都会重新 optimize 并触发一次页面重载（表现为「首次进入某页报 dynamic import 失败」）。
  // 这里一次性纳入，仅影响 dev 预热速度，不改变生产产物。
  optimizeDeps: {
    include: ['element-plus']
  },
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true
      },
      // I-08 推送通道：浏览器连同源 /ws/push，由 vite 转发到后端（ws: true 才会升级协议）。
      // 这样 Origin 仍是 http://localhost:5173，正好在 OriginPolicy 白名单里。
      '/ws': {
        target: 'ws://localhost:8080',
        ws: true,
        changeOrigin: true
      }
    }
  },
  build: {
    // 第三方库单独成块：业务代码改动不再让 1 MB 级的 vendor 缓存失效。
    // 与「零新增依赖」不冲突，纯构建期配置。
    rollupOptions: {
      output: {
        // 用函数形式只分组「实际进入依赖图」的模块：
        // 写成 { 'element-plus': ['element-plus'] } 会解析入口并拉入全部导出，破坏按需引入。
        manualChunks(id: string) {
          if (id.includes('node_modules/element-plus')) {
            return 'element-plus'
          }
          // 图标库单独成块：只用到十来个图标，不该让业务 chunk 跟着图标库一起失效
          if (id.includes('node_modules/@element-plus/icons-vue')) {
            return 'element-plus-icons'
          }
          if (/node_modules[\\/](vue|@vue|vue-router|pinia)[\\/]/.test(id)) {
            return 'vue'
          }
          return undefined
        }
      }
    }
  }
})