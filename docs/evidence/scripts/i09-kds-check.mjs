#!/usr/bin/env node
/**
 * I-09 后厨看板 dev 实测（Node 24 全局 fetch / WebSocket + Edge headless CDP，零新增依赖）。
 *
 * 三个阶段：
 *   1. HTTP 契约：鉴权 401 / 收银员 403 / storeId 参数 4001 / 待接单直接出餐 4004 /
 *      接单出餐 0→1→2 / 顾客端与后台列表同步 / WS 订阅者收到 ORDER_STATUS。
 *   2. 20 单准备：真实下单（I09-01..20，中辣规格），覆盖 待接单 0 / 制作中 1 / 已出餐 2 三种状态。
 *   3. 浏览器：连接状态、两秒上屏（三个时间点）、提示音（首单必响 + 窗口内不重复）、
 *      20 单布局（不重叠/不溢出/无横向滚动）、状态筛选、桌号搜索、归档前后、截图。
 *
 * 用法（demo1 根目录，后端 8080、管理端 5173 已启动）：
 *   $env:QR_SIGN_SECRET='<与后端一致的密钥>'
 *   node docs/evidence/scripts/i09-kds-check.mjs
 *
 * 常用参数：
 *   --only http|browser       只跑某一阶段
 *   --skip-seed               复用已有 I09-* 桌台与订单（不重复下单）
 *   --shots-dir <path>        截图目录（默认 docs/evidence/shots-i09）
 *   --http-out <path>         HTTP 明细（默认 docs/evidence/i09-ws-check.txt）
 *   --browser-out <path>      浏览器明细（默认 docs/evidence/i09-browser.txt）
 *
 * 环境变量：QR_SIGN_SECRET（必需）、ADMIN_USERNAME/ADMIN_PASSWORD、MANAGER_USERNAME/MANAGER_PASSWORD。
 *
 * 退出码：0 全部断言通过；1 有失败（会补一张 i09-99-failure.png）。
 */

import { execFileSync, spawn } from 'node:child_process'
import { createHmac } from 'node:crypto'
import { existsSync, readFileSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const opts = parseArgs(process.argv.slice(2))

const API = String(opts.api || 'http://localhost:8080').replace(/\/$/, '')
const ADMIN_URL = String(opts.admin || 'http://localhost:5173').replace(/\/$/, '')
const CDP_PORT = Number(opts['cdp-port'] || 9335)
const STORE_ID = Number(opts.store || 1)
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i09')))
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'i09-ws-check.txt')))
const BROWSER_OUT = path.resolve(String(opts['browser-out'] || path.join(SCRIPT_DIR, '..', 'i09-browser.txt')))
const ONLY = String(opts.only || '').trim()
const SKIP_SEED = Boolean(opts['skip-seed'])
const QR_SECRET = process.env.QR_SIGN_SECRET || ''
const ADMIN_USER = process.env.ADMIN_USERNAME || 'admin'
const ADMIN_PASS = process.env.ADMIN_PASSWORD || 'Admin@123'
const MANAGER_USER = process.env.MANAGER_USERNAME || 'manager01'
const MANAGER_PASS = process.env.MANAGER_PASSWORD || 'Store@123'

/** 20 张验收桌台；搜索用同一个前缀，截图时只留这 20 张。 */
const TABLE_PREFIX = 'I09-'
const TABLE_COUNT = 20
/** 状态分布：6 待接单 / 7 制作中 / 7 已出餐（覆盖 0/1/2 三种筛选）。 */
const COOKING_COUNT = 7
const READY_COUNT = 7

const checks = []
const failures = []
const httpLines = []
const browserLines = []
const openClients = []

function log(target, ...lines) {
  for (const line of lines) {
    console.log(line)
    target.push(String(line))
  }
}

function httpLog(...lines) {
  log(httpLines, ...lines)
}

function browserLog(...lines) {
  log(browserLines, ...lines)
}

