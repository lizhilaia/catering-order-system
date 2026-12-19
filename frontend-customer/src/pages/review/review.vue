<template>
  <view class="page">
    <view class="header">
      <view class="no">订单号 {{ orderNo || '—' }}</view>
    </view>

    <view v-if="errorMessage" class="panel state state--error">
      <view>{{ errorMessage }}</view>
      <button class="retry" @tap="backToOrder">返回订单</button>
    </view>

    <template v-else-if="existing?.reviewed">
      <view class="panel">
        <view class="panel-title">本单已评价</view>
        <view class="stars-static">{{ starsOf(existing.rating) }} {{ existing.rating }} 星</view>
        <view v-if="existing.content" class="existing-content">{{ existing.content }}</view>
        <button class="back-btn" @tap="backToOrder">返回订单进度</button>
      </view>
    </template>

    <template v-else>
      <view class="panel">
        <view class="panel-title">为本次用餐打分</view>
        <view class="stars" data-testid="review-stars">
          <view
            v-for="n in 5"
            :key="n"
            class="star"
            :class="{ 'star--active': n <= rating }"
            :data-testid="`review-star-${n}`"
            @tap="rating = n"
          >
            {{ n <= rating ? '★' : '☆' }}
          </view>
        </view>
        <view class="rating-hint">{{ rating ? `${rating} 星 · ${ratingLabels[rating]}` : '请点击星星评分' }}</view>
      </view>

      <view class="panel">
        <view class="panel-title">说说你的感受（选填）</view>
        <textarea
          v-model="content"
          class="textarea"
          placeholder="菜品口味、上菜速度、服务体验……"
          maxlength="500"
          auto-height
          data-testid="review-content"
        />
        <view class="counter">{{ content.length }}/500</view>
      </view>

      <view class="actions">
        <button class="submit" :disabled="submitting" data-testid="review-submit" @tap="submit">
          {{ submitting ? '提交中…' : '提交评价' }}
        </button>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { fetchReviewStatus, submitReview, type CustomerReviewStatus } from '../../api/customer'

const orderNo = ref('')
const rating = ref(0)
const content = ref('')
const submitting = ref(false)
const errorMessage = ref('')
const existing = ref<CustomerReviewStatus | null>(null)

const ratingLabels: Record<number, string> = {
  1: '很不满意',
  2: '不太满意',
  3: '一般',
  4: '满意',
  5: '非常满意'
}

onLoad((options) => {
  orderNo.value = String(options?.orderNo || '')
  if (!orderNo.value) {
    errorMessage.value = '缺少订单号，无法评价'
    return
  }
  void loadStatus()
})

async function loadStatus(): Promise<void> {
  try {
    existing.value = await fetchReviewStatus(orderNo.value)
  } catch (e) {
    errorMessage.value = (e as { message?: string }).message || '加载评价状态失败'
  }
}

function starsOf(value: number | null | undefined): string {
  const count = Math.max(0, Math.min(5, Number(value) || 0))
  return '★'.repeat(count)
}

async function submit(): Promise<void> {
  if (submitting.value) return
  if (rating.value < 1) {
    uni.showToast({ title: '请先选择星星评分', icon: 'none' })
    return
  }
  submitting.value = true
  errorMessage.value = ''
  try {
    await submitReview(orderNo.value, { rating: rating.value, content: content.value.trim() })
    uni.showToast({ title: '评价成功', icon: 'success' })
    setTimeout(() => backToOrder(), 600)
  } catch (e) {
    const message = (e as { message?: string }).message || '提交失败，请稍后重试'
    errorMessage.value = message
    uni.showToast({ title: message, icon: 'none' })
  } finally {
    submitting.value = false
  }
}

function backToOrder(): void {
  uni.navigateBack({
    fail: () =>
      uni.redirectTo({ url: `/pages/order-status/order-status?orderNo=${encodeURIComponent(orderNo.value)}` })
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
  padding: 28rpx;
  background: #ffffff;
}
.no {
  font-size: 28rpx;
  color: #666666;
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
.stars {
  display: flex;
  gap: 20rpx;
}
.star {
  font-size: 64rpx;
  line-height: 1;
  color: #d9d9d9;
}
.star--active {
  color: #ff6b35;
}
.rating-hint {
  margin-top: 16rpx;
  font-size: 26rpx;
  color: #999999;
}
.stars-static {
  font-size: 36rpx;
  color: #ff6b35;
}
.existing-content {
  margin-top: 16rpx;
  font-size: 28rpx;
  color: #666666;
  line-height: 1.6;
}
.textarea {
  width: 100%;
  min-height: 180rpx;
  font-size: 28rpx;
  color: #1a1a1a;
  line-height: 1.6;
  background: #f7f7f7;
  border-radius: 12rpx;
  padding: 20rpx;
  box-sizing: border-box;
}
.counter {
  margin-top: 12rpx;
  text-align: right;
  font-size: 22rpx;
  color: #bbbbbb;
}
.actions {
  margin: 24rpx;
}
.submit {
  height: 88rpx;
  line-height: 88rpx;
  font-size: 30rpx;
  border-radius: 44rpx;
  background: #ff6b35;
  color: #ffffff;
  border: none;
}
.submit[disabled] {
  opacity: 0.6;
}
.back-btn,
.retry {
  margin-top: 28rpx;
  height: 80rpx;
  line-height: 80rpx;
  font-size: 28rpx;
  border-radius: 40rpx;
  background: #ff6b35;
  color: #ffffff;
  border: none;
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
</style>
