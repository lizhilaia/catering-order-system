import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { ApiError } from '@/api/http'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { messageOf } from '@/utils/format'
import { posApi, type PosTable } from '@/api/pos'
import { useUserStore } from '@/stores/user'
import { PushClient, type ConnectionState, type PushMessage } from '@/ws/pushClient'
import { POS_ALL_AREAS, POS_RELOAD_DEBOUNCE_MS } from '@/constants/pos'
import { TABLE_STATUS, isTableStatusValue, tableStatusMeta } from '@/constants/tableStatus'

/**
 * POS 桌台总览 store（I-11）。
 *
 * <h3>数据来源</h3>
 * 列表一律来自 {@code GET /api/pos/table/list}；卡片状态只渲染接口/WS 给的值，
 * 再经 constants/tableStatus 映射成中文名与颜色——<b>不根据金额或订单数推导状态</b>。
 *
 * <h3>实时消费</h3>
 * 用自己的 PushClient 实例（不改 I-08 的心跳/退避/关闭码）：
 *   - TABLE_STATUS：按 tableId 就地更新该卡；桌台不在本地（如刚新建）则整表重拉；
 *   - TABLE_STATUS=2 与 NEW_ORDER / ORDER_STATUS / ORDER_CANCEL：300ms 防抖后整表重拉，
 *     让「当前金额」跟上订单变化；
 *   - 断线重连成功：整表重拉（POS 不做增量，I-10 的增量接口是 kds:view）。
 *
 * <h3>动作</h3>
 * 只发 tableId：开台 0→1、清台 4→0 由服务端条件更新裁决。失败先置 opError 再尝试整表回滚，
 * 不做乐观更新、不假装成功。
 */
