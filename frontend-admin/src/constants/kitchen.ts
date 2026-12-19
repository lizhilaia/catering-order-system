/**
 * 后厨制作单打印常量。数值与后端 KdsTicketService 的可观测三态一致。
 */

/** 调用 window.print() 后等待 beforeprint 的观测窗口；超时判定为疑似被拦截。 */
export const KITCHEN_PRINT_PROBE_MS = 1000

/** 从看板进入制作单页时自动打印的查询参数值。 */
export const KITCHEN_AUTO_QUERY = '1'

/**
 * 打印结果三态：PRINTED = beforeprint 已触发（已调起打印，不是出纸凭证）；
 * BLOCKED = 观测窗口内未见 beforeprint（疑似被浏览器拦截）；
 * ERROR = JS 异常。用户取消与缺纸/离线均不可检测。
 */
export const KITCHEN_PRINT_RESULT = {
  PRINTED: 'PRINTED',
  BLOCKED: 'BLOCKED',
  ERROR: 'ERROR'
} as const

export type KitchenPrintResult = (typeof KITCHEN_PRINT_RESULT)[keyof typeof KITCHEN_PRINT_RESULT]
