import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import {
  posOrderApi,
  type PosMenu,
  type PosMenuDish,
  type PosMenuSku,
  type PosOrderDetail,
  type PosOrderLinePayload,
  type PosPayment,
  type PosSettlePayload,
  type PosSettleResult,
  type PosTableOrders
} from '@/api/posOrder'
import { PAY_STATUS, POS_PAY_POLL_MS, POS_PAY_TIMEOUT_MS } from '@/constants/payment'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { messageOf } from '@/utils/format'

/** 购物车一行；同一菜品+规格合并数量。 */
export interface CartLine {
  key: string
  dishId: number
  skuId?: number
  dishName: string
  skuName: string
  price: number
  quantity: number
  remark: string
}

/**
 * POS 开单/结算页状态（I-12）。
 *
 * <h3>金额与状态</h3>
 * 页面只展示后端返回的金额与状态标签；购物车合计仅用于「还差多少」的交互预览，
 * 最终应收以 settle 返回的 total/discount/pay 为准。前端不推导订单/桌台状态。
 *
 * <h3>支付轮询</h3>
 * 微信/支付宝是模拟支付：后端返回 status=0 的支付单与 MOCKPAY 标识，
 * 本 store 每 {@link POS_PAY_POLL_MS} 毫秒查一次，超过 {@link POS_PAY_TIMEOUT_MS} 停止并提示；
 * 关闭页面或重新结算时 stopPolling()，不留下后台请求。
 */
