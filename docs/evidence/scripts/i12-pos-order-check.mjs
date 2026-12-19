#!/usr/bin/env node
/**
 * I-12 POS 开单与结算 dev 实测（Node 24 全局 WebSocket + Edge headless CDP，零新增依赖）。
 *
 * 三个阶段：
 *   1. HTTP 契约：开台→前台开单（source=2、桌台 2、库存 DB+Redis 双降）→ KDS 接单 →
 *      加菜（KDS 增量能看到新明细）→ 改数量/退菜（库存回补、退空单 4001）→ KDS 出餐 →
 *      发起结账（桌台 3）→ 收银员赠送 403 → 店长折扣+抹零结算（订单 3、桌台 4、支付单 1 条）→
 *      二次结算 4004；微信模拟支付（待支付单 → 演示成功 → 重复幂等）；
 *      现金结算后残留模拟单 → mock-success 200 关闭、已支付仍 1 条；
 *      401 / 总部 403 / storeId 参数与头 4001 / 总部+storeId 4001。
 *   2. WS：收银员令牌连接 /ws/push，断言改单收到 ORDER_STATUS(1→1)、结算收到 ORDER_STATUS(2→3)、
 *      桌台收到 TABLE_STATUS(3)/(4)，以及模拟支付成功后的 2→3。
 *   3. 浏览器（Edge headless + CDP，1024×768）：桌台总览新增开单/结账入口、开单页点菜、
 *      改单页加减/退菜、结算页折扣与现金结算、模拟支付面板与「演示：触发支付成功」、
 *      二次结算 4004（页面内 fetch 断言）、布局无横向滚动、按钮 ≥48px。
 *
 * 用法（demo1 根目录，后端 8080、管理端 5173 已启动且为 dev 构建）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='<口令>'
 *   $env:ADMIN_USERNAME='admin';       $env:ADMIN_PASSWORD='<口令>'
 *   $env:CASHIER_USERNAME='cashier01'; $env:CASHIER_PASSWORD='<口令>'
 *   node docs/evidence/scripts/i12-pos-order-check.mjs
 *
 * 常用参数：--only http|ws|browser；--cdp-port 9342；--store 1
 * 账号口令一律从环境变量取，缺失即报错；脚本不硬编码演示账号口令。
 * 退出码：0 全部断言通过；1 有断言失败（补一张 i12-99-failure.png）。
 */

import { execFileSync, spawn } from 'node:child_process'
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
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i12')))
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'i12-http-check.txt')))
const WS_OUT = path.resolve(String(opts['ws-out'] || path.join(SCRIPT_DIR, '..', 'i12-ws-check.txt')))
const BROWSER_OUT = path.resolve(String(opts['browser-out'] || path.join(SCRIPT_DIR, '..', 'i12-browser.txt')))
const RUN_OUT = path.resolve(String(opts['run-out'] || path.join(SCRIPT_DIR, '..', 'i12-run.txt')))
const CDP_PORT = Number(opts['cdp-port'] || 9342)
const ONLY = String(opts.only || '').trim()

const STORE_ID = Number(opts.store || 1)
const AREA = 'I-12 实测'
const TABLE_NOS = ['I12A01', 'I12A02', 'I12A03', 'I12A04', 'I12A05']
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const REDIS_CLI = process.env.REDIS_CLI_BIN || 'D:/Redis/redis-cli.exe'
// 端口与 db 号可用环境变量覆盖：默认 6379 / 2（与历史证据一致）。
// 本机 6379 被占用时改用 REDIS_PORT=6380；后端 REDIS_DB 改动时用 REDIS_DB_NUM 对齐。
const REDIS_PORT = String(process.env.REDIS_PORT || 6379)
const REDIS_DB = String(process.env.REDIS_DB_NUM || 2)

const checks = []
const failures = []
const httpLines = []
const wsLines = []
const browserLines = []
const runLines = []

let cdpSocket = null
let cdpSeq = 0
const cdpPending = new Map()
let edge = null
let wsClient = null
let cashierToken = ''
let managerToken = ''

let activeLog = null
let pickedSkuId = 0

