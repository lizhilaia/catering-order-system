#!/usr/bin/env node
/**
 * I-26 前端 UI 去模板化与视觉统一实测（dev 环境，localhost；零新增依赖）
 *
 * 覆盖：
 *   A. token 与根因计算样式硬断言（getComputedStyle 实测）：
 *      · 登录页：无渐变、品牌栏 #1f2329、4 张演示卡、点击 demo-chip-manager02 填入、1366/375 无横向滚动、
 *        375×812 输入框与登录按钮在可视区可点击；
 *      · 壳层：侧栏选中项非整片橙 + inset 3px 橙竖条、208px 宽；表格平面（box-shadow none / 4px 圆角 / 1px 边框）；
 *      · 报表：KPI 平面卡片 tabular-nums、el-card 4px 无阴影、forecast-algo 单行可见含模型名（高度 ≤40）且无重复文案、
 *        点击 forecast-metric-orders 切换为订单量曲线（is-active + data-metric）；
 *      · 收银结算：.methods 为 3 列 grid；选中 .el-radio-button__inner 四边 1px 边框、高 ≥48px、浅橙底（非实橙）、
 *        橙色文字；原生 radio 不可见；pos-settle-submit 双行含「会员储值」「收款」且金额与 pos-amount-pay 一致；
 *        结算面板 4px 无阴影 400–420px；抹零仍为 el-switch、折扣仍为 el-input-number；
 *      · KDS：filter-group 按钮组 1px 边框 + 背景色、非原生裸圆圈；卡片 6px 圆角无重阴影；点击「已出餐」切换 active。
 *   B. 新版界面 1366×768 截图（无横向滚动、控制台 0 error、window.__appErrors() 为空）：
 *      login-1366.png / admin-orders.png / members-admin.png / report-forecast.png / pos-settle-member.png / kds-filter.png
 *   C. 顾客 H5 390×844：首页无渐变、主按钮收敛到 #ff6b35 且圆角非胶囊、无横向滚动；菜单页价格/主按钮主色一致；
 *      h5-index.png / h5-menu.png。
 *   D. 自清理：临时会员/流水/订单/明细/支付/交班/临时收银员/操作日志/桌台状态/库存/Redis 键；
 *      16 张表行数快照与桌台状态快照前后一致、残留 0；当日共享单号键保留。
 *
 * 用法（demo1 根目录；后端 8080、管理端 5173、H5 5174、MySQL、Redis 已启动；MYSQL_PWD/DB_PASSWORD 由环境注入）：
 *   node docs/evidence/scripts/i26-ui-check.mjs
 */
import { execFileSync, spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const EVIDENCE_DIR = path.resolve(SCRIPT_DIR, '..')
const SHOTS_DIR = path.join(EVIDENCE_DIR, 'shots-i26')
const EVIDENCE_FILE = path.join(EVIDENCE_DIR, 'i26-ui.txt')
const API = String(process.env.API_BASE || 'http://localhost:8080').replace(/\/+$/, '')
const ADMIN_URL = String(process.env.ADMIN_BASE_URL || 'http://localhost:5173').replace(/\/+$/, '')
const H5_URL = String(process.env.H5_BASE_URL || 'http://localhost:5174').replace(/\/+$/, '')
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const DB_PASSWORD = process.env.DB_PASSWORD || process.env.MYSQL_PWD || ''
const REDIS_CLI = process.env.REDIS_CLI_BIN || 'D:/Redis/redis-cli.exe'
const REDIS_PORT = String(process.env.REDIS_PORT || 6379)
const REDIS_DB = String(process.env.REDIS_DB_NUM || 0)
const EDGE = ['C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Microsoft/Edge/Application/msedge.exe'].find((p) => existsSync(p))
const CDP_PORT = Number(process.env.CDP_PORT || 9542)
const SUFFIX = Date.now().toString(36).slice(-6)
const FOCUS_TABLE_NOS = new Set(['A01', 'A02'])

const CREDS = {
  admin: [process.env.ADMIN_USERNAME || 'admin', process.env.ADMIN_PASSWORD || 'Admin@123'],
  manager1: [process.env.MANAGER_USERNAME || 'manager01', process.env.MANAGER_PASSWORD || 'Store@123']
}

const PHONE_SEED = String(Date.now() % 100000000).padStart(8, '0')
const MEMBER_PHONE = `199${PHONE_SEED}`
const MEMBER_NAME = 'I26视觉会员'
const RECHARGE_AMOUNT = 300.00

const logLines = []
const checks = []
const failures = []
const shotFiles = []
let pass = 0
let fail = 0

function log(line = '') {
  console.log(line)
  logLines.push(line)
}

function check(name, ok, detail) {
  checks.push({ name, ok, detail })
  if (ok) pass++
  else { fail++; failures.push(name) }
  log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? ' — ' + detail : ''}`)
}

function mysql(sql) {
  const env = { ...process.env }
  if (DB_PASSWORD) env.MYSQL_PWD = DB_PASSWORD
  return execFileSync(MYSQL_BIN, ['-uroot', '-N', '-B', '--default-character-set=utf8mb4', DB_NAME, '-e', sql], { env, encoding: 'utf8' }).trim()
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

function todayYmd() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}

// ------------------------------------------------------------------ 快照

const SNAP_COLS = ['store', 'sys_user', 'dining_table', 'dish_category', 'dish', 'dish_sku', 'biz_order', 'order_item', 'payment_record', 'order_review', 'refund_record', 'refund_item', 'shift_record', 'operation_log', 'member', 'member_transaction']

function readSnapshot() {
  const parts = SNAP_COLS.map((t) => `(SELECT COUNT(*) FROM \`${t}\`)`).join(', ')
  const values = mysql(`SELECT CONCAT_WS('/', ${parts});`)
  const tableStatuses = mysql(`SELECT GROUP_CONCAT(CONCAT(id, ':', status) ORDER BY id) FROM dining_table WHERE deleted=0;`)
  const maxLogId = Number(mysql(`SELECT COALESCE(MAX(id), 0) FROM operation_log;`))
  return { text: values, values: values.split('/').map(Number), tableStatuses, maxLogId }
}

function logSnapshot(label, snap) {
  const pairs = SNAP_COLS.map((c, i) => `${c}=${snap.values[i]}`).join(' ')
  log(`${label}: ${pairs}`)
}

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
        this.logs.push(`[${m.params.type}] ${m.params.args.map((a) => a.value ?? a.description ?? '').join(' ')}`)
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

async function startEdge() {
  edgeDir = await mkdtemp(path.join(os.tmpdir(), 'i26-edge-'))
  edgeProc = spawn(EDGE, ['--headless=new', '--disable-gpu', '--no-first-run', '--hide-scrollbars', `--remote-debugging-port=${CDP_PORT}`, `--user-data-dir=${edgeDir}`, '--window-size=1366,768', 'about:blank'], { stdio: 'ignore' })
  let target = null
  const deadline = Date.now() + 20000
  while (Date.now() < deadline) {
    try {
      const list = await fetch(`http://127.0.0.1:${CDP_PORT}/json/list`).then((r) => r.json())
      target = list.find((t) => t.type === 'page' && t.webSocketDebuggerUrl)
      if (target) break
    } catch {}
    await sleep(250)
  }
  if (!target) throw new Error('Edge CDP 启动失败')
  cdp = new CDP(target.webSocketDebuggerUrl)
  await cdp.open()
  await cdp.send('Page.enable')
  await cdp.send('Runtime.enable')
}

async function stopEdge() {
  try { cdp?.ws?.close() } catch {}
  try { edgeProc?.kill() } catch {}
  await sleep(300)
  try { await rm(edgeDir, { recursive: true, force: true }) } catch {}
}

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

async function noHorizontalScroll() {
  return cdp.eval(`document.documentElement.scrollWidth <= window.innerWidth`)
}

