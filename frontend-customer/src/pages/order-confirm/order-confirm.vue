<template>
  <view class="page">
    <!-- 下单成功：只回订单号与金额，状态标签取接口返回值（I-07 起枚举在后端） -->
    <view v-if="order" class="panel">
      <view class="ok">下单成功</view>
      <view class="row">
        <text class="label">订单号</text>
        <text class="value">{{ order.orderNo }}</text>
      </view>
      <view class="row">
        <text class="label">应付金额</text>
        <text class="value value--price">¥{{ formatPrice(order.payAmount) }}</text>
      </view>
      <view class="row">
        <text class="label">订单状态</text>
        <text class="value">{{ orderStatusLabel(order.status) }}</text>
      </view>
      <view class="tip">菜品已提交给门店，请稍候。</view>
      <button class="primary" data-testid="view-progress" @tap="viewProgress">查看订单进度</button>
      <button class="primary primary--ghost" @tap="backToMenu">返回菜单</button>
    </view>

    <template v-else>
      <view class="header">
        <view class="store">{{ table?.storeName || '—' }}</view>
        <view class="table">桌台 {{ table?.tableNo || '—' }}</view>
      </view>

      <view v-if="!lines.length" class="empty">购物车是空的</view>

      <template v-else>
        <view class="panel">
          <view v-for="line in lines" :key="line.key" class="line">
            <view class="line-main">
              <view class="line-name">{{ line.dishName }}</view>
              <view class="line-spec">
                {{ line.skuName || '无规格' }}{{ line.remark ? ' · ' + line.remark : '' }}
              </view>
            </view>
            <view class="line-right">
              <view class="line-amount">¥{{ formatPrice(line.price * line.quantity) }}</view>
              <view class="stepper">
                <text class="step" @tap="decrease(line.key)">−</text>
                <text class="qty">{{ line.quantity }}</text>
                <text class="step" @tap="increase(line.key)">+</text>
              </view>
            </view>
          </view>
          <view class="total-row">
            <text class="label">合计</text>
            <text class="total">¥{{ formatPrice(totalAmount) }}</text>
          </view>
        </view>

        <view class="panel">
          <view class="section-title">整单备注</view>
          <textarea
            v-model="remark"
            class="remark"
            maxlength="255"
            placeholder="口味、忌口等（选填）"
          />
        </view>

        <view v-if="errorMessage" class="error">{{ errorMessage }}</view>

        <view class="submit-bar">
          <view class="submit-amount">
            <text class="label">应付</text>
            <text class="total">¥{{ formatPrice(totalAmount) }}</text>
          </view>
          <button class="primary primary--bar" :disabled="submitting" @tap="submit">
            {{ submitting ? '提交中…' : '提交订单' }}
          </button>
        </view>
      </template>
    </template>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { createOrder, type CustomerOrder, type OrderCreateRequest } from '../../api/customer'
import { orderStatusLabel } from '../../constants/orderStatus'
import { useTable } from '../../stores/table'
import { useCart } from '../../stores/cart'

const { table, refresh } = useTable()
const { lines, totalAmount, increase, decrease, clearCart, takeCheckout } = useCart()

const remark = ref('')
const submitting = ref(false)
const errorMessage = ref('')
const order = ref<CustomerOrder | null>(null)

onShow(() => {
  refresh()
})

function formatPrice(value: number): string {
  return Number(value || 0).toFixed(2)
}

/**
 * 提交订单。要点：
 * 1. 幂等键在 takeCheckout 里取，同一车重复点击/重试都复用同一个值——连点不会变成两单；
 * 2. 抢锁失败（「订单正在提交，请稍后重试」）不是错误，等 300ms 用同一幂等键自动重试一次，
 *    对应用户视角的「手抖点了两下」；
 * 3. 提交期间按钮置 disabled，防连点。
 */
async function submit() {
  if (submitting.value || !lines.value.length) {
    return
  }
  submitting.value = true
  errorMessage.value = ''
  const payload = takeCheckout()
  const request: OrderCreateRequest = {
    idempotentKey: payload.idempotentKey,
    items: payload.items,
    remark: remark.value.trim()
  }

  try {
    order.value = await createOrder(request)
    clearCart()
  } catch (e) {
    const message = (e as { message?: string }).message || '提交失败，请重试'
    if (message === '订单正在提交，请稍后重试') {
      try {
        await sleep(300)
        order.value = await createOrder(request)
        clearCart()
        return
      } catch (retryError) {
        showError((retryError as { message?: string }).message || message)
        return
      }
    }
    showError(message)
  } finally {
    submitting.value = false
  }
}

