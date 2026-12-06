/**
 * 顾客端订单状态常量，与后端 com.catering.common.OrderStatus 一一对应。
 * 页面展示一律用接口给的 statusLabel，本文件只承担两件事：
 * 终态判定（决定轮询何时停）与时间轴节点该不该点亮，模板里不出现裸数字。
 */
export const ORDER_STATUS = {
  PENDING: 0,
  COOKING: 1,
  READY: 2,
  SETTLED: 3,
  CANCELLED: 4,
  REFUNDED: 5
} as const

export type OrderStatusValue = (typeof ORDER_STATUS)[keyof typeof ORDER_STATUS]

/** 终态：结账、取消、退款之后状态不会再变，轮询到此为止。中间态一律继续轮询。 */
export const TERMINAL_STATUSES: number[] = [
  ORDER_STATUS.SETTLED,
  ORDER_STATUS.CANCELLED,
  ORDER_STATUS.REFUNDED
]

export function isTerminalStatus(status: number | null | undefined): boolean {
  return status !== null && status !== undefined && TERMINAL_STATUSES.includes(status)
}

/**
 * 状态码 → 标签，与后端 OrderStatus 逐字一致。
 * 只有「下单成功页」需要它：I-06 冻结的 CustomerOrderVO 只回 status 数字、不回 statusLabel，
 * 而进度页一律用接口给的 statusLabel，两处都不在模板里写死中文。
 */
const LABELS: Record<number, string> = {
  [ORDER_STATUS.PENDING]: '待接单',
  [ORDER_STATUS.COOKING]: '制作中',
  [ORDER_STATUS.READY]: '已出餐',
  [ORDER_STATUS.SETTLED]: '已结账',
  [ORDER_STATUS.CANCELLED]: '已取消',
  [ORDER_STATUS.REFUNDED]: '已退款'
}

/** 未知值给「未知」，不把脏数据说成某个具体状态。 */
export function orderStatusLabel(status: number | null | undefined): string {
  return status === null || status === undefined ? '未知' : LABELS[status] ?? '未知'
}

/** 标签着色用的 class 后缀，样式表里对应 6 种配色。 */
export function statusTone(status: number | null | undefined): string {
  switch (status) {
    case ORDER_STATUS.PENDING:
      return 'pending'
    case ORDER_STATUS.COOKING:
      return 'cooking'
    case ORDER_STATUS.READY:
      return 'ready'
    case ORDER_STATUS.SETTLED:
      return 'settled'
    case ORDER_STATUS.CANCELLED:
      return 'cancelled'
    case ORDER_STATUS.REFUNDED:
      return 'refunded'
    default:
      return 'unknown'
  }
}
