<template>
  <view v-if="count > 0" class="bar">
    <view class="info">
      <view class="count">已选 {{ count }} 件</view>
      <view class="amount">
        <text class="symbol">¥</text>{{ formatPrice(amount) }}
      </view>
    </view>
    <button class="checkout" @tap="emit('checkout')">去结算</button>
  </view>
</template>

<script setup lang="ts">
/** 底部购物车条。只在有菜时出现，避免空车挡住菜单底部。 */
defineProps<{
  count: number
  amount: number
}>()

const emit = defineEmits<{
  (e: 'checkout'): void
}>()

function formatPrice(value: number): string {
  return Number(value || 0).toFixed(2)
}
</script>

<style scoped>
.bar {
  position: fixed;
  left: 24rpx;
  right: 24rpx;
  bottom: 24rpx;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16rpx 16rpx 16rpx 32rpx;
  border-radius: 48rpx;
  background: #1a1a1a;
  box-shadow: 0 8rpx 24rpx rgba(0, 0, 0, 0.18);
}
.info {
  display: flex;
  flex-direction: column;
}
.count {
  font-size: 22rpx;
  color: #cccccc;
}
.amount {
  font-size: 34rpx;
  font-weight: 700;
  color: #ffffff;
}
.symbol {
  font-size: 24rpx;
}
.checkout {
  height: 76rpx;
  line-height: 76rpx;
  padding: 0 40rpx;
  border-radius: 38rpx;
  background: #ff6b35;
  color: #ffffff;
  font-size: 28rpx;
  border: none;
}
</style>
