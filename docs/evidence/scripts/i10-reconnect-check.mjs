#!/usr/bin/env node
/**
 * I-10 断线补偿 dev 实测（Node 24 全局 WebSocket + Edge headless CDP，零新增依赖）。
 *
 * 三个阶段：
 *   1. HTTP 契约：since 校验、storeId 参数/头 4001、401/403（收银员与总部）、405? 不涉及；
 *      正常增量响应字段（serverTime 秒对齐 / hasMore / orders）。
 *   2. WS 断线 60 秒：真 WS 客户端 AUTH → 记录游标 → 主动断开且不重连 → 期间真实下单 3 单并推进
 *      （0 / 1 / 2 三态）→ 60 秒后重连 → 调增量接口：3 单全回、订单号无重复、与库内一致、
 *      与断线前已收到的订单不重复；同一 since 再拉一次结果集相同。
 *   3. 浏览器（CDP）：断网红条 → 断网期间点接单出现 op-error 提示且卡片不变 → 恢复后显示
 *      「已补齐 N 单」→ 重复 NEW_ORDER 只一张卡 → 同一 since 连拉两次 count=0 → SQL 改终态后
 *      增量把卡片从主区移除。截图落 docs/evidence/shots-i10/。
 *
 * 用法（demo1 根目录，后端 8080、管理端 5173 已启动，且管理端是 dev 构建——生产包没有调试钩子）：
 *   $env:QR_SIGN_SECRET='<与后端一致的密钥>'
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='<口令>'
 *   $env:ADMIN_USERNAME='admin';       $env:ADMIN_PASSWORD='<口令>'
 *   $env:CASHIER_USERNAME='cashier01'; $env:CASHIER_PASSWORD='<口令>'
 *   node docs/evidence/scripts/i10-reconnect-check.mjs
 *
 * 常用参数：
 *   --only http|ws|browser     只跑某一阶段
 *   --offline-ms 60000         WS 阶段断网时长（默认 60 秒）
 *   --browser-offline-ms 12000 浏览器阶段断网时长（只验 UI，不重复一分钟）
 *   --cdp-port 9339
 *
 * 账号口令一律从环境变量取，缺失即报错（I-07 遗留：证据脚本不再硬编码演示账号口令）。
 *
 * 退出码：0 全部断言通过；1 有断言失败（会补一张 i10-99-failure.png）。
 */

import { execFileSync, spawn } from 'node:child_process'
import { createHmac } from 'node:crypto'
import { existsSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const opts = parseArgs(process.argv.slice(2))

const API = String(opts['api'] || process.env.API_BASE_URL || 'http://localhost:8080').replace(/\/$/, '')
const ADMIN_URL = String(opts['admin'] || process.env.ADMIN_BASE_URL || 'http://localhost:5173').replace(/\/$/, '')
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i10')))
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'i10-http-check.txt')))
const WS_OUT = path.resolve(String(opts['ws-out'] || path.join(SCRIPT_DIR, '..', 'i10-ws-check.txt')))
const BROWSER_OUT = path.resolve(String(opts['browser-out'] || path.join(SCRIPT_DIR, '..', 'i10-browser.txt')))
const CDP_PORT = Number(opts['cdp-port'] || 9339)
const ONLY = String(opts.only || '').trim()
const OFFLINE_MS = Number(opts['offline-ms'] || 60_000)
const BROWSER_OFFLINE_MS = Number(opts['browser-offline-ms'] || 12_000)
const OFFLINE_ORDERS = 3
const BROWSER_ORDERS = 2

const STORE_ID = Number(opts.store || 1)
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'

const checks = []
const failures = []
const httpLines = []
const wsLines = []
const browserLines = []
const createdOrders = []
const createdTables = []

let cdpSocket = null
let cdpSeq = 0
const cdpPending = new Map()
let edge = null
let wsProbe = null

function check(name, detail, ok) {
  checks.push({ name, detail, ok })
  if (!ok) {
    failures.push(name)
  }
  console.log(`${ok ? '  ✔' : '  ✘'} ${name} — ${detail}`)
}

/** 三个渠道各自的日志：既打 stdout，也进各自的证据文件。 */
function logTo(lines) {
  return (...items) => {
    for (const item of items) {
      console.log(String(item))
      lines.push(String(item))
    }
  }
}
const httpLog = logTo(httpLines)
const wsLog = logTo(wsLines)
const browserLog = logTo(browserLines)

