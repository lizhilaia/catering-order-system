<script lang="ts">
/**
 * 同一 SPA 会话内，同一订单只自动打印一次：
 * 模拟支付可能同时从「轮询到 status=1」与「mock-success 返回」两条路径到达成功，
 * 加上本页刷新/重进，都可能重复触发自动打印；这里做会话级去重。
 */
const autoPrintedOrders = new Set<number>()

/** 仅 dev 证据脚本用：关闭 beforeprint 观测以构造 BLOCKED 分支（无头环境无法真实构造）。 */
let beforeprintDisabled = false
</script>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '@/api/http'
import { posOrderApi, type PosReceipt, type PosReceiptLog } from '@/api/posOrder'
import {
  RECEIPT_AUTO_QUERY,
  RECEIPT_PRINT_PROBE_MS,
  RECEIPT_PRINT_RESULT,
  type ReceiptPrintResult
} from '@/constants/receipt'
import { PAY_METHOD } from '@/constants/payment'

/**
 * POS 小票预览 / 重打页（I-13，任务书 P-07、4.6、7.3）。
 *
 * <h3>数据与时间</h3>
 * 小票字段全部来自 {@code GET /api/pos/order/{id}/receipt}：门店、桌号、订单号、
 * 下单/结账/打印时间、明细、合计/优惠/应收、支付方式、收银员都由服务端组装并格式化，
 * 前端不拼金额、不取本地时钟。
 *
 * <h3>打印口径</h3>
 * 浏览器无法检测用户取消与缺纸/离线，只上报可观测三态：
 * PRINTED（beforeprint 已触发）/ BLOCKED（1 秒内未见 beforeprint）/ ERROR（JS 异常）。
 * 页脚序号以服务端 operation_log 统计为准；并发下两个终端可能同号，不作为对账依据。
 */
const route = useRoute()
const router = useRouter()

const orderId = Number(route.params.orderId)
const receipt = ref<PosReceipt | null>(null)
const error = ref('')
const notice = ref('')
const printing = ref(false)
const printedOnce = ref(false)
const seq = ref(1)
const printedAt = ref('')

let pageStyle: HTMLStyleElement | null = null

const money = (value: number | null | undefined): string => Number(value ?? 0).toFixed(2)
const messageOf = (error: unknown): string => (error instanceof Error ? error.message : String(error))

/** I-25：仅会员储值单展示会员信息；卡号与消费后余额各自独立判空，不互相绑定。 */
const showMemberPhone = computed(
  () =>
    receipt.value?.paymentMethod === PAY_METHOD.MEMBER_BALANCE &&
    receipt.value?.memberPhoneMasked != null
)
const showMemberBalance = computed(
  () =>
    receipt.value?.paymentMethod === PAY_METHOD.MEMBER_BALANCE &&
    receipt.value?.memberBalanceAfter != null
)

async function load(): Promise<void> {
  try {
    const data = await posOrderApi.receipt(orderId)
    receipt.value = data
    // 服务端 printCount 是「已完成次数」，本次是第 printCount + 1 次
    seq.value = data.printCount + 1
    printedAt.value = data.printedAt
  } catch (cause) {
    error.value = cause instanceof ApiError ? cause.message : `加载小票失败：${messageOf(cause)}`
  }
}

/** 监听 beforeprint：窗口内触发 → PRINTED；超时未见 → BLOCKED（浏览器给不出更精确结果）。 */
function observeBeforePrint(): Promise<'PRINTED' | 'BLOCKED'> {
  if (beforeprintDisabled) {
    return Promise.resolve('BLOCKED')
  }
  return new Promise((resolve) => {
    let settled = false
    const finish = (value: 'PRINTED' | 'BLOCKED'): void => {
      if (settled) {
        return
      }
      settled = true
      window.clearTimeout(timer)
      window.removeEventListener('beforeprint', onBefore)
      resolve(value)
    }
    const onBefore = (): void => finish('PRINTED')
    const timer = window.setTimeout(() => finish('BLOCKED'), RECEIPT_PRINT_PROBE_MS)
    window.addEventListener('beforeprint', onBefore)
  })
}

/** 上报一次打印结果并据服务端返回刷新页脚序号与打印时间。日志失败只 warn，不影响页面。 */
async function report(result: ReceiptPrintResult): Promise<void> {
  try {
    const log: PosReceiptLog = await posOrderApi.logReceipt(orderId, result)
    seq.value = log.printCount
    printedAt.value = log.printedAt
  } catch (error) {
    console.warn('[receipt] 打印日志上报失败', messageOf(error))
  }
}

