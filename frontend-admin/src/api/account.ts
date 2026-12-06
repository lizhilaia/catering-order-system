import http from '@/api/http'
import type { PageResult } from '@/api/store'

/**
 * 员工账号接口（M-02）。四个接口都不在响应里出现 password。
 *
 * 门店口径：总部必须传 storeId（0 表示总部账号），店长不传、由后端取令牌门店。
 */

/** 与后端 AccountVO 一一对应。roleName / storeName / statusLabel 由服务端给出，前端不推断。 */
export interface AccountVO {
  id: number
  username: string
  realName: string
  phone: string
  roleCode: string
  roleName: string
  storeId: number
  storeName: string
  status: number
  statusLabel: string
  createdAt: string
  updatedAt: string
}

export interface AccountQuery {
  storeId?: number
  keyword?: string
  roleCode?: string
  status?: number
  pageNum?: number
  pageSize?: number
}

export interface AccountCreatePayload {
  username: string
  password: string
  realName: string
  phone?: string
  roleCode: string
}

export interface AccountUpdatePayload {
  realName: string
  phone?: string
  roleCode: string
  status: number
}

export const ACCOUNT_PAGE_SIZE = 20

/** 用户名与密码规则：前端即时反馈用，服务端仍独立校验并以服务端为准。 */
export const ACCOUNT_RULES = {
  usernamePattern: /^[A-Za-z0-9_]{4,32}$/,
  passwordPattern: /^(?=.*[A-Za-z])(?=.*\d).{8,32}$/
} as const

export const accountApi = {
  page: (query: AccountQuery) =>
    http
      .get<never, PageResult<AccountVO>>('/admin/accounts', { params: query })
      .then((data) => data as PageResult<AccountVO>),
  create: (storeId: number | undefined, payload: AccountCreatePayload) =>
    http
      // storeId=0 是「总部账号」这个合法筛选值，不能用 truthy 判断（0 会被当成没传，后端回 4001）
      .post<never, AccountVO>('/admin/accounts', payload, storeId !== undefined ? { params: { storeId } } : undefined)
      .then((data) => data as AccountVO),
  update: (id: number, payload: AccountUpdatePayload) =>
    http.put<never, AccountVO>(`/admin/accounts/${id}`, payload).then((data) => data as AccountVO),
  resetPassword: (id: number, newPassword: string) =>
    http.post<never, void>(`/admin/accounts/${id}/reset-password`, { newPassword })
}

/** 时间戳展示：后端给 ISO，空值显示「—」。 */
export function formatAccountTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(
    date.getMinutes()
  )}:${pad(date.getSeconds())}`
}