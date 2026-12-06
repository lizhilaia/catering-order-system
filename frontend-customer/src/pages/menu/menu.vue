<template>
  <view class="page">
    <view class="header">
      <view class="store">{{ context?.storeName || '—' }}</view>
      <view class="table">桌台 {{ context?.tableNo || '—' }}</view>
    </view>

    <CategoryBar v-model="activeCategory" :items="categories" />

    <view v-if="loading" class="state">加载中…</view>
    <view v-else-if="errorMessage" class="state state--error">
      <view>{{ errorMessage }}</view>
      <button class="retry" @tap="reload">重新扫码</button>
    </view>
    <view v-else-if="!dishes.length" class="state">本分类暂无在售菜品</view>

    <view v-else class="list">
      <DishCard
        v-for="dish in dishes"
        :key="dish.id"
        :dish="dish"
        @open="openDetail"
        @add="openSpec"
      />
    </view>

    <CartBar :count="totalCount" :amount="totalAmount" @checkout="checkout" />
    <DishSpecPopup
      :visible="popupVisible"
      :dish="popupDish"
      @close="popupVisible = false"
      @confirm="confirmAdd"
    />
  </view>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app'
import CategoryBar from '../../components/CategoryBar.vue'
import DishCard from '../../components/DishCard.vue'
import CartBar from '../../components/CartBar.vue'
import DishSpecPopup from '../../components/DishSpecPopup.vue'
import {
  fetchCategories,
  fetchDishes,
  fetchDish,
  type CustomerCategory,
  type CustomerDish,
  type CustomerSku
} from '../../api/customer'
import { clearAll, getToken } from '../../api/request'
import { useTable } from '../../stores/table'
import { useCart } from '../../stores/cart'

const categories = ref<CustomerCategory[]>([])
const dishes = ref<CustomerDish[]>([])
const activeCategory = ref(0)
const loading = ref(false)
const errorMessage = ref('')

const popupVisible = ref(false)
const popupDish = ref<CustomerDish | null>(null)

const { table: context, refresh } = useTable()
const { totalCount, totalAmount, addLine } = useCart()

onShow(() => {
  refresh()
  if (!getToken()) {
    // 会话丢失（关标签页 / 重换失败）时回扫码入口，不留在空白页
    uni.redirectTo({ url: '/pages/index/index' })
    return
  }
  loadAll()
})

onPullDownRefresh(async () => {
  await loadAll()
  uni.stopPullDownRefresh()
})

// 切换分类即重拉列表；分类本身只拉一次，切换时不动分类条
watch(activeCategory, () => loadAll())

async function loadAll() {
  loading.value = true
  errorMessage.value = ''
  try {
    if (!categories.value.length) {
      categories.value = await fetchCategories()
    }
    dishes.value = await fetchDishes(activeCategory.value)
  } catch (e) {
    handleError(e)
  } finally {
    loading.value = false
  }
}

function reload() {
  clearAll()
  uni.redirectTo({ url: '/pages/index/index' })
}

function handleError(e: unknown) {
  const error = e as { message?: string }
  errorMessage.value = error.message || '加载失败，请下拉刷新'
  if (errorMessage.value.includes('重新扫码')) {
    clearAll()
  }
}

function openDetail(dish: CustomerDish) {
  uni.navigateTo({ url: `/pages/dish-detail/dish-detail?dishId=${dish.id}` })
}

/**
 * 点「+」加购：列表不返回规格，必须先取详情拿 skuId 与规格售罄状态。
 * 详情不缓存（I-05 口径），单次点击一次请求，换来的是规格与库存永远是最新的。
 */
async function openSpec(dish: CustomerDish) {
  try {
    const detail = await fetchDish(dish.id)
    if (detail.soldOut) {
      uni.showToast({ title: '该菜品已售罄', icon: 'none' })
      return
    }
    popupDish.value = detail
    popupVisible.value = true
  } catch (e) {
    uni.showToast({ title: (e as { message?: string }).message || '菜品不存在', icon: 'none' })
  }
}

function confirmAdd(payload: { sku: CustomerSku | null; quantity: number; remark: string }) {
  const dish = popupDish.value
  if (!dish) {
    return
  }
  addLine(dish, payload.sku, payload.quantity, payload.remark)
  popupVisible.value = false
  uni.showToast({ title: '已加入购物车', icon: 'none' })
}

function checkout() {
  if (totalCount.value <= 0) {
    return
  }
  uni.navigateTo({ url: '/pages/order-confirm/order-confirm' })
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  padding-bottom: 200rpx;
  background: #f7f7f7;
}
.header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: 28rpx 28rpx 24rpx;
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
.list {
  padding: 24rpx;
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