async function attemptPrint(auto: boolean): Promise<void> {
  if (!receipt.value || printing.value) {
    return
  }
  printing.value = true
  notice.value = ''
  let result: ReceiptPrintResult = RECEIPT_PRINT_RESULT.PRINTED
  try {
    const probe = observeBeforePrint()
    window.print()
    const outcome = await probe
    if (outcome === 'BLOCKED') {
      result = RECEIPT_PRINT_RESULT.BLOCKED
      notice.value = auto
        ? '自动打印可能被浏览器拦截：请点右侧「打印小票」重试（本次已记为 BLOCKED）。'
        : '未检测到打印任务（可能被浏览器拦截），请检查浏览器打印权限后重试（本次已记为 BLOCKED）。'
    }
  } catch (error) {
    result = RECEIPT_PRINT_RESULT.ERROR
    notice.value = `打印异常：${messageOf(error)}（本次已记为 ERROR）`
  } finally {
    printing.value = false
    printedOnce.value = true
  }
  await report(result)
  if (auto) {
    await router.replace({ path: route.path })
  }
}

onMounted(async () => {
  document.body.classList.add('receipt-printing')
  pageStyle = document.createElement('style')
  // Chromium 会丢弃非法的 "58mm auto" 声明（回退 Letter）；改用合法 58mm 宽 × 297mm 高，宽度保持热敏 58mm
  pageStyle.textContent = '@page { size: 58mm 297mm; margin: 0; }'
  document.head.appendChild(pageStyle)
  await load()
  if (route.query.auto === RECEIPT_AUTO_QUERY && receipt.value && !autoPrintedOrders.has(orderId)) {
    autoPrintedOrders.add(orderId)
    await attemptPrint(true)
  }
})

onUnmounted(() => {
  document.body.classList.remove('receipt-printing')
  pageStyle?.remove()
  pageStyle = null
})

// ------------------------------------------------------------------ 仅开发构建：证据脚本钩子
// 生产构建 import.meta.env.DEV 为 false，整块被摇树删除（交接卡 grep dist 验证）。
if (import.meta.env.DEV) {
  const debugWindow = window as unknown as Record<string, unknown>
  debugWindow.__posReceiptState = () => ({
    orderId,
    printCount: receipt.value?.printCount ?? null,
    seq: seq.value,
    printedAt: printedAt.value,
    printing: printing.value,
    printedOnce: printedOnce.value,
    notice: notice.value,
    error: error.value
  })
  debugWindow.__posReceiptPrint = () => attemptPrint(false)
  debugWindow.__posReceiptDisableBeforeprint = (disabled?: boolean) => {
    beforeprintDisabled = disabled !== false
  }
}
</script>

<template>
  <section class="pos-receipt-page" data-testid="pos-receipt-page">
    <header class="bar">
      <el-button size="large" class="btn" data-testid="pos-receipt-back" @click="router.push('/pos')">
        返回桌台
      </el-button>
      <h1 class="title">收银台 · 小票</h1>
    </header>

    <p v-if="error" class="banner banner-error" data-testid="pos-receipt-error">{{ error }}</p>
    <p v-if="notice" class="banner" data-testid="pos-receipt-notice">{{ notice }}</p>

    <div v-if="receipt" class="stage">
      <div class="sheet-wrap">
        <article class="receipt-sheet" data-testid="pos-receipt-sheet">
          <h2 class="store" data-testid="pos-receipt-store">{{ receipt.storeName }}</h2>
          <p class="center">销售小票</p>
          <p class="line"><span>桌号</span><span data-testid="pos-receipt-table">{{ receipt.tableNo }}</span></p>
          <p class="line">
            <span>订单编号</span><span data-testid="pos-receipt-order-no">{{ receipt.orderNo }}</span>
          </p>
          <p class="line">
            <span>下单时间</span><span data-testid="pos-receipt-created">{{ receipt.createdAt }}</span>
          </p>
          <p class="line">
            <span>结账时间</span><span data-testid="pos-receipt-settled">{{ receipt.settledAt }}</span>
          </p>
          <p class="dash">--------------------------------</p>
          <ul class="items" data-testid="pos-receipt-items">
            <li v-for="item in receipt.items" :key="item.id" class="item"
                :data-testid="`pos-receipt-item-${item.id}`">
              <div class="item-name">
                {{ item.dishName }}<template v-if="item.skuName">/{{ item.skuName }}</template>
              </div>
              <div class="item-line">
                <span class="item-qty">{{ item.quantity }} × {{ money(item.price) }}</span>
                <span class="item-amount" :data-testid="`pos-receipt-amount-${item.id}`">
                  {{ money(item.amount) }}
                </span>
              </div>
            </li>
          </ul>
          <p class="dash">--------------------------------</p>
          <p class="line">
            <span>合计</span><span data-testid="pos-receipt-total">¥{{ money(receipt.totalAmount) }}</span>
          </p>
          <p class="line">
            <span>优惠</span>
            <span data-testid="pos-receipt-discount">-¥{{ money(receipt.discountAmount) }}</span>
          </p>
          <p class="line pay">
            <span>应收</span><span data-testid="pos-receipt-pay">¥{{ money(receipt.payAmount) }}</span>
          </p>
          <p class="dash">--------------------------------</p>
          <p class="line">
            <span>支付方式</span>
            <span data-testid="pos-receipt-method">
              {{ receipt.paymentMethodLabel }}<template v-if="receipt.mockPayment">（模拟支付）</template>
            </span>
          </p>
          <p v-if="showMemberPhone" class="line">
            <span>会员卡号</span>
            <span data-testid="pos-receipt-member-phone">{{ receipt.memberPhoneMasked }}</span>
          </p>
          <p v-if="showMemberBalance" class="line">
            <span>消费后余额</span>
            <span data-testid="pos-receipt-member-balance">¥{{ money(receipt.memberBalanceAfter) }}</span>
          </p>
          <p class="line">
            <span>收银员</span><span data-testid="pos-receipt-cashier">{{ receipt.cashier }}</span>
          </p>
          <p class="dash">--------------------------------</p>
          <p class="line">
            <span>打印序号</span><span data-testid="pos-receipt-seq">第 {{ seq }} 次打印</span>
          </p>
          <p class="line">
            <span>打印时间</span><span data-testid="pos-receipt-printed-at">{{ printedAt }}</span>
          </p>
          <p v-if="receipt.mockPayment" class="center note">本单为模拟支付，未接入真实支付通道</p>
          <p class="center note">谢谢惠顾</p>
          <p class="center note">缺纸/离线等硬件故障与用户取消无法检测</p>
        </article>
      </div>

      <aside class="ops" data-testid="pos-receipt-ops">
        <el-button type="primary" size="large" class="print-btn" :loading="printing"
                   data-testid="pos-receipt-print-btn" @click="attemptPrint(false)">
          {{ printedOnce || receipt.printCount > 0 ? '重打小票' : '打印小票' }}
        </el-button>
        <el-button size="large" class="print-btn" data-testid="pos-receipt-back-settle" @click="router.back()">
          返回上一页
        </el-button>
        <p class="hint">
          小票由服务端组装，金额与订单逐项一致。打印记录只代表「已调起打印」，不是出纸凭证；
          用户取消与缺纸/离线无法检测。
        </p>
      </aside>
    </div>
  </section>
