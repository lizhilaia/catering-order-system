#!/usr/bin/env node
/**
 * I-15 统计报表 dev 实测（Node 24 全局 WebSocket + Edge headless CDP，零新增依赖）。
 *
 * 阶段：
 *   1. HTTP：默认今日 / 时区（JVM 今日 = DB CURDATE）/ 演示第 6 步（真实开单→接单→出餐→结账→现金结算，
 *      报表订单量与营业额同步 +1 单）/ 两条时段恒等式 / 与订单·支付·退款三方核对 /
 *      已取消按创建时间且不进恒等式 / 门店口径（总部 ALL 与下钻、店长本店与跨店 403、空串回退）/
 *      参数分支（abc 4001、from>to 4001、93 天 4001、92 天 200、sort 非法 4001）/ 权限（401、收银员 403）。
 *   2. 浏览器（1366×768）：KPI 与接口一致、SVG 内 text 两两不相交、图例与绘图区不相交、
 *      无横向滚动、门店下钻刷新、排行口径切换、空状态、收银员访问 /admin/reports → 403 页。
 *
 * 用法（demo1 根目录，8080 后端与 5173 管理端已启动）：
 *   $env:ADMIN_USERNAME='admin'; $env:ADMIN_PASSWORD='<口令>'
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='<口令>'
 *   $env:CASHIER_USERNAME='cashier01'; $env:CASHIER_PASSWORD='<口令>'
 *   node docs/evidence/scripts/i15-report-check.mjs
 * 可选：ONLY=http|browser 只跑一段；MYSQL_BIN 指定 mysql.exe；EDGE_BIN 指定 msedge.exe。
 */

import { execFileSync, spawn } from 'node:child_process'
import { mkdtemp, rm, writeFile, mkdir } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(SCRIPT_DIR, '../../..')
const OUT_DIR = path.join(ROOT, 'docs/evidence')
const SHOT_DIR = path.join(OUT_DIR, 'shots-i15')

const API = process.env.API_BASE || 'http://localhost:8080/api'
const ADMIN_URL = process.env.ADMIN_URL || 'http://localhost:5173'
const EDGE = process.env.EDGE_BIN || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const MYSQL = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const CDP_PORT = Number(process.env.CDP_PORT || 9561)
const STORE_ID = Number(process.env.STORE_ID || 1)
const OTHER_STORE_ID = Number(process.env.OTHER_STORE_ID || 2)
const ONLY = (process.env.ONLY || '').toLowerCase()
const TODAY = localDate(new Date())

const httpLines = []
const browserLines = []
const runLines = []
const checks = []
const failures = []
let activeLog = null

function log(lines, text) {
  const target = lines || activeLog || runLines
  target.push(text)
  console.log(text)
}

function check(name, detail, ok) {
  checks.push({ name, ok })
  if (!ok) {
    failures.push(name)
  }
  log(null, `${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

function env(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}`)
  }
  return value
}

function localDate(date) {
  const pad = (value) => String(value).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function money(value) {
  return Math.round(Number(value) * 100) / 100
}

async function api(path, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  const response = await fetch(API + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await response.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    json = null
  }
  return { status: response.status, json, text }
}

async function login(username, password) {
  const result = await api('/auth/login', { method: 'POST', body: { username, password } })
  if (result.json?.code !== 0) {
    throw new Error(`登录失败 ${username}: ${result.status} ${result.text.slice(0, 120)}`)
  }
  return result.json.data.token
}

function mysql(sql) {
  try {
    return execFileSync(MYSQL, ['-uroot', '-proot', '-N', '--default-character-set=utf8mb4', DB_NAME, '-e', sql], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe']
    }).trim()
  } catch (error) {
    throw new Error(`mysql 失败: ${String(error.stderr || error.message).slice(0, 300)}`)
  }
}

// ---------------------------------------------------------------- 阶段一：HTTP

