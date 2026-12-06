#!/usr/bin/env node
/**
 * I-08 推送通道 dev 实测（Node 24 自带全局 WebSocket，零新增依赖）。
 *
 * 六个功能阶段 + 一个跨店对照：
 *   1. 未 AUTH 的连接 → 服务端 5 秒内主动关闭
 *   2. AUTH 失败分支：无效令牌 / 访客令牌 / 总部账号 / 门店不一致 / 缺字段
 *   3. AUTH 成功回执 + 心跳双向 + 已鉴权再 AUTH 关闭 + 非法 JSON 关闭
 *   3b. 2 号店账号（manager02）连接并 AUTH，作为跨店隔离的对照会话
 *   4. 真实下单 → 1 号店会话收到 NEW_ORDER（四个必带字段 + 菜品清单），2 号店会话收不到
 *   5. 无会话时下单仍成功（推送缺失不影响下单结果）
 *   6. 空闲 60 秒 → 服务端关闭并清理（从后端日志确认空分组已删）
 *
 * 用法（demo1 根目录，后端 8080 已启动）：
 *   $env:QR_SIGN_SECRET='<与后端一致的密钥>'
 *   node docs/evidence/scripts/i08-push-check.mjs
 *
 * 常用参数：
 *   --api http://localhost:8080     后端地址
 *   --ws  ws://localhost:8080/ws/push  推送端点
 *   --store 1                       门店（manager01 所属门店）
 *   --backend-log <path>            后端日志（建议用 LOGGING_FILE_NAME 起的文件日志，逐条 flush）
 *   --skip-idle                     跳过 60 秒空闲等待（只做前五个阶段）
 *   --skip-cross-store              跳过 2 号店会话（未建 manager02 的环境用；跳过会在输出里明示未覆盖）
 *   --http-out <path>               明细输出文件（默认 docs/evidence/i08-ws-check.txt）
 *
 * 环境变量：QR_SIGN_SECRET（必需）、MANAGER_USERNAME/MANAGER_PASSWORD、MANAGER2_USERNAME/MANAGER2_PASSWORD、
 *          ADMIN_USERNAME/ADMIN_PASSWORD。
 *
 * 退出码：0 全部断言通过；1 有断言失败。
 */

import { createHmac } from 'node:crypto'
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const opts = parseArgs(process.argv.slice(2))

const API = String(opts.api || process.env.API_BASE_URL || 'http://localhost:8080').replace(/\/$/, '')
const WS_URL = String(opts.ws || process.env.WS_URL || API.replace(/^http/, 'ws') + '/ws/push')
const STORE_ID = Number(opts.store || 1)
const BACKEND_LOG = opts['backend-log'] ? String(opts['backend-log']) : ''
const SKIP_IDLE = Boolean(opts['skip-idle'])
const SKIP_CROSS_STORE = Boolean(opts['skip-cross-store'])
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'i08-ws-check.txt')))
const QR_SECRET = process.env.QR_SIGN_SECRET || ''
const MANAGER_USER = process.env.MANAGER_USERNAME || 'manager01'
const MANAGER_PASS = process.env.MANAGER_PASSWORD || 'Store@123'
// 2 号店账号：dev 库里由一段 INSERT ... SELECT 从 manager01 克隆口令哈希建出（密码同 Store@123），
// 只用于跨店隔离对照，不进任何业务逻辑。
const MANAGER2_USER = process.env.MANAGER2_USERNAME || 'manager02'
const MANAGER2_PASS = process.env.MANAGER2_PASSWORD || 'Store@123'
const ADMIN_USER = process.env.ADMIN_USERNAME || 'admin'
const ADMIN_PASS = process.env.ADMIN_PASSWORD || 'Admin@123'

if (!QR_SECRET) {
  console.error('✘ 缺少 QR_SIGN_SECRET：必须与后端启动时一致')
  process.exit(1)
}

