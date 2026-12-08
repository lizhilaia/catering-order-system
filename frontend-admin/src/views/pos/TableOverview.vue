<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { usePosStore } from '@/stores/pos'
import { useUserStore } from '@/stores/user'
import { ApiError } from '@/api/http'
import { posOrderApi } from '@/api/posOrder'
import { POS_ALL_AREAS, POS_SEARCH_SHORTCUT } from '@/constants/pos'
import { TABLE_STATUS, tableStatusMeta } from '@/constants/tableStatus'

/**
 * POS 桌台总览（I-11，任务书 P-01/P-02、7.3）。
 *
 * 布局口径：
 *   - 方格网格自适应列；右侧固定常用操作区，按钮高度 ≥48px；
 *   - 1024×768 下只纵向滚动，禁止横向滚动；
 *   - 桌号搜索支持扫码枪直接输入（输入即过滤、回车定位、F2 聚焦）。
 *
 * 状态只读：卡片只渲染接口/WS 的 status，再经 constants/tableStatus 映射；
 * 不提供下拉选状态，也不根据金额/订单数反推状态。
 */
const pos = usePosStore()
const userStore = useUserStore()
const router = useRouter()

const searchRef = ref<{ focus: () => void } | null>(null)

const connectionLabel = computed(() => {
  if (pos.connection === 'connected') {
    return '已连接'
  }
  if (pos.connection === 'connecting') {
    return '重连中'
  }
  return '已断开'
})

const areaValue = computed<string>({
  get: () => pos.area,
  set: (value: string) => {
    pos.area = value
  }
})

const metaOf = tableStatusMeta
const money = (value: number) => Number(value ?? 0).toFixed(2)

function focusSearch(): void {
  searchRef.value?.focus()
}

/** 扫码枪/键盘回车：精确桌号优先，否则第一条匹配；随后把焦点交给右侧操作区。 */
function locate(): void {
  const target = pos.selectFirstMatch()
  if (!target) {
    return
  }
  nextTick(() => {
    document.querySelector<HTMLElement>('[data-testid="pos-open-btn"]')?.focus()
  })
}

/** 开单：桌台必须 1/2，服务端裁决；空闲桌会提示先开台。 */
function goCreate(): void {
  if (pos.selected) {
    void router.push({ path: '/pos/order/new', query: { tableId: String(pos.selected.id) } })
  }
}

/** 结账：进入结算页后先发起结账（2→3），再由服务端校验是否全部出餐。 */
function goSettle(): void {
  if (pos.selected) {
    void router.push({ path: '/pos/settle', query: { tableId: String(pos.selected.id) } })
  }
}

/** 退款与整单取消：进入退款页，按订单号定位（扫码枪可直接输入）。 */
function goRefund(): void {
  void router.push('/pos/refund')
}

/** 交班对账：开班 / 交班 / 报表打印。 */
function goShift(): void {
  void router.push('/pos/shift')
}

/** 补打：待清台桌台取最近一张已结账订单，进入小票页（不自动打印，由用户点「打印小票」）。 */
async function goReprint(): Promise<void> {
  if (!pos.selected) {
    return
  }
  try {
    const target = await posOrderApi.lastSettled(pos.selected.id)
    void router.push(`/pos/receipt/${target.orderId}`)
  } catch (error) {
    pos.opError = error instanceof ApiError ? error.message : `查询可补打订单失败：${String(error)}`
  }
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === POS_SEARCH_SHORTCUT) {
    event.preventDefault()
    focusSearch()
  }
}

onMounted(async () => {
  window.addEventListener('keydown', onKeydown)
  await pos.start()
})

onUnmounted(() => {
  window.removeEventListener('keydown', onKeydown)
  pos.stop()
})
</script>

