import http from './http'
import type { PosOrderDetail } from './posOrder'

/**
 * POS 退款与整单取消接口（I-14）。全部不接受 storeId：门店只从令牌取，带了会被后端 4001。
 *
 * 退款是模拟记账：不接任何真实退款通道，后端只写 refund_record / refund_item，
 * 不改也不生成 payment_record。
 */

export interface RefundItemRow {
  orderItemId: number
  dishName: string
  skuName: string
  quantity: number
  amount: number
}

export interface RefundRecord {
  id: number
  refundNo: string
  orderId: number
  orderNo: string
  refundType: number
  refundTypeLabel: string
  amount: number
  reason: string
  auditStatus: number
  auditStatusLabel: string
  auditRemark: string
  applyUserId: number
  auditUserId: number
  auditAt: string | null
  createdAt: string
  items: RefundItemRow[]
}

export interface RefundApplyPayload {
  orderId: number
  refundType: number
  itemIds?: number[]
  reason: string
}

export const posRefundApi = {
  apply: (payload: RefundApplyPayload) =>
    http.post<never, RefundRecord>('/pos/order/refund', payload),
  byOrder: (orderId: number) => http.get<never, RefundRecord[]>('/pos/order/' + orderId + '/refunds'),
  pending: () => http.get<never, RefundRecord[]>('/pos/refund/pending'),
  approve: (refundId: number) =>
    http.post<never, RefundRecord>('/pos/refund/' + refundId + '/approve'),
  reject: (refundId: number, reason: string) =>
    http.post<never, RefundRecord>('/pos/refund/' + refundId + '/reject', { reason }),
  cancel: (orderId: number, reason: string) =>
    http.post<never, null>('/pos/order/cancel', { orderId, reason }),
  /** 退款入口按订单号定位（扫码枪直接输入），只读。 */
  orderByNo: (orderNo: string) =>
    http.get<never, PosOrderDetail>('/pos/order/by-no/' + encodeURIComponent(orderNo))
}