main()
  .catch(async (error) => {
    console.error(`\n✘ 脚本异常：${error.message}`)
    failures.push(`脚本异常：${error.message}`)
    process.exitCode = 1
    if (cdpSocket) {
      await screenshot('i10-99-failure.png').catch(() => {})
    }
  })
  .finally(async () => {
    closeWs()
    await stopEdge()
    await writeFile(HTTP_OUT, httpLines.join('\n') + '\n', 'utf8').catch(() => {})
    await writeFile(WS_OUT, wsLines.join('\n') + '\n', 'utf8').catch(() => {})
    await writeFile(BROWSER_OUT, browserLines.join('\n') + '\n', 'utf8').catch(() => {})
    summarize()
  })

async function main() {
  console.log('============ I-10 断线补偿实测 ============')
  console.log(`时间 ${new Date().toLocaleString('zh-CN')}  阶段 ${ONLY || 'http + ws + browser'}`)
  console.log(`后端 ${API}  管理端 ${ADMIN_URL}  WS 断网 ${OFFLINE_MS}ms  浏览器断网 ${BROWSER_OFFLINE_MS}ms`)
  await mkdir(SHOTS_DIR, { recursive: true })

  const managerToken = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))
  const adminToken = await login(env('ADMIN_USERNAME'), env('ADMIN_PASSWORD'))
  const cashierToken = await login(env('CASHIER_USERNAME'), env('CASHIER_PASSWORD'))

  let wsResult = null
  if (!ONLY || ONLY === 'http') {
    await phaseHttp(managerToken, adminToken, cashierToken)
  }
  if (!ONLY || ONLY === 'ws') {
    wsResult = await phaseWs(managerToken, adminToken)
  }
  if (!ONLY || ONLY === 'browser') {
    await phaseBrowser(managerToken, wsResult)
  }
}

