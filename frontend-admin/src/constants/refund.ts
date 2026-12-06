/**
 * 退款常量（I-14）。模板里不出现裸数字：退款类型与审核状态一律引用本文件。
 */

export const REFUND_TYPE = {
  WHOLE: 1,
  ITEM: 2
} as const

export const REFUND_AUDIT_STATUS = {
  PENDING: 0,
  APPROVED: 1,
  REJECTED: 2
} as const

export const REFUND_TYPE_OPTIONS: { value: number; label: string }[] = [
  { value: REFUND_TYPE.WHOLE, label: '整单退款' },
  { value: REFUND_TYPE.ITEM, label: '单品退款' }
]

export function refundTypeLabel(value: number | null | undefined): string {
  return REFUND_TYPE_OPTIONS.find((item) => item.value === value)?.label ?? '未知'
}

/** 审核状态的中文名与 Element Plus 标签色；状态名仍以后端返回为准，这里只用于着色。 */
export function auditStatusMeta(value: number | null | undefined): {
  label: string
  elType: 'warning' | 'success' | 'danger' | 'info'
} {
  if (value === REFUND_AUDIT_STATUS.PENDING) {
    return { label: '待审核', elType: 'warning' }
  }
  if (value === REFUND_AUDIT_STATUS.APPROVED) {
    return { label: '已通过', elType: 'success' }
  }
  if (value === REFUND_AUDIT_STATUS.REJECTED) {
    return { label: '已驳回', elType: 'danger' }
  }
  return { label: '未知', elType: 'info' }
}

/** 阈值提示文案（与后端 RefundPolicy 保持一致），仅用于提示，判定一律在服务端。 */
export const REFUND_DIRECT_AMOUNT_LIMIT = 50
export const REFUND_DIRECT_RATIO_LIMIT = 0.3