<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { usePosOrderStore } from '@/stores/posOrder'
import { posOrderApi, type PosMemberLookup } from '@/api/posOrder'
import { PAY_METHOD, PAY_METHODS, PAY_STATUS, payMethodLabel } from '@/constants/payment'
import { ORDER_ITEM_STATUS, ORDER_STATUS } from '@/constants/orderStatus'
import { useUserStore } from '@/stores/user'
import { ROLE_CODES } from '@/auth/perms'

/**
 * POS 结账 / 结算页（I-12，任务书 P-06、4.5、7.3；I-26 视觉对齐参考稿；I-27 二次优化对齐参考稿细节）。
 *
 * 流程：选订单 → 选支付方式与优惠 → 结算。桌台仍为 2（已下单）时后端在同一事务内自动补做
 * 发起结账（2→3）；该桌仍有订单未出餐时提示「仍有 N 张订单未出餐，不允许结算」。
 * 现金/银行卡/会员储值即时完成；微信/支付宝生成<b>模拟支付单</b>，展示 MOCKPAY 标识并轮询，
 * 「演示：触发支付成功」按钮在 UI 上明确标注模拟，不接任何真实支付通道。
 *
 * 状态与金额只读后端：桌台/订单状态标签、total/discount/pay 全部渲染接口返回值；
 * 仅在用户改动了折扣/赠送/抹零时，用与后端 computeDiscount 同口径的前端预计应收
 * （应收大字、本次收款行与主按钮「收款 ¥xx」共用同一数据源 payable，数值恒等）。
 * 不做任何全局键盘快捷键监听（避免输入框数字误触发结算）。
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
/**
 * 选中未结账订单即可点「结算」：桌台是否已发起结账由后端自动补做；
 * 订单未出餐（待接单/制作中）时也允许点击，由后端返回「未出餐」等明确提示，而不是把按钮置灰。
 */
const canSettle = computed(() => {
  const status = selected.value?.status
  return status === ORDER_STATUS.PENDING || status === ORDER_STATUS.COOKING || status === ORDER_STATUS.READY
})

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

// ---------------------------------------------------------------- 会员储值（I-24 / I-27 卡条）

/** 收银台选会员：只搜本店启用会员（GET /api/pos/member/lookup，最多 10 条）。 */
const memberKeyword = ref('')
const memberCandidates = ref<PosMemberLookup[]>([])
const memberSearching = ref(false)
const memberSearched = ref(false)
const selectedMember = ref<PosMemberLookup | null>(null)
/** 已选会员后收起搜索框；点「更换」重新展开搜索（I-27）。 */
const memberEditing = ref(false)

/**
 * 预计应收（仅用于判断「会员储值」是否可用，与后端 PosOrderService.computeDiscount 同口径）：
 * 剔除赠送行 → 打折 → 抹零；最终金额仍以服务端重算为准。
 */
const estimatedPay = computed(() => {
  const d = detail.value
  if (!d) return 0
  const active = d.items.filter((item) => item.status !== ORDER_ITEM_STATUS.REFUNDED)
  const toCents = (v: number) => Math.round(Number(v) * 100)
  const total = active.reduce((sum, item) => sum + toCents(item.amount), 0)
  if (total <= 0) return 0
  const giftIds = new Set(giftItemIds.value)
  const gift = active
    .filter((item) => giftIds.has(item.id))
    .reduce((sum, item) => sum + toCents(item.amount), 0)
  const percent = Number(discountPercent.value)
  const rate = Number.isFinite(percent) && percent > 0 && percent <= 100 ? percent / 100 : 1
  const base = total - gift
  const rateDiscount = Math.round(base * (1 - rate))
  let pay = base - rateDiscount
  if (roundOff.value) {
    pay = Math.floor(pay / 100) * 100
  }
  return Math.max(pay, 0) / 100
})

/** 本地优惠是否被调整过（折扣 / 赠送 / 抹零）；未调整时直接用服务端 payAmount。 */
const hasLocalAdjustment = computed(
  () => giftItemIds.value.length > 0 || Number(discountPercent.value) !== 100 || roundOff.value
)

/**
 * 当前应收：应收大字（pos-amount-pay）、「本次收款」行与主按钮「收款 ¥xx」共用本值，
 * 保证数值完全一致（未调整优惠时取服务端 detail.payAmount，零误差）。
 */
