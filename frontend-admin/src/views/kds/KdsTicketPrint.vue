<script lang="ts">
/**
 * 同一 SPA 会话内，同一订单的制作单只自动打印一次（看板重复点击/刷新不重复触发）。
 */
const autoPrintedOrders = new Set<number>()

/** 仅 dev 证据脚本用：关闭 beforeprint 观测以构造 BLOCKED 分支。 */
let beforeprintDisabled = false
</script>

<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '@/api/http'
import { kdsApi, type KitchenTicket, type KitchenTicketLog } from '@/api/kds'
import {
  KITCHEN_AUTO_QUERY,
  KITCHEN_PRINT_PROBE_MS,
  KITCHEN_PRINT_RESULT,
  type KitchenPrintResult
} from '@/constants/kitchen'

/**
 * 后厨制作单预览 / 打印页（80mm 浏览器打印）。
 *
 * <h3>与 POS 小票的分工</h3>
 * 制作单只给待接单 / 制作中订单打印，内容由 GET /api/kds/order/{id}/ticket 组装（不含金额与我已退明细）；
 * 打印记录写 operation_log（「打印制作单 / 重打制作单」），不改变订单状态。
 * 浏览器无法检测用户取消与缺纸/离线，日志只上报可观测三态：PRINTED / BLOCKED / ERROR。
 */
const route = useRoute()
const router = useRouter()

const orderId = Number(route.params.orderId)
const ticket = ref<KitchenTicket | null>(null)
const error = ref('')
const notice = ref('')
const printing = ref(false)
const printedOnce = ref(false)
const seq = ref(1)
const printedAt = ref('')

let pageStyle: HTMLStyleElement | null = null

const messageOf = (error: unknown): string => (error instanceof Error ? error.message : String(error))

async function load(): Promise<void> {
  try {
    const data = await kdsApi.ticket(orderId)
    ticket.value = data
    // 服务端 printCount 是已完成次数，本次是第 printCount + 1 次
    seq.value = data.printCount + 1
    printedAt.value = data.printedAt
  } catch (cause) {
    error.value = cause instanceof ApiError ? cause.message : `加载制作单失败：${messageOf(cause)}`
  }
}

/** 监听 beforeprint：窗口内触发 → PRINTED；超时未见 → BLOCKED。 */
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
    const timer = window.setTimeout(() => finish('BLOCKED'), KITCHEN_PRINT_PROBE_MS)
    window.addEventListener('beforeprint', onBefore)
  })
}

/** 上报一次打印结果并刷新页脚序号与打印时间；日志失败只 warn，不影响页面。 */
async function report(result: KitchenPrintResult): Promise<void> {
  try {
    const log: KitchenTicketLog = await kdsApi.logTicket(orderId, result)
    seq.value = log.printCount
    printedAt.value = log.printedAt
  } catch (cause) {
    console.warn('[kds-ticket] 打印日志上报失败', messageOf(cause))
  }
}

async function attemptPrint(auto: boolean): Promise<void> {
  if (!ticket.value || printing.value) {
    return
  }
  printing.value = true
  notice.value = ''
  let result: KitchenPrintResult = KITCHEN_PRINT_RESULT.PRINTED
  try {
    const probe = observeBeforePrint()
    window.print()
    const outcome = await probe
    if (outcome === 'BLOCKED') {
      result = KITCHEN_PRINT_RESULT.BLOCKED
      notice.value = auto
        ? '自动打印可能被浏览器拦截：请点右侧「打印制作单」重试（本次已记为 BLOCKED）。'
        : '未检测到打印任务（可能被浏览器拦截），请检查浏览器打印权限后重试（本次已记为 BLOCKED）。'
    }
  } catch (cause) {
    result = KITCHEN_PRINT_RESULT.ERROR
    notice.value = `打印异常：${messageOf(cause)}（本次已记为 ERROR）`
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
  document.body.classList.add('kitchen-ticket-printing')
  pageStyle = document.createElement('style')
  pageStyle.textContent = '@page { size: 80mm auto; margin: 0; }'
  document.head.appendChild(pageStyle)
  await load()
  if (route.query.auto === KITCHEN_AUTO_QUERY && ticket.value && !autoPrintedOrders.has(orderId)) {
    autoPrintedOrders.add(orderId)
    await attemptPrint(true)
  }
})

onUnmounted(() => {
  document.body.classList.remove('kitchen-ticket-printing')
  pageStyle?.remove()
  pageStyle = null
})

// ------------------------------------------------------------------ 仅开发构建：证据脚本钩子
// 生产构建 import.meta.env.DEV 为 false，整块被摇树删除。
if (import.meta.env.DEV) {
  const debugWindow = window as unknown as Record<string, unknown>
  debugWindow.__kdsTicketState = () => ({
    orderId,
    printCount: ticket.value?.printCount ?? null,
    seq: seq.value,
    printedAt: printedAt.value,
    printing: printing.value,
    printedOnce: printedOnce.value,
    notice: notice.value,
    error: error.value
  })
  debugWindow.__kdsTicketPrint = () => attemptPrint(false)
  debugWindow.__kdsTicketDisableBeforeprint = (disabled?: boolean) => {
    beforeprintDisabled = disabled !== false
  }
}
</script>