<template>
  <section class="pos-page" data-testid="pos-page">
    <header class="pos-top">
      <div class="conn" :class="`conn-${pos.connection}`" data-testid="pos-conn">
        <span class="dot" />
        <span>{{ connectionLabel }}</span>
      </div>
      <h1 class="title">收银台 · 桌台总览</h1>
      <span class="store">{{ userStore.storeLabel }}</span>
      <el-button class="refresh" size="large" :loading="pos.loading" data-testid="pos-refresh" @click="pos.loadAll()">
        刷新
      </el-button>
    </header>

    <p v-if="pos.authError" class="banner banner-error" data-testid="pos-auth-error">
      {{ pos.authError }}（请用门店账号登录）
    </p>
    <p v-if="pos.opError" class="banner banner-error" data-testid="pos-op-error">
      {{ pos.opError }}
    </p>
    <p v-if="!pos.authError && pos.connection !== 'connected'" class="banner" data-testid="pos-banner">
      推送{{ connectionLabel }}，正在按 1/2/4/8/16/30 秒退避重连；恢复后会自动整表刷新，也可点「刷新」。
    </p>

    <div class="pos-toolbar">
      <el-radio-group v-model="areaValue" class="area-filter" size="large" data-testid="pos-area-filter">
        <el-radio-button :value="POS_ALL_AREAS">全部</el-radio-button>
        <el-radio-button v-for="name in pos.areas" :key="name" :value="name">{{ name }}</el-radio-button>
      </el-radio-group>
      <el-input
        ref="searchRef"
        v-model="pos.keyword"
        class="search"
        size="large"
        clearable
        :placeholder="`扫码枪/键盘输入桌号，${POS_SEARCH_SHORTCUT} 聚焦`"
        data-testid="pos-search"
        @keyup.enter="locate"
      />
      <span class="counts" data-testid="pos-counts">
        共 {{ pos.tables.length }} 张 · 显示 {{ pos.filtered.length }} 张
      </span>
    </div>

    <div class="pos-body">
      <main class="pos-grid" data-testid="pos-grid">
        <button
          v-for="table in pos.filtered"
          :key="table.id"
          type="button"
          class="table-card"
          :class="{ selected: pos.selectedId === table.id }"
          :style="{ borderTopColor: metaOf(table.status).hex }"
          :data-testid="`pos-card-${table.tableNo}`"
          :data-table-no="table.tableNo"
          :data-status="table.status"
          :data-amount="money(table.amount)"
          @click="pos.select(table.id)"
        >
          <span class="table-no">{{ table.tableNo }}</span>
          <el-tag :type="metaOf(table.status).elType" effect="light" size="small">
            {{ metaOf(table.status).label }}
          </el-tag>
          <span class="table-area">{{ table.area }}</span>
          <span class="table-amount">¥{{ money(table.amount) }}</span>
        </button>
        <el-empty
          v-if="pos.filtered.length === 0"
          class="grid-empty"
          :description="pos.loading ? '加载中…' : '没有匹配的桌台'"
          :image-size="80"
        />
      </main>

      <aside class="pos-actions" data-testid="pos-detail">
        <template v-if="pos.selected">
          <div class="detail-no">{{ pos.selected.tableNo }}</div>
          <el-tag :type="metaOf(pos.selected.status).elType" effect="light" size="large">
            {{ metaOf(pos.selected.status).label }}
          </el-tag>
          <dl class="detail-list">
            <dt>区域</dt>
            <dd>{{ pos.selected.area }}</dd>
            <dt>当前金额</dt>
            <dd class="detail-amount" data-testid="pos-detail-amount">¥{{ money(pos.selected.amount) }}</dd>
          </dl>
          <el-button
            class="action-btn"
            type="primary"
            :loading="pos.actingId === pos.selected.id"
            data-testid="pos-open-btn"
            @click="pos.open()"
          >
            开台
          </el-button>
          <el-button
            class="action-btn"
            :loading="pos.actingId === pos.selected.id"
            data-testid="pos-clear-btn"
            @click="pos.clear()"
          >
            清台
          </el-button>
          <el-button
            class="action-btn"
            type="success"
            data-testid="pos-create-btn"
            @click="goCreate"
          >
            开单
          </el-button>
          <el-button
            class="action-btn"
            type="warning"
            data-testid="pos-settle-btn"
            @click="goSettle"
          >
            结账
          </el-button>
          <el-button
            v-if="pos.selected.status === TABLE_STATUS.PENDING_CLEAN"
            class="action-btn"
            type="info"
            data-testid="pos-reprint-btn"
            @click="goReprint"
          >
            重打小票
          </el-button>
          <el-button
            class="action-btn"
            type="danger"
            data-testid="pos-refund-btn"
            @click="goRefund"
          >
            退款
          </el-button>
          <el-button
            class="action-btn"
            data-testid="pos-shift-btn"
            @click="goShift"
          >
            交班
          </el-button>
          <p class="hint">
            开台仅允许 0→1，清台仅允许 4→0；状态由业务流程写入，服务端条件更新是唯一裁决。
            待清台桌台可补打最近一张已结账小票。
          </p>
        </template>
        <el-empty v-else description="点选桌台查看操作" :image-size="70" />
      </aside>
    </div>
  </section>
