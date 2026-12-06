#!/usr/bin/env node
/**
 * I-16 · 10.3 演示脚本六步自动计时（每轮 ≤300 秒）
 *
 * 与人工演示的关系（如实写进 docs/演示脚本.md）：
 *   - 第 1/2/3/4/6 步用**页面同一套接口**驱动（不新增任何测试专用接口），耗时是"接口 + 服务端处理"的净时间；
 *   - 第 5 步的小票打印是**浏览器真实点击**（`window.print` 需要用户手势，headless 下点击仍会触发 beforeprint）。
 *   - 人工在界面上点选会多出几秒，但六步合计仍有约一半以上余量。
 *
 * 步骤：
 *   1 新增门店（验能力）+ 演示门店新增桌台 + 生成桌码内容（签名路径文本，未渲染二维码图片）
 *   2 演示门店新增菜品/规格/库存
 *   3 顾客凭桌码换令牌 → 选品提交 → 后厨 WS 收到 NEW_ORDER（≤2s）
 *   4 后厨接单 → 出餐 → 顾客端状态=2、收银端桌台=2
 *   5 收银发起结账 → 现金结算 → 浏览器打开小票页点击打印 → 桌台=4、操作日志有「打印小票」
 *   6 后台报表：当日订单量 +1、营业额 +本单应收
 *
 * 用法（demo1 根目录；8080/5173 已启动）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='***'; $env:ADMIN_USERNAME='admin'; ...
 *   node docs/evidence/scripts/i16-demo-check.mjs
 */

import { spawn } from 'node:child_process'
import { mkdtemp, rm } from 'node:fs/promises'
import { createHmac } from 'node:crypto'
import os from 'node:os'
import path from 'node:path'
import { execFileSync } from 'node:child_process'

const API = process.env.API_BASE || 'http://localhost:8080'
const ADMIN = process.env.ADMIN_URL || 'http://localhost:5173'
const STORE_ID = Number(process.env.STORE_ID || 1)
const QR_SECRET = process.env.QR_SIGN_SECRET || 'i14-dev-only-qr-secret-0123456789abcdef'
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const PORT = Number(process.env.CDP_PORT || 9488)

const suffix = String(Date.now()).slice(-6)
const steps = []
const failures = []
let cdp = null

function record(step, detail, ms) {
  steps.push({ step, detail, ms })
  console.log(`[步骤 ${step}] ${detail}（${ms} ms）`)
}

function check(name, detail, ok) {
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
  if (!ok) failures.push(name)
}

function mysql(sql) {
  return execFileSync(MYSQL_BIN, ['-uroot', '-proot', '-N', '--default-character-set=utf8mb4', DB_NAME, '-e', sql], {
    encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe']
  }).trim()
}

function sleep(ms) { return new Promise((resolve) => setTimeout(resolve, ms)) }

async function api(pathname, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(API + pathname, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(20000)
  })
  let json = null
  try { json = await response.json() } catch { /* ignore */ }
  return { status: response.status, json }
}

async function login(username, password) {
  const r = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  if (r.json?.code !== 0) throw new Error(`登录失败 ${username}: ${JSON.stringify(r.json)}`)
  return r.json.data.token
}

function sign(storeId, tableId) {
  return createHmac('sha256', QR_SECRET).update(`${storeId}|${tableId}`).digest('base64url')
}

class CDP {
  constructor(url) { this.url = url; this.ws = null; this.id = 0; this.pending = new Map() }
  async open() {
    this.ws = new WebSocket(this.url)
    await new Promise((resolve, reject) => {
      this.ws.addEventListener('open', resolve, { once: true })
      this.ws.addEventListener('error', reject, { once: true })
    })
    this.ws.addEventListener('message', (event) => {
      const message = JSON.parse(event.data)
      if (message.id && this.pending.has(message.id)) {
        const { resolve, reject } = this.pending.get(message.id)
        this.pending.delete(message.id)
        if (message.error) reject(new Error(message.error.message))
        else resolve(message.result)
      }
    })
  }
  send(method, params = {}) {
    const id = ++this.id
    this.ws.send(JSON.stringify({ id, method, params }))
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }))
  }
  close() { try { this.ws.close() } catch { /* ignore */ } }
}

