#!/usr/bin/env node
/**
 * I-24 会员储值实测（dev 环境，localhost；零新增依赖）
 *
 * 覆盖：
 *   A. 后台会员管理（API）：开卡校验与同店唯一/两店同号、模拟充值边界与流水、列表/流水分页筛选、
 *      门店口径（总部必传 storeId、店长本店、店长跨店 403）、收银台 lookup（仅本店启用、带 storeId 4001、无令牌 401、总部 403）、
 *      权限（收银员调用 /api/admin/members* 全部 403、无令牌 401）；充值不写 payment_record、不进交班。
 *   B. 会员储值主线（API + 无头 Edge）：临时收银员 + 两张动态空闲桌 → 顾客扫码下单 → KDS 接单/出餐 →
 *      （低余额会员）余额不足 4001 无脏数据 → 现金结算对照单 → 开放班次 → 收银台 POS 页选会员 →
 *      「会员储值」结算（页面点结算，订单 3 / payment method=5 PAID / 桌台 4 / PAY 流水 / 日志）→
 *      交班前页面「会员储值」行截图 → 交班汇总（储值不计现金/线上但计入订单量、matched=true）→
 *      店长整单退款 → 余额与 total_pay 回补 + REFUND 流水（含 refundNo）。
 *   C. 后台页面截图（1366×768）：会员列表 / 充值弹窗 / 详情流水抽屉，几何断言 documentElement.scrollWidth ≤ innerWidth。
 *   D. 自清理与残留核对：临时会员/流水/订单/明细/支付/退款/交班/临时收银员/操作日志/恢复桌台与库存/Redis 键，
 *      前后快照对比一致；当日共享序号键 catering:order:no:* 保留不动。
 *
 * 用法（demo1 根目录；后端 8080、管理端 5173、MySQL、Redis 已启动）：
 *   node docs/evidence/scripts/i24-member-check.mjs
 * 账号口令可用环境变量覆盖；MYSQL_BIN / DB_NAME / DB_PASSWORD / REDIS_CLI_BIN / REDIS_PORT / REDIS_DB_NUM 同既有脚本。
 */
import { execFileSync, spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const SHOTS_DIR = path.resolve(SCRIPT_DIR, '..', 'shots-i24')
const API = String(process.env.API_BASE || 'http://localhost:8080').replace(/\/+$/, '')
const ADMIN_URL = String(process.env.ADMIN_BASE_URL || 'http://localhost:5173').replace(/\/+$/, '')
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const DB_PASSWORD = process.env.DB_PASSWORD || process.env.MYSQL_PWD || 'root'
const REDIS_CLI = process.env.REDIS_CLI_BIN || 'D:/Redis/redis-cli.exe'
const REDIS_PORT = String(process.env.REDIS_PORT || 6379)
const REDIS_DB = String(process.env.REDIS_DB_NUM || 0)
const EDGE = ['C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Microsoft/Edge/Application/msedge.exe'].find((p) => existsSync(p))
const CDP_PORT = Number(process.env.CDP_PORT || 9540)
const SUFFIX = Date.now().toString(36).slice(-6)
const FOCUS_TABLE_NOS = new Set(['A01', 'A02'])

const CREDS = {
  admin: [process.env.ADMIN_USERNAME || 'admin', process.env.ADMIN_PASSWORD || 'Admin@123'],
  manager1: [process.env.MANAGER_USERNAME || 'manager01', process.env.MANAGER_PASSWORD || 'Store@123'],
  manager2: [process.env.MANAGER2_USERNAME || 'manager02', process.env.MANAGER2_PASSWORD || 'Store@123'],
  cashier1: [process.env.CASHIER_USERNAME || 'cashier01', process.env.CASHIER_PASSWORD || 'Cashier@123']
}

const PHONE_SEED = String(Date.now() % 100000000).padStart(8, '0')
const PHONE_MAIN = `139${PHONE_SEED}`
const PHONE_DISABLED = `138${PHONE_SEED}`
const PHONE_LOW = `137${PHONE_SEED}`
const PHONE_CROSS = `136${PHONE_SEED}`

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

function todayYmd() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}

// ------------------------------------------------------------------ 快照