function env(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}（证据脚本不硬编码演示账号口令）`)
  }
  return value
}

// ------------------------------------------------------------------ 阶段 1：HTTP 契约

async function phaseHttp(managerToken, adminToken, cashierToken) {
  httpLog('')
  httpLog('=============== 1. HTTP 契约 ===============')
  const since = Date.now() - 60_000

  const missing = await apiError('/api/kds/order/incremental', { token: managerToken })
  httpLog(`since 缺失：HTTP ${missing.status} code=${missing.body?.code} message=${missing.body?.message}`)
  check('since 缺失 → 400/4001', `HTTP ${missing.status} code ${missing.body?.code}`,
    missing.status === 400 && missing.body?.code === 4001)

  const malformed = await apiError('/api/kds/order/incremental?since=abc', { token: managerToken })
  httpLog(`since=abc：HTTP ${malformed.status} code=${malformed.body?.code}`)
  check('since 非数字 → 400/4001', `HTTP ${malformed.status} code ${malformed.body?.code}`,
    malformed.status === 400 && malformed.body?.code === 4001)

  const zero = await apiError('/api/kds/order/incremental?since=0', { token: managerToken })
  check('since=0 → 400/4001', `HTTP ${zero.status} code ${zero.body?.code}`,
    zero.status === 400 && zero.body?.code === 4001)

  const future = await apiError(`/api/kds/order/incremental?since=${Date.now() + 10 * 60 * 1000}`, {
    token: managerToken
  })
  httpLog(`since 超前 10 分钟：HTTP ${future.status} code=${future.body?.code} message=${future.body?.message}`)
  check('since 超前（秒当毫秒）→ 400/4001', `HTTP ${future.status} code ${future.body?.code}`,
    future.status === 400 && future.body?.code === 4001)

  const byParam = await apiError(`/api/kds/order/incremental?since=${since}&storeId=${STORE_ID}`, {
    token: managerToken
  })
  check('带 storeId 参数 → 400/4001', `HTTP ${byParam.status} code ${byParam.body?.code}`,
    byParam.status === 400 && byParam.body?.code === 4001)

  const byHeader = await apiError(`/api/kds/order/incremental?since=${since}`, {
    token: managerToken,
    headers: { 'X-Store-Id': String(STORE_ID) }
  })
  check('带 X-Store-Id 头 → 400/4001', `HTTP ${byHeader.status} code ${byHeader.body?.code}`,
    byHeader.status === 400 && byHeader.body?.code === 4001)

  const anonymous = await apiError(`/api/kds/order/incremental?since=${since}`, {})
  check('无令牌 → 401', `HTTP ${anonymous.status}`, anonymous.status === 401)

  const cashier = await apiError(`/api/kds/order/incremental?since=${since}`, { token: cashierToken })
  check('收银员无 kds:view → 403', `HTTP ${cashier.status}`, cashier.status === 403)

  const hq = await apiError(`/api/kds/order/incremental?since=${since}`, { token: adminToken })
  httpLog(`总部账号：HTTP ${hq.status} code=${hq.body?.code} message=${hq.body?.message}`)
  check('总部账号 → 403 且提示用门店账号', `HTTP ${hq.status} message=${hq.body?.message}`,
    hq.status === 403 && String(hq.body?.message || '').includes('总部'))

  const ok = await api(`/api/kds/order/incremental?since=${since}`, { token: managerToken })
  httpLog(`正常调用：serverTime=${ok.serverTime} hasMore=${ok.hasMore} orders=${ok.orders.length}`)
  check('正常响应字段齐全', `serverTime=${ok.serverTime} hasMore=${ok.hasMore}`,
    typeof ok.serverTime === 'number' && typeof ok.hasMore === 'boolean' && Array.isArray(ok.orders))
  check('serverTime 秒对齐（游标取整到秒）', `serverTime=${ok.serverTime}`, ok.serverTime % 1000 === 0)
}

// ------------------------------------------------------------------ 阶段 2：WS 断线 60 秒

async function phaseWs(managerToken, adminToken) {
  wsLog('')
  wsLog('=============== 2. WS 断线 60 秒补齐 ===============')
  const baseline = await api('/api/kds/order/list', { token: managerToken })
  const baselineNos = new Set(baseline.map((row) => row.orderNo))
  wsLog(`断线前看板 ${baseline.length} 张`)

  // 记录游标：调一次增量，用返回的 serverTime 作为「断线前游标」
  const before = await api(`/api/kds/order/incremental?since=${Date.now() - 5_000}`, { token: managerToken })
  const cursor = before.serverTime
  wsLog(`断线前游标 cursor=${cursor}（serverTime）`)
  check('游标秒对齐', `cursor=${cursor}`, cursor % 1000 === 0)

  const ws = connectWs('i10-主连接')
  const receipt = await wsAuth(ws, managerToken, STORE_ID)
  check('WS 连接并 AUTH 成功', `accepted=${receipt.accepted}`, receipt.accepted === true)
  wsLog(`AUTH 回执：accepted=${receipt.accepted} storeId=${receipt.storeId} bizId=${receipt.bizId}`)

  // 主动断开且不重连：模拟「WS 断、HTTP 通」
  ws.ws.close()
  await sleep(800)
  check('客户端主动断开 WS（停止重连）', `closed=${JSON.stringify(ws.closed)}`, Boolean(ws.closed))
  wsLog(`断开码=${ws.closed?.code} 原因=${ws.closed?.reason || '（空）'}`)

  // 断网期间：真实下单 3 张，并推进成 0 / 1 / 2 三态
  const tables = await createTables(adminToken, ['I10W'], OFFLINE_ORDERS)
  const item = await resolveOrderItem(managerToken, tables[0].id)
  wsLog(`下单用菜品 ${item.dishName} / ${item.skuName}（当时库存 ${item.stock}）`)

  const offlineStartedAt = Date.now()
  for (let i = 0; i < OFFLINE_ORDERS; i += 1) {
    const guest = await guestToken(STORE_ID, tables[i].id)
    const order = await placeOrder(guest, item, 'I-10 断网补齐实测')
    createdOrders.push({ orderNo: order.orderNo, tableNo: tables[i].tableNo, phase: 'ws' })
  }
  wsLog(`断网期间已下单 ${OFFLINE_ORDERS} 张：${createdOrders.map((row) => row.orderNo).join(' ')}`)

  // 真实接口推进状态：第 2 张 0→1→2，第 3 张 0→1，第 1 张保持 0
  const listAfterCreate = await api('/api/kds/order/list', { token: managerToken })
  const idOf = (orderNo) => {
    const row = listAfterCreate.find((item2) => item2.orderNo === orderNo)
    if (!row) {
      throw new Error(`看板列表里找不到 ${orderNo}`)
    }
    return row.id
  }
  const [first, second, third] = createdOrders.filter((row) => row.phase === 'ws')
  await api(`/api/kds/order/${idOf(second.orderNo)}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${idOf(second.orderNo)}/ready`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${idOf(third.orderNo)}/accept`, { method: 'POST', token: managerToken })
  wsLog(`状态推进：${first.orderNo}=待接单(0)，${third.orderNo}=制作中(1)，${second.orderNo}=已出餐(2)`)

  // 等满断网时长
  const remaining = OFFLINE_MS - (Date.now() - offlineStartedAt)
  if (remaining > 0) {
    wsLog(`等待断网满 ${OFFLINE_MS}ms（还需 ${remaining}ms）`)
    await sleep(remaining)
  }

  // 重连 + 增量补齐
  const ws2 = connectWs('i10-重连')
  const receipt2 = await wsAuth(ws2, managerToken, STORE_ID)
  check('断网后重连 AUTH 成功', `accepted=${receipt2.accepted}`, receipt2.accepted === true)
  const pull = await api(`/api/kds/order/incremental?since=${cursor}`, { token: managerToken })
  const pulledNos = pull.orders.map((row) => row.orderNo)
  wsLog(`断网 ${OFFLINE_MS}ms 后增量：orders=${pull.orders.length} hasMore=${pull.hasMore} serverTime=${pull.serverTime}`)
  wsLog(`增量订单号：${pulledNos.join(' ')}`)

  const newNos = createdOrders.filter((row) => row.phase === 'ws').map((row) => row.orderNo)
  check('断网期间 3 单全部补齐', `返回 ${pulledNos.filter((no) => newNos.includes(no)).length}/${newNos.length}`,
    newNos.every((no) => pulledNos.includes(no)))
  check('补齐结果订单号无重复', `去重后 ${new Set(pulledNos).size} 条 / 返回 ${pulledNos.length} 条`,
    new Set(pulledNos).size === pulledNos.length)
  check('与断线前已收到的订单不重叠', `断线前 ${baselineNos.size} 张`,
    newNos.every((no) => !baselineNos.has(no)))
  check('超限标记可断言', `hasMore=${pull.hasMore}`, typeof pull.hasMore === 'boolean')

  // 三种状态都在，且时间戳已回填
  const byNo = new Map(pull.orders.map((row) => [row.orderNo, row]))
  const statuses = newNos.map((no) => byNo.get(no)?.status)
  wsLog(`三单状态：${newNos.map((no) => `${no}=${byNo.get(no)?.status}/${byNo.get(no)?.statusLabel}`).join('，')}`)
  check('增量包含 0 / 1 / 2 三种状态', `status=${JSON.stringify(statuses)}`,
    statuses.includes(0) && statuses.includes(1) && statuses.includes(2))
  check('制作中与已出餐回填了流转时间',
    `acceptedAt=${Boolean(byNo.get(third.orderNo)?.acceptedAt)} readyAt=${Boolean(byNo.get(second.orderNo)?.readyAt)}`,
    Boolean(byNo.get(third.orderNo)?.acceptedAt) && Boolean(byNo.get(second.orderNo)?.readyAt))

  // 与库内一致（SQL 直查，避免用接口验证接口）
  const dbStatus = mysql(
    `SELECT order_no, status FROM catering_order_dev.biz_order WHERE order_no IN (`
    + newNos.map((no) => `'${no}'`).join(',') + ') ORDER BY order_no;'
  )
  const dbPairs = [...dbStatus.matchAll(/(S\d{3}\d{8}\d{4})\s+(\d)/g)].map((m) => `${m[1]}=${m[2]}`)
  wsLog(`库内状态：${dbPairs.join('，')}`)
  check('增量状态与库内一致', `${dbPairs.length} 条比对`,
    newNos.every((no) => dbPairs.includes(`${no}=${byNo.get(no)?.status}`)))

  // 同一 since 再拉一次：结果集相同（重复由订单号 upsert 吸收）
  const again = await api(`/api/kds/order/incremental?since=${cursor}`, { token: managerToken })
  const againNos = again.orders.map((row) => row.orderNo)
  check('同一 since 重复拉取结果一致', `第一次 ${pulledNos.length} 条 / 第二次 ${againNos.length} 条`,
    JSON.stringify(againNos) === JSON.stringify(pulledNos))

  ws2.ws.close()
  await sleep(300)
  return { cursor, orders: createdOrders.filter((row) => row.phase === 'ws'), item }
}

