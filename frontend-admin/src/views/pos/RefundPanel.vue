<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import { usePosRefundStore } from '@/stores/posRefund'
import { useUserStore } from '@/stores/user'
import { PERMISSIONS } from '@/auth/perms'
import {
  REFUND_AUDIT_STATUS,
  REFUND_DIRECT_AMOUNT_LIMIT,
  REFUND_DIRECT_RATIO_LIMIT,
  REFUND_TYPE,
  REFUND_TYPE_OPTIONS,
  auditStatusMeta
} from '@/constants/refund'
import { ORDER_ITEM_STATUS, ORDER_STATUS } from '@/constants/orderStatus'

/**
 * POS 退款与整单取消（I-14，任务书 P-08/4.5/7.3）。
 *
 * 左：按订单号（扫码枪可直接输入）定位已结账订单，选择整单或单品退款并填写原因；
 * 右：待审核列表（店长）与订单退款记录。
 *
 * 状态与金额只读后端：审核状态、订单状态、分摊金额全部渲染接口返回值；
 * 前端不推导状态、不重算单品分摊。待审核期间订单不变（后端保证）。
 */
const route = useRoute()
const router = useRouter()
const store = usePosRefundStore()
const userStore = useUserStore()

const keyword = ref(String(route.query.orderNo ?? ''))
const refundType = ref<number>(REFUND_TYPE.WHOLE)
const selectedItemIds = ref<number[]>([])
const reason = ref('')
const activeTab = ref<'apply' | 'audit'>('apply')

const canAudit = computed(() => userStore.can(PERMISSIONS.REFUND_AUDIT))
const activeItems = computed(() =>
  (store.order?.items ?? []).filter((item) => item.status !== ORDER_ITEM_STATUS.REFUNDED)
)
const canCancel = computed(() => store.order?.status === ORDER_STATUS.PENDING)
const canRefund = computed(() => store.order?.status === ORDER_STATUS.SETTLED)

onMounted(async () => {
  const orderId = Number(route.query.orderId ?? 0)
  if (orderId > 0) {
    await store.loadByOrderId(orderId)
  } else if (keyword.value) {
    await store.loadByNo(keyword.value)
  }
  if (canAudit.value) {
    await store.loadPending()
  }
})

async function lookup(): Promise<void> {
  await store.loadByNo(keyword.value)
}

async function submit(): Promise<void> {
  if (!store.order) {
    return
  }
  if (!reason.value.trim()) {
    await ElMessageBox.alert('请填写退款原因', '提示', { confirmButtonText: '知道了' })
    return
  }
  if (refundType.value === REFUND_TYPE.ITEM && selectedItemIds.value.length === 0) {
    await ElMessageBox.alert('单品退款请先勾选明细', '提示', { confirmButtonText: '知道了' })
    return
  }
  const done = await store.apply({
    orderId: store.order.id,
    refundType: refundType.value,
    itemIds: refundType.value === REFUND_TYPE.ITEM ? [...selectedItemIds.value] : undefined,
    reason: reason.value.trim()
  })
  if (done) {
    reason.value = ''
    selectedItemIds.value = []
  }
}

async function cancelOrder(): Promise<void> {
  if (!store.order) {
    return
  }
  const { value } = await ElMessageBox.prompt('整单取消原因（必填）', '取消订单', {
    confirmButtonText: '确认取消',
    cancelButtonText: '返回',
    inputValue: '顾客取消'
  })
  await store.cancel(store.order.id, value)
}

async function approve(refundId: number): Promise<void> {
  await ElMessageBox.confirm('审核通过后会立即回补库存，确认通过？', '退款审核', {
    confirmButtonText: '通过',
    cancelButtonText: '返回'
  })
  await store.approve(refundId)
}

async function reject(refundId: number): Promise<void> {
  const { value } = await ElMessageBox.prompt('驳回原因（必填）', '驳回退款', {
    confirmButtonText: '确认驳回',
    cancelButtonText: '返回'
  })
  if (!value || !value.trim()) {
    await ElMessageBox.alert('驳回原因不能为空', '提示', { confirmButtonText: '知道了' })
    return
  }
  await store.reject(refundId, value.trim())
}