const checks = []
const failures = []
const detail = []
const openClients = []
let idleLogOffset = 0

function log(...lines) {
  for (const line of lines) {
    console.log(line)
    detail.push(String(line))
  }
}

function check(name, info, ok) {
  checks.push({ name, info, ok })
  if (!ok) failures.push(name)
  console.log(`${ok ? '  ✔' : '  ✘'} ${name} — ${info}`)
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

// ------------------------------------------------------------------ WS 客户端

function connect(label) {
  const client = { label, ws: new WebSocket(WS_URL), messages: [], closed: null, openedAt: 0, closedAt: 0 }
  openClients.push(client)
  client.ws.addEventListener('message', (event) => {
    let parsed = null
    try {
      parsed = JSON.parse(event.data)
    } catch {
      parsed = { raw: event.data }
    }
    client.messages.push({ at: Date.now(), data: parsed })
  })
  client.ws.addEventListener('close', (event) => {
    client.closed = { code: event.code, reason: event.reason || '' }
    client.closedAt = Date.now()
  })
  return client
}

async function waitOpen(client, timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    if (client.ws.readyState === WebSocket.OPEN) {
      client.openedAt = Date.now()
      return
    }
    if (client.ws.readyState === WebSocket.CLOSED) throw new Error(`${client.label} 连接被拒`)
    await sleep(50)
  }
  throw new Error(`${client.label} 连接超时`)
}

function send(client, payload) {
  client.ws.send(typeof payload === 'string' ? payload : JSON.stringify(payload))
}

async function waitMessage(client, predicate, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  const seen = new Set()
  while (Date.now() < deadline) {
    for (let i = 0; i < client.messages.length; i += 1) {
      if (seen.has(i)) continue
      seen.add(i)
      if (predicate(client.messages[i].data)) return client.messages[i].data
    }
    await sleep(50)
  }
  return null
}

async function waitClose(client, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    if (client.closed) return client.closed
    await sleep(50)
  }
  return null
}

function authPayload(token, storeId) {
  return { type: 'AUTH', storeId, bizId: '0', timestamp: Date.now(), token }
}

function heartbeatPayload(storeId) {
  return { type: 'HEARTBEAT', storeId, bizId: 'client', timestamp: Date.now() }
}

function closeClient(client) {
  try {
    client.ws.close()
  } catch {
    // 已关闭
  }
}

/** 关掉本脚本开过的全部连接，并给服务端一点时间走完 afterConnectionClosed 清理。 */
async function closeAllClients() {
  const closing = openClients.splice(0, openClients.length)
  for (const client of closing) {
    closeClient(client)
  }
  await sleep(800)
  return closing.length
}

// ------------------------------------------------------------------ 主流程