export const usePosOrderStore = defineStore('posOrder', () => {
  const menu = ref<PosMenu | null>(null)
  const table = ref<PosTableOrders | null>(null)
  const order = ref<PosOrderDetail | null>(null)
  const cart = ref<CartLine[]>([])
  const { busy, opError, run, fail } = useAsyncAction()
  const payment = ref<PosPayment | null>(null)
  const polling = ref(false)
  const payMessage = ref('')

  /** 开单幂等键：一次提交失败重试复用同一个键，成功后清空。 */
  let pendingKey: string | null = null
  let pollToken = 0

  const dishes = computed(() => menu.value?.dishes ?? [])
  const cartCount = computed(() => cart.value.reduce((sum, line) => sum + line.quantity, 0))
  const cartTotal = computed(() =>
    cart.value.reduce((sum, line) => sum + line.price * line.quantity, 0)
  )
  const paid = computed(() => payment.value?.status === PAY_STATUS.PAID)

  // ------------------------------------------------------------------ 读取

  async function loadMenu(): Promise<void> {
    try {
      menu.value = await posOrderApi.menu()
    } catch (error) {
      logFail('菜单加载失败', error)
    }
  }

  async function loadTable(tableId: number): Promise<void> {
    try {
      table.value = await posOrderApi.tableOrders(tableId)
    } catch (error) {
      logFail('桌台订单加载失败', error)
    }
  }

  async function loadOrder(orderId: number): Promise<PosOrderDetail | null> {
    try {
      order.value = await posOrderApi.detail(orderId)
      return order.value
    } catch (error) {
      logFail('订单加载失败', error)
      return null
    }
  }

  // ------------------------------------------------------------------ 购物车

  function addLine(dish: PosMenuDish, sku?: PosMenuSku): void {
    const price = sku ? sku.price : dish.minPrice
    const key = `${dish.id}:${sku?.id ?? 0}`
    const existing = cart.value.find((line) => line.key === key)
    if (existing) {
      if (existing.quantity < 99) {
        existing.quantity += 1
      }
      return
    }
    cart.value.push({
      key,
      dishId: dish.id,
      skuId: sku?.id,
      dishName: dish.dishName,
      skuName: sku?.specName ?? '',
      price,
      quantity: 1,
      remark: ''
    })
  }

  function changeLine(index: number, delta: number): void {
    const line = cart.value[index]
    if (!line) {
      return
    }
    const next = line.quantity + delta
    if (next <= 0) {
      cart.value.splice(index, 1)
      return
    }
    line.quantity = Math.min(next, 99)
  }

  function removeLine(index: number): void {
    cart.value.splice(index, 1)
  }

  function clearCart(): void {
    cart.value = []
  }

  function cartPayload(): PosOrderLinePayload[] {
    return cart.value.map((line) => ({
      dishId: line.dishId,
      skuId: line.skuId,
      quantity: line.quantity,
      remark: line.remark || undefined
    }))
  }

  // ------------------------------------------------------------------ 开单 / 改单

  async function openOrder(tableId: number, remark: string): Promise<PosOrderDetail | null> {
    if (cart.value.length === 0) {
      opError.value = '请先选择菜品'
      return null
    }
    pendingKey = pendingKey ?? `pos-${newId()}`
    return guarded(async () => {
      const created = await posOrderApi.open({
        tableId,
        idempotentKey: pendingKey as string,
        items: cartPayload(),
        remark: remark || undefined
      })
      pendingKey = null
      cart.value = []
      order.value = created
      opError.value = ''
      return created
    }, '开单失败')
  }

  async function addCartToOrder(orderId: number): Promise<PosOrderDetail | null> {
    if (cart.value.length === 0) {
      opError.value = '请先选择要加的菜品'
      return null
    }
    return guarded(async () => {
      const updated = await posOrderApi.addItems(orderId, cartPayload())
      cart.value = []
      order.value = updated
      opError.value = ''
      return updated
    }, '加菜失败')
  }

  async function changeQuantity(orderId: number, itemId: number, quantity: number): Promise<void> {
    if (quantity < 1) {
      return
    }
    await guarded(async () => {
      order.value = await posOrderApi.changeQuantity(orderId, itemId, quantity)
      opError.value = ''
    }, '改数量失败')
  }

  async function returnItem(orderId: number, itemId: number): Promise<void> {
    await guarded(async () => {
      order.value = await posOrderApi.returnItem(orderId, itemId)
      opError.value = ''
    }, '退菜失败')
  }

  async function saveRemark(orderId: number, remark: string): Promise<void> {
    await guarded(async () => {
      order.value = await posOrderApi.updateRemark(orderId, remark)
      opError.value = ''
    }, '改备注失败')
  }

  // ------------------------------------------------------------------ 结账 / 结算

  async function checkout(tableId: number): Promise<PosTableOrders | null> {
    return guarded(async () => {
      table.value = await posOrderApi.checkout(tableId)
      opError.value = ''
      return table.value
    }, '发起结账失败')
  }

  async function settle(orderId: number, payload: PosSettlePayload): Promise<PosSettleResult | null> {
    return guarded(async () => {
      const result = await posOrderApi.settle(orderId, payload)
      payment.value = result.payment
      if (order.value && order.value.id === result.order.id) {
        order.value = result.order
      }
      opError.value = ''
      return result
    }, '结算失败')
  }

  async function mockSuccess(payNo: string): Promise<void> {
    await guarded(async () => {
      payment.value = await posOrderApi.mockSuccess(payNo)
      opError.value = ''
    }, '模拟支付失败')
  }

  /**
   * 轮询支付单直到已支付或超时。payMessage 是页面展示的唯一进度来源。
   * 返回 true 表示已支付。
   */
  async function pollPayment(payNo: string): Promise<boolean> {
    stopPolling()
    const token = ++pollToken
    polling.value = true
    payMessage.value = '等待模拟支付确认…'
    const deadline = Date.now() + POS_PAY_TIMEOUT_MS
    while (token === pollToken && Date.now() < deadline) {
      await sleep(POS_PAY_POLL_MS)
      if (token !== pollToken) {
        return false
      }
      try {
        const current = await posOrderApi.payment(payNo)
        payment.value = current
        if (current.status === PAY_STATUS.PAID) {
          polling.value = false
          payMessage.value = `模拟支付成功：${current.amount.toFixed(2)} 元已收款`
          return true
        }
        if (current.status === PAY_STATUS.CLOSED) {
          polling.value = false
          payMessage.value = '支付单已关闭，请重新结算'
          return false
        }
      } catch (error) {
        // 网络抖动不终止轮询；超时后统一提示
        console.warn('[pos] 轮询支付状态失败', messageOf(error))
      }
    }
    if (token === pollToken) {
      polling.value = false
      payMessage.value = '模拟支付超时（120 秒），可重新结算或换支付方式'
    }
    return false
  }

  function stopPolling(): void {
    pollToken += 1
    polling.value = false
  }

  function reset(): void {
    stopPolling()
    menu.value = null
    table.value = null
    order.value = null
    cart.value = []
    opError.value = ''
    payment.value = null
    payMessage.value = ''
    pendingKey = null
  }

  // ------------------------------------------------------------------ 内部

  /** 开单 / 结算等动作的入口：并发守卫 + 统一日志前缀（等价于改造前的 withBusy）。 */
  function guarded<T>(action: () => Promise<T>, prefix: string): Promise<T | null> {
    return run(action, prefix, { guard: true, logPrefix: '[pos]' })
  }

  /** 只置错误提示、由调用方随后回滚（加载失败时保留旧列表）。 */
  function logFail(prefix: string, error: unknown): void {
    fail(prefix, error, '[pos]')
  }

  function newId(): string {
    const random = typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? crypto.randomUUID()
      : `${Date.now()}-${Math.random().toString(16).slice(2)}`
    return random
  }

  function sleep(ms: number): Promise<void> {
    return new Promise((resolve) => window.setTimeout(resolve, ms))
  }


  // ------------------------------------------------------------------ 仅开发构建：证据脚本钩子
  // 生产构建里 import.meta.env.DEV 为 false，整块被摇树删除（交接卡 grep dist 验证）。
  if (import.meta.env.DEV) {
    const debugWindow = window as unknown as Record<string, unknown>
    debugWindow.__posOrderState = () => ({
      orderId: order.value?.id ?? null,
      orderStatus: order.value?.status ?? null,
      tableStatus: table.value?.tableStatus ?? null,
      cart: cart.value.length,
      paymentStatus: payment.value?.status ?? null,
      polling: polling.value,
      busy: busy.value,
      opError: opError.value
    })
    debugWindow.__posOrderFill = () => {
      const dish = dishes.value.find((row) => !row.soldOut)
      if (!dish) {
        return 0
      }
      addLine(dish, dish.skus.find((sku) => !sku.soldOut))
      addLine(dish, dish.skus.find((sku) => !sku.soldOut))
      return cart.value.length
    }
  }

  return {
    menu,
    table,
    order,
    cart,
    opError,
    busy,
    payment,
    polling,
    payMessage,
    dishes,
    cartCount,
    cartTotal,
    paid,
    loadMenu,
    loadTable,
    loadOrder,
    addLine,
    changeLine,
    removeLine,
    clearCart,
    openOrder,
    addCartToOrder,
    changeQuantity,
    returnItem,
    saveRemark,
    checkout,
    settle,
    mockSuccess,
    pollPayment,
    stopPolling,
    reset
  }
})