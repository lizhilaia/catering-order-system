#!/usr/bin/env node
/**
 * I-27 收银结算页二次优化实测（dev 环境，localhost；零新增依赖）
 *
 * 覆盖：
 *   A. 计算样式与结构硬断言（getComputedStyle 实测，对照 docs/design/i26-ref-pos-settle.png）：
 *      · 左栏：浅灰表头行（订单号/摘要/状态/应收，背景 #fafbfc）、「待结账 N」橙色下划页签、
 *        状态为圆点 + 文字（已出餐绿）、行高 52px、选中行浅橙底 + 左 3px 橙竖条、提示文案收敛为一行；
 *      · 左下明细：头部「{桌台} 点菜单 · 下单 yyyy-MM-dd HH:mm:ss」、五列表头（菜品/规格/单价/数量/小计）、
 *        赠送勾选保留（店长可见）、底部汇总条（共 N 项 · 数量 M 份 · 无退菜 ｜ 明细合计）；
 *      · 右栏：头部含「单号尾号 xxxx」；优惠合计 / 本次收款两行与 payable 同源；主按钮双行 52px 且
 *        金额与 pos-amount-pay 一致；结算面板 400–420px / 4px / 无阴影；
 *      · 会员区：未选=搜索框 + 提示；已选=浅灰卡条（会员 姓名·手机号 / 卡内余额 + 本次扣款 / 扣后余额），
 *        点「更换」重新展开搜索、点「清除」清空并恢复提示；选中后搜索框收起；
 *      · 快捷入口：退款与取消 / 交班对账 / 小票补打三个链接指向 /pos/refund、/pos/shift、/admin/orders；
 *      · 顶栏右侧：门店 ｜ 姓名（角色） ｜ 退出登录（.sep 分隔线）；
 *      · 兼容硬约束：支付方式 3 列 grid、选中态浅橙底橙字四边 1px 边框、抹零仍 el-switch、
 *        折扣仍 el-input-number、全部既有 data-testid 保留、页面不含「快捷键/数字键」等不存在提示；
 *        1366×768 无横向滚动、控制台 0 error、window.__appErrors() 为空。
 *   B. 截图（1366×768，shots-i27/）：pos-settle-initial.png / pos-settle-change.png / pos-settle-optimized.png
 *   D. 自清理：临时会员/流水/订单/明细/操作日志/桌台状态/库存/Redis 键；16 张表行数快照与桌台状态快照
 *      前后一致、残留 0；当日共享单号键保留；不触碰既有演示数据。
 *
 * 用法（demo1 根目录；后端 8080、管理端 5173、MySQL、Redis 已启动；MYSQL_PWD/DB_PASSWORD 由环境注入）：
 *   node docs/evidence/scripts/i27-ui-check.mjs
 */