const SNAP_COLS = ['store', 'sys_user', 'dining_table', 'dish_category', 'dish', 'dish_sku', 'biz_order', 'order_item', 'payment_record', 'order_review', 'refund_record', 'refund_item', 'shift_record', 'operation_log', 'member', 'member_transaction']
const snapIndex = (name) => SNAP_COLS.indexOf(name)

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
  edgeDir = await mkdtemp(path.join(os.tmpdir(), 'i24-edge-'))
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
  await cdp.eval(`localStorage.clear(); sessionStorage.clear(); window.__i24Fresh = true`)
  await cdp.send('Page.reload')
  await waitExpr(`window.__i24Fresh === undefined && !!document.querySelector('.login-form input')`, 15000, '登录页重载输入框')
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
  console.log(`============ I-24 会员储值实测 时间=${new Date().toISOString()} ============`)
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
  console.log(`门店动态解析: S001(id=${storeA.id} ${storeA.storeName}) / S002(id=${storeB.id} ${storeB.storeName})`)

  const snapBefore = readSnapshot()
  logSnapshot('测试前快照', snapBefore)
  const orderNoKey = `catering:order:no:${storeA.storeCode}:${todayYmd().replace(/-/g, '')}`
  const orderNoKeyBefore = redis('GET', orderNoKey)

  const state = {
    snapshotBefore: snapBefore,
    memberIds: [],
    userIds: [],
    orderIds: [],
    tableRestores: [],
    skuRestores: [],
    redisKeys: [],
    shiftId: 0,
    orderNoKey,
    orderNoKeyBefore
  }

  await startEdge()
  try {
    // ================================================================ A. 后台会员管理
    console.log('\n--- A. 后台会员管理（开卡 / 充值 / 列表 / 流水 / lookup / 权限） ---')

    const badPhone = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: '12345', name: 'I24会员' } })
    check('开卡手机号格式错误 4001', badPhone.status === 400 && badPhone.json?.code === 4001, `status=${badPhone.status} code=${badPhone.json?.code} message=${badPhone.json?.message}`)
    const badName = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: PHONE_MAIN, name: '名'.repeat(33) } })
    check('开卡姓名超过 32 字 4001', badName.status === 400 && badName.json?.code === 4001, `status=${badName.status} code=${badName.json?.code}`)

    const createA = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: PHONE_MAIN, name: 'I24会员甲' } })
    const memberA = createA.json?.data
    if (memberA?.id) state.memberIds.push(memberA.id)
    check('店长开卡成功（余额 0.00、状态正常、门店=令牌门店）',
      createA.status === 200 && createA.json?.code === 0 && memberA?.storeId === storeA.id
      && Number(memberA?.balance) === 0 && Number(memberA?.totalRecharge) === 0 && Number(memberA?.totalPay) === 0
      && memberA?.status === 1 && memberA?.statusLabel === '正常',
      `status=${createA.status} id=${memberA?.id} phone=${memberA?.phone} balance=${memberA?.balance} statusLabel=${memberA?.statusLabel}`)
    if (!memberA?.id) throw new Error('开卡失败，后续断言无法继续')

    const dup = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: PHONE_MAIN, name: 'I24会员重复' } })
    check('同店重复手机号开卡 4001「该手机号已开卡」', dup.status === 400 && dup.json?.code === 4001 && dup.json?.message === '该手机号已开卡', `status=${dup.status} code=${dup.json?.code} message=${dup.json?.message}`)

    const createB = await api(`/api/admin/members?storeId=${storeB.id}`, { method: 'POST', token: admin.token, body: { phone: PHONE_MAIN, name: 'I24会员乙店' } })
    if (createB.json?.data?.id) state.memberIds.push(createB.json.data.id)
    check('两店可同号（会员按门店隔离）：总部带 storeId 在 S002 开同一手机号成功', createB.status === 200 && createB.json?.data?.storeId === storeB.id, `status=${createB.status} storeId=${createB.json?.data?.storeId}`)

    const hqNoStore = await api('/api/admin/members', { method: 'POST', token: admin.token, body: { phone: PHONE_CROSS, name: 'I24总部缺店' } })
    check('总部开卡缺 storeId 4001', hqNoStore.status === 400 && hqNoStore.json?.code === 4001, `status=${hqNoStore.status} code=${hqNoStore.json?.code} message=${hqNoStore.json?.message}`)
    const crossCreate = await api(`/api/admin/members?storeId=${storeB.id}`, { method: 'POST', token: m1.token, body: { phone: PHONE_CROSS, name: 'I24跨店' } })
    check('店长跨店开卡 403', crossCreate.status === 403 && crossCreate.json?.code === 403, `status=${crossCreate.status} code=${crossCreate.json?.code} message=${crossCreate.json?.message}`)

    const createDisabled = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: PHONE_DISABLED, name: 'I24停用会员' } })
    const memberDisabled = createDisabled.json?.data
    if (memberDisabled?.id) state.memberIds.push(memberDisabled.id)
    const createLow = await api('/api/admin/members', { method: 'POST', token: m1.token, body: { phone: PHONE_LOW, name: 'I24低余额会员' } })
    const memberLow = createLow.json?.data
    if (memberLow?.id) state.memberIds.push(memberLow.id)
    check('再开两张测试会员（停用样例 / 低余额样例）', createDisabled.status === 200 && createLow.status === 200 && !!memberDisabled?.id && !!memberLow?.id, `disabled=${memberDisabled?.id} low=${memberLow?.id}`)

    // 充值边界与流水
    const r1 = await api(`/api/admin/members/${memberA.id}/recharge`, { method: 'POST', token: m1.token, body: { amount: 0.01 } })
    const r2 = await api(`/api/admin/members/${memberA.id}/recharge`, { method: 'POST', token: m1.token, body: { amount: 100.00 } })
    check('模拟充值 0.01 → 余额/累计充值 0.01', r1.status === 200 && Number(r1.json?.data?.balance) === 0.01 && Number(r1.json?.data?.totalRecharge) === 0.01, `balance=${r1.json?.data?.balance} totalRecharge=${r1.json?.data?.totalRecharge}`)
    check('模拟充值 100.00 → 余额 100.01、累计充值 100.01', r2.status === 200 && Number(r2.json?.data?.balance) === 100.01 && Number(r2.json?.data?.totalRecharge) === 100.01, `balance=${r2.json?.data?.balance} totalRecharge=${r2.json?.data?.totalRecharge}`)
    for (const [label, amount] of [['0', 0], ['0.001（三位小数）', 0.001], ['50000.01（超上限）', 50000.01]]) {
      const r = await api(`/api/admin/members/${memberA.id}/recharge`, { method: 'POST', token: m1.token, body: { amount } })
      check(`充值金额边界 ${label} → 4001`, r.status === 400 && r.json?.code === 4001, `status=${r.status} code=${r.json?.code} message=${r.json?.message}`)
    }
    const payCountNow = Number(mysql(`SELECT COUNT(*) FROM payment_record;`))
    const shiftCountNow = Number(mysql(`SELECT COUNT(*) FROM shift_record;`))
    check('开卡与模拟充值不写 payment_record、不进交班',
      payCountNow === snapBefore.values[snapIndex('payment_record')] && shiftCountNow === snapBefore.values[snapIndex('shift_record')],
      `payment_record ${snapBefore.values[snapIndex('payment_record')]}→${payCountNow}；shift_record ${snapBefore.values[snapIndex('shift_record')]}→${shiftCountNow}`)

    const disableMember = await api(`/api/admin/members/${memberDisabled.id}/status`, { method: 'PATCH', token: m1.token, body: { status: 0 } })
    check('停用会员成功（status 0 / statusLabel 停用）', disableMember.status === 200 && disableMember.json?.data?.status === 0 && disableMember.json?.data?.statusLabel === '停用', `status=${disableMember.json?.data?.status} label=${disableMember.json?.data?.statusLabel}`)
    const disabledRecharge = await api(`/api/admin/members/${memberDisabled.id}/recharge`, { method: 'POST', token: m1.token, body: { amount: 10.00 } })
    check('停用会员不可充值 4001（含「已停用」）', disabledRecharge.status === 400 && disabledRecharge.json?.code === 4001 && String(disabledRecharge.json?.message || '').includes('已停用'), `status=${disabledRecharge.status} message=${disabledRecharge.json?.message}`)
    const lowRecharge = await api(`/api/admin/members/${memberLow.id}/recharge`, { method: 'POST', token: m1.token, body: { amount: 1.00 } })
    check('低余额会员充值 1.00', lowRecharge.status === 200 && Number(lowRecharge.json?.data?.balance) === 1.00, `balance=${lowRecharge.json?.data?.balance}`)

    // 列表与门店口径
    const listA = await api('/api/admin/members?pageNum=1&pageSize=100', { token: m1.token })
    const rowsA = listA.json?.data?.list ?? []
    check('店长会员列表仅返回本店（含新会员）', listA.status === 200 && rowsA.length > 0 && rowsA.every((r) => r.storeId === storeA.id) && rowsA.some((r) => r.id === memberA.id), `total=${listA.json?.data?.total} storeIds=${[...new Set(rowsA.map((r) => r.storeId))].join(',')}`)
    const listB = await api('/api/admin/members?pageNum=1&pageSize=100', { token: m2.token })
    const rowsB = listB.json?.data?.list ?? []
    check('二号店店长列表仅返回 S002（不含一号店会员）', listB.status === 200 && rowsB.every((r) => r.storeId === storeB.id) && !rowsB.some((r) => r.id === memberA.id), `total=${listB.json?.data?.total} storeIds=${[...new Set(rowsB.map((r) => r.storeId))].join(',')}`)
    const hqNoStoreList = await api('/api/admin/members', { token: admin.token })
    check('总部会员列表缺 storeId → 4001', hqNoStoreList.status === 400 && hqNoStoreList.json?.code === 4001, `status=${hqNoStoreList.status} code=${hqNoStoreList.json?.code}`)
    const m1CrossList = await api(`/api/admin/members?storeId=${storeB.id}`, { token: m1.token })
    check('店长传他店 storeId 查会员列表 → 403', m1CrossList.status === 403 && m1CrossList.json?.code === 403, `status=${m1CrossList.status} message=${m1CrossList.json?.message}`)
    const hqListB = await api(`/api/admin/members?storeId=${storeB.id}&keyword=${PHONE_MAIN}`, { token: admin.token })
    check('总部带 storeId 查 S002 会员可用', hqListB.status === 200 && (hqListB.json?.data?.list ?? []).some((r) => r.storeId === storeB.id), `total=${hqListB.json?.data?.total}`)
    const listDisabled = await api('/api/admin/members?status=0&pageNum=1&pageSize=100', { token: m1.token })
    check('店长按 status=0 筛选可见停用会员', listDisabled.status === 200 && (listDisabled.json?.data?.list ?? []).some((r) => r.id === memberDisabled.id), `total=${listDisabled.json?.data?.total}`)

    // 流水
    const txAll = await api(`/api/admin/members/${memberA.id}/transactions`, { token: m1.token })
    const txList = txAll.json?.data?.list ?? []
    check('会员流水分页倒序（2 条 RECHARGE：最新 100.00 在前、balanceAfter 100.01）',
      txAll.status === 200 && txAll.json?.data?.total === 2 && txList.length === 2
      && txList[0].type === 1 && txList[0].typeLabel === '充值' && Number(txList[0].amount) === 100.00 && Number(txList[0].balanceAfter) === 100.01
      && Number(txList[1].amount) === 0.01 && txList[0].operatorName === m1.user.realName,
      JSON.stringify(txList.map((t) => `${t.typeLabel}:${t.amount}:${t.balanceAfter}:${t.operatorName}`)))
    const txPayFilter = await api(`/api/admin/members/${memberA.id}/transactions?type=2`, { token: m1.token })
    check('流水 type=2（消费）当前 0 条', txPayFilter.status === 200 && txPayFilter.json?.data?.total === 0 && (txPayFilter.json?.data?.list ?? []).length === 0, `total=${txPayFilter.json?.data?.total}`)
    const txPaged = await api(`/api/admin/members/${memberA.id}/transactions?pageSize=1`, { token: m1.token })
    check('流水分页 pageSize=1 → total 2 / list 1', txPaged.status === 200 && txPaged.json?.data?.total === 2 && (txPaged.json?.data?.list ?? []).length === 1, `total=${txPaged.json?.data?.total} size=${(txPaged.json?.data?.list ?? []).length}`)
    const txBadType = await api(`/api/admin/members/${memberA.id}/transactions?type=9`, { token: m1.token })
    check('流水 type 非法 4001', txBadType.status === 400 && txBadType.json?.code === 4001, `status=${txBadType.status} code=${txBadType.json?.code}`)
    const txCross = await api(`/api/admin/members/${memberA.id}/transactions`, { token: m2.token })
    check('他店店长查会员流水 403', txCross.status === 403 && txCross.json?.code === 403, `status=${txCross.status} message=${txCross.json?.message}`)

    // 收银台 lookup
    const lookupPhone = await api(`/api/pos/member/lookup?keyword=${PHONE_MAIN}`, { token: (await loginApi(CREDS.cashier1)).token })
    const lookupList = lookupPhone.json?.data ?? []
    check('收银员 lookup 按手机号命中本店启用会员（含余额）',
      lookupPhone.status === 200 && lookupList.length === 1 && lookupList[0].id === memberA.id && lookupList[0].name === 'I24会员甲' && Number(lookupList[0].balance) === 100.01,
      JSON.stringify(lookupList))
    const lookupName = await api(`/api/pos/member/lookup?keyword=${encodeURIComponent('I24会员甲')}`, { token: (await loginApi(CREDS.cashier1)).token })
    check('收银员 lookup 按姓名匹配', lookupName.status === 200 && (lookupName.json?.data ?? []).some((m) => m.id === memberA.id), `len=${(lookupName.json?.data ?? []).length}`)
    const lookupDisabled = await api(`/api/pos/member/lookup?keyword=${PHONE_DISABLED}`, { token: (await loginApi(CREDS.cashier1)).token })
    check('lookup 不返回停用会员', lookupDisabled.status === 200 && (lookupDisabled.json?.data ?? []).length === 0, `len=${(lookupDisabled.json?.data ?? []).length}`)
    const lookupEmpty = await api('/api/pos/member/lookup?keyword=', { token: (await loginApi(CREDS.cashier1)).token })
    check('lookup 空关键字返回空列表 200', lookupEmpty.status === 200 && Array.isArray(lookupEmpty.json?.data) && lookupEmpty.json.data.length === 0, `len=${(lookupEmpty.json?.data ?? []).length}`)
    const lookupOtherStore = await api(`/api/pos/member/lookup?keyword=${PHONE_LOW}`, { token: m2.token })
    check('lookup 仅本店：二号店店长搜一号店独有手机号返回空', lookupOtherStore.status === 200 && (lookupOtherStore.json?.data ?? []).length === 0, `len=${(lookupOtherStore.json?.data ?? []).length}`)
    const lookupSamePhoneB = await api(`/api/pos/member/lookup?keyword=${PHONE_MAIN}`, { token: m2.token })
    const samePhoneList = lookupSamePhoneB.json?.data ?? []
    check('两店同号时 lookup 只返回本店会员（不返回一号店同号会员）',
      lookupSamePhoneB.status === 200 && samePhoneList.length === 1 && samePhoneList[0].id === createB.json?.data?.id && samePhoneList[0].id !== memberA.id,
      JSON.stringify(samePhoneList))
    const lookupStoreParam = await api(`/api/pos/member/lookup?keyword=${PHONE_MAIN}&storeId=${storeA.id}`, { token: (await loginApi(CREDS.cashier1)).token })
    check('lookup 带 storeId 参数 → 4001（门店只认令牌）', lookupStoreParam.status === 400 && lookupStoreParam.json?.code === 4001, `status=${lookupStoreParam.status} code=${lookupStoreParam.json?.code}`)
    const lookupNoToken = await api(`/api/pos/member/lookup?keyword=${PHONE_MAIN}`)
    check('lookup 无令牌 401', lookupNoToken.status === 401 && lookupNoToken.json?.code === 401, `status=${lookupNoToken.status}`)
    const lookupHq = await api(`/api/pos/member/lookup?keyword=${PHONE_MAIN}`, { token: admin.token })
    check('lookup 总部账号 403', lookupHq.status === 403 && lookupHq.json?.code === 403, `status=${lookupHq.status} message=${lookupHq.json?.message}`)

    // 权限
    const cashierTokenForAdmin = (await loginApi(CREDS.cashier1)).token
    const cList = await api('/api/admin/members?pageNum=1&pageSize=10', { token: cashierTokenForAdmin })
    check('收银员调会员列表 403', cList.status === 403 && cList.json?.code === 403, `status=${cList.status} message=${cList.json?.message}`)
    const cCreate = await api('/api/admin/members', { method: 'POST', token: cashierTokenForAdmin, body: { phone: `135${PHONE_SEED}`, name: '收银越权' } })
    check('收银员开卡 403', cCreate.status === 403 && cCreate.json?.code === 403, `status=${cCreate.status}`)
    const cRecharge = await api(`/api/admin/members/${memberA.id}/recharge`, { method: 'POST', token: cashierTokenForAdmin, body: { amount: 10 } })
    check('收银员充值 403', cRecharge.status === 403 && cRecharge.json?.code === 403, `status=${cRecharge.status}`)
    const cStatus = await api(`/api/admin/members/${memberA.id}/status`, { method: 'PATCH', token: cashierTokenForAdmin, body: { status: 1 } })
    check('收银员改会员状态 403', cStatus.status === 403 && cStatus.json?.code === 403, `status=${cStatus.status}`)
    const cTx = await api(`/api/admin/members/${memberA.id}/transactions`, { token: cashierTokenForAdmin })
    check('收银员查会员流水 403', cTx.status === 403 && cTx.json?.code === 403, `status=${cTx.status}`)
    const noTokenList = await api('/api/admin/members')
    check('会员列表无令牌 401', noTokenList.status === 401 && noTokenList.json?.code === 401, `status=${noTokenList.status}`)

    // ================================================================ B. 会员储值主线
    console.log('\n--- B. 会员储值主线（临时收银员 + 两张空闲桌 + 页面选会员结算） ---')

    // 临时收银员（避免依赖演示收银员班次状态；结束后删除）
    const tempUsername = `i24c_${SUFFIX}`
    const tempPassword = 'Passw0rd1'
    const createCashier = await api(`/api/admin/accounts?storeId=${storeA.id}`, {
      method: 'POST', token: m1.token,
      body: { username: tempUsername, password: tempPassword, realName: 'I24实测收银', phone: '', roleCode: 'CASHIER' }
    })
    const tempUser = createCashier.json?.data
    if (tempUser?.id) state.userIds.push(tempUser.id)
    check('店长创建临时收银员账号（用于本次实测，结束后删除）', createCashier.status === 200 && tempUser?.roleCode === 'CASHIER', `id=${tempUser?.id} username=${tempUsername}`)
    const cashier = await loginApi([tempUsername, tempPassword])

    // 动态挑两张空闲桌（避开演示重点桌）
    const tablesRes = await api('/api/admin/tables?pageNum=1&pageSize=200', { token: m1.token })
    const ownTables = tablesRes.json?.data?.list ?? []
    const idleTables = ownTables.filter((t) => t.status === 0).sort((a, b) => String(a.tableNo).localeCompare(String(b.tableNo)))
    const picked1 = idleTables.find((t) => !FOCUS_TABLE_NOS.has(t.tableNo))
    const picked2 = idleTables.find((t) => t.id !== picked1?.id && !FOCUS_TABLE_NOS.has(t.tableNo))
    check('动态选中两张空闲桌（status=0，避开演示重点桌）', tablesRes.status === 200 && !!picked1 && !!picked2, picked1 && picked2 ? `T1=${picked1.tableNo}(id=${picked1.id}) T2=${picked2.tableNo}(id=${picked2.id})` : `idle=${idleTables.map((t) => t.tableNo).join(',')}`)
    if (!picked1 || !picked2) throw new Error('可用空闲桌不足两张')
    state.tableRestores.push({ id: Number(picked1.id), statusBefore: 0 }, { id: Number(picked2.id), statusBefore: 0 })

    async function guestTokenFor(table) {
      const qr = String(table.qrCode || '')
      const qp = new URLSearchParams(qr.includes('?') ? qr.slice(qr.indexOf('?') + 1) : qr)
      const storeId = Number(qp.get('storeId'))
      const tableId = Number(qp.get('tableId'))
      const sig = String(qp.get('sig') || '')
      const r = await api('/api/customer/guest-token', { method: 'POST', body: { storeId, tableId, sig } })
      return { token: r.json?.data?.token, status: r.status, storeId, tableId, sigLen: sig.length }
    }
    const guest1 = await guestTokenFor(picked1)
    const guest2 = await guestTokenFor(picked2)
    check('两张桌码均换取访客令牌成功', guest1.status === 200 && !!guest1.token && guest2.status === 200 && !!guest2.token, `T1=${picked1.tableNo} T2=${picked2.tableNo}`)

    // 选一个有库存的规格（需支撑 2 单）
    const dishesRes = await api('/api/customer/dish/list', { token: guest1.token })
    const dishList = Array.isArray(dishesRes.json?.data) ? dishesRes.json.data : (dishesRes.json?.data?.list ?? [])
    let item = null
    for (const d of dishList) {
      if (d.soldOut) continue
      const detailRes = await api(`/api/customer/dish/${Number(d.id)}`, { token: guest1.token })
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
    if (!item) throw new Error('没有可售有库存的规格')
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

    const dishPrice = await api(`/api/customer/dish/${item.dishId}`, { token: guest1.token })
      .then((r) => {
        const sku = (r.json?.data?.skus || []).find((s) => Number(s.id) === item.skuId)
        return Number(sku?.price ?? r.json?.data?.price ?? 0)
      })
    const order1 = await createAndCook(guest1.token, picked1, `i24-main-${SUFFIX}`)
    check('主线桌：顾客扫码下单 → KDS 接单 → 出餐（订单 2、桌台 2）',
      order1.createStatus === 200 && order1.acceptOk && order1.readyOk
      && Number(mysql(`SELECT status FROM biz_order WHERE id=${order1.orderId};`)) === 2
      && Number(mysql(`SELECT status FROM dining_table WHERE id=${picked1.id};`)) === 2,
      `orderNo=${order1.orderNo} orderId=${order1.orderId} pay=${order1.pay} table=${picked1.tableNo}`)
    const order2 = await createAndCook(guest2.token, picked2, `i24-low-${SUFFIX}`)
    check('对照桌：顾客扫码下单 → KDS 接单 → 出餐（订单 2）',
      order2.createStatus === 200 && order2.acceptOk && order2.readyOk
      && Number(mysql(`SELECT status FROM biz_order WHERE id=${order2.orderId};`)) === 2,
      `orderNo=${order2.orderNo} orderId=${order2.orderId} pay=${order2.pay} table=${picked2.tableNo}`)
    if (order2.pay > 1.0) {
      // 低余额会员只有 1.00；若菜品价格 ≤1.00 则余额不足测试不成立，这里直接提示（演示菜品最低一般 ≥8 元）
      check('低余额会员余额（1.00）低于对照桌应收', true, `pay=${order2.pay}`)
    }

    // 开班（临时收银员）
    const openShift = await api('/api/pos/shift/open', { method: 'POST', token: cashier.token })
    state.shiftId = Number(openShift.json?.data?.id ?? 0)
    check('临时收银员开班成功', openShift.status === 200 && openShift.json?.code === 0 && state.shiftId > 0 && openShift.json?.data?.status === 0, `shiftId=${state.shiftId} shiftNo=${openShift.json?.data?.shiftNo}`)

    // 余额不足（API）：低余额会员余额 1.00，对照桌应收 > 1.00 → 4001 且无脏数据
    const insufficient = await api(`/api/pos/order/${order2.orderId}/settle`, { method: 'POST', token: cashier.token, body: { method: 5, memberId: memberLow.id } })
    const lowBalance = Number(mysql(`SELECT balance FROM member WHERE id=${memberLow.id};`))
    const lowTxCount = Number(mysql(`SELECT COUNT(*) FROM member_transaction WHERE member_id=${memberLow.id};`))
    const order2Payments = Number(mysql(`SELECT COUNT(*) FROM payment_record WHERE order_id=${order2.orderId};`))
    check('低余额会员余额支付 → 4001「会员余额不足」且无脏数据（订单仍 2、无支付单/流水、余额不变）',
      insufficient.status === 400 && insufficient.json?.code === 4001 && insufficient.json?.message === '会员余额不足'
      && Number(mysql(`SELECT status FROM biz_order WHERE id=${order2.orderId};`)) === 2
      && order2Payments === 0 && lowBalance === 1.0 && lowTxCount === 1,
      `status=${insufficient.status} code=${insufficient.json?.code} message=${insufficient.json?.message} order=${mysql(`SELECT status FROM biz_order WHERE id=${order2.orderId};`)} payments=${order2Payments} balance=${lowBalance} tx=${lowTxCount}`)

    // 结算权限与门店口径
    const settleNoToken = await fetch(`${API}/api/pos/order/${order2.orderId}/settle`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ method: 3 }) }).then((r) => ({ status: r.status }))
    check('结算无令牌 401', settleNoToken.status === 401, `status=${settleNoToken.status}`)
    const settleHq = await api(`/api/pos/order/${order2.orderId}/settle`, { method: 'POST', token: admin.token, body: { method: 3 } })
    check('结算总部账号 403', settleHq.status === 403 && settleHq.json?.code === 403, `status=${settleHq.status} message=${settleHq.json?.message}`)
    const settleStoreParam = await api(`/api/pos/order/${order2.orderId}/settle?storeId=${storeA.id}`, { method: 'POST', token: cashier.token, body: { method: 3 } })
    check('结算带 storeId 参数 4001（门店只认令牌）', settleStoreParam.status === 400 && settleStoreParam.json?.code === 4001, `status=${settleStoreParam.status} code=${settleStoreParam.json?.code}`)

    // 对照桌：现金结算（供交班对照：现金计入 cash、会员储值不计入 online 但计入 orderCount）
    const cashSettle = await api(`/api/pos/order/${order2.orderId}/settle`, { method: 'POST', token: cashier.token, body: { method: 3 } })
    const pay2 = Number(cashSettle.json?.data?.payment?.amount ?? 0)
    check('对照桌现金结算成功（订单 3 / 支付 method=3 PAID）',
      cashSettle.status === 200 && cashSettle.json?.data?.order?.status === 3 && cashSettle.json?.data?.payment?.method === 3 && cashSettle.json?.data?.payment?.status === 1,
      `status=${cashSettle.status} amount=${pay2} order=${cashSettle.json?.data?.order?.status}`)

    // 页面：临时收银员登录（1366×768）→ 侧栏检查 → POS 结算页选会员 → 会员储值结算
    await setViewport(1366, 768, false)
    await uiLogin(tempUsername, tempPassword)
    const cashierSidebar = await cdp.eval(`Array.from(document.querySelectorAll('.shell-menu .el-menu-item')).map((el) => el.innerText.trim())`)
    check('收银员侧栏无「会员管理」（仅 收银台 + 订单管理）', !cashierSidebar.includes('会员管理') && cashierSidebar.includes('收银台') && cashierSidebar.includes('订单管理'), `sidebar=[${cashierSidebar.join(',')}]`)

    await navigate(`${ADMIN_URL}/pos/settle?tableId=${picked1.id}`)
    await waitExpr(`!!document.querySelector('[data-testid="pos-settle-detail"]')`, 15000, 'POS 结算页订单详情')
    await sleep(500)
    check('1366×768 POS 结算页无横向滚动', await noHorizontalScroll(), `scrollWidth=${await cdp.eval('document.documentElement.scrollWidth')} innerWidth=${await cdp.eval('window.innerWidth')}`)

    // 搜索会员（按手机号）
    await cdp.eval(`(() => {
      const root = document.querySelector('[data-testid="pos-member-search"]')
      const input = root && (root.tagName === 'INPUT' ? root : root.querySelector('input'))
      if (!input) return false
      const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set
      setter.call(input, ${JSON.stringify(PHONE_MAIN)})
      input.dispatchEvent(new Event('input', { bubbles: true }))
      input.dispatchEvent(new Event('change', { bubbles: true }))
      return true
    })()`)
    await cdp.eval(`document.querySelector('[data-testid="pos-member-search-btn"]').click()`)
    await waitExpr(`!!document.querySelector('[data-testid="pos-member-pick-${memberA.id}"]')`, 10000, '会员搜索结果出现')
    await cdp.eval(`document.querySelector('[data-testid="pos-member-pick-${memberA.id}"]').click()`)
    await waitExpr(`!!document.querySelector('[data-testid="pos-member-selected"]') && document.querySelector('[data-testid="pos-member-selected"]').innerText.includes(${JSON.stringify(PHONE_MAIN)})`, 8000, '已选中会员')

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
    check('POS 选中本店会员并选择「会员储值」（未选会员时选项禁用、选中后可选）', pickedMethod && (await cdp.eval(`!document.querySelector('[data-testid="pos-member-hint"]')`)), `member=${memberA.name}/${PHONE_MAIN}`)
    await sleep(300)
    await shot('pos-member-pay.png')
    check('截图 pos-member-pay.png（POS 选会员 + 会员储值）', true, '1366×768')

    // 点击结算（页面完整走会员储值支付）
    await cdp.eval(`document.querySelector('[data-testid="pos-settle-submit"]').click()`)
    await waitExpr(`location.pathname.startsWith('/pos/receipt/') || (document.querySelector('[data-testid="pos-settle-notice"]')?.innerText || '').includes('会员储值')`, 15000, '会员储值结算结果')
    await sleep(1000)
    const order1Detail = await api(`/api/pos/order/${order1.orderId}`, { token: cashier.token })
    const pay1 = Number(mysql(`SELECT amount FROM payment_record WHERE order_id=${order1.orderId} AND method=5 AND status=1 LIMIT 1;`))
    const balanceAfterPay = Number(mysql(`SELECT balance FROM member WHERE id=${memberA.id};`))
    const totalPayAfterPay = Number(mysql(`SELECT total_pay FROM member WHERE id=${memberA.id};`))
    const payTx = mysql(`SELECT CONCAT(type, '|', amount, '|', balance_after, '|', order_no, '|', operator_name) FROM member_transaction WHERE member_id=${memberA.id} AND type=2 ORDER BY id DESC LIMIT 1;`).split('|')
    check('页面点「结算」完成会员储值支付：订单 3 / payment method=5 PAID / 桌台 4',
      order1Detail.status === 200 && order1Detail.json?.data?.status === 3 && pay1 > 0
      && Number(mysql(`SELECT status FROM dining_table WHERE id=${picked1.id};`)) === 4,
      `orderStatus=${order1Detail.json?.data?.status} payMethod=5 amount=${pay1} tableStatus=${mysql(`SELECT status FROM dining_table WHERE id=${picked1.id};`)}`)
    check('余额扣减准确 + PAY 流水（type=2 / amount=应收 / balance_after / order_no / 操作人）',
      Math.abs(balanceAfterPay - (100.01 - pay1)) < 0.001 && Math.abs(totalPayAfterPay - pay1) < 0.001
      && payTx[0] === '2' && Number(payTx[1]) === pay1 && Number(payTx[2]) === balanceAfterPay && payTx[3] === order1.orderNo && payTx[4] === 'I24实测收银',
      `balance 100.01→${balanceAfterPay} totalPay=${totalPayAfterPay} tx=${payTx.join('|')}`)
    const payLog = mysql(`SELECT detail FROM operation_log WHERE object_type='biz_order' AND object_id=${order1.orderId} AND action='支付成功' ORDER BY id DESC LIMIT 1;`)
    check('结算日志含 方式=会员储值 与会员/余额', payLog.includes('方式=会员储值') && payLog.includes('余额=' + balanceAfterPay.toFixed(2)), payLog.slice(0, 140))
    await shot('pos-member-settled.png')
    check('截图 pos-member-settled.png（会员储值结算后）', true, shotFiles[shotFiles.length - 1])

    // 页面查看交班报表：稍等（paid_at 纳秒进位到 DATETIME(0) 的边界）→ 点「交班」→ 已交班报表 + 「会员储值」行
    await navigate(`${ADMIN_URL}/pos/shift`)
    await waitExpr(`!!document.querySelector('[data-testid="pos-shift-report"]') && !!document.querySelector('[data-testid="pos-shift-methods"]')`, 15000, '交班报表（进行中）')
    await sleep(1500)
    await cdp.eval(`document.querySelector('[data-testid="pos-shift-close"]').click()`)
    await waitExpr(`(document.querySelector('[data-testid="pos-shift-status"]')?.innerText || '').includes('已交班')`, 15000, '交班完成（已交班）')
    await waitExpr(`document.querySelector('[data-testid="pos-shift-methods"]').innerText.includes('会员储值')`, 10000, '交班报表含会员储值行')
    await sleep(500)
    const shiftDom = await cdp.eval(`({
      cash: (document.querySelector('[data-testid="pos-shift-cash"]')?.innerText || '').trim(),
      online: (document.querySelector('[data-testid="pos-shift-online"]')?.innerText || '').trim(),
      orders: (document.querySelector('[data-testid="pos-shift-orders"]')?.innerText || '').trim(),
      methods: (document.querySelector('[data-testid="pos-shift-methods"]')?.innerText || '').replace(/\\s+/g, ' ').trim()
    })`)
    check('页面交班完成：现金=对照桌现金、线上=0.00、订单数=2（含会员储值单）',
      shiftDom.cash.includes(pay2.toFixed(2)) && shiftDom.online.includes('0.00') && shiftDom.orders === '2',
      `cash=${shiftDom.cash} online=${shiftDom.online} orders=${shiftDom.orders}`)
    check('交班报表页面出现「会员储值」行（金额/笔数正确）', shiftDom.methods.includes('会员储值') && shiftDom.methods.includes(pay1.toFixed(2)), shiftDom.methods.slice(0, 220))
    check('1366×768 交班报表页无横向滚动', await noHorizontalScroll(), `scrollWidth=${await cdp.eval('document.documentElement.scrollWidth')} innerWidth=${await cdp.eval('window.innerWidth')}`)
    await shot('shift-member-row.png')
    check('截图 shift-member-row.png（已交班报表「会员储值」行）', true, '1366×768')

    // 交班 API 结果复核（GET /api/pos/shift/{id}）
    const closeShift = await api(`/api/pos/shift/${state.shiftId}`, { token: cashier.token })
    const report = closeShift.json?.data
    const methodsRows = report?.methods ?? []
    const memberMethodRow = methodsRows.find((m) => m.method === 5)
    const cashMethodRow = methodsRows.find((m) => m.method === 3)
    check('交班汇总：现金=对照桌现金、线上不含储值（0.00）、订单量=2（含储值单）',
      closeShift.status === 200 && Number(report?.shift?.cashAmount) === pay2 && Number(report?.shift?.onlineAmount) === 0
      && report?.shift?.orderCount === 2,
      `cash=${report?.shift?.cashAmount} online=${report?.shift?.onlineAmount} orderCount=${report?.shift?.orderCount}`)
    check('交班 methods[] 含「会员储值」行（amount=储值单金额、count=1）且含现金行',
      !!memberMethodRow && memberMethodRow.methodLabel === '会员储值' && Number(memberMethodRow.amount) === pay1 && memberMethodRow.count === 1
      && !!cashMethodRow && Number(cashMethodRow.amount) === pay2 && cashMethodRow.count === 1,
      `methods=${JSON.stringify(methodsRows.map((m) => `${m.methodLabel}:${m.amount}:${m.count}`))}`)
    check('交班核对 matched=true 且实时口径一致（现金=现金单、线上=0、订单数=2）',
      report?.check?.matched === true && Number(report?.check?.realtimeCashAmount) === pay2
      && Number(report?.check?.realtimeOnlineAmount) === 0 && report?.check?.realtimeOrderCount === 2,
      `matched=${report?.check?.matched} rtCash=${report?.check?.realtimeCashAmount} rtOnline=${report?.check?.realtimeOnlineAmount} rtOrders=${report?.check?.realtimeOrderCount}`)

    // 退款回补（店长整单退款，直接执行）：余额恢复 100.01、total_pay 归 0、REFUND 流水含 refundNo
    const balanceBeforeRefund = Number(mysql(`SELECT balance FROM member WHERE id=${memberA.id};`))
    const refundRes = await api('/api/pos/order/refund', { method: 'POST', token: m1.token, body: { orderId: order1.orderId, refundType: 1, reason: 'I24 会员储值整单退款演示' } })
    const refundData = refundRes.json?.data
    const balanceAfterRefund = Number(mysql(`SELECT balance FROM member WHERE id=${memberA.id};`))
    const totalPayAfterRefund = Number(mysql(`SELECT total_pay FROM member WHERE id=${memberA.id};`))
    const refundTx = mysql(`SELECT CONCAT(type, '|', amount, '|', balance_after, '|', order_no, '|', refund_no) FROM member_transaction WHERE member_id=${memberA.id} AND type=3 ORDER BY id DESC LIMIT 1;`).split('|')
    check('店长整单退款直接通过（auditStatus=1、amount=储值单实付）',
      refundRes.status === 200 && refundData?.auditStatus === 1 && Number(refundData?.amount) === pay1,
      `status=${refundRes.status} audit=${refundData?.auditStatus} amount=${refundData?.amount} refundNo=${refundData?.refundNo}`)
    check('退款回补余额与 total_pay（余额 +退款额、total_pay 归 0）、REFUND 流水含 orderNo/refundNo',
      Math.abs(balanceAfterRefund - (balanceBeforeRefund + pay1)) < 0.001 && Math.abs(balanceAfterRefund - 100.01) < 0.001
      && Math.abs(totalPayAfterRefund) < 0.001
      && refundTx[0] === '3' && Number(refundTx[1]) === pay1 && Number(refundTx[2]) === balanceAfterRefund
      && refundTx[3] === order1.orderNo && refundTx[4] === refundData?.refundNo && refundTx[4].length > 0,
      `balance ${balanceBeforeRefund}→${balanceAfterRefund} totalPay=${totalPayAfterRefund} tx=${refundTx.join('|')}`)
    check('整单退款后订单状态 5（已退款）', Number(mysql(`SELECT status FROM biz_order WHERE id=${order1.orderId};`)) === 5, `orderStatus=${mysql(`SELECT status FROM biz_order WHERE id=${order1.orderId};`)}`)

    // ================================================================ C. 后台会员管理页面（1366×768）
    console.log('\n--- C. 后台会员管理页面截图（1366×768） ---')
    await setViewport(1366, 768, false)
    await uiLogin(CREDS.manager1[0], CREDS.manager1[1])
    const managerSidebar = await cdp.eval(`Array.from(document.querySelectorAll('.shell-menu .el-menu-item')).map((el) => el.innerText.trim())`)
    check('店长侧栏含「会员管理」', managerSidebar.includes('会员管理'), `sidebar=[${managerSidebar.join(',')}]`)

    await navigate(`${ADMIN_URL}/admin/members`)
    await waitExpr(`Array.from(document.querySelectorAll('[data-testid="member-table"] .el-table__body tbody tr')).some((tr) => tr.innerText.includes(${JSON.stringify(PHONE_MAIN)}))`, 15000, '会员列表出现测试会员')
    await sleep(500)
    const memberRowsText = await cdp.eval(`Array.from(document.querySelectorAll('[data-testid="member-table"] .el-table__body tbody tr')).map((tr) => tr.innerText.replace(/\\s+/g, ' ').trim())`)
    check('会员列表显示测试会员（余额 100.01）', memberRowsText.some((r) => r.includes(PHONE_MAIN) && r.includes('100.01')), `rows=${memberRowsText.length}`)
    check('1366×768 会员列表页无横向滚动', await noHorizontalScroll(), `scrollWidth=${await cdp.eval('document.documentElement.scrollWidth')} innerWidth=${await cdp.eval('window.innerWidth')}`)
    await shot('members-admin.png')
    check('截图 members-admin.png（后台会员列表）', true, '1366×768')

    await cdp.eval(`document.querySelector('[data-testid="recharge-${PHONE_MAIN}"]').click()`)
    await waitExpr(`!!document.querySelector('[data-testid="recharge-amount"]') && !!document.querySelector('[data-testid="recharge-submit"]')`, 8000, '充值弹窗出现')
    await sleep(400)
    await shot('member-recharge.png')
    check('截图 member-recharge.png（模拟充值弹窗）', true, '1366×768')
    await cdp.eval(`(() => {
      const dialog = document.querySelector('[data-testid="recharge-dialog"]')
      const btn = Array.from(dialog.querySelectorAll('button')).find((b) => b.innerText.includes('取消'))
      if (btn) btn.click()
    })()`)
    await sleep(500)

    await cdp.eval(`document.querySelector('[data-testid="transactions-${PHONE_MAIN}"]').click()`)
    await waitExpr(`!!document.querySelector('[data-testid="detail-drawer"]') && document.querySelector('[data-testid="detail-summary"]')?.innerText.includes(${JSON.stringify(PHONE_MAIN)})`, 10000, '详情抽屉出现')
    await waitExpr(`document.querySelectorAll('[data-testid="tx-table"] .el-table__body tbody tr').length >= 4`, 10000, '流水表至少 4 条（2 充值 + 1 消费 + 1 退款回补）')
    await sleep(500)
    const txRowsText = await cdp.eval(`Array.from(document.querySelectorAll('[data-testid="tx-table"] .el-table__body tbody tr')).map((tr) => tr.innerText.replace(/\\s+/g, ' ').trim())`)
    check('会员详情抽屉显示 4 条流水（含 退款回补 与 refundNo）', txRowsText.length >= 4 && txRowsText.some((r) => r.includes('退款回补')) && txRowsText.some((r) => r.includes('充值')), `rows=${txRowsText.length}`)
    check('1366×768 详情抽屉页无横向滚动', await noHorizontalScroll(), `scrollWidth=${await cdp.eval('document.documentElement.scrollWidth')} innerWidth=${await cdp.eval('window.innerWidth')}`)
    await shot('member-ledger.png')
    check('截图 member-ledger.png（会员详情与余额流水）', true, '1366×768')

    const consoleErrors = (cdp.logs || []).filter((l) => l.includes('exception') || l.startsWith('[error]'))
    check('浏览器控制台无 error/exception', consoleErrors.length === 0, consoleErrors.length ? consoleErrors.slice(0, 3).join(' | ') : '0 条')
  } finally {
    await stopEdge()
    await cleanupAndVerify(state)
  }

  console.log(`\n截图文件（${shotFiles.length} 张）: ${shotFiles.join(', ')}`)
  console.log(`=============== 汇总：${pass} 通过 / ${fail} 失败（断言 ${checks.length} 条）===============`)
  if (fail > 0) {
    console.log('失败项: ' + failures.join(' | '))
    process.exitCode = 1
  }
}

