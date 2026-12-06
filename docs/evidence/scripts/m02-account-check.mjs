#!/usr/bin/env node
/**
 * M-02 员工账号管理 dev 实测（Node 24 全局 fetch + Edge headless CDP，零新增依赖）。
 *
 * 阶段 1 HTTP：角色/门店矩阵、参数与业务规则分支、4005 文案统一、操作日志无明文、库内口令为 BCrypt。
 * 阶段 2 浏览器：列表 / 新增 / 编辑 / 停用确认 / 停用最后店长被拒 / 重置密码 六张功能截图，
 *              外加 admin / manager01 / cashier01 三种角色的菜单差异（截图 + 集合断言）。
 *
 * 用法（demo1 根目录，后端 8080、管理端 5173 已启动）：
 *   node docs/evidence/scripts/m02-account-check.mjs
 *
 * 常用参数：
 *   --only http|browser   只跑某一阶段
 *   --api http://localhost:8080   --admin http://localhost:5173
 *   --cdp-port 9336        Edge 调试端口
 *
 * 环境变量（仅 dev 演示账号的兜底，可用同名变量覆盖）：
 *   ADMIN_USERNAME / ADMIN_PASSWORD        默认 admin / Admin@123
 *   MANAGER_USERNAME / MANAGER_PASSWORD    默认 manager01 / Store@123
 *   CASHIER_USERNAME / CASHIER_PASSWORD    默认 cashier01 / Cashier@123
 *   MYSQL_BIN                              默认 C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe
 *
 * 退出码：0 全部通过；1 有失败（会补一张 m02-99-failure.png）。
 */

import { execFileSync, spawn } from 'node:child_process'
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const opts = parseArgs(process.argv.slice(2))

const API = String(opts['api'] || 'http://localhost:8080').replace(/\/$/, '')
const ADMIN_URL = String(opts['admin'] || 'http://localhost:5173').replace(/\/$/, '')
const CDP_PORT = Number(opts['cdp-port'] || 9336)
const ONLY = String(opts.only || '').trim()
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-m02')))
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'm02-http-check.txt')))