</template>

<style scoped>
.pos-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  overflow-x: hidden;
}

.pos-top {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--el-border-color-light);
}

.title {
  margin: 0;
  font-size: 24px;
  font-weight: 700;
}

.store {
  color: var(--el-text-color-regular);
  font-size: 14px;
}

.refresh {
  margin-left: auto;
  min-height: 48px;
}

.conn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 12px;
  border-radius: 999px;
  font-size: 14px;
  background: var(--status-info-bg);
  color: var(--el-text-color-regular);
}

.conn .dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: var(--el-text-color-secondary);
}

.conn-connected {
  background: var(--status-success-bg);
  color: var(--status-success-fg);
}

.conn-connected .dot {
  background: var(--status-success-fg);
}

.conn-connecting {
  background: var(--status-warning-bg);
  color: var(--status-warning-fg);
}

.conn-connecting .dot {
  background: var(--status-warning-fg);
}

.conn-disconnected {
  background: var(--status-danger-bg);
  color: var(--status-danger-fg);
}

.conn-disconnected .dot {
  background: var(--status-danger-fg);
}

.banner {
  margin: 0;
  padding: 10px 16px;
  border-radius: 10px;
  background: var(--status-warning-bg);
  color: var(--status-warning-fg);
  font-size: 14px;
}

.banner-error {
  background: var(--status-danger-bg);
  color: var(--status-danger-fg);
}

.pos-toolbar {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}

.area-filter {
  max-width: 100%;
  flex-wrap: wrap;
}

.search {
  width: 280px;
  max-width: 100%;
}

.counts {
  color: var(--el-text-color-regular);
  font-size: 14px;
}

.pos-body {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  height: calc(100vh - 260px);
  min-height: 360px;
  min-width: 0;
}

.pos-grid {
  flex: 1;
  min-width: 0;
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(170px, 1fr));
  gap: 12px;
  align-content: start;
  overflow-y: auto;
  padding: 2px;
}

.grid-empty {
  grid-column: 1 / -1;
}

.table-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  min-height: 132px;
  padding: 10px 14px 12px;
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-top: 6px solid var(--el-border-color);
  border-radius: 10px;
  cursor: pointer;
  text-align: left;
  font: inherit;
  color: inherit;
}

.table-card:hover {
  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.08);
}

.table-card.selected {
  outline: 3px solid var(--el-color-primary);
  outline-offset: 1px;
}

.table-no {
  font-size: 24px;
  font-weight: 700;
  line-height: 1.2;
}

.table-area {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.table-amount {
  margin-top: auto;
  font-size: 18px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.pos-actions {
  flex: 0 0 240px;
  width: 240px;
  max-height: 100%;
  overflow-y: auto;
  padding: 16px;
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-radius: 12px;
}

.detail-no {
  font-size: 30px;
  font-weight: 700;
  margin-bottom: 8px;
}

.detail-list {
  display: grid;
  grid-template-columns: 72px 1fr;
  gap: 6px 8px;
  margin: 14px 0 16px;
  font-size: 14px;
}

.detail-list dt {
  color: var(--el-text-color-secondary);
}

.detail-list dd {
  margin: 0;
  color: var(--el-text-color-primary);
}

.detail-amount {
  font-size: 20px;
  font-weight: 700;
}

.action-btn {
  width: 100%;
  height: 48px;
  margin-left: 0;
  font-size: 18px;
}

.action-btn + .action-btn {
  margin-top: 10px;
}

.hint {
  margin: 14px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

@media (max-width: 900px) {
  .pos-body {
    flex-direction: column;
    height: auto;
  }

  .pos-actions {
    width: 100%;
    flex-basis: auto;
  }
}
</style>