const payable = computed(() => {
  const d = detail.value
  if (!d) return 0
  return hasLocalAdjustment.value ? estimatedPay.value : Number(d.payAmount)
})

/** 结算面板右上角「单号尾号」（I-27）。 */
const orderTail = computed(() => (detail.value?.orderNo ?? '').slice(-4))

/** 优惠合计预览：未调整优惠时取服务端 discountAmount；本地调整后按 明细合计 - 本次应收。 */
const previewDiscount = computed(() => {
  const d = detail.value
  if (!d) return 0
  if (hasLocalAdjustment.value) return Math.max(Number(d.totalAmount) - payable.value, 0)
  return Number(d.discountAmount)
})

/** 会员储值扣款预览：本次扣款 = 当前应收，扣后余额 = 卡内余额 - 本次扣款（不小于 0）。 */
const memberAfterPay = computed(() =>
  selectedMember.value ? Math.max(Number(selectedMember.value.balance) - payable.value, 0) : 0
)

/** 明细汇总（底部汇总条）：有效项数 / 数量 / 已退项数。 */
const itemSummary = computed(() => {
  const items = detail.value?.items ?? []
  const active = items.filter((item) => item.status !== ORDER_ITEM_STATUS.REFUNDED)
  return {
    count: active.length,
    quantity: active.reduce((sum, item) => sum + Number(item.quantity ?? 0), 0),
    refunded: items.length - active.length
  }
})

/** 会员储值可选条件：已选会员且余额 ≥ 当前应收（含已填折扣/抹零后的预计应收）。 */
const canUseMemberBalance = computed(
  () => selectedMember.value !== null && selectedMember.value.balance >= estimatedPay.value
)

/** 未选会员或余额不足时的提示（「会员储值」此时禁用；最终以后端 4001 文案为准）。 */
const memberBalanceHint = computed(() => {
  if (!selectedMember.value) return '会员储值：请先搜索并选择本店会员'
  if (selectedMember.value.balance < estimatedPay.value) {
    return `会员储值不可用：会员余额 ¥${money(selectedMember.value.balance)} 低于当前应收 ¥${money(estimatedPay.value)}`
  }
  return ''
})

async function searchMember(): Promise<void> {
  const kw = memberKeyword.value.trim()
  memberSearched.value = true
  if (!kw) {
    memberCandidates.value = []
    return
  }
  memberSearching.value = true
  try {
    memberCandidates.value = await posOrderApi.lookupMember(kw)
  } catch {
    memberCandidates.value = []
  } finally {
    memberSearching.value = false
  }
}

function selectMember(candidate: PosMemberLookup): void {
  selectedMember.value = candidate
  memberCandidates.value = []
  memberEditing.value = false
}

/** 已选会员后点「更换」：重新展开搜索区（选中态保留在原卡条上，直到选到新会员或清除）。 */
function startChangeMember(): void {
  memberEditing.value = true
  memberKeyword.value = ''
  memberCandidates.value = []
  memberSearched.value = false
}

function clearMember(): void {
  selectedMember.value = null
  memberEditing.value = false
  memberCandidates.value = []
  memberKeyword.value = ''
  memberSearched.value = false
}

