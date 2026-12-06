/**
 * POS 桌台总览常量（I-11）。
 * 状态值不在这里重复定义：一律引用 @/constants/tableStatus。
 */

/** 区域筛选的「全部」哨兵值，避免用空字符串与真实区域名混淆。 */
export const POS_ALL_AREAS = '__all__'

/** 订单类消息到达后合并整表刷新的防抖窗口；与 KDS 的 300ms 同口径。 */
export const POS_RELOAD_DEBOUNCE_MS = 300

/** 聚焦桌号搜索框的快捷键。扫码枪不需要快捷键，输入后回车即可定位。 */
export const POS_SEARCH_SHORTCUT = 'F2'