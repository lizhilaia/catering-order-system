<script setup lang="ts">
import PageShell from '@/components/PageShell.vue'
import { DataAnalysis } from '@element-plus/icons-vue'

import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ApiError } from '@/api/http'
import { storeApi, type StoreVO } from '@/api/store'
import { reportApi, type ReportSort, type ReportSummary } from '@/api/report'
import { useUserStore } from '@/stores/user'

/**
 * 统计报表（I-15，任务书 3.4 A-08、4.3、10.2）。
 *
 * 口径全部来自服务端（前端不做任何金额计算）：净营业额 = 毛额 − 已通过退款；
 * 时段分布按结账时间（settled_at）归组；菜品金额是**折前小计**，与净营业额不可直接相加。
 *
 * 图表零依赖：时段用内联 SVG（柱 = 营业额 / 折线 = 订单量），菜品用 CSS 横条；
 * 图例固定在绘图区之外，x 轴每 2 小时一个刻度 + 末尾 23，1366 宽度下文字不重叠。
 */
const route = useRoute()
const userStore = useUserStore()
const canSwitchStore = computed(() => userStore.isHq)

const stores = ref<StoreVO[]>([])
/** 'ALL' = 总部跨店汇总；数字 = 单店下钻 */
const scopeValue = ref<'ALL' | number>('ALL')
const dateRange = ref<[string, string]>([today(), today()])
const sort = ref<ReportSort>('sales')

const data = ref<ReportSummary | null>(null)
const loading = ref(false)
const error = ref('')

function today(): string {
  const now = new Date()
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
}

function money(value: number | null | undefined): string {
  return (Number(value ?? 0)).toFixed(2)
}

async function loadStores(): Promise<void> {
  if (!canSwitchStore.value) {
    return
  }
  const page = await storeApi.page(1, 200)
  stores.value = page.list
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    data.value = await reportApi.summary({
      storeId: canSwitchStore.value && typeof scopeValue.value === 'number' ? scopeValue.value : undefined,
      dateFrom: dateRange.value?.[0] || undefined,
      dateTo: dateRange.value?.[1] || undefined,
      sort: sort.value
    })
  } catch (cause) {
    error.value = cause instanceof ApiError ? cause.message : `加载报表失败：${String(cause)}`
  } finally {
    loading.value = false
  }
}

// ---------------------------------------------------------------- 图表派生数据

/** SVG 画布与内边距；柱宽按容器自适应并封顶 24px（钉死项 10）。 */
const SVG_W = 1000
const SVG_H = 280
const PAD_L = 44
const PAD_R = 16
const PAD_T = 12
const PAD_B = 28
const PLOT_W = SVG_W - PAD_L - PAD_R
const PLOT_H = SVG_H - PAD_T - PAD_B
const PLOT_BOTTOM = PAD_T + PLOT_H
const SLOT = PLOT_W / 24
const BAR_W = Math.min(24, SLOT * 0.6)

const hours = computed(() => data.value?.hours ?? [])
const maxRevenue = computed(() => Math.max(0.01, ...hours.value.map((item) => Number(item.revenue))))
const maxOrders = computed(() => Math.max(1, ...hours.value.map((item) => item.orderCount)))

const bars = computed(() =>
  hours.value
    .map((item) => {
      const height = (Number(item.revenue) / maxRevenue.value) * PLOT_H
      return {
        hour: item.hour,
        x: PAD_L + SLOT * item.hour + (SLOT - BAR_W) / 2,
        y: PLOT_BOTTOM - height,
        height: height,
        revenue: Number(item.revenue),
        orderCount: item.orderCount
      }
    })
    .filter((bar) => bar.height > 0)
)

const linePoints = computed(() =>
  hours.value
    .map((item) => {
      const x = PAD_L + SLOT * item.hour + SLOT / 2
      const y = PLOT_BOTTOM - (item.orderCount / maxOrders.value) * PLOT_H
      return `${x.toFixed(1)},${y.toFixed(1)}`
    })
    .join(' ')
)

