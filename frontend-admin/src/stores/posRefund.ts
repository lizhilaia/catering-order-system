import { ref } from 'vue'
import { defineStore } from 'pinia'
import { posRefundApi, type RefundApplyPayload, type RefundRecord } from '@/api/posRefund'
import { posOrderApi, type PosOrderDetail } from '@/api/posOrder'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { money } from '@/utils/format'

/**
 * POS 退款 store（I-14）。
 *
 * 页面只渲染服务端返回的订单、退款单与金额；前端不推导状态、不重算分摊。
 * 审核列表只对店长可见（后端 refund:audit 403 兜底）。
 */
export const usePosRefundStore = defineStore('posRefund', () => {
  const order = ref<PosOrderDetail | null>(null)
  const records = ref<RefundRecord[]>([])
  const pending = ref<RefundRecord[]>([])
  const { busy, opError, notice, run } = useAsyncAction()

  async function loadByNo(orderNo: string): Promise<void> {
    const keyword = orderNo.trim()
    if (!keyword) {
      opError.value = '请输入订单号'
      return
    }
    await run(async () => {
      const detail = await posRefundApi.orderByNo(keyword)
      order.value = detail
      records.value = await posRefundApi.byOrder(detail.id)
      notice.value = ''
    }, '查询订单失败')
  }

  async function loadByOrderId(orderId: number): Promise<void> {
    await run(async () => {
      order.value = await posOrderApi.detail(orderId)
      records.value = await posRefundApi.byOrder(orderId)
    }, '加载订单失败')
  }

  async function apply(payload: RefundApplyPayload): Promise<boolean> {
    const result = await run(() => posRefundApi.apply(payload), '退款申请失败')
    if (!result) {
      return false
    }
    notice.value = result.auditStatus === 1
      ? `退款已通过：${result.refundTypeLabel} ¥${money(result.amount)}`
      : `已提交店长审核：${result.refundTypeLabel} ¥${money(result.amount)}（订单状态未变）`
    if (order.value) {
      await loadByOrderId(order.value.id)
    }
    return true
  }

  async function cancel(orderId: number, reason: string): Promise<void> {
    const done = await run(async () => {
      await posRefundApi.cancel(orderId, reason)
      return true
    }, '取消订单失败')
    if (done) {
      notice.value = '订单已取消（0→4），库存已回补'
      await loadByOrderId(orderId)
    }
  }

  async function loadPending(): Promise<void> {
    await run(async () => {
      pending.value = await posRefundApi.pending()
    }, '加载待审核列表失败')
  }

  async function approve(refundId: number): Promise<void> {
    const result = await run(() => posRefundApi.approve(refundId), '审核失败')
    if (result) {
      notice.value = `已审核通过：¥${money(result.amount)}（库存已回补）`
      await loadPending()
    }
  }

  async function reject(refundId: number, reason: string): Promise<void> {
    const result = await run(() => posRefundApi.reject(refundId, reason), '驳回失败')
    if (result) {
      notice.value = `已驳回：${reason}`
      await loadPending()
    }
  }


  return {
    order, records, pending, busy, opError, notice,
    loadByNo, loadByOrderId, apply, cancel, loadPending, approve, reject
  }
})