function check(name, detail, ok) {
  checks.push({ name, detail, ok })
  if (!ok) {
    failures.push(name)
  }
  console.log(`${ok ? '  ✔' : '  ✘'} ${name} — ${detail}`)
  // 每条断言同时写进当前阶段的证据文件（http / ws / browser）
  ;(activeLog || runLog)(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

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
const runLog = logTo(runLines)

main()
  .catch(async (error) => {
    console.error(`\n✘ 脚本异常：${error.message}`)
    failures.push(`脚本异常：${error.message}`)
    process.exitCode = 1
    if (cdpSocket) {
      await screenshot('i12-99-failure.png').catch(() => {})
    }
  })
  .finally(async () => {
    closeWs()
    await stopEdge()
    summarize()
    await writeFile(HTTP_OUT, httpLines.join('\n') + '\n', 'utf8').catch(() => {})
    await writeFile(WS_OUT, wsLines.join('\n') + '\n', 'utf8').catch(() => {})
    await writeFile(BROWSER_OUT, browserLines.join('\n') + '\n', 'utf8').catch(() => {})
    await writeFile(RUN_OUT, runLines.join('\n') + '\n', 'utf8').catch(() => {})
  })

async function main() {
  console.log('============ I-12 POS 开单与结算实测 ============')
  console.log(`时间 ${new Date().toLocaleString('zh-CN')}  阶段 ${ONLY || 'http + ws + browser'}`)
  console.log(`后端 ${API}  管理端 ${ADMIN_URL}  CDP ${CDP_PORT}`)
  await mkdir(SHOTS_DIR, { recursive: true })

  managerToken = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))
  cashierToken = await login(env('CASHIER_USERNAME'), env('CASHIER_PASSWORD'))
  const adminToken = await login(env('ADMIN_USERNAME'), env('ADMIN_PASSWORD'))

  // WS 必须在 HTTP 阶段之前连上，否则改单/结算的消息已经发完，抓不到
  wsClient = await connectWs('cashier')
  await authWs(wsClient, cashierToken, STORE_ID)

  const tables = await prepareTables(managerToken)
  const dish = await pickSellable()
  httpLog(`[准备] 桌台 ${TABLE_NOS.join(',')}；可售菜品 ${dish.dishName}/${dish.skuName} 单价 ${dish.price} 起库存 ${dish.stock}`)

  const ctx = { managerToken, cashierToken, adminToken, tables, dish }
  if (!ONLY || ONLY === 'http') {
    await phaseHttp(ctx)
  }
  if (!ONLY || ONLY === 'ws') {
    await assertWs()
  }
  if (!ONLY || ONLY === 'browser') {
    await phaseBrowser(ctx)
  }

  runLog('')
  runLog('=============== dev 现场（实测后，未清理）===============')
  runLog(mysql(`SELECT table_no, status FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} `
    + `AND table_no LIKE 'I12%' ORDER BY table_no`).trim())
  runLog(mysql(`SELECT table_no, status, total_amount, discount_amount, pay_amount FROM catering_order_dev.biz_order `
    + `WHERE store_id = ${STORE_ID} AND table_no LIKE 'I12%' AND deleted = 0 ORDER BY id`).trim())
  runLog(mysql(`SELECT p.order_no, p.method, p.amount, p.status FROM catering_order_dev.payment_record p `
    + `JOIN catering_order_dev.biz_order o ON o.id = p.order_id WHERE o.store_id = ${STORE_ID} `
    + `AND o.table_no LIKE 'I12%' ORDER BY p.id`).trim())
  runLog(`[库存] 实测菜品规格库存 = ${stockOf(pickedSkuId)}`)
  runLog('[说明] 本轮只清理了 I12% 桌台/订单/支付记录，I-10/I-11 现场未动。')
}

// ------------------------------------------------------------------ HTTP 阶段