async function uiLogin(username, password) {
  await navigate(`${ADMIN_URL}/login`)
  await waitExpr(`!!document.querySelector('.login-form input')`, 15000, '登录页输入框')
  await cdp.eval(`localStorage.clear(); sessionStorage.clear(); window.__i26Fresh = true`)
  await cdp.send('Page.reload')
  await waitExpr(`window.__i26Fresh === undefined && !!document.querySelector('.login-form input')`, 15000, '登录页重载输入框')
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

function errorsSince(mark) {
  return (cdp.logs || []).slice(mark).filter((l) => l.startsWith('[error]') || l.startsWith('[exception]'))
}

// ------------------------------------------------------------------ 主流程

async function main() {
  log(`============ I-26 前端 UI 去模板化与视觉统一实测 时间=${new Date().toISOString()} ============`)
  if (!EDGE) throw new Error('未找到 Edge 浏览器')
  await mkdir(SHOTS_DIR, { recursive: true })

  const health = await fetch(API + '/api/health').then((r) => r.json()).catch(() => null)
  check('后端健康检查 up', health?.code === 0 && health?.data?.status === 'up', `code=${health?.code} status=${health?.data?.status}`)
  const adminHome = await fetch(ADMIN_URL + '/').then((r) => ({ status: r.status })).catch(() => ({ status: 0 }))
  check('管理端 dev server 可访问', adminHome.status === 200, `status=${adminHome.status}`)
  const h5Home = await fetch(H5_URL + '/').then((r) => ({ status: r.status })).catch(() => ({ status: 0 }))
  check('顾客端 H5 dev server 可访问', h5Home.status === 200, `status=${h5Home.status}`)

  const admin = await loginApi(CREDS.admin)
  const m1 = await loginApi(CREDS.manager1)

  const storesRes = await api('/api/admin/stores?pageNum=1&pageSize=200', { token: admin.token })
  const stores = storesRes.json?.data?.list ?? []
  const storeA = stores.find((s) => s.storeCode === 'S001')
  check('动态查询门店 S001', storesRes.status === 200 && !!storeA, `S001.id=${storeA?.id} ${storeA?.storeName}`)
  if (!storeA) throw new Error('缺少演示门店 S001')
  log(`门店动态解析: S001(id=${storeA.id} ${storeA.storeName})`)

  const snapBefore = readSnapshot()
  logSnapshot('测试前快照', snapBefore)
  const orderNoKey = `catering:order:no:${storeA.storeCode}:${todayYmd().replace(/-/g, '')}`
  const orderNoKeyBefore = redis('GET', orderNoKey)

  const state = { snapshotBefore: snapBefore, memberIds: [], userIds: [], orderIds: [], tableRestores: [], skuRestores: [], redisKeys: [], shiftId: 0, orderNoKey, orderNoKeyBefore }

  // ---- 前置数据（自建自清）----
  const createMember = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: MEMBER_PHONE, name: MEMBER_NAME } })
  const member = createMember.json?.data
  if (member?.id) state.memberIds.push(member.id)
  check('临时会员开卡成功（199 测试号段）', createMember.status === 200 && createMember.json?.code === 0 && member?.storeId === storeA.id && member?.phone === MEMBER_PHONE, `id=${member?.id} phone=${member?.phone}`)
  if (!member?.id) throw new Error('开卡失败，后续断言无法继续')
  const recharge = await api(`/api/admin/members/${member.id}/recharge`, { method: 'POST', token: m1.token, body: { amount: RECHARGE_AMOUNT } })
  check('临时会员模拟充值 300.00 成功（供收银台选会员截屏）', recharge.status === 200 && Number(recharge.json?.data?.balance) === RECHARGE_AMOUNT, `balance=${recharge.json?.data?.balance}`)

  const tempUsername = `i26c_${SUFFIX}`
  const tempPassword = 'Passw0rd1'
  const createCashier = await api(`/api/admin/accounts?storeId=${storeA.id}`, {
    method: 'POST', token: m1.token,
    body: { username: tempUsername, password: tempPassword, realName: 'I26实测收银', phone: '', roleCode: 'CASHIER' }
  })
  const tempUser = createCashier.json?.data
  if (tempUser?.id) state.userIds.push(tempUser.id)
  check('店长创建临时收银员账号（用于现金结算对照单，结束后删除）', createCashier.status === 200 && tempUser?.roleCode === 'CASHIER', `id=${tempUser?.id} username=${tempUsername}`)
  const tempCashier = await loginApi([tempUsername, tempPassword])

  const tablesRes = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: m1.token })
  const ownTables = tablesRes.json?.data?.list ?? []
  const idleTables = ownTables.filter((t) => t.status === 0).sort((a, b) => String(a.tableNo).localeCompare(String(b.tableNo)))
  const picked = idleTables.filter((t) => !FOCUS_TABLE_NOS.has(t.tableNo)).slice(0, 2)
  check('动态选中 2 张空闲桌（status=0，避开演示重点桌；不清空既有桌台状态）',
    tablesRes.status === 200 && picked.length === 2,
    picked.length ? picked.map((t) => `${t.tableNo}(id=${t.id})`).join(' ') : `idle=${idleTables.map((t) => t.tableNo).join(',')}`)
  if (picked.length !== 2) throw new Error('可用空闲桌不足 2 张')
  for (const t of picked) state.tableRestores.push({ id: Number(t.id), statusBefore: 0 })

  async function guestTokenFor(table) {
    const qr = String(table.qrCode || '')
    const qp = new URLSearchParams(qr.includes('?') ? qr.slice(qr.indexOf('?') + 1) : qr)
    const storeId = Number(qp.get('storeId'))
    const tableId = Number(qp.get('tableId'))
    const sig = String(qp.get('sig') || '')
    const r = await api('/api/customer/guest-token', { method: 'POST', body: { storeId, tableId, sig } })
    return { token: r.json?.data?.token, status: r.status, storeId, tableId, sig }
  }
  const guests = []
  for (const t of picked) guests.push(await guestTokenFor(t))
  check('桌台列表实时二维码换取访客令牌成功', guests.every((g) => g.status === 200 && !!g.token), `已换 ${guests.filter((g) => g.token).length}/${guests.length}`)

  const dishesRes = await api('/api/customer/dish/list', { token: guests[0].token })
  const dishList = Array.isArray(dishesRes.json?.data) ? dishesRes.json.data : (dishesRes.json?.data?.list ?? [])
  let item = null
  for (const d of dishList) {
    if (d.soldOut) continue
    const detailRes = await api(`/api/customer/dish/${Number(d.id)}`, { token: guests[0].token })
    const detailDish = detailRes.json?.data
    for (const sku of (detailDish?.skus || d.skus || [])) {
      if (sku.soldOut) continue
      const stock = Number(mysql(`SELECT stock FROM dish_sku WHERE id=${Number(sku.id)} AND store_id=${storeA.id} AND deleted=0 AND status=1;`))
      if (Number.isFinite(stock) && stock >= 2) {
        item = { dishId: Number(d.id), dishName: detailDish?.dishName || d.dishName, skuId: Number(sku.id), skuName: sku.specName, stockBefore: stock }
        break
      }
    }
    if (item) break
  }
  check('从顾客端菜单选中可售且库存≥2 的规格', dishesRes.status === 200 && !!item, item ? `${item.dishName}/${item.skuName} skuId=${item.skuId} stock=${item.stockBefore}` : 'none')
  if (!item) throw new Error('没有可售且有足够库存的规格')
  state.skuRestores.push({ skuId: item.skuId, stockBefore: item.stockBefore })
  const redisStockKey = `catering:stock:${storeA.id}:${item.skuId}`
  state.redisKeys.push(redisStockKey)
  redis('DEL', redisStockKey)

  async function createAndCook(guestToken, table, idempotentKey) {
    const createRes = await api('/api/customer/order', { method: 'POST', token: guestToken, body: { idempotentKey, items: [{ dishId: item.dishId, skuId: item.skuId, quantity: 1 }] } })
    const orderNo = String(createRes.json?.data?.orderNo || '')
    if (!orderNo) throw new Error(`下单失败: ${JSON.stringify(createRes.json)}`)
    const orderId = Number(mysql(`SELECT id FROM biz_order WHERE order_no='${orderNo}' AND store_id=${storeA.id};`))
    state.orderIds.push(orderId)
    const accept = await api(`/api/kds/order/${orderId}/accept`, { method: 'POST', token: m1.token })
    const ready = await api(`/api/kds/order/${orderId}/ready`, { method: 'POST', token: m1.token })
    return { orderNo, orderId, tableNo: table.tableNo, tableId: Number(table.id), createStatus: createRes.status, pay: Number(createRes.json?.data?.payAmount), acceptOk: accept.status === 200, readyOk: ready.status === 200 }
  }

  const orderA = await createAndCook(guests[0].token, picked[0], `i26-ready-${SUFFIX}`)
  check('桌 A：顾客扫码下单 → KDS 接单/出餐（READY，留待 POS 结算页与 KDS 截图，不结算）',
    orderA.createStatus === 200 && orderA.acceptOk && orderA.readyOk
    && Number(mysql(`SELECT status FROM biz_order WHERE id=${orderA.orderId};`)) === 2
    && Number(mysql(`SELECT status FROM dining_table WHERE id=${picked[0].id};`)) === 2,
    `orderNo=${orderA.orderNo} orderId=${orderA.orderId} pay=${orderA.pay} table=${orderA.tableNo}`)
  const orderB = await createAndCook(guests[1].token, picked[1], `i26-cash-${SUFFIX}`)
  check('桌 B：顾客扫码下单 → KDS 接单/出餐（READY）',
    orderB.createStatus === 200 && orderB.acceptOk && orderB.readyOk
    && Number(mysql(`SELECT status FROM biz_order WHERE id=${orderB.orderId};`)) === 2,
    `orderNo=${orderB.orderNo} orderId=${orderB.orderId} pay=${orderB.pay} table=${orderB.tableNo}`)

  const openShift = await api('/api/pos/shift/open', { method: 'POST', token: tempCashier.token })
  state.shiftId = Number(openShift.json?.data?.id ?? 0)
  check('临时收银员开班成功（供桌 B 现金结算）', openShift.status === 200 && openShift.json?.code === 0 && state.shiftId > 0, `shiftId=${state.shiftId} shiftNo=${openShift.json?.data?.shiftNo}`)
  const settleCash = await api(`/api/pos/order/${orderB.orderId}/settle`, { method: 'POST', token: tempCashier.token, body: { method: 3 } })
  check('桌 B 现金结算成功（status=3，供订单管理「补打小票」截屏）',
    settleCash.status === 200 && settleCash.json?.data?.order?.status === 3 && settleCash.json?.data?.payment?.method === 3
    && Number(mysql(`SELECT status FROM biz_order WHERE id=${orderB.orderId};`)) === 3,
    `orderStatus=${settleCash.json?.data?.order?.status} pay=${settleCash.json?.data?.payment?.amount}`)

  await startEdge()
  try {
    await runWithState(state, member, orderA, orderB, picked[0], guests[0])
  } finally {
    await stopEdge()
    await cleanupAndVerify(state)
  }

  log(`\n截图文件（${shotFiles.length} 个）: ${shotFiles.join(', ')}`)
  log(`=============== 汇总：${pass} 通过 / ${fail} 失败（断言 ${checks.length} 条）===============`)
  if (fail > 0) log('失败项: ' + failures.join(' | '))
  await mkdir(EVIDENCE_DIR, { recursive: true })
  await writeFile(EVIDENCE_FILE, logLines.join('\n') + '\n', 'utf8')
  console.log(`\n证据已写入: ${EVIDENCE_FILE}`)
  if (fail > 0) process.exitCode = 1
}