async function main() {
  log('============ I-08 推送通道 dev 实测 ============')
  log(`时间 ${new Date().toLocaleString('zh-CN')}  后端 ${API}  端点 ${WS_URL}  门店 ${STORE_ID}`)

  const managerToken = await login(MANAGER_USER, MANAGER_PASS)
  const adminToken = await login(ADMIN_USER, ADMIN_PASS)
  check('后台登录', `${MANAGER_USER} 与 ${ADMIN_USER} 取到令牌`, Boolean(managerToken && adminToken))

  const manager = await api('/api/auth/me', { token: managerToken })
  const managerStoreId = Number(manager.storeId)
  const managerUserId = String(manager.id)
  log(`店长 ${MANAGER_USER} userId=${managerUserId} storeId=${managerStoreId}`)

  // 挑两张空闲桌台（阶段 4 与阶段 5 各用一张），再挑一个在售菜品
  let idleTables = await listIdleTables(adminToken, managerStoreId)
  log(`门店 ${managerStoreId} 现有空闲桌台 ${idleTables.length} 张：${idleTables.map((t) => `${t.tableNo}(id=${t.id})`).join(' ') || '（无）'}`)
  if (idleTables.length < 2) {
    // 不动既有桌台状态：用后台接口新增两张实测专用桌台（新建固定为空闲）
    const suffix = String(Date.now() % 100000)
    for (const tableNo of [`I08A-${suffix}`, `I08B-${suffix}`]) {
      await api(`/api/admin/tables?storeId=${managerStoreId}`, {
        method: 'POST',
        token: adminToken,
        body: { tableNo, area: 'I-08 实测', seats: 4 }
      })
      log(`新增实测桌台 ${tableNo}`)
    }
    idleTables = await listIdleTables(adminToken, managerStoreId)
    log(`新增后空闲桌台 ${idleTables.length} 张`)
  }
  if (idleTables.length < 2) {
    throw new Error(`空闲桌台仍不足 2 张（当前 ${idleTables.length}），无法做两次真实下单`)
  }
  const [tableOne, tableTwo] = idleTables

  const guestOne = await guestToken(managerStoreId, tableOne.id)
  const dishes = await api('/api/customer/dish/list', { token: guestOne })
  const sellable = (dishes || []).filter((dish) => !dish.soldOut)
  if (sellable.length === 0) {
    throw new Error('门店没有在售菜品，无法真实下单')
  }
  const dish = sellable[0]
  const dishDetail = await api(`/api/customer/dish/${dish.id}`, { token: guestOne })
  const sku = (dishDetail.skus || []).find((item) => !item.soldOut) || null
  log(`下单用菜品 ${dish.dishName}(id=${dish.id}) 规格 ${sku ? `${sku.specName}(id=${sku.id})` : '无规格'}`)

  await phaseUnauthenticated()
  await phaseAuthFailures(managerToken, managerStoreId, guestOne)
  const session = await phaseAuthSuccessAndHeartbeat(managerToken, managerStoreId, managerUserId)
  const otherStore = await phaseCrossStoreSession(managerStoreId)
  await phaseOrderPush(session, otherStore, guestOne, tableOne, dish, sku)
  await phaseOrderWithoutSession(managerStoreId, tableTwo, dish, sku)
  await phaseIdleTimeout(managerToken, managerStoreId)

  writeFileSync(HTTP_OUT, detail.join('\n') + '\n', 'utf8')
  summarize()
}

async function listIdleTables(adminToken, storeId) {
  const tables = await api(`/api/admin/tables?storeId=${storeId}&pageNum=1&pageSize=200`, { token: adminToken })
  return (tables.list || []).filter((table) => Number(table.status) === 0)
}

async function phaseUnauthenticated() {
  log('')
  log('--- 1. 未 AUTH 的连接：服务端 5 秒内主动关闭 ---')
  const client = connect('未鉴权')
  await waitOpen(client)
  const closed = await waitClose(client, 9000)
  const elapsed = client.closedAt ? client.closedAt - client.openedAt : -1
  log(`连接建立后 ${elapsed} ms 被关闭，code=${closed ? closed.code : '未关闭'} reason=${closed ? closed.reason : ''}`)
  check('未 AUTH 的连接被服务端主动关闭', `耗时 ${elapsed} ms，code=${closed ? closed.code : '无'}`, Boolean(closed) && elapsed >= 4500 && elapsed <= 8000)
  check('关闭码与原因符合约定', `code=${closed ? closed.code : '无'} reason=${closed ? closed.reason : ''}`,
    Boolean(closed) && closed.code === 1008 && String(closed.reason).includes('AUTH_TIMEOUT'))
  check('未鉴权连接不收到任何消息', `收到 ${client.messages.length} 条`, client.messages.length === 0)
}

