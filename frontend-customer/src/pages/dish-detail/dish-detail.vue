<template>
  <view class="page">
    <view v-if="loading" class="state">加载中…</view>
    <view v-else-if="errorMessage" class="state state--error">
      <view>{{ errorMessage }}</view>
      <button class="retry" @tap="backToMenu">返回菜单</button>
    </view>

    <template v-else-if="dish">
      <image
        v-if="dish.imageUrl"
        class="cover"
        :src="imageUrl(dish.imageUrl)"
        mode="aspectFill"
        lazy-load
      />
      <view v-else class="cover cover--empty">暂无图片</view>

      <view class="panel">
        <view class="title-row">
          <view class="name">{{ dish.dishName }}</view>
          <text v-if="dish.soldOut" class="badge">售罄</text>
        </view>
        <view class="desc">{{ dish.description || '暂无描述' }}</view>

        <view class="price-row">
          <text class="symbol">¥</text>
          <text class="price">{{ formatPrice(dish.minPrice) }}</text>
          <text v-if="dish.priceFrom" class="from">起</text>
          <text class="unit">/{{ dish.unit }}</text>
        </view>
      </view>

      <view v-if="dish.skus && dish.skus.length" class="panel">
        <view class="section-title">规格</view>
        <view
          v-for="sku in dish.skus"
          :key="sku.id"
          class="sku"
          :class="{ 'sku--sold-out': sku.soldOut }"
        >
          <text class="sku-name">{{ sku.specName }}</text>
          <text class="sku-price">¥{{ formatPrice(sku.price) }}</text>
          <text v-if="sku.soldOut" class="sku-badge">售罄</text>
        </view>
        <view class="note">点下方「加入购物车」选择规格与数量。</view>
      </view>

      <view class="action-bar">
        <view class="action-cart" @tap="goCheckout">
          <text class="action-cart-text">购物车 {{ totalCount }} 件</text>
          <text v-if="totalCount > 0" class="action-cart-amount">¥{{ formatPrice(totalAmount) }}</text>
        </view>
        <button class="primary" :disabled="dish.soldOut" @tap="openSpec">
          {{ dish.soldOut ? '已售罄' : '加入购物车' }}
        </button>
      </view>

      <DishSpecPopup
        :visible="popupVisible"
        :dish="dish"
        @close="popupVisible = false"
        @confirm="confirmAdd"
      />
    </template>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { fetchDish, type CustomerDish, type CustomerSku } from '../../api/customer'
import { imageUrl } from '../../api/request'
import DishSpecPopup from '../../components/DishSpecPopup.vue'
import { useCart } from '../../stores/cart'

const dish = ref<CustomerDish | null>(null)
const loading = ref(false)
const errorMessage = ref('')
const popupVisible = ref(false)

const { totalCount, totalAmount, addLine } = useCart()

onLoad((query) => {
  const dishId = Number(query?.dishId || 0)
  if (!dishId) {
    errorMessage.value = '菜品不存在'
    return
  }
  load(dishId)
})

async function load(dishId: number) {
  loading.value = true
  errorMessage.value = ''
  try {
    dish.value = await fetchDish(dishId)
  } catch (e) {
    const error = e as { message?: string }
    errorMessage.value = error.message || '菜品不存在'
  } finally {
    loading.value = false
  }
}

function formatPrice(value: number): string {
  return Number(value || 0).toFixed(2)
}

function openSpec() {
  if (!dish.value || dish.value.soldOut) {
    return
  }
  popupVisible.value = true
}

function confirmAdd(payload: { sku: CustomerSku | null; quantity: number; remark: string }) {
  if (!dish.value) {
    return
  }
  addLine(dish.value, payload.sku, payload.quantity, payload.remark)
  popupVisible.value = false
  uni.showToast({ title: '已加入购物车', icon: 'none' })
}

function goCheckout() {
  if (totalCount.value <= 0) {
    uni.showToast({ title: '购物车还是空的', icon: 'none' })
    return
  }
  uni.navigateTo({ url: '/pages/order-confirm/order-confirm' })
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
  background: #f7f7f7;
  padding-bottom: 180rpx;
  box-sizing: border-box;
}
.cover {
  width: 100%;
  height: 480rpx;
  background: #f2f2f2;
}
.cover--empty {
  display: flex;
  align-items: center;
  justify-content: center;
  color: #b0b0b0;
  font-size: 28rpx;
}
.panel {
  margin: 24rpx;
  padding: 32rpx 28rpx;
  background: #ffffff;
  border-radius: 16rpx;
}
.title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.name {
  font-size: 38rpx;
  font-weight: 700;
  color: #1a1a1a;
}
.badge {
  font-size: 22rpx;
  color: #ffffff;
  background: #999999;
  border-radius: 6rpx;
  padding: 4rpx 12rpx;
}
.desc {
  margin-top: 16rpx;
  font-size: 26rpx;
  color: #666666;
  line-height: 1.7;
}
.price-row {
  margin-top: 28rpx;
  color: #ff4d2d;
}
.symbol {
  font-size: 26rpx;
}
.price {
  font-size: 44rpx;
  font-weight: 700;
}
.from {
  font-size: 24rpx;
  margin-left: 6rpx;
}
.unit {
  font-size: 24rpx;
  color: #999999;
  margin-left: 6rpx;
}
.section-title {
  font-size: 28rpx;
  font-weight: 600;
  color: #1a1a1a;
  margin-bottom: 12rpx;
}
.sku {
  display: flex;
  align-items: center;
  padding: 24rpx 0;
  border-bottom: 1rpx solid #f0f0f0;
}
.sku:last-of-type {
  border-bottom: none;
}
.sku--sold-out {
  opacity: 0.45;
}
.sku-name {
  flex: 1;
  font-size: 28rpx;
  color: #1a1a1a;
}
.sku-price {
  font-size: 28rpx;
  color: #ff4d2d;
}
.sku-badge {
  margin-left: 16rpx;
  font-size: 22rpx;
  color: #ffffff;
  background: #999999;
  border-radius: 6rpx;
  padding: 4rpx 10rpx;
}
.note {
  margin-top: 20rpx;
  font-size: 22rpx;
  color: #aaaaaa;
}
.action-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  display: flex;
  align-items: center;
  gap: 24rpx;
  padding: 20rpx 28rpx calc(20rpx + env(safe-area-inset-bottom));
  background: #ffffff;
  box-shadow: 0 -4rpx 16rpx rgba(0, 0, 0, 0.06);
}
.action-cart {
  display: flex;
  flex-direction: column;
  min-width: 180rpx;
}
.action-cart-text {
  font-size: 24rpx;
  color: #666666;
}
.action-cart-amount {
  font-size: 30rpx;
  font-weight: 700;
  color: #ff4d2d;
}
.primary {
  flex: 1;
  height: 88rpx;
  line-height: 88rpx;
  border-radius: 44rpx;
  background: #ff6b35;
  color: #ffffff;
  font-size: 30rpx;
  border: none;
}
.primary[disabled] {
  background: #f0b8a0;
}
.state {
  padding: 160rpx 48rpx;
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