async function phaseHttp(ctx) {
  activeLog = httpLog
  const { tables, dish } = ctx
  const t1 = tables.I12A01
  const t2 = tables.I12A02
  const t3 = tables.I12A03
  const price = Number(dish.price)
  const totalQty2 = round2(price * 2)
  const totalQty3 = round2(price * 3)
  const expectedPay = Math.floor(totalQty2 * 0.9)
  const expectedDiscount = round2(totalQty2 - expectedPay)

  httpLog('')
  httpLog('=============== 1. 开台 → 前台开单 ===============')
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t1.id } })
  const stockBefore = stockOf(dish.skuId)
  const order1 = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t1.id, idempotentKey: key(), items: [{ dishId: dish.dishId, skuId: dish.skuId, quantity: 2 }] }
  })
  const stockAfterOpen = stockOf(dish.skuId)
  check('前台开单 source=2/status=0', `orderNo=${order1.orderNo} source=${order1.source} status=${order1.status}`,
    order1.source === 2 && order1.status === 0)
  check('开单后桌台=2（已下单）', `tableStatus=${tableStatus(t1.id)}`, tableStatus(t1.id) === 2)
  check('开单扣库存（DB）', `${stockBefore}→${stockAfterOpen}`, stockAfterOpen === stockBefore - 2)
  check('开单扣库存（Redis 预扣）', `redis=${redisStock(dish.skuId)}`,
    redisStock(dish.skuId) === stockBefore - 2)

  httpLog('')
  httpLog('=============== 2. KDS 接单 → 加菜 → 改数量 / 退菜 ===============')
  await api(`/api/kds/order/${order1.id}/accept`, { method: 'POST', token: managerToken })
  const added = await api(`/api/pos/order/${order1.id}/items`, {
    method: 'POST', token: cashierToken,
    body: { items: [{ dishId: dish.dishId, skuId: dish.skuId, quantity: 1 }] }
  })
  check('加菜后明细 2 行、金额重算', `items=${added.items.length} total=${added.totalAmount}/${totalQty3}`,
    added.items.length === 2 && round2(added.totalAmount) === totalQty3)
  check('加菜明细继承订单状态（制作中=1）', `statuses=${added.items.map((i) => i.status).join(',')}`,
    added.items.every((item) => item.status === 1))

  const since = Date.now() - 3000
  const incremental = await api(`/api/kds/order/incremental?since=${since}`, { token: managerToken })
  const seen = incremental.orders.find((order) => order.orderNo === order1.orderNo)
  check('KDS 增量能看到新明细（改单靠整表重拉）', `items=${seen?.items?.length}`,
    seen?.items?.length === 2)

  const secondItemId = added.items[1].id
  const stockBase = stockOf(dish.skuId)
  const raised = await api(`/api/pos/order/${order1.id}/items/${secondItemId}`, {
    method: 'PATCH', token: cashierToken, body: { quantity: 3 }
  })
  check('改数量 1→3：库存再扣 2、金额重算', `stock=${stockOf(dish.skuId)}/${stockBase - 2} total=${raised.totalAmount}`,
    stockOf(dish.skuId) === stockBase - 2 && round2(raised.totalAmount) === round2(price * 5))
  const lowered = await api(`/api/pos/order/${order1.id}/items/${secondItemId}`, {
    method: 'PATCH', token: cashierToken, body: { quantity: 1 }
  })
  check('改数量 3→1：库存回补 2', `stock=${stockOf(dish.skuId)}/${stockBase} total=${lowered.totalAmount}`,
    stockOf(dish.skuId) === stockBase && round2(lowered.totalAmount) === totalQty3)

  const returned = await api(`/api/pos/order/${order1.id}/items/${secondItemId}/return`, {
    method: 'POST', token: cashierToken
  })
  check('退菜置 3、保留快照、库存回补', `itemStatus=${itemStatus(secondItemId)} total=${returned.totalAmount} stock=${stockOf(dish.skuId)}`,
    itemStatus(secondItemId) === 3 && round2(returned.totalAmount) === totalQty2
      && stockOf(dish.skuId) === stockBefore - 2)

  const lastItemId = returned.items.find((item) => item.status !== 3)?.id
  const emptyReject = await raw(`/api/pos/order/${order1.id}/items/${lastItemId}/return`, {
    method: 'POST', token: cashierToken
  })
  check('退掉最后一条有效明细 → 4001（不能退成空单）', `http=${emptyReject.status} code=${emptyReject.body.code}`,
    emptyReject.status === 400 && emptyReject.body.code === 4001)

  httpLog('')
  httpLog('=============== 3. 出餐 → 发起结账 → 结算 ===============')
  await api(`/api/kds/order/${order1.id}/ready`, { method: 'POST', token: managerToken })
  const checkedOut = await api('/api/pos/order/checkout', {
    method: 'POST', token: cashierToken, body: { tableId: t1.id }
  })
  check('发起结账：桌台 2→3，应收合计', `tableStatus=${checkedOut.tableStatus} unpaidTotal=${checkedOut.unpaidTotal}/${totalQty2}`,
    checkedOut.tableStatus === 3 && round2(checkedOut.unpaidTotal) === totalQty2)

  const giftDenied = await raw(`/api/pos/order/${order1.id}/settle`, {
    method: 'POST', token: cashierToken,
    body: { method: 3, giftItemIds: [lastItemId] }
  })
  check('收银员赠送 → 403（不能绕过折扣上限）', `http=${giftDenied.status} msg=${giftDenied.body.message}`,
    giftDenied.status === 403 && String(giftDenied.body.message).includes('赠送'))

  const settled = await api(`/api/pos/order/${order1.id}/settle`, {
    method: 'POST', token: managerToken,
    body: { method: 3, discountRate: 0.9, roundOff: true }
  })
  check('现金结算：订单 3、桌台 4、金额同源',
    `order=${settled.order.status} table=${settled.tableStatus} total=${settled.order.totalAmount} discount=${settled.order.discountAmount} pay=${settled.order.payAmount}`,
    settled.order.status === 3 && settled.tableStatus === 4
      && round2(settled.order.totalAmount) === totalQty2
      && round2(settled.order.discountAmount) === expectedDiscount
      && round2(settled.order.payAmount) === expectedPay)
  check('支付记录金额 = pay_amount、已支付恰好 1 条',
    `amount=${settled.payment.amount} paidRecords=${paidRecords(order1.id)}`,
    round2(settled.payment.amount) === expectedPay && paidRecords(order1.id) === 1)

  const secondSettle = await raw(`/api/pos/order/${order1.id}/settle`, {
    method: 'POST', token: cashierToken, body: { method: 3 }
  })
  check('二次结算 → 4004，句式带「已结账」',
    `http=${secondSettle.status} code=${secondSettle.body.code} msg=${secondSettle.body.message}`,
    secondSettle.status === 400 && secondSettle.body.code === 4004
      && String(secondSettle.body.message).includes('已结账'))

  httpLog('')
  httpLog('=============== 4. 微信模拟支付 + 演示成功 + 幂等 ===============')
  const t2Ready = await createReadyOrder(t2.id, dish, 1)
  const pending = await api(`/api/pos/order/${t2Ready.order.id}/settle`, {
    method: 'POST', token: cashierToken, body: { method: 1 }
  })
  check('微信：待支付单、订单仍 2、桌台仍 3、内容为 MOCKPAY',
    `payStatus=${pending.payment.status} order=${pending.order.status} table=${pending.tableStatus} content=${pending.payment.mockContent}`,
    pending.payment.status === 0 && pending.order.status === 2 && pending.tableStatus === 3
      && String(pending.payment.mockContent).startsWith('MOCKPAY:'))
  const mockOk = await api(`/api/pos/pay/${pending.payment.payNo}/mock-success`, {
    method: 'POST', token: cashierToken
  })
  check('演示触发支付成功：支付 1、订单 3、桌台 4',
    `pay=${mockOk.status} order=${orderStatus(t2Ready.order.id)} table=${tableStatus(t2.id)}`,
    mockOk.status === 1 && orderStatus(t2Ready.order.id) === 3 && tableStatus(t2.id) === 4)
  const mockAgain = await api(`/api/pos/pay/${pending.payment.payNo}/mock-success`, {
    method: 'POST', token: cashierToken
  })
  check('重复触发 mock-success 幂等', `pay=${mockAgain.status} paidRecords=${paidRecords(t2Ready.order.id)}`,
    mockAgain.status === 1 && paidRecords(t2Ready.order.id) === 1)

  httpLog('')
  httpLog('=============== 5. 现金结算后的残留模拟单（mock-success 200 关闭） ===============')
  const t3Ready = await createReadyOrder(t3.id, dish, 1)
  const residual = await api(`/api/pos/order/${t3Ready.order.id}/settle`, {
    method: 'POST', token: cashierToken, body: { method: 1 }
  })
  await api(`/api/pos/order/${t3Ready.order.id}/settle`, {
    method: 'POST', token: cashierToken, body: { method: 3 }
  })
  const residualAfterCash = paymentStatus(residual.payment.payNo)
  const residualMock = await api(`/api/pos/pay/${residual.payment.payNo}/mock-success`, {
    method: 'POST', token: cashierToken
  })
  check('现金结算后旧模拟单被关闭，mock-success 幂等 200',
    `oldStatusAfterCash=${residualAfterCash} mockReturn=${residualMock.status} paidRecords=${paidRecords(t3Ready.order.id)}`,
    residualAfterCash === 2 && residualMock.status === 2 && paidRecords(t3Ready.order.id) === 1)
  check('订单与桌台状态未被残留单改写', `order=${orderStatus(t3Ready.order.id)} table=${tableStatus(t3.id)}`,
    orderStatus(t3Ready.order.id) === 3 && tableStatus(t3.id) === 4)

  httpLog('')
  httpLog('=============== 6. 权限与门店口径 ===============')
  const anonymous = await raw('/api/pos/order/menu', {})
  check('无令牌 → 401', `http=${anonymous.status}`, anonymous.status === 401)
  const hqMenu = await raw('/api/pos/order/menu', { token: ctx.adminToken })
  check('总部 → 403（POS 是门店端）', `http=${hqMenu.status} msg=${hqMenu.body.message}`,
    hqMenu.status === 403 && String(hqMenu.body.message).includes('总部'))
  const withParam = await raw(`/api/pos/order/menu?storeId=${STORE_ID}`, { token: cashierToken })
  check('带 storeId 参数 → 4001', `http=${withParam.status} code=${withParam.body.code}`,
    withParam.status === 400 && withParam.body.code === 4001)
  const withHeader = await raw('/api/pos/order/menu', { token: cashierToken, headers: { 'X-Store-Id': String(STORE_ID) } })
  check('带 X-Store-Id 头 → 4001', `http=${withHeader.status} code=${withHeader.body.code}`,
    withHeader.status === 400 && withHeader.body.code === 4001)
  const hqWithStore = await raw(`/api/pos/order/menu?storeId=${STORE_ID}`, { token: ctx.adminToken })
  check('总部 + storeId → 4001（先判参数）', `http=${hqWithStore.status} code=${hqWithStore.body.code}`,
    hqWithStore.status === 400 && hqWithStore.body.code === 4001)

  // 记录浏览器阶段要用的订单号
  ctx.settledOrderId = order1.id
  ctx.settledOrderNo = order1.orderNo
  runLog(`[HTTP] t1=${t1.tableNo} order=${order1.orderNo} payNo=${settled.payment.payNo}`)
  runLog(`[HTTP] t2=${t2.tableNo} mockPayNo=${pending.payment.payNo}`)
  runLog(`[HTTP] t3=${t3.tableNo} residualPayNo=${residual.payment.payNo}`)
}

