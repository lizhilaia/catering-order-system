/**
 * 小票打印常量（I-13）。数值不散落在模板里。
 */
import { ORDER_STATUS } from '@/constants/orderStatus'

/** 调用 window.print() 后等待 beforeprint 的观测窗口；超时判定为「疑似被拦截」。 */
export const RECEIPT_PRINT_PROBE_MS = 1000

/** 结账成功后进入小票页并自动打印的查询参数值。 */
export const RECEIPT_AUTO_QUERY = '1'

/**
 * 打印结果三态（与后端 PosReceiptService 一致）：
 * PRINTED = beforeprint 已触发（已调起打印，不是出纸凭证）；
 * BLOCKED = 观测窗口内未见 beforeprint（疑似被浏览器拦截）；
 * ERROR = JS 异常。用户取消与硬件失败均不可检测。
 */
export const RECEIPT_PRINT_RESULT = {
  PRINTED: 'PRINTED',
  BLOCKED: 'BLOCKED',
  ERROR: 'ERROR'
} as const

export type ReceiptPrintResult = (typeof RECEIPT_PRINT_RESULT)[keyof typeof RECEIPT_PRINT_RESULT]
/** 「补打小票」入口的判权输入（I-25）：故意不依赖 pinia，便于单测与复用。 */
export interface ReceiptReprintUser {
  isHq: boolean
  canSettle: boolean
}

/**
 * 订单管理「补打小票」按钮可见性（I-25）：订单已结账(status=3) + 非总部 + 具备 order:settle。
 * 总部用户即使令牌带结算权限也显式排除；补打只是跳转只读小票页，不改订单状态。
 */
export function canReprintReceipt(
  user: ReceiptReprintUser,
  rowStatus: number | null | undefined
): boolean {
  return !user.isHq && user.canSettle && rowStatus === ORDER_STATUS.SETTLED
}