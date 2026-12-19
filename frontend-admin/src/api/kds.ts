import http from './http'

/**
 * 后厨看板接口（I-09）。三个接口都不接受 storeId 参数：门店只从令牌取，
 * 带了会被后端 4001，所以这里一个参数都不拼。
 */

/** 明细行：与后端 OrderItemVO 一一对应（下单时刻快照）。 */
export interface KdsOrderItem {
  dishName: string
  skuName: string
  price: number
  quantity: number
  amount: number
  remark: string
  status: number
  statusLabel: string
}

/** 订单卡片：与后端 KdsOrderVO 一一对应。statusLabel 直接用后端给的，前端不推断。 */
export interface KdsOrder {
  id: number
  orderNo: string
  tableNo: string
  status: number
  statusLabel: string
  createdAt: string
  acceptedAt: string | null
  readyAt: string | null
  remark: string
  items: KdsOrderItem[]
}

/** 增量拉取响应（与后端 IncrementalPullVO 一一对应）。 */
export interface IncrementalPull {
  /** 游标：服务端查询前的毫秒时间（取整到秒），原样保存，下次作为 since 回传。 */
  serverTime: number
  /** true 表示命中超过 200 条，本次不完整，必须回退整表 list。 */
  hasMore: boolean
  /** 与看板同构，包含全部状态 0–5（终态由前端移除）。 */
  orders: KdsOrder[]
}

/** 后厨制作单（与后端 KitchenTicketVO 一一对应）。 */
export interface KitchenTicketItem {
  id: number
  dishName: string
  skuName: string
  quantity: number
  remark: string
}

export interface KitchenTicket {
  storeName: string
  tableNo: string
  orderNo: string
  createdAt: string
  printedAt: string
  items: KitchenTicketItem[]
  remark: string
  printCount: number
}

/** 制作单打印日志结果（与后端 KitchenTicketLogVO 一一对应）：printCount 含本次。 */
export interface KitchenTicketLog {
  printCount: number
  action: string
  printedAt: string
}

export const kdsApi = {
  ticket: (id: number) => http.get<never, KitchenTicket>(`/kds/order/${id}/ticket`),
  logTicket: (id: number, result: string) =>
    http.post<never, KitchenTicketLog>(`/kds/order/${id}/ticket/log`, { result }),
  list: () => http.get<never, KdsOrder[]>('/kds/order/list'),
  incremental: (since: number) => http.get<never, IncrementalPull>(`/kds/order/incremental?since=${since}`),
  accept: (id: number) => http.post<never, KdsOrder>(`/kds/order/${id}/accept`),
  ready: (id: number) => http.post<never, KdsOrder>(`/kds/order/${id}/ready`)
}