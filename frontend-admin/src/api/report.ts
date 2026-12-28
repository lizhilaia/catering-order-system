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

/** 销量预测（I-23）：近 14 天日序列 + 未来 7 天预测（最小二乘线性回归）。 */
export interface ForecastDay {
  date: string
  orderCount: number
  netRevenue: number
}

export interface ForecastFit {
  slope: number
  intercept: number
}

export interface ForecastParams {
  historyDays: number
  xOriginOffset: number
  backtestFitDays: number
  backtestHoldoutDays: number
  minValidDays: number
  orderCountAllFit: ForecastFit | null
  orderCountBacktestFit: ForecastFit | null
  netRevenueAllFit: ForecastFit | null
  netRevenueBacktestFit: ForecastFit | null
}

export interface ForecastModel {
  name: string
  description: string
  params: ForecastParams
}

/** 回测误差：MAPE 为百分数数值（已乘 100，如 12.34 表示 12.34%）；某指标无正样本时为 null。 */
export interface ForecastAccuracy {
  mapeNetRevenue: number | null
  maeNetRevenue: number | null
  mapeOrderCount: number | null
  maeOrderCount: number | null
  sampleDays: number
}

export interface ReportForecast {
  scope: ReportScope
  historyDays: number
  horizonDays: number
  history: ForecastDay[]
  forecast: ForecastDay[]
  model: ForecastModel
  accuracy: ForecastAccuracy | null
  insufficient: boolean
}

export interface ForecastQuery {
  storeId?: number
  days?: number
}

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

function forecastQuery(params: ForecastQuery): string {
  const parts: string[] = []
  if (params.storeId !== undefined && params.storeId !== null) {
    parts.push(`storeId=${params.storeId}`)
  }
  if (params.days !== undefined && params.days !== null) {
    parts.push(`days=${params.days}`)
  }
  return parts.length > 0 ? `?${parts.join('&')}` : ''
}

export const reportApi = {
  /** 汇总 + 时段 + 排行 +（总部 ALL 模式）门店明细；空窗口也返回 200 与全 0。 */
  summary: (params: ReportQuery) =>
    http.get<never, ReportSummary>('/admin/report/summary' + query(params)),
  /** 销量预测：历史窗口固定近 14 天（含今日），预测从明天起连续 days 天；样本不足返回 200 空态。 */
  forecast: (params: ForecastQuery) =>
    http.get<never, ReportForecast>('/admin/report/forecast' + forecastQuery(params))
}