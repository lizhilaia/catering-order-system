#!/usr/bin/env node
/**
 * I-22 · 导师意见整改实测（dev 环境，localhost；零新增依赖）
 *
 * 覆盖三组断言：
 *   A. 两店隔离（导师意见 1）：manager01 访问 S002 资源全部 403「无权访问其他门店的数据」，
 *      manager02 反向访问 S001 同样 403，admin 两店均 200；UI 订单前缀/桌台清单按门店隔离并截图。
 *   B. 收银菜单收口（导师意见 2）：cashier01 侧栏只有「收银台 + 订单管理」，直达 /admin/dishes、
 *      /admin/dish-categories 落 /403；manager01 侧栏保留分类/菜品/评价/员工/报表；接口侧
 *      cashier01 GET /api/admin/dishes、/api/admin/dish-categories 仍 200（收口只在菜单层）。
 *   C. 主线含评价（导师意见 3，API 驱动 + 自清理）：动态空闲桌 → 桌码换访客令牌 → 下单 →
 *      KDS 接单/出餐 → POS 现金结算（自动发起结账）→ 顾客端进度 status=3 → 5 星评价 →
 *      GET review reviewed=true → manager01 /api/admin/reviews?storeId=<S001> 命中 → 报表订单量 +1；
 *      结束后清理本轮订单/明细/支付/评价/日志并恢复桌台/库存/Redis，快照对比残留 0。
 *
 * 用法（demo1 根目录；后端 8080、管理端 5173、顾客端 H5 5174、MySQL、Redis 已启动）：
 *   node docs/evidence/scripts/i22-advisor-check.mjs
 * 账号口令可用环境变量覆盖（默认取 dev 库演示账号）：
 *   ADMIN_/MANAGER_/MANAGER2_/CASHIER_USERNAME & *_PASSWORD
 *   MYSQL_BIN / DB_NAME / DB_PASSWORD / REDIS_CLI_BIN / REDIS_PORT / REDIS_DB_NUM
 */
