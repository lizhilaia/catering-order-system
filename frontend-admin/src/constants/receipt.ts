/**
 * 小票打印常量（I-13）。数值不散落在模板里。
 */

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