/** 下单时间：后端返回 ISO（2027-01-02T12:32:08），展示为「2027-01-02 12:32:08」。 */
function formatTime(value: string | null | undefined): string {
  return String(value ?? '').replace('T', ' ').slice(0, 19)
}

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
  clearMember()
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
  if (method.value === PAY_METHOD.MEMBER_BALANCE && !selectedMember.value) {
    store.opError = '请选择会员'
    return
  }
  const result = await store.settle(selected.value.id, {
    method: method.value,
    discountRate: percent === 100 ? undefined : percent / 100,
    giftItemIds: giftItemIds.value.length ? giftItemIds.value : undefined,
    roundOff: roundOff.value,
    memberId: method.value === PAY_METHOD.MEMBER_BALANCE ? selectedMember.value?.id : undefined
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
      <div class="bar-left">
        <el-button class="back" data-testid="pos-settle-back" @click="back">返回桌台</el-button>
        <h1 class="title">收银台</h1>
        <span v-if="store.table" class="table-tag" data-testid="pos-settle-table">
          {{ store.table.tableNo }} · {{ store.table.tableStatusLabel }} · 应收 ¥{{ money(store.table.unpaidTotal) }}
        </span>
      </div>
      <nav class="bar-links">
        <router-link class="bar-link" to="/pos/refund">退款与取消</router-link>
        <router-link class="bar-link" to="/pos/shift">交班对账</router-link>
        <router-link class="bar-link" to="/admin/orders">小票补打</router-link>
      </nav>
    </header>

    <p v-if="store.opError" class="banner banner-error" data-testid="pos-settle-error">{{ store.opError }}</p>
    <p v-if="notice" class="banner" data-testid="pos-settle-notice">{{ notice }}</p>

    <div class="body">
      <main class="left">
        <section class="panel list-panel">
          <div class="toolbar">
            <div class="tabs">
              <span class="tab is-active">待结账 <b class="tab-count tabular-nums">{{ orders.length }}</b></span>
            </div>
            <el-input v-model="keyword" class="search" clearable
                      placeholder="扫码枪 / 输入桌号或订单号" data-testid="pos-settle-search" />
          </div>
          <p class="toolbar-hint" data-testid="pos-settle-hint">选中订单即可结算；未全部出餐会提示</p>

          <div class="order-head">
            <span>订单号</span>
            <span>摘要</span>
            <span>状态</span>
            <span class="num-col">应收</span>
          </div>
          <ul class="orders" data-testid="pos-settle-orders">
            <li v-for="order in orders" :key="order.id" class="order-row"
                :class="{ active: selectedId === order.id }"
                :data-testid="`pos-order-${order.id}`" :data-order-no="order.orderNo"
                :data-order-status="order.status" @click="selectOrder(order.id)">
              <span class="order-no tabular-nums">{{ order.orderNo }}</span>
              <span class="order-items">{{ order.itemCount }} 项</span>
              <span class="order-status" :class="order.status === ORDER_STATUS.READY ? 'is-done' : 'is-warn'">
                <i class="dot" />{{ order.statusLabel }}
              </span>
              <span class="order-amount tabular-nums num-col">¥{{ money(order.payAmount) }}</span>
            </li>
            <el-empty v-if="orders.length === 0" description="没有未结账订单" :image-size="70" />
          </ul>
        </section>

        <section v-if="detail" class="panel detail" data-testid="pos-settle-detail">
          <div class="detail-head">
            <div class="detail-head-main">
              <span class="detail-title">{{ detail.tableNo || store.table?.tableNo }} 点菜单</span>
              <span class="detail-sub">下单 {{ formatTime(detail.createdAt) }}</span>
              <span class="detail-sub tabular-nums">{{ detail.orderNo }}</span>
            </div>
            <span class="detail-status">{{ detail.statusLabel }}</span>
          </div>
          <div class="item-head">
            <span>菜品</span>
            <span>规格</span>
            <span class="num-col">单价</span>
            <span class="num-col">数量</span>
            <span class="num-col">小计</span>
          </div>
          <ul class="items">
            <li v-for="item in detail.items" :key="item.id" class="item"
                :class="{ refunded: item.status === ORDER_ITEM_STATUS.REFUNDED }"
                :data-testid="`pos-settle-item-${item.id}`">
              <span class="item-dish">
                <label v-if="canGift" class="gift">
                  <el-checkbox :model-value="giftItemIds.includes(item.id)" :value="item.id"
                               :disabled="item.status === ORDER_ITEM_STATUS.REFUNDED"
                               :data-testid="`pos-gift-${item.id}`"
                               @update:model-value="(checked) => toggleGift(item.id, checked === true)" />
                  赠送
                </label>
                <span class="item-name">
                  {{ item.dishName }}<em v-if="item.status === ORDER_ITEM_STATUS.REFUNDED">{{ item.statusLabel }}</em>
                </span>
              </span>
              <span class="item-spec">{{ item.skuName || '—' }}</span>
              <span class="item-price tabular-nums num-col">¥{{ money(item.price) }}</span>
              <span class="item-qty tabular-nums num-col">×{{ item.quantity }}</span>
              <span class="item-amount tabular-nums num-col">¥{{ money(item.amount) }}</span>
            </li>
          </ul>
          <div class="detail-foot">
            <span class="detail-foot-count">
              共 {{ itemSummary.count }} 项 · 数量 {{ itemSummary.quantity }} 份 ·
              {{ itemSummary.refunded > 0 ? `已退 ${itemSummary.refunded} 项` : '无退菜' }}
            </span>
            <span>明细合计 <b class="tabular-nums">¥{{ money(detail.totalAmount) }}</b></span>
          </div>
        </section>
      </main>

      <aside class="right">
        <div class="side-head">
          <span class="side-title">结算</span>
          <span v-if="store.table" class="side-sub">
            {{ store.table.tableNo }} 桌<template v-if="detail"> · 单号尾号 <span class="tabular-nums">{{ orderTail }}</span></template>
          </span>
        </div>

        <template v-if="detail">
          <div class="amount-box">
            <div class="amount-label">
              应收金额<template v-if="Number(discountPercent) !== 100">（整单 {{ discountPercent }}%）</template>
            </div>
            <div class="amount-big tabular-nums" data-testid="pos-amount-pay">¥{{ money(payable) }}</div>
            <div class="amount-meta">
              <span>明细合计 <b class="tabular-nums" data-testid="pos-amount-total">¥{{ money(detail.totalAmount) }}</b></span>
              <span>优惠 <b class="tabular-nums" data-testid="pos-amount-discount">¥{{ money(detail.discountAmount) }}</b></span>
            </div>
          </div>

          <div class="field-block">
            <div class="field-label">
              <span>支付方式</span>
              <span class="field-hint">{{ PAY_METHODS.find((option) => option.value === method)?.hint }}</span>
            </div>
            <el-radio-group v-model="method" class="methods" data-testid="pos-method-group">
              <el-radio-button
                v-for="option in PAY_METHODS"
                :key="option.value"
                :value="option.value"
                :disabled="option.value === PAY_METHOD.MEMBER_BALANCE && !canUseMemberBalance"
              >
                {{ option.label }}
              </el-radio-button>
            </el-radio-group>
            <p v-if="memberBalanceHint" class="member-hint" data-testid="pos-member-hint">{{ memberBalanceHint }}</p>
          </div>

          <section class="member-box" data-testid="pos-member-box">
            <div class="member-head">
              <span>会员储值扣款账户</span>
              <span v-if="selectedMember" class="member-actions">
                <el-button v-if="!memberEditing" link class="member-action" data-testid="pos-member-change" @click="startChangeMember">更换</el-button>
                <span v-if="!memberEditing" class="member-action-sep">/</span>
                <el-button link type="warning" class="member-action" data-testid="pos-member-clear" @click="clearMember">清除</el-button>
              </span>
            </div>
            <template v-if="!selectedMember || memberEditing">
              <div class="member-search">
                <el-input
                  v-model="memberKeyword"
                  clearable
                  placeholder="会员手机号或姓名"
                  data-testid="pos-member-search"
                  @keyup.enter="searchMember"
                />
                <el-button
                  :loading="memberSearching"
                  data-testid="pos-member-search-btn"
                  @click="searchMember"
                >
                  搜索
                </el-button>
              </div>
              <p
                v-if="memberSearched && memberCandidates.length === 0 && !memberSearching && !selectedMember"
                class="hint"
                data-testid="pos-member-empty"
              >
                未找到本店启用会员
              </p>
              <ul v-if="memberCandidates.length > 0" class="member-list" data-testid="pos-member-candidates">
                <li v-for="candidate in memberCandidates" :key="candidate.id">
                  <span class="member-name">{{ candidate.name }} · {{ candidate.phone }}</span>
                  <span class="member-balance tabular-nums">余额 ¥{{ money(candidate.balance) }}</span>
                  <el-button
                    link
                    type="primary"
                    :data-testid="`pos-member-pick-${candidate.id}`"
                    @click="selectMember(candidate)"
                  >
                    选择
                  </el-button>
                </li>
              </ul>
            </template>
            <div v-if="selectedMember" class="member-card" data-testid="pos-member-selected">
              <div class="member-row">
                <span class="member-who">
                  <em>会员</em>{{ selectedMember.name }} · {{ selectedMember.phone }}
                </span>
                <span class="member-bal">卡内余额 <b class="tabular-nums">¥{{ money(selectedMember.balance) }}</b></span>
              </div>
              <div class="member-row member-row-sub">
                <span>本次扣款 <b class="tabular-nums">¥{{ money(payable) }}</b></span>
                <span>扣后余额 <b class="tabular-nums">¥{{ money(memberAfterPay) }}</b></span>
              </div>
            </div>
          </section>

          <div class="fields">
            <label class="field">
              <span class="field-label-inline">整单折扣<em>上限 {{ discountLimitText }}</em></span>
              <el-input-number v-model="discountPercent" :min="1" :max="100" :step="1"
                               data-testid="pos-discount" />
            </label>
            <label class="field">
              <span class="field-label-inline">抹零<em>抹到元</em></span>
              <el-switch v-model="roundOff" title="开启后向下取整到元" data-testid="pos-roundoff" />
            </label>
          </div>

          <div class="summary">
            <div class="sum-line">
              <span>优惠合计</span>
              <span class="tabular-nums">{{ previewDiscount > 0 ? '-' : '' }}¥{{ money(previewDiscount) }}</span>
            </div>
            <div class="sum-line sum-total">
              <span>本次收款</span>
              <span class="tabular-nums">¥{{ money(payable) }}</span>
            </div>
          </div>

          <el-button class="settle" type="primary" :loading="store.busy"
                     :disabled="!canSettle" data-testid="pos-settle-submit" @click="settle">
            <span class="settle-body">
              <span class="settle-method">{{ labelOfMethod(method) }}</span>
              <span class="settle-amount">收款 ¥{{ money(payable) }}</span>
            </span>
          </el-button>
          <p class="after-pay">收款后自动打印小票</p>

          <section v-if="store.payment" class="pay-panel" data-testid="pos-pay-panel">
            <div class="pay-head">模拟支付单</div>
            <p class="pay-no" data-testid="pos-pay-no">{{ store.payment.payNo }}</p>
            <p v-if="store.payment.mockContent" class="pay-content" data-testid="pos-pay-content">
              {{ store.payment.mockContent }}
            </p>
            <p class="hint">
              项目未接入任何真实支付通道，也不生成可扫码图片：上方内容是模拟支付单标识。
            </p>
            <p class="pay-status" data-testid="pos-pay-status">
              状态：{{ store.payment.statusLabel }} · ¥{{ money(store.payment.amount) }}
              <template v-if="store.payMessage"> · {{ store.payMessage }}</template>
            </p>
            <el-button v-if="mockPending" class="mock" type="danger"
                       :loading="store.busy" data-testid="pos-pay-mock-btn" @click="mockSuccess">
              演示：触发支付成功（模拟）
            </el-button>
          </section>

          <el-button
            v-if="store.payment && store.payment.status === PAY_STATUS.PAID && selectedId !== null"
            class="receipt"
            data-testid="pos-receipt-btn"
            @click="router.push(`/pos/receipt/${selectedId}`)"
          >
            查看 / 重打小票
          </el-button>
        </template>
        <el-empty v-else description="选择一笔订单开始结算" :image-size="70" />
      </aside>
    </div>
  </section>
</template>

<style scoped>
/*
 * I-26/I-27：对齐 docs/design/i26-ref-pos-settle.html 的门店工具风格——
 * 平面白底 + 1px 细边框 + 4px 圆角 + 无阴影；暖橙只作动作/选中强调色。
 */
.pos-settle-page {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  overflow-x: hidden;
}

.tabular-nums {
  font-variant-numeric: tabular-nums;
}

.num-col {
  text-align: right;
}

/* 标题条：返回 + 标题 + 桌台纯标签；右侧快捷入口 */
.bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border-subtle);
}