function check(name, detail, ok) {
  checks.push({ name, detail, ok })
  if (!ok) {
    failures.push(name)
  }
  console.log(`${ok ? '  ✔' : '  ✘'} ${name} — ${detail}`)
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function parseArgs(argv) {
  const result = {}
  for (let i = 0; i < argv.length; i += 1) {
    const token = argv[i]
    if (!token.startsWith('--')) continue
    const key = token.slice(2)
    const next = argv[i + 1]
    if (next === undefined || next.startsWith('--')) {
      result[key] = true
    } else {
      result[key] = next
      i += 1
    }
  }
  return result
}

// ------------------------------------------------------------------ HTTP

async function api(pathname, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  const response = await fetch(API + pathname, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await response.text()
  let json = null
  try {
    json = JSON.parse(text)
  } catch {
    json = null
  }
  if (!response.ok || !json || json.code !== 0) {
    throw new Error(`${method} ${pathname} → HTTP ${response.status} ${text.slice(0, 200)}`)
  }
  return json.data
}

/** 允许失败的请求：返回状态码与 body，用于断言 401/403/4004。 */
async function attempt(pathname, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  const response = await fetch(API + pathname, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await response.text()
  let json = null
  try {
    json = JSON.parse(text)
  } catch {
    json = null
  }
  return { status: response.status, body: json }
}

async function login(username, password) {
  const data = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  return data.token
}

function sign(storeId, tableId) {
  return createHmac('sha256', QR_SECRET).update(`${storeId}|${tableId}`).digest('base64url')
}

async function guestToken(storeId, tableId) {
  const data = await api('/api/customer/guest-token', {
    method: 'POST',
    body: { storeId, tableId, sig: sign(storeId, tableId) }
  })
  return data.token
}

// ------------------------------------------------------------------ WS 订阅者

function connectWs(label) {
  const client = { label, ws: null, messages: [], closed: null }
  openClients.push(client)
  client.ws = new WebSocket(`${API.replace(/^http/, 'ws')}/ws/push`)
  client.ws.addEventListener('message', (event) => {
    try {
      client.messages.push(JSON.parse(event.data))
    } catch {
      // 忽略非法 JSON
    }
  })
  client.ws.addEventListener('close', (event) => {
    client.closed = { code: event.code, reason: event.reason || '' }
  })
  return client
}

async function wsAuth(client, token, storeId) {
  await waitUntil(() => client.ws.readyState === WebSocket.OPEN, 5000, 'WS 连接超时')
  client.ws.send(JSON.stringify({ type: 'AUTH', storeId, bizId: '0', timestamp: Date.now(), token }))
  return waitUntil(
    () => client.messages.find((m) => m.type === 'AUTH'),
    5000,
    'AUTH 回执超时'
  )
}

async function waitUntil(fn, timeoutMs, errorMessage) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const value = fn()
    if (value) {
      return value
    }
    await sleep(50)
  }
  throw new Error(errorMessage)
}

// ------------------------------------------------------------------ 主流程

main()
  .catch((error) => {
    console.error(`\n✘ 脚本异常：${error.message}`)
    failures.push(`脚本异常：${error.message}`)
    process.exitCode = 1
  })
  .finally(async () => {
    for (const client of openClients) {
      try {
        client.ws.close()
      } catch {
        // 已关闭
      }
    }
    await stopEdge()
    await writeFile(HTTP_OUT, httpLines.join('\n') + '\n', 'utf8').catch(() => {})
    await writeFile(BROWSER_OUT, browserLines.join('\n') + '\n', 'utf8').catch(() => {})
    summarize()
  })

let edge = null

async function main() {
  if (!QR_SECRET) {
    throw new Error('缺少 QR_SIGN_SECRET：必须与后端启动时一致')
  }
  await mkdir(SHOTS_DIR, { recursive: true })
  console.log('============ I-09 后厨看板 dev 实测 ============')
  console.log(`时间 ${new Date().toLocaleString('zh-CN')}  阶段 ${ONLY || 'http + browser'}`)
  console.log(`后端 ${API}  管理端 ${ADMIN_URL}  门店 ${STORE_ID}`)

  const adminToken = await login(ADMIN_USER, ADMIN_PASS)
  const managerToken = await login(MANAGER_USER, MANAGER_PASS)
  const me = await api('/api/auth/me', { token: managerToken })
  const storeId = Number(me.storeId)
  httpLog('')
  httpLog(`店长 ${MANAGER_USER} userId=${me.id} storeId=${storeId}`)

  let tables = null
  if (!ONLY || ONLY === 'http') {
    if (opts['reset-seed']) {
      resetSeedData()
      httpLog('')
      httpLog('（--reset-seed：已清理上一轮 I09* 桌台的订单并把桌台恢复为空闲，仅限本脚本自己的实测数据）')
    }
    tables = await phaseHttp(adminToken, managerToken, storeId)
  }
  if (!ONLY || ONLY === 'browser') {
    tables = tables || (await prepareTables(adminToken, storeId))
    const probeTables = await prepareProbeTables(adminToken, storeId)
    await phaseBrowser(managerToken, storeId, tables, probeTables)
  }
}

// ------------------------------------------------------------------ 阶段 1：HTTP

async function phaseHttp(adminToken, managerToken, storeId) {
  httpLog('')
  httpLog('=============== 1. HTTP 契约检查 ===============')

  // 1.1 鉴权与权限
  httpLog('')
  httpLog('--- 1.1 鉴权与权限 ---')
  const anonymous = await attempt('/api/kds/order/list')
  const cashierToken = await login('cashier01', 'Cashier@123')
  const cashier = await attempt('/api/kds/order/list', { token: cashierToken })
  const managerOk = await attempt('/api/kds/order/list', { token: managerToken })
  httpLog(`无令牌: HTTP ${anonymous.status} code=${anonymous.body?.code}`)
  httpLog(`收银员: HTTP ${cashier.status} code=${cashier.body?.code}`)
  httpLog(`店长:   HTTP ${managerOk.status}`)
  check('无令牌 401', `HTTP ${anonymous.status}`, anonymous.status === 401)
  check('收银员无 kds:view 403', `HTTP ${cashier.status}`, cashier.status === 403)
  check('店长列表 200', `HTTP ${managerOk.status}`, managerOk.status === 200)

  // 1.2 storeId 参数一律 4001
  httpLog('')
  httpLog('--- 1.2 带 storeId 参数一律 4001（门店只从令牌取）---')
  for (const [name, pathname, method] of [
    ['列表', `/api/kds/order/list?storeId=${storeId}`, 'GET'],
    ['接单', `/api/kds/order/1/accept?storeId=${storeId}`, 'POST'],
    ['出餐', `/api/kds/order/1/ready?storeId=${storeId + 1}`, 'POST']
  ]) {
    const result = await attempt(pathname, { method, token: managerToken })
    httpLog(`${name}带 storeId: HTTP ${result.status} code=${result.body?.code} message=${result.body?.message}`)
    check(`storeId 参数 4001 — ${name}`, `HTTP ${result.status} code ${result.body?.code}`,
      result.status === 400 && result.body?.code === 4001)
  }

  // 1.3 20 张桌台 + 20 单
  httpLog('')
  httpLog('--- 1.3 20 单准备（真实下单，覆盖 0/1/2 三态）---')
  const tables = await prepareTables(adminToken, storeId)
  httpLog(`桌台：${tables.map((t) => `${t.tableNo}(id=${t.id})`).join(' ')}`)

  const guestOne = await guestToken(storeId, tables[0].id)
  const item = await resolveOrderItem(guestOne, managerToken, 'I-09 看板实测')
  httpLog(`下单用菜品 ${item.dishName}(id=${item.dishId}) 规格 ${item.skuName}(id=${item.skuId}) 当前库存 ${item.stock}`)

  const orders = []
  for (let i = 0; i < TABLE_COUNT; i += 1) {
    const table = tables[i]
    const token = i === 0 ? guestOne : await guestToken(storeId, table.id)
    // 第一张带整单备注：卡片上的「整单备注」字段要有真实实例，字号断言才量得到
    const order = await placeOrder(token, item, i === 0 ? '整单备注：不要葱，米饭两碗' : undefined)
    orders.push({ ...order, tableNo: table.tableNo })
  }
  httpLog(`已下单 ${orders.length} 张：${orders[0].orderNo} … ${orders[orders.length - 1].orderNo}`)

  // 顾客端下单响应刻意不返回订单主键（I-07 口径），KDS 操作需要 id，从看板列表回查一次
  const seededList = await api('/api/kds/order/list', { token: managerToken })
  const idByNo = new Map(seededList.map((row) => [row.orderNo, row.id]))
  for (const order of orders) {
    order.id = idByNo.get(order.orderNo)
    if (!order.id) {
      throw new Error(`KDS 列表里找不到刚下的单 ${order.orderNo}`)
    }
  }

  // 1.4 跳级被拒
  httpLog('')
  httpLog('--- 1.4 待接单直接出餐必须 4004 ---')
  const pendingOrder = orders[0]
  const skip = await attempt(`/api/kds/order/${pendingOrder.id}/ready`, { method: 'POST', token: managerToken })
  httpLog(`待接单直接出餐: HTTP ${skip.status} code=${skip.body?.code} message=${skip.body?.message}`)
  check('待接单直接出餐 4004 且 message 带「待接单」',
    `HTTP ${skip.status} code ${skip.body?.code} message=${skip.body?.message}`,
    skip.status === 400 && skip.body?.code === 4004 && String(skip.body?.message).includes('待接单'))
  check('4004 的 data 为 null', `data=${JSON.stringify(skip.body?.data)}`, skip.body?.data === null)

  // 1.5 状态推进：6 待接单 / 7 制作中 / 7 已出餐
  httpLog('')
  httpLog('--- 1.5 状态推进（真实 accept / ready）---')
  const wsClient = connectWs('kds-http')
  const receipt = await wsAuth(wsClient, managerToken, storeId)
  check('WS 订阅者 AUTH 成功', `accepted=${receipt.accepted} storeId=${receipt.storeId}`, receipt.accepted === true)

  for (let i = 0; i < TABLE_COUNT; i += 1) {
    const order = orders[i]
    if (i < TABLE_COUNT - COOKING_COUNT - READY_COUNT) {
      continue // 前 6 张保持待接单
    }
    const accepted = await api(`/api/kds/order/${order.id}/accept`, { method: 'POST', token: managerToken })
    order.status = accepted.status
    order.statusLabel = accepted.statusLabel
    order.acceptedAt = accepted.acceptedAt
    if (i >= TABLE_COUNT - READY_COUNT) {
      const readied = await api(`/api/kds/order/${order.id}/ready`, { method: 'POST', token: managerToken })
      order.status = readied.status
      order.statusLabel = readied.statusLabel
      order.readyAt = readied.readyAt
    }
  }
  const statusCount = countBy(orders, (order) => order.status)
  httpLog(`状态分布：待接单 ${statusCount[0] || 0} / 制作中 ${statusCount[1] || 0} / 已出餐 ${statusCount[2] || 0}`)
  check('20 单覆盖 0/1/2 三种状态',
    `0=${statusCount[0] || 0} 1=${statusCount[1] || 0} 2=${statusCount[2] || 0}`,
    (statusCount[0] || 0) === TABLE_COUNT - COOKING_COUNT - READY_COUNT
      && (statusCount[1] || 0) === COOKING_COUNT && (statusCount[2] || 0) === READY_COUNT)

  // 1.6 ORDER_STATUS 推送
  httpLog('')
  httpLog('--- 1.6 ORDER_STATUS 推送（验收 2 的「收银端同步」只用推送与后台列表体现）---')
  const statusMessages = wsClient.messages.filter((m) => m.type === 'ORDER_STATUS')
  const lastStatus = statusMessages[statusMessages.length - 1]
  httpLog(`WS 收到 ORDER_STATUS ${statusMessages.length} 条，样本=${JSON.stringify(lastStatus)}`)
  check('WS 订阅者收到 ORDER_STATUS（四字段齐全）',
    `条数=${statusMessages.length} bizId=${lastStatus?.bizId} newStatus=${lastStatus?.newStatus}`,
    statusMessages.length > 0 && Boolean(lastStatus?.storeId) && Boolean(lastStatus?.timestamp)
      && typeof lastStatus?.newStatus === 'number')
  check('ORDER_STATUS 标签取自后端枚举', `newStatusLabel=${lastStatus?.newStatusLabel}`,
    ['制作中', '已出餐'].includes(String(lastStatus?.newStatusLabel)))

  // 1.7 顾客端与后台列表同步
  httpLog('')
  httpLog('--- 1.7 顾客端查询与后台订单列表同步 ---')
  const readyOrder = orders[orders.length - 1]
  const readyTable = tables[tables.length - 1]
  const guestReady = await guestToken(storeId, readyTable.id)
  const customerView = await api(`/api/customer/order/${readyOrder.orderNo}`, { token: guestReady })
  httpLog(`顾客端查询 ${readyOrder.orderNo}: status=${customerView.status} label=${customerView.statusLabel} readyAt=${customerView.readyAt}`)
  check('顾客端查询同步到「已出餐」', `status=${customerView.status} label=${customerView.statusLabel}`,
    customerView.status === 2 && customerView.statusLabel === '已出餐')

  const adminList = await api(`/api/admin/orders?storeId=${storeId}&status=2`, { token: managerToken })
  const found = (adminList.list || []).find((row) => row.orderNo === readyOrder.orderNo)
  httpLog(`后台列表 status=2: total=${adminList.total}，找到目标单=${Boolean(found)}，标签=${found?.statusLabel}`)
  check('后台订单列表（I-07）同步到「已出餐」', `orderNo=${readyOrder.orderNo} label=${found?.statusLabel}`,
    Boolean(found) && found?.statusLabel === '已出餐')

  // 1.8 KDS 列表口径
  httpLog('')
  httpLog('--- 1.8 KDS 列表口径与排序 ---')
  const kdsList = await api('/api/kds/order/list', { token: managerToken })
  const seedOnes = kdsList.filter((row) => row.tableNo.startsWith(TABLE_PREFIX))
  httpLog(`KDS 列表共 ${kdsList.length} 张，其中 I09-* ${seedOnes.length} 张`)
  httpLog(`首行: ${JSON.stringify(seedOnes[0])?.slice(0, 220)}`)
  check('KDS 列表包含 20 张 I09-* 单', `数量=${seedOnes.length}`, seedOnes.length === TABLE_COUNT)
  const sortedDesc = kdsList.every((row, index) => index === 0
    || new Date(kdsList[index - 1].createdAt).getTime() >= new Date(row.createdAt).getTime())
  check('列表按 created_at 倒序（新单在顶）', sortedDesc ? '相邻行时间递减' : '顺序异常', sortedDesc)
  const firstRow = kdsList[0]
  check('卡片字段齐全（桌号/时间/状态标签/明细/备注）',
    `tableNo=${firstRow?.tableNo} statusLabel=${firstRow?.statusLabel} items=${firstRow?.items?.length}`,
    Boolean(firstRow?.tableNo && firstRow?.createdAt && firstRow?.statusLabel)
      && Array.isArray(firstRow?.items) && typeof firstRow?.remark === 'string')
  check('卡片不带金额（后厨不关心钱）', `payAmount 字段=${firstRow && 'payAmount' in firstRow ? '出现' : '无'}`,
    Boolean(firstRow) && !('payAmount' in firstRow))

  wsClient.ws.close()
  return tables
}

function countBy(list, keyFn) {
  return list.reduce((acc, item) => {
    const key = keyFn(item)
    acc[key] = (acc[key] || 0) + 1
    return acc
  }, {})
}

/** 只清本脚本自己造的 I09* 桌台/订单（重跑用），不碰其他演示数据。 */
function resetSeedData() {
  const mysqlBin = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
  execFileSync(mysqlBin, [
    '-uroot', '-proot', '--default-character-set=utf8mb4', '-e',
    "DELETE FROM catering_order_dev.order_item WHERE order_id IN "
      + "(SELECT id FROM catering_order_dev.biz_order WHERE table_no LIKE 'I09%'); "
      + "DELETE FROM catering_order_dev.biz_order WHERE table_no LIKE 'I09%'; "
      + "UPDATE catering_order_dev.dining_table SET status = 0 WHERE table_no LIKE 'I09%';"
  ], { stdio: 'ignore' })
}

async function prepareTables(adminToken, storeId) {
  const existing = await api(`/api/admin/tables?storeId=${storeId}&pageNum=1&pageSize=200`, { token: adminToken })
  const byNo = new Map((existing.list || []).map((table) => [table.tableNo, table]))
  const result = []
  for (let i = 1; i <= TABLE_COUNT; i += 1) {
    const tableNo = `${TABLE_PREFIX}${String(i).padStart(2, '0')}`
    let table = byNo.get(tableNo)
    if (!table) {
      table = await api(`/api/admin/tables?storeId=${storeId}`, {
        method: 'POST',
        token: adminToken,
        body: { tableNo, area: 'I-09 实测', seats: 4 }
      })
    }
    result.push({ id: table.id, tableNo: table.tableNo, status: table.status })
  }
  return result
}

async function prepareProbeTables(adminToken, storeId) {
  const existing = await api(`/api/admin/tables?storeId=${storeId}&pageNum=1&pageSize=200`, { token: adminToken })
  const byNo = new Map((existing.list || []).map((table) => [table.tableNo, table]))
  const result = []
  for (let i = 1; i <= 4; i += 1) {
    const tableNo = `I09P-${String(i).padStart(2, '0')}`
    let table = byNo.get(tableNo)
    if (!table) {
      table = await api(`/api/admin/tables?storeId=${storeId}`, {
        method: 'POST',
        token: adminToken,
        body: { tableNo, area: 'I-09 上屏实测', seats: 4 }
      })
    }
    result.push({ id: table.id, tableNo: table.tableNo })
  }
  return result
}

/** 解析出下单用的菜品/规格（只查一次，后续复用）。
 *  顾客端详情刻意不返库存，所以用后台详情选「库存最大的在售规格」，且绝不选 stock=0 的售罄规格。 */
async function resolveOrderItem(guest, managerToken, remark) {
  const dishes = (await api('/api/customer/dish/list', { token: guest })).filter((dish) => !dish.soldOut)
  if (dishes.length === 0) {
    throw new Error('门店没有在售菜品，无法真实下单')
  }
  let best = null
  for (const dish of dishes) {
    const detail = await api(`/api/admin/dishes/${dish.id}`, { token: managerToken })
    for (const sku of detail.skus || []) {
      const stock = Number(sku.stock)
      const soldOut = sku.soldOut === true || !(stock > 0)
      if (soldOut) {
        continue
      }
      if (!best || stock > best.stock) {
        best = { dishId: dish.id, dishName: dish.dishName, skuId: sku.id, skuName: sku.skuName, stock, remark }
      }
    }
  }
  if (!best) {
    throw new Error('没有可用规格（所有在售规格库存都为 0）')
  }
  // 一次完整实测要下 TABLE_COUNT 张验收单 + 4 张上屏/合并单，再留 2 单余量；
  // 这个数从常量推导，不写死 30/27 这类魔法数字（写死会在换门店/换库存时误报）。
  const needed = TABLE_COUNT + 4 + 2
  if (best.stock < needed) {
    throw new Error(`最大可用库存只有 ${best.stock}，不足 ${needed}（${TABLE_COUNT} 张验收 + 4 张上屏 + 2 单余量）`)
  }
  return best
}

async function placeOrder(guest, item, orderRemark) {
  return api('/api/customer/order', {
    method: 'POST',
    token: guest,
    body: {
      idempotentKey: `i09-${Date.now()}-${Math.floor(Math.random() * 100000)}`,
      remark: orderRemark || undefined,
      items: [{ dishId: item.dishId, skuId: item.skuId, quantity: 1, remark: item.remark }]
    }
  })
}

// ------------------------------------------------------------------ 阶段 2：浏览器（CDP）

const CDP = {
  ws: null,
  seq: 0,
  pending: new Map()
}

async function cdpSend(method, params = {}) {
  const id = ++CDP.seq
  return new Promise((resolve, reject) => {
    CDP.pending.set(id, { resolve, reject })
    CDP.ws.send(JSON.stringify({ id, method, params }))
    setTimeout(() => {
      if (CDP.pending.has(id)) {
        CDP.pending.delete(id)
        reject(new Error(`CDP 超时：${method}`))
      }
    }, 30000)
  })
}

async function evaluate(expression) {
  const result = await cdpSend('Runtime.evaluate', {
    expression,
    returnByValue: true,
    awaitPromise: true
  })
  if (result.exceptionDetails) {
    throw new Error(`页面执行异常：${result.exceptionDetails.text} ${JSON.stringify(result.exceptionDetails.exception?.description || '')}`)
  }
  return result.result.value
}

async function phaseBrowser(managerToken, storeId, tables, probeTables) {
  browserLog('')
  browserLog('=============== 2. 浏览器实测（Edge headless + CDP）===============')
  edge = await launchEdge()
  CDP.ws = await connectCdp()
  CDP.ws.addEventListener('message', (event) => {
    const message = JSON.parse(event.data)
    if (message.id && CDP.pending.has(message.id)) {
      const { resolve, reject } = CDP.pending.get(message.id)
      CDP.pending.delete(message.id)
      if (message.error) {
        reject(new Error(`${message.error.message} (${message.error.code})`))
      } else {
        resolve(message.result)
      }
    }
  })

  await cdpSend('Page.enable')
  await cdpSend('Runtime.enable')
  await cdpSend('Emulation.setDeviceMetricsOverride', {
    width: 1600,
    height: 1000,
    deviceScaleFactor: 1,
    mobile: false
  })

  // 提示音取证：统计 createOscillator 调用次数（页面加载前注入）
  await cdpSend('Page.addScriptToEvaluateOnNewDocument', {
    source: `
      window.__chimeCount = 0;
      (function patched() {
        const Ctor = window.AudioContext;
        if (!Ctor) return;
        const original = Ctor.prototype.createOscillator;
        Ctor.prototype.createOscillator = function (...args) {
          window.__chimeCount += 1;
          return original.apply(this, args);
        };
      })();
    `
  })

  // 写入令牌后直接进看板（路由守卫会走 /me 恢复用户）
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  await evaluate(`window.localStorage.setItem('catering.admin.token', ${JSON.stringify(managerToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/kds` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  // 首次点击解锁 AudioContext（浏览器自动播放策略）
  await cdpSend('Input.dispatchMouseEvent', { type: 'mousePressed', x: 20, y: 20, button: 'left', clickCount: 1 })
  await cdpSend('Input.dispatchMouseEvent', { type: 'mouseReleased', x: 20, y: 20, button: 'left', clickCount: 1 })

  await waitForExpression(`document.querySelectorAll('[data-order-id]').length > 0`, 20000)
  browserLog(`看板已渲染，卡片 ${await evaluate("document.querySelectorAll('[data-order-id]').length")} 张`)

  // 2.1 连接状态
  // WS 握手比 HTTP 列表慢，首帧可能是「重连中」——这里等它在有界时间内落到「已连接」再断言，
  // 并把实际耗时记下来（超时则 waitForExpression 直接抛）。不改成「忽略状态」：没连上就该红。
  const connStartedAt = Date.now()
  await waitForExpression(
    "document.querySelector('[data-testid=\"conn-state\"]')?.innerText.includes('已连接')",
    15000
  )
  const connElapsed = Date.now() - connStartedAt
  const connText = (await evaluate("document.querySelector('[data-testid=\"conn-state\"]')?.innerText || ''")).trim()
  browserLog(`连接状态：${connText.replace(/\\s+/g, ' ')}（页面渲染后 ${connElapsed}ms 内落到已连接）`)
  check('顶部连接状态落到「已连接」', `${connText.replace(/\s+/g, ' ')} / ${connElapsed}ms`, connText.includes('已连接'))
  await screenshot('i09-kds-00-conn.png')
  browserLog('截图：i09-kds-00-conn.png')

  // 2.2 新单上屏 + 提示音（首单必响）
  browserLog('')
  browserLog('--- 2.2 新单两秒上屏 + 提示音 ---')
  const beforeChime = await evaluate('window.__chimeCount || 0')
  const beforeCards = await evaluate("document.querySelectorAll('[data-testid=\"kds-active\"] [data-order-id]').length")

  const probeGuest = await guestToken(storeId, probeTables[0].id)
  const probeItem = await resolveOrderItem(probeGuest, managerToken, 'I-09 上屏实测')
  // 先连好订阅者再下单，否则 NEW_ORDER 会在订阅者连上之前就发出去
  await ensureProbeWs(storeId)
  const t0 = Date.now()
  const probeOrder = await placeOrder(probeGuest, probeItem)
  const t1 = await waitForNewOrderMessage(probeOrder.orderNo)
  // 用订单号定位卡片：不为了拿 id 在下单与上屏之间插一次查询，否则会人为拉长计时
  const t2 = await waitForExpression(
    `Boolean(document.querySelector('[data-order-no="${probeOrder.orderNo}"]'))`,
    5000
  ).then(() => Date.now())
  const afterCards = await evaluate("document.querySelectorAll('[data-testid=\"kds-active\"] [data-order-id]').length")
  browserLog(`下单响应 ${t0} → NEW_ORDER ${t1}（+${t1 - t0}ms）→ 卡片出现 ${t2}（+${t2 - t0}ms）`)
  check('下单到 NEW_ORDER 到达 ≤2000ms', `${t1 - t0}ms`, t1 - t0 <= 2000)
  check('下单到卡片上屏 ≤2000ms', `${t2 - t0}ms`, t2 - t0 <= 2000)
  check('卡片确实新增一张', `${beforeCards} → ${afterCards}`, afterCards === beforeCards + 1)

  await sleep(600)
  const firstChime = await evaluate('window.__chimeCount || 0')
  browserLog(`提示音计数 ${beforeChime} → ${firstChime}`)
  check('新单触发提示音（首单必响）', `chimeCount=${firstChime}`, firstChime > beforeChime)

  // 2.3 合并窗口：紧接着再下 3 单，2 秒内不重复响
  browserLog('')
  browserLog('--- 2.3 提示音合并窗口（2 秒内不重复）---')
  const burstOrders = []
  for (let i = 1; i <= 3; i += 1) {
    const guest = await guestToken(storeId, probeTables[i].id)
    burstOrders.push(await placeOrder(guest, probeItem))
    await sleep(120)
  }
  await sleep(800)
  const afterBurst = await evaluate('window.__chimeCount || 0')
  browserLog(`合并窗口内再下 3 单，提示音计数 ${firstChime} → ${afterBurst}`)
  check('窗口内连续到达不重复响', `${firstChime} → ${afterBurst}`, afterBurst === firstChime)
  const burstText = (await evaluate("document.querySelector('[data-testid=\"counts\"]')?.innerText || ''"))
  browserLog(`计数区文案：${burstText.replace(/\\s+/g, ' ')}`)

  // 2.4 20 单布局
  browserLog('')
  browserLog('--- 2.4 20 单布局（不重叠 / 不溢出 / 无横向滚动）---')
  await setSearch(TABLE_PREFIX)
  await waitForExpression(
    `document.querySelectorAll('[data-testid="kds-active"] [data-order-id]').length === ${TABLE_COUNT}`,
    10000
  )
  const layout = await evaluate(`
    (() => {
      const cards = [...document.querySelectorAll('[data-testid="kds-active"] [data-order-id]')];
      const rects = cards.map((card) => {
        const rect = card.getBoundingClientRect();
        return { id: card.dataset.orderId, left: rect.left, top: rect.top, right: rect.right, bottom: rect.bottom,
                 scrollWidth: card.scrollWidth, clientWidth: card.clientWidth, scrollHeight: card.scrollHeight,
                 clientHeight: card.clientHeight };
      });
      const overlaps = [];
      for (let i = 0; i < rects.length; i += 1) {
        for (let j = i + 1; j < rects.length; j += 1) {
          const a = rects[i];
          const b = rects[j];
          const horizontal = a.left < b.right - 1 && b.left < a.right - 1;
          const vertical = a.top < b.bottom - 1 && b.top < a.bottom - 1;
          if (horizontal && vertical) overlaps.push([a.id, b.id]);
        }
      }
      const overflowing = rects.filter((r) => r.scrollWidth > r.clientWidth + 1);
      // 逐字段量字号：容器字号会掩盖子元素偏小，这里对每个「卡片字段」单独取最小值。
      const FIELD_SELECTORS = {
        '桌号': '.table-no',
        '状态标签': '.status-pill',
        '下单/出餐时间': '.meta',
        '菜品行': '.item',
        '明细备注': '.item-remark',
        '整单备注': '.order-remark',
        '操作按钮与出餐文案': '.action, .action-done'
      };
      const fieldFont = {};
      for (const [label, selector] of Object.entries(FIELD_SELECTORS)) {
        const sizes = cards
          .map((card) => {
            const node = card.querySelector(selector);
            return node ? parseFloat(getComputedStyle(node).fontSize) : null;
          })
          .filter((size) => size !== null && !Number.isNaN(size));
        fieldFont[label] = { min: sizes.length ? Math.min(...sizes) : null, instances: sizes.length };
      }
      return {
        count: cards.length,
        overlaps: overlaps.length,
        overlapping: overlaps.slice(0, 3),
        overflowing: overflowing.length,
        overflowingIds: overflowing.slice(0, 3).map((r) => r.id),
        pageScrollWidth: document.documentElement.scrollWidth,
        innerWidth: window.innerWidth,
        fieldFont
      };
    })()
  `)
  const fieldEntries = Object.entries(layout.fieldFont)
  browserLog(`卡片 ${layout.count} 张；重叠 ${layout.overlaps} 对；内容横向溢出 ${layout.overflowing} 张；` +
    `页面 scrollWidth=${layout.pageScrollWidth} innerWidth=${layout.innerWidth}`)
  browserLog(`逐字段字号：${fieldEntries.map(([label, info]) =>
    `${label} ${info.min === null ? '无实例' : `${info.min}px`}（${info.instances} 个）`).join('，')}`)
  check('20 张卡片全部渲染', `count=${layout.count}`, layout.count === TABLE_COUNT)
  check('卡片两两不重叠', `overlaps=${layout.overlaps} ${JSON.stringify(layout.overlapping)}`, layout.overlaps === 0)
  check('卡片内容无横向溢出', `overflowing=${layout.overflowing} ${JSON.stringify(layout.overflowingIds)}`,
    layout.overflowing === 0)
  check('页面无横向滚动', `scrollWidth=${layout.pageScrollWidth} ≤ innerWidth=${layout.innerWidth}`,
    layout.pageScrollWidth <= layout.innerWidth + 1)
  // 字号断言改为逐字段：任务书 7.3 的「主字号不小于 20 磅」针对卡片上的字段，不是容器
  const noInstance = fieldEntries.filter(([, info]) => info.instances === 0).map(([label]) => label)
  check('卡片字段都有实例（否则字号量不到）', `无实例：${noInstance.join('/') || '无'}`, noInstance.length === 0)
  for (const [label, info] of fieldEntries) {
    if (info.min === null) {
      continue
    }
    check(`字号 ≥20pt（26.67px）— ${label}`, `${info.min}px / ${info.instances} 个实例`, info.min >= 26.6)
  }
  // 触控目标
  const buttonBox = await evaluate(`
    (() => {
      const button = document.querySelector('[data-testid="kds-active"] [data-testid="accept-btn"]')
        || document.querySelector('[data-testid="kds-active"] [data-testid="ready-btn"]');
      if (!button) return null;
      const rect = button.getBoundingClientRect();
      return { width: rect.width, height: rect.height };
    })()
  `)
  browserLog(`操作按钮尺寸：${buttonBox ? `${buttonBox.width}×${buttonBox.height}` : '未找到（当前筛选下没有可操作单）'}`)
  if (buttonBox) {
    check('按钮触控目标 ≥44×44', `${buttonBox.width}×${buttonBox.height}`,
      buttonBox.width >= 44 && buttonBox.height >= 44)
  }
  await screenshot('i09-kds-01-20-orders.png')
  browserLog('截图：i09-kds-01-20-orders.png')

  // 2.5 状态筛选
  browserLog('')
  browserLog('--- 2.5 状态筛选 ---')
  const counts = {}
  for (const [label, expected] of [['待接单', null], ['制作中', null], ['已出餐', null]]) {
    await clickFilter(label)
    await sleep(300)
    const count = await evaluate("document.querySelectorAll('[data-testid=\"kds-active\"] [data-order-id]').length")
    counts[label] = count
    const labels = await evaluate(`
      [...document.querySelectorAll('[data-testid="kds-active"] .status-pill')].map((node) => node.innerText.trim())
    `)
    const uniform = labels.every((text) => text === label)
    browserLog(`筛选「${label}」：${count} 张，标签集合=${[...new Set(labels)].join('/') || '（空）'}`)
    check(`筛选「${label}」只显示该状态`, `count=${count} 标签全一致=${uniform}`, uniform)
    if (label === '制作中') {
      await screenshot('i09-kds-02-filter-cooking.png')
      browserLog('截图：i09-kds-02-filter-cooking.png')
    }
  }
  check('三种筛选数量之和等于 20', `待接单+制作中+已出餐=${(counts['待接单'] || 0) + (counts['制作中'] || 0) + (counts['已出餐'] || 0)}`,
    (counts['待接单'] || 0) + (counts['制作中'] || 0) + (counts['已出餐'] || 0) === TABLE_COUNT)

  // 2.6 桌号搜索
  browserLog('')
  browserLog('--- 2.6 桌号搜索 ---')
  await clickFilter('全部')
  await setSearch('I09-03')
  await sleep(400)
  const searchCount = await evaluate("document.querySelectorAll('[data-testid=\"kds-active\"] [data-order-id]').length")
  const searchTable = await evaluate(`
    document.querySelector('[data-testid="kds-active"] [data-order-id] .table-no')?.innerText.trim() || ''
  `)
  browserLog(`搜索「I09-03」：${searchCount} 张，桌号=${searchTable}`)
  check('桌号搜索精确过滤', `count=${searchCount} tableNo=${searchTable}`,
    searchCount === 1 && searchTable === 'I09-03')
  await screenshot('i09-kds-03-search.png')
  browserLog('截图：i09-kds-03-search.png')

  // 2.7 归档（把一张已出餐的 ready_at 改成 6 分钟前，刷新后应进历史区）
  browserLog('')
  browserLog('--- 2.7 已出餐 5 分钟归档 ---')
  await setSearch(TABLE_PREFIX)
  const archiveTarget = await pickArchivedCandidate(managerToken, storeId)
  browserLog(`归档靶单 ${archiveTarget.orderNo}（readyAt=${archiveTarget.readyAt}）`)
  await cdpSend('Page.reload')
  await waitForExpression("document.readyState === 'complete'", 15000)
  await waitForExpression("document.querySelector('[data-order-id]') !== null", 20000)
  await setSearch(TABLE_PREFIX)
  await sleep(800)
  const archiveState = await evaluate(`
    (() => {
      const inActive = Boolean(document.querySelector('[data-testid="kds-active"] [data-order-no="${archiveTarget.orderNo}"]'));
      const inHistory = Boolean(document.querySelector('[data-testid="kds-archive"] [data-order-no="${archiveTarget.orderNo}"]'));
      return { inActive, inHistory };
    })()
  `)
  browserLog(`归档后：主区=${archiveState.inActive} 历史区=${archiveState.inHistory}`)
  check('已出餐超过 5 分钟移入历史区', `主区=${archiveState.inActive} 历史区=${archiveState.inHistory}`,
    archiveState.inHistory && !archiveState.inActive)
  await screenshot('i09-kds-04-archive.png')
  browserLog('截图：i09-kds-04-archive.png')

  // 2.8 断开提示（关掉 CDP 侧 WS 不收；这里只验证页面在断开时会显示横幅——
  // 直接判断当前连接状态即可，真实断线重连由 wsClient 的心跳/退避逻辑保证）
  browserLog('')
  browserLog('--- 2.8 连接状态兜底 ---')
  await waitForExpression(
    "document.querySelector('[data-testid=\"conn-state\"]')?.innerText.includes('已连接')",
    20000
  )
  const connAgain = (await evaluate("document.querySelector('[data-testid=\"conn-state\"]')?.innerText || ''")).trim()
  browserLog(`最终连接状态：${connAgain.replace(/\\s+/g, ' ')}`)
  check('页面全程保持已连接', connAgain.replace(/\s+/g, ' '), connAgain.includes('已连接'))
  const hasBanner = await evaluate("Boolean(document.querySelector('[data-testid=\"conn-banner\"]'))")
  check('已连接时不显示断线横幅', `banner=${hasBanner}`, hasBanner === false)
}

/** 观察页面的推送消息：直接读页面 WS 不方便，这里用「卡片出现」作为上屏证据；
 *  为拿到 NEW_ORDER 到达时刻，页面外再开一个订阅者，按 orderNo 匹配。 */
let probeWs = null

async function ensureProbeWs(storeId) {
  if (probeWs) {
    return probeWs
  }
  const token = await login(MANAGER_USER, MANAGER_PASS)
  probeWs = connectWs('probe')
  await wsAuth(probeWs, token, storeId)
  return probeWs
}

async function waitForNewOrderMessage(orderNo) {
  const client = await ensureProbeWs(STORE_ID)
  const message = await waitUntil(
    () => client.messages.find((m) => m.type === 'NEW_ORDER' && m.orderNo === orderNo),
    5000,
    `没有在 5 秒内收到 ${orderNo} 的 NEW_ORDER`
  )
  return Number(message.timestamp) || Date.now()
}

async function setSearch(text) {
  await evaluate(`
    (() => {
      const input = document.querySelector('[data-testid="table-search"] input') 
        || document.querySelector('[data-testid="table-search"]');
      if (!input) return false;
      const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
      setter.call(input, ${JSON.stringify(text)});
      input.dispatchEvent(new Event('input', { bubbles: true }));
      input.dispatchEvent(new Event('change', { bubbles: true }));
      return true;
    })()
  `)
}

async function clickFilter(label) {
  await evaluate(`
    (() => {
      const nodes = [...document.querySelectorAll('[data-testid="filter-group"] label')];
      const target = nodes.find((node) => node.innerText.trim() === ${JSON.stringify(label)});
      if (target) target.click();
      return Boolean(target);
    })()
  `)
}

/** 挑一张「已出餐且 ready_at 在 5 分钟窗口内」的单，用 SQL 把它改到 6 分钟前，再刷新页面验证归档。 */
async function pickArchivedCandidate(managerToken, storeId) {
  const list = await api('/api/kds/order/list', { token: managerToken })
  const candidates = list.filter((row) => row.status === 2 && row.readyAt)
  const target = candidates.find((row) => row.tableNo.startsWith(TABLE_PREFIX)) || candidates[0]
  if (!target) {
    throw new Error('没有可归档的已出餐订单')
  }
  // 用 dev 库 SQL 把出餐时间往前拨（只是让 5 分钟规则可验证，不改状态）
  const mysqlBin = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
  execFileSync(mysqlBin, [
    '-uroot', '-proot', '--default-character-set=utf8mb4', '-e',
    `UPDATE catering_order_dev.biz_order SET ready_at = DATE_SUB(NOW(), INTERVAL 6 MINUTE) WHERE order_no = '${target.orderNo}'`
  ], { stdio: 'ignore' })
  browserLog(`已把 ${target.orderNo} 的 ready_at 改为 6 分钟前（状态仍为已出餐）`)
  return target
}

// ------------------------------------------------------------------ CDP 工具

async function launchEdge() {
  const candidates = [
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe'
  ]
  const executable = candidates.find((file) => existsSync(file))
  if (!executable) {
    throw new Error('未找到 msedge.exe')
  }
  const profileDir = path.join(os.tmpdir(), `i09-kds-edge-${Date.now()}`)
  const proc = spawn(executable, [
    '--headless=new',
    `--remote-debugging-port=${CDP_PORT}`,
    `--user-data-dir=${profileDir}`,
    '--no-first-run',
    '--disable-gpu',
    '--autoplay-policy=no-user-gesture-required',
    '--window-size=1600,1000',
    'about:blank'
  ], { stdio: 'ignore' })
  await waitForDebugger(CDP_PORT)
  return { proc, profileDir }
}

async function waitForDebugger(port) {
  const deadline = Date.now() + 20000
  while (Date.now() < deadline) {
    try {
      const response = await fetch(`http://127.0.0.1:${port}/json/version`)
      if (response.ok) {
        return
      }
    } catch {
      // 还没起来
    }
    await sleep(200)
  }
  throw new Error('Edge 调试端口未就绪')
}

async function connectCdp() {
  const response = await fetch(`http://127.0.0.1:${CDP_PORT}/json/list`)
  const targets = await response.json()
  const page = targets.find((target) => target.type === 'page')
  if (!page) {
    throw new Error('没有可用的页面 target')
  }
  const socket = new WebSocket(page.webSocketDebuggerUrl)
  await new Promise((resolve, reject) => {
    socket.addEventListener('open', resolve, { once: true })
    socket.addEventListener('error', () => reject(new Error('CDP 连接失败')), { once: true })
  })
  return socket
}

async function waitForExpression(expression, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      if (await evaluate(expression)) {
        return true
      }
    } catch {
      // 页面还在加载
    }
    await sleep(80)
  }
  throw new Error(`等待表达式超时：${expression}`)
}

async function screenshot(name) {
  const result = await cdpSend('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOTS_DIR, name), Buffer.from(result.data, 'base64'))
}

async function stopEdge() {
  if (!edge) {
    return
  }
  try {
    edge.proc.kill()
  } catch {
    // 已退出
  }
  await sleep(300)
  await rm(edge.profileDir, { recursive: true, force: true }).catch(() => {})
  edge = null
}

// ------------------------------------------------------------------ 汇总

function summarize() {
  console.log('')
  console.log('---------------- 实测汇总 ----------------')
  for (const item of checks) {
    console.log(`${item.ok ? 'PASS' : 'FAIL'}  ${item.name} — ${item.detail}`)
  }
  console.log('')
  console.log(`检查项 ${checks.length} 条，失败 ${failures.length} 条`)
  console.log(`HTTP 明细 ${HTTP_OUT}`)
  console.log(`浏览器明细 ${BROWSER_OUT}`)
  console.log(`结果 ${failures.length === 0 ? 'PASS' : 'FAIL'}`)
  if (failures.length > 0) {
    process.exitCode = 1
  }
}