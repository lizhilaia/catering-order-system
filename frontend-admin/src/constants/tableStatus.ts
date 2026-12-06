/**
 * 桌台状态常量（I-11 起唯一前端来源），与后端 com.catering.common.DiningTableStatus、
 * schema.sql 的 dining_table.status 注释、任务书 4.2 表12 四处一致：
 * 0 空闲/绿、1 已开台/蓝、2 已下单/黄、3 待结账/红、4 待清台/灰。
 *
 * 状态按「谁产生谁写」由业务流程写入：
 *   1 ← I-11 开台；2 ← I-06 下单（未开台桌直接置 2、不经过 1，差异见 README 7.19.6）；
 *   3、4 ← I-12 结账；0 ← I-11 清台。
 *
 * 前端只读展示，不写、不推导、不修正：模板里禁止出现裸状态数字，一律引用本文件；
 * 卡片只渲染接口/WS 给的状态值，绝不根据金额或订单数反推状态。
 */
export type TableStatusValue = 0 | 1 | 2 | 3 | 4

export interface TableStatusMeta {
  value: TableStatusValue
  label: string
  /** 与后端 DiningTableStatus.color 一致的语义色名 */
  color: string
  /** 卡片着色用的十六进制值；与 color 同源，只在这里定义一次 */
  hex: string
  /** Element Plus 语义色名，供 el-tag / 卡片着色 */
  elType: 'success' | 'primary' | 'warning' | 'danger' | 'info'
}

export const TABLE_STATUS = {
  IDLE: 0,
  OPENED: 1,
  ORDERED: 2,
  PENDING_PAYMENT: 3,
  PENDING_CLEAN: 4
} as const

export const TABLE_STATUS_LIST: TableStatusMeta[] = [
  { value: TABLE_STATUS.IDLE, label: '空闲', color: 'green', hex: '#2f9e44', elType: 'success' },
  { value: TABLE_STATUS.OPENED, label: '已开台', color: 'blue', hex: '#1c7ed6', elType: 'primary' },
  { value: TABLE_STATUS.ORDERED, label: '已下单', color: 'yellow', hex: '#f08c00', elType: 'warning' },
  { value: TABLE_STATUS.PENDING_PAYMENT, label: '待结账', color: 'red', hex: '#d64545', elType: 'danger' },
  { value: TABLE_STATUS.PENDING_CLEAN, label: '待清台', color: 'gray', hex: '#868e96', elType: 'info' }
]

const BY_VALUE = new Map<number, TableStatusMeta>(TABLE_STATUS_LIST.map((meta) => [meta.value, meta]))

/** 是否为已定义的桌台状态值；WS 收到未知值时调用方应忽略、不猜测。 */
export function isTableStatusValue(value: number | null | undefined): value is TableStatusValue {
  return value !== null && value !== undefined && BY_VALUE.has(value)
}

/** 取状态元信息；遇到未知值返回灰色「未知」，绝不猜测业务含义。 */
export function tableStatusMeta(value: number | null | undefined): TableStatusMeta {
  if (value === null || value === undefined) {
    return { value: TABLE_STATUS.IDLE, label: '未知', color: 'gray', hex: '#868e96', elType: 'info' }
  }
  return BY_VALUE.get(value) ?? { value: TABLE_STATUS.IDLE, label: '未知', color: 'gray', hex: '#868e96', elType: 'info' }
}