/** y 轴 5 个刻度（0 / 25% / 50% / 75% / 100%），文字在绘图区左侧，不与 x 轴标签同排。 */
const yTicks = computed(() =>
  [0, 0.25, 0.5, 0.75, 1].map((ratio) => ({
    y: PLOT_BOTTOM - PLOT_H * ratio,
    label: (maxRevenue.value * ratio).toFixed(0)
  }))
)

/** x 轴每 2 小时一个刻度 + 末尾 23；12 个标签，间距 = 2 个 slot，1366 下不重叠。 */
const xTicks = computed(() => [0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 23])

const isEmpty = computed(() => {
  const summary = data.value
  if (!summary) {
    return false
  }
  return summary.kpi.orderCount === 0 && summary.topDishes.length === 0 && summary.kpi.cancelledCount === 0
})

const topMax = computed(() => Math.max(0.01, ...(data.value?.topDishes ?? []).map((row) => Number(row.amount))))

function barWidth(value: number): string {
  return `${Math.max(2, (Number(value) / topMax.value) * 100).toFixed(1)}%`
}

function scopeLabel(): string {
  if (!data.value) {
    return ''
  }
  return data.value.scope.mode === 'ALL' ? '全部门店汇总' : data.value.scope.storeName
}

function scopeHint(): string {
  return canSwitchStore.value ? '切换门店：全部门店汇总 / 单店下钻' : '店长账号只统计本店'
}

onMounted(async () => {
  const from = typeof route.query.dateFrom === 'string' ? route.query.dateFrom : ''
  const to = typeof route.query.dateTo === 'string' ? route.query.dateTo : ''
  if (from && to) {
    dateRange.value = [from, to]
  }
  const sortQuery = typeof route.query.sort === 'string' ? route.query.sort : ''
  if (sortQuery === 'amount' || sortQuery === 'sales') {
    sort.value = sortQuery
  }
  await loadStores()
  const scopeQuery = typeof route.query.storeId === 'string' ? Number(route.query.storeId) : 0
  if (canSwitchStore.value && scopeQuery > 0) {
    scopeValue.value = scopeQuery
  }
  await load()
})

watch([scopeValue, sort], () => {
  void load()
})
</script>