async function evaluate(expression) {
  const result = await cdp.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true })
  if (result.exceptionDetails) throw new Error(`页面脚本异常：${result.exceptionDetails.text}`)
  return result.result ? result.result.value : undefined
}

async function waitFor(fn, timeout, label) {
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    const value = await Promise.resolve(fn()).catch(() => false)
    if (value) return value
    await sleep(100)
  }
  throw new Error(`等待超时: ${label}`)
}

async function main() {
  const env = ['MANAGER_USERNAME', 'MANAGER_PASSWORD', 'ADMIN_USERNAME', 'ADMIN_PASSWORD', 'CASHIER_USERNAME', 'CASHIER_PASSWORD']
  for (const key of env) if (!process.env[key]) throw new Error(`缺少环境变量 ${key}`)

  const startedAt = Date.now()
  const managerToken = await login(process.env.MANAGER_USERNAME, process.env.MANAGER_PASSWORD)
  const adminToken = await login(process.env.ADMIN_USERNAME, process.env.ADMIN_PASSWORD)
  const cashierToken = await login(process.env.CASHIER_USERNAME, process.env.CASHIER_PASSWORD)
  const before = await api('/api/admin/report/summary', { token: managerToken })
  if (before.json?.code !== 0) throw new Error(`报表基线失败: ${JSON.stringify(before.json)}`)
  const baseOrders = Number(before.json.data.kpi.orderCount)
  const baseGross = Number(before.json.data.kpi.grossRevenue)

  // WS（后厨订阅者）
  const wsMessages = []
  const ws = new WebSocket(`${API.replace(/^http/, 'ws')}/ws/push`)
  ws.addEventListener('message', (event) => {
    try { wsMessages.push({ msg: JSON.parse(event.data), at: Date.now() }) } catch { /* ignore */ }
  })
  await waitFor(() => ws.readyState === WebSocket.OPEN, 5000, 'WS 连接')
  ws.send(JSON.stringify({ type: 'AUTH', storeId: STORE_ID, bizId: '0', timestamp: Date.now(), token: managerToken }))
  await waitFor(() => wsMessages.find((m) => m.msg.type === 'AUTH' && m.msg.accepted), 5000, 'WS AUTH')

  // ---------- 步骤 1 ----------
  let t = Date.now()
  const store = await api('/api/admin/stores', {
    method: 'POST', token: adminToken,
    body: { storeCode: `T${suffix}`, storeName: `I-16 演示门店${suffix}`, address: '演示地址', phone: '000-0000' }
  })
  check('步骤1 新增门店成功（后台能力）', `code=${store.json?.code}`, store.json?.code === 0)
  const table = await api(`/api/admin/tables?storeId=${STORE_ID}`, {
    method: 'POST', token: managerToken, body: { tableNo: `I16D${suffix}`, area: 'I-16 演示区', seats: 4 }
  })
  if (table.json?.code !== 0) throw new Error(`建桌台失败: ${JSON.stringify(table.json)}`)
  const tableId = table.json.data.id
  const tableNo = table.json.data.tableNo
  const qr = await api(`/api/admin/tables/${tableId}/qr-code?storeId=${STORE_ID}`, { token: managerToken })
  const qrContent = qr.json?.data || ''
  check('步骤1 生成桌码内容（签名路径文本，不是二维码图片）', `content=${qrContent.slice(0, 48)}…`,
    qrContent.startsWith('pages/menu?') && qrContent.includes('sig='))
  record(1, `新增门店（id=${store.json?.data?.id}）+ 桌台 ${tableNo}(id=${tableId}) + 桌码内容 ${qrContent.length} 字符`, Date.now() - t)

  // ---------- 步骤 2 ----------
  t = Date.now()
  const categories = await api(`/api/admin/dish-categories?storeId=${STORE_ID}&pageNum=1&pageSize=100`, { token: managerToken })
  const categoryId = categories.json?.data?.list?.[0]?.id
  const dish = await api(`/api/admin/dishes?storeId=${STORE_ID}`, {
    method: 'POST', token: managerToken,
    body: {
      categoryId, dishName: `I16演示菜${suffix}`, price: 12.00, unit: '份', description: 'I-16 演示', sortNo: 0,
      skus: [{ skuName: '标准', priceExtra: 0.00, stock: 20, sortNo: 0 }]
    }
  })
  if (dish.json?.code !== 0) throw new Error(`建菜品失败: ${JSON.stringify(dish.json)}`)
  const dishId = dish.json.data.id
  const skuId = dish.json.data.skus[0].id
  record(2, `菜品「${dish.json.data.dishName}」¥12.00 / 规格库存 20（id=${dishId}/${skuId}）`, Date.now() - t)

  // ---------- 步骤 3 ----------
  t = Date.now()
  const guest = await api('/api/customer/guest-token', {
    method: 'POST', body: { storeId: STORE_ID, tableId, sig: sign(STORE_ID, tableId) }
  })
  if (guest.json?.code !== 0) throw new Error(`换访客令牌失败: ${JSON.stringify(guest.json)}`)
  const orderStart = Date.now()
  const order = await api('/api/customer/order', {
    method: 'POST', token: guest.json.data.token,
    body: { idempotentKey: `i16demo-${suffix}`, items: [{ dishId, skuId, quantity: 1 }], remark: 'I-16 演示' }
  })
  if (order.json?.code !== 0) throw new Error(`下单失败: ${JSON.stringify(order.json)}`)
  const orderNo = order.json.data.orderNo
  const orderId = Number(mysql(`SELECT id FROM biz_order WHERE order_no='${orderNo}'`))
  const newOrderMsg = await waitFor(
    () => wsMessages.find((m) => m.msg.type === 'NEW_ORDER' && m.msg.bizId === orderNo), 3000, 'NEW_ORDER'
  )
  const wsMs = newOrderMsg.at - orderStart
  check('步骤3 后厨收到 NEW_ORDER 且 ≤2000ms', `${wsMs}ms`, wsMs <= 2000)
  record(3, `顾客下单 ${orderNo}（¥12.00），后厨 NEW_ORDER +${wsMs}ms`, Date.now() - t)

  // ---------- 步骤 4 ----------
  t = Date.now()
  const accept = await api(`/api/kds/order/${orderId}/accept`, { method: 'POST', token: managerToken })
  const ready = await api(`/api/kds/order/${orderId}/ready`, { method: 'POST', token: managerToken })
  if (accept.json?.code !== 0 || ready.json?.code !== 0) throw new Error(`后厨流转失败: ${JSON.stringify([accept.json, ready.json])}`)
  const customerView = await api(`/api/customer/order/${orderNo}`, { token: guest.json.data.token })
  const tableOrders = await api(`/api/pos/order/table/${tableId}`, { token: cashierToken })
  const tableStatus = Number(mysql(`SELECT status FROM dining_table WHERE id=${tableId}`))
  check('步骤4 顾客端状态=2（已出餐）', `status=${customerView.json?.data?.status}`, Number(customerView.json?.data?.status) === 2)
  check('步骤4 收银端桌台=2（已下单）', `table=${tableStatus}`, tableStatus === 2)
  record(4, `接单→出餐；顾客端 status=2，桌台 status=2，桌台未结账订单 ${tableOrders.json?.data?.orders?.length} 张`, Date.now() - t)

  // ---------- 步骤 5 ----------
  t = Date.now()
  const checkout = await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId } })
  if (checkout.json?.code !== 0) throw new Error(`发起结账失败: ${JSON.stringify(checkout.json)}`)
  const settle = await api(`/api/pos/order/${orderId}/settle`, {
    method: 'POST', token: cashierToken, body: { method: 3, discountRate: 1, giftItemIds: [], roundOff: false }
  })
  if (settle.json?.code !== 0) throw new Error(`结算失败: ${JSON.stringify(settle.json)}`)
  const payAmount = Number(settle.json.data.order.payAmount)
  const tableStatusAfter = Number(mysql(`SELECT status FROM dining_table WHERE id=${tableId}`))

  // 浏览器：打开小票页 → 点击「打印小票」
  const profile = await mkdtemp(path.join(os.tmpdir(), 'i16-demo-'))
  const edgePath = process.env.EDGE_PATH || 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe'
  const edge = spawn(edgePath, ['--headless=new', `--remote-debugging-port=${PORT}`, `--user-data-dir=${profile}`,
    '--no-first-run', '--disable-gpu', '--hide-scrollbars', 'about:blank'], { stdio: 'ignore' })
  try {
    let version = null
    for (let i = 0; i < 60; i++) {
      try {
        const r = await fetch(`http://127.0.0.1:${PORT}/json/version`)
        if (r.ok) { version = await r.json(); break }
      } catch { /* retry */ }
      await sleep(250)
    }
    if (!version) throw new Error('Edge 调试端口未就绪')
    const created = await fetch(`http://127.0.0.1:${PORT}/json/new?${encodeURIComponent('about:blank')}`, { method: 'PUT' })
    const target = await created.json()
    cdp = new CDP(target.webSocketDebuggerUrl)
    await cdp.open()
    await cdp.send('Page.enable')
    await cdp.send('Runtime.enable')
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: 1024, height: 768, deviceScaleFactor: 1, mobile: false })
    await cdp.send('Page.navigate', { url: `${ADMIN}/login` })
    await waitFor(() => evaluate(`document.readyState === 'complete'`), 30000, '管理端登录页')
    await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(cashierToken)})`)
    await cdp.send('Page.navigate', { url: `${ADMIN}/pos/receipt/${orderId}` })
    await waitFor(() => evaluate(`!!document.querySelector('[data-testid="pos-receipt-sheet"]')`), 30000, '小票页')
    await evaluate(`document.querySelector('[data-testid="pos-receipt-print-btn"]').click()`)
    await waitFor(() => evaluate(`((document.querySelector('[data-testid="pos-receipt-seq"]') || {}).textContent || '').includes('第 1 次')`),
      15000, '页脚刷新为第 1 次打印')
    const seqText = await evaluate(`(document.querySelector('[data-testid="pos-receipt-seq"]') || {}).textContent || ''`)
    const printLogs = Number(mysql(`SELECT COUNT(*) FROM operation_log WHERE store_id=${STORE_ID} AND object_id=${orderId} AND action='打印小票'`))
    check('步骤5 小票页脚为「第 1 次打印」', String(seqText).trim(), String(seqText).includes('第 1 次'))
    check('步骤5 操作日志有「打印小票」', `logs=${printLogs}`, printLogs === 1)
  } finally {
    if (cdp) cdp.close()
    edge.kill()
    await sleep(300)
    await rm(profile, { recursive: true, force: true }).catch(() => {})
  }
  check('步骤5 结算后桌台=4（待清台）', `table=${tableStatusAfter}`, tableStatusAfter === 4)
  record(5, `发起结账→现金结算（应收 ¥${payAmount}）→点击打印小票；桌台 status=4`, Date.now() - t)

  // ---------- 步骤 6 ----------
  t = Date.now()
  const after = await api('/api/admin/report/summary', { token: managerToken })
  if (after.json?.code !== 0) throw new Error(`报表失败: ${JSON.stringify(after.json)}`)
  const ordersDelta = Number(after.json.data.kpi.orderCount) - baseOrders
  const grossDelta = Number(after.json.data.kpi.grossRevenue) - baseGross
  check('步骤6 报表订单量 +1', `${baseOrders} → ${after.json.data.kpi.orderCount}`, ordersDelta === 1)
  check('步骤6 报表营业额 +本单应收', `${baseGross} → ${after.json.data.kpi.grossRevenue}（差 ${grossDelta.toFixed(2)}）`,
    Math.abs(grossDelta - payAmount) < 0.005)
  record(6, `报表：订单量 ${baseOrders}→${after.json.data.kpi.orderCount}，营业额 ${baseGross}→${after.json.data.kpi.grossRevenue}`, Date.now() - t)

  ws.close()
  const total = Date.now() - startedAt
  console.log('')
  console.log(`[总耗时] ${(total / 1000).toFixed(1)} 秒（${total} ms）；阈值 300000 ms`)
  check('六步总耗时 ≤300 秒', `${(total / 1000).toFixed(1)}s`, total <= 300000)
  const passed = steps.length
  console.log(`[步骤数] ${passed}；失败断言 ${failures.length}`)
  if (failures.length) console.log(`失败项：${failures.join('；')}`)
  console.log(`[新增数据] 门店 T${suffix}；桌台 ${tableNo}；菜品 ${dishId}/规格 ${skuId}；订单 ${orderNo}`)
  process.exit(failures.length === 0 ? 0 : 1)
}

main().catch((error) => {
  console.error(`脚本异常：${error.stack || error.message}`)
  process.exit(2)
})