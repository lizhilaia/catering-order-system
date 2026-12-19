/**
 * 员工账号严格分层实测（2026-12-18）。
 * 用法：后端 8080 + MySQL(dev) 已启动，在 demo1 根目录执行：
 *   node docs/evidence/scripts/account-hierarchy-check.mjs
 * 临时账号统一 acch_ 前缀，结束按前缀清理（含 operation_log），不改演示账号。
 */
import { execFileSync } from 'node:child_process'

const BASE = process.env.API_BASE || 'http://localhost:8080'
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const SUFFIX = Date.now().toString(36).slice(-6)
const PASSWORD = 'Passw0rd1'
const created = []
let pass = 0
let fail = 0

function log(...a) {
  console.log(...a)
}
function check(name, ok, detail) {
  if (ok) {
    pass++
    log(`PASS  ${name}${detail ? ' — ' + detail : ''}`)
  } else {
    fail++
    log(`FAIL  ${name}${detail ? ' — ' + detail : ''}`)
  }
}
function mysql(sql) {
  return execFileSync(MYSQL_BIN, ['-uroot', '-N', '-B', '--default-character-set=utf8mb4', DB_NAME, '-e', sql], {
    env: { ...process.env, MYSQL_PWD: process.env.DB_PASSWORD || 'root' },
    encoding: 'utf8'
  }).trim()
}
async function call(method, path, { token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const res = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
  let json = null
  try {
    json = await res.json()
  } catch {}
  return { status: res.status, json }
}
async function login(username, password) {
  const r = await call('POST', '/api/auth/login', { body: { username, password } })
  if (r.status !== 200 || r.json?.code !== 0) throw new Error(`登录失败 ${username}: ${JSON.stringify(r.json)}`)
  return r.json.data.token
}
const listOf = (json) => {
  const d = json?.data
  if (Array.isArray(d)) return d
  if (Array.isArray(d?.list)) return d.list
  if (Array.isArray(d?.records)) return d.records
  return []
}
const createBody = (username, roleCode) => ({ username, password: PASSWORD, realName: '分层实测账号', phone: '13700000099', roleCode })
const updateBody = (realName, roleCode, status) => ({ realName, phone: '13700000099', roleCode, status })
const createAccount = async (token, storeId, username, roleCode) => {
  const path = storeId === undefined ? '/api/admin/accounts' : `/api/admin/accounts?storeId=${storeId}`
  const r = await call('POST', path, { token, body: createBody(username, roleCode) })
  if (r.status === 200 && r.json?.code === 0) created.push(username)
  return r
}
const resetPwd = (token, id) => call('POST', `/api/admin/accounts/${id}/reset-password`, { token, body: { newPassword: 'Another2026' } })

async function main() {
  log(`=== 员工账号严格分层实测 时间=${new Date().toISOString()} suffix=${SUFFIX} ===`)
  const hq = await login('admin', 'Admin@123')
  const manager01 = await login('manager01', 'Store@123')
  const manager02 = await login('manager02', 'Store@123')
  const cashier01 = await login('cashier01', 'Cashier@123')

  // ---------- 准备：总部新增临时店长（S001），门店店长在各自门店新增临时收银员 ----------
  const mgrName = `acch_mgr_${SUFFIX}`
  const mgrCreated = await createAccount(hq, 1, mgrName, 'MANAGER')
  const mgrId = mgrCreated.json?.data?.id
  check('总部在门店 1 新增店长成功', mgrCreated.status === 200 && mgrCreated.json?.code === 0, `id=${mgrId} storeId=${mgrCreated.json?.data?.storeId}`)
  const mgrToken = await login(mgrName, PASSWORD)

  // 店长 01 / 02 新建本店临时收银员（用于后续管理验证）
  const staff1Name = `acch_sta1_${SUFFIX}`
  const staff1 = await createAccount(mgrToken, undefined, staff1Name, 'CASHIER')
  const staff1Id = staff1.json?.data?.id
  check('店长在 S001 新增收银员成功', staff1.status === 200 && staff1.json?.code === 0 && staff1.json?.data?.storeId === 1, `id=${staff1Id}`)
  const staff2Name = `acch_sta2_${SUFFIX}`
  const staff2 = await createAccount(manager02, undefined, staff2Name, 'CASHIER')
  const staff2Id = staff2.json?.data?.id
  check('店长在 S002 新增收银员成功', staff2.status === 200 && staff2.json?.code === 0 && staff2.json?.data?.storeId === 2, `id=${staff2Id}`)

  // ---------- 总部：只管理店长，可查看门店全部账号但收银员只读 ----------
  const hqCreateCashier = await createAccount(hq, 1, `acch_hqcash_${SUFFIX}`, 'CASHIER')
  check('总部直接新增收银员被拒 403', hqCreateCashier.status === 403 && hqCreateCashier.json?.code === 403, `http=${hqCreateCashier.status} code=${hqCreateCashier.json?.code}`)

  const hqList = await call('GET', '/api/admin/accounts?storeId=1&pageSize=100', { token: hq })
  const hqRows = listOf(hqList.json)
  const hqRoles = new Set(hqRows.map((x) => x.roleCode))
  check('总部可查看 S001 全部账号（含店长与收银员）', hqList.status === 200 && hqRoles.has('MANAGER') && hqRoles.has('CASHIER'), `total=${hqList.json?.data?.total} roles=${[...hqRoles].sort().join('/')}`)

  const cashierRow = hqRows.find((x) => x.username === 'cashier01')
  const hqUpdateCashier = await call('PUT', `/api/admin/accounts/${cashierRow.id}`, { token: hq, body: updateBody('越级改收银员', 'CASHIER', 1) })
  check('总部修改收银员被拒 403', hqUpdateCashier.status === 403 && hqUpdateCashier.json?.code === 403, `code=${hqUpdateCashier.json?.code}`)
  const hqResetCashier = await resetPwd(hq, cashierRow.id)
  check('总部重置收银员密码被拒 403', hqResetCashier.status === 403 && hqResetCashier.json?.code === 403, `code=${hqResetCashier.json?.code}`)

  const hqUpdateMgr = await call('PUT', `/api/admin/accounts/${mgrId}`, { token: hq, body: updateBody('临时店长改名', 'MANAGER', 1) })
  check('总部修改店长成功', hqUpdateMgr.status === 200 && hqUpdateMgr.json?.code === 0 && hqUpdateMgr.json?.data?.realName === '临时店长改名', `realName=${hqUpdateMgr.json?.data?.realName}`)
  const hqResetMgr = await resetPwd(hq, mgrId)
  check('总部重置店长密码成功', hqResetMgr.status === 200 && hqResetMgr.json?.code === 0, `code=${hqResetMgr.json?.code}`)
  const hqDemote = await call('PUT', `/api/admin/accounts/${mgrId}`, { token: hq, body: updateBody('降级店长', 'CASHIER', 1) })
  check('总部把店长降级为收银员被拒 403', hqDemote.status === 403 && hqDemote.json?.code === 403, `code=${hqDemote.json?.code}`)
  const hqDisableMgr = await call('PUT', `/api/admin/accounts/${mgrId}`, { token: hq, body: updateBody('临时店长改名', 'MANAGER', 0) })
  const hqEnableMgr = await call('PUT', `/api/admin/accounts/${mgrId}`, { token: hq, body: updateBody('临时店长改名', 'MANAGER', 1) })
  check('总部可停用/启用店长（同店仍有 manager01）', hqDisableMgr.status === 200 && hqDisableMgr.json?.code === 0 && hqEnableMgr.status === 200 && hqEnableMgr.json?.code === 0, `disable=${hqDisableMgr.json?.code} enable=${hqEnableMgr.json?.code}`)

  // ---------- 店长：只查看/管理本店收银员等员工账号 ----------
  const m01List = await call('GET', '/api/admin/accounts?pageSize=100', { token: manager01 })
  const m01Rows = listOf(m01List.json)
  const m01Roles = new Set(m01Rows.map((x) => x.roleCode))
  const m01Stores = new Set(m01Rows.map((x) => x.storeId))
  check('manager01 列表只含本店员工账号（CASHIER），不含店长/总部', m01List.status === 200 && m01Rows.length > 0 && m01Roles.size === 1 && m01Roles.has('CASHIER') && [...m01Stores].every((s) => s === 1), `total=${m01Rows.length} roles=${[...m01Roles].join('/')} stores=${[...m01Stores].join(',')}`)
  const m01FilterCashier = await call('GET', '/api/admin/accounts?roleCode=CASHIER', { token: manager01 })
  const m01FilterMgr = await call('GET', '/api/admin/accounts?roleCode=MANAGER', { token: manager01 })
  const m01FilterHq = await call('GET', '/api/admin/accounts?roleCode=HQ_ADMIN', { token: manager01 })
  check('店长筛选 CASHIER 成功；筛选 MANAGER / HQ_ADMIN 被拒 403', m01FilterCashier.status === 200 && m01FilterMgr.status === 403 && m01FilterHq.status === 403, `cashier=${m01FilterCashier.status} manager=${m01FilterMgr.status} hq=${m01FilterHq.status}`)

  const m01CreateMgr = await createAccount(manager01, undefined, `acch_m01mgr_${SUFFIX}`, 'MANAGER')
  check('店长新增店长被拒 403', m01CreateMgr.status === 403 && m01CreateMgr.json?.code === 403, `code=${m01CreateMgr.json?.code}`)

  const m01UpdateStaff = await call('PUT', `/api/admin/accounts/${staff1Id}`, { token: manager01, body: updateBody('收银员改名', 'CASHIER', 1) })
  const m01DisableStaff = await call('PUT', `/api/admin/accounts/${staff1Id}`, { token: manager01, body: updateBody('收银员改名', 'CASHIER', 0) })
  const m01EnableStaff = await call('PUT', `/api/admin/accounts/${staff1Id}`, { token: manager01, body: updateBody('收银员改名', 'CASHIER', 1) })
  const m01ResetStaff = await resetPwd(manager01, staff1Id)
  check('店长可改/停用/启用/重置本店收银员', m01UpdateStaff.json?.code === 0 && m01DisableStaff.json?.code === 0 && m01EnableStaff.json?.code === 0 && m01ResetStaff.json?.code === 0, `upd=${m01UpdateStaff.json?.code} dis=${m01DisableStaff.json?.code} en=${m01EnableStaff.json?.code} rst=${m01ResetStaff.json?.code}`)

  const m01UpdateMgr = await call('PUT', `/api/admin/accounts/${mgrId}`, { token: manager01, body: updateBody('越级改店长', 'MANAGER', 1) })
  const m01ResetMgr = await resetPwd(manager01, mgrId)
  check('店长改/重置同店其他店长被拒 403', m01UpdateMgr.status === 403 && m01UpdateMgr.json?.code === 403 && m01ResetMgr.status === 403 && m01ResetMgr.json?.code === 403, `upd=${m01UpdateMgr.status} rst=${m01ResetMgr.status}`)

  const m01CreateOther = await createAccount(manager01, 2, `acch_m01x_${SUFFIX}`, 'CASHIER')
  const m01UpdateOther = await call('PUT', `/api/admin/accounts/${staff2Id}`, { token: manager01, body: updateBody('跨店改', 'CASHIER', 0) })
  const m01ResetOther = await resetPwd(manager01, staff2Id)
  check('店长跨店新增/改/重置他店收银员被拒 403', m01CreateOther.status === 403 && m01UpdateOther.status === 403 && m01ResetOther.status === 403, `create=${m01CreateOther.status} upd=${m01UpdateOther.status} rst=${m01ResetOther.status}`)

  const m02List = await call('GET', '/api/admin/accounts?pageSize=100', { token: manager02 })
  const m02Rows = listOf(m02List.json)
  check('manager02 列表只含 S002 员工账号（CASHIER）', m02List.status === 200 && m02Rows.length > 0 && m02Rows.every((x) => x.roleCode === 'CASHIER' && x.storeId === 2), `total=${m02Rows.length}`)

  const cashierList = await call('GET', '/api/admin/accounts', { token: cashier01 })
  check('收银员访问员工账号接口 403', cashierList.status === 403 && cashierList.json?.code === 403, `http=${cashierList.status}`)

  // 校验示例账号未被越级改动
  const cashierRealName = mysql("SELECT real_name FROM sys_user WHERE username='cashier01';")
  check('演示账号 cashier01 未被总部越级修改', cashierRealName === '李收银', `realName=${cashierRealName}`)
}

try {
  await main()
} catch (e) {
  fail++
  log('FAIL  执行异常 — ' + (e && e.stack ? e.stack : e))
} finally {
  try {
    const names = created.map((x) => `'${x}'`).join(',')
    if (names) {
      const ids = mysql(`SELECT id FROM sys_user WHERE username IN (${names});`).split(/\s+/).filter(Boolean)
      if (ids.length) {
        mysql(`DELETE FROM operation_log WHERE object_type='sys_user' AND object_id IN (${ids.join(',')});`)
        mysql(`DELETE FROM sys_user WHERE id IN (${ids.join(',')});`)
      }
      const left = mysql(`SELECT COUNT(*) FROM sys_user WHERE username LIKE 'acch_%';`)
      log(`清理完成：临时账号已删除（acch_ 残留=${left}）`)
    }
  } catch (e) {
    log('清理失败：' + String(e.stderr || e.message || e).slice(0, 300))
  }
  log(`合计 ${pass + fail} 项，通过 ${pass}，失败 ${fail}`)
  process.exit(fail ? 1 : 0)
}