import { execFileSync, spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const SHOTS_DIR = path.resolve(SCRIPT_DIR, '..', 'shots-i22')
const API = String(process.env.API_BASE || 'http://localhost:8080').replace(/\/+$/, '')
const ADMIN_URL = String(process.env.ADMIN_BASE_URL || 'http://localhost:5173').replace(/\/+$/, '')
const H5_URL = String(process.env.H5_BASE_URL || 'http://localhost:5174').replace(/\/+$/, '')
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const DB_PASSWORD = process.env.DB_PASSWORD || process.env.MYSQL_PWD || 'root'
const REDIS_CLI = process.env.REDIS_CLI_BIN || 'D:/Redis/redis-cli.exe'
const REDIS_PORT = String(process.env.REDIS_PORT || 6379)
const REDIS_DB = String(process.env.REDIS_DB_NUM || 0)
const EDGE = ['C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Microsoft/Edge/Application/msedge.exe'].find((p) => existsSync(p))
const CDP_PORT = Number(process.env.CDP_PORT || 9530)
const SUFFIX = Date.now().toString(36).slice(-6)
const FOCUS_TABLE_NOS = new Set(['A01', 'A02'])

const CREDS = {
  admin: [process.env.ADMIN_USERNAME || 'admin', process.env.ADMIN_PASSWORD || 'Admin@123'],
  manager1: [process.env.MANAGER_USERNAME || 'manager01', process.env.MANAGER_PASSWORD || 'Store@123'],
  manager2: [process.env.MANAGER2_USERNAME || 'manager02', process.env.MANAGER2_PASSWORD || 'Store@123'],
  cashier1: [process.env.CASHIER_USERNAME || 'cashier01', process.env.CASHIER_PASSWORD || 'Cashier@123']
}

const checks = []
const failures = []
const shotFiles = []
let pass = 0
let fail = 0

function check(name, ok, detail) {
  checks.push({ name, ok, detail })
  if (ok) pass++
  else { fail++; failures.push(name) }
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? ' — ' + detail : ''}`)
}

function mysql(sql) {
  return execFileSync(MYSQL_BIN, ['-uroot', '-N', '-B', '--default-character-set=utf8mb4', DB_NAME, '-e', sql], {
    env: { ...process.env, MYSQL_PWD: DB_PASSWORD },
    encoding: 'utf8'
  }).trim()
}

function redis(...args) {
  try {
    return execFileSync(REDIS_CLI, ['-p', REDIS_PORT, '-n', REDIS_DB, ...args], { encoding: 'utf8' }).trim()
  } catch {
    return ''
  }
}

async function api(p, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const started = Date.now()
  const res = await fetch(API + p, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
  let json = null
  try { json = await res.json() } catch {}
  return { status: res.status, json, elapsed: Date.now() - started }
}

async function loginApi([username, password]) {
  const r = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  if (r.status !== 200 || r.json?.code !== 0) throw new Error(`登录失败 ${username}: status=${r.status} ${JSON.stringify(r.json)}`)
  return { token: r.json.data.token, user: r.json.data.user }
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

// ------------------------------------------------------------------ Edge CDP

class CDP {
  constructor(url) { this.ws = new WebSocket(url); this.id = 0; this.pending = new Map(); this.logs = [] }
  async open() {
    await new Promise((res, rej) => { this.ws.addEventListener('open', res, { once: true }); this.ws.addEventListener('error', rej, { once: true }) })
    this.ws.addEventListener('message', (ev) => {
      const m = JSON.parse(ev.data)
      if (m.id && this.pending.has(m.id)) {
        const { res, rej } = this.pending.get(m.id); this.pending.delete(m.id)
        m.error ? rej(new Error(m.error.message)) : res(m.result)
      } else if (m.method === 'Runtime.consoleAPICalled' && ['error', 'warning'].includes(m.params.type)) {
        this.logs.push(`[${m.method}] ${m.params.args.map((a) => a.value ?? a.description ?? '').join(' ')}`)
      } else if (m.method === 'Runtime.exceptionThrown') {
        this.logs.push(`[exception] ${m.params.exceptionDetails.text}`)
      }
    })
  }
  send(method, params = {}) { const id = ++this.id; return new Promise((res, rej) => { this.pending.set(id, { res, rej }); this.ws.send(JSON.stringify({ id, method, params })) }) }
  async eval(expression) {
    const r = await this.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true })
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.text + ' ' + (r.exceptionDetails.exception?.description || ''))
    return r.result.value
  }
}

let cdp = null
let edgeProc = null
let edgeDir = ''

async function waitExpr(expr, timeout = 15000, label = expr) {
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    try { if (await cdp.eval(expr)) return true } catch {}
    await sleep(200)
  }
  throw new Error(`等待超时: ${label}`)
}

async function navigate(url) { await cdp.send('Page.navigate', { url }) }

async function setViewport(width, height, mobile) {
  await cdp.send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile })
}

async function shot(name) {
  const out = await cdp.send('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOTS_DIR, name), Buffer.from(out.data, 'base64'))
  shotFiles.push(name)
}

async function uiLogin(username, password) {
  await navigate(`${ADMIN_URL}/login`)
  await waitExpr(`!!document.querySelector('.login-form input')`, 15000, '登录页输入框')
  await cdp.eval(`localStorage.clear(); sessionStorage.clear(); window.__i22Fresh = true`)
  await cdp.send('Page.reload')
  // 等待「新文档已加载」标记消失且输入框出现，避免在旧文档卸载期间拿到已失效的元素
  await waitExpr(`window.__i22Fresh === undefined && !!document.querySelector('.login-form input')`, 15000, '登录页重载输入框')
  await sleep(250)
  await cdp.eval(`(() => {
    const setVal = (el, v) => { const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set; setter.call(el, v); el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true })) }
    const inputs = document.querySelectorAll('.login-form input')
    setVal(inputs[0], ${JSON.stringify(username)})
    setVal(inputs[1], ${JSON.stringify(password)})
  })()`)
  await sleep(300)
  await cdp.eval(`document.querySelector('.login-btn').click()`)
  await waitExpr(`!location.pathname.startsWith('/login') && !!document.querySelector('.shell-menu')`, 15000, `登录成功 ${username}`)
}

async function tableRows(selector) {
  return cdp.eval(`Array.from(document.querySelectorAll(${JSON.stringify(selector)})).map((tr) => Array.from(tr.querySelectorAll('td')).map((td) => td.innerText.trim()))`)
}

async function sidebarTitles() {
  return cdp.eval(`Array.from(document.querySelectorAll('.shell-menu .el-menu-item')).map((el) => el.innerText.trim())`)
}

function sameSet(a, b) {
  const sa = [...new Set(a)].sort()
  const sb = [...new Set(b)].sort()
  return sa.length === sb.length && sa.every((v, i) => v === sb[i])
}

// ------------------------------------------------------------------ 快照 / 清理（C 组）

const SNAP_COLS = ['store', 'sys_user', 'dining_table', 'dish_category', 'dish', 'dish_sku', 'biz_order', 'order_item', 'payment_record', 'order_review', 'refund_record', 'refund_item', 'shift_record', 'operation_log']

function readSnapshot() {
  const parts = SNAP_COLS.map((t) => `(SELECT COUNT(*) FROM \`${t}\`)`).join(', ')
  const values = mysql(`SELECT CONCAT_WS('/', ${parts});`)
  const tableStatuses = mysql(`SELECT GROUP_CONCAT(CONCAT(id, ':', status) ORDER BY id) FROM dining_table WHERE deleted=0;`)
  const maxLogId = Number(mysql(`SELECT COALESCE(MAX(id), 0) FROM operation_log;`))
  return { text: values, values: values.split('/').map(Number), tableStatuses, maxLogId }
}

function logSnapshot(label, snap) {
  const pairs = SNAP_COLS.map((c, i) => `${c}=${snap.values[i]}`).join(' ')
  console.log(`${label}: ${pairs}`)
}

