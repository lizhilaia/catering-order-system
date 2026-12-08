<script setup lang="ts">
import type { Component } from 'vue'

/**
 * 指标卡：概览页与报表页顶部的数字块。
 *
 * tone 只改图标块与数值的色调，不改卡片底色——避免整页出现五颜六色的色块。
 * 语义色统一取 tokens.css 的 --status-*，不再各页写 hex。
 */
interface Props {
  label: string
  value: string | number
  /** 数值下方的小字：口径说明或单位 */
  hint?: string
  tone?: 'primary' | 'success' | 'warning' | 'danger' | 'info'
  icon?: Component
}

withDefaults(defineProps<Props>(), {
  hint: '',
  tone: 'primary',
  icon: undefined
})
</script>

<template>
  <div class="stat-card" :class="`tone-${tone}`">
    <div v-if="icon" class="stat-icon">
      <el-icon><component :is="icon" /></el-icon>
    </div>
    <div class="stat-body">
      <span class="stat-label">{{ label }}</span>
      <strong class="stat-value tabular-nums">{{ value }}</strong>
      <span v-if="hint" class="stat-hint">{{ hint }}</span>
    </div>
  </div>
</template>

<style scoped>
.stat-card {
  --tone-fg: var(--el-color-primary);
  --tone-bg: var(--el-color-primary-light-9);

  display: flex;
  align-items: center;
  gap: var(--space-4);
  padding: var(--space-4) var(--space-5);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-xs);
  transition: box-shadow var(--el-transition-duration-fast, 0.2s) ease;
}

.stat-card:hover {
  box-shadow: var(--shadow-sm);
}

.tone-success {
  --tone-fg: var(--status-success-fg);
  --tone-bg: var(--status-success-bg);
}

.tone-warning {
  --tone-fg: var(--status-warning-fg);
  --tone-bg: var(--status-warning-bg);
}

.tone-danger {
  --tone-fg: var(--status-danger-fg);
  --tone-bg: var(--status-danger-bg);
}

.tone-info {
  --tone-fg: var(--status-info-fg);
  --tone-bg: var(--status-info-bg);
}

.stat-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 44px;
  height: 44px;
  border-radius: var(--radius-md);
  background: var(--tone-bg);
  color: var(--tone-fg);
  font-size: var(--text-xl);
}

.stat-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.stat-label {
  font-size: var(--text-xs);
  color: var(--el-text-color-secondary);
}

.stat-value {
  font-size: var(--text-xl);
  font-weight: 600;
  line-height: 1.3;
  color: var(--el-text-color-primary);
}

.stat-hint {
  font-size: var(--text-xs);
  color: var(--el-text-color-placeholder);
}
</style>
