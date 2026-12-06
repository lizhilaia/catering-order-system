import axios, { type AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus/es/components/message/index'

/** 统一响应结构，与后端 Result 一致。 */
export interface ApiResult<T = unknown> {
  code: number
  message: string
  data: T
  timestamp: number
}

export interface AuthUser {
  id: number
  username: string
  realName: string
  roleCode: string
  roleName: string
  storeId: number
  storeName: string
  permissions: string[]
  /** 当前令牌到期的服务端毫秒时间戳 */
  expiresAt: number
}

export interface LoginPayload {
  token: string
  expiresIn: number
  expiresAt: number
  user: AuthUser
}

const TOKEN_KEY = 'catering.admin.token'

export const tokenStorage = {
  get: () => localStorage.getItem(TOKEN_KEY) ?? '',
  set: (token: string) => localStorage.setItem(TOKEN_KEY, token),
  clear: () => localStorage.removeItem(TOKEN_KEY)
}

/** 登录失效时由路由层注册跳转，避免 store 直接依赖 router 造成循环引用。 */
type UnauthorizedHandler = () => void
let onUnauthorized: UnauthorizedHandler = () => {}

export function setUnauthorizedHandler(handler: UnauthorizedHandler) {
  onUnauthorized = handler
}

export class ApiError extends Error {
  constructor(
    public code: number,
    message: string,
    public status?: number
  ) {
    super(message)
    this.name = 'ApiError'
  }
}

const http = axios.create({
  baseURL: '/api',
  timeout: 15000
})

http.interceptors.request.use((config: InternalAxiosRequestConfig) => {
  const token = tokenStorage.get()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

/**
 * 错误体可能是 Blob（导出请求整条走 responseType: 'blob'）。
 * 不还原成 JSON 就取不到 code/message，403 与 4001 在页面上会退化成一句「请求失败」。
 */
async function normalizeErrorBody(
  data: ApiResult | Blob | undefined
): Promise<ApiResult | undefined> {
  if (!(data instanceof Blob)) {
    return data
  }
  try {
    return JSON.parse(await data.text()) as ApiResult
  } catch {
    return undefined
  }
}

/**
 * 成功时拆掉 Result 外壳只留 data；
 * 失败按 HTTP 状态分流：401 清令牌并跳登录，403 提示无权限，其余读 body 的 code 与 message。
 */
http.interceptors.response.use(
  (response) => {
    // 文件流没有 Result 外壳：原样返回 AxiosResponse，调用方才能读到 Content-Disposition
    if (response.config.responseType === 'blob') {
      return response as never
    }
    const body = response.data as ApiResult
    if (body && typeof body.code === 'number' && body.code !== 0) {
      const message = body.message || '请求失败'
      ElMessage.error(message)
      return Promise.reject(new ApiError(body.code, message, response.status))
    }
    return body?.data as never
  },
  async (error: AxiosError<ApiResult | Blob>) => {
    const status = error.response?.status
    const body = await normalizeErrorBody(error.response?.data)

    if (status === 401) {
      tokenStorage.clear()
      ElMessage.warning(body?.message || '登录已过期，请重新登录')
      onUnauthorized()
      return Promise.reject(new ApiError(401, body?.message ?? '未登录', status))
    }

    if (status === 403) {
      const message = body?.message || '无权限执行该操作'
      ElMessage.error(message)
      return Promise.reject(new ApiError(403, message, status))
    }

    const message = body?.message || (status ? `请求失败（HTTP ${status}）` : '网络异常，请稍后重试')
    ElMessage.error(message)
    return Promise.reject(new ApiError(body?.code ?? status ?? -1, message, status))
  }
)

/** 认证为四端共用公共入口，路径不带端前缀（与任务书 6.2 一致）。 */
export const authApi = {
  login: (username: string, password: string) =>
    http.post<never, LoginPayload>('/auth/login', { username, password }),
  me: () => http.get<never, AuthUser>('/auth/me'),
  logout: () => http.post<never, void>('/auth/logout')
}

export default http