/**
 * 订单相关常量（前端），与后端一一对应，模板里禁止出现裸数字与散落的中文标签：
 *   - ORDER_STATUS      ↔ com.catering.common.OrderStatus（biz_order.status）
 *   - ORDER_ITEM_STATUS ↔ com.catering.common.OrderItemStatus（order_item.status）
 *   - ORDER_SOURCE      ↔ com.catering.common.OrderSource（biz_order.source）
 * 三套标签是三个独立域，不能互相套用：整单「已出餐」与明细「已出餐」只是文字巧合。
 *
 * 展示文案一律以接口返回的 statusLabel / sourceLabel 为准，本文件的 label 只用于筛选下拉与兜底着色；
 * 后端 schema 注释改了标签，这里必须同步改，否则筛选框与表格会出现两套说法。
 */
export type OrderStatusValue = 0 | 1 | 2 | 3 | 4 | 5
export type OrderItemStatusValue = 0 | 1 | 2 | 3
export type OrderSourceValue = 1 | 2
export type ElTagType = 'success' | 'primary' | 'warning' | 'danger' | 'info'

export interface OrderStatusMeta {
  value: OrderStatusValue
  label: string
  elType: ElTagType
}

export const ORDER_STATUS = {
  PENDING: 0,
  COOKING: 1,
  READY: 2,
  SETTLED: 3,
  CANCELLED: 4,
  REFUNDED: 5
} as const

export const ORDER_STATUS_LIST: OrderStatusMeta[] = [
  { value: ORDER_STATUS.PENDING, label: '待接单', elType: 'warning' },
  { value: ORDER_STATUS.COOKING, label: '制作中', elType: 'primary' },
  { value: ORDER_STATUS.READY, label: '已出餐', elType: 'success' },
  { value: ORDER_STATUS.SETTLED, label: '已结账', elType: 'info' },
  { value: ORDER_STATUS.CANCELLED, label: '已取消', elType: 'danger' },
  { value: ORDER_STATUS.REFUNDED, label: '已退款', elType: 'danger' }
]

export const ORDER_SOURCE = {
  QR: 1,
  COUNTER: 2
} as const

/** 来源选项。I-06~I-07 只产生「扫码」，前台开单属 I-12，选项先按 schema 备齐。 */
export const ORDER_SOURCE_LIST: { value: OrderSourceValue; label: string }[] = [
  { value: ORDER_SOURCE.QR, label: '扫码' },
  { value: ORDER_SOURCE.COUNTER, label: '前台' }
]

export const ORDER_ITEM_STATUS = {
  PENDING: 0,
  COOKING: 1,
  READY: 2,
  REFUNDED: 3
} as const

export const ORDER_ITEM_STATUS_LIST: { value: OrderItemStatusValue; label: string; elType: ElTagType }[] = [
  { value: ORDER_ITEM_STATUS.PENDING, label: '待制作', elType: 'info' },
  { value: ORDER_ITEM_STATUS.COOKING, label: '制作中', elType: 'primary' },
  { value: ORDER_ITEM_STATUS.READY, label: '已出餐', elType: 'success' },
  { value: ORDER_ITEM_STATUS.REFUNDED, label: '已退', elType: 'danger' }
]

const STATUS_BY_VALUE = new Map<number, OrderStatusMeta>(
  ORDER_STATUS_LIST.map((meta) => [meta.value, meta])
)
const ITEM_STATUS_BY_VALUE = new Map<number, { value: number; label: string; elType: ElTagType }>(
  ORDER_ITEM_STATUS_LIST.map((meta) => [meta.value, meta])
)

/** 取订单状态元信息；未知值给灰色「未知」，不猜业务含义。 */
export function orderStatusMeta(value: number | null | undefined): OrderStatusMeta {
  const meta = value === null || value === undefined ? undefined : STATUS_BY_VALUE.get(value)
  return meta ?? { value: ORDER_STATUS.PENDING, label: '未知', elType: 'info' }
}

/**
 * 终态：已结账 / 已取消 / 已退款。终态订单不得留在看板主区
 * （I-10 的增量合并与 ORDER_STATUS 推送共用这一处判断，模板与页面里不出现裸数字）。
 */
export function isTerminalStatus(value: number | null | undefined): boolean {
  return value === ORDER_STATUS.SETTLED || value === ORDER_STATUS.CANCELLED || value === ORDER_STATUS.REFUNDED
}

/** 明细状态着色；文案仍优先用接口给的 statusLabel。 */
export function orderItemStatusType(value: number | null | undefined): ElTagType {
  const meta = value === null || value === undefined ? undefined : ITEM_STATUS_BY_VALUE.get(value)
  return meta?.elType ?? 'info'
}