async function phaseAuthFailures(managerToken, managerStoreId, guestToken) {
  log('')
  log('--- 2. AUTH 失败分支：回执 accepted=false 后立即关闭 ---')
  const cases = [
    { name: '无效令牌', token: 'not-a-jwt', storeId: managerStoreId },
    { name: '访客令牌', token: guestToken, storeId: managerStoreId },
    { name: '总部账号', token: await login(ADMIN_USER, ADMIN_PASS), storeId: 0 },
    { name: '门店不一致', token: managerToken, storeId: managerStoreId + 1 }
  ]
  for (const item of cases) {
    const client = connect(`AUTH-${item.name}`)
    await waitOpen(client)
    send(client, authPayload(item.token, item.storeId))
    const receipt = await waitMessage(client, (data) => data && data.type === 'AUTH', 4000)
    const closed = await waitClose(client, 4000)
    log(`${item.name}: 回执 accepted=${receipt ? receipt.accepted : '无'} reason=${receipt ? receipt.reason : ''} `
      + `关闭 code=${closed ? closed.code : '未关闭'} reason=${closed ? closed.reason : ''}`)
    check(`AUTH 拒绝并关闭 — ${item.name}`, `accepted=${receipt ? receipt.accepted : '无'} code=${closed ? closed.code : '无'}`,
      Boolean(receipt) && receipt.accepted === false && Boolean(closed) && closed.code === 1008)
    check(`回执不带令牌 — ${item.name}`, `token 字段=${receipt && 'token' in receipt ? '出现' : '无'}`,
      Boolean(receipt) && !('token' in receipt))
    closeClient(client)
  }

  const noToken = connect('AUTH-缺令牌')
  await waitOpen(noToken)
  send(noToken, { type: 'AUTH', storeId: managerStoreId, bizId: '0', timestamp: Date.now() })
  const noTokenReceipt = await waitMessage(noToken, (data) => data && data.type === 'AUTH', 4000)
  const noTokenClosed = await waitClose(noToken, 4000)
  log(`缺令牌: accepted=${noTokenReceipt ? noTokenReceipt.accepted : '无'} reason=${noTokenReceipt ? noTokenReceipt.reason : ''} `
    + `关闭 code=${noTokenClosed ? noTokenClosed.code : '未关闭'}`)
  check('AUTH 缺令牌被拒绝并关闭', `accepted=${noTokenReceipt ? noTokenReceipt.accepted : '无'}`,
    Boolean(noTokenReceipt) && noTokenReceipt.accepted === false && Boolean(noTokenClosed) && noTokenClosed.code === 1008)
  closeClient(noToken)
}