<template>
  <div
    class="report-page"
    data-testid="report-page"
    :data-scope-mode="data?.scope.mode ?? ''"
    :data-order-count="data?.kpi.orderCount ?? 0"
    :data-gross="data?.kpi.grossRevenue ?? 0"
  >
    <PageShell title="统计报表" subtitle="营业额、订单量与菜品排行，可按门店汇总或下钻" :icon="DataAnalysis">
    <el-card shadow="never" class="toolbar-card">
      <div class="toolbar">
        <div class="toolbar-left">
          
          <el-tag v-if="data" type="info" size="small" data-testid="report-scope-tag">{{ scopeLabel() }}</el-tag>
          <span class="hint">{{ scopeHint() }}</span>
        </div>
        <div class="toolbar-right">
          <el-select
            v-if="canSwitchStore"
            v-model="scopeValue"
            class="store-switch"
            data-testid="report-store-switch"
          >
            <el-option label="全部门店（汇总）" value="ALL" />
            <el-option v-for="item in stores" :key="item.id" :label="item.storeName" :value="item.id" />
          </el-select>
          <el-date-picker
            v-model="dateRange"
            type="daterange"
            unlink-panels
            value-format="YYYY-MM-DD"
            :clearable="false"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            class="range-picker"
            data-testid="report-range"
            @change="load"
          />
          <el-radio-group v-model="sort" size="default" data-testid="report-sort">
            <el-radio-button label="sales" data-testid="report-sort-sales">按销量</el-radio-button>
            <el-radio-button label="amount" data-testid="report-sort-amount">按金额</el-radio-button>
          </el-radio-group>
          <el-button type="primary" :loading="loading" data-testid="report-refresh" @click="load">刷新</el-button>
        </div>
      </div>
      <div v-if="error" class="error" data-testid="report-error">{{ error }}</div>
      <div v-else-if="data" class="range-line" data-testid="report-range-line">
        统计区间 {{ data.range.from }} ~ {{ data.range.to }}（{{ data.range.days }} 天，按结账时间归集；取消按创建时间）
      </div>
    </el-card>

    <div v-if="data" class="kpi-grid" v-loading="loading">
      <div class="kpi kpi-main" data-testid="report-kpi-net">
        <span class="kpi-label">净营业额（毛额 − 已通过退款）</span>
        <span class="kpi-value">¥{{ money(data.kpi.netRevenue) }}</span>
      </div>
      <div class="kpi" data-testid="report-kpi-gross">
        <span class="kpi-label">毛营业额</span>
        <span class="kpi-value">¥{{ money(data.kpi.grossRevenue) }}</span>
      </div>
      <div class="kpi" data-testid="report-kpi-refund">
        <span class="kpi-label">退款（已通过）</span>
        <span class="kpi-value">¥{{ money(data.kpi.refundAmount) }}</span>
      </div>
      <div class="kpi" data-testid="report-kpi-pending">
        <span class="kpi-label">待审核退款（不扣净额）</span>
        <span class="kpi-value">¥{{ money(data.kpi.pendingRefundAmount) }}</span>
      </div>
      <div class="kpi" data-testid="report-kpi-discount">
        <span class="kpi-label">优惠合计</span>
        <span class="kpi-value">¥{{ money(data.kpi.discountAmount) }}</span>
      </div>
      <div class="kpi" data-testid="report-kpi-orders">
        <span class="kpi-label">订单量</span>
        <span class="kpi-value">{{ data.kpi.orderCount }}</span>
      </div>
      <div class="kpi" data-testid="report-kpi-cancelled">
        <span class="kpi-label">已取消</span>
        <span class="kpi-value">{{ data.kpi.cancelledCount }}</span>
      </div>
    </div>

    <el-card v-if="data" shadow="never" class="chart-card">
      <template #header>
        <div class="card-header">
          <span>营业时段分布（按结账时间）</span>
          <span class="card-hint">柱 = 营业额（左轴，元）；折线 = 订单量（右轴）</span>
        </div>
      </template>
      <div v-if="isEmpty" class="empty" data-testid="report-empty">
        当前时间窗没有已结账订单，换一个日期或门店再看。
      </div>
      <div v-else class="chart-wrap">
        <div class="legend" data-testid="report-legend">
          <span class="legend-item"><i class="dot dot-bar" />营业额</span>
          <span class="legend-item"><i class="dot dot-line" />订单量</span>
        </div>
        <svg
          class="hourly"
          viewBox="0 0 1000 280"
          preserveAspectRatio="none"
          role="img"
          aria-label="营业时段分布"
          data-testid="report-hourly-svg"
        >
          <line
            v-for="tick in yTicks"
            :key="`grid-${tick.y}`"
            :x1="PAD_L"
            :x2="SVG_W - PAD_R"
            :y1="tick.y"
            :y2="tick.y"
            class="grid"
          />
          <text
            v-for="tick in yTicks"
            :key="`y-${tick.y}`"
            :x="PAD_L - 8"
            :y="tick.y + 4"
            text-anchor="end"
            class="axis-text"
          >{{ tick.label }}</text>
          <rect
            v-for="bar in bars"
            :key="`bar-${bar.hour}`"
            :x="bar.x"
            :y="bar.y"
            :width="BAR_W"
            :height="bar.height"
            class="bar"
            rx="2"
          >
            <title>{{ bar.hour }} 时：¥{{ money(bar.revenue) }} / {{ bar.orderCount }} 单</title>
          </rect>
          <polyline :points="linePoints" class="line" />
          <text
            v-for="hour in xTicks"
            :key="`x-${hour}`"
            :x="PAD_L + SLOT * hour + SLOT / 2"
            :y="SVG_H - 8"
            text-anchor="middle"
            class="axis-text"
          >{{ hour }}</text>
        </svg>
      </div>
    </el-card>

    <div class="bottom-grid">
      <el-card v-if="data" shadow="never" class="top-card">
        <template #header>
          <div class="card-header">
            <span>菜品排行 TOP 10（{{ sort === 'sales' ? '按销量' : '按金额' }}）</span>
            <span class="card-hint">金额为折前小计，优惠是整单级、无法分摊到行，因此合计不等于净营业额</span>
          </div>
        </template>
        <div v-if="data.topDishes.length === 0" class="empty" data-testid="report-top-empty">当前时间窗没有销量</div>
        <ol v-else class="top-list" data-testid="report-top-list">
          <li v-for="(row, index) in data.topDishes" :key="row.dishId" class="top-row" data-testid="report-dish-row">
            <span class="rank">{{ index + 1 }}</span>
            <span class="dish-name" :title="row.dishName">{{ row.dishName }}</span>
            <span class="bar-track"><i class="bar-fill" :style="{ width: barWidth(row.amount) }" /></span>
            <span class="dish-numbers">{{ row.quantity }} 份 / ¥{{ money(row.amount) }}</span>
          </li>
        </ol>
      </el-card>

      <el-card v-if="data && data.scope.mode === 'ALL'" shadow="never" class="store-card">
        <template #header>
          <div class="card-header">
            <span>门店明细（跨店汇总）</span>
            <span class="card-hint">零营业门店补 0，门店清单与数据量无关</span>
          </div>
        </template>
        <el-table :data="data.stores" size="small" data-testid="report-store-table">
          <el-table-column prop="storeName" label="门店" min-width="140" />
          <el-table-column label="订单量" width="90">
            <template #default="{ row }">{{ row.orderCount }}</template>
          </el-table-column>
          <el-table-column label="毛额" width="110">
            <template #default="{ row }">¥{{ money(row.grossRevenue) }}</template>
          </el-table-column>
          <el-table-column label="退款" width="110">
            <template #default="{ row }">¥{{ money(row.refundAmount) }}</template>
          </el-table-column>
          <el-table-column label="净额" width="110">
            <template #default="{ row }">¥{{ money(row.netRevenue) }}</template>
          </el-table-column>
          <el-table-column label="下钻" width="90">
            <template #default="{ row }">
              <el-button link type="primary" :data-testid="`report-drill-${row.storeId}`"
                         @click="scopeValue = row.storeId">查看</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </div>
  </PageShell>
  </div>