function money(value: number | null | undefined): string {
  return (Number(value) || 0).toFixed(2)
}
</script>

<template>
  <section class="pos-refund-page" data-testid="pos-refund-page">
    <header class="bar">
      <el-button size="large" class="btn" data-testid="pos-refund-back" @click="router.push('/pos')">
        返回桌台
      </el-button>
      <h1 class="title">收银台 · 退款与取消</h1>
      <p class="threshold">
        收银员直通：单笔 ≤ {{ REFUND_DIRECT_AMOUNT_LIMIT }} 元且比例 ≤
        {{ Math.round(REFUND_DIRECT_RATIO_LIMIT * 100) }}% 且当日订单；否则提交店长审核。
        整单退款比例恒为 100%，收银员发起一律待审核（店长发起直通）。
      </p>
    </header>

    <p v-if="store.opError" class="banner banner-error" data-testid="pos-refund-error">{{ store.opError }}</p>
    <p v-if="store.notice" class="banner" data-testid="pos-refund-notice">{{ store.notice }}</p>

    <el-tabs v-model="activeTab" class="tabs">
      <el-tab-pane label="退款申请" name="apply">
        <section class="lookup">
          <el-input
            v-model="keyword"
            size="large"
            class="search"
            placeholder="扫码枪/键盘输入订单号，回车查询"
            data-testid="pos-refund-search"
            @keyup.enter="lookup"
          />
          <el-button size="large" class="btn" :loading="store.busy"
                     data-testid="pos-refund-lookup" @click="lookup">
            查询订单
          </el-button>
        </section>

        <div v-if="store.order" class="grid">
          <section class="card" data-testid="pos-refund-order">
            <h2 class="card-title">订单 {{ store.order.orderNo }}</h2>
            <dl class="meta">
              <dt>桌号</dt><dd>{{ store.order.tableNo }}</dd>
              <dt>状态</dt><dd data-testid="pos-refund-order-status">{{ store.order.statusLabel }}</dd>
              <dt>应收</dt><dd>¥{{ money(store.order.payAmount) }}</dd>
              <dt>优惠</dt><dd>¥{{ money(store.order.discountAmount) }}</dd>
            </dl>

            <h3 class="sub">有效明细（已退不显示）</h3>
            <el-checkbox-group v-model="selectedItemIds" class="items">
              <el-checkbox
                v-for="item in activeItems"
                :key="item.id"
                :value="item.id"
                :label="`${item.dishName}${item.skuName ? '/' + item.skuName : ''} ×${item.quantity} ¥${money(item.amount)}（${item.statusLabel}）`"
                :data-testid="`pos-refund-item-${item.id}`"
              />
            </el-checkbox-group>

            <h3 class="sub">退款方式</h3>
            <el-radio-group v-model="refundType" class="types" data-testid="pos-refund-type">
              <el-radio-button v-for="option in REFUND_TYPE_OPTIONS" :key="option.value" :value="option.value">
                {{ option.label }}
              </el-radio-button>
            </el-radio-group>

            <el-input
              v-model="reason"
              type="textarea"
              :rows="2"
              maxlength="255"
              show-word-limit
              placeholder="退款原因（必填）"
              data-testid="pos-refund-reason"
            />

            <div class="actions">
              <el-button
                type="primary"
                size="large"
                class="btn"
                :loading="store.busy"
                :disabled="!canRefund"
                data-testid="pos-refund-submit"
                @click="submit"
              >
                提交退款
              </el-button>
              <el-button
                type="danger"
                size="large"
                class="btn"
                :loading="store.busy"
                :disabled="!canCancel"
                data-testid="pos-refund-cancel"
                @click="cancelOrder"
              >
                整单取消
              </el-button>
            </div>
            <p v-if="!canRefund" class="hint">
              只有已结账（status=3）订单可退款；待接单（status=0）订单可整单取消。
            </p>
          </section>

          <section class="card" data-testid="pos-refund-records">
            <h2 class="card-title">退款记录</h2>
            <el-table :data="store.records" size="small" empty-text="暂无退款记录">
              <el-table-column prop="refundNo" label="退款单号" min-width="150" />
              <el-table-column prop="refundTypeLabel" label="类型" width="90" />
              <el-table-column label="金额" width="90">
                <template #default="{ row }">¥{{ money(row.amount) }}</template>
              </el-table-column>
              <el-table-column label="审核" width="100">
                <template #default="{ row }">
                  <el-tag :type="auditStatusMeta(row.auditStatus).elType" effect="light">
                    {{ row.auditStatusLabel }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="reason" label="原因" min-width="120" />
              <el-table-column prop="auditRemark" label="审核备注" min-width="120" />
            </el-table>
          </section>
        </div>
        <p v-else class="hint">输入订单号查询订单；退款只允许已结账订单，取消只允许待接单订单。</p>
      </el-tab-pane>

      <el-tab-pane v-if="canAudit" label="待审核" name="audit">
        <section class="card" data-testid="pos-refund-pending">
          <div class="pending-head">
            <h2 class="card-title">待审核退款（{{ store.pending.length }}）</h2>
            <el-button size="large" class="btn" :loading="store.busy" @click="store.loadPending()">
              刷新
            </el-button>
          </div>
          <el-table :data="store.pending" size="small" empty-text="没有待审核退款">
            <el-table-column prop="refundNo" label="退款单号" min-width="150" />
            <el-table-column prop="orderNo" label="订单号" min-width="150" />
            <el-table-column prop="refundTypeLabel" label="类型" width="90" />
            <el-table-column label="金额" width="90">
              <template #default="{ row }">¥{{ money(row.amount) }}</template>
            </el-table-column>
            <el-table-column prop="reason" label="原因" min-width="120" />
            <el-table-column label="操作" width="200">
              <template #default="{ row }">
                <el-button size="small" type="primary" :loading="store.busy"
                           :data-testid="`pos-refund-approve-${row.id}`" @click="approve(row.id)">
                  通过
                </el-button>
                <el-button size="small" type="danger" :loading="store.busy"
                           :data-testid="`pos-refund-reject-${row.id}`" @click="reject(row.id)">
                  驳回
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </section>
      </el-tab-pane>
    </el-tabs>
  </section>
</template>

<style scoped>
.pos-refund-page { display: flex; flex-direction: column; gap: 12px; padding: 12px; min-height: 100%; }
.bar { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.title { margin: 0; font-size: 20px; }
.threshold { margin: 0; color: var(--el-text-color-regular); font-size: 12px; flex: 1 1 420px; }
.btn { min-height: 48px; }
.banner { margin: 0; padding: 8px 12px; border-radius: 6px; background: var(--status-success-bg); color: var(--el-color-success-dark-2); }
.banner-error { background: var(--status-danger-bg); color: var(--status-danger-fg); }
.tabs { flex: 1; }
.lookup { display: flex; gap: 12px; margin-bottom: 12px; }
.search { flex: 1; }
.grid { display: grid; grid-template-columns: minmax(0, 1.25fr) minmax(0, 1fr); gap: 12px; }
.card { background: #fff; border: 1px solid var(--el-border-color-light); border-radius: 8px; padding: 12px; display: flex; flex-direction: column; gap: 10px; }
.card-title { margin: 0; font-size: 16px; }
.meta { display: grid; grid-template-columns: 64px 1fr; gap: 4px 8px; margin: 0; }
.meta dt { color: var(--el-text-color-secondary); }
.meta dd { margin: 0; }
.sub { margin: 4px 0 0; font-size: 14px; color: var(--el-text-color-regular); }
.items { display: flex; flex-direction: column; gap: 4px; }
.types { margin: 0; }
.actions { display: flex; gap: 12px; }
.hint { margin: 0; color: var(--el-text-color-secondary); font-size: 12px; }
.pending-head { display: flex; align-items: center; justify-content: space-between; }
@media (max-width: 1100px) {
  .grid { grid-template-columns: 1fr; }
}
</style>