<template>
  <section class="ticket-page" data-testid="kds-ticket-page">
    <header class="bar">
      <el-button size="large" data-testid="kds-ticket-back" @click="router.push('/kds')">
        返回看板
      </el-button>
      <h1 class="title">后厨看板 · 制作单</h1>
    </header>

    <p v-if="error" class="banner banner-error" data-testid="kds-ticket-error">{{ error }}</p>
    <p v-if="notice" class="banner" data-testid="kds-ticket-notice">{{ notice }}</p>

    <div v-if="ticket" class="stage">
      <div class="sheet-wrap">
        <article class="ticket-sheet" data-testid="kds-ticket-sheet">
          <h2 class="store" data-testid="kds-ticket-store">{{ ticket.storeName }}</h2>
          <p class="center">后厨制作单</p>
          <p class="line">
            <span>桌号</span><span class="table-no" data-testid="kds-ticket-table">{{ ticket.tableNo }}</span>
          </p>
          <p class="line">
            <span>订单编号</span><span data-testid="kds-ticket-order-no">{{ ticket.orderNo }}</span>
          </p>
          <p class="line">
            <span>下单时间</span><span data-testid="kds-ticket-created">{{ ticket.createdAt }}</span>
          </p>
          <p class="dash">----------------------------------------</p>
          <ul class="items" data-testid="kds-ticket-items">
            <li
              v-for="item in ticket.items"
              :key="item.id"
              class="item"
              :data-testid="`kds-ticket-item-${item.id}`"
            >
              <div class="item-name">
                {{ item.dishName }}<template v-if="item.skuName"> / {{ item.skuName }}</template>
                <span class="item-qty">×{{ item.quantity }}</span>
              </div>
              <div v-if="item.remark" class="item-remark">备注：{{ item.remark }}</div>
            </li>
          </ul>
          <p class="dash">----------------------------------------</p>
          <p v-if="ticket.remark" class="remark" data-testid="kds-ticket-remark">
            整单备注：{{ ticket.remark }}
          </p>
          <p v-else class="remark">整单备注：无</p>
          <p class="dash">----------------------------------------</p>
          <p class="line">
            <span>打印序号</span><span data-testid="kds-ticket-seq">第 {{ seq }} 次打印</span>
          </p>
          <p class="line">
            <span>打印时间</span><span data-testid="kds-ticket-printed-at">{{ printedAt }}</span>
          </p>
          <p class="center note">菜品明细以出餐时订单为准；已退菜品不显示</p>
          <p class="center note">缺纸/离线等硬件故障与用户取消无法检测</p>
        </article>
      </div>

      <aside class="ops">
        <el-button
          type="primary"
          size="large"
          class="print-btn"
          :loading="printing"
          data-testid="kds-ticket-print-btn"
          @click="attemptPrint(false)"
        >
          {{ printedOnce || ticket.printCount > 0 ? '重打制作单' : '打印制作单' }}
        </el-button>
        <el-button size="large" class="print-btn" data-testid="kds-ticket-back-board" @click="router.push('/kds')">
          返回后厨看板
        </el-button>
        <p class="hint">
          制作单由服务端组装，只含待制作/制作中订单的有效明细；打印记录只代表「已调起打印」，不是出纸凭证。
          用户取消与缺纸/离线无法检测。
        </p>
      </aside>
    </div>
  </section>
</template>

<style>
@page {
  size: 80mm auto;
  margin: 0;
}

@media print {
  body.kitchen-ticket-printing * {
    visibility: hidden;
  }

  body.kitchen-ticket-printing .ticket-sheet,
  body.kitchen-ticket-printing .ticket-sheet * {
    visibility: visible;
  }

  body.kitchen-ticket-printing .ticket-sheet {
    position: absolute;
    left: 0;
    top: 0;
    width: 80mm;
    margin: 0;
    padding: 3mm;
    border: 0;
    border-radius: 0;
    box-shadow: none;
  }
}
</style>

<style scoped>
.ticket-page {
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

/* 80mm 热敏：偏大的菜品字号，后厨一眼可读 */
.ticket-sheet {
  width: 80mm;
  box-sizing: border-box;
  padding: 3mm;
  margin: 0;
  background: #fff;
  color: #000;
  border: 1px solid #d8dde5;
  border-radius: 4px;
  font-family: Consolas, 'Courier New', monospace;
  font-size: 11px;
  line-height: 1.5;
  word-break: break-all;
}

.ticket-sheet .store {
  margin: 0 0 2px;
  font-size: 15px;
  text-align: center;
}

.ticket-sheet .center {
  margin: 2px 0;
  text-align: center;
}

.ticket-sheet .line {
  display: flex;
  justify-content: space-between;
  gap: 6px;
  margin: 2px 0;
}

.ticket-sheet .line span:last-child {
  text-align: right;
  flex-shrink: 0;
}

.ticket-sheet .table-no {
  font-size: 14px;
  font-weight: 700;
}

.ticket-sheet .dash {
  margin: 4px 0;
  overflow: hidden;
  white-space: nowrap;
  color: #555;
}

.ticket-sheet .items {
  list-style: none;
  margin: 0;
  padding: 0;
}

.ticket-sheet .item {
  margin: 5px 0;
}

.ticket-sheet .item-name {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  font-size: 13px;
  font-weight: 700;
}

.ticket-sheet .item-qty {
  flex-shrink: 0;
}

.ticket-sheet .item-remark {
  font-size: 12px;
  color: #333;
}

.ticket-sheet .remark {
  margin: 2px 0;
  font-size: 12px;
}

.ticket-sheet .note {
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
