/**
 * 交班常量（I-14）。状态名以后端返回为准，这里只提供本地判断用的值。
 */
export const SHIFT_STATUS = {
  OPEN: 0,
  CLOSED: 1
} as const

export function shiftStatusLabel(value: number | null | undefined): string {
  if (value === SHIFT_STATUS.OPEN) {
    return '进行中'
  }
  if (value === SHIFT_STATUS.CLOSED) {
    return '已交班'
  }
  return '未知'
}