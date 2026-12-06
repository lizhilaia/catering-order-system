<template>
  <view class="category-bar">
    <scroll-view scroll-x class="scroll" :show-scrollbar="false">
      <view class="inner">
        <view
          v-for="item in items"
          :key="item.id"
          class="tab"
          :class="{ active: item.id === modelValue }"
          @tap="select(item.id)"
        >
          {{ item.categoryName }}
        </view>
      </view>
    </scroll-view>
  </view>
</template>

<script setup lang="ts">
import type { CustomerCategory } from '../api/customer'

defineProps<{
  items: CustomerCategory[]
  modelValue: number
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: number): void
}>()

function select(id: number) {
  emit('update:modelValue', id)
}
</script>

<style scoped>
.category-bar {
  position: sticky;
  top: 0;
  z-index: 10;
  background: #ffffff;
  border-bottom: 1rpx solid #ededed;
}
.scroll {
  width: 100%;
  white-space: nowrap;
}
.inner {
  display: inline-flex;
  padding: 0 12rpx;
}
.tab {
  padding: 26rpx 28rpx;
  font-size: 28rpx;
  color: #666666;
  border-bottom: 4rpx solid transparent;
  white-space: nowrap;
}
.tab.active {
  color: #1a1a1a;
  font-weight: 600;
  border-bottom-color: #ff6b35;
}
</style>