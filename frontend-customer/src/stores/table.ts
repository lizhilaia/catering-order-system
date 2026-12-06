import { ref } from 'vue'
import type { TableContext } from '../api/request'
import { getTableContext, clearAll } from '../api/request'

/**
 * 桌台上下文。
 *
 * 顾客端只有「一张桌」这一份状态，没有多店铺切换，所以不引入 Pinia：
 * 一个模块级 ref + 读写函数就够，少一个依赖也少一层易出错的状态同步。
 * 真正的持久化在 api/request 的会话存储里，这里只是内存镜像，供页面渲染。
 */
const table = ref<TableContext | null>(getTableContext())

export function useTable() {
  return {
    table,
    setTable(context: TableContext) {
      table.value = context
    },
    /** 从存储重新读取，用于页面切换后恢复。 */
    refresh() {
      table.value = getTableContext()
    },
    /** 退出：清空令牌、桌台上下文与扫码参数。 */
    exit() {
      clearAll()
      table.value = null
    }
  }
}