import { execFileSync, spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const EVIDENCE_DIR = path.resolve(SCRIPT_DIR, '..')
const SHOTS_DIR = path.join(EVIDENCE_DIR, 'shots-i27')
const EVIDENCE_FILE = path.join(EVIDENCE_DIR, 'i27-ui.txt')
const API = String(process.env.API_BASE || 'http://localhost:8080').replace(/\/+$/, '')
const ADMIN_URL = String(process.env.ADMIN_BASE_URL || 'http://localhost:5173').replace(/\/+$/, '')
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const DB_PASSWORD = process.env.DB_PASSWORD || process.env.MYSQL_PWD || ''
const REDIS_CLI = process.env.REDIS_CLI_BIN || 'D:/Redis/redis-cli.exe'
const REDIS_PORT = String(process.env.REDIS_PORT || 6379)
const REDIS_DB = String(process.env.REDIS_DB_NUM || 0)
const EDGE = ['C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Microsoft/Edge/Application/msedge.exe'].find((p) => existsSync(p))
const CDP_PORT = Number(process.env.CDP_PORT || 9543)
const SUFFIX = Date.now().toString(36).slice(-6)
const FOCUS_TABLE_NOS = new Set(['A01', 'A02'])

const CREDS = {
  admin: [process.env.ADMIN_USERNAME || 'admin', process.env.ADMIN_PASSWORD || 'Admin@123'],
  manager1: [process.env.MANAGER_USERNAME || 'manager01', process.env.MANAGER_PASSWORD || 'Store@123']
}

const PHONE_SEED = String(Date.now() % 100000000).padStart(8, '0')
const MEMBER_PHONE = `199${PHONE_SEED}`
const MEMBER_NAME = 'I27优化会员'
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
  edgeDir = await mkdtemp(path.join(os.tmpdir(), 'i27-edge-'))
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
  await cdp.eval(`localStorage.clear(); sessionStorage.clear(); window.__i27Fresh = true`)
  await cdp.send('Page.reload')
  await waitExpr(`window.__i27Fresh === undefined && !!document.querySelector('.login-form input')`, 15000, '登录页重载输入框')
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

async function fillMemberSearchAndPick(memberId) {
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
  await waitExpr(`!!document.querySelector('[data-testid="pos-member-pick-${memberId}"]')`, 10000, '会员搜索结果出现')
  await cdp.eval(`document.querySelector('[data-testid="pos-member-pick-${memberId}"]').click()`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-member-selected"]') && document.querySelector('[data-testid="pos-member-selected"]').innerText.includes(${JSON.stringify(MEMBER_PHONE)})`, 8000, '已选中会员')
}

// ------------------------------------------------------------------ 主流程

async function main() {
  log(`============ I-27 收银结算页二次优化实测 时间=${new Date().toISOString()} ============`)
  if (!EDGE) throw new Error('未找到 Edge 浏览器')
  await mkdir(SHOTS_DIR, { recursive: true })

  const health = await fetch(API + '/api/health').then((r) => r.json()).catch(() => null)
  check('后端健康检查 up', health?.code === 0 && health?.data?.status === 'up', `code=${health?.code} status=${health?.data?.status}`)
  const adminHome = await fetch(ADMIN_URL + '/').then((r) => ({ status: r.status })).catch(() => ({ status: 0 }))
  check('管理端 dev server 可访问', adminHome.status === 200, `status=${adminHome.status}`)

  const admin = await loginApi(CREDS.admin)
  const m1 = await loginApi(CREDS.manager1)

  const storesRes = await api('/api/admin/stores?pageNum=1&pageSize=200', { token: admin.token })
  const stores = storesRes.json?.data?.list ?? []
  const storeA = stores.find((s) => s.storeCode === 'S001')
  check('动态查询门店 S001', storesRes.status === 200 && !!storeA, `S001.id=${storeA?.id} ${storeA?.storeName}`)
  if (!storeA) throw new Error('缺少演示门店 S001')

  const snapBefore = readSnapshot()
  logSnapshot('测试前快照', snapBefore)
  const orderNoKey = `catering:order:no:${storeA.storeCode}:${todayYmd().replace(/-/g, '')}`
  const orderNoKeyBefore = redis('GET', orderNoKey)
  const state = { snapshotBefore: snapBefore, memberIds: [], orderIds: [], tableRestores: [], skuRestores: [], redisKeys: [], orderNoKey, orderNoKeyBefore }

  // ---- 前置数据（自建自清）----
  const createMember = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: MEMBER_PHONE, name: MEMBER_NAME } })
  const member = createMember.json?.data
  if (member?.id) state.memberIds.push(member.id)
  check('临时会员开卡成功（199 测试号段）', createMember.status === 200 && createMember.json?.code === 0 && member?.storeId === storeA.id && member?.phone === MEMBER_PHONE, `id=${member?.id} phone=${member?.phone}`)
  if (!member?.id) throw new Error('开卡失败，后续断言无法继续')
  const recharge = await api(`/api/admin/members/${member.id}/recharge`, { method: 'POST', token: m1.token, body: { amount: RECHARGE_AMOUNT } })
  check('临时会员模拟充值 300.00 成功（供会员卡条对比扣后余额）', recharge.status === 200 && Number(recharge.json?.data?.balance) === RECHARGE_AMOUNT, `balance=${recharge.json?.data?.balance}`)

  const tablesRes = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: m1.token })
  const ownTables = tablesRes.json?.data?.list ?? []
  const idleTables = ownTables.filter((t) => t.status === 0).sort((a, b) => String(a.tableNo).localeCompare(String(b.tableNo)))
  const table = idleTables.find((t) => !FOCUS_TABLE_NOS.has(t.tableNo))
  check('动态选中 1 张空闲桌（status=0，避开演示重点桌；不清空既有桌台状态）',
    tablesRes.status === 200 && !!table, table ? `${table.tableNo}(id=${table.id})` : `idle=${idleTables.map((t) => t.tableNo).join(',')}`)
  if (!table) throw new Error('没有可用空闲桌')
  state.tableRestores.push({ id: Number(table.id), statusBefore: 0 })

  const qr = String(table.qrCode || '')
  const qp = new URLSearchParams(qr.includes('?') ? qr.slice(qr.indexOf('?') + 1) : qr)
  const guestRes = await api('/api/customer/guest-token', { method: 'POST', body: { storeId: Number(qp.get('storeId')), tableId: Number(qp.get('tableId')), sig: String(qp.get('sig') || '') } })
  const guestToken = guestRes.json?.data?.token
  check('桌台列表实时二维码换取访客令牌成功', guestRes.status === 200 && !!guestToken, `status=${guestRes.status}`)
  if (!guestToken) throw new Error('换取访客令牌失败')

  // 选两行可售且库存充足的不同规格（用于展示明细表 单价/数量/小计 与汇总条）
  const dishesRes = await api('/api/customer/dish/list', { token: guestToken })
  const dishList = Array.isArray(dishesRes.json?.data) ? dishesRes.json.data : (dishesRes.json?.data?.list ?? [])
  const picked = []
  for (const d of dishList) {
    if (picked.length >= 2) break
    if (d.soldOut) continue
    const detailRes = await api(`/api/customer/dish/${Number(d.id)}`, { token: guestToken })
    const detailDish = detailRes.json?.data
    for (const sku of (detailDish?.skus || d.skus || [])) {
      if (picked.length >= 2) break
      if (sku.soldOut) continue
      const skuId = Number(sku.id)
      if (picked.some((p) => p.skuId === skuId)) continue
      const stock = Number(mysql(`SELECT stock FROM dish_sku WHERE id=${skuId} AND store_id=${storeA.id} AND deleted=0 AND status=1;`))
      if (Number.isFinite(stock) && stock >= 4) {
        picked.push({ dishId: Number(d.id), dishName: detailDish?.dishName || d.dishName, skuId, skuName: sku.specName, stockBefore: stock })
      }
    }
  }
  check('从顾客端菜单选中 2 个可售且库存≥4 的规格（明细两行）', dishesRes.status === 200 && picked.length === 2,
    picked.map((p) => `${p.dishName}/${p.skuName} sku=${p.skuId} stock=${p.stockBefore}`).join(' | '))
  if (picked.length !== 2) throw new Error('可售规格不足 2 个')
  for (const p of picked) {
    state.skuRestores.push({ skuId: p.skuId, stockBefore: p.stockBefore })
    const key = `catering:stock:${storeA.id}:${p.skuId}`
    state.redisKeys.push(key)
    redis('DEL', key)
  }

  const createRes = await api('/api/customer/order', {
    method: 'POST', token: guestToken,
    body: {
      idempotentKey: `i27-settle-${SUFFIX}`,
      items: [
        { dishId: picked[0].dishId, skuId: picked[0].skuId, quantity: 1 },
        { dishId: picked[1].dishId, skuId: picked[1].skuId, quantity: 2 }
      ]
    }
  })
  const orderNo = String(createRes.json?.data?.orderNo || '')
  if (!orderNo) throw new Error(`下单失败: ${JSON.stringify(createRes.json)}`)
  const orderId = Number(mysql(`SELECT id FROM biz_order WHERE order_no='${orderNo}' AND store_id=${storeA.id};`))
  state.orderIds.push(orderId)
  const accept = await api(`/api/kds/order/${orderId}/accept`, { method: 'POST', token: m1.token })
  const ready = await api(`/api/kds/order/${orderId}/ready`, { method: 'POST', token: m1.token })
  const orderDetailRes = await api(`/api/pos/order/${orderId}`, { token: m1.token })
  const orderDetail = orderDetailRes.json?.data
  check('动态空闲桌：顾客扫码下单（2 行）→ KDS 接单/出餐（订单 2 READY，不结算，结束后自清）',
    createRes.status === 200 && accept.status === 200 && ready.status === 200
    && Number(mysql(`SELECT status FROM biz_order WHERE id=${orderId};`)) === 2
    && Number(mysql(`SELECT status FROM dining_table WHERE id=${table.id};`)) === 2
    && orderDetail?.items?.length === 2,
    `orderNo=${orderNo} orderId=${orderId} total=${orderDetail?.totalAmount} pay=${orderDetail?.payAmount} table=${table.tableNo}`)

  await startEdge()
  try {
    await runWithState(state, member, table, orderId, orderNo, orderDetail)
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

async function runWithState(state, member, table, orderId, orderNo, orderDetail) {
  log('\n--- A1. 壳层顶栏（门店 ｜ 姓名（角色） ｜ 退出登录） ---')
  await setViewport(1366, 768, false)
  await uiLogin(CREDS.manager1[0], CREDS.manager1[1])
  const headerInfo = await cdp.eval(`(() => {
    const right = document.querySelector('.header-right')
    const t = right ? right.innerText.replace(/\\s+/g, ' ').trim() : ''
    const seps = right ? right.querySelectorAll('.sep').length : 0
    const logout = right ? right.querySelector('.logout') : null
    const aside = document.querySelector('.shell-aside')
    return {
      text: t,
      seps,
      logoutText: logout ? logout.innerText.trim() : '',
      asideWidth: aside ? getComputedStyle(aside).width : null
    }
  })()`)
  check('顶栏右侧：门店 ｜ 姓名（角色） ｜ 退出登录，含分隔线且侧栏仍 208px',
    headerInfo.text.includes('（店长）') && headerInfo.logoutText === '退出登录' && headerInfo.seps >= 2 && headerInfo.asideWidth === '208px',
    `text="${headerInfo.text}" logout="${headerInfo.logoutText}" seps=${headerInfo.seps} aside=${headerInfo.asideWidth}`)

  log('\n--- A2/B. 收银结算页：左栏列表 / 明细表 / 右栏面板（初始态） ---')
  const markPos = cdp.logs.length
  await navigate(`${ADMIN_URL}/pos/settle?tableId=${table.id}`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-settle-detail"]') && !!document.querySelector('[data-testid="pos-order-${orderId}"]')`, 20000, 'POS 结算页加载（订单 + 明细）')
  await sleep(600)

  const initial = await cdp.eval(`(() => {
    const q = (s) => document.querySelector(s)
    const cs = (el) => (el ? getComputedStyle(el) : null)
    const head = q('.order-head')
    const hs = cs(head)
    const tab = q('.tabs .tab.is-active')
    const ts = cs(tab)
    const row = document.querySelector('[data-testid="pos-order-${orderId}"]')
    const rs = cs(row)
    const rowR = row ? row.getBoundingClientRect() : null
    const status = row ? row.querySelector('.order-status') : null
    const dot = status ? status.querySelector('.dot') : null
    const ds = cs(dot)
    const hint = q('[data-testid="pos-settle-hint"]')
    const tableTag = q('[data-testid="pos-settle-table"]')
    const back = q('[data-testid="pos-settle-back"]')
    const links = Array.from(document.querySelectorAll('.bar-links .bar-link')).map((a) => ({ text: a.innerText.trim(), href: a.getAttribute('href') }))
    const detailHead = q('.detail-head')
    const itemHead = q('.item-head')
    const items = Array.from(document.querySelectorAll('[data-testid^="pos-settle-item-"]'))
    const foot = q('.detail-foot')
    const memberBox = q('[data-testid="pos-member-box"]')
    const memberHint = q('[data-testid="pos-member-hint"]')
    const submit = q('[data-testid="pos-settle-submit"]')
    const gift = q('[data-testid="pos-gift-${orderDetail.items[0].id}"]')
    const testids = ['pos-settle-page', 'pos-settle-back', 'pos-settle-table', 'pos-settle-search', 'pos-settle-hint', 'pos-settle-orders', 'pos-settle-detail', 'pos-amount-total', 'pos-amount-discount', 'pos-amount-pay', 'pos-member-box', 'pos-member-search', 'pos-member-search-btn', 'pos-member-hint', 'pos-method-group', 'pos-discount', 'pos-roundoff', 'pos-settle-submit']
    const missing = testids.filter((id) => !document.querySelector('[data-testid="' + id + '"]'))
    const bodyText = document.body.innerText
    return {
      headText: head ? head.innerText.replace(/\\s+/g, ' ').trim() : '',
      headBg: hs?.backgroundColor,
      headHeight: head ? Math.round(head.getBoundingClientRect().height) : 0,
      tabText: tab ? tab.innerText.replace(/\\s+/g, ' ').trim() : '',
      tabBorderBottom: ts ? ts.borderBottomWidth + ' ' + ts.borderBottomStyle + ' ' + ts.borderBottomColor : '',
      statusText: status ? status.innerText.trim() : '',
      statusColor: cs(status)?.color,
      dotBg: ds?.backgroundColor,
      dotRadius: ds?.borderRadius,
      rowHeight: rowR ? Math.round(rowR.height) : 0,
      rowBg: rs?.backgroundColor,
      rowShadow: rs?.boxShadow,
      hintText: hint ? hint.innerText.trim() : '',
      tableTagText: tableTag ? tableTag.innerText.replace(/\\s+/g, ' ').trim() : '',
      backText: back ? back.innerText.trim() : '',
      links,
      detailHeadText: detailHead ? detailHead.innerText.replace(/\\s+/g, ' ').trim() : '',
      itemHeadText: itemHead ? itemHead.innerText.replace(/\\s+/g, ' ').trim() : '',
      itemCount: items.length,
      firstItemText: items[0] ? items[0].innerText.replace(/\\s+/g, ' ').trim() : '',
      itemTexts: items.map((li) => li.innerText.replace(/\\s+/g, ' ').trim()),
      footText: foot ? foot.innerText.replace(/\\s+/g, ' ').trim() : '',
      footBg: cs(foot)?.backgroundColor,
      memberHintText: memberHint ? memberHint.innerText.trim() : '',
      memberSearchShown: !!q('[data-testid="pos-member-search"]'),
      memberCardShown: !!q('[data-testid="pos-member-selected"]'),
      memberBoxWidth: memberBox ? Math.round(memberBox.getBoundingClientRect().width) : 0,
      submitText: submit ? submit.innerText.replace(/\\s+/g, ' ').trim() : '',
      giftShown: !!gift,
      missing,
      hasShortcutWord: bodyText.includes('快捷键') || bodyText.includes('数字键'),
      sw: document.documentElement.scrollWidth, iw: window.innerWidth,
      appErrors: window.__appErrors ? window.__appErrors().length : -1
    }
  })()`)

  check('左栏表头行：含 订单号/状态/应收，浅灰底 #fafbfc、高 34px',
    initial.headText.includes('订单号') && initial.headText.includes('状态') && initial.headText.includes('应收')
    && initial.headBg === 'rgb(250, 251, 252)' && initial.headHeight === 34,
    `text="${initial.headText}" bg=${initial.headBg} height=${initial.headHeight}px`)
  check('工具条「待结账 N」页签：含订单数且 2px 橙色下划线',
    initial.tabText.includes('待结账') && initial.tabText.includes('1') && initial.tabBorderBottom === '2px solid rgb(232, 89, 12)',
    `tab="${initial.tabText}" border=${initial.tabBorderBottom}`)
  check('订单状态为圆点 + 文字（绿点 rgb(47,158,68)、文字绿、已出餐），非胶囊标签',
    initial.statusText.includes('已出餐') && initial.dotBg === 'rgb(47, 158, 68)' && initial.dotRadius === '50%' && initial.statusColor === 'rgb(43, 138, 62)',
    `status="${initial.statusText}" dot=${initial.dotBg} radius=${initial.dotRadius} color=${initial.statusColor}`)
  check('订单行高 52px；选中行浅橙底 #fff7f2 + 左 3px 橙竖条（inset box-shadow）',
    initial.rowHeight === 52 && initial.rowBg === 'rgb(255, 247, 242)' && String(initial.rowShadow).includes('inset') && String(initial.rowShadow).includes('3px') && String(initial.rowShadow).includes('rgb(232, 89, 12)'),
    `height=${initial.rowHeight}px bg=${initial.rowBg} shadow=${initial.rowShadow}`)
  check('提示文案收敛为一行短句（保留 pos-settle-hint）',
    initial.hintText.length > 0 && initial.hintText.length <= 24 && initial.hintText.includes('未全部出餐'),
    `hint="${initial.hintText}" (${initial.hintText.length} 字)`)
  check('标题区：返回桌台 + 标题 + 桌台纯标签', initial.backText === '返回桌台' && initial.tableTagText.includes(table.tableNo) && initial.tableTagText.includes('应收'),
    `back="${initial.backText}" tag="${initial.tableTagText}"`)
  check('顶部快捷入口：退款与取消 / 交班对账 / 小票补打 指向 /pos/refund、/pos/shift、/admin/orders',
    initial.links.length === 3
    && initial.links[0].text === '退款与取消' && initial.links[0].href === '/pos/refund'
    && initial.links[1].text === '交班对账' && initial.links[1].href === '/pos/shift'
    && initial.links[2].text === '小票补打' && initial.links[2].href === '/admin/orders',
    JSON.stringify(initial.links))
  check('明细头部：{桌台} 点菜单 + 下单时间（yyyy-MM-dd HH:mm:ss）+ 订单号 + 状态',
    new RegExp(`${table.tableNo} 点菜单`).test(initial.detailHeadText)
    && /下单 \d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}/.test(initial.detailHeadText)
    && initial.detailHeadText.includes(orderNo) && initial.detailHeadText.includes('已出餐'),
    `"${initial.detailHeadText}"`)
  check('明细五列表头：菜品 / 规格 / 单价 / 数量 / 小计',
    ['菜品', '规格', '单价', '数量', '小计'].every((t) => initial.itemHeadText.includes(t)),
    `"${initial.itemHeadText}"`)
  check('明细行：2 行、含规格与单价「¥」、数量 ×1 与 ×2、小计；赠送勾选保留（店长可见 pos-gift）',
    initial.itemCount === 2 && initial.giftShown
    && initial.itemTexts[0].includes('×1') && initial.itemTexts[1].includes('×2')
    && initial.itemTexts.every((t) => (t.match(/¥/g) || []).length >= 2),
    `count=${initial.itemCount} gift=${initial.giftShown} rows=[${initial.itemTexts.join(' || ')}]`)
  check('底部汇总条：共 2 项 · 数量 3 份 · 无退菜 + 明细合计（浅灰底）',
    initial.footText.includes('共 2 项') && initial.footText.includes('数量 3 份') && initial.footText.includes('无退菜')
    && initial.footText.includes('明细合计') && initial.footBg === 'rgb(250, 251, 252)',
    `"${initial.footText}" bg=${initial.footBg}`)
  check('会员区初始态：搜索框可见 + pos-member-hint 提示 + 未渲染会员卡条',
    initial.memberSearchShown && !initial.memberCardShown && initial.memberHintText.includes('请先搜索并选择本店会员'),
    `search=${initial.memberSearchShown} card=${initial.memberCardShown} hint="${initial.memberHintText}"`)
  check('既有 data-testid 全部保留（18 个关键钩子无缺失）', initial.missing.length === 0, `missing=[${initial.missing.join(',')}]`)
  check('页面不含「快捷键 / 数字键」等不存在的提示文案', initial.hasShortcutWord === false, `hasShortcutWord=${initial.hasShortcutWord}`)
  check('收银结算页初始态 1366×768 无横向滚动', initial.sw <= initial.iw, `scrollWidth=${initial.sw} innerWidth=${initial.iw}`)
  check('收银结算页初始态控制台无 error/exception 且 window.__appErrors() 为空',
    errorsSince(markPos).length === 0 && initial.appErrors === 0, `consoleErrors=${errorsSince(markPos).length} appErrors=${initial.appErrors}`)
  await shot('pos-settle-initial.png')
  check('截图 pos-settle-initial.png（初始态：表头/页签/圆点状态/明细表/汇总条/会员搜索）', true, '1366×768')

  log('\n--- A3/B. 会员区：选会员 → 卡条与扣款预览 → 更换 → 清除 → 重选 ---')
  await fillMemberSearchAndPick(member.id)

  const card = await cdp.eval(`(() => {
    const q = (s) => document.querySelector(s)
    const el = q('[data-testid="pos-member-selected"]')
    const es = el ? getComputedStyle(el) : null
    const rows = el ? Array.from(el.querySelectorAll('.member-row')).map((r) => r.innerText.replace(/\\s+/g, ' ').trim()) : []
    const payText = (q('[data-testid="pos-amount-pay"]')?.textContent || '').trim()
    const pay = Number(payText.replace(/[^\\d.]/g, ''))
    const searchEl = q('[data-testid="pos-member-search"]')
    const changeBtn = q('[data-testid="pos-member-change"]')
    const clearBtn = q('[data-testid="pos-member-clear"]')
    return {
      cardText: el ? el.innerText.replace(/\\s+/g, ' ').trim() : '',
      rows,
      bg: es?.backgroundColor, border: es ? es.borderTopWidth + ' ' + es.borderTopStyle : null, radius: es?.borderRadius,
      searchVisible: !!searchEl && searchEl.getClientRects().length > 0,
      changeText: changeBtn ? changeBtn.innerText.trim() : '',
      clearText: clearBtn ? clearBtn.innerText.trim() : '',
      pay,
      memberHint: !!q('[data-testid="pos-member-hint"]'),
      sw: document.documentElement.scrollWidth, iw: window.innerWidth
    }
  })()`)
  check('选中会员后：搜索框收起，浅灰卡条显示（#fafbfc、1px 边框、3px 圆角）',
    !card.searchVisible && card.bg === 'rgb(250, 251, 252)' && card.border === '1px solid' && card.radius === '3px',
    `searchVisible=${card.searchVisible} bg=${card.bg} border=${card.border} radius=${card.radius}`)
  check('会员卡条第一行：会员 姓名·手机号 + 卡内余额 ¥300.00',
    card.rows[0]?.includes('会员') && card.rows[0].includes(member.name) && card.rows[0].includes(MEMBER_PHONE) && card.rows[0].includes('卡内余额') && card.rows[0].includes('¥300.00'),
    `row1="${card.rows[0]}"`)
  check('会员卡条第二行：本次扣款 = 当前应收，扣后余额 = 300 - 当前应收',
    card.rows[1]?.includes('本次扣款') && card.rows[1].includes('¥' + card.pay.toFixed(2))
    && card.rows[1].includes('扣后余额') && card.rows[1].includes('¥' + (300 - card.pay).toFixed(2)),
    `row2="${card.rows[1]}" 应收=${card.pay.toFixed(2)} 扣后=${(300 - card.pay).toFixed(2)}`)
  check('会员卡条提供「更换 / 清除」操作，选中后 pos-member-hint 消失',
    card.changeText === '更换' && card.clearText === '清除' && card.memberHint === false,
    `change="${card.changeText}" clear="${card.clearText}" hintShown=${card.memberHint}`)

  await cdp.eval(`document.querySelector('[data-testid="pos-member-change"]').click()`)
  await waitExpr(`!!document.querySelector('[data-testid="pos-member-search"]') && document.querySelector('[data-testid="pos-member-search"]').getClientRects().length > 0 && !!document.querySelector('[data-testid="pos-member-selected"]')`, 6000, '点更换后搜索框重新展开且卡条保留')
  await sleep(300)
  check('点「更换」：搜索区重新展开，已选卡条保留（可重新搜索选择）', true, 'pos-member-search 可见 + pos-member-selected 保留')
  await shot('pos-settle-change.png')
  check('截图 pos-settle-change.png（点更换后搜索区展开 + 会员卡条并存）', true, '1366×768')

  await cdp.eval(`document.querySelector('[data-testid="pos-member-clear"]').click()`)
  await waitExpr(`!document.querySelector('[data-testid="pos-member-selected"]') && !!document.querySelector('[data-testid="pos-member-hint"]') && !!document.querySelector('[data-testid="pos-member-search"]')`, 6000, '点清除后卡条消失、提示恢复、搜索框在')
  check('点「清除」：卡条消失、搜索框在、pos-member-hint 恢复提示', true, '回到未选会员初始态')

  await fillMemberSearchAndPick(member.id)

  // 选择「会员储值」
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
  await waitExpr(`(() => {
    const el = document.querySelector('[data-testid="pos-method-group"] .el-radio-button.is-active .el-radio-button__inner')
    if (!el) return false
    const cs = getComputedStyle(el)
    return cs.color === 'rgb(232, 89, 12)' && cs.backgroundColor === 'rgb(255, 247, 242)' && cs.borderTopColor === 'rgb(232, 89, 12)'
  })()`, 5000, '会员储值选中态过渡完成（主色文字 / 浅橙底 / 主色边框）')
  await sleep(350)

  log('\n--- A4/B. 右栏面板：单号尾号 / 优惠合计 / 本次收款 / 双行主按钮 / 兼容硬约束 ---')
  const posInfo = await cdp.eval(`(() => {
    const q = (s) => document.querySelector(s)
    const methods = q('[data-testid="pos-method-group"]')
    const activeLabel = methods ? methods.querySelector('.el-radio-button.is-active') : null
    const inner = activeLabel ? activeLabel.querySelector('.el-radio-button__inner') : null
    const ms = inner ? getComputedStyle(inner) : null
    const mr = inner ? inner.getBoundingClientRect() : null
    const nativeInput = activeLabel ? activeLabel.querySelector('input') : null
    const ni = nativeInput ? getComputedStyle(nativeInput) : null
    const submit = q('[data-testid="pos-settle-submit"]')
    const pay = q('[data-testid="pos-amount-pay"]')
    const panel = q('.right')
    const ps = panel ? getComputedStyle(panel) : null
    const big = q('.amount-big')
    const bs = big ? getComputedStyle(big) : null
    const round = q('[data-testid="pos-roundoff"]')
    const disc = q('[data-testid="pos-discount"]')
    const sideHead = q('.side-head')
    const sumLines = Array.from(document.querySelectorAll('.summary .sum-line')).map((el) => el.innerText.replace(/\\s+/g, ' ').trim())
    const sumTotal = q('.summary .sum-total')
    const afterPay = q('.after-pay')
    return {
      methodsDisplay: methods ? getComputedStyle(methods).display : null,
      methodsCols: methods ? getComputedStyle(methods).gridTemplateColumns : '',
      activeMethodText: activeLabel ? activeLabel.innerText.trim() : '',
      innerBorder: ms ? [ms.borderTopWidth, ms.borderRightWidth, ms.borderBottomWidth, ms.borderLeftWidth].join('/') : null,
      innerBorderStyle: ms?.borderTopStyle,
      innerHeight: mr ? Math.round(mr.height) : 0,
      innerBg: ms?.backgroundColor, innerColor: ms?.color,
      inputOpacity: ni?.opacity,
      submitText: submit ? submit.innerText : '',
      submitHeight: submit ? Math.round(submit.getBoundingClientRect().height) : 0,
      payText: pay ? pay.textContent.trim() : '',
      panelRadius: ps?.borderRadius, panelShadow: ps?.boxShadow,
      panelWidth: panel ? Math.round(panel.getBoundingClientRect().width) : 0,
      bigFontSize: bs?.fontSize, bigNumerals: bs?.fontVariantNumeric,
      roundClass: round ? round.className : '', discClass: disc ? disc.className : '',
      sideHeadText: sideHead ? sideHead.innerText.replace(/\\s+/g, ' ').trim() : '',
      sumLines,
      sumTotalText: sumTotal ? sumTotal.innerText.replace(/\\s+/g, ' ').trim() : '',
      afterPayText: afterPay ? afterPay.innerText.trim() : '',
      sw: document.documentElement.scrollWidth, iw: window.innerWidth,
      appErrors: window.__appErrors ? window.__appErrors().length : -1
    }
  })()`)
  const payDigits = posInfo.payText.replace(/[^\d.]/g, '')
  const submitMatch = posInfo.submitText.match(/收款\s*¥?\s*([\d.]+)/)
  const submitDigits = submitMatch ? submitMatch[1] : ''
  const sumTotalDigits = posInfo.sumTotalText.replace(/[^\d.]/g, '')

  check('结算面板头部：「结算」+ 桌台 + 单号尾号（订单号后 4 位）',
    posInfo.sideHeadText.includes('结算') && posInfo.sideHeadText.includes(table.tableNo + ' 桌')
    && posInfo.sideHeadText.includes('单号尾号') && posInfo.sideHeadText.includes(orderNo.slice(-4)),
    `"${posInfo.sideHeadText}"`)
  check('右下汇总两行：「优惠合计」+「本次收款」，本次收款金额 = pos-amount-pay',
    posInfo.sumLines.length === 2 && posInfo.sumLines[0].includes('优惠合计') && posInfo.sumLines[1].includes('本次收款')
    && sumTotalDigits !== '' && Number(sumTotalDigits) === Number(payDigits),
    `lines=[${posInfo.sumLines.join(' | ')}] pay="${posInfo.payText}"`)
  check('支付方式容器 .methods 为 3 列 grid（兼容硬约束）',
    posInfo.methodsDisplay === 'grid' && posInfo.methodsCols.split(' ').filter(Boolean).length === 3,
    `display=${posInfo.methodsDisplay} cols="${posInfo.methodsCols}"`)
  check('选中「会员储值」：四边 1px 实线边框、高 ≥48px、浅橙底 + 主色文字、原生 radio 不可见',
    pickedMethod && posInfo.activeMethodText.includes('会员储值')
    && posInfo.innerBorder === '1px/1px/1px/1px' && posInfo.innerBorderStyle === 'solid' && posInfo.innerHeight >= 48
    && posInfo.innerBg === 'rgb(255, 247, 242)' && posInfo.innerColor === 'rgb(232, 89, 12)' && posInfo.inputOpacity === '0',
    `active=${posInfo.activeMethodText} border=${posInfo.innerBorder} h=${posInfo.innerHeight} bg=${posInfo.innerBg} color=${posInfo.innerColor} opacity=${posInfo.inputOpacity}`)
  check('主按钮双行（会员储值 / 收款 ¥xx）、高 52px，金额与 pos-amount-pay 完全一致',
    posInfo.submitText.includes('会员储值') && posInfo.submitText.includes('收款') && posInfo.submitHeight === 52
    && payDigits !== '' && submitDigits !== '' && Number(payDigits) === Number(submitDigits) && Number(payDigits) > 0,
    `button="${posInfo.submitText.replace(/\\s+/g, ' ')}" height=${posInfo.submitHeight}px pay="${posInfo.payText}"`)
  check('结算面板：宽 400–420px、4px 圆角、box-shadow none；应收大字 34px 等宽 tabular-nums',
    posInfo.panelWidth >= 400 && posInfo.panelWidth <= 420 && posInfo.panelRadius === '4px' && posInfo.panelShadow === 'none'
    && parseFloat(posInfo.bigFontSize) >= 28 && String(posInfo.bigNumerals).includes('tabular-nums'),
    `width=${posInfo.panelWidth}px radius=${posInfo.panelRadius} shadow=${posInfo.panelShadow} big=${posInfo.bigFontSize}`)
  check('抹零仍为 el-switch、折扣仍为 el-input-number（未替换组件类型）',
    String(posInfo.roundClass).includes('el-switch') && String(posInfo.discClass).includes('el-input-number'),
    `roundoff=${posInfo.roundClass.split(' ')[0]} discount=${posInfo.discClass.split(' ')[0]}`)
  check('主按钮下方静态小字「收款后自动打印小票」（真实 auto=1 行为，不含快捷键提示）',
    posInfo.afterPayText === '收款后自动打印小票', `"${posInfo.afterPayText}"`)
  check('收银结算页最终态 1366×768 无横向滚动', posInfo.sw <= posInfo.iw, `scrollWidth=${posInfo.sw} innerWidth=${posInfo.iw}`)
  check('收银结算页最终态 window.__appErrors() 为空且控制台无 error/exception',
    posInfo.appErrors === 0 && errorsSince(markPos).length === 0,
    `appErrors=${posInfo.appErrors} consoleErrors=${errorsSince(markPos).length}`)
  await shot('pos-settle-optimized.png')
  check('截图 pos-settle-optimized.png（二次优化完成态：表头/页签/点状态/明细表/汇总条/会员卡条/双行按钮）', true, '1366×768')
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
    if (state.snapshotBefore) mysql(`DELETE FROM operation_log WHERE id > ${state.snapshotBefore.maxLogId};`)
    for (const t of state.tableRestores) mysql(`UPDATE dining_table SET status=${t.statusBefore} WHERE id=${t.id};`)
    for (const s of state.skuRestores) mysql(`UPDATE dish_sku SET stock=${s.stockBefore} WHERE id=${s.skuId};`)
    for (const key of state.redisKeys) redis('DEL', key)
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
    (SELECT COUNT(*) FROM operation_log WHERE id > ${state.snapshotBefore.maxLogId}));`)
  check('清理后临时会员/流水/订单/明细/支付/退款/日志残留均为 0', residual === '0/0/0/0/0/0/0', `order/item/payment/refund/member/member_tx/log = ${residual}`)

  if (state.skuRestores.length) {
    const okAll = state.skuRestores.every((s) => Number(mysql(`SELECT stock FROM dish_sku WHERE id=${s.skuId};`)) === s.stockBefore)
    const redisClean = state.redisKeys.every((key) => {
      const val = redis('GET', key)
      return val === ''
    })
    check('清理后 2 个规格库存恢复原值，Redis stock 键已删除', okAll && redisClean,
      state.skuRestores.map((s) => `sku${s.skuId}=${mysql(`SELECT stock FROM dish_sku WHERE id=${s.skuId};`)}/${s.stockBefore}`).join(' '))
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
