import http from '@/api/http'
import type { PageResult } from '@/api/store'

/** 后台评价列表行，字段与后端 AdminReviewRowVO 一一对应。 */
export interface AdminReviewRow {
  id: number
  orderId: number
  orderNo: string
  tableNo: string
  rating: number
  content: string
  createdAt: string
}

/** 列表筛选：门店（总部必传，店长由令牌决定）+ 评价时间区间（含首尾）+ 评分。 */
export interface ReviewFilter {
  storeId?: number
  dateFrom?: string
  dateTo?: string
  rating?: number
}

export interface ReviewPageQuery extends ReviewFilter {
  pageNum?: number
  pageSize?: number
}

export const REVIEW_PAGE_SIZE = 20

export const reviewApi = {
  page: (params: ReviewPageQuery) =>
    http
      .get<never, PageResult<AdminReviewRow>>('/admin/reviews', { params })
      .then((data) => data as PageResult<AdminReviewRow>)
}
