<script setup lang="ts">
import PageShell from '@/components/PageShell.vue'
import { ChatDotRound } from '@element-plus/icons-vue'

import { computed, onMounted, ref } from 'vue'
import { storeApi } from '@/api/store'
import { formatOrderTime } from '@/api/order'
import {
  REVIEW_PAGE_SIZE,
  reviewApi,
  type AdminReviewRow,
  type ReviewFilter
} from '@/api/review'
import { useUserStore } from '@/stores/user'

/**
 * 评价管理：查看顾客对已结账订单的评分与文字评价。
 * 门店口径与订单列表一致：总部必选门店，店长只看本店（由令牌决定）。
 */
const userStore = useUserStore()
const canSwitchStore = computed(() => userStore.isHq)

const loading = ref(false)
const stores = ref<{ id: number; storeName: string }[]>([])
const activeStoreId = ref<number | null>(null)

const rows = ref<AdminReviewRow[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(REVIEW_PAGE_SIZE)
const ratingFilter = ref<number | undefined>(undefined)
const dateRange = ref<[string, string] | null>(null)

const RATING_OPTIONS = [5, 4, 3, 2, 1]

function targetStoreId(): number | undefined {
  return canSwitchStore.value ? activeStoreId.value ?? undefined : undefined
}

function currentFilter(): ReviewFilter {
  return {
    storeId: targetStoreId(),
    dateFrom: dateRange.value?.[0] || undefined,
    dateTo: dateRange.value?.[1] || undefined,
    rating: ratingFilter.value
  }
}

async function loadStores() {
  const data = await storeApi.page(1, 200)
  stores.value = data.list.map((s) => ({ id: s.id, storeName: s.storeName }))
  if (!activeStoreId.value && stores.value.length > 0) {
    activeStoreId.value = stores.value[0].id
  }
}

async function load() {
  loading.value = true
  try {
    const data = await reviewApi.page({
      ...currentFilter(),
      pageNum: pageNum.value,
      pageSize: pageSize.value
    })
    rows.value = data.list
    total.value = data.total
  } finally {
    loading.value = false
  }
}

function search() {
  pageNum.value = 1
  load()
}

function reset() {
  ratingFilter.value = undefined
  dateRange.value = null
  pageNum.value = 1
  load()
}

function stars(rating: number): string {
  const count = Math.max(0, Math.min(5, Number(rating) || 0))
  return '★'.repeat(count)
}

onMounted(async () => {
  if (canSwitchStore.value) await loadStores()
  await load()
})
</script>

<template>
  <PageShell title="评价管理" subtitle="查看顾客对已结账订单的评分与评价" :icon="ChatDotRound">
    <template #actions>
      <div class="actions">
        <el-select
          v-if="canSwitchStore"
          v-model="activeStoreId"
          placeholder="选择门店"
          class="store-switch"
          data-testid="store-switch"
          @change="search"
        >
          <el-option v-for="s in stores" :key="s.id" :label="s.storeName" :value="s.id" />
        </el-select>
      </div>
    </template>

    <div class="filters">
      <el-date-picker
        v-model="dateRange"
        type="daterange"
        value-format="YYYY-MM-DD"
        range-separator="至"
        start-placeholder="评价开始日期"
        end-placeholder="评价结束日期"
        class="filter-date"
        data-testid="date-range"
      />
      <el-select v-model="ratingFilter" placeholder="全部评分" clearable class="filter-item" data-testid="rating-filter">
        <el-option v-for="r in RATING_OPTIONS" :key="r" :label="`${r} 星`" :value="r" />
      </el-select>
      <el-button type="primary" data-testid="search-btn" @click="search">查询</el-button>
      <el-button @click="reset">重置</el-button>
    </div>

    <el-table v-loading="loading" :data="rows" empty-text="暂无评价" data-testid="review-table">
      <el-table-column prop="orderNo" label="订单号" min-width="190" />
      <el-table-column prop="tableNo" label="桌台" width="110" />
      <el-table-column label="评分" width="160">
        <template #default="{ row }">
          <span class="stars">{{ stars(row.rating) }}</span>
          <span class="rating-text">{{ row.rating }} 星</span>
        </template>
      </el-table-column>
      <el-table-column label="评价内容" min-width="260">
        <template #default="{ row }">
          <span v-if="row.content">{{ row.content }}</span>
          <span v-else class="muted">（无文字评价）</span>
        </template>
      </el-table-column>
      <el-table-column label="评价时间" width="190">
        <template #default="{ row }">{{ formatOrderTime(row.createdAt) }}</template>
      </el-table-column>
    </el-table>

    <el-pagination
      v-model:current-page="pageNum"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      class="pager"
      @current-change="load"
      @size-change="search"
    />
  </PageShell>
</template>

<style scoped>
.actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.store-switch {
  width: 200px;
}

.filters {
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
}

.filter-item {
  width: 160px;
}

.filter-date {
  width: 300px;
}

.stars {
  color: var(--el-color-warning);
  font-size: 15px;
  letter-spacing: 1px;
}

.rating-text {
  margin-left: 8px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.muted {
  color: var(--el-text-color-placeholder);
}

.pager {
  margin-top: 16px;
  justify-content: flex-end;
}
</style>