.bar-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: #1f2329;
}

.table-tag {
  padding: 2px 8px;
  border: 1px solid #dcdfe5;
  border-radius: 3px;
  background: #fff;
  color: #646a73;
  font-size: 12px;
  white-space: nowrap;
}

.back {
  min-height: 32px;
}

.bar-links {
  display: flex;
  align-items: center;
  gap: 18px;
}

.bar-link {
  font-size: 13px;
  color: #4e5560;
  text-decoration: none;
}

.bar-link:hover {
  color: #e8590c;
}

.banner {
  margin: 0;
  padding: 8px 12px;
  border-radius: 4px;
  border: 1px solid var(--status-warning-border);
  background: var(--status-warning-bg);
  color: var(--status-warning-fg);
  font-size: 13px;
}

.banner-error {
  border-color: var(--status-danger-border);
  background: var(--status-danger-bg);
  color: var(--status-danger-fg);
}

.body {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  min-width: 0;
  height: calc(100vh - 138px);
  min-height: 460px;
}

.left {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
  max-height: 100%;
  overflow-y: auto;
}

/* 面板统一：白底、1px 实线边框、4px 圆角、无阴影 */
.panel {
  background: #fff;
  border: 1px solid var(--border-subtle);
  border-radius: 4px;
}

.list-panel {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

/* 工具条：左侧「待结账 N」页签 + 右侧搜索框（参考稿 48px 高） */
.toolbar {
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  height: 48px;
  padding: 0 14px;
  border-bottom: 1px solid var(--border-subtle);
  flex-shrink: 0;
}

.tabs {
  display: flex;
  align-items: stretch;
  height: 100%;
  gap: 22px;
}

.tab {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 100%;
  box-sizing: border-box;
  font-size: 13px;
  color: #646a73;
  border-bottom: 2px solid transparent;
}

.tab.is-active {
  color: #1f2329;
  font-weight: 600;
  border-bottom-color: #e8590c;
}

.tab-count {
  font-size: 12px;
  font-weight: 400;
  color: #e8590c;
}

.search {
  width: 268px;
  max-width: 55%;
}

.toolbar-hint {
  margin: 0;
  padding: 6px 14px;
  color: #8a9099;
  font-size: 12px;
  line-height: 1.4;
}

/* 待结订单表头 + 行式列表（表头浅灰底 34px；行高 52px） */
.order-head {
  box-sizing: border-box;
  display: grid;
  grid-template-columns: minmax(0, 1.4fr) 72px 96px 84px;
  align-items: center;
  gap: 10px;
  height: 34px;
  padding: 0 14px;
  background: var(--bg-subtle, #fafbfc);
  border-top: 1px solid var(--border-subtle);
  border-bottom: 1px solid var(--border-subtle);
  font-size: 12px;
  font-weight: 500;
  color: #646a73;
  flex-shrink: 0;
}

.orders {
  list-style: none;
  margin: 0;
  padding: 0;
  overflow-y: auto;
}

.order-row {
  box-sizing: border-box;
  display: grid;
  grid-template-columns: minmax(0, 1.4fr) 72px 96px 84px;
  align-items: center;
  gap: 10px;
  min-height: 52px;
  padding: 0 14px;
  border-bottom: 1px solid #f0f1f3;
  cursor: pointer;
  background: #fff;
  transition: background-color 0.12s ease;
}

.order-row:last-child {
  border-bottom: none;
}

.order-row:hover {
  background: #fafbfc;
}

.order-row.active {
  background: #fff7f2;
  box-shadow: inset 3px 0 0 #e8590c;
}

.order-no {
  font-size: 13px;
  font-weight: 600;
  color: #1f2329;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.order-items {
  color: #8a9099;
  font-size: 12px;
}

/* 状态：圆点 + 文字（已出餐绿、制作中/待接单琥珀） */
.order-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  white-space: nowrap;
}

.order-status .dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex-shrink: 0;
}