</template>

<style scoped>
.report-page {
  display: flex;
  flex-direction: column;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.title {
  font-size: 16px;
}

.hint,
.card-hint,
.range-line {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.error {
  margin-top: 8px;
  color: var(--el-color-danger);
  font-size: 13px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 12px;
}

.kpi {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 14px 16px;
  background: var(--el-fill-color-blank);
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
}

.kpi-main {
  border-color: var(--el-color-primary-light-5);
}

.kpi-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.kpi-value {
  font-size: 22px;
  font-weight: 600;
}

.card-header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.chart-wrap {
  position: relative;
}

.legend {
  display: flex;
  gap: 16px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin-bottom: 4px;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.dot {
  width: 10px;
  height: 10px;
  border-radius: 2px;
  display: inline-block;
}

.dot-bar {
  background: var(--el-color-primary);
}

.dot-line {
  background: var(--el-color-warning);
  border-radius: 50%;
}

.hourly {
  width: 100%;
  height: 280px;
}

.grid {
  stroke: var(--el-border-color-lighter);
  stroke-width: 1;
}

.axis-text {
  fill: var(--el-text-color-secondary);
  font-size: 11px;
}

.bar {
  fill: var(--el-color-primary-light-3);
}

.line {
  fill: none;
  stroke: var(--el-color-warning);
  stroke-width: 2;
}

.empty {
  padding: 24px;
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.bottom-grid {
  display: grid;
  grid-template-columns: minmax(360px, 1fr) minmax(360px, 1fr);
  gap: 12px;
}

@media (max-width: 1180px) {
  .bottom-grid {
    grid-template-columns: 1fr;
  }
}

.top-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.top-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 0;
  font-size: 13px;
}

.rank {
  width: 20px;
  color: var(--el-text-color-secondary);
}

.dish-name {
  width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bar-track {
  flex: 1;
  height: 10px;
  background: var(--el-fill-color-light);
  border-radius: 5px;
  overflow: hidden;
}

.bar-fill {
  display: block;
  height: 100%;
  background: var(--el-color-primary-light-3);
}

.dish-numbers {
  width: 150px;
  text-align: right;
  color: var(--el-text-color-regular);
}
</style>