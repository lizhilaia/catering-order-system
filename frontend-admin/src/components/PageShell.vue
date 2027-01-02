<script setup lang="ts">
import type { Component } from 'vue'

/**
 * 页面骨架：统一「标题 + 副标题 + 右侧操作区 + 内容区」。
 *
 * 取代原先 6 个列表页各自复制一份的 .page-header（flex + font-weight: 600），
 * 让页面标题的字号、间距、副标题样式全站一致。
 *
 * I-26：标题 18px/600，不再渲染左侧装饰 icon（icon prop 保留仅为兼容既有调用方，
 * 不渲染可避免逐个改 10 个调用方）；subtitle 只保留有口径/范围/权限约束的说明，
 * 纯功能复述型文案由调用方去掉。
 *
 * 插槽：
 *   - #actions：右上角操作区（门店切换、新增按钮等）
 *   - 默认：页面主体
 */
interface Props {
  title: string
  /** 标题下方的说明文字，只写口径 / 范围 / 权限约束，不写功能复述 */
  subtitle?: string
  /** 历史兼容：标题左侧图标，I-26 起不再渲染 */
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
        <h1 class="page-title">{{ title }}</h1>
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
  gap: 12px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}

.page-head-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.page-title {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.4;
  color: #1f2329;
}

.page-subtitle {
  margin: 0;
  font-size: 12px;
  color: #646a73;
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
  gap: 12px;
  min-width: 0;
}
</style>