// ------------------------------------------------------------------ 阶段 3：浏览器（CDP）

async function phaseBrowser(managerToken, wsResult) {
  browserLog('')
  browserLog('=============== 3. 浏览器实测（Edge headless + CDP）===============')
  edge = await launchEdge()
  cdpSocket = await connectCdp()
  cdpSocket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data)
    if (message.id && cdpPending.has(message.id)) {
      const { resolve, reject } = cdpPending.get(message.id)
      cdpPending.delete(message.id)
      if (message.error) {
        reject(new Error(`${message.error.message} (${message.error.code})`))
      } else {
        resolve(message.result)
      }
    }
  })

  await cdpSend('Page.enable')
  await cdpSend('Runtime.enable')
  await cdpSend('Network.enable')
  await cdpSend('Emulation.setDeviceMetricsOverride', {
    width: 1600,
    height: 1000,
    deviceScaleFactor: 1,
    mobile: false
  })

  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  await evaluate(`window.localStorage.setItem('catering.admin.token', ${JSON.stringify(managerToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/kds` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  await waitForExpression("document.querySelector('[data-testid=\"kds-page\"]') !== null", 20000)
  await waitForExpression(
    "document.querySelector('[data-testid=\"conn-state\"]')?.innerText.includes('已连接')",
    20000
  )
  const state0 = await evaluate('window.__kdsState ? window.__kdsState() : null')
  browserLog(`初始状态：connection=${state0?.connection} cursor=${state0?.cursor}`)
  check('开发构建暴露调试钩子（仅 dev）', `cursor=${state0?.cursor}`, Boolean(state0))
  // 首次手势解锁 AudioContext
  await cdpSend('Input.dispatchMouseEvent', { type: 'mousePressed', x: 20, y: 20, button: 'left', clickCount: 1 })
  await cdpSend('Input.dispatchMouseEvent', { type: 'mouseReleased', x: 20, y: 20, button: 'left', clickCount: 1 })

  // 3.1 断网：红条出现
  browserLog('')
  browserLog('--- 3.1 断网（CDP offline，同时断 HTTP 与 WS）---')
  const offlineAt = Date.now()
  await cdpSend('Network.emulateNetworkConditions', {
    offline: true,
    latency: 0,
    downloadThroughput: 0,
    uploadThroughput: 0
  })
  // CDP offline 不会立即关闭已建立的 WS：客户端要等心跳判死（30s 一次、连续两次无回包）才断开。
  // 这里按真实阈值等，不用外部手段强杀，保证「红条」是客户端自己判出来的。
  await waitForExpression(
    "document.querySelector('[data-testid=\"conn-banner\"]') !== null",
    100000
  )
  const offlineAfterMs = Date.now() - offlineAt
  const offlineConn = (await evaluate("document.querySelector('[data-testid=\"conn-state\"]')?.innerText || ''")).trim()
  const hasOfflineBanner = await evaluate("Boolean(document.querySelector('[data-testid=\"conn-banner\"]'))")
  browserLog(`断网后 ${offlineAfterMs}ms 客户端心跳判死：状态=${offlineConn.replace(/\s+/g, ' ')}，横幅=${hasOfflineBanner}`)
  check('断网后客户端在心跳阈值内判死并显示红条', `判死耗时 ${offlineAfterMs}ms，横幅=${hasOfflineBanner}`,
    hasOfflineBanner && offlineAfterMs <= 100000)
  await screenshot('i10-01-offline.png')
  browserLog('截图：i10-01-offline.png')

  // 3.2 断网期间点接单：必须给明确提示，卡片不得假装成功
  browserLog('')
  browserLog('--- 3.2 断网期间点接单 ---')
  const targetOrder = await evaluate(`
    (() => {
      const cards = [...document.querySelectorAll('[data-testid="kds-active"] [data-order-id]')];
      const card = cards.find((node) => node.querySelector('.status-pill')?.innerText.includes('待接单'));
      if (!card) return null;
      return { orderNo: card.dataset.orderNo, id: card.dataset.orderId };
    })()
  `)
  if (!targetOrder) {
    throw new Error('断网前页面上没有待接单卡片，无法验证点击提示')
  }
  browserLog(`点击靶单 ${targetOrder.orderNo} 的「接单」`)
  await evaluate(`
    (() => {
      const card = document.querySelector('[data-order-no="${targetOrder.orderNo}"]');
      const button = card?.querySelector('[data-testid="accept-btn"]');
      if (button) button.click();
      return Boolean(button);
    })()
  `)
  await waitForExpression("document.querySelector('[data-testid=\"op-error\"]') !== null", 15000)
  const opText = (await evaluate("document.querySelector('[data-testid=\"op-error\"]')?.innerText || ''")).trim()
  const toastText = (await evaluate("document.querySelector('.el-message--error')?.innerText || ''")).trim()
  const stillPending = await evaluate(`
    (() => {
      const card = document.querySelector('[data-order-no="${targetOrder.orderNo}"]');
      return card ? card.querySelector('.status-pill')?.innerText.includes('待接单') : false;
    })()
  `)
  browserLog(`op-error 文案：${opText.replace(/\s+/g, ' ')}`)
  browserLog(`Message 文案：${toastText.replace(/\s+/g, ' ')}`)
  check('断网点接单出现用户可见提示', `op-error=${opText.length > 0} message=${toastText.length > 0}`,
    opText.length > 0 && toastText.length > 0)
  check('失败后卡片回到真实状态（没有假装成功）', `仍为待接单=${stillPending}`, stillPending === true)
  await screenshot('i10-02-offline-op.png')
  browserLog('截图：i10-02-offline-op.png')

  // 3.3 断网期间真实下单，恢复后自动增量补齐
  browserLog('')
  browserLog('--- 3.3 恢复后自动增量补齐 ---')
  const tables = await createTables(
    await login(env('ADMIN_USERNAME'), env('ADMIN_PASSWORD')),
    ['I10B'],
    BROWSER_ORDERS
  )
  const item = wsResult ? wsResult.item : await resolveOrderItem(managerToken, tables[0].id)
  for (let i = 0; i < BROWSER_ORDERS; i += 1) {
    const guest = await guestToken(STORE_ID, tables[i].id)
    const order = await placeOrder(guest, item, 'I-10 恢复补齐实测')
    createdOrders.push({ orderNo: order.orderNo, tableNo: tables[i].tableNo, phase: 'browser' })
  }
  const browserNos = createdOrders.filter((row) => row.phase === 'browser').map((row) => row.orderNo)
  browserLog(`断网期间下单 ${browserNos.length} 张：${browserNos.join(' ')}`)

  // 断网总时长已远超一分钟（判死等待 + 下单），这里只再留一点余量后恢复网络
  await sleep(Math.max(5000, BROWSER_OFFLINE_MS - (Date.now() - offlineAt)))
  browserLog(`累计断网 ${Date.now() - offlineAt}ms，恢复网络`)
  await cdpSend('Network.emulateNetworkConditions', {
    offline: false,
    latency: 0,
    downloadThroughput: -1,
    uploadThroughput: -1
  })
  browserLog('已恢复网络，等待重连与增量补齐')
  await waitForExpression(
    "document.querySelector('[data-testid=\"conn-state\"]')?.innerText.includes('已连接')",
    45000
  )
  await waitForExpression("document.querySelector('[data-testid=\"recovered\"]') !== null", 20000)
  const recoveredText = (await evaluate("document.querySelector('[data-testid=\"recovered\"]')?.innerText || ''")).trim()
  browserLog(`补齐提示：${recoveredText.replace(/\s+/g, ' ')}`)
  check('恢复后显示「已补齐 N 单」', recoveredText.replace(/\s+/g, ' '),
    recoveredText.includes(`已补齐 ${BROWSER_ORDERS} 单`))
  check('恢复后 op-error 已清空', `banner=${await evaluate("Boolean(document.querySelector('[data-testid=\"op-error\"]'))")}`,
    (await evaluate("Boolean(document.querySelector('[data-testid=\"op-error\"]'))")) === false)
  const cardCounts = await evaluate(`
    ${JSON.stringify(browserNos)}.map((no) => document.querySelectorAll('[data-order-no="' + no + '"]').length)
  `)
  browserLog(`新单卡片数量：${JSON.stringify(cardCounts)}（每单应为 1）`)
  check('补齐的卡片各只有一张（无重复）', `counts=${JSON.stringify(cardCounts)}`,
    cardCounts.every((count) => count === 1))
  await screenshot('i10-03-recovered.png')
  browserLog('截图：i10-03-recovered.png')

  // 3.4 同一条 NEW_ORDER 重复下发：只显示一张卡
  browserLog('')
  browserLog('--- 3.4 重复 NEW_ORDER 只一张卡 ---')
  const beforeCards = await evaluate("document.querySelectorAll('[data-testid=\"kds-active\"] [data-order-id]').length")
  const dupPayload = {
    type: 'NEW_ORDER',
    storeId: STORE_ID,
    bizId: browserNos[0],
    timestamp: Date.now(),
    orderNo: browserNos[0],
    tableNo: tables[0].tableNo
  }
  await evaluate(`window.__kdsPush(${JSON.stringify(dupPayload)})`)
  await sleep(200)
  await evaluate(`window.__kdsPush(${JSON.stringify(dupPayload)})`)
  await sleep(1200)
  const afterCards = await evaluate("document.querySelectorAll('[data-testid=\"kds-active\"] [data-order-id]').length")
  const dupCount = await evaluate(
    `document.querySelectorAll('[data-order-no="${browserNos[0]}"]').length`
  )
  browserLog(`重复下发前后卡片数：${beforeCards} → ${afterCards}，该单卡片数=${dupCount}`)
  check('同一条 NEW_ORDER 重复下发只一张卡片', `count=${dupCount}`, dupCount === 1 && afterCards === beforeCards)
  await screenshot('i10-04-dup.png')
  browserLog('截图：i10-04-dup.png')

  // 3.5 同一 since 连拉两次：第二次「值变化数」为 0
  browserLog('')
  browserLog('--- 3.5 幂等：同一 since 连拉两次第二次 0 单 ---')
  await sleep(1000)
  await evaluate('window.__kdsIncremental()')
  const firstState = await evaluate('window.__kdsState()')
  await evaluate('window.__kdsIncremental()')
  const secondState = await evaluate('window.__kdsState()')
  browserLog(`第一次 recoveredCount=${firstState.recoveredCount}，第二次 recoveredCount=${secondState.recoveredCount}`)
  browserLog(`游标推进：${firstState.cursor} → ${secondState.cursor}`)
  check('第二次增量「值变化」为 0 单', `first=${firstState.recoveredCount} second=${secondState.recoveredCount}`,
    secondState.recoveredCount === 0)
  check('游标只由服务端 serverTime 推进', `cursor=${secondState.cursor}`,
    typeof secondState.cursor === 'number' && secondState.cursor % 1000 === 0)

  // 3.6 终态（SQL 模拟已取消）：增量把卡片移出主区
  browserLog('')
  browserLog('--- 3.6 终态从主区移除（SQL 模拟 4 已取消，I-12 未实现）---')
  const terminalOrder = browserNos[1]
  mysql(`UPDATE catering_order_dev.biz_order SET status = 4 WHERE order_no = '${terminalOrder}';`)
  browserLog(`已把 ${terminalOrder} 置为 status=4（已取消），调用增量`)
  await evaluate('window.__kdsIncremental()')
  await waitForExpression(
    `document.querySelectorAll('[data-order-no="${terminalOrder}"]').length === 0`,
    10000
  )
  const terminalState = await evaluate('window.__kdsState()')
  const terminalCards = await evaluate(`document.querySelectorAll('[data-order-no="${terminalOrder}"]').length`)
  browserLog(`移除后 recoveredCount=${terminalState.recoveredCount}，该单卡片数=${terminalCards}`)
  check('终态订单被移出主区', `cards=${terminalCards}`, terminalCards === 0)
  check('移除计入「值变化」', `recoveredCount=${terminalState.recoveredCount}`, terminalState.recoveredCount === 1)
  await screenshot('i10-05-terminal.png')
  browserLog('截图：i10-05-terminal.png')
}

