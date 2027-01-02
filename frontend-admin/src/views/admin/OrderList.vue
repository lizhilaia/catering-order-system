<script setup lang="ts">
import PageShell from '@/components/PageShell.vue'
import { Tickets } from '@element-plus/icons-vue'

import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index'
import { storeApi, type StoreVO } from '@/api/store'
import {
  ORDER_PAGE_SIZE,
  formatMoney,
  formatOrderTime,
  orderApi,
  type AdminOrderDetail,
  type AdminOrderRow,
  type OrderFilter
} from '@/api/order'
import { ORDER_STATUS_LIST, orderItemStatusType, orderStatusMeta } from '@/constants/orderStatus'
import { useUserStore } from '@/stores/user'
import { PERMISSIONS } from '@/auth/perms'
import { canReprintReceipt } from '@/constants/receipt'

const userStore = useUserStore()
const router = useRouter()
const canSwitchStore = computed(() => userStore.isHq)

const loading = ref(false)
const exporting = ref(false)
const stores = ref<StoreVO[]>([])
const activeStoreId = ref<number | null>(null)

const rows = ref<AdminOrderRow[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(ORDER_PAGE_SIZE)
const statusFilter = ref<number | undefined>(undefined)
const dateRange = ref<[string, string]>([today(), today()])

const drawerVisible = ref(false)
const detailLoading = ref(false)
const detail = ref<AdminOrderDetail | null>(null)

/** 按本地日历取今天，不用 toISOString（UTC 会在晚上 8 点后跳到明天）。 */
function today(): string {
  const now = new Date()
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
}

/** 门店口径与菜品列表一致：总部必选，店长隐藏选择器、由令牌决定。 */
function targetStoreId(): number | undefined {
  return canSwitchStore.value ? activeStoreId.value ?? undefined : undefined
}

/** 筛选条件只组这一处，列表与导出共用，杜绝「看到的」和「导出的」不一致。 */
function currentFilter(): OrderFilter {
  return {
    storeId: targetStoreId(),
    dateFrom: dateRange.value?.[0] || undefined,
    dateTo: dateRange.value?.[1] || undefined,
    status: statusFilter.value
  }
}

async function loadStores() {
  const data = await storeApi.page(1, 200)
  stores.value = data.list
  if (!activeStoreId.value && data.list.length > 0) {
    activeStoreId.value = data.list[0].id
  }
}

async function load() {
  loading.value = true
  try {
    const data = await orderApi.page({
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
  statusFilter.value = undefined
  dateRange.value = [today(), today()]
  pageNum.value = 1
  load()
}

/** 补打小票（I-25）：只读跳转已有小票页，不带 auto 参数、不自动弹打印对话框。 */
function reprintReceipt(row: AdminOrderRow): void {
  router.push(`/pos/receipt/${row.id}`)
}

/** 可见性由纯函数判定（constants/receipt.ts），此处只提供当前用户与行状态。 */
function canReprint(row: AdminOrderRow): boolean {
  return canReprintReceipt(
    { isHq: userStore.isHq, canSettle: userStore.can(PERMISSIONS.ORDER_SETTLE) },
    row.status
  )
}

async function openDetail(row: AdminOrderRow) {
  drawerVisible.value = true
  detailLoading.value = true
  detail.value = null
  try {
    detail.value = await orderApi.detail(row.id)
  } finally {
    detailLoading.value = false
  }
}

async function exportCsv() {
  exporting.value = true
  try {
    const filename = await orderApi.exportCsv(currentFilter())
    ElMessage.success(`已导出 ${filename}`)
  } finally {
    exporting.value = false
  }
}

onMounted(async () => {
  // 门店列表只有总部需要：收银员/店长无 store:view，调接口会 403 并中断后续加载
  if (canSwitchStore.value) await loadStores()
  await load()
})
</script>

<template>
  <PageShell title="订单管理" subtitle="查询订单、导出与退款" :icon="Tickets">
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
        <el-button :loading="exporting" data-testid="export-btn" @click="exportCsv">导出 CSV</el-button>

      </div>
    </template>

    <div class="filters">
      <el-date-picker
        v-model="dateRange"
        type="daterange"
        value-format="YYYY-MM-DD"
        range-separator="至"
        start-placeholder="开始日期"
        end-placeholder="结束日期"
        class="filter-date"
        data-testid="date-range"
      />
      <el-select v-model="statusFilter" placeholder="全部状态" clearable class="filter-item" data-testid="status-filter">
        <el-option v-for="s in ORDER_STATUS_LIST" :key="s.value" :label="s.label" :value="s.value" />
      </el-select>
      <el-button type="primary" data-testid="search-btn" @click="search">查询</el-button>
      <el-button @click="reset">重置</el-button>
    </div>

    <el-table v-loading="loading" :data="rows" empty-text="暂无订单" data-testid="order-table">
      <el-table-column prop="orderNo" label="订单号" min-width="190" />
      <el-table-column prop="tableNo" label="桌台" width="110" />
      <el-table-column label="来源" width="100">
        <template #default="{ row }">{{ row.sourceLabel }}</template>
      </el-table-column>
      <el-table-column label="金额" width="120" align="right">
        <template #default="{ row }">¥{{ formatMoney(row.payAmount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="orderStatusMeta(row.status).elType" size="small">{{ row.statusLabel }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="下单时间" width="190">
        <template #default="{ row }">{{ formatOrderTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row as AdminOrderRow)">详情</el-button>
          <span v-if="canReprint(row as AdminOrderRow)" :data-testid="`reprint-receipt-${row.id}`">
            <el-button
              link
              type="primary"
              data-testid="reprint-receipt-btn"
              @click="reprintReceipt(row as AdminOrderRow)"
            >
              补打小票
            </el-button>
          </span>
        </template>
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

    <!-- 详情只做展示：接单、出餐、结算分属 I-09 与 I-12，这里不放任何状态按钮；
         补打小票为只读跳转已有小票页，不改订单状态、不放状态变更按钮 -->
    <el-drawer v-model="drawerVisible" title="订单详情" size="720px" data-testid="detail-drawer">
      <div v-loading="detailLoading" class="drawer-body">
        <template v-if="detail">
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="订单号">{{ detail.orderNo }}</el-descriptions-item>
            <el-descriptions-item label="桌台">{{ detail.tableNo }}</el-descriptions-item>
            <el-descriptions-item label="来源">{{ detail.sourceLabel }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              <el-tag :type="orderStatusMeta(detail.status).elType" size="small">{{ detail.statusLabel }}</el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="下单时间">{{ formatOrderTime(detail.createdAt) }}</el-descriptions-item>
            <el-descriptions-item label="接单时间">{{ formatOrderTime(detail.acceptedAt) }}</el-descriptions-item>
            <el-descriptions-item label="出餐时间">{{ formatOrderTime(detail.readyAt) }}</el-descriptions-item>
            <el-descriptions-item label="结账时间">{{ formatOrderTime(detail.settledAt) }}</el-descriptions-item>
            <el-descriptions-item label="就餐人数">{{ detail.guestCount }}</el-descriptions-item>
            <el-descriptions-item label="整单备注">{{ detail.remark || '—' }}</el-descriptions-item>
          </el-descriptions>

          <el-divider content-position="left">明细</el-divider>
          <el-table :data="detail.items" size="small" empty-text="无明细">
            <el-table-column prop="dishName" label="菜品" min-width="120" />
            <el-table-column label="规格" width="90">
              <template #default="{ row }">{{ row.skuName || '无规格' }}</template>
            </el-table-column>
            <el-table-column label="单价" width="90" align="right">
              <template #default="{ row }">{{ formatMoney(row.price) }}</template>
            </el-table-column>
            <el-table-column prop="quantity" label="数量" width="70" align="right" />
            <el-table-column label="小计" width="90" align="right">
              <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
            </el-table-column>
            <el-table-column label="备注" min-width="110">
              <template #default="{ row }">{{ row.remark || '—' }}</template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="orderItemStatusType(row.status)" size="small">{{ row.statusLabel }}</el-tag>
              </template>
            </el-table-column>
          </el-table>

          <div class="amounts">
            <span>合计 ¥{{ formatMoney(detail.totalAmount) }}</span>
            <span>优惠 ¥{{ formatMoney(detail.discountAmount) }}</span>
            <span class="pay">应收 ¥{{ formatMoney(detail.payAmount) }}</span>
          </div>
        </template>
      </div>
    </el-drawer>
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

.pager {
  margin-top: 16px;
  justify-content: flex-end;
}

.drawer-body {
  min-height: 200px;
}

.amounts {
  display: flex;
  justify-content: flex-end;
  gap: 24px;
  margin-top: 16px;
  font-size: 14px;
  color: var(--el-text-color-secondary);
}

.amounts .pay {
  font-weight: 700;
  color: var(--el-color-danger);
}
</style>