</template>

<style>
@media print {
  body.receipt-printing * {
    visibility: hidden;
  }

  body.receipt-printing .receipt-sheet,
  body.receipt-printing .receipt-sheet * {
    visibility: visible;
  }

  body.receipt-printing .receipt-sheet {
    position: absolute;
    left: 0;
    top: 0;
    width: 58mm;
    margin: 0;
    padding: 2mm;
    border: 0;
    border-radius: 0;
    box-shadow: none;
  }
}
</style>

<style scoped>
.pos-receipt-page {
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
  padding-bottom: 8px;
  border-bottom: 1px solid var(--el-border-color-light);
}

.title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
}

.btn,
.print-btn {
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

.stage {
  display: flex;
  align-items: flex-start;
  gap: 20px;
  min-width: 0;
}

.sheet-wrap {
  flex: 0 0 auto;
  padding: 18px;
  background: #eceff3;
  border-radius: 12px;
}

/* 58mm 热敏：32 列/行，10px 等宽，明细两行布局，金额右对齐 */
.receipt-sheet {
  width: 58mm;
  box-sizing: border-box;
  padding: 2mm;
  margin: 0;
  background: #fff;
  color: #000;
  border: 1px solid #d8dde5;
  border-radius: 4px;
  font-family: Consolas, 'Courier New', monospace;
  font-size: 10px;
  line-height: 1.5;
  word-break: break-all;
}

.receipt-sheet .store {
  margin: 0 0 2px;
  font-size: 13px;
  text-align: center;
}

.receipt-sheet .center {
  margin: 2px 0;
  text-align: center;
}

.receipt-sheet .line {
  display: flex;
  justify-content: space-between;
  gap: 6px;
  margin: 2px 0;
}

.receipt-sheet .line span:last-child {
  text-align: right;
  flex-shrink: 0;
}

.receipt-sheet .dash {
  margin: 4px 0;
  overflow: hidden;
  white-space: nowrap;
  color: #555;
}

.receipt-sheet .items {
  list-style: none;
  margin: 0;
  padding: 0;
}

.receipt-sheet .item {
  margin: 3px 0;
}

.receipt-sheet .item-name {
  word-break: break-all;
}

.receipt-sheet .item-line {
  display: flex;
  justify-content: space-between;
  gap: 6px;
}

.receipt-sheet .item-amount {
  flex-shrink: 0;
  text-align: right;
}

.receipt-sheet .pay {
  font-weight: 700;
}

.receipt-sheet .note {
  font-size: 9px;
  color: #333;
}

.ops {
  flex: 0 0 300px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 16px;
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-radius: 12px;
}

.print-btn {
  width: 100%;
  height: 48px;
  margin-left: 0;
  font-size: 16px;
}

.hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

@media (max-width: 900px) {
  .stage {
    flex-direction: column;
  }

  .ops {
    width: 100%;
    flex-basis: auto;
  }
}
</style>