// ------------------------------------------------------------------ 数据构造

async function createTables(adminToken, prefixes, count) {
  const suffix = String(Date.now() % 100000)
  const tables = []
  for (let i = 0; i < count; i += 1) {
    const tableNo = `${prefixes[0]}-${suffix}-${i + 1}`
    const created = await api(`/api/admin/tables?storeId=${STORE_ID}`, {
      method: 'POST',
      token: adminToken,
      body: { tableNo, area: 'I-10 实测', seats: 4 }
    })
    tables.push({ tableNo, id: created.id })
    createdTables.push(tableNo)
  }
  // 回查一次，确认桌台真的落库（新增接口返回 id，但不拿它当唯一依据）
  const list = await api(`/api/admin/tables?storeId=${STORE_ID}&pageNum=1&pageSize=200`, { token: adminToken })
  const byNo = new Map((list.list || []).map((row) => [row.tableNo, row]))
  for (const table of tables) {
    const found = byNo.get(table.tableNo)
    if (!found) {
      throw new Error(`新增桌台后查不到 ${table.tableNo}`)
    }
    table.id = found.id
  }
  return tables
}

/** 选「库存最大的在售规格」下单：顾客端详情不返库存，必须用后台详情。 */
async function resolveOrderItem(managerTokenForDetail, tableId) {
  const guest = await guestToken(STORE_ID, tableId)
  const dishes = (await api('/api/customer/dish/list', { token: guest })).filter((dish) => !dish.soldOut)
  if (dishes.length === 0) {
    throw new Error('门店没有在售菜品，无法真实下单')
  }
  let best = null
  for (const dish of dishes) {
    const detail = await api(`/api/admin/dishes/${dish.id}`, { token: managerTokenForDetail })
    for (const sku of detail.skus || []) {
      const stock = Number(sku.stock)
      const soldOut = sku.soldOut === true || !(stock > 0)
      if (soldOut) {
        continue
      }
      if (!best || stock > best.stock) {
        best = { dishId: dish.id, dishName: dish.dishName, skuId: sku.id, skuName: sku.skuName, stock }
      }
    }
  }
  if (!best) {
    throw new Error('没有可售规格')
  }
  const needed = OFFLINE_ORDERS + BROWSER_ORDERS + 2
  if (best.stock < needed) {
    throw new Error(`最大可用库存只有 ${best.stock}，不足 ${needed}`)
  }
  return best
}

