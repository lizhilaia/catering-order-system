<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useShiftStore } from '@/stores/shift'
import { SHIFT_STATUS } from '@/constants/shift'
import {
  RECEIPT_PRINT_PROBE_MS,
  RECEIPT_PRINT_RESULT,
  type ReceiptPrintResult
} from '@/constants/receipt'

/**
 * POS 交班对账（I-14，任务书 P-09、7.5、7.3）。
 *
 * 开班 → 班次内经营 → 交班：汇总（现金/线上/退款/优惠/订单数）与核对结果全部由服务端计算；
 * 前端只渲染，不自行求和。交班后 matched=false 时展示落库值与实时值两组数字。
 *
 * 报表打印复用 I-13 的浏览器打印与三态（PRINTED / BLOCKED / ERROR），
 * 打印记录代表「已发起打印」，不是出纸凭证；用户取消与硬件失败不可检测。
 */
const router = useRouter()
const store = useShiftStore()
const printing = ref(false)
const printNotice = ref('')

const shift = computed(() => store.report?.shift ?? null)
const methods = computed(() => store.report?.methods ?? [])
const check = computed(() => store.report?.check ?? null)
const isOpen = computed(() => shift.value?.status === SHIFT_STATUS.OPEN)

let pageStyle: HTMLStyleElement | null = null

onMounted(() => {
  document.body.classList.add('shift-printing')
  pageStyle = document.createElement('style')
  pageStyle.textContent = '@page { size: A4 portrait; margin: 10mm; }'
  document.head.appendChild(pageStyle)
  void store.load()
})

onUnmounted(() => {
  document.body.classList.remove('shift-printing')
  pageStyle?.remove()
  pageStyle = null
})

function money(value: number | null | undefined): string {
  return (Number(value) || 0).toFixed(2)
}