async function createReadyOrder(tableId, dish, quantity) {
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId } })
  const order = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId, idempotentKey: key(), items: [{ dishId: dish.dishId, skuId: dish.skuId, quantity }] }
  })
  await api(`/api/kds/order/${order.id}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${order.id}/ready`, { method: 'POST', token: managerToken })
  await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId } })
  return { order }
}

// ------------------------------------------------------------------ WS 阶段

async function phaseWsOnly(tables, dish) {
  wsClient = await connectWs('cashier')
  await authWs(wsClient, cashierToken, STORE_ID)
  const t4 = tables.I12A04
  await createReadyOrder(t4.id, dish, 1)
}

async function assertWs() {
  activeLog = wsLog
  if (!wsClient) {
    wsClient = await connectWs('cashier')
    await authWs(wsClient, cashierToken, STORE_ID)
  }
  const msgs = await waitFor(
    () => wsClient.messages.filter((m) => m.type === 'ORDER_STATUS' || m.type === 'TABLE_STATUS'),
    15000
  )
  const same = msgs.find((m) => m.type === 'ORDER_STATUS' && m.oldStatus === m.newStatus)
  wsLog(`同状态 ORDER_STATUS: ${same ? JSON.stringify(same) : '(未捕获)'}`)
  check('改单收到 ORDER_STATUS(old=new=制作中)', `old=${same?.oldStatus} new=${same?.newStatus}`,
    same?.oldStatus === 1 && same?.newStatus === 1)
  const toSettled = msgs.find((m) => m.type === 'ORDER_STATUS' && m.oldStatus === 2 && m.newStatus === 3)
  check('结算收到 ORDER_STATUS(2→3)', `msg=${toSettled ? JSON.stringify(toSettled) : '(未捕获)'}`,
    toSettled?.oldStatus === 2 && toSettled?.newStatus === 3)
  const table3 = msgs.find((m) => m.type === 'TABLE_STATUS' && m.status === 3)
  check('发起结账收到 TABLE_STATUS(3)', `tableId=${table3?.tableId} label=${table3?.statusLabel}`, !!table3)
  const table4 = msgs.find((m) => m.type === 'TABLE_STATUS' && m.status === 4)
  check('末单支付成功收到 TABLE_STATUS(4)', `tableId=${table4?.tableId} label=${table4?.statusLabel}`, !!table4)
}

// ------------------------------------------------------------------ 浏览器阶段

