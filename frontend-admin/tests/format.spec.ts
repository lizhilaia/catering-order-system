import { describe, expect, it } from 'vitest'
import { messageOf, money } from '@/utils/format'

describe('format', () => {
  it('money 统一两位小数', () => {
    expect(money(12.3)).toBe('12.30')
    expect(money(0)).toBe('0.00')
    expect(money(81)).toBe('81.00')
    expect(money(0.005)).toBe('0.01')
  })

  it('money 空值与非法值归零', () => {
    expect(money(null)).toBe('0.00')
    expect(money(undefined)).toBe('0.00')
    expect(money(Number.NaN)).toBe('0.00')
  })

  it('messageOf 取 Error.message，非 Error 取字符串', () => {
    expect(messageOf(new Error('库存不足'))).toBe('库存不足')
    expect(messageOf('raw')).toBe('raw')
    expect(messageOf(404)).toBe('404')
  })
})