async function runGroupC(ctx) {
  console.log('\n--- C. 主线含评价（API 驱动 + 自清理）---')
  const { storeA, m1, cashier } = ctx
  const today = (() => { const d = new Date(); const p = (n) => String(n).padStart(2, '0'); return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}` })()
  const ymd = today.replace(/-/g, '')
  const state = {
    snapshotBefore: null, orderId: 0, orderNo: '', reviewId: 0, tableId: 0, tableNo: '', tableStatusBefore: null,
    skuId: 0, skuStockBefore: null, redisStockKey: '', reportBaseline: 0, orderNoKey: `catering:order:no:${storeA.storeCode}:${ymd}`, started: false
  }

  try {
    const snapBefore = readSnapshot()
    state.snapshotBefore = snapBefore
    logSnapshot('测试前快照', snapBefore)
    console.log(`测试前 operation_log.maxId=${snapBefore.maxLogId}；共享序号键 ${state.orderNoKey} 初始存在=${redis('EXISTS', state.orderNoKey)}`)

    // 报表基线（今日）
    const repBefore = await api(`/api/admin/report/summary?dateFrom=${today}&dateTo=${today}`, { token: m1.token })
    state.reportBaseline = Number(repBefore.json?.data?.kpi?.orderCount ?? 0)
    check('报表基线可读（今日订单量）', repBefore.status === 200 && repBefore.json?.code === 0, `status=${repBefore.status} orderCount=${state.reportBaseline}`)

    // 动态挑一张空闲桌（status=0，避开演示重点桌 A01/A02），取桌码
    const tablesRes = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: m1.token })
    const ownTables = tablesRes.json?.data?.list ?? []
    const idleTables = ownTables.filter((t) => t.status === 0).sort((a, b) => String(a.tableNo).localeCompare(String(b.tableNo)))
    const picked = idleTables.find((t) => !FOCUS_TABLE_NOS.has(t.tableNo)) || idleTables[0]
    check('动态选中空闲桌（status=0，避开演示重点桌）', tablesRes.status === 200 && !!picked, picked ? `tableId=${picked.id} tableNo=${picked.tableNo} status=${picked.status}` : JSON.stringify(ownTables.map((t) => `${t.tableNo}:${t.status}`)))
    if (!picked) throw new Error('没有可用空闲桌')
    state.tableId = Number(picked.id)
    state.tableNo = picked.tableNo
    state.tableStatusBefore = Number(picked.status)
    const qr = String(picked.qrCode || '')
    const qp = new URLSearchParams(qr.includes('?') ? qr.slice(qr.indexOf('?') + 1) : qr)
    const qrStoreId = Number(qp.get('storeId'))
    const qrTableId = Number(qp.get('tableId'))
    const qrSig = String(qp.get('sig') || '')
    check('桌码内容解析（storeId/tableId/sig）', qrStoreId === storeA.id && qrTableId === state.tableId && qrSig.length > 20, qr)

    const guestRes = await api('/api/customer/guest-token', { method: 'POST', body: { storeId: qrStoreId, tableId: qrTableId, sig: qrSig } })
    const guestToken = guestRes.json?.data?.token
    check('凭桌码换取访客令牌', guestRes.status === 200 && guestRes.json?.code === 0 && !!guestToken, `status=${guestRes.status} tableNo=${guestRes.json?.data?.tableNo}`)

    // 在浏览器里先建立 H5 访客会话（为后续评价页截图保留同源 sessionStorage）
    await setViewport(390, 844, true)
    await navigate(`${H5_URL}/#/pages/index/index?storeId=${qrStoreId}&tableId=${qrTableId}&sig=${encodeURIComponent(qrSig)}`)
    await waitExpr(`!!sessionStorage.getItem('guest_token')`, 15000, 'H5 访客会话建立')

    // 选一个可售且有库存的规格
    const dishesRes = await api('/api/customer/dish/list', { token: guestToken })
    const dishList = Array.isArray(dishesRes.json?.data) ? dishesRes.json.data : (dishesRes.json?.data?.list ?? [])
    let item = null
    for (const d of dishList) {
      if (d.soldOut) continue
      // 列表接口不返回规格（skus=null），需按菜品详情取规格；再核对 DB 库存 > 0
      const detailRes = await api(`/api/customer/dish/${Number(d.id)}`, { token: guestToken })
      const detailDish = detailRes.json?.data
      for (const s of (detailDish?.skus || d.skus || [])) {
        if (s.soldOut) continue
        const st = Number(mysql(`SELECT stock FROM dish_sku WHERE id=${Number(s.id)} AND store_id=${storeA.id} AND deleted=0 AND status=1;`))
        if (Number.isFinite(st) && st > 0) { item = { dishId: Number(d.id), dishName: detailDish?.dishName || d.dishName, skuId: Number(s.id), skuName: s.specName, stockBefore: st }; break }
      }
      if (item) break
    }
    check('从顾客端菜单选中可售有库存规格', dishesRes.status === 200 && !!item, item ? `${item.dishName}/${item.skuName} skuId=${item.skuId} stock=${item.stockBefore}` : 'none')
    if (!item) throw new Error('没有可售有库存的规格')
    state.skuId = item.skuId
    state.skuStockBefore = item.stockBefore
    state.redisStockKey = `catering:stock:${storeA.id}:${item.skuId}`
    // 清理该规格的旧预扣键，让本次下单按 DB 现值重新播种（脚本完成后再删除，由下次下单重播种）
    redis('DEL', state.redisStockKey)

    // 顾客下单
    const idem = `i22-${SUFFIX}`
    const createRes = await api('/api/customer/order', { method: 'POST', token: guestToken, body: { idempotentKey: idem, items: [{ dishId: item.dishId, skuId: item.skuId, quantity: 1 }] } })
    const orderNo = String(createRes.json?.data?.orderNo || '')
    state.orderNo = orderNo
    check('顾客扫码下单成功（待接单 status=0）', createRes.status === 200 && createRes.json?.code === 0 && createRes.json?.data?.status === 0, `status=${createRes.status} orderNo=${orderNo} pay=${createRes.json?.data?.payAmount}`)
    if (!orderNo) throw new Error('下单未返回订单号')
    state.orderId = Number(mysql(`SELECT id FROM biz_order WHERE order_no='${orderNo}' AND store_id=${storeA.id};`))
    if (!state.orderId) throw new Error('未能定位新建订单')
    state.started = true
    const tableAfterOrder = Number(mysql(`SELECT status FROM dining_table WHERE id=${state.tableId};`))
    check('下单后桌台转为已下单（2）', tableAfterOrder === 2, `tableStatus=${tableAfterOrder}`)

    // KDS 接单 → 出餐
    const acceptRes = await api(`/api/kds/order/${state.orderId}/accept`, { method: 'POST', token: m1.token })
    check('后厨接单成功（0→1）', acceptRes.status === 200 && acceptRes.json?.code === 0, `status=${acceptRes.status} code=${acceptRes.json?.code}`)
    const readyRes = await api(`/api/kds/order/${state.orderId}/ready`, { method: 'POST', token: m1.token })
    check('后厨出餐成功（1→2）', readyRes.status === 200 && readyRes.json?.code === 0, `status=${readyRes.status} code=${readyRes.json?.code}`)
    const custReady = await api(`/api/customer/order/${orderNo}`, { token: guestToken })
    check('顾客端订单进度为已出餐（status=2）', custReady.status === 200 && custReady.json?.data?.status === 2, `status=${custReady.status} orderStatus=${custReady.json?.data?.status} label=${custReady.json?.data?.statusLabel}`)

    // POS 现金结算（自动发起结账 2→3 → 支付成功 → 桌台 4）
    const settleRes = await api(`/api/pos/order/${state.orderId}/settle`, { method: 'POST', token: cashier.token, body: { method: 3 } })
    check('收银现金结算成功（订单 3 / 支付 1 / 桌台 4）', settleRes.status === 200 && settleRes.json?.code === 0 && settleRes.json?.data?.order?.status === 3 && settleRes.json?.data?.payment?.status === 1 && settleRes.json?.data?.tableStatus === 4,
      `status=${settleRes.status} order=${settleRes.json?.data?.order?.status} pay=${settleRes.json?.data?.payment?.status} table=${settleRes.json?.data?.tableStatus} amount=${settleRes.json?.data?.payment?.amount}`)

    // 顾客端订单进度 status=3
    const custSettled = await api(`/api/customer/order/${orderNo}`, { token: guestToken })
    check('顾客端订单进度为已结账（status=3）', custSettled.status === 200 && custSettled.json?.data?.status === 3, `status=${custSettled.status} orderStatus=${custSettled.json?.data?.status} label=${custSettled.json?.data?.statusLabel}`)

    // 提交评价
    const reviewContent = `导师意见整改主线演示评价 ${SUFFIX}`
    const submitRes = await api(`/api/customer/order/${orderNo}/review`, { method: 'POST', token: guestToken, body: { rating: 5, content: reviewContent } })
    check('已结账订单提交 5 星评价成功', submitRes.status === 200 && submitRes.json?.code === 0 && submitRes.json?.data?.rating === 5 && submitRes.json?.data?.content === reviewContent, `status=${submitRes.status} rating=${submitRes.json?.data?.rating} content=${submitRes.json?.data?.content}`)
    const reviewGet = await api(`/api/customer/order/${orderNo}/review`, { token: guestToken })
    check('GET 评价返回 reviewed=true（5 星 + 文字）', reviewGet.status === 200 && reviewGet.json?.data?.reviewed === true && reviewGet.json?.data?.rating === 5 && reviewGet.json?.data?.content === reviewContent, JSON.stringify(reviewGet.json?.data))
    state.reviewId = Number(mysql(`SELECT id FROM order_review WHERE order_id=${state.orderId};`))

    // 后台评价（manager01 本店口径）
    const adminReviews = await api(`/api/admin/reviews?storeId=${storeA.id}&pageSize=100`, { token: m1.token })
    const hitReview = (adminReviews.json?.data?.list ?? []).find((r) => r.orderNo === orderNo)
    check('manager01 评价管理查到本单评价', adminReviews.status === 200 && adminReviews.json?.code === 0 && !!hitReview && hitReview.rating === 5 && hitReview.content === reviewContent, `status=${adminReviews.status} total=${adminReviews.json?.data?.total} hit=${!!hitReview}`)

    // 报表订单量 +1
    const repAfter = await api(`/api/admin/report/summary?dateFrom=${today}&dateTo=${today}`, { token: m1.token })
    const afterCount = Number(repAfter.json?.data?.kpi?.orderCount ?? -1)
    check('报表今日订单量较基线 +1', repAfter.status === 200 && afterCount === state.reportBaseline + 1, `baseline=${state.reportBaseline} after=${afterCount}`)

    // 截图：顾客端已评价页 + 管理端评价管理
    await setViewport(390, 844, true)
    await navigate(`${H5_URL}/#/pages/review/review?orderNo=${encodeURIComponent(orderNo)}`)
    await waitExpr(`document.body.innerText.includes('本单已评价') && document.body.innerText.includes(${JSON.stringify(SUFFIX)})`, 15000, '顾客端已评价页')
    await sleep(500)
    await shot('review-submitted.png')
    check('截图 review-submitted.png（顾客端本单已评价）', true, '390×844')

    await setViewport(1440, 900, false)
    await uiLogin(CREDS.manager1[0], CREDS.manager1[1])
    await navigate(`${ADMIN_URL}/admin/reviews`)
    await waitExpr(`Array.from(document.querySelectorAll('[data-testid="review-table"] .el-table__body tbody tr')).some((tr) => tr.innerText.includes(${JSON.stringify(orderNo)}))`, 15000, '评价管理列表出现本单')
    await sleep(500)
    await shot('reviews-admin.png')
    const reviewRowsText = await cdp.eval(`Array.from(document.querySelectorAll('[data-testid="review-table"] .el-table__body tbody tr')).map((tr) => tr.innerText.replace(/\\s+/g, ' ').trim())`)
    check('截图 reviews-admin.png（店长评价管理显示本单 5 星评价）', reviewRowsText.some((r) => r.includes(orderNo) && r.includes(SUFFIX)), `rows=${reviewRowsText.length}`)
  } finally {
    await cleanupAndVerify(state, ctx)
  }
}