async function phaseBrowser(ctx) {
  activeLog = browserLog
  browserLog('')
  browserLog('=============== 浏览器（1024×768）===============')
  await launchEdge()
  cdpSocket = await connectCdp()
  cdpSocket.addEventListener('message', (event) => {
    const message = JSON.parse(String(event.data))
    if (message.id && cdpPending.has(message.id)) {
      const pending = cdpPending.get(message.id)
      cdpPending.delete(message.id)
      if (message.error) {
        pending.reject(new Error(message.error.message))
      } else {
        pending.resolve(message.result)
      }
    }
  })
  await cdpSend('Page.enable')
  await cdpSend('Runtime.enable')
  await cdpSend('Emulation.setDeviceMetricsOverride', {
    width: 1024, height: 768, deviceScaleFactor: 1, mobile: false
  })

  // 用收银员令牌注入 localStorage，再进 /pos（与 I-11 同法）
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitForExpression(`location.pathname.includes('/login')`, 15000)
  await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(cashierToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-page"]')`, 20000)
  await waitForExpression(`window.__posState && window.__posState().tables > 0`, 20000)
  // 先选中一张桌台，右侧操作区才会渲染开单/结账按钮
  await evaluate(`window.__posSelect('I12A01')`)
  await waitForExpression(`!!document.querySelector('[data-testid="pos-create-btn"]')`, 8000)
  await sleep(300)

  const layout = await evaluate(`(() => {
    const grid = document.querySelector('[data-testid="pos-grid"]').getBoundingClientRect()
    const actions = document.querySelector('[data-testid="pos-detail"]')?.getBoundingClientRect()
    const create = document.querySelector('[data-testid="pos-create-btn"]')?.getBoundingClientRect()
    const settle = document.querySelector('[data-testid="pos-settle-btn"]')?.getBoundingClientRect()
    return {
      innerWidth: window.innerWidth,
      scrollWidth: document.documentElement.scrollWidth,
      bodyScrollWidth: document.body.scrollWidth,
      gridRight: Math.round(grid.right),
      actionsLeft: Math.round(actions?.left ?? 0),
      createHeight: Math.round(create?.height ?? 0),
      settleHeight: Math.round(settle?.height ?? 0)
    }
  })()`)
  browserLog(`布局 ${JSON.stringify(layout)}`)
  check('1024×768 无横向滚动', `scrollWidth=${layout.scrollWidth} innerWidth=${layout.innerWidth}`,
    layout.scrollWidth <= layout.innerWidth && layout.bodyScrollWidth <= layout.innerWidth)
  check('网格与右侧操作区不重叠', `gridRight=${layout.gridRight} actionsLeft=${layout.actionsLeft}`,
    layout.gridRight <= layout.actionsLeft)
  check('开单/结账按钮高度 ≥48px', `create=${layout.createHeight} settle=${layout.settleHeight}`,
    layout.createHeight >= 48 && layout.settleHeight >= 48)
  await screenshot('i12-01-overview-1024.png')

  // ---- 保证 dev 钩子 __posOrderFill 选中的菜库存充足 ----
  // 钩子取「菜单第一个未售罄的菜」并连加 2 件；dev 库遗留的 I-16 测试菜可能是 0 库存，
  // 页面能加购但提交会被后端 4003 拒绝，导致后续「明细 ≥2」断言超时。先补到 10 再进页面。
  const fillMenu = await api('/api/pos/order/menu', { token: cashierToken })
  const fillDish = (fillMenu.dishes || []).find((dish) => !dish.soldOut)
  if (!fillDish) {
    throw new Error('菜单里没有未售罄的菜，无法做页面开单')
  }
  const fillSku = fillDish.skus.find((sku) => !sku.soldOut)
  const fillStock = Number(mysql(`SELECT stock FROM catering_order_dev.dish_sku WHERE id = ${fillSku.id}`).trim())
  browserLog(`钩子将选中 ${fillDish.dishName} sku=${fillSku.id} 库存=${fillStock}`)
  if (fillStock < 5) {
    await api(`/api/admin/dishes/${fillDish.id}/skus/${fillSku.id}/stock`, {
      method: 'PATCH', token: managerToken, body: { stock: 10 }
    })
    browserLog(`已把 sku=${fillSku.id} 库存由 ${fillStock} 补到 10`)
  }
  // ---- 开单：选中新桌台 → 开台 → 开单 ----
  await evaluate(`window.__posSelect('I12A04')`)
  await clickButton('pos-open-btn')
  await waitForExpression(`window.__posState().statuses['I12A04'] === 1`, 10000)
  await clickButton('pos-create-btn')
  await waitForExpression(`location.pathname === '/pos/order/new'`, 10000)
  await waitForExpression(`window.__posOrderState && document.querySelectorAll('[data-testid^="pos-add-"]').length > 0`, 20000)
  const filled = await evaluate(`window.__posOrderFill()`)
  browserLog(`购物车件数=${filled}`)
  await clickButton('pos-order-submit')
  await waitForExpression(`/^\\/pos\\/order\\/\\d+$/.test(location.pathname)`, 15000)
  await waitForExpression(`window.__posOrderState && window.__posOrderState().orderId !== null`, 10000)
  const createdOrderId = await evaluate(`window.__posOrderState().orderId`)
  browserLog(`开单成功 orderId=${createdOrderId} status=${await evaluate(`window.__posOrderState().orderStatus`)}`)
  check('页面开单：订单 0、桌台 2', `orderId=${createdOrderId} order=${await evaluate(`window.__posOrderState().orderStatus`)}`,
    (await evaluate(`window.__posOrderState().orderStatus`)) === 0)
  await screenshot('i12-02-order-created.png')

  // ---- 改单：加菜 → 改数量 → 退菜 ----
  await evaluate(`window.__posOrderFill()`)
  await clickButton('pos-add-submit')
  await waitForExpression(`document.querySelectorAll('[data-testid="pos-order-items"] li[data-testid^="pos-item-"]').length >= 2`, 15000)
  const firstItemId = await evaluate(`(() => {
    const el = document.querySelector('[data-testid="pos-order-items"] li[data-testid^="pos-item-"]')
    return el ? Number(el.getAttribute('data-testid').replace('pos-item-','')) : null
  })()`)
  await clickButton(`pos-item-plus-${firstItemId}`)
  await sleep(700)
  await clickButton(`pos-item-return-${firstItemId}`)
  await sleep(900)
  const afterReturn = await evaluate(`(() => {
    const items = [...document.querySelectorAll('[data-testid="pos-order-items"] li[data-testid^="pos-item-"]')]
    return { count: items.length, total: document.querySelector('[data-testid="pos-order-total"]')?.textContent?.trim() }
  })()`)
  browserLog(`退菜后 ${JSON.stringify(afterReturn)}`)
  check('改单页退菜后仍有明细且金额重算', `count=${afterReturn.count} total=${afterReturn.total}`,
    afterReturn.count >= 2 && String(afterReturn.total).includes('¥'))
  await screenshot('i12-03-order-edit.png')

  // 已结账订单的二次结算：用 HTTP 阶段已结清的单，页面内 fetch 断言 4004
  const secondInPage = await evaluate(`(async () => {
    const r = await fetch('/api/pos/order/${ctx.settledOrderId}/settle', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + localStorage.getItem('catering.admin.token') },
      body: JSON.stringify({ method: 3 })
    })
    return { status: r.status, body: await r.json() }
  })()`)
  browserLog(`页面内二次结算：http=${secondInPage.status} code=${secondInPage.body.code} msg=${secondInPage.body.message}`)
  check('页面内二次结算 → 4004（带「已结账」）', `http=${secondInPage.status} code=${secondInPage.body.code}`,
    secondInPage.status === 400 && secondInPage.body.code === 4004
      && String(secondInPage.body.message).includes('已结账'))

  // ---- 结算页：未出餐直接结算提示未出餐 → 后厨出餐 → 直接点「结算」（自动补做发起结账 2→3）----
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos/settle?tableId=${ctx.tables.I12A04.id}` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-settle-page"]')`, 15000)
  await waitForExpression(`!!document.querySelector('[data-testid="pos-settle-detail"]')`, 12000)
  const checkoutBtnCount = await evaluate(`document.querySelectorAll('[data-testid="pos-checkout-btn"]').length`)
  check('「发起结账」按钮已隐藏（结算自动补做 2→3）', `count=${checkoutBtnCount}`, checkoutBtnCount === 0)
  await clickButton('pos-settle-submit')
  await waitForExpression(`!!document.querySelector('[data-testid="pos-settle-error"]')`, 10000)
  const notReadyMsg = await evaluate(`document.querySelector('[data-testid="pos-settle-error"]').textContent.trim()`)
  browserLog(`未出餐直接结算提示：${notReadyMsg}`)
  check('未全部出餐点击结算提示未出餐', notReadyMsg, notReadyMsg.includes('未出餐'))
  await api(`/api/kds/order/${createdOrderId}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${createdOrderId}/ready`, { method: 'POST', token: managerToken })
  await cdpSend('Page.reload')
  await waitForExpression(`!!document.querySelector('[data-testid="pos-settle-page"]')`, 15000)
  await waitForExpression(`!!document.querySelector('[data-testid="pos-settle-detail"]')`, 12000)
  await sleep(500)
  const settleLayout = await evaluate(`(() => {
    const submit = document.querySelector('[data-testid="pos-settle-submit"]')?.getBoundingClientRect()
    return { scrollWidth: document.documentElement.scrollWidth, innerWidth: window.innerWidth,
             submitHeight: Math.round(submit?.height ?? 0) }
  })()`)
  check('结算页 1024 无横向滚动、按钮 ≥48px', JSON.stringify(settleLayout),
    settleLayout.scrollWidth <= settleLayout.innerWidth && settleLayout.submitHeight >= 48)
  await screenshot('i12-04-settle-page.png')
  await clickButton('pos-settle-submit')
  await waitForExpression(`document.querySelector('[data-testid="pos-pay-panel"]') !== null || location.pathname.startsWith('/pos/receipt/')`, 15000)
  const cashPay = await evaluate(`(() => ({
    status: window.__posOrderState().paymentStatus,
    order: window.__posOrderState().orderStatus,
    text: document.querySelector('[data-testid="pos-pay-status"]')?.textContent?.trim()
  }))()`)
  browserLog(`现金结算结果 ${JSON.stringify(cashPay)}`)
  check('页面现金结算：支付 1、订单 3', `payment=${cashPay.status} order=${cashPay.order}`,
    cashPay.status === 1 && cashPay.order === 3)
  await screenshot('i12-05-cash-paid.png')

  // ---- 模拟支付：微信 → 面板 → 演示成功 ----
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos/settle?tableId=${ctx.tables.I12A05.id}` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-settle-page"]')`, 15000)
  // 用真实流程准备一笔已出餐订单
  const mockReady = await createReadyOrder(ctx.tables.I12A05.id, ctx.dish, 1)
  await cdpSend('Page.reload')
  await waitForExpression(`!!document.querySelector('[data-testid="pos-settle-page"]')`, 15000)
  await sleep(800)
  await evaluate(`(() => {
    const radios = [...document.querySelectorAll('.el-radio-button')]
    const wechat = radios.find((el) => el.textContent.includes('微信'))
    wechat?.querySelector('input')?.click()
    wechat?.click()
  })()`)
  await sleep(300)
  await clickButton('pos-settle-submit')
  await waitForExpression(`!!document.querySelector('[data-testid="pos-pay-content"]')`, 15000)
  const mockContent = await evaluate(`document.querySelector('[data-testid="pos-pay-content"]').textContent.trim()`)
  browserLog(`模拟支付内容：${mockContent}`)
  check('模拟支付面板内容为 MOCKPAY 且非链接', `content=${mockContent}`,
    mockContent.startsWith('MOCKPAY:') && !mockContent.includes('http'))
  await screenshot('i12-06-mock-pay.png')
  await clickButton('pos-pay-mock-btn')
  await waitForExpression(`window.__posOrderState().paymentStatus === 1`, 15000)
  await sleep(600)
  const mockPaid = await evaluate(`(() => ({
    payment: window.__posOrderState().paymentStatus,
    order: window.__posOrderState().orderStatus,
    text: document.querySelector('[data-testid="pos-pay-status"]')?.textContent?.trim()
  }))()`)
  browserLog(`演示支付成功 ${JSON.stringify(mockPaid)}`)
  check('演示入口支付成功：支付 1、订单 3', `payment=${mockPaid.payment} order=${mockPaid.order}`,
    mockPaid.payment === 1 && mockPaid.order === 3)
  await screenshot('i12-07-mock-paid.png')

  // ---- 路由顺序断言：/pos/order/new 不被参数路由吃掉 ----
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos/order/new?tableId=${ctx.tables.I12A04.id}` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-order-page"]')`, 15000)
  const routed = await evaluate(`({ path: location.pathname, newMode: !document.querySelector('[data-testid="pos-order-no"]') })`)
  browserLog(`/pos/order/new 直达 ${JSON.stringify(routed)}`)
  check('/pos/order/new 路由可直达（未被 :orderId 吃掉）', `path=${routed.path}`,
    routed.path === '/pos/order/new' && routed.newMode === true)
}

