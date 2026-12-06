import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vitest/config'

/**
 * 前端单测配置（I-17 优化）。
 *
 * 只测「纯逻辑」——store 状态机、格式化、合并算法；不测 .vue 渲染，
 * 因此不需要 jsdom / @vue/test-utils，也不新增浏览器环境依赖。
 */
export default defineConfig({
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  test: {
    environment: 'node',
    include: ['tests/**/*.spec.ts']
  }
})