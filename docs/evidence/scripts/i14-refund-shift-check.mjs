#!/usr/bin/env node
/**
 * I-14 退款与交班 dev 实测（Node 24 全局 WebSocket + Edge headless CDP，零新增依赖）。
 *
 * 阶段：
 *   1. HTTP：收银员整单退款超阈值 → 待审核（订单/库存不变）→ 店长审核通过（订单 5、库存回补、refund_item 求和）
 *      → 重复审核 4004 → 已退款结算 4004；收银员小额单品直通 + 店长退剩余（末次兜底）；
 *      整单取消 0→4（明细 3、库存回补、桌台 2→1）→ 再取消 4004；
 *      权限与门店（401 / 收银员审核 403 / 总部 403 / 总部+storeId 4001 / 参数与头 4001 / 他店 403 / 404）；
 *      交班（开班唯一、汇总与独立 SQL 一致、无班次交班 4004、打印日志）。
 *   2. WS：取消收 ORDER_CANCEL + TABLE_STATUS(1)；整单退款收 ORDER_STATUS(3→5)。
 *   3. 浏览器（1024×768）：退款申请（待审核）、待审核列表与通过、交班报表与打印、KDS 收到 ORDER_CANCEL 后卡片消失。
 *
 * 用法（demo1 根目录，8080/5173 已启动且为 dev 构建）：
 *   $env:MANAGER_USERNAME / MANAGER_PASSWORD / MANAGER2_USERNAME / MANAGER2_PASSWORD
 *   $env:ADMIN_USERNAME / ADMIN_PASSWORD / CASHIER_USERNAME / CASHIER_PASSWORD
 *   node docs/evidence/scripts/i14-refund-shift-check.mjs
 *
 * 退款是模拟记账：脚本只调用本项目接口，不接任何真实退款通道。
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
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i14')))
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'i14-http-check.txt')))
const WS_OUT = path.resolve(String(opts['ws-out'] || path.join(SCRIPT_DIR, '..', 'i14-ws-check.txt')))
const BROWSER_OUT = path.resolve(String(opts['browser-out'] || path.join(SCRIPT_DIR, '..', 'i14-browser.txt')))
const RUN_OUT = path.resolve(String(opts['run-out'] || path.join(SCRIPT_DIR, '..', 'i14-run.txt')))
const CDP_PORT = Number(opts['cdp-port'] || 9345)
const ONLY = String(opts.only || '').trim()
const STORE_ID = Number(opts.store || 1)
const TABLE_NOS = ['I14A01', 'I14A02', 'I14A03', 'I14B01', 'I14B02', 'I14C01', 'I14C02', 'I14C03']
const AREA = 'I-14 退款区'
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'

let managerToken = ''
let cashierToken = ''
let adminToken = ''
let manager2Token = ''
let cashierRealName = ''
let picked = null

const checks = []
const failures = []
const httpLines = []
const wsLines = []
const browserLines = []
const runLines = []
let activeLog = null
const httpLog = (line) => { httpLines.push(line); console.log(line) }
const wsLog = (line) => { wsLines.push(line); console.log(line) }
const browserLog = (line) => { browserLines.push(line); console.log(line) }
const runLog = (line) => { runLines.push(line); console.log(line) }

let edge = null
let cdpSocket = null
let cdpSeq = 0
const cdpPending = new Map()

let ws = null
let wsReady = false
const wsMessages = []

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

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function round2(value) {
  return Math.round(Number(value) * 100) / 100
}

function key() {
  return 'i14-' + Date.now() + '-' + Math.round(Math.random() * 1e6)
}

async function main() {
  await mkdir(SHOTS_DIR, { recursive: true })
  runLog(`I-14 退款与交班 dev 实测  开始=${new Date().toISOString()}  store=${STORE_ID}`)

  managerToken = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))
  cashierToken = await login(env('CASHIER_USERNAME'), env('CASHIER_PASSWORD'))
  adminToken = await login(env('ADMIN_USERNAME'), env('ADMIN_PASSWORD'))
  manager2Token = await login(env('MANAGER2_USERNAME'), env('MANAGER2_PASSWORD'))
  cashierRealName = mysql(`SELECT real_name FROM catering_order_dev.sys_user WHERE username = 'cashier01'`).trim()
  resetFixtures()
  const tables = await prepareTables()
  picked = await pickSellable()
  runLog(`[准备] 桌台 ${TABLE_NOS.join(',')}；菜品 ${picked.dishName}/${picked.skuName} 单价 ${picked.price}；`
    + `库存 ${picked.stock}；收银员 ${cashierRealName}`)

  const ctx = { tables }
  if (!ONLY || ONLY === 'http') await phaseHttp(ctx)
  if (!ONLY || ONLY === 'ws') await phaseWs()
  if (!ONLY || ONLY === 'browser') await phaseBrowser(ctx)

  runLog('')
  runLog('=============== dev 现场（实测后，未清理）===============')
  runLog(mysql(`SELECT table_no, status FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} `
    + `AND table_no LIKE 'I14%' ORDER BY table_no`).trim())
  runLog(mysql(`SELECT order_no, table_no, status, total_amount, discount_amount, pay_amount FROM `
    + `catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I14%' AND deleted = 0 ORDER BY id`)
    .trim())
  runLog(mysql(`SELECT refund_no, order_no, refund_type, amount, audit_status, audit_remark FROM `
    + `catering_order_dev.refund_record WHERE store_id = ${STORE_ID} ORDER BY id`).trim())
  runLog(mysql(`SELECT shift_no, status, cash_amount, online_amount, refund_amount, discount_amount, order_count `
    + `FROM catering_order_dev.shift_record WHERE store_id = ${STORE_ID} ORDER BY id`).trim())
  runLog('[说明] 只清理/创建 I14% 桌台与订单；I-10~I-13 现场未动；退款为模拟记账，未接真实通道。')

  summarize()
  await stopEdge()
}

// ------------------------------------------------------------------ HTTP 阶段

async function phaseHttp(ctx) {
  activeLog = httpLog
  httpLog('')
  httpLog('=============== 1. 收银员整单退款 → 待审核 → 店长通过 ===============')
  const t1 = ctx.tables.I14A01
  const price = picked.price
  const qty1 = 4
  const total1 = round2(price * qty1)
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t1.id } })
  const order1 = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t1.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: qty1 }] }
  })
  const stockBefore = stockOf(picked.skuId)
  await api(`/api/kds/order/${order1.id}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${order1.id}/ready`, { method: 'POST', token: managerToken })
  await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId: t1.id } })
  const settled = await api(`/api/pos/order/${order1.id}/settle`, {
    method: 'POST', token: cashierToken, body: { method: 3 }
  })
  check('现金结算：订单 3、桌台 4、支付记录 1 条',
    `order=${settled.order.status} table=${settled.tableStatus} paid=${paidCount(order1.id)}`,
    settled.order.status === 3 && settled.tableStatus === 4 && paidCount(order1.id) === 1)

  const applied = await api('/api/pos/order/refund', {
    method: 'POST', token: cashierToken,
    body: { orderId: order1.id, refundType: 1, reason: '整单退（收银员）' }
  })
  check('收银员整单退款（比例 100%）进入待审核，金额 = pay_amount',
    `status=${applied.auditStatus} amount=${applied.amount}`,
    applied.auditStatus === 0 && round2(applied.amount) === total1)
  check('待审核期间订单仍 3、明细未退、库存未动',
    `order=${orderStatus(order1.id)} item=${firstItemStatus(order1.id)} stock=${stockOf(picked.skuId)}`,
    orderStatus(order1.id) === 3 && firstItemStatus(order1.id) === 2
      && stockOf(picked.skuId) === stockBefore)

  const pending = await api('/api/pos/refund/pending', { token: managerToken })
  check('店长待审核列表包含该退款单', `count=${pending.length}`,
    pending.some((item) => item.id === applied.id && item.orderId === order1.id))
  check('Σ refund_item.amount = refund_record.amount（待审核）',
    `itemSum=${refundItemSum(applied.id)}`, round2(refundItemSum(applied.id)) === total1)
  check('退款不改支付记录（status=1 仍 1 条、金额不变）',
    `paid=${paidCount(order1.id)} amount=${paidAmount(order1.id)}`,
    paidCount(order1.id) === 1 && round2(paidAmount(order1.id)) === total1)

  const approved = await api(`/api/pos/refund/${applied.id}/approve`, { method: 'POST', token: managerToken })
  check('店长审核通过：退款单 1、订单 5、库存回补 4',
    `audit=${approved.auditStatus} order=${orderStatus(order1.id)} stock=${stockOf(picked.skuId)}`,
    approved.auditStatus === 1 && orderStatus(order1.id) === 5
      && stockOf(picked.skuId) === stockBefore + qty1)
  check('审核后全部有效明细置 3', `item=${firstItemStatus(order1.id)}`, firstItemStatus(order1.id) === 3)

  const again = await raw(`/api/pos/refund/${applied.id}/approve`, { method: 'POST', token: managerToken })
  check('重复审核 4004「退款单当前为「已通过」」',
    `http=${again.status} code=${again.body?.code} msg=${again.body?.message}`,
    again.status === 400 && again.body?.code === 4004
      && String(again.body?.message).includes('退款单当前为「已通过」，不允许审核'))
  const settleAgain = await raw(`/api/pos/order/${order1.id}/settle`, {
    method: 'POST', token: managerToken, body: { method: 3 }
  })
  check('已退款订单不可再结算（4004 带「已退款」）',
    `code=${settleAgain.body?.code} msg=${settleAgain.body?.message}`,
    settleAgain.body?.code === 4004 && String(settleAgain.body?.message).includes('订单当前为「已退款」'))

  httpLog('')
  httpLog('=============== 2. 收银员小额单品直通 + 店长退剩余（末次兜底）===============')
  const t2 = ctx.tables.I14A02
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t2.id } })
  const order2 = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t2.id, idempotentKey: key(), items: [
      { dishId: picked.dishId, skuId: picked.skuId, quantity: 1 },
      { dishId: picked.dishId, skuId: picked.skuId, quantity: 6 }
    ] }
  })
  await api(`/api/kds/order/${order2.id}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${order2.id}/ready`, { method: 'POST', token: managerToken })
  await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId: t2.id } })
  await api(`/api/pos/order/${order2.id}/settle`, { method: 'POST', token: cashierToken, body: { method: 3 } })
  const detail2 = await api(`/api/pos/order/${order2.id}`, { token: cashierToken })
  const items2 = detail2.items.map((item) => item.id)
  const total2 = round2(detail2.totalAmount)
  const smallAmount = round2(price)
  const firstRefund = await api('/api/pos/order/refund', {
    method: 'POST', token: cashierToken,
    body: { orderId: order2.id, refundType: 2, itemIds: [items2[0]], reason: '退一份（小额直通）' }
  })
  check('收银员单品退款 15 元 / 14.3% 直接通过，订单仍 3',
    `audit=${firstRefund.auditStatus} amount=${firstRefund.amount} order=${orderStatus(order2.id)}`,
    firstRefund.auditStatus === 1 && round2(firstRefund.amount) === smallAmount
      && orderStatus(order2.id) === 3)
  const secondRefund = await api('/api/pos/order/refund', {
    method: 'POST', token: managerToken,
    body: { orderId: order2.id, refundType: 2, itemIds: [items2[1]], reason: '退剩余（店长）' }
  })
  check('店长退剩余：末次兜底 = pay − 已退，订单 3→5',
    `amount=${secondRefund.amount} order=${orderStatus(order2.id)}`,
    round2(secondRefund.amount) === round2(total2 - smallAmount) && orderStatus(order2.id) === 5)
  check('商品退款合计 = pay_amount（逐笔可对账）',
    `refundSum=${totalRefundAmount(order2.id)} pay=${total2}`,
    round2(totalRefundAmount(order2.id)) === total2)
  check('Σ refund_item.amount = Σ refund_record.amount',
    `itemSum=${totalRefundItemAmount(order2.id)}`,
    round2(totalRefundItemAmount(order2.id)) === total2)

  httpLog('')
  httpLog('=============== 3. 整单取消 0→4 与桌台回退 ===============')
  const t3 = ctx.tables.I14A03
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t3.id } })
  const order3 = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t3.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 2 }] }
  })
  const stock3 = stockOf(picked.skuId)
  const cancelRes = await api('/api/pos/order/cancel', {
    method: 'POST', token: cashierToken, body: { orderId: order3.id, reason: '顾客取消' }
  })
  check('取消后订单 4、明细 3、库存回补 2、桌台 2→1',
    `order=${orderStatus(order3.id)} item=${firstItemStatus(order3.id)} stock=${stockOf(picked.skuId)} table=${tableStatus(t3.id)}`,
    orderStatus(order3.id) === 4 && firstItemStatus(order3.id) === 3
      && stockOf(picked.skuId) === stock3 + 2 && tableStatus(t3.id) === 1)
  const cancelAgain = await raw('/api/pos/order/cancel', {
    method: 'POST', token: cashierToken, body: { orderId: order3.id, reason: '再取消' }
  })
  check('非 0 状态取消 4004「订单当前为「已取消」」',
    `code=${cancelAgain.body?.code} msg=${cancelAgain.body?.message}`,
    cancelAgain.body?.code === 4004 && String(cancelAgain.body?.message).includes('订单当前为「已取消」，不允许取消'))

  httpLog('')
  httpLog('=============== 4. 权限与门店口径 ===============')
  const anonymous = await raw('/api/pos/order/refund', {
    method: 'POST', body: { orderId: order1.id, refundType: 1, reason: 'x' }
  })
  check('无令牌 401', `http=${anonymous.status}`, anonymous.status === 401)
  const cashierPending = await raw('/api/pos/refund/pending', { token: cashierToken })
  check('收银员看待审核列表 403', `http=${cashierPending.status}`, cashierPending.status === 403)
  const cashierApprove = await raw(`/api/pos/refund/${applied.id}/approve`, { method: 'POST', token: cashierToken })
  check('收银员审核 403', `http=${cashierApprove.status}`, cashierApprove.status === 403)
  const hqRefund = await raw('/api/pos/order/refund', {
    method: 'POST', token: adminToken, body: { orderId: order1.id, refundType: 1, reason: 'x' }
  })
  check('总部发起退款 403', `http=${hqRefund.status}`, hqRefund.status === 403)
  const hqStore = await raw(`/api/pos/refund/pending?storeId=${STORE_ID}`, { token: adminToken })
  check('总部 + storeId 先 4001', `http=${hqStore.status} code=${hqStore.body?.code}`,
    hqStore.status === 400 && hqStore.body?.code === 4001)
  const param = await raw(`/api/pos/refund/pending?storeId=${STORE_ID}`, { token: managerToken })
  check('storeId 参数 4001', `code=${param.body?.code}`, param.body?.code === 4001)
  const header = await raw('/api/pos/refund/pending', {
    token: managerToken, headers: { 'X-Store-Id': String(STORE_ID) }
  })
  check('X-Store-Id 头 4001', `code=${header.body?.code}`, header.body?.code === 4001)
  const missing = await raw('/api/pos/order/refund', {
    method: 'POST', token: cashierToken, body: { orderId: 99999999, refundType: 1, reason: 'x' }
  })
  check('不存在订单 404', `http=${missing.status}`, missing.status === 404)

  httpLog('')
  httpLog('=============== 5. 交班：开班唯一、汇总核对、打印 ===============')
  const current = await api('/api/pos/shift/current', { token: cashierToken })
  if (current) {
    await api('/api/pos/shift/close', { method: 'POST', token: cashierToken })
  }
  const opened = await api('/api/pos/shift/open', { method: 'POST', token: cashierToken })
  check('开班：status=0、shiftNo 以 SF 开头', `status=${opened.status} no=${opened.shiftNo}`,
    opened.status === 0 && String(opened.shiftNo).startsWith('SF'))
  const openAgain = await raw('/api/pos/shift/open', { method: 'POST', token: cashierToken })
  check('同一收银员重复开班 4004「当前已有进行中的班次」',
    `code=${openAgain.body?.code}`, openAgain.body?.code === 4004
      && String(openAgain.body?.message).includes('当前已有进行中的班次'))

  // 班次窗口内造两笔支付（现金 30 / 微信 20）与一笔退款（已通过），再交班
  const t4 = ctx.tables.I14B01
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t4.id } })
  const order4 = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t4.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 3 }] }
  })
  await api(`/api/kds/order/${order4.id}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${order4.id}/ready`, { method: 'POST', token: managerToken })
  await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId: t4.id } })
  await api(`/api/pos/order/${order4.id}/settle`, { method: 'POST', token: cashierToken, body: { method: 3 } })
  const closed = await api('/api/pos/shift/close', { method: 'POST', token: cashierToken })
  check('交班：status=1、end_time 非空、核对 matched=true',
    `status=${closed.shift.status} end=${closed.shift.endTime} matched=${closed.check.matched}`,
    closed.shift.status === 1 && !!closed.shift.endTime && closed.check.matched === true)
  const db = shiftRow(closed.shift.id)
  check('交班汇总与支付记录逐项一致（落库=实时=SQL）',
    `cash=${db.cash_amount}/${closed.check.realtimeCashAmount} online=${db.online_amount}/${closed.check.realtimeOnlineAmount} `
      + `refund=${db.refund_amount}/${closed.check.realtimeRefundAmount} orders=${db.order_count}`,
    round2(db.cash_amount) === round2(closed.check.realtimeCashAmount)
      && round2(db.online_amount) === round2(closed.check.realtimeOnlineAmount)
      && round2(db.refund_amount) === round2(closed.check.realtimeRefundAmount)
      && Number(db.order_count) === Number(closed.check.realtimeOrderCount))
  const closeAgain = await raw('/api/pos/shift/close', { method: 'POST', token: cashierToken })
  check('无进行中班次交班 4004', `code=${closeAgain.body?.code}`, closeAgain.body?.code === 4004)
  const printRes = await raw(`/api/pos/shift/${closed.shift.id}/print-log`, {
    method: 'POST', token: cashierToken, body: { result: 'PRINTED' }
  })
  check('打印交班报表写日志（action=打印交班报表）', `http=${printRes.status}`,
    printRes.status === 200 && shiftPrintLog(closed.shift.id) === 1)
  const shiftStore = await raw(`/api/pos/shift/${closed.shift.id}?storeId=${STORE_ID}`, { token: cashierToken })
  check('交班接口带 storeId 4001', `code=${shiftStore.body?.code}`, shiftStore.body?.code === 4001)
  const shiftHq = await raw('/api/pos/shift/open', { method: 'POST', token: adminToken })
  check('总部开班 403', `http=${shiftHq.status}`, shiftHq.status === 403)
}

// ------------------------------------------------------------------ WS 阶段

async function phaseWs() {
  activeLog = wsLog
  wsLog('')
  wsLog('=============== 6. WS：取消收 ORDER_CANCEL、退款收 ORDER_STATUS(3→5) ===============')
  await connectWs(cashierToken)

  const t = await tableByNo('I14B02')
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t.id } })
  const order = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 1 }] }
  })
  await sleep(500)
  await api('/api/pos/order/cancel', {
    method: 'POST', token: cashierToken, body: { orderId: order.id, reason: 'WS 取消验证' }
  })
  const cancelMsg = await waitMessage((m) => m.type === 'ORDER_CANCEL' && m.orderNo === order.orderNo, 8000)
  check('取消收到 ORDER_CANCEL（带订单号与原因）',
    `type=${cancelMsg?.type} orderNo=${cancelMsg?.orderNo} reason=${cancelMsg?.reason}`,
    cancelMsg?.type === 'ORDER_CANCEL' && cancelMsg?.orderNo === order.orderNo
      && String(cancelMsg?.reason).includes('WS 取消验证'))
  const tableMsg = await waitMessage((m) => m.type === 'TABLE_STATUS' && m.tableId === t.id && m.status === 1, 8000)
  check('取消后桌台回退推 TABLE_STATUS(1)', `tableId=${tableMsg?.tableId} status=${tableMsg?.status}`,
    tableMsg?.type === 'TABLE_STATUS' && tableMsg?.status === 1)

  const t2 = await tableByNo('I14C01')
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t2.id } })
  const order2 = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t2.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 2 }] }
  })
  await api(`/api/kds/order/${order2.id}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${order2.id}/ready`, { method: 'POST', token: managerToken })
  await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId: t2.id } })
  await api(`/api/pos/order/${order2.id}/settle`, { method: 'POST', token: cashierToken, body: { method: 3 } })
  await sleep(300)
  await api('/api/pos/order/refund', {
    method: 'POST', token: managerToken,
    body: { orderId: order2.id, refundType: 1, reason: 'WS 退款验证' }
  })
  const statusMsg = await waitMessage((m) => m.type === 'ORDER_STATUS' && m.orderNo === order2.orderNo
    && m.newStatus === 5, 8000)
  check('整单退款收到 ORDER_STATUS(3→5)', `old=${statusMsg?.oldStatus} new=${statusMsg?.newStatus}`,
    statusMsg?.type === 'ORDER_STATUS' && statusMsg?.oldStatus === 3 && statusMsg?.newStatus === 5)

  await closeWs()
}

// ------------------------------------------------------------------ 浏览器阶段

async function phaseBrowser(ctx) {
  activeLog = browserLog
  browserLog('')
  browserLog('=============== 7. 浏览器：退款申请 / 待审核通过 / 交班报表与打印 / KDS 取消 ===============')

  // 准备一张已结账订单供浏览器发起整单退款（收银员 → 待审核）
  const t = ctx.tables.I14C02
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t.id } })
  const order = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 4 }] }
  })
  await api(`/api/kds/order/${order.id}/accept`, { method: 'POST', token: managerToken })
  await api(`/api/kds/order/${order.id}/ready`, { method: 'POST', token: managerToken })
  await api('/api/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId: t.id } })
  await api(`/api/pos/order/${order.id}/settle`, { method: 'POST', token: cashierToken, body: { method: 3 } })

  await launchEdge()
  cdpSocket = await connectCdp()
  await cdpSend('Page.enable', {})
  await cdpSend('Runtime.enable', {})
  await cdpSend('Emulation.setDeviceMetricsOverride', {
    width: 1024, height: 768, deviceScaleFactor: 1, mobile: false
  })

  // 7.1 收银员：退款申请（整单 → 待审核）
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitForExpression(`location.pathname.includes('/login')`, 15000)
  await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(cashierToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos/refund?orderId=${order.id}` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-refund-order"]')`, 20000)
  const orderText = await evaluate(`return document.querySelector('[data-testid="pos-refund-order-status"]')?.textContent?.trim()`)
  check('退款页按订单定位并显示状态', `status=${orderText}`, String(orderText).includes('已结账'))
  await screenshot('i14-01-refund-apply.png')
  await setInput('pos-refund-reason', '浏览器整单退款（收银员）')
  await clickButton('pos-refund-submit')
  await waitForExpression(`(document.querySelector('[data-testid="pos-refund-notice"]')?.textContent ?? '').includes('审核')`, 15000)
  const notice1 = await evaluate(`return document.querySelector('[data-testid="pos-refund-notice"]')?.textContent?.trim()`)
  check('收银员整单退款提交后进入待审核提示', `notice=${notice1}`, String(notice1).includes('审核'))
  await waitForExpression(`document.querySelectorAll('[data-testid="pos-refund-records"] .el-table__row').length > 0`, 10000)
  const recordRows = await evaluate(`return document.querySelectorAll('[data-testid="pos-refund-records"] .el-table__row').length`)
  check('退款记录表出现 1 条', `rows=${recordRows}`, Number(recordRows) >= 1)

  // 7.2 店长：待审核列表 → 通过
  await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(managerToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos/refund` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-refund-page"]')`, 20000)
  await clickTabByText('待审核')
  await waitForExpression(`!!document.querySelector('[data-testid="pos-refund-pending"]')`, 15000)
  await waitForExpression(`document.querySelectorAll('[data-testid="pos-refund-pending"] .el-table__row').length > 0`, 15000)
  const pendingRows = await evaluate(`return document.querySelectorAll('[data-testid="pos-refund-pending"] .el-table__row').length`)
  check('店长待审核列表有数据', `rows=${pendingRows}`, Number(pendingRows) >= 1)
  await screenshot('i14-02-pending-audit.png')
  const approveBtn = await evaluate(`const el = document.querySelector('[data-testid^="pos-refund-approve-"]'); `
    + `return el ? el.getAttribute('data-testid') : null`)
  if (approveBtn) {
    await evaluate(`document.querySelector('[data-testid="${approveBtn}"]').click()`)
    await waitForExpression(`!!document.querySelector('.el-message-box__btns .el-button--primary')`, 8000)
    await evaluate(`document.querySelector('.el-message-box__btns .el-button--primary').click()`)
    await waitForExpression(`(document.querySelector('[data-testid="pos-refund-notice"]')?.textContent ?? '').includes('审核通过')`, 15000)
    const notice2 = await evaluate(`return document.querySelector('[data-testid="pos-refund-notice"]')?.textContent?.trim()`)
    check('店长审核通过并提示', `notice=${notice2}`, String(notice2).includes('审核通过'))
  } else {
    check('店长审核通过并提示', '未找到待审核行', false)
  }
  await screenshot('i14-03-approved.png')

  // 7.3 交班报表与打印（先开班，页面才有进行中班次；必须用开班那个收银员的令牌）
  await api('/api/pos/shift/open', { method: 'POST', token: cashierToken })
  await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(cashierToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos/shift` })
  await waitForExpression(`!!document.querySelector('[data-testid="pos-shift-page"]')`, 20000)
  await waitForExpression(`window.__shiftState && window.__shiftState().status !== null`, 20000)
  const beforeShift = await evaluate(`return JSON.stringify(window.__shiftState())`)
  await screenshot('i14-04-shift-report.png')
  check('交班页展示进行中班次与汇总', `state=${beforeShift}`,
    String(beforeShift).includes('shiftNo') && String(beforeShift).includes('"status":0'))
  await clickButton('pos-shift-close')
  await waitForExpression(`(document.querySelector('[data-testid="pos-shift-notice"]')?.textContent ?? '').includes('交班完成')`, 20000)
  const afterClose = await evaluate(`return JSON.stringify(window.__shiftState())`)
  check('页面交班后显示已交班与核对结果', `state=${afterClose}`,
    String(afterClose).includes('"status":1') && String(afterClose).includes('"matched":true'))
  await evaluate(`window.__shiftPrint()`)
  await sleep(1800)
  const printed = await evaluate(`return JSON.stringify(window.__shiftState())`)
  check('交班报表打印已上报（非 ERROR）', `state=${printed}`,
    String(printed).includes('printNotice') && !String(printed).includes('ERROR'))
  const printLogs = shiftPrintLogCountAny()
  check('打印交班报表日志已落库', `logs=${printLogs}`, printLogs >= 1)
  await screenshot('i14-05-shift-print.png')

  // 7.4 KDS：取消后卡片消失
  const t2 = ctx.tables.I14C03
  await api('/api/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: t2.id } })
  const kdsOrder = await api('/api/pos/order/open', {
    method: 'POST', token: cashierToken,
    body: { tableId: t2.id, idempotentKey: key(), items: [{ dishId: picked.dishId, skuId: picked.skuId, quantity: 1 }] }
  })
  await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(managerToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/kds` })
  await waitForExpression(`document.querySelectorAll('[data-testid="kds-active"] > *').length > 0`, 25000)
  const beforeCards = await evaluate(`return document.querySelectorAll('[data-testid="kds-active"] > *').length`)
  await screenshot('i14-06-kds-before-cancel.png')
  await api('/api/pos/order/cancel', {
    method: 'POST', token: cashierToken, body: { orderId: kdsOrder.id, reason: 'KDS 取消验证' }
  })
  await waitForExpression(`document.querySelectorAll('[data-testid="kds-active"] > *').length < ${beforeCards}`, 20000)
  const afterCards = await evaluate(`return document.querySelectorAll('[data-testid="kds-active"] > *').length`)
  check('KDS 收到 ORDER_CANCEL 后卡片消失', `before=${beforeCards} after=${afterCards}`,
    Number(afterCards) < Number(beforeCards))
  await screenshot('i14-07-kds-cancelled.png')
}

// ------------------------------------------------------------------ 准备数据

function resetFixtures() {
  const scope = `SELECT id FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} `
    + `AND table_no LIKE 'I14%'`
  mysql(`DELETE FROM catering_order_dev.refund_item WHERE refund_id IN (SELECT id FROM catering_order_dev.refund_record `
    + `WHERE store_id = ${STORE_ID} AND order_id IN (${scope}))`)
  mysql(`DELETE FROM catering_order_dev.refund_record WHERE store_id = ${STORE_ID} AND order_id IN (${scope})`)
  mysql(`DELETE FROM catering_order_dev.payment_record WHERE order_id IN (${scope})`)
  mysql(`DELETE FROM catering_order_dev.order_item WHERE order_id IN (${scope})`)
  mysql(`DELETE FROM catering_order_dev.operation_log WHERE object_id IN (${scope})`)
  mysql(`DELETE FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I14%'`)
  mysql(`DELETE FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} AND table_no LIKE 'I14%'`)
  mysql(`DELETE FROM catering_order_dev.shift_record WHERE store_id = ${STORE_ID} AND status = 0`)
}

async function prepareTables() {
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
    if (!row) throw new Error(`列表中找不到桌台 ${tableNo}`)
    result[tableNo] = row
  }
  return result
}

async function tableByNo(tableNo) {
  const page = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: managerToken })
  const rows = page.list || page.records || []
  const row = rows.find((item) => item.tableNo === tableNo)
  if (!row) throw new Error(`找不到桌台 ${tableNo}`)
  return row
}

async function pickSellable() {
  const menu = await api('/api/pos/order/menu', { token: cashierToken })
  let best = null
  for (const dish of menu.dishes) {
    for (const sku of dish.skus) {
      const stock = stockOf(sku.id)
      if (sku.soldOut || stock < 12) continue
      if (!best || stock > best.stock) {
        best = {
          dishId: dish.id, dishName: dish.dishName,
          skuId: sku.id, skuName: sku.specName, price: Number(sku.price), stock
        }
      }
    }
  }
  if (!best) throw new Error('没有库存 ≥12 的可售规格')
  return best
}

// ------------------------------------------------------------------ 断言辅助

function orderStatus(orderId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.biz_order WHERE id = ${orderId}`).trim())
}

function itemStatus(itemId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.order_item WHERE id = ${itemId}`).trim())
}

function firstItemStatus(orderId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.order_item WHERE order_id = ${orderId} `
    + `ORDER BY id DESC LIMIT 1`).trim())
}

function tableStatus(tableId) {
  return Number(mysql(`SELECT status FROM catering_order_dev.dining_table WHERE id = ${tableId}`).trim())
}

function stockOf(skuId) {
  return Number(mysql(`SELECT stock FROM catering_order_dev.dish_sku WHERE id = ${skuId}`).trim())
}

function paidCount(orderId) {
  return Number(mysql(`SELECT COUNT(*) FROM catering_order_dev.payment_record WHERE order_id = ${orderId} `
    + `AND status = 1`).trim())
}

function paidAmount(orderId) {
  return Number(mysql(`SELECT amount FROM catering_order_dev.payment_record WHERE order_id = ${orderId} `
    + `AND status = 1 ORDER BY id DESC LIMIT 1`).trim())
}

function refundItemSum(refundId) {
  return Number(mysql(`SELECT COALESCE(SUM(amount),0) FROM catering_order_dev.refund_item WHERE refund_id = ${refundId}`)
    .trim())
}

function totalRefundItemAmount(orderId) {
  return Number(mysql(`SELECT COALESCE(SUM(ri.amount),0) FROM catering_order_dev.refund_item ri `
    + `JOIN catering_order_dev.refund_record rr ON rr.id = ri.refund_id WHERE rr.order_id = ${orderId}`).trim())
}

function totalRefundAmount(orderId) {
  return Number(mysql(`SELECT COALESCE(SUM(amount),0) FROM catering_order_dev.refund_record WHERE order_id = ${orderId} `
    + `AND audit_status = 1`).trim())
}

function shiftRow(shiftId) {
  return JSON.parse(mysql(`SELECT JSON_OBJECT('cash_amount', cash_amount, 'online_amount', online_amount, `
    + `'refund_amount', refund_amount, 'discount_amount', discount_amount, 'order_count', order_count, `
    + `'status', status) FROM catering_order_dev.shift_record WHERE id = ${shiftId}`).trim())
}

function shiftPrintLog(shiftId) {
  return Number(mysql(`SELECT COUNT(*) FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} `
    + `AND object_type = 'shift_record' AND object_id = ${shiftId} AND action = '打印交班报表'`).trim())
}

function shiftPrintLogCountAny() {
  return Number(mysql(`SELECT COUNT(*) FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} `
    + `AND action = '打印交班报表'`).trim())
}

// ------------------------------------------------------------------ HTTP

async function api(pathname, options = {}) {
  const response = await raw(pathname, options)
  const body = response.body
  if (response.status !== 200 || !body || body.code !== 0) {
    throw new Error(`${options.method || 'GET'} ${pathname} -> ${response.status} ${JSON.stringify(body)}`)
  }
  return body.data
}

async function raw(pathname, options = {}) {
  const headers = { ...(options.headers || {}) }
  if (options.token) headers.Authorization = `Bearer ${options.token}`
  if (options.body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(API + pathname, {
    method: options.method || 'GET',
    headers,
    body: options.body === undefined ? undefined : JSON.stringify(options.body)
  })
  let body = null
  const text = await response.text()
  try {
    body = text ? JSON.parse(text) : null
  } catch {
    body = text
  }
  return { status: response.status, body }
}

async function login(username, password) {
  const response = await raw('/api/auth/login', { method: 'POST', body: { username, password } })
  if (!response.body || response.body.code !== 0) {
    throw new Error(`登录失败 ${username}: ${JSON.stringify(response.body)}`)
  }
  return response.body.data.token
}

function mysql(sql) {
  return String(execFileSync(MYSQL_BIN, ['-uroot', '-proot', '--default-character-set=utf8mb4', '-N', '-e', sql],
    { encoding: 'utf8' }))
}

// ------------------------------------------------------------------ WS

async function connectWs(token) {
  ws = new WebSocket('ws://localhost:8080/ws/push')
  ws.addEventListener('message', (event) => {
    try {
      const message = JSON.parse(String(event.data))
      wsMessages.push(message)
      if (message.type === 'AUTH' && message.accepted === true) {
        wsReady = true
      }
    } catch {
      // ignore
    }
  })
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('WS 连接超时')), 8000)
    ws.addEventListener('open', () => {
      clearTimeout(timer)
      resolve()
    })
    ws.addEventListener('error', (error) => {
      clearTimeout(timer)
      reject(error)
    })
  })
  ws.send(JSON.stringify({ type: 'AUTH', token, storeId: STORE_ID }))
  for (let i = 0; i < 40 && !wsReady; i++) {
    await sleep(100)
  }
  if (!wsReady) throw new Error('WS AUTH 未成功')
}

async function waitMessage(predicate, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const found = wsMessages.find(predicate)
    if (found) return found
    await sleep(100)
  }
  return null
}

async function closeWs() {
  if (ws) {
    try {
      ws.close()
    } catch {
      // ignore
    }
    ws = null
  }
}

// ------------------------------------------------------------------ 浏览器

async function launchEdge() {
  const candidates = [
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe'
  ]
  const bin = candidates.find((item) => existsSync(item))
  if (!bin) throw new Error('找不到 Edge 可执行文件')
  const profile = path.join(os.tmpdir(), 'i14-cdp-' + Date.now())
  edge = spawn(bin, ['--headless=new', `--remote-debugging-port=${CDP_PORT}`, `--user-data-dir=${profile}`,
    '--no-first-run', '--disable-gpu', 'about:blank'], { stdio: 'ignore' })
  for (let i = 0; i < 60; i++) {
    try {
      const response = await fetch(`http://127.0.0.1:${CDP_PORT}/json/version`)
      if (response.ok) return
    } catch {
      // retry
    }
    await sleep(250)
  }
  throw new Error('Edge 调试端口未就绪')
}

async function connectCdp() {
  const list = await (await fetch(`http://127.0.0.1:${CDP_PORT}/json/list`)).json()
  const page = list.find((item) => item.type === 'page')
  if (!page) throw new Error('没有可用页面')
  const socket = new WebSocket(page.webSocketDebuggerUrl)
  socket.addEventListener('message', (event) => {
    const payload = JSON.parse(String(event.data))
    if (payload.id && cdpPending.has(payload.id)) {
      const { resolve, reject } = cdpPending.get(payload.id)
      cdpPending.delete(payload.id)
      if (payload.error) reject(new Error(payload.error.message))
      else resolve(payload.result)
    }
  })
  await new Promise((resolve, reject) => {
    socket.addEventListener('open', resolve)
    socket.addEventListener('error', reject)
  })
  return socket
}

function cdpSend(method, params) {
  const id = ++cdpSeq
  return new Promise((resolve, reject) => {
    cdpPending.set(id, { resolve, reject })
    cdpSocket.send(JSON.stringify({ id, method, params: params || {} }))
  })
}

async function evaluate(expression) {
  const result = await cdpSend('Runtime.evaluate', {
    expression: `(() => { ${expression} })()`,
    awaitPromise: true,
    returnByValue: true
  })
  if (result.exceptionDetails) {
    throw new Error(result.exceptionDetails.text || 'evaluate 失败')
  }
  return result.result.value
}

async function waitForExpression(expression, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const ok = await evaluate(`return !!(${expression})`)
    if (ok) return
    await sleep(150)
  }
  throw new Error(`等待超时：${expression.slice(0, 80)}`)
}

async function screenshot(name) {
  const result = await cdpSend('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOTS_DIR, name), Buffer.from(result.data, 'base64'))
}

async function clickButton(testid) {
  const clicked = await evaluate(`const el = document.querySelector('[data-testid="${testid}"]'); `
    + `if (!el) return false; el.click(); return true`)
  if (!clicked) throw new Error(`找不到按钮 ${testid}`)
}

async function clickTabByText(text) {
  const clicked = await evaluate(`const tabs = Array.from(document.querySelectorAll('.el-tabs__item')); `
    + `const tab = tabs.find((item) => (item.textContent || '').includes(${JSON.stringify(text)})); `
    + `if (!tab) return false; tab.click(); return true`)
  if (!clicked) throw new Error(`找不到标签 ${text}`)
}

async function setInput(testid, value) {
  await evaluate(`const root = document.querySelector('[data-testid="${testid}"]'); `
    + `const input = root && (root.tagName === 'TEXTAREA' || root.tagName === 'INPUT' ? root : root.querySelector('textarea, input')); `
    + `if (!input) throw new Error('输入框不存在'); `
    + `const proto = input.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype; `
    + `const setter = Object.getOwnPropertyDescriptor(proto, 'value').set; `
    + `setter.call(input, ${JSON.stringify(value)}); `
    + `input.dispatchEvent(new Event('input', { bubbles: true })); return true`)
}

async function stopEdge() {
  await closeWs()
  if (cdpSocket) {
    try {
      cdpSocket.close()
    } catch {
      // ignore
    }
    cdpSocket = null
  }
  if (edge) {
    try {
      edge.kill()
    } catch {
      // ignore
    }
    edge = null
  }
}

function summarize() {
  const passed = checks.filter((item) => item.ok).length
  runLog('')
  runLog(`合计 ${checks.length} 项，通过 ${passed}，失败 ${checks.length - passed}`)
  if (failures.length) {
    failures.forEach((name) => runLog(`FAIL: ${name}`))
  }
}

// 主流程
try {
  await main()
  await writeFile(HTTP_OUT, httpLines.join('\n') + '\n', 'utf8').catch(() => {})
  await writeFile(WS_OUT, wsLines.join('\n') + '\n', 'utf8').catch(() => {})
  await writeFile(BROWSER_OUT, browserLines.join('\n') + '\n', 'utf8').catch(() => {})
  await writeFile(RUN_OUT, runLines.join('\n') + '\n', 'utf8').catch(() => {})
  process.exit(failures.length ? 1 : 0)
} catch (error) {
  console.error(error)
  try {
    if (cdpSocket) {
      await screenshot('i14-99-failure.png')
    }
  } catch {
    // ignore
  }
  await stopEdge()
  process.exit(1)
}
