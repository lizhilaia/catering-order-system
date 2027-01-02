import { describe, expect, it } from 'vitest'
import { canReprintReceipt } from '@/constants/receipt'

/**
 * 订单管理「补打小票」可见性契约（I-25）。
 * 纯函数入参：{ isHq, canSettle } + 行状态；不依赖 pinia store。
 */
const manager = { isHq: false, canSettle: true }
const cashier = { isHq: false, canSettle: true }
const hq = { isHq: true, canSettle: true }
const noSettle = { isHq: false, canSettle: false }

describe('constants/receipt canReprintReceipt', () => {
  it('已结账(status=3) + 非总部 + 有 order:settle（店长/收银员）→ 显示', () => {
    expect(canReprintReceipt(manager, 3)).toBe(true)
    expect(canReprintReceipt(cashier, 3)).toBe(true)
  })

  it('非 3 状态（待接单/制作中/已出餐/已取消/已退款/空）→ 不显示', () => {
    for (const status of [0, 1, 2, 4, 5, null, undefined]) {
      expect(canReprintReceipt(manager, status)).toBe(false)
    }
  })

  it('总部用户（isHq=true）即使带结算权限也不显示', () => {
    expect(canReprintReceipt(hq, 3)).toBe(false)
  })

  it('没有 order:settle 权限不显示', () => {
    expect(canReprintReceipt(noSettle, 3)).toBe(false)
  })
})