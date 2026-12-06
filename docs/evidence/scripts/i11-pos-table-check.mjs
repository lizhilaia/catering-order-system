#!/usr/bin/env node
/**
 * I-11 POS 桌台总览 dev 实测（Node 24 全局 WebSocket + Edge headless CDP，零新增依赖）。
 *
 * 三个阶段：
 *   1. HTTP 契约：列表/金额、开台 0→1、重复开台 4002、真实下单后桌台=2、
 *      已下单清台 4002、SQL 模拟 4 后清台 0、状态 4 但有未结账单 4002、
 *      401 / 总部 403 / 总部+storeId 4001 / 三接口 storeId 参数与头 4001、
 *      operation_log 的操作人与服务人员。
 *   2. WS：收银员令牌连接 /ws/push，开台收 TABLE_STATUS(1)、下单收 TABLE_STATUS(2)、
 *      清台收 TABLE_STATUS(0)，断言 tableId / bizId / statusLabel。
 *   3. 浏览器（Edge headless + CDP，1024×768）：总览、区域筛选、桌号搜索回车定位、
 *      开台/清台点击、已下单清台 4002 提示、布局无横向滚动、按钮 ≥48px、
 *      __posPush 注入 3/4 验证着色（消息消费验证，不是业务写入）。
 *
 * 用法（demo1 根目录，后端 8080、管理端 5173 已启动，且管理端是 dev 构建）：
 *   $env:QR_SIGN_SECRET='<与后端一致的密钥>'
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='<口令>'
 *   $env:ADMIN_USERNAME='admin';       $env:ADMIN_PASSWORD='<口令>'
 *   $env:CASHIER_USERNAME='cashier01'; $env:CASHIER_PASSWORD='<口令>'
 *   node docs/evidence/scripts/i11-pos-table-check.mjs
 *
 * 常用参数：
 *   --only http|ws|browser   只跑某一阶段
 *   --cdp-port 9341
 *
 * 账号口令一律从环境变量取，缺失即报错；脚本不硬编码演示账号口令。
 * 退出码：0 全部断言通过；1 有断言失败（会补一张 i11-99-failure.png）。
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
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i11')))
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'i11-http-check.txt')))
const WS_OUT = path.resolve(String(opts['ws-out'] || path.join(SCRIPT_DIR, '..', 'i11-ws-check.txt')))
const BROWSER_OUT = path.resolve(String(opts['browser-out'] || path.join(SCRIPT_DIR, '..', 'i11-browser.txt')))
const RUN_OUT = path.resolve(String(opts['run-out'] || path.join(SCRIPT_DIR, '..', 'i11-run.txt')))
const CDP_PORT = Number(opts['cdp-port'] || 9341)
const ONLY = String(opts.only || '').trim()

const STORE_ID = Number(opts.store || 1)
const AREA = 'I-11 实测'
const TABLE_NOS = ['I11A01', 'I11A02', 'I11A03', 'I11B01']
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'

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

function check(name, detail, ok) {
  checks.push({ name, detail, ok })
  if (!ok) {
    failures.push(name)
  }
  console.log(`${ok ? '  ✔' : '  ✘'} ${name} — ${detail}`)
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
      await screenshot('i11-99-failure.png').catch(() => {})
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
  console.log('============ I-11 POS 桌台总览实测 ============')
  console.log(`时间 ${new Date().toLocaleString('zh-CN')}  阶段 ${ONLY || 'http + ws + browser'}`)
  console.log(`后端 ${API}  管理端 ${ADMIN_URL}  CDP ${CDP_PORT}`)
  await mkdir(SHOTS_DIR, { recursive: true })

  const managerToken = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))
  const adminToken = await login(env('ADMIN_USERNAME'), env('ADMIN_PASSWORD'))
  const cashierToken = await login(env('CASHIER_USERNAME'), env('CASHIER_PASSWORD'))

  let tables = null
  if (!ONLY || ONLY === 'http') {
    tables = await phaseHttp(managerToken, adminToken, cashierToken)
  } else {
    tables = await lookupTables(managerToken)
  }
  if (!ONLY || ONLY === 'ws') {
    await phaseWs(cashierToken, tables)
  }
  if (!ONLY || ONLY === 'browser') {
    await phaseBrowser(cashierToken, tables)
  }

  runLog('')
  runLog('=============== dev 现场（实测后，未清理）===============')
  runLog(`时间 ${new Date().toLocaleString('zh-CN')}`)
  runLog(`后端 ${API}  管理端 ${ADMIN_URL}`)
  runLog(mysql(`SELECT table_no, status, area FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} AND table_no LIKE 'I11%' ORDER BY table_no`).trim())
  runLog(mysql(`SELECT table_no, status, pay_amount FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I11%' AND deleted = 0 ORDER BY table_no`).trim())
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

  resetFixtures()
  const tables = await createTables(managerToken)
  const me = await api('/api/auth/me', { token: cashierToken })
  httpLog(`收银员账号 ${me.username}（${me.realName || '-'}），门店 ${me.storeId}`)

  const list0 = await api('/api/pos/table/list', { token: cashierToken })
  httpLog(`列表返回 ${list0.length} 张桌台`)
  check('列表返回本店全部桌台（含 4 张 I11 桌台）', `total=${list0.length}`,
    list0.length >= 50 && TABLE_NOS.every((no) => list0.some((row) => row.tableNo === no)))
  check('I11 桌台初始状态为空闲 0、金额 0.00',
    TABLE_NOS.map((no) => `${no}=${findTable(list0, no).status}/${findTable(list0, no).amount}`).join(' '),
    TABLE_NOS.every((no) => findTable(list0, no).status === 0 && Number(findTable(list0, no).amount) === 0))

  // 开台 0→1
  const open1 = await api('/api/pos/table/open', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A01.id }
  })
  check('开台 0→1 成功', `status=${open1.status} label=${open1.statusLabel}`,
    open1.status === 1 && open1.statusLabel === '已开台')

  const openAgain = await apiError('/api/pos/table/open', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A01.id }
  })
  httpLog(`重复开台：HTTP ${openAgain.status} code=${openAgain.body?.code} message=${openAgain.body?.message}`)
  check('重复开台 4002（当前已开台，不允许开台）',
    `HTTP ${openAgain.status} ${openAgain.body?.code} ${openAgain.body?.message}`,
    openAgain.status === 400 && openAgain.body?.code === 4002
      && String(openAgain.body?.message).includes('已开台')
      && String(openAgain.body?.message).includes('不允许开台'))

  // 真实下单：桌台 2 + 金额
  const item = await resolveOrderItem(managerToken, tables.I11A01.id)
  const order = await placeOrder(tables.I11A01.id, item, 'I11 实测：已下单清台被拒')
  httpLog(`真实下单 ${order.orderNo} 金额 ${order.payAmount} 菜品 ${item.dishName}/${item.skuName}`)
  await waitUntil(async () => {
    const rows = await api('/api/pos/table/list', { token: cashierToken })
    return findTable(rows, 'I11A01').status === 2 ? findTable(rows, 'I11A01') : null
  }, 10000, '下单后桌台未变为已下单')
  const afterOrder = await api('/api/pos/table/list', { token: cashierToken })
  const orderedCard = findTable(afterOrder, 'I11A01')
  check('真实下单后桌台=2、金额=订单 payAmount',
    `status=${orderedCard.status} amount=${orderedCard.amount} payAmount=${order.payAmount}`,
    orderedCard.status === 2 && Number(orderedCard.amount) === Number(order.payAmount))

  const clearOrdered = await apiError('/api/pos/table/clear', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A01.id }
  })
  httpLog(`已下单清台：HTTP ${clearOrdered.status} code=${clearOrdered.body?.code} message=${clearOrdered.body?.message}`)
  check('已下单直接清台 4002（message 带当前标签）',
    `HTTP ${clearOrdered.status} ${clearOrdered.body?.message}`,
    clearOrdered.status === 400 && clearOrdered.body?.code === 4002
      && String(clearOrdered.body?.message).includes('已下单')
      && String(clearOrdered.body?.message).includes('不允许清台'))

  // SQL 模拟待清台：只制造前置，不是业务写入
  mysql(`UPDATE catering_order_dev.dining_table SET status = 4 WHERE store_id = ${STORE_ID} AND table_no = 'I11A02'`)
  httpLog('    [模拟] SQL 置 I11A02 status=4（仅制造清台前置；4 的真实写入属 I-12）')
  const cleared = await api('/api/pos/table/clear', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A02.id }
  })
  check('清台 4→0 成功', `status=${cleared.status} label=${cleared.statusLabel}`,
    cleared.status === 0 && cleared.statusLabel === '空闲')

  // 状态 4 + 未结账单：拒绝
  mysql(`UPDATE catering_order_dev.dining_table SET status = 4 WHERE store_id = ${STORE_ID} AND table_no = 'I11B01'`)
  mysql(`INSERT INTO catering_order_dev.biz_order (order_no, store_id, table_id, table_no, source, status, `
    + `guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, created_at, updated_at, deleted) `
    + `VALUES ('SIMI11${Date.now()}', ${STORE_ID}, ${tables.I11B01.id}, 'I11B01', 1, 0, 1, 12.00, 0.00, 12.00, `
    + `'I-11 模拟未结账单', 'simi11-${Date.now()}', NOW(), NOW(), 0)`)
  httpLog('    [模拟] SQL 置 I11B01 status=4 + 一张未结账订单（仅验证清台前置；不是业务写入）')
  const clearUnpaid = await apiError('/api/pos/table/clear', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11B01.id }
  })
  httpLog(`4 且有未结账单清台：HTTP ${clearUnpaid.status} code=${clearUnpaid.body?.code} message=${clearUnpaid.body?.message}`)
  check('状态 4 但有未结账单：清台 4002，message 说明未结账',
    `HTTP ${clearUnpaid.status} ${clearUnpaid.body?.message}`,
    clearUnpaid.status === 400 && clearUnpaid.body?.code === 4002
      && String(clearUnpaid.body?.message).includes('未结账'))
  const unpaidRow = mysql(`SELECT status FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} AND table_no = 'I11B01'`)
  check('被拒后 I11B01 仍为 4', `DB status=${unpaidRow.trim()}`, unpaidRow.trim() === '4')

  // 权限与门店口径
  const anonymous = await apiError('/api/pos/table/list')
  check('无令牌 401', `HTTP ${anonymous.status}`, anonymous.status === 401)

  const hq = await apiError('/api/pos/table/list', { token: adminToken })
  check('总部账号 403（提示用门店账号）', `HTTP ${hq.status} ${hq.body?.message}`,
    hq.status === 403 && String(hq.body?.message).includes('总部'))

  const hqWithStore = await apiError(`/api/pos/table/list?storeId=${STORE_ID}`, { token: adminToken })
  check('判定顺序：总部 + storeId → 4001（不是 403）',
    `HTTP ${hqWithStore.status} code=${hqWithStore.body?.code}`,
    hqWithStore.status === 400 && hqWithStore.body?.code === 4001)

  const listParam = await apiError(`/api/pos/table/list?storeId=${STORE_ID}`, { token: cashierToken })
  const listHeader = await apiError('/api/pos/table/list', { token: cashierToken, headers: { 'X-Store-Id': String(STORE_ID) } })
  check('列表 storeId 参数 / 头 → 4001',
    `param=${listParam.body?.code} header=${listHeader.body?.code}`,
    listParam.body?.code === 4001 && listHeader.body?.code === 4001)

  const openParam = await apiError(`/api/pos/table/open?storeId=${STORE_ID}`, {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A02.id }
  })
  const openHeader = await apiError('/api/pos/table/open', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A02.id },
    headers: { 'X-Store-Id': String(STORE_ID) }
  })
  const clearParam = await apiError(`/api/pos/table/clear?storeId=${STORE_ID}`, {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A02.id }
  })
  const clearHeader = await apiError('/api/pos/table/clear', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A02.id },
    headers: { 'X-Store-Id': String(STORE_ID) }
  })
  check('开台 / 清台 storeId 参数与头 → 4001',
    `open=${openParam.body?.code}/${openHeader.body?.code} clear=${clearParam.body?.code}/${clearHeader.body?.code}`,
    [openParam, openHeader, clearParam, clearHeader].every((row) => row.body?.code === 4001))

  // 操作日志：操作人 + 服务人员 + 时间
  const openLog = mysql(`SELECT username, object_type, detail, created_at IS NOT NULL FROM catering_order_dev.operation_log `
    + `WHERE store_id = ${STORE_ID} AND object_id = ${tables.I11A01.id} AND action = '开台' ORDER BY id DESC LIMIT 1`)
  httpLog(`开台日志：${openLog.trim()}`)
  check('开台日志含操作人/服务人员/0→1/时间',
    openLog.trim(),
    openLog.includes(me.username) && openLog.includes('dining_table') && openLog.includes('0→1')
      && openLog.includes('服务人员=') && openLog.includes('\t1'))

  const clearLog = mysql(`SELECT username, object_type, detail, created_at IS NOT NULL FROM catering_order_dev.operation_log `
    + `WHERE store_id = ${STORE_ID} AND object_id = ${tables.I11A02.id} AND action = '清台' ORDER BY id DESC LIMIT 1`)
  httpLog(`清台日志：${clearLog.trim()}`)
  check('清台日志含操作人/服务人员/4→0/时间',
    clearLog.trim(),
    clearLog.includes(me.username) && clearLog.includes('dining_table') && clearLog.includes('4→0')
      && clearLog.includes('服务人员=') && clearLog.includes('\t1'))

  // 清理模拟的未结账单，避免给后续演示留不一致数据；I11 桌台保留
  mysql(`DELETE FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no = 'I11B01'`)
  mysql(`UPDATE catering_order_dev.dining_table SET status = 0 WHERE store_id = ${STORE_ID} AND table_no = 'I11B01'`)
  httpLog('    [模拟清理] 删除 I11B01 的模拟订单并把状态复位为 0（I11A01/A03 的真实订单保留）')

  return tables
}

// ------------------------------------------------------------------ 阶段 2：WS

async function phaseWs(cashierToken, tables) {
  wsLog('')
  wsLog('=============== 2. WS 实时消费 ===============')
  wsClient = connectWs('pos')
  const auth = await wsAuth(wsClient, cashierToken, STORE_ID)
  check('WS AUTH 通过', `accepted=${auth.accepted}`, auth.accepted === true)

  const opened = await api('/api/pos/table/open', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A03.id }
  })
  wsLog(`I11A03 开台：status=${opened.status}`)
  const msg1 = await waitWsMessage(
    (message) => message.type === 'TABLE_STATUS' && message.tableId === tables.I11A03.id && message.status === 1,
    8000, '未收到开台 TABLE_STATUS(1)'
  )
  check('开台推送 TABLE_STATUS(1) 且字段完整',
    `bizId=${msg1.bizId} label=${msg1.statusLabel}`,
    msg1.bizId === String(tables.I11A03.id) && msg1.statusLabel === '已开台')

  const item = await resolveOrderItem(cashierToken, tables.I11A03.id)
  const order = await placeOrder(tables.I11A03.id, item, 'I11 实测：TABLE_STATUS 2')
  wsLog(`I11A03 下单：${order.orderNo} payAmount=${order.payAmount}`)
  const msg2 = await waitWsMessage(
    (message) => message.type === 'TABLE_STATUS' && message.tableId === tables.I11A03.id && message.status === 2,
    8000, '未收到下单 TABLE_STATUS(2)'
  )
  check('下单推送 TABLE_STATUS(2) 且字段完整',
    `bizId=${msg2.bizId} label=${msg2.statusLabel}`,
    msg2.bizId === String(tables.I11A03.id) && msg2.statusLabel === '已下单')
  const newOrder = await waitWsMessage(
    (message) => message.type === 'NEW_ORDER' && message.orderNo === order.orderNo,
    8000, '未收到 NEW_ORDER'
  )
  check('下单仍推 NEW_ORDER（I-08 冻结契约未变）', `orderNo=${newOrder.orderNo}`, newOrder.orderNo === order.orderNo)

  await api('/api/pos/table/open', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A02.id }
  })
  wsLog('I11A02 开台（WS 阶段）')
  await waitWsMessage(
    (message) => message.type === 'TABLE_STATUS' && message.tableId === tables.I11A02.id && message.status === 1,
    8000, '未收到 I11A02 TABLE_STATUS(1)'
  )
  mysql(`UPDATE catering_order_dev.dining_table SET status = 4 WHERE store_id = ${STORE_ID} AND table_no = 'I11A02'`)
  wsLog('    [模拟] SQL 置 I11A02 status=4（仅制造清台前置；4 的真实写入属 I-12）')
  await api('/api/pos/table/clear', {
    method: 'POST', token: cashierToken, body: { tableId: tables.I11A02.id }
  })
  const msg0 = await waitWsMessage(
    (message) => message.type === 'TABLE_STATUS' && message.tableId === tables.I11A02.id && message.status === 0,
    8000, '未收到清台 TABLE_STATUS(0)'
  )
  check('清台推送 TABLE_STATUS(0) 且字段完整',
    `bizId=${msg0.bizId} label=${msg0.statusLabel}`,
    msg0.bizId === String(tables.I11A02.id) && msg0.statusLabel === '空闲')
}

// ------------------------------------------------------------------ 阶段 3：浏览器

async function phaseBrowser(cashierToken, tables) {
  browserLog('')
  browserLog('=============== 3. 浏览器实测（Edge headless + CDP，1024×768）===============')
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
    width: 1024,
    height: 768,
    deviceScaleFactor: 1,
    mobile: false
  })

  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  await evaluate(`window.localStorage.setItem('catering.admin.token', ${JSON.stringify(cashierToken)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/pos` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  await waitForExpression("document.querySelector('[data-testid=\"pos-page\"]') !== null", 20000)
  await waitForExpression(
    "document.querySelector('[data-testid=\"pos-conn\"]')?.innerText.includes('已连接')",
    20000
  )

  const state0 = await evaluate('window.__posState ? window.__posState() : null')
  check('dev 构建暴露 __posState 钩子', `tables=${state0?.tables}`, Boolean(state0))
  check('总览加载本店全部桌台', `tables=${state0?.tables}`, Number(state0?.tables) >= 54)
  await screenshot('i11-01-overview-1024.png')

  // 先选中一张桌台，右侧操作区才有按钮可量高度
  await clickCard('I11A02')
  const layout = await evaluate(`(() => {
    const grid = document.querySelector('[data-testid="pos-grid"]').getBoundingClientRect()
    const actions = document.querySelector('[data-testid="pos-detail"]').getBoundingClientRect()
    const openBtn = document.querySelector('[data-testid="pos-open-btn"]')
    const clearBtn = document.querySelector('[data-testid="pos-clear-btn"]')
    return {
      innerWidth: window.innerWidth,
      innerHeight: window.innerHeight,
      docScrollWidth: document.documentElement.scrollWidth,
      bodyScrollWidth: document.body.scrollWidth,
      gridRight: grid.right,
      actionsLeft: actions.left,
      actionsRight: actions.right,
      openHeight: openBtn ? openBtn.getBoundingClientRect().height : 0,
      clearHeight: clearBtn ? clearBtn.getBoundingClientRect().height : 0
    }
  })()`)
  browserLog(`布局：${JSON.stringify(layout)}`)
  check('1024×768 无横向滚动',
    `innerWidth=${layout.innerWidth} docScrollWidth=${layout.docScrollWidth} bodyScrollWidth=${layout.bodyScrollWidth}`,
    layout.docScrollWidth <= layout.innerWidth + 1 && layout.bodyScrollWidth <= layout.innerWidth + 1)
  check('网格与右侧操作区不重叠、操作区不出屏',
    `gridRight=${layout.gridRight} actionsLeft=${layout.actionsLeft} actionsRight=${layout.actionsRight}`,
    layout.gridRight <= layout.actionsLeft + 1 && layout.actionsRight <= layout.innerWidth + 1)
  check('开台/清台按钮高度 ≥48px',
    `open=${layout.openHeight} clear=${layout.clearHeight}`,
    layout.openHeight >= 48 && layout.clearHeight >= 48)

  // 区域筛选
  await evaluate(`(() => {
    const target = [...document.querySelectorAll('[data-testid="pos-area-filter"] .el-radio-button__inner')]
      .find((el) => el.textContent.trim() === ${JSON.stringify(AREA)})
    if (!target) throw new Error('区域筛选项不存在')
    target.click()
  })()`)
  await waitForExpression(`window.__posState().filtered === ${TABLE_NOS.length}`, 8000)
  browserLog(`区域筛选「${AREA}」后显示 ${TABLE_NOS.length} 张`)
  check('区域筛选生效', `filtered=${TABLE_NOS.length}`, true)
  await screenshot('i11-02-area-filter.png')

  // 桌号搜索 + 回车定位
  await setSearchValue('I11A03')
  await waitForExpression('window.__posState().filtered === 1', 8000)
  await evaluate(searchInputExpr() + '.focus()')
  await cdpSend('Input.dispatchKeyEvent', {
    type: 'keyDown', key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13, nativeVirtualKeyCode: 13
  })
  await cdpSend('Input.dispatchKeyEvent', {
    type: 'keyUp', key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13, nativeVirtualKeyCode: 13
  })
  await waitForExpression("window.__posState().selected === 'I11A03'", 8000)
  check('搜索「I11A03」回车定位到该桌', 'selected=I11A03', true)
  await screenshot('i11-03-search.png')

  // 清空搜索，选 I11A02，点开台
  await setSearchValue('')
  await waitForExpression(`window.__posState().filtered === ${TABLE_NOS.length}`, 8000)
  await clickCard('I11A02')
  await clickButton('pos-open-btn')
  await waitForExpression("window.__posState().statuses['I11A02'] === 1", 10000)
  check('浏览器点击开台：I11A02 变为已开台', 'status=1', true)

  // SQL 模拟待清台（清台前置），刷新后点清台
  mysql(`UPDATE catering_order_dev.dining_table SET status = 4 WHERE store_id = ${STORE_ID} AND table_no = 'I11A02'`)
  browserLog('    [模拟] SQL 置 I11A02 status=4（仅制造清台前置；4 的真实写入属 I-12）')
  await clickButton('pos-refresh')
  await waitForExpression("window.__posState().statuses['I11A02'] === 4", 10000)
  await clickCard('I11A02')
  await clickButton('pos-clear-btn')
  await waitForExpression("window.__posState().statuses['I11A02'] === 0", 10000)
  check('浏览器点击清台：I11A02 4→0', 'status=0', true)
  await screenshot('i11-04-open-clear.png')

  // 已下单清台 4002 + 页面提示
  await clickCard('I11A03')
  await clickButton('pos-clear-btn')
  await waitForExpression(
    "document.querySelector('[data-testid=\"pos-op-error\"]')?.innerText.includes('不允许清台')",
    10000
  )
  const rejectedText = await evaluate("document.querySelector('[data-testid=\"pos-op-error\"]')?.innerText || ''")
  check('已下单清台被拒：页面显示 4002 提示且卡片仍为 2',
    `op-error=${rejectedText}`,
    rejectedText.includes('已下单') && (await evaluate("window.__posState().statuses['I11A03']")) === 2)
  await screenshot('i11-05-clear-rejected.png')

  // __posPush 着色映射：消息消费验证，不是业务写入
  const tableId = tables.I11A03.id
  await evaluate(`window.__posPush({ type: 'TABLE_STATUS', storeId: ${STORE_ID}, bizId: '${tableId}', `
    + `tableId: ${tableId}, status: 3, statusLabel: '待结账', timestamp: Date.now() })`)
  await waitForExpression("window.__posState().statuses['I11A03'] === 3", 5000)
  const red = await cardColor('I11A03')
  check('TABLE_STATUS(3) 着色为待结账红（消息消费验证，非业务写入）', `borderTopColor=${red}`, red === 'rgb(214, 69, 69)')
  await screenshot('i11-06-status-pending-payment.png')

  await evaluate(`window.__posPush({ type: 'TABLE_STATUS', storeId: ${STORE_ID}, bizId: '${tableId}', `
    + `tableId: ${tableId}, status: 4, statusLabel: '待清台', timestamp: Date.now() })`)
  await waitForExpression("window.__posState().statuses['I11A03'] === 4", 5000)
  const gray = await cardColor('I11A03')
  check('TABLE_STATUS(4) 着色为待清台灰（消息消费验证，非业务写入）', `borderTopColor=${gray}`, gray === 'rgb(134, 142, 150)')
  await screenshot('i11-07-status-pending-clean.png')

  await evaluate('window.__posRefresh()')
  await waitForExpression("window.__posState().statuses['I11A03'] === 2", 10000)
  browserLog('已恢复 I11A03=2（DB 未被 __posPush 改写）')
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

function findTable(rows, tableNo) {
  const row = rows.find((item) => item.tableNo === tableNo)
  if (!row) {
    throw new Error(`列表中找不到桌台 ${tableNo}`)
  }
  return row
}

async function lookupTables(managerToken) {
  const list = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: managerToken })
  const result = {}
  for (const tableNo of TABLE_NOS) {
    result[tableNo] = findTable(list.list || [], tableNo)
  }
  return result
}

// ------------------------------------------------------------------ 造数与订单

function resetFixtures() {
  mysql(`DELETE FROM catering_order_dev.order_item WHERE store_id = ${STORE_ID} AND order_id IN `
    + `(SELECT id FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I11%')`)
  mysql(`DELETE FROM catering_order_dev.biz_order WHERE store_id = ${STORE_ID} AND table_no LIKE 'I11%'`)
  mysql(`DELETE FROM catering_order_dev.operation_log WHERE store_id = ${STORE_ID} AND detail LIKE '%I11%'`)
  mysql(`DELETE FROM catering_order_dev.dining_table WHERE store_id = ${STORE_ID} AND table_no LIKE 'I11%'`)
}

async function createTables(managerToken) {
  for (const tableNo of TABLE_NOS) {
    await api('/api/admin/tables', {
      method: 'POST',
      token: managerToken,
      body: { tableNo, area: AREA, seats: 4 }
    })
  }
  const list = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: managerToken })
  const result = {}
  for (const tableNo of TABLE_NOS) {
    result[tableNo] = findTable(list.list || [], tableNo)
  }
  return result
}

async function resolveOrderItem(managerToken, tableId) {
  const guest = await guestToken(STORE_ID, tableId)
  const dishes = (await api('/api/customer/dish/list', { token: guest })).filter((dish) => !dish.soldOut)
  if (dishes.length === 0) {
    throw new Error('门店没有在售菜品，无法真实下单')
  }
  let best = null
  for (const dish of dishes) {
    const detail = await api(`/api/admin/dishes/${dish.id}`, { token: managerToken })
    for (const sku of detail.skus || []) {
      const stock = Number(sku.stock)
      if (sku.soldOut === true || !(stock > 0)) {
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
  return best
}

async function placeOrder(tableId, item, remark) {
  const guest = await guestToken(STORE_ID, tableId)
  return api('/api/customer/order', {
    method: 'POST',
    token: guest,
    body: {
      idempotentKey: `i11-${Date.now()}-${Math.floor(Math.random() * 100000)}`,
      remark,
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

function waitWsMessage(predicate, timeoutMs, label) {
  return waitUntil(() => wsClient.messages.find(predicate), timeoutMs, label)
}

function closeWs() {
  try {
    wsClient?.ws?.close()
  } catch {
    // 已关闭
  }
  wsClient = null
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
  const profileDir = path.join(os.tmpdir(), `i11-edge-${Date.now()}`)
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

function searchInputExpr() {
  // Element Plus 会把 data-testid 透传到内层 input，也可能留在根节点：两种都兜住
  return `(() => { const el = document.querySelector('[data-testid="pos-search"]'); return el && el.tagName === 'INPUT' ? el : el?.querySelector('input') })()`
}

async function setSearchValue(value) {
  await evaluate(`(() => {
    const input = ${searchInputExpr()}
    if (!input) throw new Error('搜索框不存在')
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set
    setter.call(input, ${JSON.stringify(value)})
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })()`)
}

async function clickCard(tableNo) {
  await evaluate(`document.querySelector('[data-testid="pos-card-${tableNo}"]')?.click()`)
  await waitForExpression(`window.__posState().selected === '${tableNo}'`, 8000)
}

async function clickButton(testid) {
  await evaluate(`document.querySelector('[data-testid="${testid}"]')?.click()`)
}

async function cardColor(tableNo) {
  return evaluate(`getComputedStyle(document.querySelector('[data-testid="pos-card-${tableNo}"]')).borderTopColor`)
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
    const value = await fn()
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
  runLog('')
  runLog('---------------- I-11 dev 实测汇总 ----------------')
  for (const item of checks) {
    const line = `${item.ok ? 'PASS' : 'FAIL'}  ${item.name} — ${item.detail}`
    console.log(line)
    runLog(line)
  }
  console.log('')
  console.log(`检查项 ${checks.length} 条，失败 ${failures.length} 条`)
  console.log(`HTTP 明细 ${HTTP_OUT}`)
  console.log(`WS 明细 ${WS_OUT}`)
  console.log(`浏览器明细 ${BROWSER_OUT}`)
  console.log(`总日志 ${RUN_OUT}`)
  console.log(`结果 ${failures.length === 0 ? 'PASS' : 'FAIL'}`)
  runLog('')
  runLog(`检查项 ${checks.length} 条，失败 ${failures.length} 条`)
  runLog(`结果 ${failures.length === 0 ? 'PASS' : 'FAIL'}`)
  if (failures.length > 0) {
    process.exitCode = 1
  }
}