async function phaseHttp(ctx) {
  activeLog = httpLines
  const { managerToken, cashierToken, hqToken } = ctx

  // 1) 默认今日 + 时区：JVM 今日（后端返回）与 DB CURDATE() 必须一致
  const base = await api('/admin/report/summary', { token: managerToken })
  if (base.json?.code !== 0) {
    throw new Error(`报表接口失败: ${base.status} ${base.text.slice(0, 200)}`)
  }
  const baseData = base.json.data
  const dbDate = mysql('SELECT CURDATE()')
  const serverFrom = baseData.range.from
  log(httpLines, `[环境] 门店 ${baseData.scope.storeId}；服务端今日 ${serverFrom}；DB CURDATE()=${dbDate}`)
  check('默认时间窗为今日且与服务端时区一致',
    `from=${serverFrom} to=${baseData.range.to} db=${dbDate}`, serverFrom === TODAY && dbDate === TODAY
      && baseData.range.to === TODAY && baseData.range.days === 1)

  // 2) 演示脚本第 6 步：先结算一单，再刷新报表，当日营业额与订单量同步增加
  const tableId = prepareTable('I15A01')
  const dish = await pickSellable(cashierToken)
  log(httpLines, `[准备] 桌台 I15A01 id=${tableId}；菜品 ${dish.dishName}/${dish.skuName} ¥${dish.price}`)
  const openTable = await api('/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId } })
  check('开台 0→1（结算前置）', `status=${openTable.json?.code}`, openTable.json?.code === 0)

  const order = await api('/pos/order/open', {
    method: 'POST',
    token: cashierToken,
    body: {
      tableId,
      idempotentKey: `i15-${Date.now()}-${Math.floor(Math.random() * 10000)}`,
      items: [{ dishId: dish.dishId, skuId: dish.skuId, quantity: 1 }],
      remark: 'I-15 报表实测'
    }
  })
  const orderId = order.json?.data?.id
  const pay = money(order.json?.data?.payAmount ?? 0)
  check('前台开单成功（source=2）', `orderId=${orderId} pay=${pay}`, order.json?.code === 0 && orderId > 0)

  const accept = await api(`/kds/order/${orderId}/accept`, { method: 'POST', token: managerToken })
  const ready = await api(`/kds/order/${orderId}/ready`, { method: 'POST', token: managerToken })
  check('后厨接单与出餐（订单 2 已出餐）', `accept=${accept.json?.code} ready=${ready.json?.code}`,
    accept.json?.code === 0 && ready.json?.code === 0)

  const checkout = await api('/pos/order/checkout', { method: 'POST', token: cashierToken, body: { tableId } })
  const settle = await api(`/pos/order/${orderId}/settle`, { method: 'POST', token: cashierToken, body: { method: 3 } })
  check('发起结账并现金结算（现金即时）', `checkout=${checkout.json?.code} settle=${settle.json?.code}`,
    checkout.json?.code === 0 && settle.json?.code === 0)

  const after = (await api('/admin/report/summary', { token: managerToken })).json.data
  const deltaOrders = Number(after.kpi.orderCount) - Number(baseData.kpi.orderCount)
  const deltaGross = money(Number(after.kpi.grossRevenue) - Number(baseData.kpi.grossRevenue))
  check('演示第 6 步：结算后报表订单量 +1、营业额 +本单金额',
    `orders ${baseData.kpi.orderCount}→${after.kpi.orderCount}；gross ${baseData.kpi.grossRevenue}→${after.kpi.grossRevenue}（Δ=${deltaGross}）`,
    deltaOrders === 1 && Math.abs(deltaGross - pay) < 0.005)

  // 3) 两条时段恒等式（服务端成立）
  const sumRevenue = money(after.hours.reduce((sum, hour) => sum + Number(hour.revenue), 0))
  const sumOrders = after.hours.reduce((sum, hour) => sum + Number(hour.orderCount), 0)
  check('恒等式 Σhours.revenue = 毛营业额', `${sumRevenue} vs ${after.kpi.grossRevenue}`,
    Math.abs(sumRevenue - Number(after.kpi.grossRevenue)) < 0.005)
  check('恒等式 Σhours.orderCount = 订单量', `${sumOrders} vs ${after.kpi.orderCount}`,
    sumOrders === Number(after.kpi.orderCount))
  check('时段固定 24 桶（0–23）且空桶补 0',
    `len=${after.hours.length} first=${after.hours[0].hour} last=${after.hours[23].hour}`,
    after.hours.length === 24 && after.hours[0].hour === 0 && after.hours[23].hour === 23)

  // 4) 三方核对：订单 / 支付 / 退款（用 SQL 直查，不复用服务实现）
  const window = `o.settled_at >= '${TODAY} 00:00:00' AND o.settled_at < DATE_ADD('${TODAY}', INTERVAL 1 DAY)`
  const sqlGross = money(mysql(`SELECT COALESCE(SUM(o.pay_amount),0) FROM biz_order o WHERE o.store_id=${STORE_ID} `
    + `AND o.deleted=0 AND o.status IN (3,5) AND ${window}`))
  const sqlPay = money(mysql('SELECT COALESCE(SUM(p.amount),0) FROM payment_record p JOIN biz_order o ON o.id=p.order_id '
    + `WHERE p.status=1 AND p.deleted=0 AND o.store_id=${STORE_ID} AND o.deleted=0 AND o.status IN (3,5) AND ${window}`))
  const sqlRefund = money(mysql('SELECT COALESCE(SUM(r.amount),0) FROM refund_record r JOIN biz_order o ON o.id=r.order_id '
    + `WHERE r.audit_status=1 AND r.deleted=0 AND o.store_id=${STORE_ID} AND o.deleted=0 AND o.status IN (3,5) AND ${window}`))
  log(httpLines, `[核对] 报表 gross=${after.kpi.grossRevenue} refund=${after.kpi.refundAmount} net=${after.kpi.netRevenue}；`
    + `SQL gross=${sqlGross} payment=${sqlPay} refund=${sqlRefund}`)
  check('毛额 = 订单表 Σpay_amount', `${after.kpi.grossRevenue} vs ${sqlGross}`,
    Math.abs(Number(after.kpi.grossRevenue) - sqlGross) < 0.005)
  check('毛额 = 支付表 Σamount(status=1)', `${after.kpi.grossRevenue} vs ${sqlPay}`,
    Math.abs(Number(after.kpi.grossRevenue) - sqlPay) < 0.005)
  check('退款额 = 退款表 Σamount(audit_status=1)', `${after.kpi.refundAmount} vs ${sqlRefund}`,
    Math.abs(Number(after.kpi.refundAmount) - sqlRefund) < 0.005)
  check('净额 = 毛额 − 退款', `${after.kpi.netRevenue}`,
    Math.abs(Number(after.kpi.netRevenue) - (Number(after.kpi.grossRevenue) - Number(after.kpi.refundAmount))) < 0.005)

  // 5) 已取消：按 created_at 归集，不进营业额/订单量/时段恒等式
  const cancelTable = prepareTable('I15A02')
  await api('/pos/table/open', { method: 'POST', token: cashierToken, body: { tableId: cancelTable } })
  const cancelOrder = await api('/pos/order/open', {
    method: 'POST',
    token: cashierToken,
    body: {
      tableId: cancelTable,
      idempotentKey: `i15-cancel-${Date.now()}`,
      items: [{ dishId: dish.dishId, skuId: dish.skuId, quantity: 1 }]
    }
  })
  const cancelId = cancelOrder.json?.data?.id
  const cancelled = await api('/pos/order/cancel', {
    method: 'POST', token: cashierToken, body: { orderId: cancelId, reason: 'I-15 报表实测取消' }
  })
  const afterCancel = (await api('/admin/report/summary', { token: managerToken })).json.data
  check('取消订单计入 cancelledCount、不进订单量',
    `cancelled ${after.kpi.cancelledCount}→${afterCancel.kpi.cancelledCount}；orders 仍 ${afterCancel.kpi.orderCount}`,
    cancelled.json?.code === 0
      && Number(afterCancel.kpi.cancelledCount) === Number(after.kpi.cancelledCount) + 1
      && Number(afterCancel.kpi.orderCount) === Number(after.kpi.orderCount))
  check('取消订单不影响两条时段恒等式',
    `Σrevenue=${money(afterCancel.hours.reduce((s, h) => s + Number(h.revenue), 0))} Σorders=${afterCancel.hours.reduce((s, h) => s + Number(h.orderCount), 0)}`,
    Math.abs(money(afterCancel.hours.reduce((s, h) => s + Number(h.revenue), 0)) - Number(afterCancel.kpi.grossRevenue)) < 0.005
      && afterCancel.hours.reduce((s, h) => s + Number(h.orderCount), 0) === Number(afterCancel.kpi.orderCount))

  // 6) 门店口径
  const all = (await api('/admin/report/summary', { token: hqToken })).json.data
  const storesSum = money(all.stores.reduce((sum, row) => sum + Number(row.grossRevenue), 0))
  check('总部不传 storeId = 跨店汇总（ALL），stores[] 列全部门店',
    `mode=${all.scope.mode} stores=${all.stores.length} Σ=${storesSum} gross=${all.kpi.grossRevenue}`,
    all.scope.mode === 'ALL' && all.stores.length >= 2
      && Math.abs(storesSum - Number(all.kpi.grossRevenue)) < 0.005)

  const drill = (await api(`/admin/report/summary?storeId=${OTHER_STORE_ID}`, { token: hqToken })).json.data
  const drillRow = all.stores.find((row) => Number(row.storeId) === OTHER_STORE_ID)
  check('总部传 storeId = 单店下钻，且与 stores[] 对应行一致',
    `mode=${drill.scope.mode} store=${drill.scope.storeId} gross=${drill.kpi.grossRevenue}/${drillRow?.grossRevenue}`,
    drill.scope.mode === 'STORE' && Number(drill.scope.storeId) === OTHER_STORE_ID
      && drill.stores.length === 0
      && Math.abs(Number(drill.kpi.grossRevenue) - Number(drillRow.grossRevenue)) < 0.005)

  const crossStore = await api(`/admin/report/summary?storeId=${OTHER_STORE_ID}`, { token: managerToken })
  check('店长传他店 storeId → 403（拦截器）', `status=${crossStore.status} code=${crossStore.json?.code}`,
    crossStore.status === 403 && crossStore.json?.code === 403)

  const nonNumeric = await api('/admin/report/summary?storeId=abc', { token: managerToken })
  check('店长 storeId=abc → 4001（参数绑定，非 403/500）',
    `status=${nonNumeric.status} code=${nonNumeric.json?.code}`, nonNumeric.status === 400
      && nonNumeric.json?.code === 4001)

  const blankStore = await api('/admin/report/summary?storeId=', { token: managerToken })
  check('店长 storeId 空串 → 视为未传、取令牌门店 200',
    `status=${blankStore.status} scope=${blankStore.json?.data?.scope?.storeId}`,
    blankStore.status === 200 && Number(blankStore.json?.data?.scope?.storeId) === STORE_ID)

  // 7) 参数与权限
  const yesterday = new Date(`${TODAY}T00:00:00`)
  yesterday.setDate(yesterday.getDate() - 1)
  const badRange = await api(`/admin/report/summary?dateFrom=${TODAY}&dateTo=${localDate(yesterday)}`, { token: managerToken })
  check('from 晚于 to → 4001', `code=${badRange.json?.code}`, badRange.json?.code === 4001)

  const tomorrow = new Date(`${TODAY}T00:00:00`)
  tomorrow.setDate(tomorrow.getDate() + 1)
  const tooWide = await api(`/admin/report/summary?dateFrom=2020-01-01&dateTo=${localDate(tomorrow)}`, { token: managerToken })
  check('跨度 93 天以上 → 4001', `code=${tooWide.json?.code}`, tooWide.json?.code === 4001)

  const border = new Date(`${TODAY}T00:00:00`)
  border.setDate(border.getDate() - 91)
  const borderResp = await api(`/admin/report/summary?dateFrom=${localDate(border)}&dateTo=${TODAY}`, { token: managerToken })
  check('跨度恰 92 天 → 200（边界通过）', `days=${borderResp.json?.data?.range?.days}`,
    borderResp.json?.code === 0 && borderResp.json.data.range.days === 92)

  const badSort = await api('/admin/report/summary?sort=price', { token: managerToken })
  check('sort 非白名单 → 4001', `code=${badSort.json?.code}`, badSort.json?.code === 4001)

  const cashier = await api('/admin/report/summary', { token: cashierToken })
  check('收银员无 report:view → 403', `status=${cashier.status} code=${cashier.json?.code}`,
    cashier.status === 403 && cashier.json?.code === 403)

  const anonymous = await api('/admin/report/summary')
  check('无令牌 → 401', `status=${anonymous.status} code=${anonymous.json?.code}`,
    anonymous.status === 401 && anonymous.json?.code === 401)

  // 8) 排行两种口径（排序正确性由契约测试保证，这里只验证接口可切换且都是 200）
  const bySales = (await api('/admin/report/summary?sort=sales', { token: managerToken })).json.data
  const byAmount = (await api('/admin/report/summary?sort=amount', { token: managerToken })).json.data
  check('排行两种口径均可用（sales / amount）',
    `sales=${bySales.topDishes.length} amount=${byAmount.topDishes.length}`,
    Array.isArray(bySales.topDishes) && Array.isArray(byAmount.topDishes))

  ctx.expected = { net: Number(byAmount.kpi.netRevenue), orders: Number(byAmount.kpi.orderCount) }
  ctx.drillStore = OTHER_STORE_ID
  log(httpLines, `[完成] HTTP 阶段 ${checks.length} 项，失败 ${failures.length}`)
}

async function pickSellable(token) {
  const menu = (await api('/pos/order/menu', { token })).json.data
  for (const dish of menu?.dishes ?? []) {
    if (dish.soldOut) {
      continue
    }
    const sku = (dish.skus ?? []).find((item) => !item.soldOut)
    if (sku) {
      return { dishId: dish.id, dishName: dish.dishName, skuId: sku.id, skuName: sku.specName, price: Number(sku.price) }
    }
  }
  throw new Error('没有可售菜品，无法做演示第 6 步')
}

function prepareTable(tableNo) {
  const exists = mysql(`SELECT COUNT(*) FROM dining_table WHERE store_id=${STORE_ID} AND table_no='${tableNo}' AND deleted=0`)
  if (Number(exists) === 0) {
    mysql(`INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) `
      + `VALUES (${STORE_ID}, '${tableNo}', 'I-15 报表区', 0, 4, 0)`)
  }
  mysql(`UPDATE dining_table SET status=0 WHERE store_id=${STORE_ID} AND table_no='${tableNo}' AND deleted=0`)
  return Number(mysql(`SELECT id FROM dining_table WHERE store_id=${STORE_ID} AND table_no='${tableNo}' AND deleted=0 LIMIT 1`))
}

// ---------------------------------------------------------------- 阶段二：浏览器

async function phaseBrowser(ctx) {
  activeLog = browserLines
  const phaseStart = checks.length
  await mkdir(SHOT_DIR, { recursive: true })
  const profile = await mkdtemp(path.join(os.tmpdir(), 'i15-cdp-'))
  const edge = spawn(EDGE, ['--headless=new', `--remote-debugging-port=${CDP_PORT}`, `--user-data-dir=${profile}`,
    '--no-first-run', '--disable-gpu', '--hide-scrollbars', 'about:blank'], { stdio: 'ignore' })

  try {
    const target = await openTarget()
    const cdp = await connect(target.webSocketDebuggerUrl)
    await cdp.send('Page.enable')
    await cdp.send('Runtime.enable')
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: 1366, height: 768, deviceScaleFactor: 1, mobile: false })

    // 用总部账号（可切换门店）
    await navigate(cdp, `${ADMIN_URL}/login`)
    await evaluate(cdp, `localStorage.setItem('catering.admin.token', ${JSON.stringify(ctx.hqToken)})`)
    await navigate(cdp, `${ADMIN_URL}/admin/reports`)
    await waitFor(cdp, `!!document.querySelector('[data-testid="report-page"]')`, 20000)
    await waitFor(cdp, `document.querySelector('[data-testid="report-page"]')?.dataset.orderCount !== undefined`, 15000)
    await sleep(500)

    const domNet = await evaluate(cdp, `document.querySelector('[data-testid="report-kpi-net"] .kpi-value')?.textContent?.trim()`)
    check('报表页 KPI 净额与接口一致', `页面=${domNet} 接口=¥${ctx.expected.net.toFixed(2)}`,
      domNet === `¥${ctx.expected.net.toFixed(2)}`)

    const layout = await evaluate(cdp, `(() => {
      const svg = document.querySelector('[data-testid="report-hourly-svg"]')
      const legend = document.querySelector('[data-testid="report-legend"]')
      if (!svg || !legend) return { error: 'chart missing' }
      const texts = [...svg.querySelectorAll('text')].map((t) => t.getBoundingClientRect())
      const overlaps = []
      for (let i = 0; i < texts.length; i++) {
        for (let j = i + 1; j < texts.length; j++) {
          const a = texts[i], b = texts[j]
          if (a.width > 0 && b.width > 0 && a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom) {
            overlaps.push([i, j])
          }
        }
      }
      const s = svg.getBoundingClientRect(), l = legend.getBoundingClientRect()
      const legendIntersects = l.left < s.right && s.left < l.right && l.top < s.bottom && s.top < l.bottom
      return {
        textCount: texts.length,
        textOverlaps: overlaps.length,
        legendIntersects,
        scrollWidth: document.documentElement.scrollWidth,
        innerWidth: window.innerWidth,
        barCount: svg.querySelectorAll('rect.bar').length,
        xTicks: svg.querySelectorAll('text').length
      }
    })()`)
    check('1366 宽度下无横向滚动', `scrollWidth=${layout.scrollWidth} innerWidth=${layout.innerWidth}`,
      layout.scrollWidth <= layout.innerWidth)
    check('SVG 内全部 text 两两矩形不相交', `text=${layout.textCount} 重叠=${layout.textOverlaps}`,
      layout.textCount > 0 && layout.textOverlaps === 0)
    check('图例与绘图区不相交', `legendIntersects=${layout.legendIntersects}`, layout.legendIntersects === false)
    check('时段柱已渲染（有营业额的小时）', `bars=${layout.barCount}`, layout.barCount > 0)
    await screenshot(cdp, 'i15-01-report-overview.png')

    // 门店切换：点「查看」下钻第二家门店
    await evaluate(cdp, `document.querySelector('[data-testid="report-drill-${ctx.drillStore}"]')?.click()`)
    await waitFor(cdp, `document.querySelector('[data-testid="report-page"]')?.dataset.scopeMode === 'STORE'`, 15000)
    const scopeTag = await evaluate(cdp, `document.querySelector('[data-testid="report-scope-tag"]')?.textContent?.trim()`)
    check('总部点击门店「查看」后下钻为单店（数据刷新）', `scopeTag=${scopeTag} mode=STORE`, Boolean(scopeTag))
    await screenshot(cdp, 'i15-02-drill-down.png')

    // 排行口径切换
    await evaluate(cdp, `document.querySelector('[data-testid="report-sort-amount"]')?.click()`)
    await waitFor(cdp, `document.body.innerText.includes('菜品排行 TOP 10（按金额）')`, 15000)
    const headerText = await evaluate(cdp, `document.body.innerText.includes('菜品排行 TOP 10（按金额）')`)
    check('排行口径可切换到「按金额」', `header按金额=${headerText}`, headerText === true)
    await screenshot(cdp, 'i15-03-sort-amount.png')

    // 空状态（2020 年时间窗）
    await navigate(cdp, `${ADMIN_URL}/admin/reports?dateFrom=2020-01-01&dateTo=2020-01-01`)
    await waitFor(cdp, `!!document.querySelector('[data-testid="report-empty"]')`, 20000)
    const emptyText = await evaluate(cdp, `document.querySelector('[data-testid="report-empty"]')?.textContent?.trim()`)
    const emptyNet = await evaluate(cdp, `document.querySelector('[data-testid="report-kpi-net"] .kpi-value')?.textContent?.trim()`)
    check('空时间窗展示空状态且 KPI 为 0', `empty="${emptyText}" net=${emptyNet}`,
      Boolean(emptyText) && emptyNet === '¥0.00')
    await screenshot(cdp, 'i15-04-empty.png')

    // 收银员访问 /admin/reports → 403 页
    await navigate(cdp, `${ADMIN_URL}/admin`)
    await evaluate(cdp, `localStorage.setItem('catering.admin.token', ${JSON.stringify(ctx.cashierToken)})`)
    await navigate(cdp, `${ADMIN_URL}/admin/reports`)
    await waitFor(cdp, `location.pathname === '/403'`, 20000)
    const forbidden = await evaluate(cdp, `({ path: location.pathname, text: document.body.innerText.slice(0, 60) })`)
    check('收银员访问 /admin/reports → 403 页', `path=${forbidden.path}`, forbidden.path === '/403')
    await screenshot(cdp, 'i15-05-cashier-403.png')

    await cdp.close()
  } finally {
    edge.kill()
    await sleep(300)
    await rm(profile, { recursive: true, force: true }).catch(() => {})
  }
  log(browserLines, `[完成] 浏览器阶段 ${checks.length - phaseStart} 项（HTTP ${phaseStart} + 浏览器 ${checks.length - phaseStart} = 合计 ${checks.length}），失败 ${failures.length}`)
}