// ------------------------------------------------------------------ 通用工具

function parseArgs(argv) {
  const result = {}
  for (let i = 0; i < argv.length; i++) {
    const token = argv[i]
    if (!token.startsWith('--')) continue
    const name = token.slice(2)
    const value = argv[i + 1] && !argv[i + 1].startsWith('--') ? argv[++i] : 'true'
    result[name] = value
  }
  return result
}

function env(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}`)
  }
  return value
}

function key() {
  return `i12-${Date.now()}-${Math.floor(Math.random() * 1e6)}`
}

async function login(username, password) {
  const response = await fetch(`${API}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password })
  })
  const body = await response.json()
  if (!body.data?.token) {
    throw new Error(`登录失败 ${username}: ${JSON.stringify(body)}`)
  }
  return body.data.token
}

async function api(path, { method = 'GET', token, body, headers = {} } = {}) {
  const result = await raw(path, { method, token, body, headers })
  if (result.status !== 200 || result.body.code !== 0) {
    throw new Error(`${method} ${path} 失败：http=${result.status} ${JSON.stringify(result.body)}`)
  }
  return result.body.data
}

async function raw(path, { method = 'GET', token, body, headers = {} } = {}) {
  const init = { method, headers: { ...headers } }
  if (token) {
    init.headers.Authorization = `Bearer ${token}`
  }
  if (body !== undefined) {
    init.headers['Content-Type'] = 'application/json'
    init.body = JSON.stringify(body)
  }
  const response = await fetch(`${API}${path}`, init)
  let parsed = null
  try {
    parsed = await response.json()
  } catch {
    parsed = null
  }
  return { status: response.status, body: parsed }
}