function showError(message: string) {
  errorMessage.value = message
  uni.showToast({ title: message, icon: 'none' })
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function backToMenu() {
  uni.navigateBack({
    fail: () => uni.redirectTo({ url: '/pages/menu/menu' })
  })
}

/**
 * 进度页靠订单号去查，所以只传 orderNo。
 * 用 navigateTo 而不是 redirectTo：返回时还在成功页，顾客能再看一眼单号。
 */
function viewProgress() {
  const no = order.value?.orderNo
  if (!no) {
    return
  }
  uni.navigateTo({ url: `/pages/order-status/order-status?orderNo=${encodeURIComponent(no)}` })
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  padding-bottom: 200rpx;
  background: #f7f7f7;
  box-sizing: border-box;
}
.header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: 28rpx;
  background: #ffffff;
}
.store {
  font-size: 32rpx;
  font-weight: 600;
  color: #1a1a1a;
}
.table {
  font-size: 24rpx;
  color: #ff6b35;
}
.panel {
  margin: 24rpx;
  padding: 28rpx;
  background: #ffffff;
  border-radius: 16rpx;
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
.line-spec {
  margin-top: 8rpx;
  font-size: 24rpx;
  color: #999999;
}
.line-right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
}
.line-amount {
  font-size: 30rpx;
  color: #ff4d2d;
}
.stepper {
  display: flex;
  align-items: center;
  gap: 16rpx;
  margin-top: 12rpx;
}
.step {
  width: 52rpx;
  height: 52rpx;
  line-height: 48rpx;
  text-align: center;
  border-radius: 26rpx;
  border: 2rpx solid #e5e5e5;
  font-size: 30rpx;
  color: #1a1a1a;
}
.qty {
  min-width: 40rpx;
  text-align: center;
  font-size: 28rpx;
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
  font-size: 36rpx;
  font-weight: 700;
  color: #ff4d2d;
}
.section-title {
  font-size: 26rpx;
  color: #666666;
  margin-bottom: 16rpx;
}
.remark {
  width: 100%;
  height: 140rpx;
  padding: 20rpx;
  box-sizing: border-box;
  background: #f7f7f7;
  border-radius: 12rpx;
  font-size: 26rpx;
}
.error {
  margin: 0 24rpx 24rpx;
  padding: 20rpx 24rpx;
  border-radius: 12rpx;
  background: #fff2f0;
  color: #d4380d;
  font-size: 26rpx;
}
.submit-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 20rpx 28rpx calc(20rpx + env(safe-area-inset-bottom));
  background: #ffffff;
  box-shadow: 0 -4rpx 16rpx rgba(0, 0, 0, 0.06);
}
.submit-amount {
  display: flex;
  align-items: baseline;
  gap: 8rpx;
}
.primary {
  width: 100%;
  height: 88rpx;
  line-height: 88rpx;
  margin-top: 32rpx;
  border-radius: 44rpx;
  background: #ff6b35;
  color: #ffffff;
  font-size: 30rpx;
  border: none;
}
.primary--bar {
  width: 320rpx;
  margin-top: 0;
}
.primary[disabled] {
  background: #f0b8a0;
}
.primary--ghost {
  margin-top: 20rpx;
  background: #ffffff;
  color: #ff6b35;
  border: 2rpx solid #ff6b35;
}
.ok {
  font-size: 38rpx;
  font-weight: 700;
  color: #1a1a1a;
  text-align: center;
  padding: 24rpx 0 32rpx;
}
.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16rpx 0;
}
.value {
  font-size: 28rpx;
  color: #1a1a1a;
}
.value--price {
  color: #ff4d2d;
  font-weight: 700;
}
.tip {
  margin-top: 20rpx;
  font-size: 24rpx;
  color: #999999;
}
.empty {
  padding: 160rpx 48rpx;
  text-align: center;
  color: #999999;
  font-size: 26rpx;
}
</style>
