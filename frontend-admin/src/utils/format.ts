/**
 * 展示层格式化工具（前端共用）。
 *
 * 只做「把服务端给的值变成可读文本」，不做任何业务计算：
 * 金额、状态、优惠一律由后端算好，前端格式化即可。
 */

/** 把未知异常转成可读文本；store 与组件共用，避免各写一份。 */
export function messageOf(error: unknown): string {
  return error instanceof Error ? error.message : String(error)
}

/** 金额统一两位小数；null / undefined / NaN 归零（不做四舍五入的业务决策）。 */
export function money(value: number | null | undefined): string {
  return (Number(value) || 0).toFixed(2)
}