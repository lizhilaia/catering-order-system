<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { usePosOrderStore } from '@/stores/posOrder'
import { PAY_METHOD, PAY_METHODS, PAY_STATUS, payMethodLabel } from '@/constants/payment'
import { ORDER_ITEM_STATUS, ORDER_STATUS } from '@/constants/orderStatus'
import { useUserStore } from '@/stores/user'
import { ROLE_CODES } from '@/auth/perms'

/**
 * POS 结账 / 结算页（I-12，任务书 P-06、4.5、7.3）。
 *
 * 流程：发起结账（桌台 2→3）→ 选订单 → 选支付方式与优惠 → 结算。
 * 现金/银行卡即时完成；微信/支付宝生成<b>模拟支付单</b>，展示 MOCKPAY 标识并轮询，
 * 「演示：触发支付成功」按钮在 UI 上明确标注模拟，不接任何真实支付通道。
 *
 * 状态与金额只读后端：桌台/订单状态标签、total/discount/pay 全部渲染接口返回值。
 */
const route = useRoute()
const router = useRouter()
const store = usePosOrderStore()
const userStore = useUserStore()

const tableId = computed(() => Number(route.query.tableId ?? 0))
const keyword = ref('')
const selectedId = ref<number | null>(null)
const method = ref<number>(PAY_METHOD.CASH)
const discountPercent = ref<number>(100)
const giftItemIds = ref<number[]>([])
const roundOff = ref(false)
const notice = ref('')
const mockPayNo = ref('')
/** 结账成功后只进入一次小票页，避免轮询与演示入口双路径重复触发自动打印。 */
const receiptOpened = ref(false)

const orders = computed(() => {
  const key = keyword.value.trim().toLowerCase()
  const list = store.table?.orders ?? []
  if (key === '') {
    return list
  }
  return list.filter((order) =>
    order.orderNo.toLowerCase().includes(key) || (store.table?.tableNo ?? '').toLowerCase().includes(key)
  )
})

const selected = computed(() => orders.value.find((order) => order.id === selectedId.value) ?? null)
const detail = computed(() => (store.order && store.order.id === selectedId.value ? store.order : null))
const canSettle = computed(() => selected.value?.status === ORDER_STATUS.READY)

/**
 * 单品赠送仅店长及以上：后端 PosDiscountPolicy.giftAllowed 的口径是 roleCode != CASHIER，
 * 这里同口径判断，收银员直接不渲染勾选框（点了也会被服务端 403）。
 */
const canGift = computed(() => userStore.user?.roleCode !== ROLE_CODES.CASHIER)

/** 折扣总额上限文案：收银员 10%、店长 30%（后端 PosDiscountPolicy 常量；POS 对总部 403 不可达）。 */
const discountLimitText = computed(() =>
  userStore.user?.roleCode === ROLE_CODES.MANAGER ? '30%' : '10%'
)
const mockPending = computed(
  () => store.payment !== null && store.payment.status === PAY_STATUS.PENDING
)

function money(value: number | null | undefined): string {
  return Number(value ?? 0).toFixed(2)
}

/**
 * 赠送勾选。
 *
 * 不用 `v-model` 直接绑 `giftItemIds`：el-checkbox 的 modelValue 类型只声明了
 * boolean / string / number，绑数组虽然运行时可用（未文档化的分支），但过不了类型检查，
 * 也容易在后续升级时被改坏。这里显式维护数组，语义更清楚。
 */
function toggleGift(itemId: number, checked: boolean): void {
  const next = new Set(giftItemIds.value)
  if (checked) {
    next.add(itemId)
  } else {
    next.delete(itemId)
  }
  giftItemIds.value = Array.from(next)
}

function labelOfMethod(value: number | null | undefined): string {
  return payMethodLabel(value)
}

async function selectOrder(orderId: number): Promise<void> {
  selectedId.value = orderId
  store.payment = null
  mockPayNo.value = ''
  store.stopPolling()
  giftItemIds.value = []
  await store.loadOrder(orderId)
}

/** 结账成功 → 小票预览（auto=1 自动打印一次）；同一页面生命周期内只跳一次。 */
function goReceipt(orderId: number): void {
  if (receiptOpened.value) {
    return
  }
  receiptOpened.value = true
  void router.push({ path: `/pos/receipt/${orderId}`, query: { auto: '1' } })
}

