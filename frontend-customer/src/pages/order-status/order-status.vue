<template>
  <view class="page">
    <view class="header">
      <view class="no">订单号 {{ orderNo || '—' }}</view>
      <text class="status-tag" :class="'status-tag--' + statusTone(order?.status)">
        {{ order ? order.statusLabel : '查询中…' }}
      </text>
    </view>

    <view v-if="errorMessage" class="panel state state--error">
      <view>{{ errorMessage }}</view>
      <button class="retry" @tap="backToMenu">返回菜单</button>
    </view>

    <template v-else-if="order">
      <view class="panel">
        <view class="panel-title">订单进度</view>
        <view v-if="isTerminal" class="terminal-tip">该订单已「{{ order.statusLabel }}」，进度不再更新。</view>
        <view class="timeline">
          <view
            v-for="node in timeline"
            :key="node.key"
            class="node"
            :class="{ 'node--done': node.done }"
          >
            <view class="node-line">
              <view class="dot"></view>
            </view>
            <view class="node-body">
              <view class="node-label">{{ node.label }}</view>
              <view class="node-time">{{ node.done ? node.text : '待到达' }}</view>
            </view>
          </view>
        </view>
      </view>

      <view class="panel">
        <view class="panel-title">菜品明细</view>
        <view v-for="(item, index) in order.items" :key="index" class="line">
          <view class="line-main">
            <view class="line-name">{{ item.dishName }}</view>
            <view class="line-sub">
              {{ item.skuName || '无规格' }} · {{ item.statusLabel }}{{ item.remark ? ' · ' + item.remark : '' }}
            </view>
          </view>
          <view class="line-right">
            <view class="line-amount">¥{{ money(item.amount) }}</view>
            <view class="line-qty">×{{ item.quantity }}</view>
          </view>
        </view>
        <view class="total-row">
          <text class="label">合计</text>
          <text class="total">¥{{ money(order.payAmount) }}</text>
        </view>
      </view>

      <view v-if="order.remark" class="panel">
        <view class="panel-title">整单备注</view>
        <view class="remark">{{ order.remark }}</view>
      </view>

      <view v-if="isSettled" class="panel" data-testid="review-panel">
        <view class="panel-title">用餐评价</view>
        <template v-if="review && review.reviewed">
          <view class="review-stars">{{ starsOf(review.rating) }} {{ review.rating }} 星</view>
          <view v-if="review.content" class="remark">{{ review.content }}</view>
        </template>
        <template v-else>
          <view class="review-hint">本单尚未评价，欢迎为本次用餐打分</view>
          <button class="review-btn" data-testid="go-review-btn" @tap="goReview">去评价</button>
        </template>
      </view>

      <view class="tip">
        {{ isTerminal ? '状态已终结，不再轮询' : polling ? '每 5 秒自动刷新' : '正在加载…' }}
      </view>
    </template>

    <view v-else class="panel state">加载中…</view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad, onHide, onPullDownRefresh, onShow, onUnload } from '@dcloudio/uni-app'
import {
  fetchOrder,
  fetchReviewStatus,
  type CustomerOrderDetail,
  type CustomerReviewStatus
} from '../../api/customer'
import { ORDER_STATUS, isTerminalStatus, statusTone } from '../../constants/orderStatus'

/** 轮询间隔。I-08 换成 WebSocket 推送后这条连同定时器一起撤掉。 */
const POLL_INTERVAL = 5000

const orderNo = ref('')
const order = ref<CustomerOrderDetail | null>(null)
const errorMessage = ref('')
const polling = ref(false)
const review = ref<CustomerReviewStatus | null>(null)
let timer: ReturnType<typeof setInterval> | null = null

const isTerminal = computed(() => isTerminalStatus(order.value?.status))
const isSettled = computed(() => order.value?.status === ORDER_STATUS.SETTLED)

/**
 * 时间轴只看接口给的时间戳：有值即已完成，null 就是尚未到达。
 * 已取消、已退款在库里没有对应时间列，因此这两个终态下除「下单」外全部灰着，不去凑时间。
 */
const timeline = computed(() => {
  const detail = order.value
  return [
    { key: 'created', label: '下单', time: detail?.createdAt ?? null },
    { key: 'accepted', label: '接单', time: detail?.acceptedAt ?? null },
    { key: 'ready', label: '出餐', time: detail?.readyAt ?? null },
    { key: 'settled', label: '结账', time: detail?.settledAt ?? null }
  ].map((node) => ({ ...node, done: !!node.time, text: formatTime(node.time) }))
})

onLoad((options) => {
  orderNo.value = String(options?.orderNo || '')
})

onShow(() => {
  if (!orderNo.value) {
    errorMessage.value = '缺少订单号，请从下单成功页进入'
    return
  }
  load()
  startPolling()
})

// 离页必须停：顾客退回菜单继续点菜时，进度页的定时器不该再打接口
onHide(() => stopPolling())
onUnload(() => stopPolling())

onPullDownRefresh(async () => {
  await load()
  uni.stopPullDownRefresh()
})

async function load(silent = false) {
  if (!silent) {
    errorMessage.value = ''
  }
  try {
    order.value = await fetchOrder(orderNo.value)
    if (isTerminalStatus(order.value.status)) {
      stopPolling()
    }
    if (order.value.status === ORDER_STATUS.SETTLED) {
      void loadReview()
    } else {
      review.value = null
    }
  } catch (e) {
    const message = (e as { message?: string }).message || '查询失败，请下拉刷新'
    // 订单不存在与令牌失效重换失败都是终局错误，继续轮询只会反复报错
    errorMessage.value = message
    stopPolling()
  }
}

