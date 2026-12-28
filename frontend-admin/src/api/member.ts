import http from '@/api/http'
import type { PageResult } from '@/api/store'

/** 会员视图（I-24），与后端 MemberVO 一致；金额为元。 */
export interface MemberVO {
  id: number
  storeId: number
  storeName: string
  phone: string
  name: string
  balance: number
  totalRecharge: number
  totalPay: number
  status: number
  statusLabel: string
  createdAt: string
  updatedAt: string
}

/** 会员余额流水（I-24）：type 1 充值 2 消费 3 退款回补；amount 恒为正数。 */
export interface MemberTransactionVO {
  id: number
  type: number
  typeLabel: string
  amount: number
  balanceAfter: number
  orderId: number
  orderNo: string
  refundNo: string
  operatorId: number
  operatorName: string
  remark: string
  createdAt: string
}

export interface MemberQuery {
  storeId?: number
  keyword?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

export interface MemberCreatePayload {
  phone: string
  name: string
}

export interface MemberTransactionQuery {
  type?: number
  pageNum?: number
  pageSize?: number
}

/** 列表固定每页 20 条（后端上限 100）。 */
export const MEMBER_PAGE_SIZE = 20
export const MEMBER_STATUS = { DISABLED: 0, ENABLED: 1 } as const
export const MEMBER_PHONE_PATTERN = /^1[3-9]\d{9}$/
export const MEMBER_TX_TYPES: { value: number; label: string }[] = [
  { value: 1, label: '充值' },
  { value: 2, label: '消费' },
  { value: 3, label: '退款回补' }
]

/**
 * 会员管理（I-24，member:view / member:manage，最小角色 MANAGER）。
 * 门店口径：总部必传 storeId（缺省 4001）；店长不传，后端取令牌门店。
 * 模拟充值只加余额与流水，不写支付记录、不进交班、不进报表，不接真实支付通道。
 */
export const memberApi = {
  page: (params: MemberQuery) =>
    http
      .get<never, PageResult<MemberVO>>('/admin/members', { params })
      .then((data) => data as PageResult<MemberVO>),
  create: (storeId: number | undefined, payload: MemberCreatePayload) =>
    http
      .post<never, MemberVO>('/admin/members', payload, {
        params: storeId === undefined ? undefined : { storeId }
      })
      .then((data) => data as MemberVO),
  updateStatus: (id: number, status: number) =>
    http
      .patch<never, MemberVO>(`/admin/members/${id}/status`, { status })
      .then((data) => data as MemberVO),
  recharge: (id: number, amount: number) =>
    http
      .post<never, MemberVO>(`/admin/members/${id}/recharge`, { amount })
      .then((data) => data as MemberVO),
  transactions: (id: number, params: MemberTransactionQuery) =>
    http
      .get<never, PageResult<MemberTransactionVO>>(`/admin/members/${id}/transactions`, { params })
      .then((data) => data as PageResult<MemberTransactionVO>)
}