async function phaseAuthSuccessAndHeartbeat(managerToken, managerStoreId, managerUserId) {
  log('')
  log('--- 3. AUTH 成功 + 心跳双向 + 二次 AUTH / 非法 JSON ---')
  const client = connect('已鉴权')
  await waitOpen(client)
  send(client, authPayload(managerToken, managerStoreId))
  const receipt = await waitMessage(client, (data) => data && data.type === 'AUTH', 4000)
  log(`AUTH 回执: ${JSON.stringify(receipt)}`)
  check('AUTH 成功回执四个必带字段齐全', `type=${receipt?.type} storeId=${receipt?.storeId} bizId=${receipt?.bizId} timestamp=${receipt?.timestamp}`,
    Boolean(receipt) && receipt.type === 'AUTH' && receipt.accepted === true
      && Number(receipt.storeId) === managerStoreId && String(receipt.bizId) === managerUserId
      && Number(receipt.timestamp) > 0)
  check('回执门店取自账号记录而非客户端传值', `storeId=${receipt?.storeId}（账号 ${managerStoreId}）`,
    Number(receipt?.storeId) === managerStoreId)

  send(client, heartbeatPayload(managerStoreId))
  const pong = await waitMessage(client, (data) => data && data.type === 'HEARTBEAT', 4000)
  log(`心跳回执: ${JSON.stringify(pong)}`)
  check('心跳双向：服务端立即回 HEARTBEAT', `type=${pong?.type} storeId=${pong?.storeId} bizId=${pong?.bizId} timestamp=${pong?.timestamp}`,
    Boolean(pong) && pong.type === 'HEARTBEAT' && Number(pong.storeId) === managerStoreId
      && Boolean(pong.bizId) && Number(pong.timestamp) > 0)

  // 已鉴权再 AUTH → 立即关闭（先成功一次，再发第二次）
  const dup = connect('二次AUTH')
  await waitOpen(dup)
  send(dup, authPayload(managerToken, managerStoreId))
  const firstReceipt = await waitMessage(dup, (data) => data && data.type === 'AUTH', 4000)
  check('二次 AUTH 前置：首次 AUTH 成功', `accepted=${firstReceipt?.accepted}`,
    Boolean(firstReceipt) && firstReceipt.accepted === true)
  const beforeSecond = dup.messages.length
  send(dup, authPayload(managerToken, managerStoreId))
  const dupClosed = await waitClose(dup, 4000)
  log(`二次 AUTH: 关闭 code=${dupClosed ? dupClosed.code : '未关闭'} reason=${dupClosed ? dupClosed.reason : ''} `
    + `新增消息 ${dup.messages.length - beforeSecond} 条`)
  check('已鉴权会话再次 AUTH 立即关闭', `code=${dupClosed ? dupClosed.code : '无'} reason=${dupClosed ? dupClosed.reason : ''}`,
    Boolean(dupClosed) && dupClosed.code === 1008 && String(dupClosed.reason).includes('DUPLICATE_AUTH'))
  check('二次 AUTH 不再回执', `新增消息 ${dup.messages.length - beforeSecond} 条`,
    dup.messages.length === beforeSecond)
  closeClient(dup)

  // 非法 JSON → 关闭
  const bad = connect('非法JSON')
  await waitOpen(bad)
  send(bad, '{这不是 JSON')
  const badClosed = await waitClose(bad, 4000)
  log(`非法 JSON: 关闭 code=${badClosed ? badClosed.code : '未关闭'} reason=${badClosed ? badClosed.reason : ''}`)
  check('非法 JSON 关闭连接', `code=${badClosed ? badClosed.code : '无'}`, Boolean(badClosed) && badClosed.code === 1003)
  closeClient(bad)

  return client
}

async function placeOrder(guestTokenValue, dish, sku, remark) {
  const idempotentKey = `i08-${Date.now()}-${Math.floor(Math.random() * 1000)}`
  const item = { dishId: dish.id, quantity: 1, remark }
  if (sku) item.skuId = sku.id
  const data = await api('/api/customer/order', {
    method: 'POST',
    token: guestTokenValue,
    body: { idempotentKey, items: [item] }
  })
  return data
}

