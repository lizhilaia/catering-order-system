import http from '@/api/http'
import type { AxiosResponse } from 'axios'
import type { PageResult } from '@/api/store'
import type { OrderSourceValue, OrderStatusValue } from '@/constants/orderStatus'

/** 列表行，字段与页面数据列一一对应；id 仅用于打开详情抽屉。 */
export interface AdminOrderRow {
  id: number
  orderNo: string
  tableNo: string
  source: OrderSourceValue
  sourceLabel: string
  status: OrderStatusValue
  statusLabel: string
  totalAmount: number
  payAmount: number
  createdAt: string
}

/** 明细快照。无规格菜品的 skuName 是空串，渲染成「无规格」。 */
export interface AdminOrderItem {
  dishName: string
  skuName: string
  price: number
  quantity: number
  amount: number
  remark: string
  status: number
  statusLabel: string
}

export interface AdminOrderDetail {
  id: number
  orderNo: string
  storeId: number
  tableNo: string
  guestCount: number
  source: OrderSourceValue
  sourceLabel: string
  status: OrderStatusValue
  statusLabel: string
  totalAmount: number
  discountAmount: number
  payAmount: number
  remark: string
  createdAt: string
  acceptedAt: string | null
  readyAt: string | null
  settledAt: string | null
  items: AdminOrderItem[]
}

/** 列表与导出共用同一份筛选条件；日期是 yyyy-MM-dd，服务端按下单时间含首尾两天。 */
export interface OrderFilter {
  storeId?: number
  dateFrom?: string
  dateTo?: string
  status?: number
}

export interface OrderPageQuery extends OrderFilter {
  pageNum?: number
  pageSize?: number
}

export const ORDER_PAGE_SIZE = 20

/** 后端只给 ISO 串，展示统一成「年-月-日 时:分:秒」；空值给破折号而不是猜一个时间。 */
export function formatOrderTime(value: string | null | undefined): string {
  if (!value) return '—'
  return value.replace('T', ' ').slice(0, 19)
}

export function formatMoney(value: number | string | null | undefined): string {
  return Number(value ?? 0).toFixed(2)
}

/** 从 Content-Disposition 取文件名，取不到就用兜底名。 */
function filenameOf(headers: Record<string, unknown>, fallback: string): string {
  const raw = String(headers['content-disposition'] ?? headers['Content-Disposition'] ?? '')
  const matched = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(raw)
  return matched ? decodeURIComponent(matched[1]) : fallback
}

export const orderApi = {
  page: (params: OrderPageQuery) =>
    http
      .get<never, PageResult<AdminOrderRow>>('/admin/orders', { params })
      .then((data) => data as PageResult<AdminOrderRow>),

  detail: (orderId: number) =>
    http
      .get<never, AdminOrderDetail>(`/admin/orders/${orderId}`)
      .then((data) => data as AdminOrderDetail),

  /**
   * 导出必须带 Authorization：匿名直链会 401，而且等于把订单数据挂在一个谁都能点的 URL 上。
   * 所以走 axios 实例拿 Blob，再用 createObjectURL 触发下载，文件名由服务端决定。
   * 返回落盘文件名，供页面提示。
   */
  exportCsv: async (params: OrderFilter): Promise<string> => {
    const response = (await http.get<never, AxiosResponse<Blob>>('/admin/orders/export', {
      params,
      responseType: 'blob'
    })) as unknown as AxiosResponse<Blob>

    const url = URL.createObjectURL(response.data)
    const filename = filenameOf(response.headers as Record<string, unknown>, 'orders.csv')
    const link = document.createElement('a')
    link.href = url
    link.download = filename
    document.body.appendChild(link)
    link.click()
    link.remove()
    // 立即 revoke 在部分浏览器会截断下载，交给一次宏任务后再释放
    setTimeout(() => URL.revokeObjectURL(url), 0)
    return filename
  }
}