/** 与 I-13 同构：窗口内触发 beforeprint → PRINTED；超时未见 → BLOCKED。 */
function observeBeforePrint(): Promise<'PRINTED' | 'BLOCKED'> {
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

async function printReport(): Promise<void> {
  if (!shift.value || printing.value) {
    return
  }
  printing.value = true
  printNotice.value = ''
  let result: ReceiptPrintResult = RECEIPT_PRINT_RESULT.PRINTED
  try {
    const probe = observeBeforePrint()
    window.print()
    const outcome = await probe
    if (outcome === 'BLOCKED') {
      result = RECEIPT_PRINT_RESULT.BLOCKED
      printNotice.value = '未检测到打印任务（可能被浏览器拦截），请检查打印权限后重试（本次记为 BLOCKED）。'
    }
  } catch (error) {
    result = RECEIPT_PRINT_RESULT.ERROR
    printNotice.value = `打印异常：${error instanceof Error ? error.message : String(error)}（本次记为 ERROR）`
  } finally {
    printing.value = false
  }
  await store.printLog(result)
}

// 仅开发构建：证据脚本钩子（生产构建整块被摇树删除）
if (import.meta.env.DEV) {
  const debugWindow = window as unknown as Record<string, unknown>
  debugWindow.__shiftState = () => ({
    shiftNo: shift.value?.shiftNo ?? null,
    status: shift.value?.status ?? null,
    matched: check.value?.matched ?? null,
    cashAmount: shift.value?.cashAmount ?? null,
    onlineAmount: shift.value?.onlineAmount ?? null,
    refundAmount: shift.value?.refundAmount ?? null,
    discountAmount: shift.value?.discountAmount ?? null,
    orderCount: shift.value?.orderCount ?? null,
    notice: store.notice,
    printNotice: printNotice.value
  })
  debugWindow.__shiftOpen = () => store.open()
  debugWindow.__shiftClose = () => store.close()
  debugWindow.__shiftPrint = () => printReport()
}
</script>

<template>
  <section class="pos-shift-page" data-testid="pos-shift-page">
    <header class="bar no-print">
      <el-button size="large" class="btn" data-testid="pos-shift-back" @click="router.push('/pos')">
        返回桌台
      </el-button>
      <h1 class="title">收银台 · 交班对账</h1>
      <el-button
        v-if="shift"
        size="large"
        class="btn"
        :loading="printing"
        data-testid="pos-shift-print"
        @click="printReport"
      >
        打印交班报表
      </el-button>
    </header>

    <p v-if="store.opError" class="banner banner-error no-print" data-testid="pos-shift-error">{{ store.opError }}</p>
    <p v-if="store.notice" class="banner no-print" data-testid="pos-shift-notice">{{ store.notice }}</p>
    <p v-if="printNotice" class="banner banner-warn no-print" data-testid="pos-shift-print-notice">{{ printNotice }}</p>

    <div v-if="shift" class="print-area" data-testid="pos-shift-report">
      <section class="card">
        <h2 class="card-title">班次 {{ shift.shiftNo }}</h2>
        <dl class="meta">
          <dt>收银员</dt><dd>{{ shift.cashierName }}</dd>
          <dt>状态</dt><dd data-testid="pos-shift-status">{{ shift.statusLabel }}</dd>
          <dt>开始</dt><dd>{{ shift.startTime }}</dd>
          <dt>结束</dt><dd>{{ shift.endTime ?? '—' }}</dd>
        </dl>
      </section>

      <section class="card">
        <h2 class="card-title">汇总</h2>
        <dl class="meta">
          <dt>现金</dt><dd data-testid="pos-shift-cash">¥{{ money(shift.cashAmount) }}</dd>
          <dt>线上</dt><dd data-testid="pos-shift-online">¥{{ money(shift.onlineAmount) }}</dd>
          <dt>退款</dt><dd data-testid="pos-shift-refund">¥{{ money(shift.refundAmount) }}</dd>
          <dt>优惠</dt><dd data-testid="pos-shift-discount">¥{{ money(shift.discountAmount) }}</dd>
          <dt>订单数</dt><dd data-testid="pos-shift-orders">{{ shift.orderCount }}</dd>
        </dl>
      </section>

      <section class="card">
        <h2 class="card-title">按支付方式</h2>
        <el-table :data="methods" size="small" data-testid="pos-shift-methods">
          <el-table-column prop="methodLabel" label="支付方式" />
          <el-table-column label="金额">
            <template #default="{ row }">¥{{ money(row.amount) }}</template>
          </el-table-column>
          <el-table-column prop="count" label="笔数" width="80" />
        </el-table>
      </section>

      <section v-if="check" class="card" data-testid="pos-shift-check">
        <h2 class="card-title">
          与支付记录核对
          <el-tag :type="check.matched ? 'success' : 'danger'" effect="light" class="check-tag">
            {{ check.matched ? '一致' : '存在差异' }}
          </el-tag>
        </h2>
        <el-table :data="[check]" size="small">
          <el-table-column label="项目" width="110">
            <template #default>落库 / 实时</template>
          </el-table-column>
          <el-table-column label="现金">
            <template #default="{ row }">¥{{ money(row.cashAmount) }} / ¥{{ money(row.realtimeCashAmount) }}</template>
          </el-table-column>
          <el-table-column label="线上">
            <template #default="{ row }">¥{{ money(row.onlineAmount) }} / ¥{{ money(row.realtimeOnlineAmount) }}</template>
          </el-table-column>
          <el-table-column label="退款">
            <template #default="{ row }">¥{{ money(row.refundAmount) }} / ¥{{ money(row.realtimeRefundAmount) }}</template>
          </el-table-column>
          <el-table-column label="优惠">
            <template #default="{ row }">¥{{ money(row.discountAmount) }} / ¥{{ money(row.realtimeDiscountAmount) }}</template>
          </el-table-column>
          <el-table-column label="订单数">
            <template #default="{ row }">{{ row.orderCount }} / {{ row.realtimeOrderCount }}</template>
          </el-table-column>
        </el-table>
        <p class="hint">
          核对在交班后用独立事务重新查库；差异不影响交班结果，请人工确认是否有窗口外支付或延迟提交。
        </p>
      </section>
    </div>

    <div class="actions no-print">
      <el-button
        v-if="!shift || !isOpen"
        type="primary"
        size="large"
        class="btn"
        :loading="store.busy"
        data-testid="pos-shift-open"
        @click="store.open()"
      >
        开班
      </el-button>
      <el-button
        v-if="shift && isOpen"
        type="warning"
        size="large"
        class="btn"
        :loading="store.busy"
        data-testid="pos-shift-close"
        @click="store.close()"
      >
        交班
      </el-button>
      <p class="hint">
        同一收银员同时只能有一个进行中班次；汇总按班次窗口统计已支付与已通过退款，
        优惠合计落 shift_record.discount_amount。
      </p>
    </div>
  </section>
</template>

<style scoped>
.pos-shift-page { display: flex; flex-direction: column; gap: 12px; padding: 12px; }
.bar { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.title { margin: 0; font-size: 20px; }
.btn { min-height: 48px; }
.banner { margin: 0; padding: 8px 12px; border-radius: 6px; background: var(--status-success-bg); color: var(--el-color-success-dark-2); }
.banner-error { background: var(--status-danger-bg); color: var(--status-danger-fg); }
.banner-warn { background: var(--status-warning-bg); color: var(--el-color-warning-dark-2); }
.print-area { display: flex; flex-direction: column; gap: 12px; }
.card { background: #fff; border: 1px solid var(--el-border-color-light); border-radius: 8px; padding: 12px; }
.card-title { margin: 0 0 8px; font-size: 16px; display: flex; align-items: center; gap: 8px; }
.meta { display: grid; grid-template-columns: 72px 1fr; gap: 4px 8px; margin: 0; }
.meta dt { color: var(--el-text-color-secondary); }
.meta dd { margin: 0; }
.actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.hint { margin: 0; color: var(--el-text-color-secondary); font-size: 12px; }
.check-tag { margin-left: 4px; }
@media print {
  .no-print { display: none !important; }
  .pos-shift-page { padding: 0; }
  .card { border: none; padding: 0; }
}
</style>

<style>
/* I-25 交班对账打印版式：仅在 ShiftPanel 挂载期间（body.shift-printing）生效，避免影响其他页面壳层。 */
@media print {
  body.shift-printing .shell-aside,
  body.shift-printing .shell-header {
    display: none !important;
  }

  body.shift-printing .shell-main,
  body.shift-printing .shell-content {
    margin: 0 !important;
    padding: 0 !important;
    width: 100% !important;
    min-height: 0 !important;
  }

  body.shift-printing {
    height: auto !important;
    overflow: visible !important;
    background: #fff !important;
  }

  body.shift-printing .pos-shift-page,
  body.shift-printing .card,
  body.shift-printing .card * {
    color: #000 !important;
  }

  /* 核对结果黑白打印可读：文字加粗 + 黑色边框，不只靠颜色区分 */
  body.shift-printing .check-tag {
    color: #000 !important;
    background: #fff !important;
    border: 1px solid #000 !important;
    font-weight: 700 !important;
  }

  body.shift-printing .hint {
    color: #333 !important;
  }
}
</style>