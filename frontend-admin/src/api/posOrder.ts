import http from './http'

/**
 * POS 开单 / 改单 / 结账 / 结算接口（I-12）。
 * 全部不接受 storeId：门店只从令牌取，带了会被后端 4001。
 *
 * 金额字段一律不在请求里：前端只传明细、数量、优惠选项与支付方式，
 * 应收金额由服务端重算后返回。
 */

export interface PosMenuSku {
  id: number
  specName: string
  price: number
  soldOut: boolean
}

export interface PosMenuDish {
  id: number
  dishName: string
  unit: string
  minPrice: number
  priceFrom: boolean
  categoryId: number
  categoryName: string
  soldOut: boolean
  skus: PosMenuSku[]
}

export interface PosMenu {
  categories: { id: number; categoryName: string }[]
  dishes: PosMenuDish[]
}

export interface PosOrderBrief {
  id: number
  orderNo: string
  status: number
  statusLabel: string
  totalAmount: number
  discountAmount: number
  payAmount: number
  itemCount: number
  createdAt: string
}

export interface PosTableOrders {
  tableId: number
  tableNo: string
  area: string
  tableStatus: number
  tableStatusLabel: string
  unpaidTotal: number
  orders: PosOrderBrief[]
}

export interface PosOrderItem {
  id: number
  dishId: number
  skuId: number
  dishName: string
  skuName: string
  price: number
  quantity: number
  amount: number
  remark: string
  status: number
  statusLabel: string
}

export interface PosOrderDetail {
  id: number
  orderNo: string
  tableId: number
  tableNo: string
  source: number
  status: number
  statusLabel: string
  totalAmount: number
  discountAmount: number
  payAmount: number
  remark: string
  createdAt: string
  settledAt: string | null
  items: PosOrderItem[]
}

export interface PosPayment {
  payNo: string
  orderId: number
  orderNo: string
  method: number
  methodLabel: string
  amount: number
  status: number
  statusLabel: string
  paidAt: string | null
  /** 模拟支付单标识（MOCKPAY:<payNo>）；现金/银行卡为 null */
  mockContent: string | null
}

export interface PosSettleResult {
  order: PosOrderDetail
  payment: PosPayment
  tableStatus: number
  tableStatusLabel: string
}

/** 开单/加菜共用的一行明细；skuId 可空（单规格自动选中）。 */
export interface PosOrderLinePayload {
  dishId: number
  skuId?: number
  quantity: number
  remark?: string
}

export interface PosOpenPayload {
  tableId: number
  idempotentKey: string
  items: PosOrderLinePayload[]
  remark?: string
}

export interface PosSettlePayload {
  method: number
  discountRate?: number
  giftItemIds?: number[]
  roundOff?: boolean
  /** 会员储值（I-24）：method=5 必填，其余方式忽略 */
  memberId?: number
}

/** 收银台选会员（I-24）：仅本店启用会员，最多 10 条 */
export interface PosMemberLookup {
  id: number
  name: string
  phone: string
  balance: number
}

/** 小票明细行（已退不出现）。 */
export interface PosReceiptItem {
  id: number
  dishName: string
  skuName: string
  quantity: number
  price: number
  amount: number
}

/** 小票数据：金额、时间、收银员全部由服务端组装并格式化，前端只渲染。 */
export interface PosReceipt {
  storeName: string
  tableNo: string
  orderNo: string
  createdAt: string
  settledAt: string
  items: PosReceiptItem[]
  totalAmount: number
  discountAmount: number
  payAmount: number
  paymentMethod: number | null
  paymentMethodLabel: string
  mockPayment: boolean
  cashier: string
  printedAt: string
  /** 已完成的打印次数（不含本次）；页脚显示 printCount + 1 */
  printCount: number
  /** 会员卡号掩码（仅会员储值单有值，I-25）；无值时不渲染该行 */
  memberPhoneMasked?: string | null
  /** 消费后余额（该笔消费流水 balance_after，仅会员储值单有值，I-25） */
  memberBalanceAfter?: number | null
}

export interface PosReceiptLog {
  /** 包含本次的累计次数，由服务端统计 operation_log */
  printCount: number
  action: string
  printedAt: string
}

export interface PosLastSettled {
  orderId: number
  orderNo: string
  settledAt: string
}

export const posOrderApi = {
  menu: () => http.get<never, PosMenu>('/pos/order/menu'),
  tableOrders: (tableId: number) => http.get<never, PosTableOrders>(`/pos/order/table/${tableId}`),
  detail: (orderId: number) => http.get<never, PosOrderDetail>(`/pos/order/${orderId}`),
  open: (payload: PosOpenPayload) => http.post<never, PosOrderDetail>('/pos/order/open', payload),
  addItems: (orderId: number, items: PosOrderLinePayload[]) =>
    http.post<never, PosOrderDetail>(`/pos/order/${orderId}/items`, { items }),
  changeQuantity: (orderId: number, itemId: number, quantity: number) =>
    http.patch<never, PosOrderDetail>(`/pos/order/${orderId}/items/${itemId}`, { quantity }),
  returnItem: (orderId: number, itemId: number) =>
    http.post<never, PosOrderDetail>(`/pos/order/${orderId}/items/${itemId}/return`),
  updateRemark: (orderId: number, remark: string) =>
    http.patch<never, PosOrderDetail>(`/pos/order/${orderId}`, { remark }),
  checkout: (tableId: number) => http.post<never, PosTableOrders>('/pos/order/checkout', { tableId }),
  settle: (orderId: number, payload: PosSettlePayload) =>
    http.post<never, PosSettleResult>(`/pos/order/${orderId}/settle`, payload),
  payment: (payNo: string) => http.get<never, PosPayment>(`/pos/pay/${payNo}`),
  mockSuccess: (payNo: string) => http.post<never, PosPayment>(`/pos/pay/${payNo}/mock-success`),
  lookupMember: (keyword: string) =>
    http.get<never, PosMemberLookup[]>('/pos/member/lookup', { params: { keyword } }),
  receipt: (orderId: number) => http.get<never, PosReceipt>(`/pos/order/${orderId}/receipt`),
  logReceipt: (orderId: number, result: string) =>
    http.post<never, PosReceiptLog>(`/pos/order/${orderId}/receipt/log`, { result }),
  lastSettled: (tableId: number) => http.get<never, PosLastSettled>(`/pos/order/table/${tableId}/last-settled`)
}