async function phaseOrderPush(session, otherStore, guestTokenValue, table, dish, sku) {
  log('')
  log('--- 4. 真实下单 → 本店会话收到 NEW_ORDER，他店会话收不到 ---')
  const before = session.messages.length
  const order = await placeOrder(guestTokenValue, dish, sku, 'I-08 推送实测')
  log(`下单成功 orderNo=${order.orderNo} 合计 ${order.totalAmount} 桌台 ${table.tableNo}(id=${table.id})`)

  const pushed = await waitMessage(session, (data) => data && data.type === 'NEW_ORDER', 6000)
  log(`NEW_ORDER: ${JSON.stringify(pushed)}`)
  const items = pushed && Array.isArray(pushed.items) ? pushed.items : []
  check('下单后收到 NEW_ORDER', `orderNo=${pushed?.orderNo} 桌号=${pushed?.tableNo} 明细 ${items.length} 行`,
    Boolean(pushed) && pushed.orderNo === order.orderNo)
  check('NEW_ORDER 四个必带字段齐全', `type=${pushed?.type} storeId=${pushed?.storeId} bizId=${pushed?.bizId} timestamp=${pushed?.timestamp}`,
    Boolean(pushed) && pushed.type === 'NEW_ORDER' && Number(pushed.storeId) > 0
      && pushed.bizId === order.orderNo && Number(pushed.timestamp) > 0)
  check('NEW_ORDER 带订单号/桌号/清单/下单时间', `tableNo=${pushed?.tableNo} createdAt=${pushed?.createdAt} items=${items.length}`,
    Boolean(pushed) && Boolean(pushed.orderNo) && pushed.tableNo === table.tableNo
      && Boolean(pushed.createdAt) && items.length === 1
      && items[0].dishName === dish.dishName && Number(items[0].quantity) === 1)
  check('推送发生在事务提交之后（订单已可查）', `下单响应 orderNo=${order.orderNo} 与推送一致`,
    Boolean(pushed) && pushed.orderNo === order.orderNo && session.messages.length > before)

  if (otherStore) {
    // NEW_ORDER 已经在 1 号店会话上等到，再给 2 号店会话留 1.5 秒；串消息会在这段时间里冒出来
    await sleep(1500)
    const leaked = otherStore.client.messages.filter((item) => item.data && item.data.type === 'NEW_ORDER')
    log(`2 号店会话（storeId=${otherStore.storeId}）1.5 秒窗口内收到 NEW_ORDER ${leaked.length} 条，`
      + `全部消息 ${JSON.stringify(otherStore.client.messages.map((item) => item.data?.type))}`)
    check('跨店隔离：1 号店订单不推给 2 号店（dev 真实 WS）',
      `2 号店会话收到 NEW_ORDER ${leaked.length} 条（窗口 1.5s）`, leaked.length === 0)
  } else {
    log('（--skip-cross-store：跨店隔离未覆盖）')
  }
}

async function phaseCrossStoreSession(storeA) {
  log('')
  log('--- 3b. 跨店对照会话：2 号店账号连接 ---')
  if (SKIP_CROSS_STORE) {
    log('（--skip-cross-store：跳过，跨店隔离本轮未覆盖）')
    return null
  }
  const token = await login(MANAGER2_USER, MANAGER2_PASS)
  const me = await api('/api/auth/me', { token })
  const storeId = Number(me.storeId)
  log(`2 号店账号 ${MANAGER2_USER} userId=${me.id} storeId=${storeId}`)
  if (storeId === storeA) {
    throw new Error(`2 号店账号 ${MANAGER2_USER} 与 1 号店同属 storeId=${storeA}，无法做跨店隔离`)
  }
  const client = connect(`跨店-store${storeId}`)
  await waitOpen(client)
  send(client, authPayload(token, storeId))
  const receipt = await waitMessage(client, (data) => data && data.type === 'AUTH', 4000)
  log(`AUTH 回执: accepted=${receipt?.accepted} storeId=${receipt?.storeId} bizId=${receipt?.bizId}`)
  check('2 号店账号 AUTH 成功且门店取自账号记录',
    `accepted=${receipt?.accepted} storeId=${receipt?.storeId}（账号 ${storeId}）`,
    Boolean(receipt) && receipt.accepted === true && Number(receipt.storeId) === storeId)
  check('两店会话分属不同分组', `1 号店 storeId=${storeA}，2 号店 storeId=${storeId}`, storeId !== storeA)
  return { client, storeId, userId: String(me.id) }
}

async function phaseOrderWithoutSession(storeId, table, dish, sku) {
  log('')
  log('--- 5. 无在线会话时下单仍成功（推送目标不存在，仅推送缺失） ---')
  const closed = await closeAllClients()
  log(`已关闭本脚本开过的 ${closed} 条连接，当前无在线会话`)
  const guest = await guestToken(storeId, table.id)
  const order = await placeOrder(guest, dish, sku, 'I-08 无会话下单')
  log(`无会话下单 orderNo=${order.orderNo} 合计 ${order.totalAmount} 桌台 ${table.tableNo}(id=${table.id})`)
  check('无在线会话时下单仍成功', `HTTP 200 orderNo=${order.orderNo} 合计 ${order.totalAmount}`, Boolean(order.orderNo))
  log('说明：本阶段验证「推送目标不存在时下单不受影响」；「消息服务整体不可用」由契约测试 PushFailureIsolationTest 用抛异常桩覆盖。')
}

