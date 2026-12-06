import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { kdsApi, type IncrementalPull, type KdsOrder, type KdsOrderItem } from '@/api/kds'
import { useUserStore } from '@/stores/user'
import { PushClient, type ConnectionState, type PushMessage } from '@/ws/pushClient'
import {
  ARCHIVE_AFTER_MS,
  ARCHIVE_TICK_MS,
  CHIME_MERGE_MS,
  RECOVERED_BANNER_MS,
  filterStatusCode,
  type KdsFilter
} from '@/constants/kds'
import { isTerminalStatus, ORDER_STATUS } from '@/constants/orderStatus'
import { messageOf } from '@/utils/format'

const MUTED_KEY = 'catering.kds.muted'

/**
 * 后厨看板状态（I-09 建立，I-10 增加断线补偿）。
 *
 * <h3>数据来源与游标</h3>
 * <ul>
 *   <li>首次进入 / 手动刷新 / 增量超限：{@code GET /api/kds/order/list} 整表；</li>
 *   <li>重连成功：{@code GET /api/kds/order/incremental?since=cursor} 增量补齐，按订单号 upsert；</li>
 *   <li>游标只由<b>服务端</b> {@code serverTime} 推进（取整到秒），不使用本地时钟；</li>
 *   <li>{@code since} 由后端再回退 10 秒窗口，重复行由订单号 upsert 吸收——宁可重复不可漏；</li>
 *   <li>{@code PushClient.lastOrderMessageAt} 只做观测，不进游标（推送失败不补发，拿它当游标会漏单）。</li>
 * </ul>
 *
 * <h3>去重与终态</h3>
 * 看板以 {@code orderNo} 为唯一键（uk_order_no）：NEW_ORDER 重复下发、增量重复返回都只留一张卡。
 * 终态（3/4/5）由 {@code isTerminalStatus} 判断并<b>移除</b>，不留在主区；已出餐（2）继续走
 * {@code readyAt + 5 分钟}归档，不因「增量来的」而跳过。
 *
 * <h3>补齐条数</h3>
 * {@code recoveredCount} = 一次增量合并中<b>本地状态真正发生变化</b>的订单数（新增 / 字段值不同 / 终态移除），
 * 内容完全相同的重复行不计入——所以同一 since 连拉两次，第二次为 0。
 */