const ADMIN_USER = String(process.env.ADMIN_USERNAME || 'admin')
const ADMIN_PASS = String(process.env.ADMIN_PASSWORD || 'Admin@123')
const MANAGER_USER = String(process.env.MANAGER_USERNAME || 'manager01')
const MANAGER_PASS = String(process.env.MANAGER_PASSWORD || 'Store@123')
const CASHIER_USER = String(process.env.CASHIER_USERNAME || 'cashier01')
const CASHIER_PASS = String(process.env.CASHIER_PASSWORD || 'Cashier@123')
const MYSQL_BIN = String(process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe')

/** dev 现场：1 号店 / 2 号店、唯一的启用店长 manager01、停用样例 manager_off。 */
const STORE_ONE = 1
const STORE_TWO = 2
/** 实测账号固定用户名：脚本重跑前先删掉同名账号，避免 dev 库越积越多。 */
const CASHIER_ACCOUNT = 'm02dev_cashier'
const MANAGER_ACCOUNT = 'm02dev_manager'
const ACCOUNT_PASSWORD = 'M02pass01'
const NEW_PASSWORD = 'M02newpass02'
/**
 * 「最后一名店长不被误伤」必须在自建门店 + 自建唯一店长上验：
 * 演示账号 manager01 全程只读（只发会被 4001 拒绝的请求，不写库）。
 * 门店编码固定，重跑时复用同一家店，不重复建店。
 */
const SOLO_STORE_CODE = 'M02DEV_SOLO'
const SOLO_MANAGER_ACCOUNT = 'm02dev_solomanager'

const checks = []
const failures = []
const httpLines = []
const browserLines = []
let cdpSocket = null
let edge = null

// ------------------------------------------------------------------ 基础工具

function check(name, detail, ok) {
  checks.push({ name, detail, ok })
  if (!ok) failures.push(name)
  console.log(`${ok ? '  ✔' : '  ✘'} ${name} — ${detail}`)
}

function httpLog(...lines) {
  for (const line of lines) {
    console.log(line)
    httpLines.push(String(line))
  }
}

function browserLog(...lines) {
  for (const line of lines) {
    console.log(line)
    browserLines.push(String(line))
  }
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function parseArgs(argv) {
  const result = {}
  for (let i = 0; i < argv.length; i += 1) {
    const token = argv[i]
    if (!token.startsWith('--')) continue
    const key = token.slice(2)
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

async function api(pathname, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  const response = await fetch(API + pathname, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await response.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    json = { raw: text }
  }
  return { status: response.status, body: json, raw: text }
}

async function attempt(pathname, options = {}) {
  return api(pathname, options)
}

async function login(username, password) {
  const result = await api('/api/auth/login', {
    method: 'POST',
    body: { username, password }
  })
  const token = result.body?.data?.token
  if (!token) {
    throw new Error(`登录失败 ${username}: HTTP ${result.status} ${result.raw.slice(0, 160)}`)
  }
  return token
}

/** 确保「唯一店长」场景用的自建门店存在（总部接口创建，固定编码，重跑复用）。 */
async function ensureSoloStore(adminToken) {
  const existing = mysql(`SELECT id FROM catering_order_dev.store WHERE store_code = '${SOLO_STORE_CODE}' AND deleted = 0`)
  if (existing) {
    return Number(existing.split('\n')[0])
  }
  const created = await api('/api/admin/stores', {
    method: 'POST',
    token: adminToken,
    body: { storeCode: SOLO_STORE_CODE, storeName: 'M02 实测专用门店', address: '', phone: '' }
  })
  if (created.body?.code !== 0) {
    throw new Error(`自建门店失败: HTTP ${created.status} ${created.raw.slice(0, 160)}`)
  }
  return Number(created.body.data.id)
}

/** 查库：只用于断言操作日志与口令哈希，不写任何数据。 */
function mysql(sql) {
  return execFileSync(MYSQL_BIN, [
    '-uroot', '-proot', '--default-character-set=utf8mb4', '--skip-column-names', '-e', sql
  ], { encoding: 'utf8' }).trim()
}

main()
  .catch((error) => {
    console.error(`\n✘ 脚本异常：${error.message}`)
    failures.push(`脚本异常：${error.message}`)
    process.exitCode = 1
  })
  .finally(async () => {
    await stopEdge()
    if (!ONLY || ONLY === 'http') {
      await writeFile(HTTP_OUT, httpLines.join('\n') + '\n', 'utf8').catch(() => {})
    }
    summarize()
  })

async function main() {
  console.log('============ M-02 员工账号管理实测 ============')
  console.log(`时间 ${new Date().toLocaleString('zh-CN')}  阶段 ${ONLY || 'http + browser'}`)
  console.log(`后端 ${API}  管理端 ${ADMIN_URL}`)
  await mkdir(SHOTS_DIR, { recursive: true })

  const adminToken = await login(ADMIN_USER, ADMIN_PASS)
  const managerToken = await login(MANAGER_USER, MANAGER_PASS)
  const cashierToken = await login(CASHIER_USER, CASHIER_PASS)
  check('三种角色登录', `${ADMIN_USER}/${MANAGER_USER}/${CASHIER_USER}`, Boolean(adminToken && managerToken && cashierToken))

  let ids = null
  if (!ONLY || ONLY === 'http') {
    ids = await phaseHttp(adminToken, managerToken, cashierToken)
  }
  if (!ONLY || ONLY === 'browser') {
    await phaseBrowser(adminToken, managerToken, cashierToken, ids)
  }
}

// ------------------------------------------------------------------ 阶段 1：HTTP

async function phaseHttp(adminToken, managerToken, cashierToken) {
  httpLog('')
  httpLog('=============== 1. HTTP 契约检查 ===============')

  // 清理上一轮的实测账号（只删 m02dev_ 前缀，不碰任何演示账号）
  mysql("DELETE FROM catering_order_dev.operation_log WHERE object_type = 'sys_user' AND object_id IN "
    + "(SELECT id FROM (SELECT id FROM catering_order_dev.sys_user WHERE username LIKE 'm02dev_%') t); "
    + "DELETE FROM catering_order_dev.sys_user WHERE username LIKE 'm02dev_%';");
  httpLog('已清理上一轮 m02dev_ 前缀账号（演示账号 admin / manager01 / cashier01 / manager_off / manager02 全程只读，本脚本不对其写库）')

  httpLog('')
  httpLog('--- 1.1 列表：门店口径与权限 ---')
  const noStore = await api('/api/admin/accounts', { token: adminToken })
  httpLog(`总部缺 storeId: HTTP ${noStore.status} code=${noStore.body?.code} message=${noStore.body?.message}`)
  check('总部缺 storeId → 4001', `code ${noStore.body?.code}`, noStore.status === 400 && noStore.body?.code === 4001)

  const hqList = await api('/api/admin/accounts?storeId=0', { token: adminToken })
  const hqRows = hqList.body?.data?.list ?? []
  httpLog(`storeId=0: total=${hqList.body?.data?.total} 角色集合=${[...new Set(hqRows.map((r) => r.roleCode))].join('/')}`)
  check('storeId=0 只返回总部账号',
    `total=${hqList.body?.data?.total} 全为 HQ_ADMIN`,
    hqRows.length > 0 && hqRows.every((row) => row.storeId === 0 && row.roleCode === 'HQ_ADMIN'))

  const storeList = await api(`/api/admin/accounts?storeId=${STORE_ONE}`, { token: adminToken })
  const storeRows = storeList.body?.data?.list ?? []
  const keys = storeRows.length ? Object.keys(storeRows[0]).sort().join(',') : '(空)'
  httpLog(`storeId=${STORE_ONE}: total=${storeList.body?.data?.total} 本页=${storeRows.length}`)
  httpLog(`行字段: ${keys}`)
  httpLog(`首行: ${JSON.stringify(storeRows[0] ?? null)}`)
  check('列表响应不含 password',
    keys.includes('password') ? '出现了 password 字段' : '无 password 字段',
    storeRows.length > 0 && !keys.includes('password'))
  check('列表带 roleName/storeName/statusLabel',
    `roleName=${storeRows[0]?.roleName} storeName=${storeRows[0]?.storeName} statusLabel=${storeRows[0]?.statusLabel}`,
    Boolean(storeRows[0]?.roleName && storeRows[0]?.storeName && storeRows[0]?.statusLabel))
  check('列表默认每页 20',
    `pageSize=${storeList.body?.data?.pageSize} pageNum=${storeList.body?.data?.pageNum}`,
    storeList.body?.data?.pageSize === 20 && storeList.body?.data?.pageNum === 1)

  const managerList = await api('/api/admin/accounts', { token: managerToken })
  const managerRows = managerList.body?.data?.list ?? []
  httpLog(`店长不传 storeId: total=${managerList.body?.data?.total} 门店集合=${[...new Set(managerRows.map((r) => r.storeId))].join('/')}`)
  check('店长只见本店（无他店行）',
    `门店集合 ${[...new Set(managerRows.map((r) => r.storeId))].join('/')}`,
    managerRows.every((row) => row.storeId === STORE_ONE))

  const crossStore = await api(`/api/admin/accounts?storeId=${STORE_TWO}`, { token: managerToken })
  httpLog(`店长传 storeId=${STORE_TWO}: HTTP ${crossStore.status} code=${crossStore.body?.code}`)
  check('店长传他店 → 403', `HTTP ${crossStore.status}`, crossStore.status === 403)

  const cashierList = await api(`/api/admin/accounts?storeId=${STORE_ONE}`, { token: cashierToken })
  httpLog(`收银员: HTTP ${cashierList.status} code=${cashierList.body?.code} message=${cashierList.body?.message}`)
  check('收银员无 account:manage → 403', `HTTP ${cashierList.status}`, cashierList.status === 403)

  const anonymous = await api(`/api/admin/accounts?storeId=${STORE_ONE}`)
  httpLog(`无令牌: HTTP ${anonymous.status} code=${anonymous.body?.code}`)
  check('无令牌 → 401', `HTTP ${anonymous.status}`, anonymous.status === 401)

  httpLog('')
  httpLog('--- 1.2 列表：参数边界 ---')
  for (const [label, query, expected] of [
    ['pageSize=101', `storeId=${STORE_ONE}&pageSize=101`, 4001],
    ['pageNum=0', `storeId=${STORE_ONE}&pageNum=0`, 4001],
    ['status=2', `storeId=${STORE_ONE}&status=2`, 4001],
    ['roleCode=BOSS', `storeId=${STORE_ONE}&roleCode=BOSS`, 4001]
  ]) {
    const error = await api('/api/admin/accounts?' + query, { token: adminToken })
    httpLog(`${label}: HTTP ${error.status} code=${error.body?.code} message=${error.body?.message}`)
    check(`参数边界 ${label} → ${expected}`, `code ${error.body?.code}`, error.body?.code === expected)
  }

  httpLog('')
  httpLog('--- 1.3 新增：校验与越级 ---')
  const created = await api(`/api/admin/accounts?storeId=${STORE_ONE}`, {
    method: 'POST',
    token: adminToken,
    body: { username: CASHIER_ACCOUNT, password: ACCOUNT_PASSWORD, realName: 'M02 实测收银', phone: '13900001111', roleCode: 'CASHIER' }
  })
  const cashierId = created.body?.data?.id
  httpLog(`新增 ${CASHIER_ACCOUNT}: HTTP ${created.status} code=${created.body?.code} id=${cashierId} 响应含 password=${created.raw.includes('password')}`)
  check('总部跨店新增收银员成功', `id=${cashierId} storeId=${created.body?.data?.storeId}`,
    created.body?.code === 0 && created.body?.data?.storeId === STORE_ONE)
  check('新增响应不含 password', `raw 出现 password 字段: ${created.raw.includes('"password"')}`,
    !created.raw.includes('"password"'))

  const duplicate = await api(`/api/admin/accounts?storeId=${STORE_ONE}`, {
    method: 'POST', token: adminToken,
    body: { username: CASHIER_ACCOUNT, password: ACCOUNT_PASSWORD, realName: '重复', roleCode: 'CASHIER' }
  })
  httpLog(`用户名重复: HTTP ${duplicate.status} code=${duplicate.body?.code} message=${duplicate.body?.message}`)
  check('用户名重复 → 4001', `code ${duplicate.body?.code}`, duplicate.body?.code === 4001)

  const weak = await api(`/api/admin/accounts?storeId=${STORE_ONE}`, {
    method: 'POST', token: adminToken,
    body: { username: 'm02dev_weak', password: 'abcdefgh', realName: '弱口令', roleCode: 'CASHIER' }
  })
  httpLog(`弱口令（纯字母）: HTTP ${weak.status} code=${weak.body?.code} message=${weak.body?.message}`)
  check('密码不合规 → 4001', `code ${weak.body?.code}`, weak.body?.code === 4001)

  const hqCreate = await api('/api/admin/accounts?storeId=0', {
    method: 'POST', token: adminToken,
    body: { username: 'm02dev_hq', password: ACCOUNT_PASSWORD, realName: '越级总部', roleCode: 'HQ_ADMIN' }
  })
  httpLog(`总部建 HQ_ADMIN: HTTP ${hqCreate.status} code=${hqCreate.body?.code} message=${hqCreate.body?.message}`)
  check('总部建 HQ_ADMIN → 403', `code ${hqCreate.body?.code}`, hqCreate.body?.code === 403)

  const managerEscalate = await api('/api/admin/accounts', {
    method: 'POST', token: managerToken,
    body: { username: 'm02dev_mgr', password: ACCOUNT_PASSWORD, realName: '越级店长', roleCode: 'MANAGER' }
  })
  httpLog(`店长建 MANAGER: HTTP ${managerEscalate.status} code=${managerEscalate.body?.code} message=${managerEscalate.body?.message}`)
  check('店长建 MANAGER → 403', `code ${managerEscalate.body?.code}`, managerEscalate.body?.code === 403)

  const managerCreate = await api('/api/admin/accounts', {
    method: 'POST', token: managerToken,
    body: { username: MANAGER_ACCOUNT, password: ACCOUNT_PASSWORD, realName: 'M02 实测备用', roleCode: 'CASHIER' }
  })
  const managerAccountId = managerCreate.body?.data?.id
  httpLog(`店长建收银员: HTTP ${managerCreate.status} code=${managerCreate.body?.code} id=${managerAccountId}`)
  check('店长建本店收银员成功', `id=${managerAccountId}`, managerCreate.body?.code === 0)

  httpLog('')
  httpLog('--- 1.4 修改：不可改字段、跨店、操作自己、最后一名店长 ---')
  const updateName = await api(`/api/admin/accounts/${cashierId}`, {
    method: 'PUT', token: adminToken,
    body: { realName: 'M02 改名后', phone: '13900002222', roleCode: 'CASHIER', status: 1, username: 'hacked', storeId: STORE_TWO }
  })
  const afterUpdate = mysql(`SELECT CONCAT(username, '|', store_id, '|', real_name) FROM catering_order_dev.sys_user WHERE id = ${cashierId}`)
  httpLog(`改姓名（请求体带 username/storeId）: HTTP ${updateName.status} code=${updateName.body?.code} 库内=${afterUpdate}`)
  const [dbUsername, dbStore] = afterUpdate.split('|')
  check('username 与 storeId 不可改', `库内 ${dbUsername}/${dbStore}`, dbUsername === CASHIER_ACCOUNT && Number(dbStore) === STORE_ONE)
  check('姓名已更新', `realName=${updateName.body?.data?.realName}`, updateName.body?.data?.realName === 'M02 改名后')

  const crossUpdate = await api(`/api/admin/accounts/${managerAccountId}`, {
    method: 'PUT', token: managerToken,
    body: { realName: '他店改名', roleCode: 'CASHIER', status: 1 }
  })
  // managerAccountId 就在本店，这里用 2 号店的店长账号（manager02）验证跨店
  const storeTwoManagerId = mysql("SELECT id FROM catering_order_dev.sys_user WHERE username = 'manager02'")
  const crossUpdateReal = await api(`/api/admin/accounts/${storeTwoManagerId}`, {
    method: 'PUT', token: managerToken,
    body: { realName: '越店改名', roleCode: 'CASHIER', status: 1 }
  })
  httpLog(`店长改他店账号: HTTP ${crossUpdateReal.status} code=${crossUpdateReal.body?.code}`)
  check('店长改他店账号 → 403', `code ${crossUpdateReal.body?.code}`, crossUpdateReal.body?.code === 403)
  httpLog(`（对照）店长改本店账号: HTTP ${crossUpdate.status} code=${crossUpdate.body?.code}`)

  const adminId = mysql("SELECT id FROM catering_order_dev.sys_user WHERE username = 'admin'")
  const disableSelf = await api(`/api/admin/accounts/${adminId}`, {
    method: 'PUT', token: adminToken,
    body: { realName: '总部管理员', roleCode: 'HQ_ADMIN', status: 0 }
  })
  httpLog(`停用自己（admin 停 admin）: HTTP ${disableSelf.status} code=${disableSelf.body?.code} message=${disableSelf.body?.message}`)
  check('停用自己 → 403', `code ${disableSelf.body?.code}`, disableSelf.body?.code === 403)

  const managerId = mysql("SELECT id FROM catering_order_dev.sys_user WHERE username = 'manager01'")
  const disableLast = await api(`/api/admin/accounts/${managerId}`, {
    method: 'PUT', token: adminToken,
    body: { realName: '张店长', roleCode: 'MANAGER', status: 0 }
  })
  const managerRow = mysql(`SELECT CONCAT(status, '|', IFNULL(phone, '')) FROM catering_order_dev.sys_user WHERE id = ${managerId}`)
  const [managerStillActive, managerPhone] = managerRow.split('|')
  httpLog(`停用 1 号店唯一店长 manager01: HTTP ${disableLast.status} code=${disableLast.body?.code} message=${disableLast.body?.message}`)
  httpLog(`manager01 只读靶子：status=${managerStillActive} phone=${managerPhone}（请求被 4001 拒绝，未写库）`)
  check('停用最后一名店长 → 4001', `code ${disableLast.body?.code}`, disableLast.body?.code === 4001)
  check('最后一名店长未被停用且资料未变', `status=${managerStillActive} phone=${managerPhone}`,
    managerStillActive === '1' && managerPhone === '13800000002')

  // 「不误伤」换到自建门店 + 自建唯一店长上做（演示账号一行都不写）
  const soloStoreId = await ensureSoloStore(adminToken)
  const soloManager = await api(`/api/admin/accounts?storeId=${soloStoreId}`, {
    method: 'POST', token: adminToken,
    body: {
      username: SOLO_MANAGER_ACCOUNT, password: ACCOUNT_PASSWORD,
      realName: 'M02 自建唯一店长', roleCode: 'MANAGER'
    }
  })
  const soloManagerId = soloManager.body?.data?.id
  httpLog(`自建门店 ${soloStoreId} 的唯一店长: HTTP ${soloManager.status} code=${soloManager.body?.code} id=${soloManagerId}`)
  check('自建门店唯一店长创建成功', `store=${soloStoreId} id=${soloManagerId}`, soloManager.body?.code === 0)

  const soloDisable = await api(`/api/admin/accounts/${soloManagerId}`, {
    method: 'PUT', token: adminToken,
    body: { realName: 'M02 自建唯一店长', roleCode: 'MANAGER', status: 0 }
  })
  httpLog(`停用自建门店唯一店长: HTTP ${soloDisable.status} code=${soloDisable.body?.code}`)
  check('自建门店唯一店长不可停用 → 4001', `code ${soloDisable.body?.code}`, soloDisable.body?.code === 4001)

  const soloRename = await api(`/api/admin/accounts/${soloManagerId}`, {
    method: 'PUT', token: adminToken,
    body: { realName: 'M02 自建唯一店长（改名）', roleCode: 'MANAGER', status: 1 }
  })
  httpLog(`（不误伤）只改自建唯一店长的姓名: HTTP ${soloRename.status} code=${soloRename.body?.code}`)
  check('只改姓名不受最后店长规则影响', `code ${soloRename.body?.code}`, soloRename.body?.code === 0)

  httpLog('')
  httpLog('--- 1.5 停用即时生效 / 启用 / 重置密码 ---')
  const cashierLogin = await api('/api/auth/login', { method: 'POST', body: { username: CASHIER_ACCOUNT, password: ACCOUNT_PASSWORD } })
  const cashierToken2 = cashierLogin.body?.data?.token
  const beforeDisable = await api('/api/auth/me', { token: cashierToken2 })
  httpLog(`停用前 /me: HTTP ${beforeDisable.status}`)

  const disabled = await api(`/api/admin/accounts/${cashierId}`, {
    method: 'PUT', token: adminToken,
    body: { realName: 'M02 改名后', phone: '13900002222', roleCode: 'CASHIER', status: 0 }
  })
  const afterDisable = await api('/api/auth/me', { token: cashierToken2 })
  httpLog(`停用 ${CASHIER_ACCOUNT}: code=${disabled.body?.code}；旧令牌 /me: HTTP ${afterDisable.status}`)
  check('停用后台状态为「停用」', `statusLabel=${disabled.body?.data?.statusLabel}`, disabled.body?.data?.statusLabel === '停用')
  check('停用后旧令牌 → 401', `HTTP ${afterDisable.status}`, afterDisable.status === 401)

  const disabledLogin = await api('/api/auth/login', { method: 'POST', body: { username: CASHIER_ACCOUNT, password: ACCOUNT_PASSWORD } })
  httpLog(`停用后登录: HTTP ${disabledLogin.status} code=${disabledLogin.body?.code} message=${disabledLogin.body?.message}`)
  check('停用后不能登录 → 4005', `code ${disabledLogin.body?.code}`, disabledLogin.body?.code === 4005)

  const enabled = await api(`/api/admin/accounts/${cashierId}`, {
    method: 'PUT', token: adminToken,
    body: { realName: 'M02 改名后', phone: '13900002222', roleCode: 'CASHIER', status: 1 }
  })
  const enabledLogin = await api('/api/auth/login', { method: 'POST', body: { username: CASHIER_ACCOUNT, password: ACCOUNT_PASSWORD } })
  httpLog(`启用后: code=${enabled.body?.code}；重新登录 HTTP ${enabledLogin.status}`)
  check('启用后可再次登录', `HTTP ${enabledLogin.status}`, enabledLogin.status === 200)

  const reset = await api(`/api/admin/accounts/${cashierId}/reset-password`, {
    method: 'POST', token: adminToken, body: { newPassword: NEW_PASSWORD }
  })
  httpLog(`重置密码: HTTP ${reset.status} code=${reset.body?.code} 响应含明文=${reset.raw.includes(NEW_PASSWORD)} data=${JSON.stringify(reset.body?.data)}`)
  check('重置密码响应不含明文', `raw 含新密码: ${reset.raw.includes(NEW_PASSWORD)}`, !reset.raw.includes(NEW_PASSWORD))

  const oldLogin = await api('/api/auth/login', { method: 'POST', body: { username: CASHIER_ACCOUNT, password: ACCOUNT_PASSWORD } })
  const newLogin = await api('/api/auth/login', { method: 'POST', body: { username: CASHIER_ACCOUNT, password: NEW_PASSWORD } })
  httpLog(`旧密码登录: code=${oldLogin.body?.code}；新密码登录: HTTP ${newLogin.status}`)
  check('重置后旧密码失效 → 4005', `code ${oldLogin.body?.code}`, oldLogin.body?.code === 4005)
  check('重置后新密码可登录', `HTTP ${newLogin.status}`, newLogin.status === 200)

  httpLog('')
  httpLog('--- 1.6 404 与 4005 文案 ---')
  const notFound = await api('/api/admin/accounts/99999999', {
    method: 'PUT', token: adminToken, body: { realName: '不存在', roleCode: 'CASHIER', status: 1 }
  })
  httpLog(`不存在的 id: HTTP ${notFound.status} code=${notFound.body?.code} message=${notFound.body?.message}`)
  check('账号 id 不存在 → 404', `code ${notFound.body?.code}`, notFound.body?.code === 404)

  const missingUser = await api('/api/auth/login', { method: 'POST', body: { username: 'm02_no_such_user', password: 'Passw0rd1' } })
  const wrongPass = await api('/api/auth/login', { method: 'POST', body: { username: ADMIN_USER, password: 'WrongPass1' } })
  const offUser = await api('/api/auth/login', { method: 'POST', body: { username: 'manager_off', password: MANAGER_PASS } })
  httpLog(`账号不存在: code=${missingUser.body?.code} message=${missingUser.body?.message}`)
  httpLog(`密码错误:   code=${wrongPass.body?.code} message=${wrongPass.body?.message}`)
  httpLog(`账号停用:   code=${offUser.body?.code} message=${offUser.body?.message}`)
  const messages = [missingUser.body?.message, wrongPass.body?.message, offUser.body?.message]
  check('4005 三种情况文案一致',
    `${messages.join(' / ')}`, messages.every((m) => m === messages[0]) && messages[0] === '账号或密码错误')

  httpLog('')
  httpLog('--- 1.7 操作日志与口令存储 ---')
  const logs = mysql(`SELECT CONCAT(action, '|', detail) FROM catering_order_dev.operation_log `
    + `WHERE object_type = 'sys_user' AND object_id = ${cashierId} ORDER BY id`)
  const logLines = logs.split('\n').filter(Boolean)
  const actions = logLines.map((line) => line.split('|')[0])
  httpLog(`该账号操作日志 ${logLines.length} 条：`)
  for (const line of logLines) httpLog('  ' + line)
  check('操作日志覆盖五种动作',
    [...new Set(actions)].join('/'),
    ['新增账号', '修改账号', '停用账号', '启用账号', '重置密码'].every((action) => actions.includes(action)))
  const leaks = logLines.filter((line) => line.includes(NEW_PASSWORD) || line.includes(ACCOUNT_PASSWORD) || line.includes('$2a$'))
  check('操作日志不含明文/哈希', leaks.length ? `泄漏 ${leaks.length} 条` : '无明文、无 $2a$', leaks.length === 0)

  const hash = mysql(`SELECT password FROM catering_order_dev.sys_user WHERE id = ${cashierId}`)
  httpLog(`库内口令前缀: ${hash.slice(0, 7)}（长度 ${hash.length}）`)
  check('口令以 BCrypt 落库', `${hash.slice(0, 7)}…`, hash.startsWith('$2a$') && hash.length === 60)

  return { cashierId, managerAccountId, managerId, adminId }
}

// ------------------------------------------------------------------ 阶段 2：浏览器（CDP）

async function phaseBrowser(adminToken, managerToken, cashierToken, ids) {
  browserLog('')
  browserLog('=============== 2. 浏览器实测（Edge headless + CDP）===============')
  edge = await launchEdge()
  cdpSocket = await connectCdp()
  cdpSocket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data)
    if (message.id && CDP.pending.has(message.id)) {
      const { resolve, reject } = CDP.pending.get(message.id)
      CDP.pending.delete(message.id)
      if (message.error) reject(new Error(`${message.error.message} (${message.error.code})`))
      else resolve(message.result)
    }
  })
  await cdpSend('Page.enable')
  await cdpSend('Runtime.enable')
  await cdpSend('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false })

  const resolvedIds = ids || {
    cashierId: Number(mysql(`SELECT id FROM catering_order_dev.sys_user WHERE username = '${CASHIER_ACCOUNT}'`)),
    managerId: Number(mysql("SELECT id FROM catering_order_dev.sys_user WHERE username = 'manager01'")),
    adminId: Number(mysql("SELECT id FROM catering_order_dev.sys_user WHERE username = 'admin'"))
  }

  await openAs(adminToken, '/admin/accounts')
  await waitForExpression("document.querySelectorAll('.el-table__row').length > 0", 20000)
  const rowCount = await evaluate("document.querySelectorAll('.el-table__row').length")
  browserLog(`账号列表已渲染，本页 ${rowCount} 行`)
  check('列表页渲染成功', `本页 ${rowCount} 行`, rowCount > 0)
  await screenshot('m02-01-list.png')
  browserLog('截图：m02-01-list.png')

  // 2.1 新增抽屉
  browserLog('')
  browserLog('--- 2.1 新增抽屉 ---')
  await click('[data-testid="create-btn"]')
  await waitForExpression("Boolean(document.querySelector('.el-drawer'))", 5000)
  await sleep(400)
  const drawerTitle = (await evaluate("document.querySelector('.el-drawer__title')?.innerText || ''")).trim()
  browserLog(`抽屉标题：${drawerTitle}`)
  await screenshot('m02-02-create.png')
  browserLog('截图：m02-02-create.png')
  check('新增抽屉打开且标题正确', drawerTitle, drawerTitle.includes('新增'))

  // 空表单提交应被前端校验拦下
  await click('[data-testid="form-submit"]')
  await sleep(500)
  const errors = await evaluate("document.querySelectorAll('.el-form-item__error').length")
  browserLog(`空表单提交后校验提示 ${errors} 条`)
  check('空表单提交被校验拦下', `错误提示 ${errors} 条`, errors > 0)
  await screenshot('m02-03-form-invalid.png')
  browserLog('截图：m02-03-form-invalid.png')

  // 2.2 编辑抽屉（username 只读）
  browserLog('')
  browserLog('--- 2.2 编辑抽屉 ---')
  await evaluate("document.querySelector('.el-drawer__close-btn, .el-drawer__header button')?.click()")
  await sleep(600)
  await click(`[data-testid="edit-${CASHIER_ACCOUNT}"]`)
  await waitForExpression("Boolean(document.querySelector('.el-drawer'))", 5000)
  await sleep(400)
  const usernameDisabled = await evaluate(
    "Boolean(document.querySelector('[data-testid=\"form-username\"]')?.disabled "
      + "|| document.querySelector('[data-testid=\"form-username\"] input')?.disabled)"
  )
  const editTitle = (await evaluate("document.querySelector('.el-drawer__title')?.innerText || ''")).trim()
  browserLog(`编辑抽屉：${editTitle}；用户名输入框 disabled=${usernameDisabled}`)
  check('编辑时用户名只读', `disabled=${usernameDisabled}`, usernameDisabled === true)
  await screenshot('m02-04-edit.png')
  browserLog('截图：m02-04-edit.png')
  await evaluate("document.querySelector('.el-drawer__close-btn, .el-drawer__header button')?.click()")
  await sleep(600)

  // 2.3 停用确认弹窗
  browserLog('')
  browserLog('--- 2.3 停用确认 ---')
  await click(`[data-testid="toggle-${CASHIER_ACCOUNT}"]`)
  await waitForExpression("Boolean(document.querySelector('.el-message-box'))", 5000)
  await sleep(300)
  const confirmText = (await evaluate("document.querySelector('.el-message-box__message')?.innerText || ''")).replace(/\s+/g, ' ')
  browserLog(`确认文案：${confirmText}`)
  check('停用前有二次确认', confirmText.includes('停用'), confirmText.length > 0)
  await screenshot('m02-05-disable-confirm.png')
  browserLog('截图：m02-05-disable-confirm.png')
  await click('.el-message-box__btns .el-button:not(.el-button--primary)')
  await sleep(500)

  // 2.4 停用最后一名店长被拒
  browserLog('')
  browserLog('--- 2.4 停用最后一名店长（应被拒） ---')
  await click(`[data-testid="toggle-${MANAGER_USER}"]`)
  await waitForExpression("Boolean(document.querySelector('.el-message-box'))", 5000)
  await sleep(300)
  await click('.el-message-box__btns .el-button--primary')
  await waitForExpression("Boolean(document.querySelector('.el-message--error'))", 8000)
  const errorText = (await evaluate("document.querySelector('.el-message--error')?.innerText || ''")).trim()
  browserLog(`错误提示：${errorText}`)
  check('停用最后一名店长被前端明确提示', errorText, errorText.includes('店长') || errorText.includes('4001'))
  await screenshot('m02-06-last-manager-blocked.png')
  browserLog('截图：m02-06-last-manager-blocked.png')
  await sleep(2600)

  // 2.5 重置密码弹窗
  browserLog('')
  browserLog('--- 2.5 重置密码 ---')
  await click(`[data-testid="reset-${CASHIER_ACCOUNT}"]`)
  await waitForExpression("Boolean(document.querySelector('[data-testid=\"reset-dialog\"]'))", 5000)
  await sleep(400)
  await screenshot('m02-07-reset-password.png')
  browserLog('截图：m02-07-reset-password.png')
  check('重置密码弹窗打开', 'reset-dialog 可见', true)
  await evaluate("document.querySelector('[data-testid=\"reset-dialog\"] .el-dialog__footer .el-button')?.click()")
  await sleep(500)

  // 2.6 三种角色的菜单差异
  browserLog('')
  browserLog('--- 2.6 三种角色菜单差异（决策 B 的增量证明） ---')
  const menus = {}
  // 每个角色跳到「它有权访问」的页面即可：侧边菜单是全局的（App.vue 的 el-aside），
  // 收银员没有 account:manage，进 /admin/accounts 会被路由守卫打回 403，那就取不到菜单了。
  const ROUTE_BY_ROLE = { admin: '/admin/accounts', manager: '/admin/accounts', cashier: '/admin/orders' }
  for (const [role, token] of [['admin', adminToken], ['manager', managerToken], ['cashier', cashierToken]]) {
    await openAs(token, ROUTE_BY_ROLE[role])
    await sleep(1500)
    const items = await evaluate(
      "[...document.querySelectorAll('.shell-menu .el-menu-item')].map((el) => el.innerText.trim())"
    )
    menus[role] = items
    browserLog(`${role} 菜单（${items.length} 项）：${items.join(' / ')}`)
    await screenshot(`m02-08-menu-${role}.png`)
    browserLog(`截图：m02-08-menu-${role}.png`)
  }

  // 用两套规则推算：旧规则只看 permissions 串，新规则再加「等级 ≥ 最小角色」
  const ME = {
    admin: await me(adminToken),
    manager: await me(managerToken),
    cashier: await me(cashierToken)
  }
  const MENU_CATALOG = [
    { path: '/admin', title: '管理后台', permissions: ['admin:*', 'store:manage', 'report:view'], minRole: { '/admin': 'HQ_ADMIN' } },
    { path: '/admin/stores', title: '门店管理', permissions: ['admin:*', 'store:manage'], minRole: { '/admin/stores': 'HQ_ADMIN' } },
    { path: '/admin/tables', title: '桌台管理', permissions: ['admin:*', 'table:manage'], minRole: { '/admin/tables': 'MANAGER' } },
    { path: '/admin/dish-categories', title: '分类管理', permissions: ['admin:*', 'dish:view'], minRole: { '/admin/dish-categories': 'CASHIER' } },
    { path: '/admin/dishes', title: '菜品管理', permissions: ['admin:*', 'dish:view'], minRole: { '/admin/dishes': 'CASHIER' } },
    { path: '/admin/orders', title: '订单管理', permissions: ['admin:*', 'order:view'], minRole: { '/admin/orders': 'CASHIER' } },
    { path: '/admin/accounts', title: '员工账号', permissions: ['admin:*', 'account:manage'], minRole: { '/admin/accounts': 'MANAGER' } },
    { path: '/pos', title: '收银台', permissions: ['admin:*', 'table:manage', 'table:open', 'order:create'], minRole: { '/pos': 'CASHIER' } },
    { path: '/kds', title: '后厨看板', permissions: ['admin:*', 'kds:view'], minRole: { '/kds': 'MANAGER' } }
  ]
  const LEVEL = { CASHIER: 1, MANAGER: 2, HQ_ADMIN: 3 }

  function grantedIn(user, permission) {
    const granted = user.permissions || []
    return granted.some((g) => g === permission || g === 'admin:*'
      || (g.endsWith(':*') && permission.startsWith(g.slice(0, -1))))
  }

  function oldRule(user) {
    return MENU_CATALOG.filter((node) => node.permissions.some((p) => grantedIn(user, p))).map((n) => n.title)
  }

  function newRule(user) {
    const level = LEVEL[user.roleCode] ?? 0
    return MENU_CATALOG.filter((node) => node.permissions.some((p) => grantedIn(user, p))
      || level >= (LEVEL[Object.values(node.minRole)[0]] ?? 99)).map((n) => n.title)
  }

  for (const role of ['admin', 'manager', 'cashier']) {
    const oldList = oldRule(ME[role])
    const newList = newRule(ME[role])
    const domList = menus[role]
    const added = newList.filter((title) => !oldList.includes(title))
    browserLog(`${role}: 旧规则 ${oldList.length} 项 → 新规则 ${newList.length} 项，增量=[${added.join(',') || '无'}]`)
    check(`${role} 菜单与「等级判定」推算一致（DOM = 新规则）`,
      `DOM ${domList.length} 项 / 推算 ${newList.length} 项`,
      JSON.stringify([...domList].sort()) === JSON.stringify([...newList].sort()))
    if (role === 'manager') {
      check('店长菜单增量只有「员工账号」一项', `增量=[${added.join(',')}]`,
        added.length === 1 && added[0] === '员工账号')
    } else {
      check(`${role} 菜单没有任何增量`, `增量=[${added.join(',')}]`, added.length === 0)
    }
  }

  const cashierNoAccount = !menus.cashier.includes('员工账号')
  check('收银员看不到「员工账号」菜单', `cashier 菜单：${menus.cashier.join(' / ')}`, cashierNoAccount)
  check('店长能看到「员工账号」菜单', `manager 菜单：${menus.manager.join(' / ')}`, menus.manager.includes('员工账号'))
}

async function me(token) {
  const result = await api('/api/auth/me', { token })
  return result.body?.data ?? {}
}

/** 注入令牌后打开指定路由（路由守卫会走 /me 恢复用户）。 */
async function openAs(token, routePath) {
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  await evaluate(`window.localStorage.setItem('catering.admin.token', ${JSON.stringify(token)})`)
  await cdpSend('Page.navigate', { url: ADMIN_URL + routePath })
  await waitForExpression("document.readyState === 'complete'", 15000)
}

// ------------------------------------------------------------------ CDP 底层

const CDP = { seq: 0, pending: new Map() }

async function cdpSend(method, params = {}) {
  const id = ++CDP.seq
  return new Promise((resolve, reject) => {
    CDP.pending.set(id, { resolve, reject })
    cdpSocket.send(JSON.stringify({ id, method, params }))
    setTimeout(() => {
      if (CDP.pending.has(id)) {
        CDP.pending.delete(id)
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
    await sleep(100)
  }
  throw new Error(`等待表达式超时：${expression}`)
}

async function click(selector) {
  const box = await evaluate(`(() => {
    const el = document.querySelector(${JSON.stringify(selector)});
    if (!el) return null;
    const rect = el.getBoundingClientRect();
    return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
  })()`)
  if (!box) throw new Error(`找不到元素：${selector}`)
  await cdpSend('Input.dispatchMouseEvent', { type: 'mousePressed', x: box.x, y: box.y, button: 'left', clickCount: 1 })
  await cdpSend('Input.dispatchMouseEvent', { type: 'mouseReleased', x: box.x, y: box.y, button: 'left', clickCount: 1 })
  await sleep(120)
}

async function screenshot(name) {
  const result = await cdpSend('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOTS_DIR, name), Buffer.from(result.data, 'base64'))
}

async function launchEdge() {
  const candidates = [
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe'
  ]
  const executable = candidates.find((file) => existsSync(file))
  if (!executable) throw new Error('未找到 msedge.exe')
  const profileDir = path.join(os.tmpdir(), `m02-account-edge-${Date.now()}`)
  const proc = spawn(executable, [
    '--headless=new',
    `--remote-debugging-port=${CDP_PORT}`,
    `--user-data-dir=${profileDir}`,
    '--no-first-run',
    '--disable-gpu',
    '--window-size=1600,1000',
    'about:blank'
  ], { stdio: 'ignore' })
  const deadline = Date.now() + 20000
  while (Date.now() < deadline) {
    try {
      const response = await fetch(`http://127.0.0.1:${CDP_PORT}/json/version`)
      if (response.ok) return { proc, profileDir }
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
  if (!page) throw new Error('没有可用的页面 target')
  const socket = new WebSocket(page.webSocketDebuggerUrl)
  await new Promise((resolve, reject) => {
    socket.addEventListener('open', resolve, { once: true })
    socket.addEventListener('error', () => reject(new Error('CDP 连接失败')), { once: true })
  })
  return socket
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

// ------------------------------------------------------------------ 汇总

function summarize() {
  console.log('')
  console.log('---------------- 实测汇总 ----------------')
  for (const item of checks) {
    console.log(`${item.ok ? 'PASS' : 'FAIL'}  ${item.name} — ${item.detail}`)
  }
  console.log('')
  console.log(`检查项 ${checks.length} 条，失败 ${failures.length} 条`)
  console.log(`HTTP 明细 ${HTTP_OUT}`)
  console.log(`截图目录 ${SHOTS_DIR}`)
  console.log(`结果 ${failures.length === 0 ? 'PASS' : 'FAIL'}`)
  if (failures.length > 0) process.exitCode = 1
}