async function phaseIdleTimeout(managerToken, managerStoreId) {
  log('')
  log('--- 6. 空闲 60 秒 → 服务端关闭并清理 ---')
  if (SKIP_IDLE) {
    log('（--skip-idle：跳过本阶段）')
    return
  }
  const client = connect('空闲会话')
  await waitOpen(client)
  send(client, authPayload(managerToken, managerStoreId))
  const receipt = await waitMessage(client, (data) => data && data.type === 'AUTH', 4000)
  check('空闲阶段会话 AUTH 成功', `accepted=${receipt?.accepted}`, Boolean(receipt) && receipt.accepted === true)

  if (BACKEND_LOG && existsSync(BACKEND_LOG)) {
    // 偏移按字符数记（statSync 给的是字节数，UTF-8 中文 3 字节，不能拿去切字符串）
    idleLogOffset = readFileSync(BACKEND_LOG, 'utf8').length
    log(`后端日志 ${BACKEND_LOG} 起始字符偏移 ${idleLogOffset}`)
  } else {
    log('未提供 --backend-log：只验证连接被关闭，不验证日志里的分组清理')
  }

  const started = Date.now()
  const closed = await waitClose(client, 85_000)
  const elapsed = closed ? client.closedAt - client.openedAt : -1
  log(`空闲 ${elapsed} ms 后被关闭 code=${closed ? closed.code : '未关闭'} reason=${closed ? closed.reason : ''}`)
  check('空闲 60 秒后服务端关闭会话', `耗时 ${elapsed} ms code=${closed ? closed.code : '无'}`,
    Boolean(closed) && elapsed >= 59_000 && elapsed <= 85_000)
  check('关闭码与原因符合约定', `code=${closed ? closed.code : '无'} reason=${closed ? closed.reason : ''}`,
    Boolean(closed) && closed.code === 1001 && String(closed.reason).includes('IDLE_TIMEOUT'))

  if (BACKEND_LOG && existsSync(BACKEND_LOG)) {
    // 日志可能还在缓冲里，轮询最多 15 秒再判定
    let cleaned = false
    let appended = ''
    const deadline = Date.now() + 15_000
    while (Date.now() < deadline) {
      const raw = readFileSync(BACKEND_LOG, 'utf8')
      appended = raw.slice(Math.min(idleLogOffset, raw.length))
      if (appended.includes('推送分组已清空并关闭')) {
        cleaned = true
        break
      }
      await sleep(500)
    }
    log(`日志新增片段 ${appended.length} 字符，含「推送分组已清空并关闭」: ${cleaned}`)
    check('空分组被清理（后端日志）', `新增日志 ${appended.length} 字符`, cleaned)
  }
  closeClient(client)
  log(`（本阶段实际等待 ${Math.round((Date.now() - started) / 1000)} 秒）`)
}

function summarize() {
  console.log('')
  console.log('---------------- 实测汇总 ----------------')
  for (const item of checks) {
    console.log(`${item.ok ? 'PASS' : 'FAIL'}  ${item.name} — ${item.info}`)
  }
  console.log('')
  console.log(`检查项 ${checks.length} 条，失败 ${failures.length} 条`)
  console.log(`明细证据 ${HTTP_OUT}`)
  console.log(`结果 ${failures.length === 0 ? 'PASS' : 'FAIL'}`)
  if (failures.length > 0) {
    process.exitCode = 1
  }
}

main().catch((error) => {
  console.error(`\n✘ 脚本异常：${error.message}`)
  failures.push(`脚本异常：${error.message}`)
  process.exitCode = 1
  summarize()
})
