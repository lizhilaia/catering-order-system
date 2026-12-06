<template>
  <view class="card" :class="{ 'card--sold-out': dish.soldOut }" @tap="open">
    <image
      v-if="dish.imageUrl"
      class="cover"
      :src="imageUrl(dish.imageUrl)"
      mode="aspectFill"
      lazy-load
    />
    <view v-else class="cover cover--empty">暂无图片</view>

    <view class="body">
      <view class="name">{{ dish.dishName }}</view>
      <view class="desc">{{ dish.description || '暂无描述' }}</view>
      <view class="footer">
        <view class="price">
          <text class="symbol">¥</text>{{ formatPrice(dish.minPrice) }}
          <text v-if="dish.priceFrom" class="from">起</text>
          <text class="unit">/{{ dish.unit }}</text>
        </view>
        <text v-if="dish.soldOut" class="badge">售罄</text>
        <view v-else class="add" @tap.stop="add">+</view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import type { CustomerDish } from '../api/customer'
import { imageUrl } from '../api/request'

const props = defineProps<{ dish: CustomerDish }>()
const emit = defineEmits<{
  (e: 'open', dish: CustomerDish): void
  (e: 'add', dish: CustomerDish): void
}>()

function formatPrice(value: number): string {
  return Number(value || 0).toFixed(2)
}

/** 售罄置灰且点击无效并提示；卡片主体看详情，右下「+」才是加购入口（I-06）。 */
function open() {
  if (props.dish.soldOut) {
    uni.showToast({ title: '该菜品已售罄', icon: 'none' })
    return
  }
  emit('open', props.dish)
}

function add() {
  if (props.dish.soldOut) {
    uni.showToast({ title: '该菜品已售罄', icon: 'none' })
    return
  }
  emit('add', props.dish)
}
</script>

<style scoped>
.card {
  display: flex;
  gap: 20rpx;
  padding: 24rpx 24rpx;
  background: #ffffff;
  border-radius: 16rpx;
  margin-bottom: 20rpx;
}
.card--sold-out {
  opacity: 0.45;
}
.cover {
  width: 180rpx;
  height: 180rpx;
  border-radius: 12rpx;
  background: #f2f2f2;
  flex-shrink: 0;
}
.cover--empty {
  display: flex;
  align-items: center;
  justify-content: center;
  color: #b0b0b0;
  font-size: 24rpx;
}
.body {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
}
.name {
  font-size: 30rpx;
  font-weight: 600;
  color: #1a1a1a;
}
.desc {
  font-size: 24rpx;
  color: #888888;
  margin-top: 8rpx;
  overflow: hidden;
  text-overflow: ellipsis;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}
.footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.price {
  color: #ff4d2d;
  font-size: 32rpx;
  font-weight: 600;
}
.symbol {
  font-size: 24rpx;
}
.from {
  font-size: 22rpx;
  margin-left: 4rpx;
}
.unit {
  font-size: 22rpx;
  color: #999999;
  font-weight: 400;
  margin-left: 4rpx;
}
.badge {
  font-size: 22rpx;
  color: #ffffff;
  background: #999999;
  border-radius: 6rpx;
  padding: 4rpx 12rpx;
}
.add {
  width: 56rpx;
  height: 56rpx;
  line-height: 52rpx;
  text-align: center;
  border-radius: 28rpx;
  background: #ff6b35;
  color: #ffffff;
  font-size: 38rpx;
}
</style>