async function placeOrder(guest, item, orderRemark) {
  return api('/api/customer/order', {
    method: 'POST',
    token: guest,
    body: {
      idempotentKey: `i10-${Date.now()}-${Math.floor(Math.random() * 100000)}`,
      remark: orderRemark || undefined,
      items: [{ dishId: item.dishId, skuId: item.skuId, quantity: 1 }]
    }
  })
}

async function guestToken(storeId, tableId) {
  const secret = process.env.QR_SIGN_SECRET
  if (!secret) {
    throw new Error('缺少环境变量 QR_SIGN_SECRET')
  }
  const sig = createHmac('sha256', secret).update(`${storeId}|${tableId}`).digest('base64url')
  const data = await api('/api/customer/guest-token', {
    method: 'POST',
    body: { storeId, tableId, sig }
  })
  return data.token
}

// ------------------------------------------------------------------ HTTP 工具

async function api(pathname, { method = 'GET', token, body, headers = {} } = {}) {
  const response = await fetch(API + pathname, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...headers
    },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await response.text()
  let parsed
  try {
    parsed = JSON.parse(text)
  } catch {
    throw new Error(`${method} ${pathname} 返回非 JSON（HTTP ${response.status}）：${text.slice(0, 120)}`)
  }
  if (!response.ok || (parsed.code !== undefined && parsed.code !== 0)) {
    throw new Error(`${method} ${pathname} 失败 HTTP ${response.status} code=${parsed.code} message=${parsed.message}`)
  }
  return parsed.data
}

