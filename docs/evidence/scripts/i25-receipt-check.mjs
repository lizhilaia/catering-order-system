#!/usr/bin/env node
/**
 * I-25 储值小票补全 / 历史小票补打 / 交班对账打印版式实测（dev 环境，localhost；零新增依赖）
 *
 * 覆盖：
 *   A. 接口：临时会员开卡充值 → 动态空闲桌（用桌台列表返回的实时签名二维码换访客令牌）→
 *      顾客扫码下单 → KDS 接单/出餐 → 临时收银员开班 → 会员储值结算（method=5）→
 *      GET receipt 断言 method=5 / memberPhoneMasked 11 位掩码 / memberBalanceAfter=消费流水 balance_after；
 *      现金结算第二单 → 两字段为 null；带 storeId 4001、总部 403、他店 403、未结账 4004。
 *   B. 订单管理补打（1366×768 页面实测）：
 *      店长在 /admin/orders 点「补打小票」→ 路由 /pos/receipt/{id}（无 auto=1）→
 *      储值小票显示会员卡号与消费后余额、不自动打印（notice 为空）→ 打印/重打后页脚次数与服务端 printCount 一致；
 *      非 3 状态订单行无补打按钮（优先只读复用 dev 已有非 3 订单，无则自建并自清）；
 *      现金单小票无会员两行 DOM；收银员侧栏含「订单管理」「收银台」，可用补打入口（不点打印）。
 *   C. 打印版式硬验收（CDP 实测）：
 *      先访问储值小票页加载 PosReceipt 样式 chunk，再 SPA 路由进入 /pos/shift 并交班；
 *      离开小票页后文档无 58mm @page 残留、body.shift-printing 与 A4 @page 存在；
 *      Emulation.setEmulatedMedia({media:'print'}) 下 .shell-aside/.shell-header display=none、报表可见、
 *      「一致」核对字样黑白可读，截 shift-print-preview.png；
 *      Page.printToPDF({printBackground:true, preferCSSPageSize:true}) 导出 shift-report.pdf / receipt-58mm.pdf，
 *      解析 MediaBox 断言页宽：交班 ≈595.28pt（±10）且 >400pt，小票 ≈164.41pt（±5）。
 *   D. 自清理：临时会员/流水/订单/明细/支付/退款/交班/临时收银员/操作日志/桌台状态/库存/Redis 键；
 *      16 张表行数快照与桌台状态快照前后一致、残留 0；当日共享单号键保留。
 *
 * 用法（demo1 根目录；后端 8080、管理端 5173、MySQL、Redis 已启动；MYSQL_PWD/DB_PASSWORD 由环境注入）：
 *   node docs/evidence/scripts/i25-receipt-check.mjs
 */
