/**
 * 桌台二维码内容解析与 H5 链接拼装。
 *
 * 后端 `TableVO.qrCode` / `GET /api/admin/tables/{id}/qr-code` 返回的是小程序页面路径
 * `pages/menu?storeId=1&tableId=1&sig=xxx`，其中 `sig = Base64Url(HMAC-SHA256("storeId|tableId", QR_SIGN_SECRET))`，
 * **不含时间戳、不过期**，同一桌台永远得到同一内容，所以二维码本身永久有效。
 *
 * 手机相机扫的是网址，不是页面路径，因此管理端展示前把它拼成顾客端 H5 完整地址：
 * `${base}/#/pages/index/index?storeId=..&tableId=..&sig=..`
 * （H5 是 hash 路由，`pages/index/index` 的 `onLoad` 识别 storeId/tableId/sig 后自动换取访客令牌并进入点餐页）。
 *
 * 基址由 `VITE_CUSTOMER_H5_BASE` 覆盖，默认 `http://localhost:5174`（本地开发时顾客端 H5 地址）。
 */
export const CUSTOMER_H5_BASE = (import.meta.env.VITE_CUSTOMER_H5_BASE || 'http://localhost:5174').replace(/\/+$/, '')

export interface TableQrParams {
  storeId: number
  tableId: number
  sig: string
}

/** 从后端返回的二维码内容里取出 storeId / tableId / sig；格式不合法返回 null。 */
export function parseTableQrContent(content: string | null | undefined): TableQrParams | null {
  if (!content) {
    return null
  }
  const questionIndex = content.indexOf('?')
  const query = questionIndex >= 0 ? content.slice(questionIndex + 1) : content
  const params = new URLSearchParams(query)
  const storeId = Number(params.get('storeId'))
  const tableId = Number(params.get('tableId'))
  const sig = params.get('sig') || ''
  if (!Number.isInteger(storeId) || storeId <= 0 || !Number.isInteger(tableId) || tableId <= 0 || !sig) {
    return null
  }
  return { storeId, tableId, sig }
}

/** 拼装成扫码可打开的 H5 完整链接；入参非法时返回 null。 */
export function tableQrH5Url(content: string | null | undefined, base: string = CUSTOMER_H5_BASE): string | null {
  const params = parseTableQrContent(content)
  if (!params) {
    return null
  }
  const normalizedBase = base.replace(/\/+$/, '')
  return `${normalizedBase}/#/pages/index/index?storeId=${params.storeId}&tableId=${params.tableId}&sig=${encodeURIComponent(params.sig)}`
}