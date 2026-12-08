<script setup lang="ts">
import type { Component } from 'vue'

/**
 * 页面骨架：统一「标题 + 副标题 + 右侧操作区 + 内容区」。
 *
 * 取代原先 6 个列表页各自复制一份的 .page-header（flex + font-weight: 600），
 * 让页面标题的字号、间距、副标题样式全站一致。
 *
 * 插槽：
 *   - #actions：右上角操作区（门店切换、新增按钮等）
 *   - 默认：页面主体
 */
interface Props {
  title: string
  /** 标题下方的说明文字，一句话讲清这页管什么 */
  subtitle?: string
  /** 标题左侧图标，传入 @element-plus/icons-vue 的组件 */
  icon?: Component
}

withDefaults(defineProps<Props>(), {
  subtitle: '',
  icon: undefined
})
</script>

<template>
  <section class="page-shell">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-title">
          <el-icon v-if="icon" class="page-title-icon"><component :is="icon" /></el-icon>
          {{ title }}
        </h1>
        <p v-if="subtitle" class="page-subtitle">{{ subtitle }}</p>
      </div>
      <div class="page-actions">
        <slot name="actions" />
      </div>
    </header>

    <div class="page-body">
      <slot />
    </div>
  </section>
</template>

<style scoped>
.page-shell {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}

.page-head-main {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.page-title {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin: 0;
  font-size: var(--text-lg);
  font-weight: 600;
  line-height: 1.4;
  color: var(--el-text-color-primary);
}

.page-title-icon {
  font-size: var(--text-lg);
  color: var(--el-color-primary);
}

.page-subtitle {
  margin: 0;
  font-size: var(--text-xs);
  color: var(--el-text-color-secondary);
}

.page-actions {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-shrink: 0;
}

.page-body {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  min-width: 0;
}
</style>