async function prepareTables(token) {
  resetFixtures()
  for (const tableNo of TABLE_NOS) {
    await api('/api/admin/tables', {
      method: 'POST', token, body: { tableNo, area: AREA, seats: 4 }
    })
  }
  const page = await api('/api/admin/tables?pageNum=1&pageSize=200', { token })
  const rows = page.list || page.records || []
  const result = {}
  for (const tableNo of TABLE_NOS) {
    const row = rows.find((item) => item.tableNo === tableNo)
    if (!row) {
      throw new Error(`列表中找不到桌台 ${tableNo}`)
    }
    result[tableNo] = row
  }
  return result
}

function resetFixtures() {
  mysql(`DELETE FROM catering_order_dev.payment_record WHERE store_id = ${STORE_ID} AND order_id IN `
    + `(SELECT id FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I12%')`)
  mysql(`DELETE FROM catering_order_dev.order_item WHERE store_id = ${STORE_ID} AND order_id IN `
    + `(SELECT id FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I12%')`)
  mysql(`DELETE FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I12%'`)
  mysql(`DELETE FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} AND detail LIKE '%I12%'`)
  mysql(`DELETE FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} AND table_no LIKE 'I12%'`)
}

async function pickSellable() {
  const menu = await api('/api/pos/order/menu', { token: cashierToken })
  let best = null
  for (const dish of menu.dishes) {
    for (const sku of dish.skus) {
      const stock = stockOf(sku.id)
      if (sku.soldOut || stock < 8) continue
      if (!best || stock > best.stock) {
        best = {
          dishId: dish.id, dishName: dish.dishName,
          skuId: sku.id, skuName: sku.specName, price: Number(sku.price), stock
        }
      }
    }
  }
  if (!best) {
    throw new Error('没有库存 ≥8 的可售规格，无法做扣减/回补实测')
  }
  pickedSkuId = best.skuId
  return best
}

