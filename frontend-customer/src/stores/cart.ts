import { computed, ref } from 'vue'
import { getTableContext } from '../api/request'
import type { OrderLineRequest } from '../api/customer'

/**
 * 购物车。
 *
 * 三点与规格强相关，集中在这里，页面只管渲染：
 * 1. <b>持久化到 uni storage</b>，键含 storeId + tableId——「退出重进不丢失」是验收项，
 *    而且换店/换桌后不能把上一桌的菜带过来；
 * 2. <b>幂等键随车走</b>：开始结算时生成一次，提交失败重试复用同一个值；
 *    购物车一旦变动（加减、删除、改备注）立即作废重发，避免「改了菜还用旧键」拿到旧订单；
 * 3. <b>价格只用于展示</b>：合计按展示价乘数量算，最终金额由服务端重算，前端价格不参与下单。
 */

export interface CartLine {
  /** dishId:skuId:remark 的稳定键，同菜同规格同备注合并为一行。 */
  key: string
  dishId: number
  dishName: string
  /** 0 表示无规格菜品。 */
  skuId: number
  skuName: string
  /** 展示用单价（已含规格加价）。 */
  price: number
  quantity: number
  remark: string
}

interface CartSnapshot {
  lines: CartLine[]
  idempotentKey: string
}

const MAX_QUANTITY = 99
const EMPTY: CartSnapshot = { lines: [], idempotentKey: '' }

const lines = ref<CartLine[]>([])
let idempotentKey = ''
/** 当前已加载的存储键，桌台/门店变化时用于判断是否需要换一份车。 */
let loadedStorageKey = ''

function storageKey(): string {
  const context = getTableContext()
  return context ? `cart:${context.storeId}:${context.tableId}` : ''
}

function readStorage(): CartSnapshot {
  const key = storageKey()
  if (!key) {
    return EMPTY
  }
  try {
    const raw = uni.getStorageSync(key)
    if (!raw) {
      return EMPTY
    }
    const parsed = JSON.parse(String(raw)) as CartSnapshot
    if (!parsed || !Array.isArray(parsed.lines)) {
      return EMPTY
    }
    return { lines: parsed.lines, idempotentKey: parsed.idempotentKey || '' }
  } catch {
    return EMPTY
  }
}

function persist() {
  const key = storageKey()
  if (!key) {
    return
  }
  try {
    uni.setStorageSync(key, JSON.stringify({ lines: lines.value, idempotentKey }))
  } catch {
    // 存储写不进去不影响本次会话内的购物车，只是重启后丢
  }
}

/** 进入页面时调用：桌台变化会重新装载对应的车。 */
export function loadCart() {
  const key = storageKey()
  if (key === loadedStorageKey) {
    return
  }
  const snapshot = readStorage()
  lines.value = snapshot.lines
  idempotentKey = snapshot.idempotentKey
  loadedStorageKey = key
}

/** 购物车任何变动都作废旧幂等键：旧键对应的是「变动前的那一车菜」。 */
function invalidateKey() {
  idempotentKey = ''
}

function lineKey(dishId: number, skuId: number, remark: string): string {
  return `${dishId}:${skuId}:${remark}`
}

export function addLine(
  dish: { id: number; dishName: string; minPrice: number },
  sku: { id: number; specName: string; price: number } | null,
  quantity: number,
  remark: string
) {
  loadCart()
  const skuId = sku ? sku.id : 0
  const trimmed = (remark || '').trim()
  const key = lineKey(dish.id, skuId, trimmed)
  const existed = lines.value.find((line) => line.key === key)
  if (existed) {
    existed.quantity = Math.min(MAX_QUANTITY, existed.quantity + quantity)
  } else {
    lines.value.push({
      key,
      dishId: dish.id,
      dishName: dish.dishName,
      skuId,
      skuName: sku ? sku.specName : '',
      price: sku ? Number(sku.price || 0) : Number(dish.minPrice || 0),
      quantity: Math.min(MAX_QUANTITY, quantity),
      remark: trimmed
    })
  }
  invalidateKey()
  persist()
}

export function increase(key: string) {
  loadCart()
  const line = lines.value.find((item) => item.key === key)
  if (!line || line.quantity >= MAX_QUANTITY) {
    return
  }
  line.quantity += 1
  invalidateKey()
  persist()
}

/** 减到 0 即移除该行。 */
export function decrease(key: string) {
  loadCart()
  const line = lines.value.find((item) => item.key === key)
  if (!line) {
    return
  }
  line.quantity -= 1
  if (line.quantity <= 0) {
    lines.value = lines.value.filter((item) => item.key !== key)
  }
  invalidateKey()
  persist()
}

export function removeLine(key: string) {
  loadCart()
  lines.value = lines.value.filter((item) => item.key !== key)
  invalidateKey()
  persist()
}

/** 下单成功后清空当前桌的车与幂等键。 */
export function clearCart() {
  lines.value = []
  invalidateKey()
  persist()
}

const totalCount = computed(() => lines.value.reduce((sum, line) => sum + line.quantity, 0))
const totalAmount = computed(() => {
  const total = lines.value.reduce((sum, line) => sum + line.price * line.quantity, 0)
  return Math.round(total * 100) / 100
})

function createIdempotentKey(): string {
  const holder = globalThis as unknown as { crypto?: { randomUUID?: () => string } }
  if (holder.crypto && typeof holder.crypto.randomUUID === 'function') {
    return holder.crypto.randomUUID()
  }
  // 小程序没有 crypto.randomUUID：时间戳 + 两段随机数，长度约 30，远小于 64 的上限
  return `c-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}${Math.random().toString(36).slice(2, 10)}`
}

/**
 * 取本次结算的幂等键与明细。键在同一车未被修改前保持不变，
 * 因此「连点提交」「失败重试」「前端自动重试一次」都会落到同一张单。
 */
export function takeCheckout(): { idempotentKey: string; items: OrderLineRequest[] } {
  loadCart()
  if (!idempotentKey) {
    idempotentKey = createIdempotentKey()
    persist()
  }
  return {
    idempotentKey,
    items: lines.value.map((line) => ({
      dishId: line.dishId,
      ...(line.skuId ? { skuId: line.skuId } : {}),
      quantity: line.quantity,
      ...(line.remark ? { remark: line.remark } : {})
    }))
  }
}

export function useCart() {
  loadCart()
  return {
    lines,
    totalCount,
    totalAmount,
    addLine,
    increase,
    decrease,
    removeLine,
    clearCart,
    takeCheckout
  }
}
