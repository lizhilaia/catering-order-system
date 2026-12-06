#!/usr/bin/env node
/**
 * I-16 · 10.2 第二项（补充证据）：下单 → NEW_ORDER 到达的多样本时延（localhost）
 *
 * 定位：**补充** I-09 的单次实测（i09-run.txt：NEW_ORDER +16ms、卡片上屏 +454ms，均 ≤2000ms），
 *       不替代它。本脚本只测服务端推送链路的多总体分布（P50/P95/max）。
 *
 * 口径（务必如实引用）：
 *   - **localhost / 单机**，不是局域网。表24 的「局域网内 ≤2 秒」在无第二台设备时**未验**。
 *   - 计时起点 = 客户端发起下单请求；终点 = 客户端收到 NEW_ORDER 消息（含 HTTP 处理与推送）。
 *
 * 用法：$env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='***'
 *       node docs/evidence/scripts/i16-latency-check.mjs
 */

import { createHmac } from 'node:crypto'

const API = process.env.API_BASE || 'http://localhost:8080'
const STORE_ID = Number(process.env.STORE_ID || 1)
const SAMPLES = Number(process.env.SAMPLES || 10)
const QR_SECRET = process.env.QR_SIGN_SECRET || 'i14-dev-only-qr-secret-0123456789abcdef'

const suffix = String(Date.now()).slice(-6)
const checks = []
const failures = []

function check(name, detail, ok) {
  checks.push({ name, ok })
  if (!ok) failures.push(name)
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

async function api(path, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(API + path, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(20000)
  })
  let json = null
  try { json = await response.json() } catch { /* ignore */ }
  return { status: response.status, json }
}

async function login(username, password) {
  const r = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  if (r.json?.code !== 0) throw new Error(`登录失败: ${JSON.stringify(r.json)}`)
  return r.json.data.token
}

function sign(storeId, tableId) {
  return createHmac('sha256', QR_SECRET).update(`${storeId}|${tableId}`).digest('base64url')
}

function sleep(ms) { return new Promise((resolve) => setTimeout(resolve, ms)) }

function connectWs() {
  const client = { ws: null, messages: [] }
  client.ws = new WebSocket(`${API.replace(/^http/, 'ws')}/ws/push`)
  client.ws.addEventListener('message', (event) => {
    try { client.messages.push({ msg: JSON.parse(event.data), at: Date.now() }) } catch { /* ignore */ }
  })
  return client
}

async function waitUntil(fn, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const value = fn()
    if (value) return value
    await sleep(20)
  }
  throw new Error(`等待超时: ${label}`)
}

