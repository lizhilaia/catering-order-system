/**
 * 支付常量（I-12），与后端 PaymentMethod / PaymentStatus 一一对应。
 * 模板里不出现裸数字：支付方式与状态一律引用本文件。
 */

export const PAY_METHOD = {
  WECHAT: 1,
  ALIPAY: 2,
  CASH: 3,
  CARD: 4,
  /** 会员储值（I-24）：扣减会员余额，即时到账，仅整单 */
  MEMBER_BALANCE: 5
} as const

export const PAY_STATUS = {
  PENDING: 0,
  PAID: 1,
  CLOSED: 2
} as const

export const PAY_METHODS: { value: number; label: string; hint: string }[] = [
  { value: PAY_METHOD.WECHAT, label: '微信', hint: '模拟支付单 + 轮询' },
  { value: PAY_METHOD.ALIPAY, label: '支付宝', hint: '模拟支付单 + 轮询' },
  { value: PAY_METHOD.CASH, label: '现金', hint: '即时完成' },
  { value: PAY_METHOD.CARD, label: '银行卡', hint: '即时完成' },
  { value: PAY_METHOD.MEMBER_BALANCE, label: '会员储值', hint: '扣减会员余额，即时完成（仅整单）' }
]

export function payMethodLabel(value: number | null | undefined): string {
  return PAY_METHODS.find((method) => method.value === value)?.label ?? '未知'
}

/** 模拟支付单标识前缀，与后端 PosOrderService.MOCK_PREFIX 一致；不含任何真实支付链接。 */
export const MOCK_PAY_PREFIX = 'MOCKPAY:'

/** 前端轮询间隔与总超时（任务书要求写成常量）。 */
export const POS_PAY_POLL_MS = 1500
export const POS_PAY_TIMEOUT_MS = 120_000