export const usePosStore = defineStore('pos', () => {
  const userStore = useUserStore()

  const tables = ref<PosTable[]>([])
  const loading = ref(false)
  const actingId = ref<number | null>(null)
  const connection = ref<ConnectionState>('disconnected')
  const authError = ref('')
  const { opError } = useAsyncAction()
  const selectedId = ref<number | null>(null)
  /** 区域筛选值：POS_ALL_AREAS 表示全部；其余为接口返回的区域名。 */
  const area = ref<string>(POS_ALL_AREAS)
  const keyword = ref('')

  let client: PushClient | null = null
  let reloadTimer: number | null = null

  /** 区域筛选项：从真实桌台数据去重排序，不写死。 */
  const areas = computed(() => {
    const names = Array.from(new Set(tables.value.map((table) => table.area).filter(Boolean)))
    return names.sort((a, b) => a.localeCompare(b, 'zh-CN'))
  })

  /** 当前显示：区域 + 桌号关键词（输入即过滤，扫码枪直接输入）。 */
  const filtered = computed(() => {
    const key = keyword.value.trim().toLowerCase()
    return tables.value.filter((table) => {
      if (area.value !== POS_ALL_AREAS && table.area !== area.value) {
        return false
      }
      return key === '' || table.tableNo.toLowerCase().includes(key)
    })
  })

  const selected = computed(
    () => tables.value.find((table) => table.id === selectedId.value) ?? null
  )

  // ------------------------------------------------------------------ 启动与加载

  async function start(): Promise<void> {
    await userStore.ensureLoaded()
    await loadAll()
    // 总部账号列表会 403：页面只展示提示，不再反复连推送
    if (!authError.value) {
      startPush()
    }
  }

  function stop(): void {
    client?.stop()
    client = null
    if (reloadTimer !== null) {
      window.clearTimeout(reloadTimer)
      reloadTimer = null
    }
  }

  /** 整表刷新：列表 + 金额一次返回；失败只提示，不让页面白屏。 */
  async function loadAll(): Promise<void> {
    loading.value = true
    try {
      tables.value = await posApi.list()
      if (selectedId.value !== null && !tables.value.some((table) => table.id === selectedId.value)) {
        selectedId.value = null
      }
      authError.value = ''
      // 注意：成功重拉不清 opError——动作失败时先置提示再 loadAll 回滚，
      // 若这里清空，断网/4002 的提示会被「回滚成功」吞掉。
    } catch (error) {
      if (error instanceof ApiError && error.code === 403) {
        authError.value = error.message
      } else {
        opError.value = `桌台加载失败：${messageOf(error)}`
      }
      console.warn('[pos] 加载桌台失败', messageOf(error))
    } finally {
      loading.value = false
    }
  }

  // ------------------------------------------------------------------ 实时推送

  function startPush(): void {
    const storeId = userStore.user?.storeId ?? 0
    client?.stop()
    client = new PushClient({
      storeId,
      onMessage: handlePush,
      onStateChange: (state, info) => {
        connection.value = state
        if (state === 'connected') {
          authError.value = ''
          opError.value = ''
          // 首次连接时 start() 已经 loadAll；断线重连一律整表重拉（POS 无增量接口）
          if (info && !info.firstConnect) {
            void loadAll()
          }
        }
      },
      onAuthFailed: (reason) => {
        authError.value = reason
      }
    })
    client.connect()
  }

  function handlePush(message: PushMessage): void {
    if (message.type === 'TABLE_STATUS') {
      const tableId = message.tableId ?? Number(message.bizId)
      if (!Number.isFinite(tableId) || !isTableStatusValue(message.status)) {
        console.warn('[pos] 忽略非法 TABLE_STATUS', message)
        return
      }
      const target = tables.value.find((table) => table.id === tableId)
      if (!target) {
        // 新桌台或本地列表过期：交给整表重拉，不凭消息拼一张卡
        scheduleReload()
        return
      }
      target.status = message.status
      // 名称/颜色只做「常量映射」，不是业务推导；卡片渲染仍以常量表为准
      const meta = tableStatusMeta(message.status)
      target.statusLabel = meta.label
      target.statusColor = meta.color
      if (message.status === TABLE_STATUS.ORDERED) {
        // 下单后金额会变；与随后到达的 NEW_ORDER 合并成一次重拉
        scheduleReload()
      }
      return
    }
    if (message.type === 'NEW_ORDER' || message.type === 'ORDER_STATUS' || message.type === 'ORDER_CANCEL') {
      scheduleReload()
    }
  }

  /** 300ms 合并窗口：连续多条消息只发一次整表请求。 */
  function scheduleReload(): void {
    if (reloadTimer !== null) {
      return
    }
    reloadTimer = window.setTimeout(() => {
      reloadTimer = null
      void loadAll()
    }, POS_RELOAD_DEBOUNCE_MS)
  }

  // ------------------------------------------------------------------ 选择与动作

  function select(id: number): void {
    selectedId.value = id
  }

  /** 回车定位：优先精确桌号，否则第一条匹配；返回命中的桌台。 */
  function selectFirstMatch(): PosTable | null {
    if (filtered.value.length === 0) {
      return null
    }
    const key = keyword.value.trim().toLowerCase()
    const exact = filtered.value.find((table) => table.tableNo.toLowerCase() === key)
    const target = exact ?? filtered.value[0]
    selectedId.value = target.id
    return target
  }

  async function open(tableId: number | null = selectedId.value): Promise<void> {
    await act(tableId, 'open')
  }

  async function clear(tableId: number | null = selectedId.value): Promise<void> {
    await act(tableId, 'clear')
  }

  /**
   * 开台/清台统一动作：成功用返回卡片覆盖；失败先置 opError（保证一定显示），
   * 再尝试整表回滚真实状态。断网时 loadAll 自己兜住异常，提示不会被吞。
   */
  async function act(tableId: number | null, kind: 'open' | 'clear'): Promise<void> {
    if (tableId === null || actingId.value !== null) {
      return
    }
    actingId.value = tableId
    opError.value = ''
    try {
      const updated = kind === 'open' ? await posApi.open(tableId) : await posApi.clear(tableId)
      upsert(updated)
    } catch (error) {
      opError.value = error instanceof ApiError ? error.message : `操作未成功：${messageOf(error)}`
      console.warn(`[pos] ${kind === 'open' ? '开台' : '清台'}失败，已尝试回滚真实状态`, messageOf(error))
      try {
        await loadAll()
      } catch (refreshError) {
        // loadAll 已经把异常转成 opError；这里只留日志，不覆盖用户提示
        console.warn('[pos] 回滚刷新失败，保留本地列表', messageOf(refreshError))
      }
    } finally {
      actingId.value = null
    }
  }

  function upsert(updated: PosTable): void {
    const index = tables.value.findIndex((table) => table.id === updated.id)
    if (index >= 0) {
      tables.value[index] = updated
    } else {
      tables.value.push(updated)
    }
    selectedId.value = updated.id
  }


  // ------------------------------------------------------------------ 仅开发构建：证据脚本钩子
  // 生产构建里 import.meta.env.DEV 为 false，整块被摇树删除（交接卡 grep dist 验证）。
  if (import.meta.env.DEV) {
    const debugWindow = window as unknown as Record<string, unknown>
    debugWindow.__posPush = handlePush
    debugWindow.__posRefresh = loadAll
    debugWindow.__posSelect = (tableNo: string) => {
      const target = tables.value.find((table) => table.tableNo === tableNo)
      if (target) {
        selectedId.value = target.id
      }
      return target?.id ?? null
    }
    debugWindow.__posState = () => ({
      connection: connection.value,
      tables: tables.value.length,
      filtered: filtered.value.length,
      selected: selected.value?.tableNo ?? null,
      area: area.value,
      keyword: keyword.value,
      actingId: actingId.value,
      statuses: Object.fromEntries(tables.value.map((table) => [table.tableNo, table.status])),
      amounts: Object.fromEntries(tables.value.map((table) => [table.tableNo, table.amount]))
    })
  }

  return {
    tables,
    loading,
    actingId,
    connection,
    authError,
    opError,
    selectedId,
    area,
    keyword,
    areas,
    filtered,
    selected,
    start,
    stop,
    loadAll,
    select,
    selectFirstMatch,
    open,
    clear
  }
})