async function openTarget() {
  for (let i = 0; i < 60; i++) {
    try {
      const created = await fetch(`http://127.0.0.1:${CDP_PORT}/json/new?about:blank`, { method: 'PUT' })
      if (created.ok) {
        return created.json()
      }
    } catch {
      /* retry */
    }
    await sleep(250)
  }
  throw new Error('Edge CDP 未就绪')
}

async function connect(url) {
  const socket = new WebSocket(url)
  await new Promise((resolve, reject) => {
    socket.addEventListener('open', resolve, { once: true })
    socket.addEventListener('error', reject, { once: true })
  })
  let id = 0
  const pending = new Map()
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data)
    if (message.id && pending.has(message.id)) {
      const { resolve, reject } = pending.get(message.id)
      pending.delete(message.id)
      if (message.error) {
        reject(new Error(message.error.message))
      } else {
        resolve(message.result)
      }
    }
  })
  return {
    send(method, params = {}) {
      const current = ++id
      socket.send(JSON.stringify({ id: current, method, params }))
      return new Promise((resolve, reject) => pending.set(current, { resolve, reject }))
    },
    close() {
      socket.close()
    }
  }
}

async function evaluate(cdp, expression) {
  const result = await cdp.send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true })
  if (result.exceptionDetails) {
    throw new Error(`evaluate 失败: ${result.exceptionDetails.text}`)
  }
  return result.result.value
}