async function apiError(pathname, { method = 'GET', token, body, headers = {} } = {}) {
  const response = await fetch(API + pathname, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...headers
    },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await response.text()
  let parsed = null
  try {
    parsed = JSON.parse(text)
  } catch {
    // 非 JSON 错误体
  }
  return { status: response.status, body: parsed }
}

async function login(username, password) {
  const data = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  return data.token
}

// ------------------------------------------------------------------ WS 工具

const WS_URL = `${API.replace('http', 'ws')}/ws/push`

function connectWs(label) {
  const client = { label, ws: new WebSocket(WS_URL), messages: [], closed: null, opened: null }
  client.opened = new Promise((resolve, reject) => {
    client.ws.addEventListener('open', () => resolve(true), { once: true })
    client.ws.addEventListener('error', () => reject(new Error(`${label} 连接失败`)), { once: true })
  })
  client.ws.addEventListener('message', (event) => {
    try {
      client.messages.push(JSON.parse(String(event.data)))
    } catch {
      // 非法 JSON 由服务端关连接，这里忽略
    }
  })
  client.ws.addEventListener('close', (event) => {
    client.closed = { code: event.code, reason: event.reason }
  })
  return client
}

async function wsAuth(client, token, storeId) {
  await client.opened
  client.ws.send(JSON.stringify({
    type: 'AUTH',
    storeId,
    bizId: '0',
    timestamp: Date.now(),
    token
  }))
  return waitUntil(
    () => client.messages.find((message) => message.type === 'AUTH'),
    5000,
    '5 秒内没有收到 AUTH 回执'
  )
}