import { execFileSync, spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const EVIDENCE_DIR = path.resolve(SCRIPT_DIR, '..')
const SHOTS_DIR = path.join(EVIDENCE_DIR, 'shots-i25')
const EVIDENCE_FILE = path.join(EVIDENCE_DIR, 'i25-receipt.txt')
const API = String(process.env.API_BASE || 'http://localhost:8080').replace(/\/+$/, '')
const ADMIN_URL = String(process.env.ADMIN_BASE_URL || 'http://localhost:5173').replace(/\/+$/, '')
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const DB_PASSWORD = process.env.DB_PASSWORD || process.env.MYSQL_PWD || ''
const REDIS_CLI = process.env.REDIS_CLI_BIN || 'D:/Redis/redis-cli.exe'
const REDIS_PORT = String(process.env.REDIS_PORT || 6379)
const REDIS_DB = String(process.env.REDIS_DB_NUM || 0)
const EDGE = ['C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Microsoft/Edge/Application/msedge.exe'].find((p) => existsSync(p))
const CDP_PORT = Number(process.env.CDP_PORT || 9541)
const SUFFIX = Date.now().toString(36).slice(-6)
const FOCUS_TABLE_NOS = new Set(['A01', 'A02'])
const A4_WIDTH_PT = 595.28
const MM58_WIDTH_PT = 164.41

const CREDS = {
  admin: [process.env.ADMIN_USERNAME || 'admin', process.env.ADMIN_PASSWORD || 'Admin@123'],
  manager1: [process.env.MANAGER_USERNAME || 'manager01', process.env.MANAGER_PASSWORD || 'Store@123'],
  manager2: [process.env.MANAGER2_USERNAME || 'manager02', process.env.MANAGER2_PASSWORD || 'Store@123'],
  cashier1: [process.env.CASHIER_USERNAME || 'cashier01', process.env.CASHIER_PASSWORD || 'Cashier@123']
}

const PHONE_SEED = String(Date.now() % 100000000).padStart(8, '0')
const MEMBER_PHONE = `199${PHONE_SEED}`
const MEMBER_NAME = 'I25储值会员'
const RECHARGE_AMOUNT = 100.00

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
const fixed2 = (value) => Number(value).toFixed(2)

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

async function startEdge() {
  edgeDir = await mkdtemp(path.join(os.tmpdir(), 'i25-edge-'))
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

async function savePdf(name) {
  const out = await cdp.send('Page.printToPDF', { printBackground: true, preferCSSPageSize: true })
  const buffer = Buffer.from(out.data, 'base64')
  await writeFile(path.join(SHOTS_DIR, name), buffer)
  shotFiles.push(name)
  return buffer
}

/** 解析 Chromium PDF 中明文 /MediaBox；返回 [x1,y1,x2,y2] 列表。 */
function mediaBoxes(buffer) {
  const text = buffer.toString('latin1')
  const boxes = []
  const re = /\/MediaBox\s*\[\s*([\d.+-]+)\s+([\d.+-]+)\s+([\d.+-]+)\s+([\d.+-]+)\s*\]/g
  let m
  while ((m = re.exec(text))) boxes.push([Number(m[1]), Number(m[2]), Number(m[3]), Number(m[4])])
  return boxes
}

async function noHorizontalScroll() {
  return cdp.eval(`document.documentElement.scrollWidth <= window.innerWidth`)
}

/** 轮询服务端小票接口直到 printCount 达到期望值（打印日志上报是异步的）。 */
async function waitServerPrintCount(orderId, token, expected, timeout = 10000) {
  const deadline = Date.now() + timeout
  let last = null
  let lastResp = null
  while (Date.now() < deadline) {
    const r = await api(`/api/pos/order/${orderId}/receipt`, { token })
    lastResp = r
    last = r.json?.data?.printCount
    if (last === expected) return r
    await sleep(200)
  }
  throw new Error(`等待服务端 printCount=${expected} 超时，最后=${last}`)
}

async function uiLogin(username, password) {
  await navigate(`${ADMIN_URL}/login`)
  await waitExpr(`!!document.querySelector('.login-form input')`, 15000, '登录页输入框')
  await cdp.eval(`localStorage.clear(); sessionStorage.clear(); window.__i25Fresh = true`)
  await cdp.send('Page.reload')
  await waitExpr(`window.__i25Fresh === undefined && !!document.querySelector('.login-form input')`, 15000, '登录页重载输入框')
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

// ------------------------------------------------------------------ 主流程

async function main() {
  log(`============ I-25 储值小票 / 补打 / 交班打印版式实测 时间=${new Date().toISOString()} ============`)
  if (!EDGE) throw new Error('未找到 Edge 浏览器')
  await mkdir(SHOTS_DIR, { recursive: true })

  const health = await fetch(API + '/api/health').then((r) => r.json()).catch(() => null)
  check('后端健康检查 up', health?.code === 0 && health?.data?.status === 'up', `code=${health?.code} status=${health?.data?.status}`)
  const adminHome = await fetch(ADMIN_URL + '/').then((r) => ({ status: r.status })).catch(() => ({ status: 0 }))
  check('管理端 dev server 可访问', adminHome.status === 200, `status=${adminHome.status}`)

  const admin = await loginApi(CREDS.admin)
  const m1 = await loginApi(CREDS.manager1)
  const m2 = await loginApi(CREDS.manager2)

  const storesRes = await api('/api/admin/stores?pageNum=1&pageSize=200', { token: admin.token })
  const stores = storesRes.json?.data?.list ?? []
  const storeA = stores.find((s) => s.storeCode === 'S001')
  const storeB = stores.find((s) => s.storeCode === 'S002')
  check('动态查询门店 S001/S002 storeId', storesRes.status === 200 && !!storeA && !!storeB && storeA.id !== storeB.id, `S001.id=${storeA?.id} S002.id=${storeB?.id}`)
  if (!storeA || !storeB) throw new Error('缺少演示门店 S001/S002')
  log(`门店动态解析: S001(id=${storeA.id} ${storeA.storeName}) / S002(id=${storeB.id} ${storeB.storeName})`)

  const snapBefore = readSnapshot()
  logSnapshot('测试前快照', snapBefore)
  const orderNoKey = `catering:order:no:${storeA.storeCode}:${todayYmd().replace(/-/g, '')}`
  const orderNoKeyBefore = redis('GET', orderNoKey)

  const state = { snapshotBefore: snapBefore, memberIds: [], userIds: [], orderIds: [], tableRestores: [], skuRestores: [], redisKeys: [], shiftId: 0, orderNoKey, orderNoKeyBefore }

  // 只读查询今日已有订单里是否有非 3 状态行（有则直接复用，绝不改既有演示订单状态）
  const todayOrdersRes = await api(`/api/admin/orders?dateFrom=${todayYmd()}&dateTo=${todayYmd()}&pageNum=1&pageSize=100`, { token: m1.token })
  const todayOrders = todayOrdersRes.json?.data?.list ?? []
  const existingNonSettled = todayOrders.find((o) => Number(o.status) !== 3) || null
  log(`今日已有订单 ${todayOrders.length} 条；非 3 状态 ${existingNonSettled ? `${existingNonSettled.orderNo}(status=${existingNonSettled.status})` : '无（将自建并自清）'}`)

  await startEdge()
  try {
    await runWithState(state, m1, m2, admin, storeA, storeB, existingNonSettled)
  } finally {
    await stopEdge()
    await cleanupAndVerify(state)
  }

  log(`\n截图/PDF 文件（${shotFiles.length} 个）: ${shotFiles.join(', ')}`)
  log(`=============== 汇总：${pass} 通过 / ${fail} 失败（断言 ${checks.length} 条）===============`)
  if (fail > 0) log('失败项: ' + failures.join(' | '))
  await mkdir(EVIDENCE_DIR, { recursive: true })
  await writeFile(EVIDENCE_FILE, logLines.join('\n') + '\n', 'utf8')
  console.log(`\n证据已写入: ${EVIDENCE_FILE}`)
}

async function runWithState(state, m1, m2, admin, storeA, storeB, existingNonSettled) {
  // ================================================================ A. 接口
  log('\n--- A. 接口：储值小票会员信息 / 现金对照 / 权限与门店边界 ---')
  const createMember = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: MEMBER_PHONE, name: MEMBER_NAME } })
  const member = createMember.json?.data
  if (member?.id) state.memberIds.push(member.id)
  check('临时会员开卡成功（199 测试号段，11 位掩码预期）',
    createMember.status === 200 && createMember.json?.code === 0 && member?.storeId === storeA.id && member?.phone === MEMBER_PHONE,
    `id=${member?.id} phone=${member?.phone} status=${createMember.status}`)
  if (!member?.id) throw new Error('开卡失败，后续断言无法继续')
  const recharge = await api(`/api/admin/members/${member.id}/recharge`, { method: 'POST', token: m1.token, body: { amount: RECHARGE_AMOUNT } })
  check('临时会员模拟充值 100.00 成功', recharge.status === 200 && Number(recharge.json?.data?.balance) === RECHARGE_AMOUNT, `balance=${recharge.json?.data?.balance}`)

  const tempUsername = `i25c_${SUFFIX}`
  const tempPassword = 'Passw0rd1'
  const createCashier = await api(`/api/admin/accounts?storeId=${storeA.id}`, {
    method: 'POST', token: m1.token,
    body: { username: tempUsername, password: tempPassword, realName: 'I25实测收银', phone: '', roleCode: 'CASHIER' }
  })
  const tempUser = createCashier.json?.data
  if (tempUser?.id) state.userIds.push(tempUser.id)
  check('店长创建临时收银员账号（用于本次实测，结束后删除）', createCashier.status === 200 && tempUser?.roleCode === 'CASHIER', `id=${tempUser?.id} username=${tempUsername}`)
  const tempCashier = await loginApi([tempUsername, tempPassword])

  const needThirdOrder = !existingNonSettled
  const needTables = needThirdOrder ? 3 : 2
  const tablesRes = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: m1.token })
  const ownTables = tablesRes.json?.data?.list ?? []
  const idleTables = ownTables.filter((t) => t.status === 0).sort((a, b) => String(a.tableNo).localeCompare(String(b.tableNo)))
  const picked = idleTables.filter((t) => !FOCUS_TABLE_NOS.has(t.tableNo)).slice(0, needTables)
  check(`动态选中 ${needTables} 张空闲桌（status=0，避开演示重点桌；不清空既有桌台状态）`,
    tablesRes.status === 200 && picked.length === needTables,
    picked.length ? picked.map((t) => `${t.tableNo}(id=${t.id})`).join(' ') : `idle=${idleTables.map((t) => t.tableNo).join(',')}`)
  if (picked.length !== needTables) throw new Error('可用空闲桌不足')
  for (const t of picked) state.tableRestores.push({ id: Number(t.id), statusBefore: 0 })

  async function guestTokenFor(table) {
    const qr = String(table.qrCode || '')
    const qp = new URLSearchParams(qr.includes('?') ? qr.slice(qr.indexOf('?') + 1) : qr)
    const storeId = Number(qp.get('storeId'))
    const tableId = Number(qp.get('tableId'))
    const sig = String(qp.get('sig') || '')
    const r = await api('/api/customer/guest-token', { method: 'POST', body: { storeId, tableId, sig } })
    return { token: r.json?.data?.token, status: r.status, storeId, tableId }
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
      if (Number.isFinite(stock) && stock >= needTables) {
        item = { dishId: Number(d.id), dishName: detailDish?.dishName || d.dishName, skuId: Number(sku.id), skuName: sku.specName, stockBefore: stock }
        break
      }
    }
    if (item) break
  }
  check(`从顾客端菜单选中可售且库存≥${needTables} 的规格`, dishesRes.status === 200 && !!item, item ? `${item.dishName}/${item.skuName} skuId=${item.skuId} stock=${item.stockBefore}` : 'none')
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
    return { orderNo, orderId, tableNo: table.tableNo, createStatus: createRes.status, pay: Number(createRes.json?.data?.payAmount), acceptOk: accept.status === 200, readyOk: ready.status === 200 }
  }

  const memberOrder = await createAndCook(guests[0].token, picked[0], `i25-member-${SUFFIX}`)
  check('储值桌：顾客扫码下单 → KDS 接单 → 出餐（订单 2、桌台 2）',
    memberOrder.createStatus === 200 && memberOrder.acceptOk && memberOrder.readyOk
    && Number(mysql(`SELECT status FROM biz_order WHERE id=${memberOrder.orderId};`)) === 2
    && Number(mysql(`SELECT status FROM dining_table WHERE id=${picked[0].id};`)) === 2,
    `orderNo=${memberOrder.orderNo} orderId=${memberOrder.orderId} pay=${memberOrder.pay} table=${picked[0].tableNo}`)
  const cashOrder = await createAndCook(guests[1].token, picked[1], `i25-cash-${SUFFIX}`)
  check('现金对照桌：顾客扫码下单 → KDS 接单 → 出餐（订单 2）',
    cashOrder.createStatus === 200 && cashOrder.acceptOk && cashOrder.readyOk
    && Number(mysql(`SELECT status FROM biz_order WHERE id=${cashOrder.orderId};`)) === 2,
    `orderNo=${cashOrder.orderNo} orderId=${cashOrder.orderId} pay=${cashOrder.pay} table=${picked[1].tableNo}`)

  let nonSettledOrder
  if (existingNonSettled) {
    nonSettledOrder = { orderId: Number(existingNonSettled.id), orderNo: existingNonSettled.orderNo, status: Number(existingNonSettled.status), reused: true }
    check('非 3 状态订单：只读复用 dev 今日已有订单（不改其状态）', nonSettledOrder.orderId > 0, `orderNo=${nonSettledOrder.orderNo} status=${nonSettledOrder.status}`)
  } else {
    const created = await createAndCook(guests[2].token, picked[2], `i25-ready-${SUFFIX}`)
    nonSettledOrder = { orderId: created.orderId, orderNo: created.orderNo, status: 2, reused: false }
    check('非 3 状态订单：列表无现成行，自建一张仅出餐(2)未结账订单（结束后自清）',
      created.createStatus === 200 && created.acceptOk && created.readyOk
      && Number(mysql(`SELECT status FROM biz_order WHERE id=${created.orderId};`)) === 2,
      `orderNo=${created.orderNo} orderId=${created.orderId}`)
  }

  const openShift = await api('/api/pos/shift/open', { method: 'POST', token: tempCashier.token })
  state.shiftId = Number(openShift.json?.data?.id ?? 0)
  check('临时收银员开班成功', openShift.status === 200 && openShift.json?.code === 0 && state.shiftId > 0, `shiftId=${state.shiftId} shiftNo=${openShift.json?.data?.shiftNo}`)

  const unsettledReceipt = await api(`/api/pos/order/${nonSettledOrder.orderId}/receipt`, { token: tempCashier.token })
  check('未结账订单小票 4004（复用 I-13 状态契约）', unsettledReceipt.status === 400 && unsettledReceipt.json?.code === 4004, `status=${unsettledReceipt.status} code=${unsettledReceipt.json?.code} message=${unsettledReceipt.json?.message}`)

  const settleMember = await api(`/api/pos/order/${memberOrder.orderId}/settle`, { method: 'POST', token: tempCashier.token, body: { method: 5, memberId: member.id } })
  const memberPay = Number(settleMember.json?.data?.payment?.amount ?? 0)
  const memberBalanceAfterPay = Number(mysql(`SELECT balance FROM member WHERE id=${member.id};`))
  const memberPayTx = mysql(`SELECT CONCAT(type, '|', amount, '|', balance_after, '|', order_no) FROM member_transaction WHERE member_id=${member.id} AND type=2 AND order_id=${memberOrder.orderId} ORDER BY id DESC LIMIT 1;`).split('|')
  check('储值单结算成功（method=5 PAID；余额扣减与 type=2 流水一致）',
    settleMember.status === 200 && settleMember.json?.data?.order?.status === 3 && settleMember.json?.data?.payment?.method === 5
    && memberPay > 0 && Math.abs(memberBalanceAfterPay - (RECHARGE_AMOUNT - memberPay)) < 0.001
    && memberPayTx[0] === '2' && Math.abs(Number(memberPayTx[1]) - memberPay) < 0.001
    && Math.abs(Number(memberPayTx[2]) - memberBalanceAfterPay) < 0.001 && memberPayTx[3] === memberOrder.orderNo,
    `pay=${memberPay} balance=${memberBalanceAfterPay} tx=${memberPayTx.join('|')}`)

  const expectedMasked = `${MEMBER_PHONE.slice(0, 3)}****${MEMBER_PHONE.slice(7)}`
  const memberReceiptRes = await api(`/api/pos/order/${memberOrder.orderId}/receipt`, { token: tempCashier.token })
  const memberReceipt = memberReceiptRes.json?.data
  check('储值单小票：method=5 / memberPhoneMasked 为 11 位掩码 / memberBalanceAfter=消费流水 balance_after',
    memberReceiptRes.status === 200 && memberReceipt?.paymentMethod === 5 && memberReceipt?.paymentMethodLabel === '会员储值'
    && memberReceipt?.mockPayment === false
    && memberReceipt?.memberPhoneMasked === expectedMasked
    && Number(memberReceipt?.memberBalanceAfter) === Number(memberPayTx[2])
    && Number(memberReceipt?.memberBalanceAfter) < RECHARGE_AMOUNT,
    `method=${memberReceipt?.paymentMethod} phone=${memberReceipt?.memberPhoneMasked} balanceAfter=${memberReceipt?.memberBalanceAfter} (流水=${memberPayTx[2]})`)

  const settleCash = await api(`/api/pos/order/${cashOrder.orderId}/settle`, { method: 'POST', token: tempCashier.token, body: { method: 3 } })
  const cashPay = Number(settleCash.json?.data?.payment?.amount ?? 0)
  const cashReceiptRes = await api(`/api/pos/order/${cashOrder.orderId}/receipt`, { token: tempCashier.token })
  const cashReceipt = cashReceiptRes.json?.data
  check('现金对照单结算成功（method=3）', settleCash.status === 200 && settleCash.json?.data?.payment?.method === 3 && cashPay > 0, `pay=${cashPay}`)
  check('现金单小票 memberPhoneMasked / memberBalanceAfter 均为 null',
    cashReceiptRes.status === 200 && cashReceipt?.paymentMethod === 3
    && cashReceipt?.memberPhoneMasked === null && cashReceipt?.memberBalanceAfter === null,
    `method=${cashReceipt?.paymentMethod} phone=${JSON.stringify(cashReceipt?.memberPhoneMasked)} balanceAfter=${JSON.stringify(cashReceipt?.memberBalanceAfter)}`)

  const receiptStoreParam = await api(`/api/pos/order/${memberOrder.orderId}/receipt?storeId=${storeA.id}`, { token: tempCashier.token })
  check('小票带 storeId 参数 → 4001（门店只认令牌）', receiptStoreParam.status === 400 && receiptStoreParam.json?.code === 4001, `status=${receiptStoreParam.status} code=${receiptStoreParam.json?.code}`)
  const receiptHq = await api(`/api/pos/order/${memberOrder.orderId}/receipt`, { token: admin.token })
  check('总部访问小票 → 403', receiptHq.status === 403 && receiptHq.json?.code === 403, `status=${receiptHq.status} message=${receiptHq.json?.message}`)
  const receiptCross = await api(`/api/pos/order/${memberOrder.orderId}/receipt`, { token: m2.token })
  check('二号店店长访问一号店小票 → 403', receiptCross.status === 403 && receiptCross.json?.code === 403, `status=${receiptCross.status} message=${receiptCross.json?.message}`)

  // ================================================================ B. 订单管理补打
  log('\n--- B. 订单管理补打小票（1366×768：店长 / 收银员） ---')
  await setViewport(1366, 768, false)
  await uiLogin(CREDS.manager1[0], CREDS.manager1[1])
  const managerSidebar = await cdp.eval(`Array.from(document.querySelectorAll('.shell-menu .el-menu-item')).map((el) => el.innerText.trim())`)
  check('店长侧栏含「订单管理」', managerSidebar.includes('订单管理'), `sidebar=[${managerSidebar.join(',')}]`)

  await navigate(`${ADMIN_URL}/admin/orders`)
  await waitExpr(`Array.from(document.querySelectorAll('[data-testid="order-table"] .el-table__body tbody tr')).some((tr) => tr.innerText.includes(${JSON.stringify(memberOrder.orderNo)}))`, 15000, '订单管理列表出现本次测试订单')
  await sleep(500)
  check('1366×768 订单管理页无横向滚动（操作列补至 160）', await noHorizontalScroll(), `scrollWidth=${await cdp.eval('document.documentElement.scrollWidth')} innerWidth=${await cdp.eval('window.innerWidth')}`)

  const managerRowState = await cdp.eval(`(() => {
    const rows = Array.from(document.querySelectorAll('[data-testid="order-table"] .el-table__body tbody tr'))
    const findRow = (no) => rows.find((tr) => tr.innerText.includes(no))
    const mRow = findRow(${JSON.stringify(memberOrder.orderNo)})
    const cRow = findRow(${JSON.stringify(cashOrder.orderNo)})
    const nRow = findRow(${JSON.stringify(nonSettledOrder.orderNo)})
    return {
      memberHasReprint: !!mRow && !!mRow.querySelector('[data-testid="reprint-receipt-${memberOrder.orderId}"]'),
      cashHasReprint: !!cRow && !!cRow.querySelector('[data-testid="reprint-receipt-${cashOrder.orderId}"]'),
      nonSettledFound: !!nRow,
      nonSettledHasReprint: !!nRow && !!nRow.querySelector('[data-testid^="reprint-receipt-"]'),
      nonSettledText: nRow ? nRow.innerText.replace(/\\s+/g, ' ').trim().slice(0, 120) : ''
    }
  })()`)
  check('已结账储值单/现金单行均有「补打小票」按钮', managerRowState.memberHasReprint && managerRowState.cashHasReprint, JSON.stringify(managerRowState))
  check('非 3 状态订单行存在且不渲染「补打小票」按钮',
    managerRowState.nonSettledFound && !managerRowState.nonSettledHasReprint,
    `orderNo=${nonSettledOrder.orderNo} row=${managerRowState.nonSettledText}`)
  await shot('order-management-reprint.png')
  check('截图 order-management-reprint.png（订单管理补打小票入口）', true, '1366×768')

  await cdp.eval(`document.querySelector('[data-testid="reprint-receipt-${memberOrder.orderId}"] button').click()`)
  await waitExpr(`location.pathname === '/pos/receipt/${memberOrder.orderId}'`, 10000, '跳转储值单小票页')
  const reprintQuery = await cdp.eval(`location.search`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-receipt-sheet"]') && !!document.querySelector('[data-testid="pos-receipt-member-phone"]')`, 15000, '储值小票页加载会员信息')
  await sleep(400)
  const st0 = await cdp.eval(`window.__posReceiptState()`)
  check('补打跳转不带 auto=1，不自动触发打印（printedOnce=false、notice 为空）',
    reprintQuery === '' && st0.printCount === 0 && st0.printedOnce === false && st0.notice === '' && st0.seq === 1,
    `search='${reprintQuery}' printCount=${st0.printCount} printedOnce=${st0.printedOnce} notice='${st0.notice}'`)

  const memberDom = await cdp.eval(`(() => ({
    phone: (document.querySelector('[data-testid="pos-receipt-member-phone"]')?.innerText || '').trim(),
    balance: (document.querySelector('[data-testid="pos-receipt-member-balance"]')?.innerText || '').trim(),
    method: (document.querySelector('[data-testid="pos-receipt-method"]')?.innerText || '').replace(/\\s+/g, ' ').trim(),
    printBtn: (document.querySelector('[data-testid="pos-receipt-print-btn"]')?.innerText || '').trim()
  }))()`)
  check('小票显示「会员卡号」掩码与「消费后余额」，数值与接口一致',
    memberDom.phone === expectedMasked && memberDom.balance === `¥${fixed2(memberReceipt.memberBalanceAfter)}` && memberDom.method.includes('会员储值'),
    `phone=${memberDom.phone} balance=${memberDom.balance} method=${memberDom.method}`)
  const orderPositions = await cdp.eval(`(() => {
    const sheet = document.querySelector('[data-testid="pos-receipt-sheet"]')
    const lines = Array.from(sheet.querySelectorAll('.line')).map((el) => el.innerText.replace(/\\s+/g, ' ').trim())
    return { method: lines.findIndex((t) => t.startsWith('支付方式')), phone: lines.findIndex((t) => t.startsWith('会员卡号')), balance: lines.findIndex((t) => t.startsWith('消费后余额')), cashier: lines.findIndex((t) => t.startsWith('收银员')) }
  })()`)
  check('两行位置：支付方式 < 会员卡号 < 消费后余额 < 收银员',
    orderPositions.method >= 0 && orderPositions.method < orderPositions.phone && orderPositions.phone < orderPositions.balance && orderPositions.balance < orderPositions.cashier,
    JSON.stringify(orderPositions))
  await shot('receipt-member-reprint.png')
  check('截图 receipt-member-reprint.png（储值单小票会员信息 + 补打入口）', true, '1366×768')

  check('首次进入小票页按钮文字为「打印小票」', memberDom.printBtn === '打印小票', `button=${memberDom.printBtn}`)
  await cdp.eval(`document.querySelector('[data-testid="pos-receipt-print-btn"]').click()`)
  await waitExpr(`(() => { const s = window.__posReceiptState && window.__posReceiptState(); return !!s && s.printedOnce === true && s.seq === 1 && s.printing === false && s.notice === '' })()`, 12000, '首次打印完成（PRINTED）')
  await waitExpr(`(document.querySelector('[data-testid="pos-receipt-seq"]')?.innerText || '').includes('第 1 次打印')`, 6000, '页脚第 1 次打印')
  const afterFirst = await waitServerPrintCount(memberOrder.orderId, m1.token, 1)
  const firstLogAction = mysql(`SELECT action FROM operation_log WHERE object_type='biz_order' AND object_id=${memberOrder.orderId} AND action IN ('打印小票','重打小票') ORDER BY id DESC LIMIT 1;`)
  check('首次打印后页脚第 1 次打印与服务端 printCount=1 / action=打印小票 一致',
    afterFirst.json?.data?.printCount === 1 && firstLogAction === '打印小票',
    `serverPrintCount=${afterFirst.json?.data?.printCount} action=${firstLogAction}`)

  await sleep(250)
  const reprintBtnText = await cdp.eval(`(document.querySelector('[data-testid="pos-receipt-print-btn"]')?.innerText || '').trim()`)
  await cdp.eval(`document.querySelector('[data-testid="pos-receipt-print-btn"]').click()`)
  await waitExpr(`(() => { const s = window.__posReceiptState && window.__posReceiptState(); return !!s && s.seq === 2 && s.printing === false && s.printedOnce === true })()`, 12000, '重打完成（打印三态任一）')
  await waitExpr(`(document.querySelector('[data-testid="pos-receipt-seq"]')?.innerText || '').includes('第 2 次打印')`, 6000, '页脚第 2 次打印')
  const afterSecond = await waitServerPrintCount(memberOrder.orderId, m1.token, 2)
  const secondLogAction = mysql(`SELECT action FROM operation_log WHERE object_type='biz_order' AND object_id=${memberOrder.orderId} AND action IN ('打印小票','重打小票') ORDER BY id DESC LIMIT 1;`)
  check('重打后按钮为「重打小票」、页脚第 2 次打印与服务端 printCount=2 / action=重打小票 一致',
    reprintBtnText === '重打小票' && afterSecond.json?.data?.printCount === 2 && secondLogAction === '重打小票',
    `button=${reprintBtnText} serverPrintCount=${afterSecond.json?.data?.printCount} action=${secondLogAction}`)
  await shot('receipt-reprint-count.png')
  check('截图 receipt-reprint-count.png（重打后页脚第 2 次打印）', true, '1366×768')

  await navigate(`${ADMIN_URL}/pos/receipt/${cashOrder.orderId}`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-receipt-sheet"]') && (document.querySelector('[data-testid="pos-receipt-method"]')?.innerText || '').includes('现金')`, 15000, '现金单小票加载')
  await sleep(400)
  const cashDom = await cdp.eval(`({
    phone: !!document.querySelector('[data-testid="pos-receipt-member-phone"]'),
    balance: !!document.querySelector('[data-testid="pos-receipt-member-balance"]'),
    sheetText: (document.querySelector('[data-testid="pos-receipt-sheet"]')?.innerText || '')
  })`)
  check('现金单小票不渲染「会员卡号」「消费后余额」两行',
    !cashDom.phone && !cashDom.balance && !cashDom.sheetText.includes('会员卡号') && !cashDom.sheetText.includes('消费后余额'),
    JSON.stringify({ phone: cashDom.phone, balance: cashDom.balance }))
  await shot('receipt-cash-no-member.png')
  check('截图 receipt-cash-no-member.png（现金单无会员两行）', true, '1366×768')

  await uiLogin(CREDS.cashier1[0], CREDS.cashier1[1])
  const cashierSidebar = await cdp.eval(`Array.from(document.querySelectorAll('.shell-menu .el-menu-item')).map((el) => el.innerText.trim())`)
  check('收银员侧栏含「订单管理」与「收银台」',
    cashierSidebar.includes('订单管理') && cashierSidebar.includes('收银台') && cashierSidebar.length === 2,
    `sidebar=[${cashierSidebar.join(',')}]`)
  await navigate(`${ADMIN_URL}/admin/orders`)
  await waitExpr(`Array.from(document.querySelectorAll('[data-testid="order-table"] .el-table__body tbody tr')).some((tr) => tr.innerText.includes(${JSON.stringify(memberOrder.orderNo)}))`, 15000, '收银员订单管理列表加载')
  await sleep(500)
  const cashierRowState = await cdp.eval(`(() => {
    const rows = Array.from(document.querySelectorAll('[data-testid="order-table"] .el-table__body tbody tr'))
    const findRow = (no) => rows.find((tr) => tr.innerText.includes(no))
    const mRow = findRow(${JSON.stringify(memberOrder.orderNo)})
    const nRow = findRow(${JSON.stringify(nonSettledOrder.orderNo)})
    return {
      memberHasReprint: !!mRow && !!mRow.querySelector('[data-testid="reprint-receipt-${memberOrder.orderId}"]'),
      nonSettledFound: !!nRow,
      nonSettledHasReprint: !!nRow && !!nRow.querySelector('[data-testid^="reprint-receipt-"]')
    }
  })()`)
  check('收银员订单管理：已结账单可见「补打小票」，非 3 状态行无按钮',
    cashierRowState.memberHasReprint && cashierRowState.nonSettledFound && !cashierRowState.nonSettledHasReprint,
    JSON.stringify(cashierRowState))
  check('1366×768 收银员订单管理页无横向滚动', await noHorizontalScroll(), `scrollWidth=${await cdp.eval('document.documentElement.scrollWidth')} innerWidth=${await cdp.eval('window.innerWidth')}`)
  await shot('cashier-orders-reprint.png')
  check('截图 cashier-orders-reprint.png（收银员订单管理补打入口）', true, '1366×768')

  await cdp.eval(`document.querySelector('[data-testid="reprint-receipt-${memberOrder.orderId}"] button').click()`)
  await waitExpr(`location.pathname === '/pos/receipt/${memberOrder.orderId}'`, 10000, '收银员进入储值单小票页')
  await waitExpr(`!!document.querySelector('[data-testid="pos-receipt-sheet"]') && !!document.querySelector('[data-testid="pos-receipt-member-phone"]')`, 15000, '收银员小票页加载会员信息')
  await sleep(400)
  const cashierReceiptState = await cdp.eval(`({ st: window.__posReceiptState ? window.__posReceiptState() : null, phone: (document.querySelector('[data-testid="pos-receipt-member-phone"]')?.innerText || '').trim(), err: (document.querySelector('[data-testid="pos-receipt-error"]')?.innerText || '').trim() })`)
  check('收银员可进入本店已结账订单小票页（会员信息加载，未点打印 notice 为空）',
    cashierReceiptState.st && cashierReceiptState.st.notice === '' && cashierReceiptState.st.printedOnce === false
    && cashierReceiptState.phone === expectedMasked && cashierReceiptState.err === '',
    `phone=${cashierReceiptState.phone} printedOnce=${cashierReceiptState.st?.printedOnce} notice='${cashierReceiptState.st?.notice}' err='${cashierReceiptState.err}'`)

  // ================================================================ C. 打印版式硬验收
  log('\n--- C. 打印版式硬验收（CDP：@page 残留 / 壳层隐藏 / A4 与 58mm PDF MediaBox） ---')
  await uiLogin(tempUsername, tempPassword)
  await navigate(`${ADMIN_URL}/pos/receipt/${memberOrder.orderId}`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-receipt-sheet"]') && !!document.querySelector('[data-testid="pos-receipt-member-phone"]')`, 15000, 'C 组先加载小票页')
  await sleep(400)
  const receiptPageRule = await cdp.eval(`Array.from(document.head.querySelectorAll('style')).some((s) => (s.textContent || '').includes('58mm 297mm'))`)
  check('小票页在时动态注入 58mm @page（仅本页挂载期间）', receiptPageRule === true, `found=${receiptPageRule}`)

  await cdp.eval(`(() => { history.pushState({}, '', '/pos/shift'); window.dispatchEvent(new PopStateEvent('popstate')); return location.pathname })()`)
  await waitExpr(`location.pathname === '/pos/shift' && !!document.querySelector('.pos-shift-page')`, 10000, 'SPA 路由进入 /pos/shift')
  await waitExpr(`!!document.querySelector('[data-testid="pos-shift-report"]')`, 15000, '交班报表（进行中）加载')
  await sleep(1500)
  await cdp.eval(`document.querySelector('[data-testid="pos-shift-close"]').click()`)
  await waitExpr(`(document.querySelector('[data-testid="pos-shift-status"]')?.innerText || '').includes('已交班')`, 15000, '页面交班完成（已交班）')
  await waitExpr(`!!document.querySelector('[data-testid="pos-shift-check"]') && (document.querySelector('[data-testid="pos-shift-methods"]')?.innerText || '').includes('会员储值')`, 10000, '交班报表核对区与会员储值行出现')
  await sleep(500)

  const residue = await cdp.eval(`(() => {
    const rules = Array.from(document.styleSheets).flatMap((sheet) => { try { return Array.from(sheet.cssRules) } catch { return [] } })
    const pageTexts = rules.filter((r) => r.cssText && r.cssText.includes('@page')).map((r) => r.cssText)
    return {
      pageTexts,
      has58mmPage: pageTexts.some((t) => t.includes('58mm')),
      hasA4Margin: pageTexts.some((t) => t.includes('10mm')),
      inlineA4Style: Array.from(document.head.querySelectorAll('style')).some((s) => (s.textContent || '').includes('@page { size: A4 portrait; margin: 10mm; }')),
      bodyClass: document.body.className
    }
  })()`)
  check('离开小票页后文档无 58mm @page 残留（静态 @page 已移除）', residue.has58mmPage === false, JSON.stringify(residue))
  check('交班页挂载 body.shift-printing 并动态注入 A4 @page（10mm 边距）',
    residue.bodyClass.includes('shift-printing') && residue.hasA4Margin === true && residue.inlineA4Style === true,
    `bodyClass='${residue.bodyClass}' pageTexts=${JSON.stringify(residue.pageTexts)} inline=${residue.inlineA4Style}`)

  const byId = await api(`/api/pos/shift/${state.shiftId}`, { token: tempCashier.token })
  const report = byId.json?.data
  const methodRows = report?.methods ?? []
  const memberRow = methodRows.find((m) => m.method === 5)
  const cashRow = methodRows.find((m) => m.method === 3)
  check('交班落库 vs 实时核对一致（matched=true，现金/线上/订单数）',
    byId.status === 200 && report?.check?.matched === true && Number(report?.check?.realtimeCashAmount) === cashPay
    && Number(report?.check?.realtimeOnlineAmount) === 0 && report?.check?.realtimeOrderCount === 2,
    `matched=${report?.check?.matched} cash=${report?.check?.cashAmount}/${report?.check?.realtimeCashAmount} online=${report?.check?.onlineAmount}/${report?.check?.realtimeOnlineAmount} orders=${report?.check?.orderCount}/${report?.check?.realtimeOrderCount}`)
  check('交班 methods[] 含会员储值行（不计入现金/线上）与现金行',
    !!memberRow && memberRow.methodLabel === '会员储值' && Number(memberRow.amount) === memberPay && memberRow.count === 1
    && !!cashRow && Number(cashRow.amount) === cashPay && cashRow.count === 1,
    JSON.stringify(methodRows.map((m) => `${m.methodLabel}:${m.amount}:${m.count}`)))

  await cdp.send('Emulation.setEmulatedMedia', { media: 'print' })
  await sleep(400)
  const printInfo = await cdp.eval(`(() => {
    const info = (sel) => { const el = document.querySelector(sel); if (!el) return null; const s = getComputedStyle(el); const r = el.getBoundingClientRect(); return { display: s.display, visibility: s.visibility, width: Math.round(r.width), height: Math.round(r.height) } }
    const tag = document.querySelector('.check-tag')
    const tagStyle = tag ? getComputedStyle(tag) : null
    const reportEl = document.querySelector('[data-testid="pos-shift-report"]')
    const checkEl = document.querySelector('[data-testid="pos-shift-check"]')
    return {
      aside: info('.shell-aside'), header: info('.shell-header'), main: info('.shell-main'), content: info('.shell-content'),
      bar: info('.pos-shift-page > .bar'), actions: info('.pos-shift-page > .actions'),
      report: info('[data-testid="pos-shift-report"]'), checkTag: info('.check-tag'),
      checkText: checkEl ? checkEl.innerText.replace(/\\s+/g, ' ').trim() : '',
      reportText: reportEl ? reportEl.innerText.replace(/\\s+/g, ' ').trim().slice(0, 500) : '',
      tag: tag ? { text: tag.innerText.trim(), color: tagStyle.color, bg: tagStyle.backgroundColor, fontWeight: tagStyle.fontWeight, border: tagStyle.borderTopWidth + ' ' + tagStyle.borderTopStyle + ' ' + tagStyle.borderTopColor } : null
    }
  })()`)
  check('print 媒体下 .shell-aside 与 .shell-header 计算样式 display=none（不占位）',
    printInfo.aside?.display === 'none' && printInfo.header?.display === 'none',
    `aside=${JSON.stringify(printInfo.aside)} header=${JSON.stringify(printInfo.header)}`)
  check('print 媒体下 .no-print 顶栏/操作区隐藏，报表容器可见并进入打印区',
    printInfo.bar?.display === 'none' && printInfo.actions?.display === 'none'
    && printInfo.report?.display !== 'none' && printInfo.report?.height > 0
    && printInfo.reportText.includes('与支付记录核对') && printInfo.reportText.includes('按支付方式'),
    `bar=${printInfo.bar?.display} actions=${printInfo.actions?.display} report=${JSON.stringify(printInfo.report)} textLen=${printInfo.reportText.length}`)
  check('核对结果「一致」黑白可读：加粗 + 黑色文字/边框（不只靠颜色）',
    printInfo.tag?.text === '一致' && printInfo.checkTag?.display !== 'none'
    && Number(printInfo.tag?.fontWeight) >= 600 && printInfo.tag?.color === 'rgb(0, 0, 0)'
    && printInfo.tag?.border.includes('1px solid rgb(0, 0, 0)')
    && printInfo.checkText.includes('落库 / 实时'),
    `tag=${JSON.stringify(printInfo.tag)} checkText=${printInfo.checkText.slice(0, 180)}`)
  await shot('shift-print-preview.png')
  check('截图 shift-print-preview.png（print 媒体下交班对账报表）', true, '1366×768 print media')

  const shiftPdfBuf = await savePdf('shift-report.pdf')
  const shiftBoxes = mediaBoxes(shiftPdfBuf)
  const shiftWidth = shiftBoxes.length ? shiftBoxes[0][2] - shiftBoxes[0][0] : 0
  check('交班 PDF 页宽 ≈ A4 595.28pt（±10）且明显 >400pt（非 58mm）',
    shiftBoxes.length > 0 && Math.abs(shiftWidth - A4_WIDTH_PT) <= 10 && shiftWidth > 400,
    `MediaBox=${JSON.stringify(shiftBoxes[0] || null)} width=${shiftWidth.toFixed(2)}pt pages=${shiftBoxes.length} bytes=${shiftPdfBuf.length}`)

  await cdp.send('Emulation.setEmulatedMedia', { media: '' })
  await sleep(250)

  await navigate(`${ADMIN_URL}/pos/receipt/${memberOrder.orderId}`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-receipt-sheet"]') && !!document.querySelector('[data-testid="pos-receipt-member-phone"]')`, 15000, '小票页（PDF 导出）加载')
  await sleep(500)
  const receiptPdfBuf = await savePdf('receipt-58mm.pdf')
  const receiptBoxes = mediaBoxes(receiptPdfBuf)
  const receiptWidth = receiptBoxes.length ? receiptBoxes[0][2] - receiptBoxes[0][0] : 0
  check('小票 PDF 页宽 ≈ 58mm 164.41pt（±5，preferCSSPageSize=true）',
    receiptBoxes.length > 0 && Math.abs(receiptWidth - MM58_WIDTH_PT) <= 5,
    `MediaBox=${JSON.stringify(receiptBoxes[0] || null)} width=${receiptWidth.toFixed(2)}pt pages=${receiptBoxes.length} bytes=${receiptPdfBuf.length}`)

  const consoleErrors = (cdp.logs || []).filter((l) => l.includes('exception') || l.startsWith('[error]'))
  check('浏览器控制台无 error/exception', consoleErrors.length === 0, consoleErrors.length ? consoleErrors.slice(0, 3).join(' | ') : '0 条')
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