async function navigate(cdp, url) {
  await cdp.send('Page.navigate', { url })
  for (let i = 0; i < 80; i++) {
    const ready = await evaluate(cdp, `document.readyState === 'complete'`).catch(() => false)
    if (ready) {
      return
    }
    await sleep(150)
  }
}

async function waitFor(cdp, expression, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const ok = await evaluate(cdp, `Boolean(${expression})`).catch(() => false)
    if (ok) {
      return
    }
    await sleep(200)
  }
  throw new Error(`等待超时: ${expression}`)
}

async function screenshot(cdp, name) {
  const shot = await cdp.send('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOT_DIR, name), Buffer.from(shot.data, 'base64'))
  log(browserLines, `[截图] shots-i15/${name}`)
}

// ---------------------------------------------------------------- 主流程

async function main() {
  await mkdir(OUT_DIR, { recursive: true })
  const managerToken = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))
  const cashierToken = await login(env('CASHIER_USERNAME'), env('CASHIER_PASSWORD'))
  const hqToken = await login(env('ADMIN_USERNAME'), env('ADMIN_PASSWORD'))
  const ctx = { managerToken, cashierToken, hqToken }

  if (!ONLY || ONLY === 'http') {
    await phaseHttp(ctx)
  }
  if (!ONLY || ONLY === 'browser') {
    await phaseBrowser(ctx)
  }

  log(runLines, '')
  log(runLines, '=============== 汇总 ===============')
  const passed = checks.filter((item) => item.ok).length
  log(runLines, `合计 ${checks.length} 项，通过 ${passed}，失败 ${failures.length}`)
  if (failures.length > 0) {
    log(runLines, `失败项：${failures.join('；')}`)
  }
  log(runLines, `\n=============== dev 现场 ===============`)
  log(runLines, mysql(`SELECT table_no, status FROM dining_table WHERE store_id=${STORE_ID} AND deleted=0 `
    + `AND table_no LIKE 'I15%' ORDER BY table_no`))
  log(runLines, mysql(`SELECT order_no, status, pay_amount FROM biz_order WHERE store_id=${STORE_ID} AND deleted=0 `
    + `AND table_no LIKE 'I15%' ORDER BY id`))

  await writeFile(path.join(OUT_DIR, 'i15-http-check.txt'), httpLines.join('\n') + '\n', 'utf8')
  await writeFile(path.join(OUT_DIR, 'i15-browser.txt'), browserLines.join('\n') + '\n', 'utf8')
  await writeFile(path.join(OUT_DIR, 'i15-run.txt'), runLines.join('\n') + '\n', 'utf8')
  console.log(`\n合计 ${checks.length} 项，通过 ${passed}，失败 ${failures.length}`)
  process.exit(failures.length === 0 ? 0 : 1)
}

main().catch(async (error) => {
  console.error('script failed:', error)
  log(null, `FAIL  脚本异常 — ${error.message}`)
  await writeFile(path.join(OUT_DIR, 'i15-http-check.txt'), httpLines.join('\n') + '\n', 'utf8').catch(() => {})
  await writeFile(path.join(OUT_DIR, 'i15-browser.txt'), browserLines.join('\n') + '\n', 'utf8').catch(() => {})
  await writeFile(path.join(OUT_DIR, 'i15-run.txt'), runLines.join('\n') + '\n', 'utf8').catch(() => {})
  process.exit(1)
})