async function cleanupAndVerify(state, ctx) {
  console.log('\n--- C-清理与残留核对 ---')
  const { storeA } = ctx
  // 只清理本轮自建数据：订单/明细/支付/退款/评价/日志；共享当日序号键保持不动
  try {
    if (state.orderId) {
      mysql(`DELETE FROM order_review WHERE order_id=${state.orderId};`)
      mysql(`DELETE FROM refund_item WHERE refund_id IN (SELECT id FROM refund_record WHERE order_id=${state.orderId});`)
      mysql(`DELETE FROM refund_record WHERE order_id=${state.orderId};`)
      mysql(`DELETE FROM payment_record WHERE order_id=${state.orderId};`)
      mysql(`DELETE FROM order_item WHERE order_id=${state.orderId};`)
      mysql(`DELETE FROM biz_order WHERE id=${state.orderId};`)
    }
    if (state.snapshotBefore) {
      mysql(`DELETE FROM operation_log WHERE id > ${state.snapshotBefore.maxLogId};`)
    }
    if (state.tableId && state.tableStatusBefore !== null) {
      mysql(`UPDATE dining_table SET status=${state.tableStatusBefore} WHERE id=${state.tableId};`)
    }
    if (state.skuId && state.skuStockBefore !== null) {
      mysql(`UPDATE dish_sku SET stock=${state.skuStockBefore} WHERE id=${state.skuId};`)
    }
    if (state.redisStockKey) {
      redis('DEL', state.redisStockKey)
    }
  } catch (error) {
    check('清理执行无异常', false, String(error.message || error).slice(0, 300))
  }

  if (!state.snapshotBefore) return
  const snapAfter = readSnapshot()
  logSnapshot('清理后快照', snapAfter)
  check('清理后演示数据行数快照与测试前一致', snapAfter.text === state.snapshotBefore.text, `${state.snapshotBefore.text} -> ${snapAfter.text}`)
  check('清理后桌台状态快照与测试前一致', snapAfter.tableStatuses === state.snapshotBefore.tableStatuses, `before=${state.snapshotBefore.tableStatuses} after=${snapAfter.tableStatuses}`)

  if (state.orderId) {
    const residual = mysql(`SELECT CONCAT((SELECT COUNT(*) FROM biz_order WHERE id=${state.orderId}), '/', (SELECT COUNT(*) FROM order_item WHERE order_id=${state.orderId}), '/', (SELECT COUNT(*) FROM payment_record WHERE order_id=${state.orderId}), '/', (SELECT COUNT(*) FROM order_review WHERE order_id=${state.orderId}), '/', (SELECT COUNT(*) FROM operation_log WHERE id > ${state.snapshotBefore.maxLogId}));`)
    check('清理后测试订单/明细/支付/评价/操作日志残留均为 0', residual === '0/0/0/0/0', `order/item/payment/review/log = ${residual}`)
  }
  if (state.tableId) {
    const ts = Number(mysql(`SELECT status FROM dining_table WHERE id=${state.tableId};`))
    check('清理后桌台状态恢复原值', ts === state.tableStatusBefore, `tableId=${state.tableId} status=${ts} (原 ${state.tableStatusBefore})`)
  }
  if (state.skuId) {
    const stock = Number(mysql(`SELECT stock FROM dish_sku WHERE id=${state.skuId};`))
    const redisVal = state.redisStockKey ? redis('GET', state.redisStockKey) : ''
    check('清理后规格库存恢复原值', stock === state.skuStockBefore, `skuId=${state.skuId} stock=${stock} (原 ${state.skuStockBefore})`)
    check('Redis stock 键已删除（下次下单按 DB 现值重播种）', redisVal === '' || Number(redisVal) === state.skuStockBefore, `key=${state.redisStockKey} value=${redisVal || '(absent)'}`)
  }
  const locks = redis('--scan', '--pattern', 'catering:lock:table:*')
  check('桌台锁 catering:lock:table:* 无残留', locks === '', locks === '' ? 'scan 结果为空' : locks.replace(/\r?\n/g, ','))
  const orderNoKeyExists = redis('EXISTS', state.orderNoKey)
  check('当日共享序号键保留未删除', state.orderNoKey && orderNoKeyExists === '1', `key=${state.orderNoKey} exists=${orderNoKeyExists} value=${redis('GET', state.orderNoKey)}`)
}

