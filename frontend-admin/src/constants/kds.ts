import { ORDER_STATUS } from '@/constants/orderStatus'

/**
 * 后厨看板常量（前端），与后端同源、模板里不出现裸数字：
 *   - 状态值一律引用 ORDER_STATUS（与 com.catering.common.OrderStatus 一一对应）
 *   - 配色只在这里定义一次：待接单红 / 制作中黄 / 已出餐绿（任务书 7.3 两米可辨识）
 *   - 归档、心跳、退避参数集中在这里，页面与 ws 客户端都引用这一份
 */

/** 已出餐归档阈值：readyAt + 5 分钟移入历史区（任务书 K-06）。 */
export const ARCHIVE_AFTER_MS = 5 * 60 * 1000
/** 归档判断的刷新周期：只影响「多久检查一次」，不影响阈值本身。 */
export const ARCHIVE_TICK_MS = 30 * 1000

/** 「已补齐 N 单」提示的展示时长（毫秒），到期自动隐藏。 */
export const RECOVERED_BANNER_MS = 8000

/** 新单提示音合并窗口：窗口内连续到达只响一次（任务书 K-03）。 */
export const CHIME_MERGE_MS = 2000

/** 心跳与重连参数，与 I-08 冻结契约一致（服务端判死 60s、最长断开延迟 70s）。 */
export const HEARTBEAT_INTERVAL_MS = 30_000
export const HEARTBEAT_TIMEOUT_MS = 60_000
export const RECONNECT_DELAYS_MS = [1000, 2000, 4000, 8000, 16000, 30000]

export type KdsTone = 'danger' | 'warning' | 'success'

/** 后厨三态配色。只覆盖列表会出现的 0/1/2，其他状态不猜。 */
const TONE_BY_STATUS: Record<number, KdsTone> = {
  [ORDER_STATUS.PENDING]: 'danger',
  [ORDER_STATUS.COOKING]: 'warning',
  [ORDER_STATUS.READY]: 'success'
}

export function kdsTone(status: number | null | undefined): KdsTone {
  if (status === null || status === undefined) {
    return 'warning'
  }
  return TONE_BY_STATUS[status] ?? 'warning'
}

/** 状态筛选：全部 / 待接单 / 制作中 / 已出餐（K-05）。 */
export type KdsFilter = 'all' | 'pending' | 'cooking' | 'ready'

export const KDS_FILTERS: { value: KdsFilter; label: string }[] = [
  { value: 'all', label: '全部' },
  { value: 'pending', label: '待接单' },
  { value: 'cooking', label: '制作中' },
  { value: 'ready', label: '已出餐' }
]

export function filterStatusCode(filter: KdsFilter): number | null {
  if (filter === 'pending') return ORDER_STATUS.PENDING
  if (filter === 'cooking') return ORDER_STATUS.COOKING
  if (filter === 'ready') return ORDER_STATUS.READY
  return null
}