async function runWithState(state, member, orderA, orderB, tableA, guestA) {
  // ================================================================ A1. 登录页
  log('\n--- A1. 登录页（去模板化 / 演示卡填入 / 1366 与 375 响应式） ---')
  await setViewport(1366, 768, false)
  const markLogin = cdp.logs.length
  await navigate(`${ADMIN_URL}/login`)
  await waitExpr(`!!document.querySelector('.login-form input') && document.querySelectorAll('[data-testid^="demo-chip-"]').length === 4`, 20000, '登录页与 4 张演示卡加载')
  await sleep(400)

  const login1366 = await cdp.eval(`(() => {
    const page = document.querySelector('.login-page')
    const brand = document.querySelector('.login-brand')
    const panel = document.querySelector('.login-panel')
    const ps = page ? getComputedStyle(page) : null
    const bs = brand ? getComputedStyle(brand) : null
    const ns = panel ? getComputedStyle(panel) : null
    const chips = Array.from(document.querySelectorAll('[data-testid^="demo-chip-"]'))
    return {
      pageBgImage: ps?.backgroundImage, pageBg: ps?.backgroundColor,
      brandBgImage: bs?.backgroundImage, brandBg: bs?.backgroundColor,
      panelRadius: ns?.borderRadius, panelShadow: ns?.boxShadow,
      chipIds: chips.map((c) => c.getAttribute('data-testid')),
      chipRoles: chips.map((c) => (c.querySelector('.demo-chip-role')?.innerText || '').trim()),
      chipUsers: chips.map((c) => (c.querySelector('.demo-chip-user')?.innerText || '').trim()),
      sw: document.documentElement.scrollWidth, iw: window.innerWidth
    }
  })()`)
  check('.login-page 纯色 #f4f5f7 且无任何渐变（backgroundImage=none）',
    login1366.pageBgImage === 'none' && login1366.pageBg === 'rgb(244, 245, 247)',
    `bgImage=${login1366.pageBgImage} bg=${login1366.pageBg}`)
  check('.login-brand 深炭灰 #1f2329 纯色且无渐变/光晕（backgroundImage=none）',
    login1366.brandBgImage === 'none' && login1366.brandBg === 'rgb(31, 35, 41)',
    `bgImage=${login1366.brandBgImage} bg=${login1366.brandBg}`)
  check('登录面板为平面白底细边框（4px 圆角、无大阴影）',
    login1366.panelRadius === '4px' && login1366.panelShadow === 'none',
    `radius=${login1366.panelRadius} shadow=${login1366.panelShadow}`)
  const chipIdsOk = ['demo-chip-admin', 'demo-chip-manager01', 'demo-chip-cashier01', 'demo-chip-manager02'].every((id) => login1366.chipIds.includes(id))
  check('4 张演示账号卡及 .demo-chip-role/.demo-chip-user 子元素齐全',
    login1366.chipIds.length === 4 && chipIdsOk && login1366.chipRoles.every((t) => t.length > 0) && login1366.chipUsers.every((t) => t.length > 0),
    `ids=[${login1366.chipIds.join(',')}] roles=[${login1366.chipRoles.join(',')}]`)
  check('登录页 1366×768 无横向滚动', login1366.sw <= login1366.iw, `scrollWidth=${login1366.sw} innerWidth=${login1366.iw}`)
  check('登录页控制台无 error/exception', errorsSince(markLogin).length === 0, errorsSince(markLogin).length ? errorsSince(markLogin).slice(0, 3).join(' | ') : '0 条')
  await shot('login-1366.png')
  check('截图 login-1366.png（去模板化登录页）', true, '1366×768')

  await cdp.eval(`document.querySelector('[data-testid="demo-chip-manager02"]').click()`)
  await waitExpr(`document.querySelectorAll('.login-form input')[0]?.value === 'manager02'`, 6000, '点击演示卡填入 manager02')
  const filled = await cdp.eval(`(() => {
    const inputs = document.querySelectorAll('.login-form input')
    return { u: inputs[0].value, p: inputs[1].value, path: location.pathname }
  })()`)
  check('点击 demo-chip-manager02 一键填入账号与非空密码（不点登录）',
    filled.u === 'manager02' && filled.p.length > 0 && filled.path.includes('/login'),
    `username=${filled.u} passwordLen=${filled.p.length} path=${filled.path}`)

  await setViewport(375, 812, true)
  await cdp.send('Page.reload')
  await waitExpr(`document.querySelectorAll('.login-form input').length === 2 && !!document.querySelector('.login-btn')`, 15000, '375 登录页重载')
  await sleep(400)
  const login375 = await cdp.eval(`(() => {
    const rect = (el) => { const r = el.getBoundingClientRect(); return { top: Math.round(r.top), bottom: Math.round(r.bottom), left: Math.round(r.left), right: Math.round(r.right), w: Math.round(r.width), h: Math.round(r.height) } }
    const hit = (el) => { const r = el.getBoundingClientRect(); const x = r.left + r.width / 2, y = r.top + r.height / 2; const top = document.elementFromPoint(x, y); return !!top && (top === el || el.contains(top) || top.contains(el)) }
    const inputs = Array.from(document.querySelectorAll('.login-form input'))
    const btn = document.querySelector('.login-btn')
    const brandPoints = document.querySelector('.brand-points')
    return {
      sw: document.documentElement.scrollWidth, iw: window.innerWidth, ih: window.innerHeight,
      inputs: inputs.map(rect), inputsHit: inputs.map(hit), btn: rect(btn), btnHit: hit(btn),
      brandPointsDisplay: brandPoints ? getComputedStyle(brandPoints).display : null,
      demoChips: document.querySelectorAll('[data-testid^="demo-chip-"]').length
    }
  })()`)
  const inView = (r, vw, vh) => r.left >= 0 && r.right <= vw && r.top >= 0 && r.bottom <= vh && r.w > 0 && r.h > 0
  check('登录页 375×812 无横向滚动（上下堆叠、卖点列表收起）',
    login375.sw <= login375.iw && login375.brandPointsDisplay === 'none' && login375.demoChips === 4,
    `scrollWidth=${login375.sw} innerWidth=${login375.iw} brandPoints=${login375.brandPointsDisplay}`)
  check('登录页 375×812 账号/密码输入框与登录按钮均在可视区内且可直接点击',
    login375.inputs.length === 2
    && login375.inputs.every((r) => inView(r, login375.iw, login375.ih)) && login375.inputsHit.every(Boolean)
    && inView(login375.btn, login375.iw, login375.ih) && login375.btnHit,
    `inputs=${JSON.stringify(login375.inputs)} hit=${JSON.stringify(login375.inputsHit)} btn=${JSON.stringify(login375.btn)} btnHit=${login375.btnHit} vh=${login375.ih}`)

  // ================================================================ A2/B. 壳层 + 订单管理
  log('\n--- A2/B. 壳层与订单管理（侧栏选中态 / 平面表格 / 补打小票入口） ---')
  await setViewport(1366, 768, false)
  await uiLogin(CREDS.manager1[0], CREDS.manager1[1])
  const markOrders = cdp.logs.length
  await navigate(`${ADMIN_URL}/admin/orders`)
  await waitExpr(`(() => {
    const rows = Array.from(document.querySelectorAll('[data-testid="order-table"] .el-table__body tbody tr'))
    return rows.some((tr) => tr.innerText.includes(${JSON.stringify(orderB.orderNo)})) && rows.some((tr) => tr.innerText.includes(${JSON.stringify(orderA.orderNo)}))
  })()`, 20000, '订单管理列表出现本次测试订单（已结账 + 未结账）')
  await sleep(500)

  const ordersInfo = await cdp.eval(`(() => {
    const rows = Array.from(document.querySelectorAll('[data-testid="order-table"] .el-table__body tbody tr'))
    const find = (no) => rows.find((tr) => tr.innerText.includes(no))
    const rB = find(${JSON.stringify(orderB.orderNo)})
    const rA = find(${JSON.stringify(orderA.orderNo)})
    const active = document.querySelector('.shell-menu .el-menu-item.is-active')
    const as = active ? getComputedStyle(active) : null
    const table = document.querySelector('[data-testid="order-table"]')
    const ts = table ? getComputedStyle(table) : null
    const aside = document.querySelector('.shell-aside')
    const header = document.querySelector('.shell-header')
    return {
      menuText: active ? active.innerText.trim() : '',
      activeBg: as?.backgroundColor, activeShadow: as?.boxShadow, activeColor: as?.color,
      asideWidth: aside ? getComputedStyle(aside).width : null,
      headerHeight: header ? Math.round(header.getBoundingClientRect().height) : 0,
      tableShadow: ts?.boxShadow, tableRadius: ts?.borderRadius,
      tableBorder: ts ? ts.borderTopWidth + ' ' + ts.borderTopStyle : null,
      settledRowHasReprint: !!rB && !!rB.querySelector('[data-testid="reprint-receipt-${orderB.orderId}"]'),
      unsettledRowFound: !!rA,
      unsettledRowHasReprint: !!rA && !!rA.querySelector('[data-testid^="reprint-receipt-"]'),
      reprintLabels: Array.from(document.querySelectorAll('[data-testid="reprint-receipt-btn"]')).map((el) => el.innerText.trim()),
      rowCount: rows.length,
      sw: document.documentElement.scrollWidth, iw: window.innerWidth,
      appErrors: window.__appErrors ? window.__appErrors().length : -1
    }
  })()`)
  check('侧栏 .el-menu-item.is-active 不再是整片实橙，且左侧 3px 橙竖条（inset box-shadow）',
    !!ordersInfo.activeBg && ordersInfo.activeBg !== 'rgb(232, 89, 12)'
    && String(ordersInfo.activeShadow).includes('3px') && String(ordersInfo.activeShadow).includes('rgb(232, 89, 12)') && String(ordersInfo.activeShadow).includes('inset'),
    `menu=${ordersInfo.menuText} bg=${ordersInfo.activeBg} shadow=${ordersInfo.activeShadow}`)
  check('壳层尺寸：侧栏 208px、顶栏 48px',
    ordersInfo.asideWidth === '208px' && ordersInfo.headerHeight === 48,
    `aside=${ordersInfo.asideWidth} header=${ordersInfo.headerHeight}px`)
  check('.el-table 平面化：box-shadow none、4px 圆角、1px 细边框',
    ordersInfo.tableShadow === 'none' && ordersInfo.tableRadius === '4px' && ordersInfo.tableBorder === '1px solid',
    `shadow=${ordersInfo.tableShadow} radius=${ordersInfo.tableRadius} border=${ordersInfo.tableBorder}`)
  check('已结账订单行显示「补打小票」，未结账订单行不显示（I-25 入口与 canReprintReceipt 逻辑不动）',
    ordersInfo.settledRowHasReprint && ordersInfo.unsettledRowFound && !ordersInfo.unsettledRowHasReprint,
    `settledHasReprint=${ordersInfo.settledRowHasReprint} unsettledFound=${ordersInfo.unsettledRowFound} unsettledHasReprint=${ordersInfo.unsettledRowHasReprint} labels=[${ordersInfo.reprintLabels.join(',')}]`)
  check('订单管理 1366×768 无横向滚动', ordersInfo.sw <= ordersInfo.iw, `scrollWidth=${ordersInfo.sw} innerWidth=${ordersInfo.iw}`)
  check('订单管理页 window.__appErrors() 为空', ordersInfo.appErrors === 0, `appErrors=${ordersInfo.appErrors}`)
  check('订单管理页控制台无 error/exception', errorsSince(markOrders).length === 0, errorsSince(markOrders).length ? errorsSince(markOrders).slice(0, 3).join(' | ') : '0 条')
  await shot('admin-orders.png')
  check('截图 admin-orders.png（店长视角：侧栏 + 平面表格 + 补打小票按钮）', true, '1366×768')

  // ================================================================ B. 会员管理
  log('\n--- B. 会员管理（平面表格 + 临时会员） ---')
  const markMembers = cdp.logs.length
  await navigate(`${ADMIN_URL}/admin/members`)
  await waitExpr(`Array.from(document.querySelectorAll('[data-testid="member-table"] .el-table__body tbody tr')).some((tr) => tr.innerText.includes(${JSON.stringify(MEMBER_PHONE)}))`, 20000, '会员管理列表出现临时会员')
  await sleep(400)
  const membersInfo = await cdp.eval(`(() => {
    const rows = Array.from(document.querySelectorAll('[data-testid="member-table"] .el-table__body tbody tr'))
    const row = rows.find((tr) => tr.innerText.includes(${JSON.stringify(MEMBER_PHONE)}))
    const table = document.querySelector('[data-testid="member-table"] .el-table')
    const ts = table ? getComputedStyle(table) : null
    return {
      rowText: row ? row.innerText.replace(/\\s+/g, ' ').trim().slice(0, 120) : '',
      tableShadow: ts?.boxShadow, tableRadius: ts?.borderRadius,
      sw: document.documentElement.scrollWidth, iw: window.innerWidth,
      appErrors: window.__appErrors ? window.__appErrors().length : -1
    }
  })()`)
  check('会员管理列表显示临时会员且表格平面（box-shadow none / 4px）',
    membersInfo.rowText.includes(MEMBER_PHONE) && membersInfo.tableShadow === 'none' && membersInfo.tableRadius === '4px',
    `row=${membersInfo.rowText} shadow=${membersInfo.tableShadow} radius=${membersInfo.tableRadius}`)
  check('会员管理 1366×768 无横向滚动', membersInfo.sw <= membersInfo.iw, `scrollWidth=${membersInfo.sw} innerWidth=${membersInfo.iw}`)
  check('会员管理页 window.__appErrors() 为空且控制台无 error', membersInfo.appErrors === 0 && errorsSince(markMembers).length === 0, `appErrors=${membersInfo.appErrors} consoleErrors=${errorsSince(markMembers).length}`)
  await shot('members-admin.png')
  check('截图 members-admin.png（平面会员管理页）', true, '1366×768')

  // ================================================================ A3/B. 统计报表
  log('\n--- A3/B. 报表页（KPI 平面卡片 / forecast-algo 单行 / 指标按钮切换） ---')
  const markReport = cdp.logs.length
  await navigate(`${ADMIN_URL}/admin/reports`)
  await waitExpr(`!!document.querySelector('[data-testid="report-page"]') && !!document.querySelector('[data-testid="report-kpi-net"]')`, 20000, '报表页加载')
  await waitExpr(`(document.querySelector('[data-testid="forecast-algo"]')?.textContent || '').includes('最小二乘线性回归')`, 20000, '预测卡加载（forecast-algo）')
  await sleep(400)

  const reportInfo = await cdp.eval(`(() => {
    const algo = document.querySelector('[data-testid="forecast-algo"]')
    const ar = algo ? algo.getBoundingClientRect() : null
    const as = algo ? getComputedStyle(algo) : null
    const kpi = document.querySelector('[data-testid="report-kpi-net"]')
    const ks = kpi ? getComputedStyle(kpi) : null
    const kv = kpi ? kpi.querySelector('.kpi-value') : null
    const kvs = kv ? getComputedStyle(kv) : null
    const card = document.querySelector('.el-card')
    const cs = card ? getComputedStyle(card) : null
    const sortInner = document.querySelector('[data-testid="report-sort"] .el-radio-button__inner')
    const ss = sortInner ? getComputedStyle(sortInner) : null
    const metricNet = document.querySelector('[data-testid="forecast-metric-net"]')
    const metricOrders = document.querySelector('[data-testid="forecast-metric-orders"]')
    const metricInner = document.querySelector('[data-testid="forecast-metric"] .el-radio-button__inner')
    const mis = metricInner ? getComputedStyle(metricInner) : null
    return {
      algoText: algo ? algo.textContent.trim() : '',
      algoHeight: ar ? Math.round(ar.height) : 0, algoWidth: ar ? Math.round(ar.width) : 0,
      algoVisible: !!as && as.visibility !== 'hidden' && as.display !== 'none' && !!ar && ar.width > 0 && ar.height > 0,
      duplicateAlgoText: document.body.innerText.includes('最小二乘线性回归 — 最小二乘线性回归'),
      kpiRadius: ks?.borderRadius, kpiShadow: ks?.boxShadow,
      kpiValueFont: kvs?.fontSize, kpiValueWeight: kvs?.fontWeight, kpiValueNumerals: kvs?.fontVariantNumeric,
      cardRadius: cs?.borderRadius, cardShadow: cs?.boxShadow,
      sortRadioBorder: ss ? ss.borderTopWidth + ' ' + ss.borderTopStyle : null,
      metricRadioBorder: mis ? mis.borderTopWidth + ' ' + mis.borderTopStyle : null,
      netActive: !!metricNet && metricNet.classList.contains('is-active'),
      ordersActive: !!metricOrders && metricOrders.classList.contains('is-active'),
      sw: document.documentElement.scrollWidth, iw: window.innerWidth,
      appErrors: window.__appErrors ? window.__appErrors().length : -1
    }
  })()`)
  check('forecast-algo 可见、含「最小二乘线性回归」且收敛为单行（高度 ≤40px）',
    reportInfo.algoVisible && reportInfo.algoText.includes('最小二乘线性回归') && reportInfo.algoHeight > 0 && reportInfo.algoHeight <= 40,
    `text="${reportInfo.algoText}" height=${reportInfo.algoHeight} width=${reportInfo.algoWidth}`)
  check('页面不再出现重复文案「最小二乘线性回归 — 最小二乘线性回归」', reportInfo.duplicateAlgoText === false, `duplicate=${reportInfo.duplicateAlgoText}`)
  check('KPI 卡平面化：4px 圆角、无阴影、数值 24px 加粗 tabular-nums',
    reportInfo.kpiRadius === '4px' && reportInfo.kpiShadow === 'none'
    && Number(reportInfo.kpiValueWeight) >= 600 && String(reportInfo.kpiValueNumerals).includes('tabular-nums') && parseFloat(reportInfo.kpiValueFont) >= 22,
    `radius=${reportInfo.kpiRadius} shadow=${reportInfo.kpiShadow} font=${reportInfo.kpiValueFont} weight=${reportInfo.kpiValueWeight} numerals=${reportInfo.kpiValueNumerals}`)
  check('普通 .el-card 平面化：4px 圆角、box-shadow none',
    reportInfo.cardRadius === '4px' && reportInfo.cardShadow === 'none',
    `radius=${reportInfo.cardRadius} shadow=${reportInfo.cardShadow}`)
  check('el-radio-button 根因修复生效（排序与预测指标按钮均有 1px 实线边框，非原生小圆圈）',
    reportInfo.sortRadioBorder === '1px solid' && reportInfo.metricRadioBorder === '1px solid',
    `sort=${reportInfo.sortRadioBorder} metric=${reportInfo.metricRadioBorder}`)
  check('默认选中「净营业额」（forecast-metric-net 带 is-active）', reportInfo.netActive && !reportInfo.ordersActive, `netActive=${reportInfo.netActive} ordersActive=${reportInfo.ordersActive}`)

  await cdp.eval(`document.querySelector('[data-testid="forecast-metric-orders"]').click()`)
  await waitExpr(`document.querySelector('[data-testid="forecast-metric-orders"]').classList.contains('is-active') && !document.querySelector('[data-testid="forecast-metric-net"]').classList.contains('is-active')`, 8000, '预测指标切换到订单量（选中态切换）')
  const switched = await cdp.eval(`(() => {
    const svg = document.querySelector('[data-testid="forecast-svg"]')
    return {
      ordersActive: document.querySelector('[data-testid="forecast-metric-orders"]').classList.contains('is-active'),
      netActive: document.querySelector('[data-testid="forecast-metric-net"]').classList.contains('is-active'),
      hasSvg: !!svg,
      metric: svg ? svg.getAttribute('data-metric') : null,
      empty: !!document.querySelector('[data-testid="forecast-empty"]'),
      accuracy: (document.querySelector('[data-testid="forecast-accuracy"]')?.textContent || '').trim()
    }
  })()`)
  // 约束：不得为让曲线好看而重置 dev 库——样本不足时如实呈现空态，有曲线时断言 data-metric 已切换
  check('点击 forecast-metric-orders 切换选中态；有曲线时 data-metric=orderCount，样本不足时如实空态',
    switched.ordersActive === true && switched.netActive === false && (switched.hasSvg ? switched.metric === 'orderCount' : switched.empty),
    JSON.stringify(switched))
  await sleep(300)
  check('报表页 1366×768 无横向滚动', await noHorizontalScroll(), `scrollWidth=${await cdp.eval('document.documentElement.scrollWidth')} innerWidth=${await cdp.eval('window.innerWidth')}`)
  const reportAfter = await cdp.eval(`({ appErrors: window.__appErrors ? window.__appErrors().length : -1 })`)
  check('报表页 window.__appErrors() 为空', reportAfter.appErrors === 0, `appErrors=${reportAfter.appErrors}`)
  check('报表页控制台无 error/exception', errorsSince(markReport).length === 0, errorsSince(markReport).length ? errorsSince(markReport).slice(0, 3).join(' | ') : '0 条')
  await shot('report-forecast.png')
  check('截图 report-forecast.png（平面 KPI + 预测卡 + 按钮化指标切换）', true, '1366×768')

  // ================================================================ A4/B. POS 结算页
  log('\n--- A4/B. 收银结算页（会员储值选中态 / 双行主按钮 / 金额一致） ---')
  const markPos = cdp.logs.length
  await navigate(`${ADMIN_URL}/pos/settle?tableId=${tableA.id}`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-settle-detail"]')`, 20000, 'POS 结算页订单详情')
  await sleep(500)

  await cdp.eval(`(() => {
    const root = document.querySelector('[data-testid="pos-member-search"]')
    const input = root && (root.tagName === 'INPUT' ? root : root.querySelector('input'))
    if (!input) return false
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set
    setter.call(input, ${JSON.stringify(MEMBER_PHONE)})
    input.dispatchEvent(new Event('input', { bubbles: true }))
    input.dispatchEvent(new Event('change', { bubbles: true }))
    return true
  })()`)
  await cdp.eval(`document.querySelector('[data-testid="pos-member-search-btn"]').click()`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-member-pick-${member.id}"]')`, 10000, '会员搜索结果出现')
  await cdp.eval(`document.querySelector('[data-testid="pos-member-pick-${member.id}"]').click()`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-member-selected"]') && document.querySelector('[data-testid="pos-member-selected"]').innerText.includes(${JSON.stringify(MEMBER_PHONE)})`, 8000, '已选中会员')

  const pickedMethod = await cdp.eval(`(() => {
    const labels = Array.from(document.querySelectorAll('[data-testid="pos-method-group"] .el-radio-button'))
    const target = labels.find((el) => el.innerText.includes('会员储值'))
    if (!target) return false
    const input = target.querySelector('input')
    if (input) input.click()
    target.click()
    return true
  })()`)
  await waitExpr(`(document.querySelector('[data-testid="pos-settle-submit"]')?.innerText || '').includes('会员储值')`, 8000, '结算按钮显示会员储值')
  // 等 EP 按钮过渡（--el-transition-all）结束再量计算样式，避免取到中间的插值色
  await waitExpr(`(() => {
    const el = document.querySelector('[data-testid="pos-method-group"] .el-radio-button.is-active .el-radio-button__inner')
    if (!el) return false
    const cs = getComputedStyle(el)
    return cs.color === 'rgb(232, 89, 12)' && cs.backgroundColor === 'rgb(255, 247, 242)' && cs.borderTopColor === 'rgb(232, 89, 12)'
  })()`, 5000, '会员储值选中态过渡完成（主色文字 / 浅橙底 / 主色边框）')
  await sleep(350)

  const posInfo = await cdp.eval(`(() => {
    const methods = document.querySelector('[data-testid="pos-method-group"]')
    const activeLabel = methods ? methods.querySelector('.el-radio-button.is-active') : null
    const inner = activeLabel ? activeLabel.querySelector('.el-radio-button__inner') : null
    const ms = inner ? getComputedStyle(inner) : null
    const mr = inner ? inner.getBoundingClientRect() : null
    const nativeInput = activeLabel ? activeLabel.querySelector('input') : null
    const ni = nativeInput ? getComputedStyle(nativeInput) : null
    const submit = document.querySelector('[data-testid="pos-settle-submit"]')
    const pay = document.querySelector('[data-testid="pos-amount-pay"]')
    const panel = document.querySelector('.right')
    const ps = panel ? getComputedStyle(panel) : null
    const big = document.querySelector('.amount-big')
    const bs = big ? getComputedStyle(big) : null
    const round = document.querySelector('[data-testid="pos-roundoff"]')
    const disc = document.querySelector('[data-testid="pos-discount"]')
    const memberHint = document.querySelector('[data-testid="pos-member-hint"]')
    return {
      methodsDisplay: methods ? getComputedStyle(methods).display : null,
      methodsCols: methods ? getComputedStyle(methods).gridTemplateColumns : '',
      activeMethodText: activeLabel ? activeLabel.innerText.trim() : '',
      innerBorder: ms ? [ms.borderTopWidth, ms.borderRightWidth, ms.borderBottomWidth, ms.borderLeftWidth].join('/') : null,
      innerBorderStyle: ms?.borderTopStyle,
      innerHeight: mr ? Math.round(mr.height) : 0,
      innerBg: ms?.backgroundColor, innerColor: ms?.color, innerRadius: ms?.borderRadius,
      inputOpacity: ni?.opacity,
      submitText: submit ? submit.innerText : '',
      submitHeight: submit ? Math.round(submit.getBoundingClientRect().height) : 0,
      payText: pay ? pay.textContent.trim() : '',
      panelRadius: ps?.borderRadius, panelShadow: ps?.boxShadow,
      panelWidth: panel ? Math.round(panel.getBoundingClientRect().width) : 0,
      bigFontSize: bs?.fontSize, bigNumerals: bs?.fontVariantNumeric,
      roundClass: round ? round.className : '', discClass: disc ? disc.className : '',
      memberHintShown: !!memberHint,
      sw: document.documentElement.scrollWidth, iw: window.innerWidth,
      appErrors: window.__appErrors ? window.__appErrors().length : -1
    }
  })()`)
  const payDigits = posInfo.payText.replace(/[^\d.]/g, '')
  const submitMatch = posInfo.submitText.match(/收款\s*¥?\s*([\d.]+)/)
  const submitDigits = submitMatch ? submitMatch[1] : ''

  check('支付方式容器 .methods 计算样式为 grid 且三列（gap 8px 网格）',
    posInfo.methodsDisplay === 'grid' && posInfo.methodsCols.split(' ').filter(Boolean).length === 3,
    `display=${posInfo.methodsDisplay} cols="${posInfo.methodsCols}"`)
  check('选中项为「会员储值」且 .el-radio-button__inner 四边 1px 实线边框、高 ≥48px',
    pickedMethod && posInfo.activeMethodText.includes('会员储值')
    && posInfo.innerBorder === '1px/1px/1px/1px' && posInfo.innerBorderStyle === 'solid' && posInfo.innerHeight >= 48,
    `active=${posInfo.activeMethodText} border=${posInfo.innerBorder} ${posInfo.innerBorderStyle} height=${posInfo.innerHeight}px radius=${posInfo.innerRadius}`)
  check('选中态为浅橙底 + 主色文字（非实橙填充）：bg=rgb(255,247,242)、color=rgb(232,89,12)',
    posInfo.innerBg === 'rgb(255, 247, 242)' && posInfo.innerColor === 'rgb(232, 89, 12)' && posInfo.innerBg !== 'rgb(232, 89, 12)',
    `bg=${posInfo.innerBg} color=${posInfo.innerColor}`)
  check('原生 radio input 不可见（opacity=0，不再出现原生小圆圈）',
    posInfo.inputOpacity === '0', `inputOpacity=${posInfo.inputOpacity}`)
  check('主按钮双行显示：上行方式名含「会员储值」、下行「收款 ¥xx」，高 52px',
    posInfo.submitText.includes('会员储值') && posInfo.submitText.includes('收款') && submitDigits !== '' && posInfo.submitHeight === 52,
    `text="${posInfo.submitText.replace(/\s+/g, ' ')}" height=${posInfo.submitHeight}px`)
  check('主按钮金额与 pos-amount-pay 数值完全一致（同一 payable 数据源）',
    payDigits !== '' && submitDigits !== '' && Number(payDigits) === Number(submitDigits) && Number(payDigits) > 0,
    `pos-amount-pay="${posInfo.payText}" buttonDigits=${submitDigits}`)
  check('结算面板平面化：宽 400–420px、4px 圆角、box-shadow none',
    posInfo.panelWidth >= 400 && posInfo.panelWidth <= 420 && posInfo.panelRadius === '4px' && posInfo.panelShadow === 'none',
    `width=${posInfo.panelWidth}px radius=${posInfo.panelRadius} shadow=${posInfo.panelShadow}`)
  check('应收大字为视觉主体：等宽字体 + 字号 ≥28px + tabular-nums',
    parseFloat(posInfo.bigFontSize) >= 28 && String(posInfo.bigNumerals).includes('tabular-nums'),
    `fontSize=${posInfo.bigFontSize} numerals=${posInfo.bigNumerals}`)
  check('抹零仍为 el-switch、折扣仍为 el-input-number（未替换组件类型）',
    String(posInfo.roundClass).includes('el-switch') && String(posInfo.discClass).includes('el-input-number'),
    `roundoff=${posInfo.roundClass.split(' ')[0]} discount=${posInfo.discClass.split(' ')[0]}`)
  check('收银结算页 1366×768 无横向滚动', posInfo.sw <= posInfo.iw, `scrollWidth=${posInfo.sw} innerWidth=${posInfo.iw}`)
  check('收银结算页 window.__appErrors() 为空', posInfo.appErrors === 0, `appErrors=${posInfo.appErrors}`)
  check('收银结算页控制台无 error/exception', errorsSince(markPos).length === 0, errorsSince(markPos).length ? errorsSince(markPos).slice(0, 3).join(' | ') : '0 条')
  await shot('pos-settle-member.png')
  check('截图 pos-settle-member.png（选中会员 + 会员储值选中 + 双行收款按钮）', true, '1366×768')

  // ================================================================ A5/B. KDS
  log('\n--- A5/B. 后厨看板（6px 卡片 + 修复后的 filter-group 按钮组） ---')
  const markKds = cdp.logs.length
  await navigate(`${ADMIN_URL}/kds`)
  await waitExpr(`!!document.querySelector('[data-testid="filter-group"]') && document.querySelectorAll('[data-testid="filter-group"] .el-radio-button__inner').length >= 2`, 20000, 'KDS 筛选按钮组加载')
  await waitExpr(`document.querySelectorAll('.kds-card').length >= 1 && Array.from(document.querySelectorAll('.kds-card')).some((c) => c.getAttribute('data-order-no') === ${JSON.stringify(orderA.orderNo)})`, 20000, 'KDS 卡片（本次测试 READY 订单）出现')
  await sleep(500)

  const kdsInfo = await cdp.eval(`(() => {
    const group = document.querySelector('[data-testid="filter-group"]')
    const labels = Array.from(group.querySelectorAll('.el-radio-button'))
    const inner = labels[0].querySelector('.el-radio-button__inner')
    const s = inner ? getComputedStyle(inner) : null
    const r = inner ? inner.getBoundingClientRect() : null
    const input = labels[0].querySelector('input')
    const ni = input ? getComputedStyle(input) : null
    const cards = Array.from(document.querySelectorAll('.kds-card'))
    const card = cards[0] || null
    const cs = card ? getComputedStyle(card) : null
    return {
      labels: labels.map((l) => l.innerText.trim()),
      activeIndex: labels.findIndex((l) => l.classList.contains('is-active')),
      innerBorder: s ? [s.borderTopWidth, s.borderRightWidth, s.borderBottomWidth, s.borderLeftWidth].join('/') : null,
      innerBorderStyle: s?.borderTopStyle,
      innerBg: s?.backgroundColor, innerHeight: r ? Math.round(r.height) : 0,
      inputOpacity: ni?.opacity,
      cardCount: cards.length,
      cardRadius: cs?.borderRadius, cardShadow: cs?.boxShadow,
      cardBorder: cs ? cs.borderTopWidth + ' ' + cs.borderTopStyle : null,
      cardOrderNo: card ? card.getAttribute('data-order-no') : '',
      sw: document.documentElement.scrollWidth, iw: window.innerWidth,
      appErrors: window.__appErrors ? window.__appErrors().length : -1
    }
  })()`)
  check('KDS filter-group 为正常按钮组（1px 实线四边边框 + 非透明背景 + 原生 radio 不可见）',
    kdsInfo.labels.length === 4 && kdsInfo.innerBorder === '1px/1px/1px/1px' && kdsInfo.innerBorderStyle === 'solid'
    && !!kdsInfo.innerBg && kdsInfo.innerBg !== 'rgba(0, 0, 0, 0)' && kdsInfo.inputOpacity === '0' && kdsInfo.innerHeight >= 44,
    `labels=[${kdsInfo.labels.join(',')}] border=${kdsInfo.innerBorder} bg=${kdsInfo.innerBg} height=${kdsInfo.innerHeight} inputOpacity=${kdsInfo.inputOpacity}`)
  check('KDS 卡片 6px 圆角、1px 细边框、无重阴影（大字号高对比保留）',
    kdsInfo.cardCount >= 1 && kdsInfo.cardRadius === '6px' && kdsInfo.cardShadow === 'none' && kdsInfo.cardBorder === '1px solid',
    `cards=${kdsInfo.cardCount} orderNo=${kdsInfo.cardOrderNo} radius=${kdsInfo.cardRadius} shadow=${kdsInfo.cardShadow} border=${kdsInfo.cardBorder}`)
  await shot('kds-filter.png')
  check('截图 kds-filter.png（6px 边框卡片 + filter-group 按钮组同框）', true, '1366×768')

  const initialActive = kdsInfo.activeIndex
  await cdp.eval(`(() => {
    const labels = Array.from(document.querySelectorAll('[data-testid="filter-group"] .el-radio-button'))
    const target = labels[3]
    const input = target.querySelector('input')
    if (input) input.click()
    target.click()
  })()`)
  await waitExpr(`(() => {
    const labels = Array.from(document.querySelectorAll('[data-testid="filter-group"] .el-radio-button'))
    return labels[3].classList.contains('is-active') && !labels[0].classList.contains('is-active')
  })()`, 8000, 'KDS 筛选切换到「已出餐」')
  const afterSwitch = await cdp.eval(`(() => {
    const labels = Array.from(document.querySelectorAll('[data-testid="filter-group"] .el-radio-button'))
    return { activeIndex: labels.findIndex((l) => l.classList.contains('is-active')), activeText: (labels.find((l) => l.classList.contains('is-active'))?.innerText || '').trim() }
  })()`)
  check('点击另一个筛选项能正常切换 active 态（全部 → 已出餐）',
    initialActive === 0 && afterSwitch.activeIndex === 3 && afterSwitch.activeText === '已出餐',
    `before=${initialActive} after=${afterSwitch.activeIndex} text=${afterSwitch.activeText}`)
  check('KDS 页 1366×768 无横向滚动', await noHorizontalScroll(), `scrollWidth=${await cdp.eval('document.documentElement.scrollWidth')} innerWidth=${await cdp.eval('window.innerWidth')}`)
  const kdsAfter = await cdp.eval(`({ appErrors: window.__appErrors ? window.__appErrors().length : -1 })`)
  check('KDS 页 window.__appErrors() 为空', kdsAfter.appErrors === 0, `appErrors=${kdsAfter.appErrors}`)
  check('KDS 页控制台无 error/exception', errorsSince(markKds).length === 0, errorsSince(markKds).length ? errorsSince(markKds).slice(0, 3).join(' | ') : '0 条')

  // ================================================================ C. 顾客 H5
  log('\n--- C. 顾客 H5（390×844：首页无渐变 / 主色收敛 / 菜单页截图） ---')
  await setViewport(390, 844, true)
  await navigate('about:blank')
  await navigate(`${H5_URL}/#/pages/index/index`)
  await waitExpr(`!!document.querySelector('.page') && !!document.querySelector('.primary')`, 25000, 'H5 首页加载')
  await sleep(500)

  const h5Index = await cdp.eval(`(() => {
    const page = document.querySelector('.page')
    const ps = page ? getComputedStyle(page) : null
    const primary = document.querySelector('.primary')
    const bs = primary ? getComputedStyle(primary) : null
    const br = primary ? primary.getBoundingClientRect() : null
    const radiusPx = bs ? parseFloat(bs.borderTopLeftRadius) : 0
    return {
      pageBgImage: ps?.backgroundImage, pageBg: ps?.backgroundColor,
      primaryBg: bs?.backgroundColor, primaryRadius: bs?.borderRadius, radiusPx,
      primaryWidth: br ? Math.round(br.width) : 0,
      title: document.querySelector('.title') ? document.querySelector('.title').innerText.trim() : '',
      sw: document.documentElement.scrollWidth, iw: window.innerWidth
    }
  })()`)
  check('H5 首页顶区无 linear-gradient（纯色 #f7f7f7）',
    h5Index.pageBgImage === 'none' && h5Index.pageBg === 'rgb(247, 247, 247)',
    `bgImage=${h5Index.pageBgImage} bg=${h5Index.pageBg}`)
  check('H5 首页主按钮主色收敛到 #ff6b35（rgb(255,107,53)）且圆角非胶囊（≤14px）',
    h5Index.primaryBg === 'rgb(255, 107, 53)' && h5Index.radiusPx > 0 && h5Index.radiusPx <= 14,
    `bg=${h5Index.primaryBg} radius=${h5Index.primaryRadius} (${h5Index.radiusPx}px)`)
  check('H5 首页 390×844 无横向滚动', h5Index.sw <= h5Index.iw, `scrollWidth=${h5Index.sw} innerWidth=${h5Index.iw}`)
  await shot('h5-index.png')
  check('截图 h5-index.png（顾客 H5 首页 390×844）', true, h5Index.title)

  // 用本次动态空闲桌的实时签名二维码进入菜单页（只浏览，不提交订单）
  await navigate('about:blank')
  await navigate(`${H5_URL}/#/pages/index/index?storeId=${guestA.storeId}&tableId=${guestA.tableId}&sig=${encodeURIComponent(guestA.sig)}`)
  await waitExpr(`location.hash.includes('/pages/menu/menu') && document.querySelectorAll('.card').length > 0`, 30000, 'H5 菜单页加载（菜品卡片出现）')
  await sleep(600)

  // 只加购 1 件（仅前端本地购物车 localStorage，不提交订单）以展示购物车条与「去结算」主按钮
  const addClicked = await cdp.eval(`(() => {
    const card = Array.from(document.querySelectorAll('.card')).find((c) => c.querySelector('.add'))
    if (!card) return false
    card.querySelector('.add').click()
    return true
  })()`)
  await waitExpr(`!!document.querySelector('.sheet .confirm')`, 15000, '规格弹窗出现（加购前置）')
  await sleep(300)
  await cdp.eval(`document.querySelector('.sheet .confirm').click()`)
  await waitExpr(`!!document.querySelector('.bar .checkout')`, 10000, '购物车条与「去结算」按钮出现')
  // 等「已加入购物车」toast 消失后再截菜单页
  await sleep(1800)

  const h5Menu = await cdp.eval(`(() => {
    const card = document.querySelector('.card')
    const price = document.querySelector('.card .price') || document.querySelector('.price')
    const ps = price ? getComputedStyle(price) : null
    const checkout = document.querySelector('.checkout')
    const cs = checkout ? getComputedStyle(checkout) : null
    const bar = document.querySelector('.bar')
    const bs = bar ? getComputedStyle(bar) : null
    const radiusPx = cs ? parseFloat(cs.borderTopLeftRadius) : 0
    return {
      cardCount: document.querySelectorAll('.card').length,
      priceColor: ps?.color,
      checkoutBg: cs?.backgroundColor, checkoutRadius: cs?.borderRadius, radiusPx,
      barRadius: bs?.borderRadius, barShadow: bs ? bs.boxShadow : null,
      tableText: document.querySelector('.table') ? document.querySelector('.table').innerText.trim() : '',
      sw: document.documentElement.scrollWidth, iw: window.innerWidth
    }
  })()`)
  check('H5 菜单页价格主色统一为 #ff6b35（rgb(255,107,53)），#ff4d2d 已清零',
    h5Menu.cardCount > 0 && h5Menu.priceColor === 'rgb(255, 107, 53)',
    `cards=${h5Menu.cardCount} price=${h5Menu.priceColor} table=${h5Menu.tableText}`)
  check('H5 菜单页加购后购物车条与「去结算」主按钮出现，主色 #ff6b35、圆角收敛（≤14px）、条重阴影已收敛',
    h5Menu.checkoutBg === 'rgb(255, 107, 53)' && h5Menu.radiusPx > 0 && h5Menu.radiusPx <= 14
    && !!h5Menu.barRadius && parseFloat(h5Menu.barRadius) <= 14 && String(h5Menu.barShadow) !== 'none',
    `checkout=${h5Menu.checkoutBg} radius=${h5Menu.checkoutRadius} barRadius=${h5Menu.barRadius} barShadow=${h5Menu.barShadow}`)
  check('H5 菜单页 390×844 无横向滚动', h5Menu.sw <= h5Menu.iw, `scrollWidth=${h5Menu.sw} innerWidth=${h5Menu.iw}`)
  await shot('h5-menu.png')
  check('截图 h5-menu.png（顾客 H5 菜单页 390×844，加购 1 件未提交订单）', true, '购物车仅本地 localStorage')
}

// ------------------------------------------------------------------ 清理与残留核对

async function cleanupAndVerify(state) {
  log('\n--- D. 清理与残留核对 ---')
  try {
    for (const orderId of state.orderIds) {
      mysql(`DELETE FROM refund_item WHERE refund_id IN (SELECT id FROM refund_record WHERE order_id=${orderId});`)
      mysql(`DELETE FROM refund_record WHERE order_id=${orderId};`)
      mysql(`DELETE FROM order_review WHERE order_id=${orderId};`)
      mysql(`DELETE FROM payment_record WHERE order_id=${orderId};`)
      mysql(`DELETE FROM order_item WHERE order_id=${orderId};`)
      mysql(`DELETE FROM biz_order WHERE id=${orderId};`)
    }
    if (state.memberIds.length) {
      const ids = state.memberIds.join(',')
      mysql(`DELETE FROM member_transaction WHERE member_id IN (${ids});`)
      mysql(`DELETE FROM member WHERE id IN (${ids});`)
    }
    if (state.shiftId) mysql(`DELETE FROM shift_record WHERE id=${state.shiftId};`)
    if (state.snapshotBefore) mysql(`DELETE FROM operation_log WHERE id > ${state.snapshotBefore.maxLogId};`)
    for (const t of state.tableRestores) mysql(`UPDATE dining_table SET status=${t.statusBefore} WHERE id=${t.id};`)
    for (const s of state.skuRestores) mysql(`UPDATE dish_sku SET stock=${s.stockBefore} WHERE id=${s.skuId};`)
    for (const key of state.redisKeys) redis('DEL', key)
    for (const uid of state.userIds) mysql(`DELETE FROM sys_user WHERE id=${uid};`)
  } catch (error) {
    check('清理执行无异常', false, String(error.message || error).slice(0, 300))
  }

  if (!state.snapshotBefore) return
  const snapAfter = readSnapshot()
  logSnapshot('清理后快照', snapAfter)
  check('清理后演示数据行数快照与测试前一致（16 张表）', snapAfter.text === state.snapshotBefore.text, `${state.snapshotBefore.text} -> ${snapAfter.text}`)
  check('清理后既有桌台状态快照与测试前一致', snapAfter.tableStatuses === state.snapshotBefore.tableStatuses, `before=${state.snapshotBefore.tableStatuses} after=${snapAfter.tableStatuses}`)

  const orderIds = state.orderIds.length ? state.orderIds.join(',') : '0'
  const memberIds = state.memberIds.length ? state.memberIds.join(',') : '0'
  const residual = mysql(`SELECT CONCAT(
    (SELECT COUNT(*) FROM biz_order WHERE id IN (${orderIds})), '/',
    (SELECT COUNT(*) FROM order_item WHERE order_id IN (${orderIds})), '/',
    (SELECT COUNT(*) FROM payment_record WHERE order_id IN (${orderIds})), '/',
    (SELECT COUNT(*) FROM refund_record WHERE order_id IN (${orderIds})), '/',
    (SELECT COUNT(*) FROM member WHERE id IN (${memberIds})), '/',
    (SELECT COUNT(*) FROM member_transaction WHERE member_id IN (${memberIds})), '/',
    (SELECT COUNT(*) FROM shift_record WHERE id = ${state.shiftId}), '/',
    (SELECT COUNT(*) FROM operation_log WHERE id > ${state.snapshotBefore.maxLogId}));`)
  check('清理后临时会员/流水/订单/明细/支付/退款/交班/日志残留均为 0', residual === '0/0/0/0/0/0/0/0', `order/item/payment/refund/member/member_tx/shift/log = ${residual}`)

  const tempUsers = state.userIds.length ? mysql(`SELECT COUNT(*) FROM sys_user WHERE id IN (${state.userIds.join(',')});`) : '0'
  check('清理后临时收银员账号残留为 0', tempUsers === '0', `temp_users=${tempUsers}`)

  if (state.skuRestores.length) {
    const s = state.skuRestores[0]
    const stock = Number(mysql(`SELECT stock FROM dish_sku WHERE id=${s.skuId};`))
    const redisVal = state.redisKeys.length ? redis('GET', state.redisKeys[0]) : ''
    check('清理后规格库存恢复原值，Redis stock 键已删除', stock === s.stockBefore && (redisVal === '' || Number(redisVal) === s.stockBefore), `skuId=${s.skuId} stock=${stock} (原 ${s.stockBefore}) redis=${redisVal || '(absent)'}`)
  }
  const locks = redis('--scan', '--pattern', 'catering:lock:table:*')
  check('桌台锁 catering:lock:table:* 无残留', locks === '', locks === '' ? 'scan 结果为空' : locks.replace(/\r?\n/g, ','))
  const orderNoKey = state.orderNoKey || ''
  const orderNoKeyExists = orderNoKey ? redis('EXISTS', orderNoKey) : ''
  check('当日共享序号键保留未删除', orderNoKeyExists === '1', `key=${orderNoKey} exists=${orderNoKeyExists} value=${redis('GET', orderNoKey)} (测试前=${state.orderNoKeyBefore || '(absent)'})`)
}

main().catch((error) => {
  check('脚本执行无异常（顶层）', false, String(error?.stack || error).slice(0, 800))
  log(`\n=============== 汇总：${pass} 通过 / ${fail} 失败（断言 ${checks.length} 条）===============`)
  if (fail > 0) log('失败项: ' + failures.join(' | '))
  writeFile(EVIDENCE_FILE, logLines.join('\n') + '\n', 'utf8').catch(() => {})
  process.exitCode = 1
})
