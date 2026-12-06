<template>
  <view v-if="visible && dish" class="mask" @tap="close">
    <view class="sheet" @tap.stop>
      <view class="head">
        <view class="name">{{ dish.dishName }}</view>
        <text class="close" @tap="close">×</text>
      </view>
      <view class="price-row">
        <text class="symbol">¥</text>
        <text class="price">{{ formatPrice(unitPrice) }}</text>
        <text class="unit">/{{ dish.unit }}</text>
      </view>

      <view v-if="skus.length" class="section">
        <view class="section-title">规格（必选）</view>
        <view class="sku-list">
          <view
            v-for="sku in skus"
            :key="sku.id"
            class="sku"
            :class="{ 'sku--active': sku.id === selectedSkuId, 'sku--sold-out': sku.soldOut }"
            @tap="selectSku(sku)"
          >
            <text class="sku-name">{{ sku.specName }}</text>
            <text class="sku-price">¥{{ formatPrice(sku.price) }}</text>
            <text v-if="sku.soldOut" class="sku-badge">售罄</text>
          </view>
        </view>
      </view>
      <view v-else class="section">
        <view class="section-title">规格</view>
        <view class="no-spec">本菜品无需选择规格，按 ¥{{ formatPrice(unitPrice) }} 计价</view>
      </view>

      <view class="section">
        <view class="section-title">备注</view>
        <input
          v-model="remark"
          class="remark"
          placeholder="口味、忌口等（选填）"
          maxlength="255"
          :adjust-position="false"
        />
      </view>

      <view class="footer">
        <view class="stepper">
          <text class="step" :class="{ 'step--disabled': quantity <= 1 }" @tap="decrease">−</text>
          <text class="qty">{{ quantity }}</text>
          <text class="step" @tap="increase">+</text>
        </view>
        <button class="confirm" :disabled="!canConfirm" @tap="confirm">
          加入购物车 ¥{{ formatPrice(totalPrice) }}
        </button>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { CustomerDish, CustomerSku } from '../api/customer'

/**
 * 规格弹窗。三条规则直接对应验收：
 * 售罄规格不可选（点击无反应且置灰）、数量 1–99、必选规格未选时「加入购物车」不可点。
 * 无规格菜品（I-04 允许、init_data 中存在）不显示规格区，按基础价成交，skuId 传 0。
 */
const props = defineProps<{
  visible: boolean
  dish: CustomerDish | null
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'confirm', payload: { sku: CustomerSku | null; quantity: number; remark: string }): void
}>()

const MAX_QUANTITY = 99

const selectedSkuId = ref(0)
const quantity = ref(1)
const remark = ref('')

const skus = computed<CustomerSku[]>(() => props.dish?.skus || [])

const selectedSku = computed<CustomerSku | null>(
  () => skus.value.find((sku) => sku.id === selectedSkuId.value) || null
)

const unitPrice = computed(() =>
  selectedSku.value ? Number(selectedSku.value.price || 0) : Number(props.dish?.minPrice || 0)
)

const totalPrice = computed(() => Math.round(unitPrice.value * quantity.value * 100) / 100)

const canConfirm = computed(() => {
  if (!props.dish) return false
  if (!skus.value.length) return !props.dish.soldOut
  const selected = selectedSku.value
  return !!selected && !selected.soldOut
})

watch(
  () => props.visible,
  (visible) => {
    if (visible) {
      reset()
    }
  }
)

function reset() {
  quantity.value = 1
  remark.value = ''
  const firstAvailable = skus.value.find((sku) => !sku.soldOut)
  selectedSkuId.value = firstAvailable ? firstAvailable.id : 0
}

function selectSku(sku: CustomerSku) {
  if (sku.soldOut) {
    return
  }
  selectedSkuId.value = sku.id
}

function increase() {
  if (quantity.value < MAX_QUANTITY) {
    quantity.value += 1
  }
}

function decrease() {
  if (quantity.value > 1) {
    quantity.value -= 1
  }
}

function confirm() {
  if (!canConfirm.value) {
    return
  }
  emit('confirm', {
    sku: skus.value.length ? selectedSku.value : null,
    quantity: quantity.value,
    remark: remark.value.trim()
  })
}

function close() {
  emit('close')
}

function formatPrice(value: number): string {
  return Number(value || 0).toFixed(2)
}
</script>

<style scoped>
.mask {
  position: fixed;
  left: 0;
  right: 0;
  top: 0;
  bottom: 0;
  z-index: 100;
  background: rgba(0, 0, 0, 0.45);
  display: flex;
  align-items: flex-end;
}
.sheet {
  width: 100%;
  padding: 32rpx 32rpx 40rpx;
  box-sizing: border-box;
  background: #ffffff;
  border-radius: 28rpx 28rpx 0 0;
  max-height: 86vh;
  overflow-y: auto;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.name {
  font-size: 34rpx;
  font-weight: 700;
  color: #1a1a1a;
}
.close {
  font-size: 44rpx;
  color: #999999;
  padding: 0 8rpx;
}
.price-row {
  margin-top: 12rpx;
  color: #ff4d2d;
}
.symbol {
  font-size: 24rpx;
}
.price {
  font-size: 40rpx;
  font-weight: 700;
}
.unit {
  font-size: 24rpx;
  color: #999999;
  margin-left: 4rpx;
}
.section {
  margin-top: 32rpx;
}
.section-title {
  font-size: 26rpx;
  color: #666666;
  margin-bottom: 16rpx;
}
.sku-list {
  display: flex;
  flex-wrap: wrap;
  gap: 16rpx;
}
.sku {
  display: flex;
  align-items: center;
  padding: 18rpx 24rpx;
  border: 2rpx solid #e5e5e5;
  border-radius: 12rpx;
  font-size: 26rpx;
  color: #1a1a1a;
}
.sku--active {
  border-color: #ff6b35;
  background: #fff3ee;
  color: #ff4d2d;
}
.sku--sold-out {
  opacity: 0.45;
}
.sku-price {
  margin-left: 12rpx;
  font-size: 24rpx;
  color: #ff4d2d;
}
.sku-badge {
  margin-left: 10rpx;
  font-size: 20rpx;
  color: #ffffff;
  background: #999999;
  border-radius: 6rpx;
  padding: 2rpx 8rpx;
}
.no-spec {
  font-size: 26rpx;
  color: #888888;
}
.remark {
  width: 100%;
  height: 76rpx;
  padding: 0 20rpx;
  box-sizing: border-box;
  background: #f7f7f7;
  border-radius: 12rpx;
  font-size: 26rpx;
}
.footer {
  display: flex;
  align-items: center;
  gap: 24rpx;
  margin-top: 40rpx;
}
.stepper {
  display: flex;
  align-items: center;
  gap: 20rpx;
}
.step {
  width: 64rpx;
  height: 64rpx;
  line-height: 60rpx;
  text-align: center;
  border-radius: 32rpx;
  border: 2rpx solid #e5e5e5;
  font-size: 34rpx;
  color: #1a1a1a;
}
.step--disabled {
  opacity: 0.35;
}
.qty {
  min-width: 48rpx;
  text-align: center;
  font-size: 30rpx;
  color: #1a1a1a;
}
.confirm {
  flex: 1;
  height: 88rpx;
  line-height: 88rpx;
  border-radius: 44rpx;
  background: #ff6b35;
  color: #ffffff;
  font-size: 28rpx;
  border: none;
}
.confirm[disabled] {
  background: #f0b8a0;
}
</style>