async function refreshTable(): Promise<void> {
  await store.loadTable(tableId.value)
  if (!orders.value.some((order) => order.id === selectedId.value)) {
    selectedId.value = null
  }
}

async function checkout(): Promise<void> {
  notice.value = ''
  const result = await store.checkout(tableId.value)
  if (result) {
    notice.value = `已发起结账：桌台 ${result.tableNo} → ${result.tableStatusLabel}，应收合计 ¥${money(result.unpaidTotal)}`
  }
}

async function settle(): Promise<void> {
  if (!selected.value) {
    return
  }
  notice.value = ''
  mockPayNo.value = ''
  store.payment = null
  const percent = Number(discountPercent.value)
  if (!Number.isFinite(percent) || percent <= 0 || percent > 100) {
    store.opError = '折扣请输入 1-100 的整数（100 表示不打折）'
    return
  }
  const result = await store.settle(selected.value.id, {
    method: method.value,
    discountRate: percent === 100 ? undefined : percent / 100,
    giftItemIds: giftItemIds.value.length ? giftItemIds.value : undefined,
    roundOff: roundOff.value
  })
  if (!result) {
    return
  }
  if (result.payment.status === PAY_STATUS.PAID) {
    notice.value = `收款成功：${result.payment.methodLabel} ¥${money(result.payment.amount)}；桌台 ${result.tableStatusLabel}`
    await refreshTable()
    goReceipt(result.order.id)
    return
  }
  mockPayNo.value = result.payment.payNo
  notice.value = `已生成模拟支付单（${result.payment.methodLabel}），等待演示确认，金额 ¥${money(result.payment.amount)}`
  const paid = await store.pollPayment(result.payment.payNo)
  if (paid) {
    notice.value = `模拟支付成功：¥${money(result.payment.amount)}；桌台 ${result.tableStatusLabel}`
    await refreshTable()
    goReceipt(result.order.id)
  }
}

async function mockSuccess(): Promise<void> {
  if (!mockPayNo.value) {
    return
  }
  const currentId = selectedId.value
  await store.mockSuccess(mockPayNo.value)
  if (store.payment?.status === PAY_STATUS.PAID) {
    // 模拟支付成功后刷新订单详情（状态 3）再刷新桌台；否则页面上的订单状态仍是旧的 2
    if (currentId !== null) {
      await store.loadOrder(currentId)
    }
    notice.value = `模拟支付成功（演示入口）：¥${money(store.payment.amount)}`
    await refreshTable()
    if (currentId !== null) {
      goReceipt(currentId)
    }
  } else if (store.payment?.status === PAY_STATUS.CLOSED) {
    notice.value = '该模拟支付单已关闭（订单可能已用其他方式结算）'
  }
}

function back(): void {
  store.stopPolling()
  void router.push('/pos')
}

onMounted(async () => {
  store.reset()
  await store.loadTable(tableId.value)
  const first = orders.value.find((order) => order.status === ORDER_STATUS.READY) ?? orders.value[0]
  if (first) {
    await selectOrder(first.id)
  }
})

onUnmounted(() => {
  store.stopPolling()
})
</script>

