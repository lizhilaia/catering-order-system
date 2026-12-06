import http from './http'

/**
 * POS 桌台接口（I-11）。三个接口都不接受 storeId：门店只从令牌取，
 * 带了会被后端 4001，所以这里一个门店参数都不拼。
 *
 * 没有「设置状态」的接口：开台只发 tableId（0→1），清台只发 tableId（4→0），
 * 服务端按业务流程与条件更新裁决。
 */

/** 桌台卡片：与后端 PosTableVO 一一对应。状态名/颜色前端取自 constants/tableStatus，不推断。 */
export interface PosTable {
  id: number
  tableNo: string
  area: string
  status: number
  statusLabel: string
  statusColor: string
  /** 当前未结账订单（status ∈ 0/1/2）的 pay_amount 合计，两位小数 */
  amount: number
}

export const posApi = {
  list: () => http.get<never, PosTable[]>('/pos/table/list'),
  open: (tableId: number) => http.post<never, PosTable>('/pos/table/open', { tableId }),
  clear: (tableId: number) => http.post<never, PosTable>('/pos/table/clear', { tableId })
}