async function main() {
  if (!process.env.MANAGER_USERNAME || !process.env.MANAGER_PASSWORD) {
    throw new Error('缺少 MANAGER_USERNAME / MANAGER_PASSWORD')
  }
  const managerToken = await login(process.env.MANAGER_USERNAME, process.env.MANAGER_PASSWORD)

  // 准备一张桌台与一道测试菜
  const categories = await api(`/api/admin/dish-categories?storeId=${STORE_ID}&pageNum=1&pageSize=100`, { token: managerToken })
  const categoryId = categories.json?.data?.list?.[0]?.id
  const dish = await api(`/api/admin/dishes?storeId=${STORE_ID}`, {
    method: 'POST', token: managerToken,
    body: {
      categoryId, dishName: `I16时延菜${suffix}`, price: 9.00, unit: '份', description: 'I-16 时延测试', sortNo: 0,
      skus: [{ skuName: '标准', priceExtra: 0.00, stock: 100, sortNo: 0 }]
    }
  })
  if (dish.json?.code !== 0) throw new Error(`建菜品失败: ${JSON.stringify(dish.json)}`)
  const dishId = dish.json.data.id
  const skuId = dish.json.data.skus[0].id

  const table = await api(`/api/admin/tables?storeId=${STORE_ID}`, {
    method: 'POST', token: managerToken, body: { tableNo: `I16L${suffix}`, area: 'I-16 时延区', seats: 4 }
  })
  if (table.json?.code !== 0) throw new Error(`建桌台失败: ${JSON.stringify(table.json)}`)
  const tableId = table.json.data.id
  const tableNo = table.json.data.tableNo

  const guest = await api('/api/customer/guest-token', {
    method: 'POST', body: { storeId: STORE_ID, tableId, sig: sign(STORE_ID, tableId) }
  })
  if (guest.json?.code !== 0) throw new Error(`换访客令牌失败: ${JSON.stringify(guest.json)}`)
  const guestToken = guest.json.data.token

  const ws = connectWs()
  await waitUntil(() => ws.ws.readyState === WebSocket.OPEN, 5000, 'WS 连接')
  ws.ws.send(JSON.stringify({ type: 'AUTH', storeId: STORE_ID, bizId: '0', timestamp: Date.now(), token: managerToken }))
  const auth = await waitUntil(() => ws.messages.find((m) => m.msg.type === 'AUTH'), 5000, 'AUTH 回执')
  check('WS 订阅者 AUTH 成功', `accepted=${auth.msg.accepted}`, auth.msg.accepted === true)
  console.log(`[准备] 桌台 ${tableNo}(id=${tableId})；菜品 ${dishId}/规格 ${skuId}；样本 ${SAMPLES} 次`)

  const samples = []
  for (let i = 1; i <= SAMPLES; i++) {
    const key = `i16lat-${suffix}-${i}`
    const t0 = Date.now()
    const order = await api('/api/customer/order', {
      method: 'POST', token: guestToken,
      body: { idempotentKey: key, items: [{ dishId, skuId, quantity: 1 }], remark: 'I-16 时延' }
    })
    const tHttp = Date.now()
    if (order.json?.code !== 0) throw new Error(`第 ${i} 单失败: ${JSON.stringify(order.json)}`)
    const orderNo = order.json.data.orderNo
    const hit = await waitUntil(
      () => ws.messages.find((m) => m.msg.type === 'NEW_ORDER' && m.msg.bizId === orderNo),
      3000, `NEW_ORDER ${orderNo}`
    )
    const wsMs = hit.at - t0
    const httpMs = tHttp - t0
    samples.push({ orderNo, httpMs, wsMs })
    console.log(`[样本 ${i}] ${orderNo}  HTTP=${httpMs}ms  NEW_ORDER=${wsMs}ms`)
    await sleep(200)
  }

  ws.ws.close()

  const wsList = samples.map((s) => s.wsMs).sort((a, b) => a - b)
  const httpList = samples.map((s) => s.httpMs).sort((a, b) => a - b)
  const pick = (arr, q) => arr[Math.min(arr.length - 1, Math.max(0, Math.ceil(arr.length * q) - 1))]
  const min = wsList[0]
  const p50 = pick(wsList, 0.5)
  const p95 = pick(wsList, 0.95)
  const max = wsList[wsList.length - 1]
  const httpP95 = pick(httpList, 0.95)
  console.log('')
  console.log(`[时延] NEW_ORDER min=${min}ms P50=${p50}ms P95=${p95}ms max=${max}ms；HTTP P95=${httpP95}ms`)
  check('所有样本 NEW_ORDER 到达 ≤2000ms', `max=${max}ms`, max <= 2000)
  check('样本数完整', `samples=${samples.length}/${SAMPLES}`, samples.length === SAMPLES)

  console.log('')
  const passed = checks.filter((c) => c.ok).length
  console.log(`合计 ${checks.length} 项，通过 ${passed}，失败 ${failures.length}`)
  console.log('[口径] localhost / 单机；局域网时延未验（无第二台设备）。I-09 单次实测：NEW_ORDER +16ms、卡片上屏 +454ms。')
  console.log(`[新增数据] 菜品 ${dishId}/规格 ${skuId}（库存 ${100 - samples.length}）；桌台 ${tableNo}；订单 ${SAMPLES} 张`)
  process.exit(failures.length === 0 ? 0 : 1)
}

main().catch((error) => {
  console.error(`脚本异常：${error.stack || error.message}`)
  process.exit(2)
})