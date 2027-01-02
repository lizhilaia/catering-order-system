<script setup lang="ts">
import { computed } from 'vue'
import type { KdsOrder } from '@/api/kds'
import { kdsTone } from '@/constants/kds'
import { ORDER_STATUS } from '@/constants/orderStatus'

/**
 * 后厨订单卡片。
 * 状态标签一律用接口给的 statusLabel（后端 OrderStatus 映射），本组件只用 status 决定配色与按钮。
 */
const props = defineProps<{ order: KdsOrder; loading: boolean }>()
const emit = defineEmits<{ (event: 'accept'): void; (event: 'ready'): void; (event: 'print'): void }>()

const tone = computed(() => kdsTone(props.order.status))
const canAccept = computed(() => props.order.status === ORDER_STATUS.PENDING)
const canReady = computed(() => props.order.status === ORDER_STATUS.COOKING)
/** 后厨制作单：待接单与制作中可打印（已出餐/终态不再打印）。 */
const canPrint = computed(
  () => props.order.status === ORDER_STATUS.PENDING || props.order.status === ORDER_STATUS.COOKING
)

function formatTime(value: string | null): string {
  if (!value) {
    return ''
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`
}

const createdText = computed(() => formatTime(props.order.createdAt))
const readyText = computed(() => formatTime(props.order.readyAt))
</script>

<template>
  <article
    class="kds-card"
    :class="`tone-${tone}`"
    :data-order-id="order.id"
    :data-order-no="order.orderNo"
    :data-status="order.status"
  >
    <header class="card-head">
      <span class="table-no">{{ order.tableNo }}</span>
      <span class="status-pill">{{ order.statusLabel }}</span>
    </header>

    <p class="meta">
      <span>下单 {{ createdText }}</span>
      <span v-if="readyText"> · 出餐 {{ readyText }}</span>
    </p>

    <ul class="items">
      <li v-for="(item, index) in order.items" :key="index" class="item">
        <span class="dish">{{ item.dishName }}</span>
        <span v-if="item.skuName" class="sku">{{ item.skuName }}</span>
        <span class="qty">×{{ item.quantity }}</span>
        <span v-if="item.remark" class="item-remark">{{ item.remark }}</span>
      </li>
    </ul>

    <p v-if="order.remark" class="order-remark">整单备注：{{ order.remark }}</p>

    <footer class="card-actions">
      <el-button
        v-if="canAccept"
        type="danger"
        size="large"
        class="action"
        :loading="loading"
        data-testid="accept-btn"
        @click="emit('accept')"
      >
        接单
      </el-button>
      <el-button
        v-else-if="canReady"
        type="warning"
        size="large"
        class="action"
        :loading="loading"
        data-testid="ready-btn"
        @click="emit('ready')"
      >
        出餐
      </el-button>
      <span v-else class="action-done">已出餐{{ readyText ? ` · ${readyText}` : '' }}</span>
      <el-button
        v-if="canPrint"
        size="large"
        class="ticket-btn"
        data-testid="ticket-btn"
        @click="emit('print')"
      >
        打印制作单
      </el-button>
    </footer>
  </article>
</template>

<style scoped>
/*
 * 字号下限：任务书 7.3 要求主字号不小于 20 磅。CSS 用 px 时 20pt = 20 × 96/72 ≈ 26.67px，
 * 因此卡片上**每一个字段**（桌号 / 状态标签 / 下单·出餐时间 / 菜品行 / 明细备注 / 整单备注 /
 * 操作按钮与出餐文案）都不低于 27px；只有纯装饰（圆角、边框、间距）不受此限。
 * 证据脚本按逐字段量 getComputedStyle(fontSize) 断言 ≥26.6px，不再量容器——容器字号会把子元素偏小掩盖掉。
 */
.kds-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  min-height: 280px;
  padding: 18px 20px;
  /* I-26：卡片圆角 14px→6px、重阴影改 1px 细边框；保留左侧粗色条与大字号高对比 */
  border-radius: 6px;
  border: 1px solid var(--el-border-color-light);
  border-left: 12px solid var(--tone-color);
  background: #fff;
  box-shadow: none;
  overflow: hidden;
}

.tone-danger {
  --tone-color: var(--status-danger-fg);
  --tone-bg: var(--status-danger-bg);
}

.tone-warning {
  --tone-color: var(--status-warning-fg);
  --tone-bg: var(--status-warning-bg);
}

.tone-success {
  --tone-color: var(--status-success-fg);
  --tone-bg: var(--status-success-bg);
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.table-no {
  font-size: 42px;
  font-weight: 700;
  line-height: 1.1;
  letter-spacing: 1px;
  word-break: break-all;
}

.status-pill {
  flex: none;
  padding: 6px 14px;
  border-radius: 999px;
  font-size: 27px;
  font-weight: 600;
  color: var(--tone-color);
  background: var(--tone-bg);
  white-space: nowrap;
}

.meta {
  margin: 0;
  font-size: 27px;
  color: var(--el-text-color-regular);
}

.items {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.item {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 28px;
  line-height: 1.35;
  overflow-wrap: anywhere;
}

.dish {
  font-weight: 600;
}

.sku {
  color: var(--el-text-color-regular);
}

.qty {
  margin-left: auto;
  font-weight: 700;
  color: var(--tone-color);
}

.item-remark {
  flex-basis: 100%;
  font-size: 27px;
  color: #b26a00;
}

.order-remark {
  margin: 0;
  padding: 8px 12px;
  border-radius: 4px;
  background: var(--status-warning-bg);
  font-size: 27px;
  overflow-wrap: anywhere;
}

.card-actions {
  margin-top: auto;
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 8px;
}

.action {
  width: 100%;
  height: 64px;
  font-size: 28px;
}

.ticket-btn {
  width: 100%;
  height: 56px;
  margin-left: 0;
  font-size: 27px;
}

.action-done {
  font-size: 27px;
  color: var(--status-success-fg);
}
</style>