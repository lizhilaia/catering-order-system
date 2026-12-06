#!/usr/bin/env node
/**
 * I-13 POS 小票 dev 实测（Node 24 全局 WebSocket + Edge headless CDP，零新增依赖）。
 *
 * 阶段：
 *   1. HTTP：开台→开单→KDS 接单/出餐→发起结账→现金结算（订单 3、桌台 4）→
 *      GET 小票逐项比对（门店/桌号/订单号/时间/明细/合计优惠应收/支付方式/收银员/printCount=0）→
 *      打印日志第 1 次（打印小票/PRINTED）→ 重打第 2 次（重打小票/BLOCKED）→ 支付记录与订单状态不变；
 *      未结账订单 4004；401/总部 403/总部+storeId 4001/参数与头 4001/他店 403/404；
 *      last-settled：最近一张、无则 404、他店桌台 403、storeId 4001。
 *   2. 浏览器（1024×768）：微信模拟支付 → 轮询与演示入口双路径 → 只自动打印一次（日志恰好 1 条）；
 *      小票 DOM 与接口逐项一致；重打后页脚刷新为第 2 次；dev 钩子关闭 beforeprint 观测构造 BLOCKED；
 *      print 媒体下只显示小票；总览「重打小票」入口直达小票页且不自动打印。
 *
 * 用法（demo1 根目录，8080/5173 已启动且为 dev 构建）：
 *   $env:MANAGER_USERNAME='manager01';  $env:MANAGER_PASSWORD='<口令>'
 *   $env:MANAGER2_USERNAME='manager02'; $env:MANAGER2_PASSWORD='<口令>'
 *   $env:ADMIN_USERNAME='admin';        $env:ADMIN_PASSWORD='<口令>'
 *   $env:CASHIER_USERNAME='cashier01';  $env:CASHIER_PASSWORD='<口令>'
 *   node docs/evidence/scripts/i13-receipt-check.mjs
 *
 * 退出码：0 全部断言通过；1 有断言失败（补一张 i13-99-failure.png）。
 * 无头环境限制：window.print() 不弹对话框，用户取消不可构造；BLOCKED 用 dev 钩子构造并如实登记。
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
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i13')))
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'i13-http-check.txt')))
const BROWSER_OUT = path.resolve(String(opts['browser-out'] || path.join(SCRIPT_DIR, '..', 'i13-browser.txt')))
const RUN_OUT = path.resolve(String(opts['run-out'] || path.join(SCRIPT_DIR, '..', 'i13-run.txt')))
const CDP_PORT = Number(opts['cdp-port'] || 9344)
const ONLY = String(opts.only || '').trim()
const STORE_ID = Number(opts.store || 1)
const TABLE_NOS = ['I13A01', 'I13A02', 'I13B01']
const AREA = 'I-13 小票区'
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'

let managerToken = ''
let cashierToken = ''
let adminToken = ''
let manager2Token = ''
let cashierRealName = ''
let storeName = ''
let picked = null

const checks = []
const failures = []
let activeLog = null
let httpLog = (line) => console.log(line)
let browserLog = (line) => console.log(line)
let runLog = (line) => console.log(line)

let edge = null
let cdpSocket = null
let cdpSeq = 0
const cdpPending = new Map()

function parseArgs(argv) {
  const result = {}
  for (let i = 0; i < argv.length; i++) {
    const item = argv[i]
    if (item.startsWith('--')) {
      const key = item.slice(2)
      const next = argv[i + 1]
      if (next && !next.startsWith('--')) {
        result[key] = next
        i++
      } else {
        result[key] = true
      }
    }
  }
  return result
}

function env(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}（口令不硬编码，必须从环境变量取）`)
  }
  return value
}

function check(name, detail, ok) {
  checks.push({ name, detail, ok })
  if (!ok) {
    failures.push(name)
  }
  console.log(`${ok ? '  ✔' : '  ✘'} ${name} — ${detail}`)
  ;(activeLog || runLog)(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

async function main() {
  await mkdir(SHOTS_DIR, { recursive: true })
  const stamp = new Date()
  runLog(`I-13 小票 dev 实测  开始=${stamp.toISOString()}  store=${STORE_ID}`)

  managerToken = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))
  cashierToken = await login(env('CASHIER_USERNAME'), env('CASHIER_PASSWORD'))
  adminToken = await login(env('ADMIN_USERNAME'), env('ADMIN_PASSWORD'))
  manager2Token = await login(env('MANAGER2_USERNAME'), env('MANAGER2_PASSWORD'))
  cashierRealName = mysql(`SELECT real_name FROM catering_order_dev.sys_user WHERE username = 'cashier01'`).trim()
  storeName = mysql(`SELECT store_name FROM catering_order_dev.store WHERE id = ${STORE_ID}`).trim()
  const tables = await prepareTables()
  picked = await pickSellable()
  runLog(`[准备] 桌台 ${TABLE_NOS.join(',')}；菜品 ${picked.dishName}/${picked.skuName} 单价 ${picked.price}；`
    + `门店 ${storeName}；收银员 ${cashierRealName}`)

  const ctx = { tables }
  if (!ONLY || ONLY === 'http') {
    await phaseHttp(ctx)
  }
  if (!ONLY || ONLY === 'browser') {
    await phaseBrowser(ctx)
  }

  runLog('')
  runLog('=============== dev 现场（实测后，未清理）===============')
  runLog(mysql(`SELECT table_no, status FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} `
    + `AND table_no LIKE 'I13%' ORDER BY table_no`).trim())
  runLog(mysql(`SELECT order_no, table_no, status, total_amount, discount_amount, pay_amount FROM `
    + `catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I13%' AND deleted = 0 ORDER BY id`)
    .trim())
  runLog(mysql(`SELECT order_no, method, amount, status FROM catering_order_dev.payment_record WHERE store_id = `
    + `${STORE_ID} AND order_id IN (SELECT id FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} `
    + `AND table_no LIKE 'I13%') ORDER BY id`).trim())
  runLog(mysql(`SELECT action, object_id, detail FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} `
    + `AND action IN ('打印小票','重打小票') AND object_id IN (SELECT id FROM catering_order_dev.biz_order `
    + `WHERE store_id = ${STORE_ID} AND table_no LIKE 'I13%') ORDER BY id`).trim())
  runLog('[说明] 只清理/创建 I13% 桌台与订单；I-10/I-11/I-12 现场未动。')

  summarize()
  await stopEdge()
}

// ------------------------------------------------------------------ HTTP 阶段

async function phaseHttp(ctx) {
  activeLog = httpLog
  httpLog('')
  httpLog('=============== 1. 结算一单，准备小票数据 ===============')
  const t1 = ctx.tables.I13A01
  const t2 = ctx.tables.I13A02
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t1.id } })
  const order1 = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t1.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 2 }] }
  })
  await api(`/api/kds/order/${order1.id}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${order1.id}/ready`, { method: 'POST', token: managerToken })
  await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId: t1.id } })
  const settled = await api(`/api/pos/order/${order1.id}/settle`, {
    method: 'POST', token: cashierToken, body: { method: 3 }
  })
  check('现金结算：订单 3、桌台 4、支付记录 1 条', `order=${settled.order.status} table=${settled.tableStatus}`,
    settled.order.status === 3 && settled.tableStatus === 4 && paidCount(order1.id) === 1)

  httpLog('')
  httpLog('=============== 2. 小票内容与订单逐项一致 ===============')
  const receipt = await api(`/api/pos/order/${order1.id}/receipt`, { token: cashierToken })
  const price = Number(picked.price)
  const expectedTotal = round2(price * 2)
  check('门店与桌号', `store=${receipt.storeName} table=${receipt.tableNo}`,
    receipt.storeName === storeName && receipt.tableNo === 'I13A01')
  check('订单编号一致', `receipt=${receipt.orderNo} order=${settled.order.orderNo}`,
    receipt.orderNo === settled.order.orderNo)
  check('下单/结账/打印时间为服务端格式化字符串',
    `created=${receipt.createdAt} settled=${receipt.settledAt} printed=${receipt.printedAt}`,
    isTime(receipt.createdAt) && isTime(receipt.settledAt) && isTime(receipt.printedAt))
  check('明细 1 行且菜名/规格/数量/单价/金额一致',
    `items=${receipt.items.length} ${receipt.items[0]?.dishName}/${receipt.items[0]?.skuName} x${receipt.items[0]?.quantity}`,
    receipt.items.length === 1 && receipt.items[0].dishName === picked.dishName
      && receipt.items[0].skuName === picked.skuName && receipt.items[0].quantity === 2
      && Number(receipt.items[0].price) === price
      && round2(receipt.items[0].amount) === expectedTotal)
  check('合计/优惠/应收 = 订单落库值',
    `total=${receipt.totalAmount} discount=${receipt.discountAmount} pay=${receipt.payAmount}`,
    round2(receipt.totalAmount) === expectedTotal && round2(receipt.discountAmount) === 0
      && round2(receipt.payAmount) === expectedTotal)
  check('支付方式取 status=1（现金）、收银员取结算操作人',
    `method=${receipt.paymentMethod}/${receipt.paymentMethodLabel} cashier=${receipt.cashier}`,
    receipt.paymentMethod === 3 && receipt.paymentMethodLabel === '现金'
      && receipt.mockPayment === false && receipt.cashier === cashierRealName)
  check('首次访问 printCount=0（页脚显示第 1 次）', `printCount=${receipt.printCount}`,
    receipt.printCount === 0)

  httpLog('')
  httpLog('=============== 3. 打印记录：第 1 次 / 重打第 2 次，均不动支付记录 ===============')
  const first = await api(`/api/pos/order/${order1.id}/receipt/log`, {
    method: 'POST', token: cashierToken, body: { result: 'PRINTED' }
  })
  const firstDetail = mysql(`SELECT detail FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} `
    + `AND object_type = 'biz_order' AND object_id = ${order1.id} ORDER BY id DESC LIMIT 1`).trim()
  check('首次打印：printCount=1、action=打印小票、detail 含第1次与应收',
    `count=${first.printCount} action=${first.action} detail=${firstDetail}`,
    first.printCount === 1 && first.action === '打印小票'
      && firstDetail.includes('第1次打印') && firstDetail.includes('结果=PRINTED')
      && firstDetail.includes(`应收=${expectedTotal.toFixed(2)}`))
  check('首次打印前后支付记录与订单状态不变',
    `paid=${paidCount(order1.id)} status=${orderStatus(order1.id)}`,
    paidCount(order1.id) === 1 && orderStatus(order1.id) === 3 && tableStatus(t1.id) === 4)

  const second = await api(`/api/pos/order/${order1.id}/receipt/log`, {
    method: 'POST', token: cashierToken, body: { result: 'BLOCKED' }
  })
  const secondDetail = mysql(`SELECT detail FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} `
    + `AND object_type = 'biz_order' AND object_id = ${order1.id} ORDER BY id DESC LIMIT 1`).trim()
  check('重打：printCount=2、action=重打小票、detail 含第2次与 BLOCKED',
    `count=${second.printCount} action=${second.action}`,
    second.printCount === 2 && second.action === '重打小票'
      && secondDetail.includes('第2次打印') && secondDetail.includes('结果=BLOCKED'))
  check('重打后支付记录仍 1 条、金额不变、订单仍 3',
    `paid=${paidCount(order1.id)} amount=${paidAmount(order1.id)} status=${orderStatus(order1.id)}`,
    paidCount(order1.id) === 1 && Number(paidAmount(order1.id)) === expectedTotal
      && orderStatus(order1.id) === 3)
  const afterLogs = await api(`/api/pos/order/${order1.id}/receipt`, { token: cashierToken })
  check('日志后 printCount 递增为 2', `printCount=${afterLogs.printCount}`, afterLogs.printCount === 2)

  httpLog('')
  httpLog('=============== 4. 未结账订单拒绝打印（4004）===============')
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t2.id } })
  const order2 = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t2.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 1 }] }
  })
  await api(`/api/kds/order/${order2.id}/accept`, { method: 'POST', token: managerToken })
  const rejected = await raw(`/api/pos/order/${order2.id}/receipt`, { token: cashierToken })
  check('未结账打印被拒 4004，message 带「制作中」且 data=null',
    `http=${rejected.status} code=${rejected.body?.code} message=${rejected.body?.message}`,
    rejected.status === 400 && rejected.body?.code === 4004
      && String(rejected.body?.message).includes('「制作中」')
      && String(rejected.body?.message).includes('不允许打印小票')
      && rejected.body?.data === null)
  const rejectedLog = await raw(`/api/pos/order/${order2.id}/receipt/log`, {
    method: 'POST', token: cashierToken, body: { result: 'PRINTED' }
  })
  check('未结账写打印日志同样 4004', `code=${rejectedLog.body?.code}`, rejectedLog.body?.code === 4004)

  httpLog('')
  httpLog('=============== 5. 权限与门店口径 ===============')
  const anonymous = await raw(`/api/pos/order/${order1.id}/receipt`)
  check('无令牌 401', `http=${anonymous.status}`, anonymous.status === 401)
  const hq = await raw(`/api/pos/order/${order1.id}/receipt`, { token: adminToken })
  check('总部 403', `http=${hq.status}`, hq.status === 403)
  const hqStore = await raw(`/api/pos/order/${order1.id}/receipt?storeId=${STORE_ID}`, { token: adminToken })
  check('总部 + storeId 先 4001（不写成 403）', `http=${hqStore.status} code=${hqStore.body?.code}`,
    hqStore.status === 400 && hqStore.body?.code === 4001)
  const param = await raw(`/api/pos/order/${order1.id}/receipt?storeId=${STORE_ID}`, { token: cashierToken })
  check('storeId 参数 4001', `code=${param.body?.code}`, param.body?.code === 4001)
  const header = await raw(`/api/pos/order/${order1.id}/receipt`, {
    token: cashierToken, headers: { 'X-Store-Id': String(STORE_ID) }
  })
  check('X-Store-Id 头 4001', `code=${header.body?.code}`, header.body?.code === 4001)
  const otherStore = await raw(`/api/pos/order/${order1.id}/receipt`, { token: manager2Token })
  check('他店账号访问本店订单 403', `http=${otherStore.status} code=${otherStore.body?.code}`,
    otherStore.status === 403 && otherStore.body?.code === 403)
  const missing = await raw('/api/pos/order/99999999/receipt', { token: cashierToken })
  check('不存在订单 404', `http=${missing.status}`, missing.status === 404)

  httpLog('')
  httpLog('=============== 6. last-settled 补打入口 ===============')
  const latest = await api(`/api/pos/order/table/${t1.id}/last-settled`, { token: cashierToken })
  check('last-settled 取本桌最近已结账订单，只返回 3 个定位字段',
    `orderId=${latest.orderId} keys=${Object.keys(latest).join(',')}`,
    latest.orderId === order1.id && Object.keys(latest).length === 3 && isTime(latest.settledAt))
  const none = await raw(`/api/pos/order/table/${t2.id}/last-settled`, { token: cashierToken })
  check('未结账桌台 last-settled 404', `http=${none.status}`, none.status === 404)
  const otherTable = mysql(`SELECT id FROM catering_order_dev.dining_table WHERE store_id <> ${STORE_ID} `
    + `AND deleted = 0 ORDER BY id LIMIT 1`).trim()
  if (otherTable) {
    const other = await raw(`/api/pos/order/table/${otherTable}/last-settled`, { token: cashierToken })
    check('他店桌台 last-settled 403', `table=${otherTable} http=${other.status}`, other.status === 403)
  } else {
    check('他店桌台 last-settled 403', 'dev 无他店桌台，跳过', false)
  }
  const latestParam = await raw(`/api/pos/order/table/${t1.id}/last-settled?storeId=${STORE_ID}`,
    { token: cashierToken })
  check('last-settled 带 storeId 4001', `code=${latestParam.body?.code}`, latestParam.body?.code === 4001)
}

// ------------------------------------------------------------------ 浏览器阶段

async function phaseBrowser(ctx) {
  activeLog = browserLog
  browserLog('')
  browserLog('=============== 7. 浏览器：微信模拟支付 → 双路径只自动打印一次 ===============')
  const t3 = ctx.tables.I13B01
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t3.id } })
  const order = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t3.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 1 }] }
  })
  await api(`/api/kds/order/${order.id}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${order.id}/ready`, { method: 'POST', token: managerToken })
  await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId: t3.id } })

  await launchEdge()
  cdpSocket = await connectCdp()
  await cdpSend('Page.enable', {})
  await cdpSend('Runtime.enable', {})
  await cdpSend('Emulation.setDeviceMetricsOverride', {
    width: 1024, height: 768, deviceScaleFactor: 1, mobile: false
  })
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitForExpression(`location.pathname.includes('/login')`, 15000)
  await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(cashierToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos/settle?tableId=${t3.id}` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-settle-detail"]')`, 20000)
  await selectWechat()
  await clickButton('pos-settle-submit')
  await waitForExpression(`!!document.querySelector('[data-testid="pos-pay-mock-btn"]')`, 15000)
  // 轮询仍在进行时点「演示：触发支付成功」——模拟两条成功路径并发
  await clickButton('pos-pay-mock-btn')
  await waitForExpression(`location.pathname.startsWith('/pos/receipt/')`, 20000)
  await waitForExpression(`window.__posReceiptState && window.__posReceiptState().printedOnce === true`, 20000)
  await sleep(2500) // 让轮询分支也走完，验证去重
  const pathNow = await evaluate('location.pathname + location.search')
  check('微信结算后进入小票页（auto 参数已被消费）', `url=${pathNow}`,
    pathNow === `/pos/receipt/${order.id}`)
  check('轮询 + 演示入口双路径只自动打印一次（日志恰好 1 条）',
    `logs=${printLogs(order.id)} paid=${paidCount(order.id)}`,
    printLogs(order.id) === 1 && paidCount(order.id) === 1)

  browserLog('')
  browserLog('=============== 8. 小票 DOM 与接口逐项一致 ===============')
  const receipt = await api(`/api/pos/order/${order.id}/receipt`, { token: cashierToken })
  const dom = await evaluate(`(() => {
    const text = (testid) => document.querySelector('[data-testid="' + testid + '"]')?.textContent?.trim() ?? null
    return {
      store: text('pos-receipt-store'),
      table: text('pos-receipt-table'),
      orderNo: text('pos-receipt-order-no'),
      created: text('pos-receipt-created'),
      settled: text('pos-receipt-settled'),
      total: text('pos-receipt-total'),
      discount: text('pos-receipt-discount'),
      pay: text('pos-receipt-pay'),
      method: text('pos-receipt-method'),
      cashier: text('pos-receipt-cashier'),
      seq: text('pos-receipt-seq'),
      printedAt: text('pos-receipt-printed-at'),
      items: document.querySelectorAll('[data-testid="pos-receipt-items"] li').length,
      sheetWidth: document.querySelector('[data-testid="pos-receipt-sheet"]')?.getBoundingClientRect().width ?? 0,
      scrollWidth: document.documentElement.scrollWidth,
      innerWidth: window.innerWidth,
      printBtnHeight: document.querySelector('[data-testid="pos-receipt-print-btn"]')?.getBoundingClientRect().height ?? 0
    }
  })()`)
  check('DOM 门店/桌号/订单号一致',
    `store=${dom.store} table=${dom.table} order=${dom.orderNo}`,
    dom.store === receipt.storeName && dom.table === receipt.tableNo && dom.orderNo === receipt.orderNo)
  check('DOM 下单/结账时间与接口一致',
    `created=${dom.created} settled=${dom.settled}`,
    dom.created === receipt.createdAt && dom.settled === receipt.settledAt)
  check('DOM 合计/优惠/应收一致',
    `total=${dom.total} discount=${dom.discount} pay=${dom.pay}`,
    dom.total === `¥${Number(receipt.totalAmount).toFixed(2)}`
      && dom.discount === `-¥${Number(receipt.discountAmount).toFixed(2)}`
      && dom.pay === `¥${Number(receipt.payAmount).toFixed(2)}`)
  check('DOM 支付方式与收银员一致',
    `method=${dom.method} cashier=${dom.cashier}`,
    String(dom.method).startsWith(receipt.paymentMethodLabel)
      && String(dom.method).includes('模拟支付') && dom.cashier === receipt.cashier)
  check('页脚首次为「第 1 次打印」且时间为服务端格式',
    `seq=${dom.seq} printedAt=${dom.printedAt}`,
    dom.seq === '第 1 次打印' && isTime(dom.printedAt))
  check('小票为 58mm 宽、页面无横向滚动、打印按钮 ≥48px',
    `sheet=${Math.round(dom.sheetWidth)} scroll=${dom.scrollWidth}/${dom.innerWidth} btn=${Math.round(dom.printBtnHeight)}`,
    dom.sheetWidth >= 200 && dom.sheetWidth <= 240
      && dom.scrollWidth <= dom.innerWidth + 1 && dom.printBtnHeight >= 48)
  await screenshot('i13-01-receipt-auto.png')

  browserLog('')
  browserLog('=============== 9. 重打：页脚刷新为第 2 次，支付记录不变 ===============')
  await clickButton('pos-receipt-print-btn')
  await waitForExpression(`document.querySelector('[data-testid="pos-receipt-seq"]')?.textContent.includes('第 2 次')`, 15000)
  const seqAfter = await evaluate(`document.querySelector('[data-testid="pos-receipt-seq"]').textContent.trim()`)
  check('重打后页脚刷新为「第 2 次打印」', `seq=${seqAfter}`, seqAfter === '第 2 次打印')
  check('重打后日志 2 条、支付记录仍 1 条、订单仍 3、桌台 4',
    `logs=${printLogs(order.id)} paid=${paidCount(order.id)} order=${orderStatus(order.id)} table=${tableStatus(t3.id)}`,
    printLogs(order.id) === 2 && paidCount(order.id) === 1
      && orderStatus(order.id) === 3 && tableStatus(t3.id) === 4)
  await screenshot('i13-02-receipt-reprint.png')

  browserLog('')
  browserLog('=============== 10. BLOCKED 分支（dev 钩子构造，无头环境不可真实构造）===============')
  await evaluate('window.__posReceiptDisableBeforeprint && window.__posReceiptDisableBeforeprint()')
  await clickButton('pos-receipt-print-btn')
  await waitForExpression(`document.querySelector('[data-testid="pos-receipt-notice"]')?.textContent.includes('BLOCKED')`, 15000)
  const blockedDetail = mysql(`SELECT detail FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} `
    + `AND action IN ('打印小票','重打小票') AND object_id = ${order.id} ORDER BY id DESC LIMIT 1`).trim()
  check('BLOCKED 有提示且写日志（detail 含 结果=BLOCKED）',
    `logs=${printLogs(order.id)} detail=${blockedDetail}`,
    printLogs(order.id) === 3 && blockedDetail.includes('结果=BLOCKED') && blockedDetail.includes('第3次打印'))
  await screenshot('i13-03-blocked.png')

  browserLog('')
  browserLog('=============== 11. print 媒体只输出小票 ===============')
  await cdpSend('Emulation.setEmulatedMedia', { media: 'print' })
  const printMedia = await evaluate(`(() => {
    const header = document.querySelector('.pos-receipt-page > .bar')
    const sheet = document.querySelector('[data-testid="pos-receipt-sheet"]')
    return {
      header: getComputedStyle(header).visibility,
      sheet: getComputedStyle(sheet).visibility
    }
  })()`)
  check('print 媒体下按钮/导航隐藏、小票可见', `header=${printMedia.header} sheet=${printMedia.sheet}`,
    printMedia.header === 'hidden' && printMedia.sheet === 'visible')
  await screenshot('i13-04-print-media.png')
  await cdpSend('Emulation.setEmulatedMedia', { media: '' })

  browserLog('')
  browserLog('=============== 12. 总览「重打小票」入口（不自动打印）===============')
  const logsBefore = printLogs(order.id)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-page"]')`, 20000)
  await waitForExpression(`window.__posState && window.__posState().tables > 0`, 20000)
  await evaluate(`window.__posSelect && window.__posSelect('I13B01')`)
  await waitForExpression(`!!document.querySelector('[data-testid="pos-reprint-btn"]')`, 10000)
  await screenshot('i13-05-overview-reprint.png')
  await clickButton('pos-reprint-btn')
  await waitForExpression(`location.pathname === '/pos/receipt/${order.id}'`, 15000)
  await waitForExpression(`window.__posReceiptState && window.__posReceiptState().printedOnce === false`, 15000)
  await sleep(1500)
  const logsAfter = printLogs(order.id)
  check('总览补打入口直达小票页且不自动打印（日志仍 3 条）',
    `url=${await evaluate('location.pathname')} logs=${logsBefore}->${logsAfter}`,
    logsAfter === logsBefore && logsBefore === 3)

  browserLog('')
  browserLog('[说明] 无头 Edge 不弹打印对话框：本次自动/重打均记为 PRINTED（beforeprint 已触发），'
    + 'BLOCKED 由 dev 钩子关闭 beforeprint 观测构造；用户取消与硬件失败不可检测，未做任何声称。')
}

// ------------------------------------------------------------------ 辅助

function key() {
  return `i13-${Date.now()}-${Math.floor(Math.random() * 1e6)}`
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

async function prepareTables() {
  resetFixtures()
  for (const tableNo of TABLE_NOS) {
    await api('/api/admin/tables', {
      method: 'POST', token: managerToken, body: { tableNo, area: AREA, seats: 4 }
    })
  }
  const page = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: managerToken })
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
  const scope = `SELECT id FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} `
    + `AND table_no LIKE 'I13%'`
  mysql(`DELETE FROM catering_order_dev.payment_record WHERE order_id IN (${scope})`)
  mysql(`DELETE FROM catering_order_dev.order_item WHERE order_id IN (${scope})`)
  mysql(`DELETE FROM catering_order_dev.operation_log WHERE object_id IN (${scope})`)
  mysql(`DELETE FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I13%'`)
  mysql(`DELETE FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} AND table_no LIKE 'I13%'`)
}

async function pickSellable() {
  const menu = await api('/api/pos/order/menu', { token: cashierToken })
  let best = null
  for (const dish of menu.dishes) {
    for (const sku of dish.skus) {
      const stock = stockOf(sku.id)
      if (sku.soldOut || stock < 4) continue
      if (!best || stock > best.stock) {
        best = {
          dishId: dish.id, dishName: dish.dishName,
          skuId: sku.id, skuName: sku.specName, price: Number(sku.price), stock
        }
      }
    }
  }
  if (!best) {
    throw new Error('没有库存 ≥4 的可售规格')
  }
  return best
}

function mysql(sql) {
  return String(execFileSync(MYSQL_BIN, ['-uroot', '-proot', '--default-character-set=utf8mb4', '-N', '-e', sql],
    { encoding: 'utf8' }))
}

function stockOf(skuId) {
  return Number(mysql(`SELECT stock FROM catering_order_dev.dish_sku WHERE id = ${skuId}`).trim())
}

function printLogs(orderId) {
  return Number(mysql(`SELECT COUNT(*) FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} `
    + `AND object_type = 'biz_order' AND object_id = ${orderId} `
    + `AND action IN ('打印小票','重打小票')`).trim())
}

function paidCount(orderId) {
  return Number(mysql(`SELECT COUNT(*) FROM catering_order_dev.payment_record WHERE order_id = ${orderId} `
    + `AND status = 1`).trim())
}

function paidAmount(orderId) {
  return Number(mysql(`SELECT amount FROM catering_order_dev.payment_record WHERE order_id = ${orderId} `
    + `AND status = 1 LIMIT 1`).trim())
}

function orderStatus(orderId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.biz_order WHERE id = ${orderId}`).trim())
}

function tableStatus(tableId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.dining_table WHERE id = ${tableId}`).trim())
}

function isTime(value) {
  return /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(String(value ?? ''))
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
  const profileDir = path.join(os.tmpdir(), `i13-edge-${Date.now()}`)
  const proc = spawn(executable, [
    '--headless=new',
    `--remote-debugging-port=${CDP_PORT}`,
    `--user-data-dir=${profileDir}`,
    '--no-first-run',
    '--disable-gpu',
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
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data)
    if (message.id && cdpPending.has(message.id)) {
      const pending = cdpPending.get(message.id)
      cdpPending.delete(message.id)
      if (message.error) {
        pending.reject(new Error(`CDP 错误：${message.error.message}`))
      } else {
        pending.resolve(message.result)
      }
    }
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

async function selectWechat() {
  await evaluate(`(() => {
    const group = document.querySelector('[data-testid="pos-method-group"]')
    const target = Array.from(group?.querySelectorAll('.el-radio-button') ?? [])
      .find((item) => item.textContent.includes('微信'))
    target?.querySelector('input')?.click()
  })()`)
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

async function writeOutputs() {
  const lines = checks.map((item) => `${item.ok ? 'PASS' : 'FAIL'}  ${item.name} — ${item.detail}`)
  runLog('')
  const http = lines.slice(0, checks.filter((item) => item.name.startsWith('HTTP')).length)
  await writeFile(HTTP_OUT, http.join('\n') + '\n', 'utf8').catch(() => {})
  await writeFile(BROWSER_OUT, lines.join('\n') + '\n', 'utf8').catch(() => {})
  await writeFile(RUN_OUT, lines.join('\n') + '\n', 'utf8').catch(() => {})
}

httpLog = (line) => {
  console.log(line)
  writeFile(HTTP_OUT, line + '\n', { flag: 'a' }).catch(() => {})
}
browserLog = (line) => {
  console.log(line)
  writeFile(BROWSER_OUT, line + '\n', { flag: 'a' }).catch(() => {})
}
runLog = (line) => {
  console.log(line)
  writeFile(RUN_OUT, line + '\n', { flag: 'a' }).catch(() => {})
}

await rm(HTTP_OUT, { force: true }).catch(() => {})
await rm(BROWSER_OUT, { force: true }).catch(() => {})
await rm(RUN_OUT, { force: true }).catch(() => {})

try {
  await main()
} catch (error) {
  console.error('实测失败：', error)
  if (edge && cdpSocket) {
    await screenshot('i13-99-failure.png').catch(() => {})
  }
  process.exitCode = 1
} finally {
  await stopEdge()
}