export const useKdsStore = defineStore('kds', () => {
  const userStore = useUserStore()

  const orders = ref<KdsOrder[]>([])
  const loading = ref(false)
  const loadingId = ref<number | null>(null)
  const connection = ref<ConnectionState>('disconnected')
  const authError = ref('')
  const filter = ref<KdsFilter>('all')
  const keyword = ref('')
  const muted = ref(window.localStorage.getItem(MUTED_KEY) === '1')
  const now = ref(Date.now())
  /** 合并窗口内累计到达的新单数，用于「N 张新单」提示。 */
  const newOrderBurst = ref(0)
  /** 真正播放提示音的次数（静音时不计），供调试与证据脚本观察。 */
  const chimeCount = ref(0)
  /** 服务端游标（epoch 毫秒）；null 表示还没拿到，重连时退回整表。 */
  const cursor = ref<number | null>(null)
  /** 最近一次增量补齐的「值变化」条数；null 表示当前不展示。 */
  const recoveredCount = ref<number | null>(null)
  /** 增量命中超过 200 条，已回退整表刷新。 */
  const incrementalOverflow = ref(false)
  /** 接单 / 出餐失败的用户可见提示（断网时尤其重要），重连成功后清空。 */
  const opError = ref('')
  /**
   * 种子游标不可用：客户端时钟超前（后端 4001）或网络异常时置 true，
   * 之后不再尝试取游标、重连一律整表兜底——绝不因为种子失败让看板起不来。
   */
  const seedUnavailable = ref(false)

  let client: PushClient | null = null
  let archiveTimer: number | null = null
  let chimeTimer: number | null = null
  let reloadTimer: number | null = null
  let recoveredTimer: number | null = null
  let audioContext: AudioContext | null = null
  /** 仅开发构建：给种子 since 加偏移，用来验证「时钟超前 → 降级」路径。 */
  let seedSkewMs = 0

  /** 主区：未到归档时间的单，保持 created_at desc 顺序（新单在顶）。 */
  const activeOrders = computed(() =>
    filtered().filter((order) => !isArchived(order))
  )

  /** 历史区：已归档的单，按出餐时间倒序（最近出餐的在前）。 */
  const archivedOrders = computed(() =>
    filtered()
      .filter((order) => isArchived(order))
      .slice()
      .sort((a, b) => readyTime(b) - readyTime(a))
  )

  const pendingCount = computed(
    () => orders.value.filter((order) => order.status === ORDER_STATUS.PENDING).length
  )

  function filtered(): KdsOrder[] {
    const status = filterStatusCode(filter.value)
    const key = keyword.value.trim()
    return orders.value.filter((order) => {
      if (status !== null && order.status !== status) {
        return false
      }
      return key === '' || order.tableNo.toLowerCase().includes(key.toLowerCase())
    })
  }

  function isArchived(order: KdsOrder): boolean {
    if (order.status !== ORDER_STATUS.READY || !order.readyAt) {
      return false
    }
    return now.value - readyTime(order) >= ARCHIVE_AFTER_MS
  }

  function readyTime(order: KdsOrder): number {
    return order.readyAt ? new Date(order.readyAt).getTime() : 0
  }

  /** 展示顺序与后端 list 一致：created_at DESC, id DESC。增量按 updated_at 排，合并后必须重新归一化。 */
  function sortOrders(): void {
    orders.value.sort((a, b) => {
      const byCreated = Date.parse(b.createdAt) - Date.parse(a.createdAt)
      return byCreated !== 0 ? byCreated : b.id - a.id
    })
  }

  // ------------------------------------------------------------------ 启动与加载

  async function start(): Promise<void> {
    await userStore.ensureLoaded()
    await loadAll()
    startPush()
    stopArchiveTimer()
    archiveTimer = window.setInterval(() => {
      now.value = Date.now()
    }, ARCHIVE_TICK_MS)
  }

  function stop(): void {
    client?.stop()
    client = null
    stopArchiveTimer()
    if (chimeTimer !== null) {
      window.clearTimeout(chimeTimer)
      chimeTimer = null
    }
    if (reloadTimer !== null) {
      window.clearTimeout(reloadTimer)
      reloadTimer = null
    }
    if (recoveredTimer !== null) {
      window.clearTimeout(recoveredTimer)
      recoveredTimer = null
    }
  }

  async function loadAll(): Promise<void> {
    loading.value = true
    try {
      orders.value = await kdsApi.list()
      now.value = Date.now()
    } finally {
      loading.value = false
    }
    if (cursor.value === null) {
      await ensureCursor()
    }
  }

  /**
   * 首次拿游标：整表 list 不带 serverTime，这里向增量接口要一次「种子」。
   * 本地时钟只用于这一次的 since（取当前毫秒），**游标本身一律用返回值 serverTime**。
   *
   * <p><b>失败即降级</b>：客户端时钟超前超过后端容忍（5 分钟）会拿到 4001，网络异常同理。
   * 这里吞掉异常并置 {@code seedUnavailable}：看板照常（首次进入已经 loadAll），
   * 之后不再重试取游标，重连一律整表兜底——绝不让种子失败把看板卡死。
   */
  async function ensureCursor(): Promise<void> {
    if (cursor.value !== null || seedUnavailable.value) {
      return
    }
    try {
      const boot = await kdsApi.incremental(Date.now() + seedSkewMs)
      cursor.value = boot.serverTime
      mergeOrders(boot.orders)
    } catch (error) {
      seedUnavailable.value = true
      console.warn('[kds] 获取增量游标失败（客户端时钟超前或网络异常），降级为整表模式', messageOf(error))
    }
  }

  // ------------------------------------------------------------------ 增量补齐

  /**
   * 拉一次增量并合并。
   * - cursor 为 null：说明还没建立游标，退回整表（首次进入 / 种子失败）；
   * - hasMore：不翻页，直接整表刷新并给出「超限」提示（不静默截断）；
   * - 正常：按订单号 upsert，recoveredCount 只统计真正发生值变化的订单。
   */
  async function pullIncremental(options: { silent?: boolean } = {}): Promise<void> {
    if (cursor.value === null) {
      await loadAll()
      return
    }
    let result: IncrementalPull
    try {
      result = await kdsApi.incremental(cursor.value)
    } catch (error) {
      // 网络不通：保留游标与本地列表，等下次重连或新单再试
      console.warn('[kds] 增量补齐失败，稍后重试', messageOf(error))
      return
    }
    cursor.value = result.serverTime
    if (result.hasMore) {
      incrementalOverflow.value = true
      if (!options.silent) {
        showRecovered(null)
      }
      try {
        await loadAll()
      } catch (error) {
        console.warn('[kds] 增量超限后整表刷新失败', messageOf(error))
      }
      return
    }
    incrementalOverflow.value = false
    const changed = mergeOrders(result.orders)
    if (!options.silent) {
      // 只有重连后的增量才显示「已恢复连接，已补齐 N 单」；推送触发的重拉不污染这个语义
      showRecovered(changed)
    }
  }

  /**
   * 按订单号合并（不追加）：返回「值变化」条数。
   * - 终态（3/4/5）：存在就移除，不存在就忽略（移除算一次变化）；
   * - 非终态：不存在则新增，存在且字段值有差异则覆盖；
   * - 完全相同的重复行不计入（回退窗口与 >= 边界必然带回重复）。
   */
  function mergeOrders(incoming: KdsOrder[]): number {
    if (incoming.length === 0) {
      return 0
    }
    const byNo = new Map(orders.value.map((order) => [order.orderNo, order]))
    let changed = 0
    for (const next of incoming) {
      const prev = byNo.get(next.orderNo)
      if (isTerminalStatus(next.status)) {
        if (prev) {
          byNo.delete(next.orderNo)
          changed += 1
        }
        continue
      }
      if (!prev) {
        byNo.set(next.orderNo, next)
        changed += 1
        continue
      }
      if (!sameOrder(prev, next)) {
        byNo.set(next.orderNo, next)
        changed += 1
      }
    }
    if (changed > 0) {
      orders.value = Array.from(byNo.values())
      sortOrders()
      now.value = Date.now()
    }
    return changed
  }

  /** 按值比较（状态、两个时间、备注、桌号、明细），不按引用。 */
  function sameOrder(a: KdsOrder, b: KdsOrder): boolean {
    return (
      a.status === b.status &&
      a.statusLabel === b.statusLabel &&
      a.acceptedAt === b.acceptedAt &&
      a.readyAt === b.readyAt &&
      a.remark === b.remark &&
      a.tableNo === b.tableNo &&
      sameItems(a.items, b.items)
    )
  }

  function sameItems(a: KdsOrderItem[], b: KdsOrderItem[]): boolean {
    if (a.length !== b.length) {
      return false
    }
    return a.every((item, index) => {
      const other = b[index]
      return (
        item.dishName === other.dishName &&
        item.skuName === other.skuName &&
        item.price === other.price &&
        item.quantity === other.quantity &&
        item.amount === other.amount &&
        item.remark === other.remark &&
        item.status === other.status
      )
    })
  }

  function showRecovered(count: number | null): void {
    if (recoveredTimer !== null) {
      window.clearTimeout(recoveredTimer)
      recoveredTimer = null
    }
    recoveredCount.value = count
    if (count === null) {
      return
    }
    recoveredTimer = window.setTimeout(() => {
      recoveredCount.value = null
      recoveredTimer = null
    }, RECOVERED_BANNER_MS)
  }

  // ------------------------------------------------------------------ 操作

  async function accept(id: number): Promise<void> {
    await transition(id, () => kdsApi.accept(id))
  }

  async function ready(id: number): Promise<void> {
    await transition(id, () => kdsApi.ready(id))
  }

  /**
   * 点击即置灰；成功用返回的卡片按订单号覆盖，失败一律回滚真实状态。
   *
   * <p><b>失败处理顺序很重要</b>：先置 opError（保证一定显示），再尝试整表刷新；
   * 断网时 loadAll 同样会失败，如果先 await loadAll，异常会从这里抛出，opError 永远不显示，
   * 就又变成「静默失败」。不做乐观更新，不假装成功；恢复后可直接重试。
   */
  async function transition(id: number, action: () => Promise<KdsOrder>): Promise<void> {
    if (loadingId.value !== null) {
      return
    }
    loadingId.value = id
    opError.value = ''
    try {
      const updated = await action()
      upsertByOrderNo(updated)
    } catch (error) {
      opError.value = '操作未成功：网络或服务不可用，已尝试恢复真实状态，请稍后重试'
      console.warn('[kds] 接单/出餐失败，已回滚到服务端状态', messageOf(error))
      try {
        await loadAll()
      } catch (refreshError) {
        // 断网时刷新同样失败：保留 opError 与原列表，不吞掉提示
        console.warn('[kds] 回滚刷新失败，保留本地列表', messageOf(refreshError))
      }
    } finally {
      loadingId.value = null
    }
  }

  /** 按订单号覆盖或插入（uk_order_no 是唯一键，id 只在操作接口里用）。 */
  function upsertByOrderNo(updated: KdsOrder): void {
    const index = orders.value.findIndex((order) => order.orderNo === updated.orderNo)
    if (index >= 0) {
      orders.value[index] = updated
    } else {
      orders.value.unshift(updated)
    }
    sortOrders()
    now.value = Date.now()
  }

  function removeByOrderNo(orderNo: string): void {
    const index = orders.value.findIndex((order) => order.orderNo === orderNo)
    if (index >= 0) {
      orders.value.splice(index, 1)
      now.value = Date.now()
    }
  }

  // ------------------------------------------------------------------ 推送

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
          // 首次连接时 start() 已经 loadAll；重连成功才走增量补齐（无游标则整表兜底）
          if (info && !info.firstConnect) {
            void pullIncremental()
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
    if (message.type === 'ORDER_CANCEL' && message.orderNo) {
      // 整单取消（I-14）：ORDER_CANCEL 是 I-08 六 type 之一，取消后卡片必须离开看板；
      // 只移除本单，不改 recoveredCount、不显示「已补齐」横幅。
      removeByOrderNo(message.orderNo)
      return
    }
    if (message.type === 'NEW_ORDER') {
      queueChime()
      // 消息里没有订单主键，增量补齐后按订单号 upsert；重复下发只留一张卡
      scheduleIncremental()
      return
    }
    if (message.type === 'ORDER_STATUS' && message.orderNo) {
      if (message.oldStatus !== undefined && message.oldStatus === message.newStatus) {
        // 内容变更（改单/退菜/改量/改备注）：复用 ORDER_STATUS 的同状态消息，静默增量重拉，
        // 不显示「已恢复连接」横幅、不改 recoveredCount（I-10 的补齐语义只属于重连）。
        scheduleIncremental()
        return
      }
      if (isTerminalStatus(message.newStatus)) {
        // 已结账 / 已取消 / 已退款：不得留在主区
        removeByOrderNo(message.orderNo)
        return
      }
      const target = orders.value.find((order) => order.orderNo === message.orderNo)
      if (!target) {
        // 本地没有这张单（漏推或状态先到）：交给增量补，避免它永远不上屏
        scheduleIncremental()
        return
      }
      target.status = message.newStatus ?? target.status
      target.statusLabel = message.newStatusLabel ?? target.statusLabel
      if (message.newStatus === ORDER_STATUS.COOKING) {
        target.acceptedAt = new Date(message.timestamp).toISOString()
      }
      if (message.newStatus === ORDER_STATUS.READY) {
        target.readyAt = new Date(message.timestamp).toISOString()
      }
      now.value = Date.now()
    }
  }

  function scheduleIncremental(): void {
    if (reloadTimer !== null) {
      return
    }
    reloadTimer = window.setTimeout(() => {
      reloadTimer = null
      void pullIncremental({ silent: true })
    }, 300)
  }


  // ------------------------------------------------------------------ 提示音

  /** 合并提示：首单立即响，2 秒窗口内到达的只累计不重复响（K-03）。 */
  function queueChime(): void {
    newOrderBurst.value += 1
    if (chimeTimer !== null) {
      return
    }
    playChime()
    chimeTimer = window.setTimeout(() => {
      chimeTimer = null
      newOrderBurst.value = 0
    }, CHIME_MERGE_MS)
  }

  /** 浏览器要求音频在用户手势后才能播：页面首次点击/按键时调用一次解锁。 */
  function unlockAudio(): void {
    ensureAudioContext()
  }

  function ensureAudioContext(): AudioContext | null {
    const Ctor = window.AudioContext
    if (!Ctor) {
      return null
    }
    if (!audioContext) {
      audioContext = new Ctor()
    }
    if (audioContext.state === 'suspended') {
      void audioContext.resume()
    }
    return audioContext
  }

  /** 两声短促提示音（WebAudio 振荡器，零依赖）。 */
  function playChime(): void {
    if (muted.value) {
      return
    }
    const ctx = ensureAudioContext()
    if (!ctx) {
      return
    }
    chimeCount.value += 1
    const oscillator = ctx.createOscillator()
    const gain = ctx.createGain()
    oscillator.type = 'sine'
    oscillator.frequency.setValueAtTime(880, ctx.currentTime)
    oscillator.frequency.setValueAtTime(1174.66, ctx.currentTime + 0.14)
    gain.gain.setValueAtTime(0.001, ctx.currentTime)
    gain.gain.exponentialRampToValueAtTime(0.3, ctx.currentTime + 0.02)
    gain.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + 0.5)
    oscillator.connect(gain)
    gain.connect(ctx.destination)
    oscillator.start()
    oscillator.stop(ctx.currentTime + 0.55)
  }

  function toggleMuted(): void {
    muted.value = !muted.value
    window.localStorage.setItem(MUTED_KEY, muted.value ? '1' : '0')
  }

  function stopArchiveTimer(): void {
    if (archiveTimer !== null) {
      window.clearInterval(archiveTimer)
      archiveTimer = null
    }
  }

  // ------------------------------------------------------------------ 仅开发构建：证据脚本钩子
  // 生产构建里 import.meta.env.DEV 为 false，整块被摇树删除（交接卡会 grep dist 验证）。
  if (import.meta.env.DEV) {
    const debugWindow = window as unknown as Record<string, unknown>
    debugWindow.__kdsPush = handlePush
    debugWindow.__kdsIncremental = pullIncremental
    debugWindow.__kdsSeed = ensureCursor
    debugWindow.__kdsSeedSkew = (ms: number) => {
      seedSkewMs = Number(ms) || 0
    }
    debugWindow.__kdsResetSeed = () => {
      seedUnavailable.value = false
      cursor.value = null
    }
    debugWindow.__kdsState = () => ({
      cursor: cursor.value,
      seedUnavailable: seedUnavailable.value,
      recoveredCount: recoveredCount.value,
      overflow: incrementalOverflow.value,
      connection: connection.value
    })
  }

  return {
    orders,
    loading,
    loadingId,
    connection,
    authError,
    filter,
    keyword,
    muted,
    now,
    activeOrders,
    archivedOrders,
    pendingCount,
    newOrderBurst,
    chimeCount,
    cursor,
    seedUnavailable,
    recoveredCount,
    incrementalOverflow,
    opError,
    start,
    stop,
    loadAll,
    accept,
    ready,
    toggleMuted,
    unlockAudio
  }
})