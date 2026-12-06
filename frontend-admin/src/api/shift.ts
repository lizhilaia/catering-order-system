import http from './http'

/**
 * POS 交班接口（I-14）。权限统一 order:settle，门店只从令牌取。
 * 汇总与核对结果全部由服务端计算，前端只渲染。
 */

export interface ShiftInfo {
  id: number
  shiftNo: string
  cashierId: number
  cashierName: string
  startTime: string
  endTime: string | null
  cashAmount: number
  onlineAmount: number
  refundAmount: number
  discountAmount: number
  orderCount: number
  status: number
  statusLabel: string
}

export interface PaymentMethodTotal {
  method: number
  methodLabel: string
  amount: number
  count: number
}

export interface ShiftCheck {
  matched: boolean
  cashAmount: number
  onlineAmount: number
  refundAmount: number
  discountAmount: number
  orderCount: number
  realtimeCashAmount: number
  realtimeOnlineAmount: number
  realtimeRefundAmount: number
  realtimeDiscountAmount: number
  realtimeOrderCount: number
}

export interface ShiftReport {
  shift: ShiftInfo
  methods: PaymentMethodTotal[]
  check: ShiftCheck
}

export const shiftApi = {
  open: () => http.post<never, ShiftInfo>('/pos/shift/open'),
  close: () => http.post<never, ShiftReport>('/pos/shift/close'),
  current: () => http.get<never, ShiftReport | null>('/pos/shift/current'),
  byId: (shiftId: number) => http.get<never, ShiftReport>('/pos/shift/' + shiftId),
  printLog: (shiftId: number, result: string) =>
    http.post<never, null>('/pos/shift/' + shiftId + '/print-log', { result })
}