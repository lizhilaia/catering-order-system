/**
 * 顾客端请求封装。
 *
 * 三件事必须在一起，所以都放在这里：带访客令牌、401 自动重换一次、失败后清上下文。
 * 之所以是 401 才重换而不是提前计时刷新：令牌有效期 30 分钟，顾客看菜单通常不会跨这么久；
 * 真过期时服务端回 401，用本地的扫码参数换一次即可，重放原请求对页面完全透明。
 *
 * 重换失败不跳登录页、不弹账号框——顾客根本没有账号。提示「二维码已失效，请重新扫码」并清空上下文，
 * 让页面回到扫码入口。
 */

const BASE_URL = ''

/** 会话级令牌键。H5 用 sessionStorage（关标签页即失效），小程序用 uni storage。 */
const TOKEN_KEY = 'guest_token'
const SCAN_KEY = 'guest_scan'
const TABLE_KEY = 'guest_table'

export interface ScanParams {
  storeId: number
  tableId: number
  sig: string
}

export interface TableContext {
  storeId: number
  storeName: string
  tableId: number
  tableNo: string
  tableStatus: number
  expiresAt: number
}

interface ApiResult<T> {
  code: number
  message: string
  data: T
  timestamp: number
}

/** H5 走 sessionStorage，其余端走 uni storage。令牌不得落 localStorage——关掉标签页就该没了。 */
const storage = {
  get(key: string): string | null {
    try {
      // #ifdef H5
      return window.sessionStorage.getItem(key)
      // #endif
      // #ifndef H5
      return uni.getStorageSync(key) || null
      // #endif
    } catch {
      return null
    }
  },
  set(key: string, value: string) {
    // #ifdef H5
    window.sessionStorage.setItem(key, value)
    // #endif
    // #ifndef H5
    uni.setStorageSync(key, value)
    // #endif
  },
  remove(key: string) {
    // #ifdef H5
    window.sessionStorage.removeItem(key)
    // #endif
    // #ifndef H5
    uni.removeStorageSync(key)
    // #endif
  }
}

export function getToken(): string | null {
  return storage.get(TOKEN_KEY)
}

export function getScanParams(): ScanParams | null {
  const raw = storage.get(SCAN_KEY)
  if (!raw) return null
  try {
    return JSON.parse(raw) as ScanParams
  } catch {
    return null
  }
}

export function getTableContext(): TableContext | null {
  const raw = storage.get(TABLE_KEY)
  if (!raw) return null
  try {
    return JSON.parse(raw) as TableContext
  } catch {
    return null
  }
}

/** 清空顾客端会话：令牌、桌台上下文。扫码参数保留用于重换，30 分钟后失效属正常。 */
export function clearSession() {
  storage.remove(TOKEN_KEY)
  storage.remove(TABLE_KEY)
}

export function clearAll() {
  clearSession()
  storage.remove(SCAN_KEY)
}

/**
 * 用扫码参数换访客令牌。成功后写入令牌与桌台上下文，并留存扫码参数供 401 重换。
 * 失败直接抛出服务端 message（4001/4002 都是可直接展示的句子）。
 */
export async function exchangeToken(params: ScanParams): Promise<TableContext> {
  const result = await rawRequest<{
    token: string
    expiresAt: number
    storeId: number
    storeName: string
    tableId: number
    tableNo: string
    tableStatus: number
  }>('/api/customer/guest-token', 'POST', params, false)

  storage.set(TOKEN_KEY, result.token)
  storage.set(SCAN_KEY, JSON.stringify(params))
  const context: TableContext = {
    storeId: result.storeId,
    storeName: result.storeName,
    tableId: result.tableId,
    tableNo: result.tableNo,
    tableStatus: result.tableStatus,
    expiresAt: result.expiresAt
  }
  storage.set(TABLE_KEY, JSON.stringify(context))
  return context
}

/** 底层请求：不处理 401 重换，供 exchangeToken 自身与上层 request 复用。 */
function rawRequest<T>(
  path: string,
  method: 'GET' | 'POST',
  payload: unknown,
  withToken = true
): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const header: Record<string, string> = { 'Content-Type': 'application/json' }
    if (withToken) {
      const token = getToken()
      if (token) header.Authorization = `Bearer ${token}`
    }
    uni.request({
      url: BASE_URL + path,
      method,
      header,
      data: payload as Record<string, unknown>,
      success: (res) => {
        const status = res.statusCode
        const body = res.data as ApiResult<T>
        if (status === 200 && body && body.code === 0) {
          resolve(body.data)
          return
        }
        reject(Object.assign(new Error((body && body.message) || '请求失败'), {
          status,
          code: body ? body.code : -1
        }))
      },
      fail: (err) => reject(Object.assign(new Error(err.errMsg || '网络异常'), { status: -1, code: -1 }))
    })
  })
}

/**
 * 业务请求入口。401 时用留存扫码参数重换一次令牌并重放原请求；重换失败清会话并抛出可展示提示。
 * 只重放一次：重换后仍 401 说明不是令牌过期（例如桌台已被停用），继续重试只会死循环。
 */
export async function request<T>(
  path: string,
  method: 'GET' | 'POST' = 'GET',
  payload?: unknown
): Promise<T> {
  try {
    return await rawRequest<T>(path, method, payload)
  } catch (e) {
    const error = e as { status?: number; message?: string }
    if (error.status !== 401) {
      throw e
    }
    const scan = getScanParams()
    if (!scan) {
      clearSession()
      throw new Error('二维码已失效，请重新扫码')
    }
    try {
      await exchangeToken(scan)
    } catch {
      clearAll()
      throw new Error('二维码已失效，请重新扫码')
    }
    try {
      return await rawRequest<T>(path, method, payload)
    } catch (retryError) {
      const retry = retryError as { status?: number }
      if (retry.status === 401) {
        clearAll()
        throw new Error('二维码已失效，请重新扫码')
      }
      throw retryError
    }
  }
}

/** 图片相对 URL 拼 baseURL。/uploads/** 公开可读，<image> 不带令牌也能取。 */
export function imageUrl(relative: string): string {
  if (!relative) return ''
  if (relative.startsWith('http://') || relative.startsWith('https://')) return relative
  return BASE_URL + relative
}