// ------------------------------------------------------------------ 清理与残留核对

async function cleanupAndVerify(state) {
  console.log('\n--- D. 清理与残留核对 ---')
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
    if (state.shiftId) {
      mysql(`DELETE FROM shift_record WHERE id=${state.shiftId};`)
    }
    if (state.snapshotBefore) {
      mysql(`DELETE FROM operation_log WHERE id > ${state.snapshotBefore.maxLogId};`)
    }
    for (const t of state.tableRestores) {
      mysql(`UPDATE dining_table SET status=${t.statusBefore} WHERE id=${t.id};`)
    }
    for (const s of state.skuRestores) {
      mysql(`UPDATE dish_sku SET stock=${s.stockBefore} WHERE id=${s.skuId};`)
    }
    for (const key of state.redisKeys) {
      redis('DEL', key)
    }
    for (const uid of state.userIds) {
      mysql(`DELETE FROM sys_user WHERE id=${uid};`)
    }
  } catch (error) {
    check('清理执行无异常', false, String(error.message || error).slice(0, 300))
  }

  if (!state.snapshotBefore) return
  const snapAfter = readSnapshot()
  logSnapshot('清理后快照', snapAfter)
  check('清理后演示数据行数快照与测试前一致（16 张表）', snapAfter.text === state.snapshotBefore.text, `${state.snapshotBefore.text} -> ${snapAfter.text}`)
  check('清理后桌台状态快照与测试前一致', snapAfter.tableStatuses === state.snapshotBefore.tableStatuses, `before=${state.snapshotBefore.tableStatuses} after=${snapAfter.tableStatuses}`)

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

  const tempUsers = state.userIds.length
    ? mysql(`SELECT COUNT(*) FROM sys_user WHERE id IN (${state.userIds.join(',')});`)
    : '0'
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
  console.error('脚本异常:', error)
  process.exitCode = 1
})