.order-status.is-done {
  color: #2b8a3e;
}

.order-status.is-done .dot {
  background: #2f9e44;
}

.order-status.is-warn {
  color: #b26a00;
}

.order-status.is-warn .dot {
  background: #f08c00;
}

.order-amount {
  color: #1f2329;
  font-weight: 600;
  font-size: 14px;
}

/* 左下：点菜单明细（紧凑表格化：菜品/规格/单价/数量/小计） */
.detail {
  flex: none;
  overflow: hidden;
}

.detail-head {
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  height: 44px;
  padding: 0 14px;
  border-bottom: 1px solid var(--border-subtle);
}

.detail-head-main {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
}

.detail-title {
  font-size: 14px;
  font-weight: 600;
  color: #1f2329;
  white-space: nowrap;
}

.detail-sub {
  font-size: 12px;
  color: #8a9099;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.detail-status {
  font-size: 12px;
  color: #646a73;
  flex: none;
}

.item-head {
  box-sizing: border-box;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 64px 84px 56px 92px;
  align-items: center;
  gap: 8px;
  height: 32px;
  padding: 0 14px;
  background: var(--bg-subtle, #fafbfc);
  border-bottom: 1px solid var(--border-subtle);
  font-size: 12px;
  font-weight: 500;
  color: #646a73;
}

.items {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 240px;
  overflow-y: auto;
}

.item {
  box-sizing: border-box;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 64px 84px 56px 92px;
  align-items: center;
  gap: 8px;
  min-height: 40px;
  padding: 0 14px;
  border-bottom: 1px solid #f2f3f5;
  font-size: 13px;
  color: #1f2329;
}

.item:last-child {
  border-bottom: none;
}

.item.refunded {
  color: #8a9099;
  text-decoration: line-through;
}

.item-dish {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.item-name em {
  margin-left: 6px;
  color: #8a9099;
  font-style: normal;
  font-size: 12px;
}

.item-spec {
  color: #8a9099;
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.item-price {
  color: #4e5560;
  font-size: 13px;
}

.item-qty {
  color: #646a73;
  font-size: 13px;
}

.item-amount {
  font-size: 13px;
  font-weight: 500;
  color: #1f2329;
}

.gift {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: #646a73;
  font-size: 12px;
  flex: none;
}

.detail-foot {
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 22px;
  height: 42px;
  padding: 0 14px;
  background: var(--bg-subtle, #fafbfc);
  border-top: 1px solid var(--border-subtle);
  font-size: 12px;
  color: #646a73;
}

.detail-foot b {
  font-size: 13px;
  font-weight: 600;
  color: #1f2329;
}

/* 右：结算面板（408px 宽，4px 圆角 1px 边框无阴影） */
.right {
  box-sizing: border-box;
  flex: 0 0 408px;
  width: 408px;
  max-height: 100%;
  overflow-y: auto;
  padding: 14px 14px 12px;
  background: #fff;
  border: 1px solid var(--border-subtle);
  border-radius: 4px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

/* 面板内容超出时整体滚动，子项（尤其 52px 主按钮）不参与 flex 压缩 */
.right > * {
  flex-shrink: 0;
}

.side-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.side-title {
  font-size: 14px;
  font-weight: 600;
  color: #1f2329;
}

.side-sub {
  font-size: 12px;
  color: #646a73;
}

/* 应收大字区：应收金额为视觉主体，明细合计 / 优惠为小字摘要 */
.amount-box {
  padding-bottom: 10px;
  border-bottom: 1px solid #f0f1f3;
}

.amount-label {
  font-size: 12px;
  color: #646a73;
  margin-bottom: 2px;
}

.amount-big {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, 'Liberation Mono', monospace;
  font-size: 34px;
  font-weight: 700;
  line-height: 1.2;
  color: #1f2329;
  letter-spacing: -0.5px;
}

.amount-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 6px;
  font-size: 12px;
  color: #8a9099;
}

.amount-meta b {
  font-weight: 500;
  color: #4e5560;
}

.field-block {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.field-hint {
  min-width: 0;
  margin-left: 10px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  color: #8a9099;
}

.field-label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: #4e5560;
}

/* 支付方式：修好 radio-button 样式后覆盖为 3 列方块按钮 */
.methods {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 8px;
  width: 100%;
}

.methods :deep(.el-radio-button) {
  width: 100%;
  margin: 0;
}

.methods :deep(.el-radio-button__inner) {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 52px;
  padding: 0 8px;
  border: 1px solid #dcdfe5;
  border-left: 1px solid #dcdfe5;
  border-radius: 3px;
  background-color: #fff;
  color: #1f2329;
  font-size: 13px;
  box-shadow: none;
  outline: none;
}

.methods :deep(.el-radio-button__inner:hover) {
  border-color: #f4ac86;
  color: #e8590c;
}

/* 选中态：优先用 EP 官方变量（见 base.css），此处显式兜底并加粗 */
.methods :deep(.el-radio-button.is-active .el-radio-button__inner),
.methods :deep(.el-radio-button__original-radio:checked + .el-radio-button__inner) {
  background-color: #fff7f2;
  color: #e8590c;
  border-color: #e8590c;
  box-shadow: none;
  font-weight: 600;
}

.methods :deep(.el-radio-button.is-disabled .el-radio-button__inner),
.methods :deep(.el-radio-button__original-radio:disabled + .el-radio-button__inner) {
  background-color: #f5f6f8;
  color: #a8abb2;
  border-color: #e5e7ea;
  box-shadow: none;
  cursor: not-allowed;
}

.hint {
  margin: 0;
  color: #646a73;
  font-size: 12px;
  line-height: 1.5;
}

/* 会员区：未选=搜索框+候选；已选=浅灰卡条（会员/卡内余额 + 本次扣款/扣后余额） */
.member-box {
  border: 1px solid var(--border-subtle);
  border-radius: 4px;
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  background: #fff;
}

.member-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-weight: 600;
  font-size: 12px;
  color: #4e5560;
}

.member-actions {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-weight: 400;
}

.member-action.el-button {
  height: auto;
  padding: 0;
  font-size: 12px;
  font-weight: 400;
  color: #646a73;
}

.member-action.el-button:hover {
  color: #e8590c;
}

.member-action-sep {
  color: #dcdfe5;
  font-size: 12px;
}

.member-search {
  display: flex;
  gap: 8px;
}

.member-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 160px;
  overflow-y: auto;
}

.member-list li {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.member-name {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

.member-balance {
  color: #646a73;
  font-size: 12px;
}

.member-card {
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: 3px;
  background: var(--bg-subtle, #fafbfc);
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: #4e5560;
}

.member-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.member-row-sub {
  padding-top: 5px;
  border-top: 1px dashed var(--border-subtle);
  color: #646a73;
}

.member-who {
  min-width: 0;
  overflow-wrap: anywhere;
  font-weight: 600;
  color: #1f2329;
}

.member-who em {
  margin-right: 6px;
  font-style: normal;
  font-weight: 400;
  font-size: 12px;
  color: #646a73;
}

.member-bal,
.member-row-sub b {
  font-weight: 500;
  color: #1f2329;
}

.member-hint {
  margin: 0;
  color: var(--status-warning-fg);
  font-size: 12px;
  line-height: 1.5;
}

/* 折扣与抹零：两列紧凑排布（抹零仍为 el-switch，折扣仍为 el-input-number） */
.fields {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 12px;
}

.field {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  min-width: 0;
}

.field-label-inline {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  font-size: 12px;
  color: #4e5560;
  white-space: nowrap;
}

.field-label-inline em {
  font-style: normal;
  font-size: 11px;
  color: #8a9099;
}

.field :deep(.el-input-number) {
  width: 100%;
}

/* 优惠合计 / 本次收款 */
.summary {
  padding-top: 8px;
  border-top: 1px solid var(--border-subtle);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.sum-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: #646a73;
}

.sum-total {
  font-size: 13px;
  font-weight: 600;
  color: #1f2329;
}

.sum-total span:last-child {
  font-size: 14px;
}

/* 主按钮：高 52px、4px 圆角、纯色橙、无阴影；双行（方式名 + 收款金额） */
.settle.el-button {
  width: 100%;
  height: 52px;
  margin-left: 0;
  padding: 0 12px;
  border: none;
  border-radius: 4px;
  background: #e8590c;
  box-shadow: none;
  color: #fff;
}

.settle.el-button:hover,
.settle.el-button:focus {
  background: #d04a06;
}

.settle.el-button:active {
  background: #ba470a;
}

.settle.el-button.is-disabled,
.settle.el-button.is-disabled:hover {
  background: #f4ac86;
  color: #fff;
}

.settle-body {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 1px;
  line-height: 1.25;
}

.settle-method {
  font-size: 12px;
  font-weight: 400;
  color: rgba(255, 255, 255, 0.9);
}

.settle-amount {
  font-size: 16px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.after-pay {
  margin: -2px 0 0;
  font-size: 12px;
  color: #8a9099;
  text-align: center;
}

.receipt,
.mock {
  width: 100%;
  margin-left: 0;
}

/* 模拟支付单：平面细边框卡片 */
.pay-panel {
  border: 1px solid var(--border-subtle);
  border-radius: 4px;
  padding: 10px 12px;
  background: #fafbfc;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.pay-head {
  font-weight: 600;
  color: var(--status-danger-fg);
}

.pay-no {
  margin: 0;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.pay-content {
  margin: 0;
  padding: 8px 10px;
  background: #fff;
  border: 1px solid var(--border-subtle);
  border-radius: 3px;
  font-family: monospace;
  font-size: 12px;
  word-break: break-all;
}

.pay-status {
  margin: 0;
  font-size: 12px;
  color: var(--status-warning-fg);
}

@media (max-width: 900px) {
  .body {
    flex-direction: column;
    height: auto;
  }

  .left {
    width: 100%;
    max-height: none;
  }

  .right {
    width: 100%;
    flex-basis: auto;
    max-height: none;
  }
}
</style>
