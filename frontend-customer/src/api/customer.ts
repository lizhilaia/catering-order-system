import { request } from './request'

export interface CustomerCategory {
  id: number
  categoryName: string
}

/** 规格带 id：I-06 下单必须引用 skuId，price 已叠加菜品基础价。 */
export interface CustomerSku {
  id: number
  specName: string
  price: number
  soldOut: boolean
}

export interface CustomerDish {
  id: number
  dishName: string
  imageUrl: string
  description: string
  unit: string
  minPrice: number
  priceFrom: boolean
  categoryId: number
  categoryName: string
  soldOut: boolean
  skus: CustomerSku[] | null
}

/** 一行下单明细。刻意不带价格字段：金额一律由服务端按库内价重算。 */
export interface OrderLineRequest {
  dishId: number
  skuId?: number
  quantity: number
  remark?: string
}

export interface OrderCreateRequest {
  /** 幂等键：每次结算生成一次，失败重试复用同一个值。 */
  idempotentKey: string
  items: OrderLineRequest[]
  remark?: string
}

/** 下单响应，与后端 CustomerOrderVO 逐字段一致。 */
export interface CustomerOrder {
  orderNo: string
  status: number
  totalAmount: number
  payAmount: number
  createdAt: string
}

/** 分类列表。结果在服务端缓存 catering:customer:cat:{storeId}，后台改分类后即刻失效。 */
export function fetchCategories(): Promise<CustomerCategory[]> {
  return request<CustomerCategory[]>('/api/customer/dish-categories')
}

/** 整店菜单，不分页；categoryId 为 0 或省略表示全部。 */
export function fetchDishes(categoryId = 0): Promise<CustomerDish[]> {
  return request<CustomerDish[]>(`/api/customer/dish/list?categoryId=${categoryId}`)
}

/** 菜品详情，含规格（带 skuId）。不缓存，越店/下架返回 4001「菜品不存在」。 */
export function fetchDish(dishId: number): Promise<CustomerDish> {
  return request<CustomerDish>(`/api/customer/dish/${dishId}`)
}

/**
 * 提交订单。401 由 request.ts 自动重换令牌并重放；4001/4002/4003 的 message 可直接展示。
 * 幂等键由调用方生成并持有，重试必须传同一个值，否则会变成两张单。
 */
export function createOrder(payload: OrderCreateRequest): Promise<CustomerOrder> {
  return request<CustomerOrder>('/api/customer/order', 'POST', payload)
}

/** 一行明细快照。字段名与后端 OrderItemVO 一致，金额不前端重算。 */
export interface CustomerOrderItem {
  dishName: string
  skuName: string
  price: number
  quantity: number
  amount: number
  remark: string
  status: number
  statusLabel: string
}

/**
 * 订单进度（I-07）。三个流转时间为 null 表示尚未到达，前端灰显而不是猜一个时间；
 * 已取消 / 已退款库里没有时间列，只能靠 status + statusLabel 表达终态。
 * 响应体不含 id / storeId / tableId / idempotentKey，前端也拿不到别人的单。
 */
export interface CustomerOrderDetail {
  orderNo: string
  tableNo: string
  status: number
  statusLabel: string
  totalAmount: number
  payAmount: number
  remark: string
  createdAt: string
  acceptedAt: string | null
  readyAt: string | null
  settledAt: string | null
  items: CustomerOrderItem[]
}

/**
 * 按订单号查本桌订单。订单号 + 令牌门店 + 令牌桌台三重校验，
 * 不一致与不存在都是 4001「订单不存在」；401 仍由 request.ts 自动重换令牌后重放。
 */
export function fetchOrder(orderNo: string): Promise<CustomerOrderDetail> {
  return request<CustomerOrderDetail>(`/api/customer/order/${encodeURIComponent(orderNo)}`)
}
/** 订单评价状态：未评价时 reviewed=false，其余字段为 null。 */
export interface CustomerReviewStatus {
  reviewed: boolean
  rating: number | null
  content: string | null
  createdAt: string | null
}

/** 提交评价入参：评分 1-5 星必填，内容选填最多 500 字。 */
export interface CustomerReviewPayload {
  rating: number
  content?: string
}

/** 评价结果，与后端 CustomerReviewVO 一致。 */
export interface CustomerReview {
  orderNo: string
  rating: number
  content: string
  createdAt: string
}

/** 查询本单评价状态：订单号 + 令牌门店 + 令牌桌台三重校验。 */
export function fetchReviewStatus(orderNo: string): Promise<CustomerReviewStatus> {
  return request<CustomerReviewStatus>(`/api/customer/order/${encodeURIComponent(orderNo)}/review`)
}

/** 提交评价：仅已结账订单可评；一单一条，重复评价返回 4001 可展示文案。 */
export function submitReview(orderNo: string, payload: CustomerReviewPayload): Promise<CustomerReview> {
  return request<CustomerReview>(`/api/customer/order/${encodeURIComponent(orderNo)}/review`, 'POST', payload)
}