/** 结账后加载评价状态；失败不影响订单进度展示（只把按钮留在「去评价」）。 */
async function loadReview() {
  try {
    review.value = await fetchReviewStatus(orderNo.value)
  } catch (e) {
    review.value = null
  }
}

function goReview() {
  if (!orderNo.value) return
  uni.navigateTo({ url: '/pages/review/review?orderNo=' + encodeURIComponent(orderNo.value) })
}

function starsOf(value: number | null | undefined): string {
  const count = Math.max(0, Math.min(5, Number(value) || 0))
  return '★'.repeat(count)
}

function startPolling() {
  stopPolling()
  if (!orderNo.value || isTerminalStatus(order.value?.status)) {
    return
  }
  polling.value = true
  timer = setInterval(() => load(true), POLL_INTERVAL)
}

function stopPolling() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
  polling.value = false
}

function formatTime(value: string | null): string {
  if (!value) return '—'
  return value.replace('T', ' ').slice(0, 19)
}

function money(value: number): string {
  return Number(value || 0).toFixed(2)
}

function backToMenu() {
  uni.navigateBack({
    fail: () => uni.redirectTo({ url: '/pages/menu/menu' })
  })
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  padding-bottom: 60rpx;
  background: #f7f7f7;
  box-sizing: border-box;
}
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 28rpx;
  background: #ffffff;
}
.no {
  font-size: 28rpx;
  color: #666666;
}
.status-tag {
  padding: 6rpx 20rpx;
  border-radius: 24rpx;
  font-size: 24rpx;
  color: #ffffff;
  background: #999999;
}
.status-tag--pending {
  background: #ff9500;
}
.status-tag--cooking {
  background: #2f88ff;
}
.status-tag--ready {
  background: #34c759;
}
.status-tag--settled {
  background: #8e8e93;
}
.status-tag--cancelled,
.status-tag--refunded {
  background: #ff3b30;
}
.panel {
  margin: 24rpx;
  padding: 28rpx;
  background: #ffffff;
  border-radius: 16rpx;
}
.panel-title {
  font-size: 28rpx;
  font-weight: 600;
  color: #1a1a1a;
  margin-bottom: 20rpx;
}
.terminal-tip {
  margin-bottom: 20rpx;
  padding: 16rpx 20rpx;
  border-radius: 12rpx;
  background: #f5f5f5;
  color: #666666;
  font-size: 24rpx;
}
.timeline {
  padding-left: 8rpx;
}
.node {
  display: flex;
  gap: 20rpx;
}
.node-line {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 32rpx;
}
.dot {
  width: 20rpx;
  height: 20rpx;
  margin-top: 10rpx;
  border-radius: 50%;
  background: #d9d9d9;
}
.node:not(:last-child) .node-line {
  border-left: 2rpx solid #ededed;
  padding-left: 14rpx;
}
.node-body {
  flex: 1;
  padding-bottom: 36rpx;
}
.node-label {
  font-size: 28rpx;
  color: #999999;
}
.node-time {
  margin-top: 6rpx;
  font-size: 24rpx;
  color: #bbbbbb;
}
.node--done .dot {
  background: #ff6b35;
}
.node--done .node-label {
  color: #1a1a1a;
  font-weight: 600;
}
.node--done .node-time {
  color: #666666;
}
.line {
  display: flex;
  justify-content: space-between;
  padding: 20rpx 0;
  border-bottom: 1rpx solid #f2f2f2;
}
.line:last-of-type {
  border-bottom: none;
}
.line-main {
  flex: 1;
  padding-right: 20rpx;
}
.line-name {
  font-size: 30rpx;
  color: #1a1a1a;
}
.line-sub {
  margin-top: 8rpx;
  font-size: 24rpx;
  color: #999999;
}
.line-right {
  text-align: right;
}
.line-amount {
  font-size: 28rpx;
  color: #ff4d2d;
}
.line-qty {
  margin-top: 8rpx;
  font-size: 24rpx;
  color: #999999;
}
.total-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 24rpx;
  border-top: 1rpx solid #f2f2f2;
}
.label {
  font-size: 26rpx;
  color: #666666;
}
.total {
  font-size: 34rpx;
  font-weight: 700;
  color: #ff4d2d;
}
.remark {
  font-size: 26rpx;
  color: #666666;
}
.review-stars {
  font-size: 34rpx;
  color: #ff6b35;
  margin-bottom: 12rpx;
}
.review-hint {
  font-size: 26rpx;
  color: #999999;
  margin-bottom: 20rpx;
}
.review-btn {
  height: 80rpx;
  line-height: 80rpx;
  font-size: 28rpx;
  border-radius: 40rpx;
  background: #ff6b35;
  color: #ffffff;
  border: none;
}
.tip {
  margin: 0 24rpx;
  font-size: 22rpx;
  color: #bbbbbb;
  text-align: center;
}
.state {
  padding: 120rpx 48rpx;
  text-align: center;
  color: #999999;
  font-size: 26rpx;
}
.state--error {
  color: #d4380d;
}
.retry {
  margin-top: 32rpx;
  height: 80rpx;
  line-height: 80rpx;
  font-size: 28rpx;
  border-radius: 40rpx;
  background: #ff6b35;
  color: #ffffff;
  border: none;
}
</style>