// ------------------------------------------------------------------ 主流程

async function main() {
  console.log(`============ I-22 导师意见整改实测 时间=${new Date().toISOString()} ============`)
  if (!EDGE) throw new Error('未找到 Edge 浏览器')
  await mkdir(SHOTS_DIR, { recursive: true })

  // API 登录与动态门店 ID
  const admin = await loginApi(CREDS.admin)
  const m1 = await loginApi(CREDS.manager1)
  const m2 = await loginApi(CREDS.manager2)
  const cashier = await loginApi(CREDS.cashier1)
  const storesRes = await api('/api/admin/stores?pageNum=1&pageSize=200', { token: admin.token })
  const stores = storesRes.json?.data?.list ?? []
  const storeA = stores.find((s) => s.storeCode === 'S001')
  const storeB = stores.find((s) => s.storeCode === 'S002')
  check('动态查询门店 S001/S002 storeId', storesRes.status === 200 && !!storeA && !!storeB && storeA.id !== storeB.id, `S001.id=${storeA?.id} S002.id=${storeB?.id}`)
  if (!storeA || !storeB) throw new Error('缺少演示门店 S001/S002')
  console.log(`门店动态解析: S001(id=${storeA.id} ${storeA.storeName}) / S002(id=${storeB.id} ${storeB.storeName})`)

  // 管理员视角取两店订单与桌台，供跨店断言和服务端动态期望
  const ordersA = await api(`/api/admin/orders?storeId=${storeA.id}&pageNum=1&pageSize=100`, { token: admin.token })
  const ordersB = await api(`/api/admin/orders?storeId=${storeB.id}&pageNum=1&pageSize=100`, { token: admin.token })
  const tablesA = await api(`/api/admin/tables?storeId=${storeA.id}&pageNum=1&pageSize=200`, { token: admin.token })
  const tablesB = await api(`/api/admin/tables?storeId=${storeB.id}&pageNum=1&pageSize=200`, { token: admin.token })
  const orderListA = ordersA.json?.data?.list ?? []
  const orderListB = ordersB.json?.data?.list ?? []
  const tableNosA = (tablesA.json?.data?.list ?? []).map((t) => t.tableNo)
  const tableNosB = (tablesB.json?.data?.list ?? []).map((t) => t.tableNo)
  check('管理员可读两店订单与桌台（基线数据存在）', orderListA.length > 0 && orderListB.length > 0 && tableNosA.length > 0 && tableNosB.length > 0, `orders A/B=${orderListA.length}/${orderListB.length} tables A/B=${tableNosA.length}/${tableNosB.length}`)
  const orderA = orderListA[0]
  const orderB = orderListB[0]
  const orderNoA = String(orderA?.orderNo || '')
  const orderNoB = String(orderB?.orderNo || '')

  // ------------------------------------------------------------ A. 两店隔离（API）
  console.log('\n--- A. 两店隔离（导师意见 1）---')
  async function crossStoreAssert(label, token, otherStoreId, otherOrderId, otherOrderNo) {
    const targets = [
      ['订单列表', `/api/admin/orders?storeId=${otherStoreId}`],
      ['桌台列表', `/api/admin/tables?storeId=${otherStoreId}`],
      ['菜品列表', `/api/admin/dishes?storeId=${otherStoreId}`],
      ['评价列表', `/api/admin/reviews?storeId=${otherStoreId}`],
      ['员工账号列表', `/api/admin/accounts?storeId=${otherStoreId}`],
      ['对方订单详情', `/api/admin/orders/${otherOrderId}`]
    ]
    for (const [name, p] of targets) {
      const r = await api(p, { token })
      check(`${label} 跨店访问${name} 403`, r.status === 403 && r.json?.code === 403 && String(r.json?.message || '').includes('无权访问其他门店的数据'), `status=${r.status} code=${r.json?.code} message=${r.json?.message}`)
    }
  }
  await crossStoreAssert('manager01→S002', m1.token, storeB.id, orderB.id, orderNoB)
  await crossStoreAssert('manager02→S001', m2.token, storeA.id, orderA.id, orderNoA)

  // admin 两店可读
  for (const [store, storeLabel, orderId] of [[storeA, 'S001', orderA.id], [storeB, 'S002', orderB.id]]) {
    const listPaths = [
      ['订单列表', `/api/admin/orders?storeId=${store.id}`],
      ['桌台列表', `/api/admin/tables?storeId=${store.id}`],
      ['菜品列表', `/api/admin/dishes?storeId=${store.id}`],
      ['评价列表', `/api/admin/reviews?storeId=${store.id}`],
      ['员工账号列表', `/api/admin/accounts?storeId=${store.id}`],
      ['订单详情', `/api/admin/orders/${orderId}`]
    ]
    let allOk = true
    let detail = ''
    for (const [name, p] of listPaths) {
      const r = await api(p, { token: admin.token })
      const ok = r.status === 200 && r.json?.code === 0
      if (!ok) { allOk = false; detail += `${name}:${r.status};` }
    }
    check(`admin 可读 ${storeLabel} 六类资源均 200`, allOk, detail || 'orders/tables/dishes/reviews/accounts/orderDetail = 200')
  }

  // 启动 Edge
  edgeDir = await mkdtemp(path.join(os.tmpdir(), 'i22-edge-'))
  edgeProc = spawn(EDGE, ['--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check', `--remote-debugging-port=${CDP_PORT}`, `--user-data-dir=${edgeDir}`, 'about:blank'], { stdio: 'ignore' })
  let target = null
  for (let i = 0; i < 60; i++) {
    try { const list = await (await fetch(`http://127.0.0.1:${CDP_PORT}/json/list`)).json(); target = list.find((t) => t.type === 'page'); if (target) break } catch {}
    await sleep(250)
  }
  if (!target) throw new Error('Edge CDP 未就绪')
  cdp = new CDP(target.webSocketDebuggerUrl)
  await cdp.open()
  await cdp.send('Page.enable')
  await cdp.send('Runtime.enable')
  await setViewport(1440, 900, false)

  // ------------------------------------------------------------ A. 两店隔离（UI）
  await uiLogin(CREDS.manager1[0], CREDS.manager1[1])
  await navigate(`${ADMIN_URL}/admin/orders`)
  await waitExpr(`!!document.querySelector('[data-testid="order-table"]')`, 15000, 'manager01 订单页')
  await sleep(300)
  // 订单页默认筛选「今天」；演示数据日期可能是更早日期，先清空日期范围再查询（仍只显示本店数据）
  await cdp.eval(`(() => { const w = document.querySelector('.el-date-editor'); if (!w) return; w.dispatchEvent(new MouseEvent('mouseenter', { bubbles: true })); const ic = w.querySelector('.el-range__close-icon'); if (ic) { ic.style.visibility = 'visible'; ic.style.opacity = '1'; ic.click() } })()`)
  await sleep(250)
  await cdp.eval(`document.querySelector('[data-testid="search-btn"]')?.click()`)
  await waitExpr(`document.querySelectorAll('[data-testid="order-table"] .el-table__body tbody tr').length > 0`, 15000, 'manager01 订单列表')
  await sleep(400)
  const m1OrderRows = await tableRows('[data-testid="order-table"] .el-table__body tbody tr')
  const m1OrderNos = m1OrderRows.map((r) => r[0])
  check('UI manager01 订单管理仅显示 S001 订单', m1OrderNos.length > 0 && m1OrderNos.every((n) => n.startsWith(storeA.storeCode)) && m1OrderNos.every((n) => !n.startsWith(storeB.storeCode)), `rows=${m1OrderNos.length} sample=${m1OrderNos.slice(0, 2).join(',')}`)
  await shot('manager01-orders.png')
  await navigate(`${ADMIN_URL}/admin/tables`)
  await waitExpr(`document.querySelectorAll('.el-table__body tbody tr').length > 0`, 15000, 'manager01 桌台列表')
  await sleep(400)
  const m1TableRows = await tableRows('.el-table__body tbody tr')
  const m1TableNos = m1TableRows.map((r) => r[0])
  check('UI manager01 桌台管理仅显示一号店桌台（无二号店桌台）', sameSet(m1TableNos, tableNosA) && m1TableNos.every((t) => !tableNosB.includes(t)), `哪些=${m1TableNos.join(',')}`)
  await shot('manager01-tables.png')

  await uiLogin(CREDS.manager2[0], CREDS.manager2[1])
  await navigate(`${ADMIN_URL}/admin/orders`)
  await waitExpr(`!!document.querySelector('[data-testid="order-table"]')`, 15000, 'manager02 订单页')
  await sleep(300)
  await cdp.eval(`(() => { const w = document.querySelector('.el-date-editor'); if (!w) return; w.dispatchEvent(new MouseEvent('mouseenter', { bubbles: true })); const ic = w.querySelector('.el-range__close-icon'); if (ic) { ic.style.visibility = 'visible'; ic.style.opacity = '1'; ic.click() } })()`)
  await sleep(250)
  await cdp.eval(`document.querySelector('[data-testid="search-btn"]')?.click()`)
  await waitExpr(`document.querySelectorAll('[data-testid="order-table"] .el-table__body tbody tr').length > 0`, 15000, 'manager02 订单列表')
  await sleep(400)
  const m2OrderRows = await tableRows('[data-testid="order-table"] .el-table__body tbody tr')
  const m2OrderNos = m2OrderRows.map((r) => r[0])
  check('UI manager02 订单管理仅显示 S002 订单', m2OrderNos.length > 0 && m2OrderNos.every((n) => n.startsWith(storeB.storeCode)) && m2OrderNos.every((n) => !n.startsWith(storeA.storeCode)), `rows=${m2OrderNos.length} sample=${m2OrderNos.slice(0, 2).join(',')}`)
  await shot('manager02-orders.png')
  await navigate(`${ADMIN_URL}/admin/tables`)
  await waitExpr(`document.querySelectorAll('.el-table__body tbody tr').length > 0`, 15000, 'manager02 桌台列表')
  await sleep(400)
  const m2TableRows = await tableRows('.el-table__body tbody tr')
  const m2TableNos = m2TableRows.map((r) => r[0])
  check('UI manager02 桌台管理仅显示二号店桌台', sameSet(m2TableNos, tableNosB) && m2TableNos.every((t) => !tableNosA.includes(t)), `桌台=${m2TableNos.join(',')}`)
  await shot('manager02-tables.png')

  // ------------------------------------------------------------ B. 收银菜单收口
  console.log('\n--- B. 收银菜单收口（导师意见 2）---')
  // 接口侧：收口只发生在菜单层，backend dish:view 仍对 CASHIER 开放
  const cashierDishes = await api('/api/admin/dishes', { token: cashier.token })
  check('接口侧 cashier01 GET /api/admin/dishes 仍 200', cashierDishes.status === 200 && cashierDishes.json?.code === 0, `status=${cashierDishes.status} code=${cashierDishes.json?.code}`)
  const cashierCats = await api('/api/admin/dish-categories', { token: cashier.token })
  check('接口侧 cashier01 GET /api/admin/dish-categories 仍 200', cashierCats.status === 200 && cashierCats.json?.code === 0, `status=${cashierCats.status} code=${cashierCats.json?.code}`)
  const cashierPosMenu = await api('/api/pos/order/menu', { token: cashier.token })
  check('接口侧 cashier01 POS 读菜品菜单仍 200（不受菜单收口影响）', cashierPosMenu.status === 200 && cashierPosMenu.json?.code === 0, `status=${cashierPosMenu.status} code=${cashierPosMenu.json?.code}`)

  await uiLogin(CREDS.cashier1[0], CREDS.cashier1[1])
  await waitExpr(`document.querySelectorAll('.shell-menu .el-menu-item').length > 0`, 10000, 'cashier01 侧栏菜单')
  const cashierMenus = await sidebarTitles()
  const cashierMenuExpected = ['订单管理', '收银台']
  check('UI cashier01 侧栏只有「订单管理 + 收银台」', sameSet(cashierMenus, cashierMenuExpected) && cashierMenus.length === 2, `侧栏=[${cashierMenus.join(',')}]`)
  check('UI cashier01 侧栏不含分类管理/菜品管理', !cashierMenus.includes('分类管理') && !cashierMenus.includes('菜品管理'), `侧栏=[${cashierMenus.join(',')}]`)
  await shot('cashier01-sidebar.png')

  await navigate(`${ADMIN_URL}/admin/dishes`)
  await waitExpr(`location.pathname === '/403'`, 12000, 'cashier01 直达 /admin/dishes 落 /403')
  check('UI cashier01 直达 /admin/dishes 落 /403', true, `最终路径=${await cdp.eval(`location.pathname`)}`)
  await sleep(400)
  await shot('cashier01-403.png')
  await navigate(`${ADMIN_URL}/admin/dish-categories`)
  await waitExpr(`location.pathname === '/403'`, 12000, 'cashier01 直达 /admin/dish-categories 落 /403')
  check('UI cashier01 直达 /admin/dish-categories 落 /403', true, `最终路径=${await cdp.eval(`location.pathname`)}`)

  await uiLogin(CREDS.manager1[0], CREDS.manager1[1])
  await waitExpr(`document.querySelectorAll('.shell-menu .el-menu-item').length > 0`, 10000, 'manager01 侧栏菜单')
  const managerMenus = await sidebarTitles()
  const managerMust = ['分类管理', '菜品管理', '评价管理', '员工账号', '统计报表']
  check('UI manager01 侧栏仍有分类/菜品/评价/员工/报表', managerMust.every((m) => managerMenus.includes(m)), `侧栏=[${managerMenus.join(',')}]`)
  check('UI manager01 侧栏不含门店管理', !managerMenus.includes('门店管理'), `侧栏=[${managerMenus.join(',')}]`)
  await shot('manager01-sidebar.png')

  // ------------------------------------------------------------ C. 主线含评价
  await runGroupC({ storeA, storeB, admin, m1, m2, cashier })

  const errors = cdp.logs.filter((l) => !l.includes('favicon'))
  check('浏览器控制台 0 错误', errors.length === 0, errors.slice(0, 3).join(' | ') || 'no console errors')
  const uniqueShots = [...new Set(shotFiles)]
  check('截图文件齐全', ['manager01-orders.png', 'manager01-tables.png', 'manager02-orders.png', 'manager02-tables.png', 'cashier01-sidebar.png', 'cashier01-403.png', 'manager01-sidebar.png', 'review-submitted.png', 'reviews-admin.png'].every((f) => existsSync(path.join(SHOTS_DIR, f))), uniqueShots.join(', '))
  cdp.ws.close()
}

let exitCode = 0
try {
  await main()
} catch (error) {
  fail++
  failures.push('脚本异常')
  console.log(`FAIL  脚本异常 — ${String(error.message || error).slice(0, 500)}`)
} finally {
  try { if (edgeProc) edgeProc.kill() } catch {}
  await sleep(400)
  if (edgeDir) await rm(edgeDir, { recursive: true, force: true }).catch(() => {})
  console.log('\n=============== 截图清单 ===============')
  for (const f of [...new Set(shotFiles)]) console.log(`  docs/evidence/shots-i22/${f}`)
  console.log(`\n=============== 汇总：${pass} 通过 / ${fail} 失败（断言 ${checks.length} 条）===============`)
  if (failures.length) console.log(`失败项：${failures.join('；')}`)
  if (fail > 0) exitCode = 1
}
process.exit(exitCode)