import http, { type ApiResult } from '@/api/http'

/** 与后端 PageResult 一致：pageNum、pageSize、total、list。 */
export interface PageResult<T> {
  list: T[]
  total: number
  pageNum: number
  pageSize: number
}

export interface StoreVO {
  id: number
  storeCode: string
  storeName: string
  address: string
  phone: string
  businessStatus: number
}

export interface StoreSavePayload {
  storeCode: string
  storeName: string
  address: string
  phone: string
}

export interface TableVO {
  id: number
  storeId: number
  tableNo: string
  area: string
  status: number
  statusLabel: string
  statusColor: string
  seats: number
  qrCode: string
}

export interface TableSavePayload {
  tableNo: string
  area: string
  seats: number
}

const unwrap = <T>(body: ApiResult<T>) => body.data

export const storeApi = {
  page: (pageNum = 1, pageSize = 20) =>
    http
      .get<never, PageResult<StoreVO>>('/admin/stores', { params: { pageNum, pageSize } })
      .then((data) => data as PageResult<StoreVO>),
  detail: (storeId: number) =>
    http.get<never, StoreVO>(`/admin/stores/${storeId}`).then((data) => data as StoreVO),
  create: (payload: StoreSavePayload) =>
    http.post<never, StoreVO>('/admin/stores', payload).then((data) => data as StoreVO),
  update: (storeId: number, payload: StoreSavePayload) =>
    http.put<never, StoreVO>(`/admin/stores/${storeId}`, payload).then((data) => data as StoreVO),
  updateStatus: (storeId: number, businessStatus: number) =>
    http
      .patch<never, StoreVO>(`/admin/stores/${storeId}/status`, { businessStatus })
      .then((data) => data as StoreVO)
}

export const tableApi = {
  page: (params: { storeId?: number; pageNum?: number; pageSize?: number }) =>
    http
      .get<never, PageResult<TableVO>>('/admin/tables', { params })
      .then((data) => data as PageResult<TableVO>),
  create: (storeId: number, payload: TableSavePayload) =>
    http
      .post<never, TableVO>('/admin/tables', payload, { params: { storeId } })
      .then((data) => data as TableVO),
  update: (tableId: number, payload: TableSavePayload) =>
    http.put<never, TableVO>(`/admin/tables/${tableId}`, payload).then((data) => data as TableVO),
  remove: (tableId: number) => http.delete<never, void>(`/admin/tables/${tableId}`),
  qrCode: (tableId: number) =>
    http.get<never, string>(`/admin/tables/${tableId}/qr-code`).then((data) => data as string)
}

export { unwrap }