import { describe, expect, it } from 'vitest'
import * as QRCode from 'qrcode'
import { CUSTOMER_H5_BASE, parseTableQrContent, tableQrH5Url } from '@/utils/tableQr'

describe('tableQr', () => {
  it('解析后端返回的小程序路径内容', () => {
    expect(parseTableQrContent('pages/menu?storeId=1&tableId=12&sig=abc_DEF-123')).toEqual({
      storeId: 1,
      tableId: 12,
      sig: 'abc_DEF-123'
    })
  })

  it('内容缺失或非法时返回 null', () => {
    expect(parseTableQrContent('')).toBeNull()
    expect(parseTableQrContent(undefined)).toBeNull()
    expect(parseTableQrContent('pages/menu?storeId=1&tableId=12')).toBeNull()
    expect(parseTableQrContent('pages/menu?storeId=0&tableId=12&sig=x')).toBeNull()
    expect(parseTableQrContent('pages/menu?storeId=abc&tableId=12&sig=x')).toBeNull()
  })

  it('默认拼成 http://localhost:5174 的 H5 扫码链接', () => {
    expect(CUSTOMER_H5_BASE).toBe('http://localhost:5174')
    expect(tableQrH5Url('pages/menu?storeId=1&tableId=12&sig=abc_DEF-123')).toBe(
      'http://localhost:5174/#/pages/index/index?storeId=1&tableId=12&sig=abc_DEF-123'
    )
  })

  it('自定义基址去掉末尾斜杠，内容非法返回 null', () => {
    expect(tableQrH5Url('pages/menu?storeId=2&tableId=3&sig=xyz', 'https://order.example.com///')).toBe(
      'https://order.example.com/#/pages/index/index?storeId=2&tableId=3&sig=xyz'
    )
    expect(tableQrH5Url('bad-content', 'http://localhost:5174')).toBeNull()
  })

  it('二维码库能把扫码链接编码为 PNG data URL', async () => {
    const url = tableQrH5Url('pages/menu?storeId=1&tableId=12&sig=abc_DEF-123')
    const dataUrl = await QRCode.toDataURL(url as string, { width: 240, margin: 2, errorCorrectionLevel: 'M' })
    expect(dataUrl.startsWith('data:image/png;base64,')).toBe(true)
    expect(dataUrl.length).toBeGreaterThan(500)
  })
})