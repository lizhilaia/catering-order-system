import http from './http'

/**
 * 统计报表接口（I-15）。只读；权限 report:view（店长及以上）。
 *
 * 门店口径与订单/菜品读接口不同：总部不传 storeId 为跨店汇总，传则为单店下钻；
 * 店长不传（前端也不渲染切换器），由令牌决定本店，传他店后端 403。
 */

export type ReportScopeMode = 'ALL' | 'STORE'

export interface ReportScope {
  mode: ReportScopeMode
  storeId: number | null
  storeName: string
}

export interface ReportRange {
  from: string
  to: string
  days: number
}

export interface ReportKpi {
  grossRevenue: number
  refundAmount: number
  pendingRefundAmount: number
  netRevenue: number
  discountAmount: number
  orderCount: number
  refundedOrderCount: number
  cancelledCount: number
}

export interface ReportHour {
  hour: number
  orderCount: number
  revenue: number
}

export interface ReportDishRow {
  dishId: number
  dishName: string
  quantity: number
  amount: number
}

export interface ReportStoreRow {
  storeId: number
  storeName: string
  grossRevenue: number
  refundAmount: number
  netRevenue: number
  orderCount: number
}

export interface ReportSummary {
  scope: ReportScope
  range: ReportRange
  kpi: ReportKpi
  hours: ReportHour[]
  topDishes: ReportDishRow[]
  stores: ReportStoreRow[]
}

export type ReportSort = 'sales' | 'amount'

export interface ReportQuery {
  storeId?: number
  dateFrom?: string
  dateTo?: string
  sort?: ReportSort
}

function query(params: ReportQuery): string {
  const parts: string[] = []
  if (params.storeId !== undefined && params.storeId !== null) {
    parts.push(`storeId=${params.storeId}`)
  }
  if (params.dateFrom) {
    parts.push(`dateFrom=${params.dateFrom}`)
  }
  if (params.dateTo) {
    parts.push(`dateTo=${params.dateTo}`)
  }
  if (params.sort) {
    parts.push(`sort=${params.sort}`)
  }
  return parts.length > 0 ? `?${parts.join('&')}` : ''
}

export const reportApi = {
  /** 汇总 + 时段 + 排行 +（总部 ALL 模式）门店明细；空窗口也返回 200 与全 0。 */
  summary: (params: ReportQuery) =>
    http.get<never, ReportSummary>('/admin/report/summary' + query(params))
}