function closeWs() {
  try {
    wsProbe?.ws?.close()
  } catch {
    // 已关闭
  }
  wsProbe = null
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
  const profileDir = path.join(os.tmpdir(), `i10-edge-${Date.now()}`)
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

async function cdpSend(method, params = {}) {
  const id = ++cdpSeq
  return new Promise((resolve, reject) => {
    cdpPending.set(id, { resolve, reject })
    cdpSocket.send(JSON.stringify({ id, method, params }))
    setTimeout(() => {
      if (cdpPending.has(id)) {
        cdpPending.delete(id)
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
    throw new Error(`页面执行异常：${result.exceptionDetails.text} ${result.exceptionDetails.exception?.description || ''}`)
  }
  return result.result.value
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
    await sleep(100)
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

// ------------------------------------------------------------------ 通用

function mysql(sql) {
  return String(execFileSync(MYSQL_BIN, [
    '-uroot', '-proot', '--default-character-set=utf8mb4', '-N', '-e', sql
  ], { encoding: 'utf8' }))
}

async function waitUntil(fn, timeoutMs, message) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const value = fn()
    if (value) {
      return value
    }
    await sleep(80)
  }
  throw new Error(message)
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function parseArgs(argv) {
  const result = {}
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i]
    if (!arg.startsWith('--')) {
      continue
    }
    const key = arg.slice(2)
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

function summarize() {
  console.log('')
  console.log('---------------- 实测汇总 ----------------')
  for (const item of checks) {
    console.log(`${item.ok ? 'PASS' : 'FAIL'}  ${item.name} — ${item.detail}`)
  }
  console.log('')
  console.log(`检查项 ${checks.length} 条，失败 ${failures.length} 条`)
  console.log(`HTTP 明细 ${HTTP_OUT}`)
  console.log(`WS 明细 ${WS_OUT}`)
  console.log(`浏览器明细 ${BROWSER_OUT}`)
  console.log(`结果 ${failures.length === 0 ? 'PASS' : 'FAIL'}`)
  if (failures.length > 0) {
    process.exitCode = 1
  }
}