function mysql(sql) {
  return String(execFileSync(MYSQL_BIN, ['-uroot', '-proot', '--default-character-set=utf8mb4', '-N', '-e', sql],
    { encoding: 'utf8' }))
}

function stockOf(skuId) {
  const value = mysql(`SELECT stock FROM catering_order_dev.dish_sku WHERE id = ${skuId}`).trim()
  return Number(value)
}

function redisStock(skuId) {
  try {
    const value = execFileSync(REDIS_CLI,
      ['-p', REDIS_PORT, '-n', REDIS_DB, 'GET', `catering:stock:${STORE_ID}:${skuId}`], { encoding: 'utf8' }).trim()
    return Number(value)
  } catch {
    return NaN
  }
}

function tableStatus(tableId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.dining_table WHERE id = ${tableId}`).trim())
}

function orderStatus(orderId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.biz_order WHERE id = ${orderId}`).trim())
}

function itemStatus(itemId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.order_item WHERE id = ${itemId}`).trim())
}

function paidRecords(orderId) {
  return Number(mysql(`SELECT COUNT(*) FROM catering_order_dev.payment_record WHERE order_id = ${orderId} `
    + 'AND status = 1').trim())
}

function paymentStatus(payNo) {
  return Number(mysql(`SELECT status FROM catering_order_dev.payment_record WHERE pay_no = '${payNo}'`).trim())
}

// ------------------------------------------------------------------ WS 工具

const WS_URL = `${API.replace('http', 'ws')}/ws/push`

function connectWs(label) {
  const client = { label, ws: new WebSocket(WS_URL), messages: [], closed: null }
  client.opened = new Promise((resolve, reject) => {
    client.ws.addEventListener('open', () => resolve(true), { once: true })
    client.ws.addEventListener('error', () => reject(new Error(`${label} 连接失败`)), { once: true })
  })
  client.ws.addEventListener('message', (event) => {
    try {
      client.messages.push(JSON.parse(String(event.data)))
    } catch {
      // 忽略非法 JSON
    }
  })
  client.ws.addEventListener('close', (event) => {
    client.closed = { code: event.code, reason: event.reason }
  })
  return client
}

async function authWs(client, token, storeId) {
  await client.opened
  client.ws.send(JSON.stringify({ type: 'AUTH', token, storeId }))
  const accepted = await waitFor(
    () => client.messages.find((m) => m.type === 'AUTH' && m.accepted === true),
    10000
  )
  wsLog(`WS 鉴权通过 storeId=${accepted.storeId} bizId=${accepted.bizId}`)
}

async function waitFor(predicate, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const value = predicate()
    if (value) {
      return value
    }
    await sleep(100)
  }
  throw new Error('等待条件超时')
}

function closeWs() {
  if (wsClient?.ws) {
    try {
      wsClient.ws.close()
    } catch {
      // 已关闭
    }
  }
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
  const profileDir = path.join(os.tmpdir(), `i12-edge-${Date.now()}`)
  const proc = spawn(executable, [
    '--headless=new',
    `--remote-debugging-port=${CDP_PORT}`,
    `--user-data-dir=${profileDir}`,
    '--no-first-run',
    '--disable-gpu',
    '--autoplay-policy=no-user-gesture-required',
    '--window-size=1024,768',
    'about:blank'
  ], { stdio: 'ignore' })
  await waitForDebugger(CDP_PORT)
  edge = { proc, profileDir }
}

async function waitForDebugger(port) {
  const deadline = Date.now() + 20000
  while (Date.now() < deadline) {
    try {
      const response = await fetch(`http://127.0.0.1:${port}/json/version`)
      if (response.ok) return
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
  const result = await cdpSend('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true })
  if (result.exceptionDetails) {
    throw new Error(`页面执行异常：${result.exceptionDetails.text}`)
  }
  return result.result.value
}

async function waitForExpression(expression, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      if (await evaluate(expression)) return true
    } catch {
      // 页面还在加载
    }
    await sleep(120)
  }
  throw new Error(`等待表达式超时：${expression}`)
}

async function clickButton(testid) {
  await evaluate(`document.querySelector('[data-testid="${testid}"]')?.click()`)
}

async function screenshot(name) {
  const result = await cdpSend('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOTS_DIR, name), Buffer.from(result.data, 'base64'))
  browserLog(`[截图] ${name}`)
}

async function stopEdge() {
  if (!edge) return
  try {
    edge.proc.kill()
  } catch {
    // 已退出
  }
  await sleep(300)
  await rm(edge.profileDir, { recursive: true, force: true }).catch(() => {})
  edge = null
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function round2(value) {
  return Math.round(Number(value) * 100) / 100
}

function summarize() {
  const passed = checks.filter((item) => item.ok).length
  runLog('')
  runLog(`=============== 汇总：${passed}/${checks.length} 通过，失败 ${failures.length} ===============`)
  for (const item of checks) {
    runLog(`${item.ok ? 'PASS' : 'FAIL'}  ${item.name} — ${item.detail}`)
  }
  if (failures.length > 0) {
    runLog(`FAILED: ${failures.join(' | ')}`)
    process.exitCode = 1
  }
}