<template>
  <section class="pos-settle-page" data-testid="pos-settle-page">
    <header class="bar">
      <el-button size="large" class="back" data-testid="pos-settle-back" @click="back">返回桌台</el-button>
      <h1 class="title">收银台 · 结账</h1>
      <span v-if="store.table" class="table-no" data-testid="pos-settle-table">
        {{ store.table.tableNo }} · {{ store.table.tableStatusLabel }} · 应收 ¥{{ money(store.table.unpaidTotal) }}
      </span>
    </header>

    <p v-if="store.opError" class="banner banner-error" data-testid="pos-settle-error">{{ store.opError }}</p>
    <p v-if="notice" class="banner" data-testid="pos-settle-notice">{{ notice }}</p>

    <div class="body">
      <main class="left">
        <div class="toolbar">
          <el-button class="checkout" type="warning" size="large" :loading="store.busy"
                     data-testid="pos-checkout-btn" @click="checkout">
            发起结账（桌台 2→3）
          </el-button>
          <el-input v-model="keyword" class="search" size="large" clearable
                    placeholder="扫码枪/键盘输入订单号或桌号" data-testid="pos-settle-search" />
          <span class="counts">未结账 {{ orders.length }} 单</span>
        </div>

        <ul class="orders" data-testid="pos-settle-orders">
          <li v-for="order in orders" :key="order.id" class="order-row"
              :class="{ active: selectedId === order.id }"
              :data-testid="`pos-order-${order.id}`" :data-order-no="order.orderNo"
              :data-order-status="order.status" @click="selectOrder(order.id)">
            <span class="order-no">{{ order.orderNo }}</span>
            <el-tag :type="order.status === ORDER_STATUS.READY ? 'success' : 'warning'" effect="light">
              {{ order.statusLabel }}
            </el-tag>
            <span class="order-items">{{ order.itemCount }} 项</span>
            <span class="order-amount">¥{{ money(order.payAmount) }}</span>
          </li>
          <el-empty v-if="orders.length === 0" description="没有未结账订单" :image-size="70" />
        </ul>

        <section v-if="detail" class="detail" data-testid="pos-settle-detail">
          <div class="detail-head">
            <b>{{ detail.orderNo }}</b>
            <span>{{ detail.statusLabel }}</span>
          </div>
          <ul class="items">
            <li v-for="item in detail.items" :key="item.id" class="item"
                :data-testid="`pos-settle-item-${item.id}`">
              <label v-if="canGift" class="gift">
                <el-checkbox :model-value="giftItemIds.includes(item.id)" :value="item.id"
                             :disabled="item.status === ORDER_ITEM_STATUS.REFUNDED"
                             :data-testid="`pos-gift-${item.id}`"
                             @update:model-value="(checked) => toggleGift(item.id, checked === true)" />
                赠送
              </label>
              <span class="item-name">
                {{ item.dishName }}<template v-if="item.skuName">/{{ item.skuName }}</template>
                <em>{{ item.statusLabel }}</em>
              </span>
              <span class="item-amount">×{{ item.quantity }} ¥{{ money(item.amount) }}</span>
            </li>
          </ul>
          <dl class="amounts">
            <dt>明细合计</dt><dd data-testid="pos-amount-total">¥{{ money(detail.totalAmount) }}</dd>
            <dt>优惠</dt><dd data-testid="pos-amount-discount">¥{{ money(detail.discountAmount) }}</dd>
            <dt>应收</dt><dd class="pay" data-testid="pos-amount-pay">¥{{ money(detail.payAmount) }}</dd>
          </dl>
        </section>
      </main>

      <aside class="right">
        <div class="side-head">结算</div>
        <el-radio-group v-model="method" size="large" class="methods" data-testid="pos-method-group">
          <el-radio-button v-for="option in PAY_METHODS" :key="option.value" :value="option.value">
            {{ option.label }}
          </el-radio-button>
        </el-radio-group>
        <p class="hint">
          {{ PAY_METHODS.find((option) => option.value === method)?.hint }}
        </p>

        <label class="field">
          <span>整单折扣（%）</span>
          <el-input-number v-model="discountPercent" :min="1" :max="100" :step="1" size="large"
                           data-testid="pos-discount" />
        </label>
        <label class="field switch">
          <span>抹零（向下取整到元）</span>
          <el-switch v-model="roundOff" size="large" data-testid="pos-roundoff" />
        </label>
        <p class="hint">当前角色折扣上限 {{ discountLimitText }}（按角色由服务端判定）；发放赠送仅店长及以上。金额以服务端重算为准。</p>

        <el-button class="settle" type="primary" size="large" :loading="store.busy"
                   :disabled="!canSettle" data-testid="pos-settle-submit" @click="settle">
          结算（{{ labelOfMethod(method) }}）
        </el-button>

        <section v-if="store.payment" class="pay-panel" data-testid="pos-pay-panel">
          <div class="pay-head">模拟支付单</div>
          <p class="pay-no" data-testid="pos-pay-no">{{ store.payment.payNo }}</p>
          <p v-if="store.payment.mockContent" class="pay-content" data-testid="pos-pay-content">
            {{ store.payment.mockContent }}
          </p>
          <p class="hint">
            项目未接入任何真实支付通道，也不生成可扫码图片：上方内容是模拟支付单标识
            （与 I-03 桌台二维码只展示内容文本一致）。
          </p>
          <p class="pay-status" data-testid="pos-pay-status">
            状态：{{ store.payment.statusLabel }} · ¥{{ money(store.payment.amount) }}
            <template v-if="store.payMessage"> · {{ store.payMessage }}</template>
          </p>
          <el-button v-if="mockPending" class="mock" type="danger" size="large"
                     :loading="store.busy" data-testid="pos-pay-mock-btn" @click="mockSuccess">
            演示：触发支付成功（模拟）
          </el-button>
        </section>

        <el-button
          v-if="store.payment && store.payment.status === PAY_STATUS.PAID && selectedId !== null"
          class="receipt"
          size="large"
          data-testid="pos-receipt-btn"
          @click="router.push(`/pos/receipt/${selectedId}`)"
        >
          查看 / 重打小票
        </el-button>

        <el-empty v-if="!detail" description="选择一笔订单开始结算" :image-size="70" />
      </aside>
    </div>
  </section>
</template>

<style scoped>
.pos-settle-page {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  overflow-x: hidden;
}

.bar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--el-border-color-light);
}

.title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
}

.table-no {
  color: var(--el-text-color-regular);
  font-size: 14px;
}

.back,
.checkout {
  min-height: 48px;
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

.body {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  min-width: 0;
  height: calc(100vh - 180px);
  min-height: 430px;
}

.left {
  flex: 1;
  min-width: 0;
  height: 100%;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.search {
  width: 240px;
  max-width: 100%;
}

.counts {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.orders {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.order-row {
  display: grid;
  grid-template-columns: 1fr auto auto auto;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
  cursor: pointer;
  min-height: 56px;
}

.order-row.active {
  outline: 3px solid var(--el-color-primary);
  outline-offset: 1px;
}

.order-no {
  font-weight: 600;
}

.order-amount {
  color: var(--status-danger-fg);
  font-weight: 700;
  font-size: 17px;
}

.detail {
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-radius: 12px;
  padding: 12px 14px;
}

.detail-head {
  display: flex;
  justify-content: space-between;
  margin-bottom: 8px;
}

.items {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.item {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 14px;
}

.item-name {
  flex: 1;
}

.item-name em {
  margin-left: 6px;
  color: var(--el-text-color-secondary);
  font-style: normal;
  font-size: 12px;
}

.gift {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--el-text-color-regular);
  font-size: 12px;
}

.amounts {
  display: grid;
  grid-template-columns: 80px 1fr;
  gap: 4px 8px;
  margin: 12px 0 0;
}

.amounts dt {
  color: var(--el-text-color-secondary);
}

.amounts dd {
  margin: 0;
}

.amounts .pay {
  color: var(--status-danger-fg);
  font-size: 20px;
  font-weight: 700;
}

.right {
  flex: 0 0 320px;
  width: 320px;
  max-height: 100%;
  overflow-y: auto;
  padding: 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-radius: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.side-head {
  font-weight: 700;
}

.methods {
  display: flex;
  flex-wrap: wrap;
}

.field {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 14px;
}

.field.switch {
  margin-top: 2px;
}

.settle,
.receipt,
.mock {
  width: 100%;
  height: 48px;
  margin-left: 0;
  font-size: 17px;
}

.pay-panel {
  border: 1px dashed var(--status-danger-fg);
  border-radius: 10px;
  padding: 10px 12px;
  background: #fff8f8;
}

.pay-head {
  font-weight: 700;
  color: var(--status-danger-fg);
}

.pay-no {
  margin: 6px 0;
  font-weight: 600;
}

.pay-content {
  margin: 0 0 6px;
  padding: 10px;
  background: #fff;
  border: 1px solid #f0c0c0;
  border-radius: 8px;
  font-family: monospace;
  font-size: 13px;
  word-break: break-all;
}

.pay-status {
  margin: 0;
  font-size: 13px;
  color: var(--status-warning-fg);
}

.hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

@media (max-width: 900px) {
  .body {
    flex-direction: column;
    height: auto;
  }

  .right {
    width: 100%;
    flex-basis: auto;
  }
}
</style>