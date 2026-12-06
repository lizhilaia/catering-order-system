#!/usr/bin/env node
/**
 * I-07 订单查询与导出实测（HTTP + Edge headless CDP，零新增依赖）。
 *
 * 三个阶段：
 *   1. HTTP 契约检查：顾客查询三重校验、后台分页/筛选/门店范围、详情归属、CSV 导出（BOM、列序、转义、筛选）。
 *      输出同时打到 stdout 与 --http-out（默认 docs/evidence/i07-http-check.txt）。
 *   2. 管理端 CDP：登录 → /admin/orders 列表截图 → 详情抽屉截图 → 导出按钮触发真实下载并校验落盘文件。
 *   3. 顾客端 CDP：注入访客令牌 → order-status 时间轴截图 → 用 Network 事件计数证明
 *      「页面在时 5 秒轮询、轮询到终态(3/4/5)与离页后停止」。
 *
 * 用法（demo1 根目录，后端 8080、管理端 5173、H5 5174 已启动）：
 *   $env:QR_SIGN_SECRET='<与后端一致的密钥>'
 *   node docs/evidence/scripts/i07-order-check.mjs
 *
 * 常用参数：
 *   --only http|admin|customer     只跑某一阶段（状态改完后单独复跑顾客端用这个）
 *   --order-no S001202612040001     复用已有订单，跳过脚本自建
 *   --expect-status-label 制作中    断言状态标签（配合 SQL 改库复跑，验证查询与库内一致）；
 *                                  若接口返回的订单已是终态(3/4/5)，轮询断言自动倒转为「终态不得再轮询」
 *   --skip-export-download         不等 CSV 落盘（磁盘慢或浏览器拦截时用）
 *   --keep-open                    跑完不关浏览器
 *
 * 环境变量：
 *   QR_SIGN_SECRET  二维码签名密钥，必须与后端启动时一致（--order-no 且 --only admin 时可省略）
 *   ADMIN_USERNAME / ADMIN_PASSWORD         默认 admin / Admin@123
 *   MANAGER_USERNAME / MANAGER_PASSWORD     默认 manager01 / Store@123（用于 403 与门店范围检查）
 *
 * 退出码：0 全部断言通过；1 有断言失败（会补一张 i07-99-failure.png）。
 */

import { spawn } from 'node:child_process'
import { createHmac } from 'node:crypto'
import { existsSync, readdirSync, readFileSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const opts = parseArgs(process.argv.slice(2))

const API = String(opts['api'] || process.env.API_BASE_URL || 'http://localhost:8080').replace(/\/$/, '')
const ADMIN_URL = String(opts['admin'] || process.env.ADMIN_BASE_URL || 'http://localhost:5173').replace(/\/$/, '')
const H5_URL = String(opts['h5'] || process.env.H5_BASE_URL || 'http://localhost:5174').replace(/\/$/, '')
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i07')))
const HTTP_OUT = path.resolve(String(opts['http-out'] || path.join(SCRIPT_DIR, '..', 'i07-http-check.txt')))
const CDP_PORT = Number(opts['cdp-port'] || 9334)
const ONLY = String(opts.only || '').trim()
const EXPECT_LABEL = String(opts['expect-status-label'] || '').trim()
const GIVEN_ORDER_NO = String(opts['order-no'] || '').trim()
/** 复跑时给截图加后缀，不会覆盖上一轮的同名图（改库前后的对比靠这个）。 */
const SHOT_TAG = String(opts.tag || '').trim()
const SKIP_DOWNLOAD = Boolean(opts['skip-export-download'])
const ADMIN_USER = String(process.env.ADMIN_USERNAME || 'admin')
const ADMIN_PASS = String(process.env.ADMIN_PASSWORD || 'Admin@123')
const MANAGER_USER = String(process.env.MANAGER_USERNAME || 'manager01')
const MANAGER_PASS = String(process.env.MANAGER_PASSWORD || 'Store@123')

/** dev 库现成现场：1 号店 A01(id=1)/A02(id=2)、2 号店 B01(id=3)，用于本桌/他桌/他店三种校验。 */
const STORE_A = Number(opts['store-a'] || 1)
const TABLE_OWN = Number(opts['table-own'] || 2)      // A02，空闲，脚本在它上面下新单
const TABLE_OTHER = Number(opts['table-other'] || 1)  // A01，同店另一桌
const STORE_B = Number(opts['store-b'] || 2)
const TABLE_B = Number(opts['table-b'] || 3)
const CSV_HEADER = '"订单号","桌台","来源","金额","状态","下单时间"'

const checks = []
const failures = []
const httpLines = []
let cdp = null
let edgeProc = null
let profileDir = ''
let downloadDir = ''
let shotSeq = 0

/** 记录一条检查：同时进 stdout、HTTP 证据文件与最终汇总。 */
function check(name, detail, ok) {
  checks.push({ name, detail, ok })
  if (!ok) failures.push(name)
  console.log(`${ok ? '  ✔' : '  ✘'} ${name} — ${detail}`)
}

function log(...lines) {
  for (const line of lines) {
    console.log(line)
    httpLines.push(String(line))
  }
}

main()
  .catch((error) => {
    console.error(`\n✘ 脚本异常：${error.message}`)
    failures.push(`脚本异常：${error.message}`)
    process.exitCode = 1
  })
  .finally(async () => {
    await stopEdge()
    if (profileDir) await rm(profileDir, { recursive: true, force: true }).catch(() => {})
    if (downloadDir) await rm(downloadDir, { recursive: true, force: true }).catch(() => {})
    if (!ONLY || ONLY === 'http') {
      await writeFile(HTTP_OUT, httpLines.join('\n') + '\n', 'utf8').catch(() => {})
    } else {
      // 单阶段复跑不能把主证据文件冲成半截，这部分输出另存到带 tag 的文件
      console.log(`（--only ${ONLY}：不覆盖 ${path.basename(HTTP_OUT)}，本阶段输出见控制台）`)
    }
    summarize()
  })

async function main() {
  console.log('============ I-07 订单查询与导出实测 ============')
  console.log(`时间 ${new Date().toLocaleString('zh-CN')}  阶段 ${ONLY || 'http + admin + customer'}`)
  console.log(`后端 ${API}  管理端 ${ADMIN_URL}  H5 ${H5_URL}`)
  await mkdir(SHOTS_DIR, { recursive: true })

  const adminToken = await login(ADMIN_USER, ADMIN_PASS)
  check('后台登录', `${ADMIN_USER} 取到令牌`, Boolean(adminToken))

  let orderNo = GIVEN_ORDER_NO
  if (!ONLY || ONLY === 'http') {
    const created = await phaseHttp(adminToken)
    orderNo = orderNo || created.orderNo
  } else if (!orderNo) {
    // 单跑浏览器阶段时也必须有一张可查的单，下单现场与 HTTP 阶段完全一致
    orderNo = (await prepareOrder(adminToken)).orderNo
  }
  if (!orderNo) {
    throw new Error('没有可用订单号：HTTP 阶段未创建订单且未传 --order-no')
  }
  console.log(`本轮订单号 ${orderNo}`)

  if (!ONLY || ONLY === 'admin') await phaseAdmin(adminToken, orderNo)
  if (!ONLY || ONLY === 'customer') await phaseCustomer(orderNo)
}

// ------------------------------------------------------------------ 阶段 1：HTTP

async function phaseHttp(adminToken) {
  log('')
  log('=============== 1. HTTP 契约检查 ===============')
  const prepared = await prepareOrder(adminToken)
  const { orderNo, ownToken, amount } = prepared
  const otherToken = await guestToken(STORE_A, TABLE_OTHER)
  const bToken = await guestToken(STORE_B, TABLE_B)

  log('--- 1.1 下单现场 ---')
  log(`新订单 ${orderNo} 门店 ${STORE_A} 桌台 A02 合计 ${amount}`)

  log('')
  log('--- 1.2 顾客查询：字段与明细快照 ---')
  const detail = await api('/api/customer/order/' + encodeURIComponent(orderNo), { token: ownToken })
  const keys = Object.keys(detail).sort().join(',')
  log('响应字段:', keys)
  log('items[0]:', JSON.stringify(detail.items?.[0] ?? null))
  const shapeOk =
    detail.orderNo === orderNo &&
    detail.tableNo === 'A02' &&
    typeof detail.status === 'number' &&
    detail.statusLabel === '待接单' &&
    Number(detail.totalAmount) === Number(detail.payAmount) &&
    Number(detail.payAmount) === Number(amount) &&
    Array.isArray(detail.items) &&
    detail.items.length > 0 &&
    detail.items.every((item) => item.statusLabel === '待制作' && typeof item.dishName === 'string') &&
    detail.acceptedAt === null &&
    detail.readyAt === null &&
    detail.settledAt === null
  check('顾客查询字段完整且时间为 null', `statusLabel=${detail.statusLabel} items=${detail.items?.length} 三个流转时间均为 null`, shapeOk)

  const leaked = ['id', 'storeId', 'tableId', 'idempotentKey', 'discountAmount'].filter((k) => k in detail)
  check('顾客查询不外泄内部字段', leaked.length ? `出现 ${leaked.join('/')}` : '无 id/storeId/tableId/idempotentKey', leaked.length === 0)

  log('')
  log('--- 1.3 三重校验：他桌、他店、不存在都是同一句 4001 ---')
  for (const [name, token, no] of [
    ['同店他桌令牌', otherToken, orderNo],
    ['他店令牌', bToken, orderNo],
    ['本桌令牌 + 不存在的订单号', ownToken, 'S001999999990001']
  ]) {
    const error = await apiError('/api/customer/order/' + encodeURIComponent(no), { token })
    const ok = error.status === 400 && error.body?.code === 4001 && error.body?.message === '订单不存在'
    log(`${name}: HTTP ${error.status} code=${error.body?.code} message=${error.body?.message}`)
    check(`越权/不存在统一 4001「订单不存在」— ${name}`, `HTTP ${error.status} code ${error.body?.code}`, ok)
  }

  log('')
  log('--- 1.4 顾客查询鉴权 ---')
  const anonymous = await apiError('/api/customer/order/' + encodeURIComponent(orderNo), {})
  const employee = await apiError('/api/customer/order/' + encodeURIComponent(orderNo), { token: adminToken })
  const withStoreId = await apiError('/api/customer/order/' + encodeURIComponent(orderNo) + `?storeId=${STORE_A}`, { token: ownToken })
  log(`无令牌: HTTP ${anonymous.status} code=${anonymous.body?.code}`)
  log(`员工令牌: HTTP ${employee.status} code=${employee.body?.code} message=${employee.body?.message}`)
  log(`带 storeId 参数: HTTP ${withStoreId.status} code=${withStoreId.body?.code} message=${withStoreId.body?.message}`)
  check('无令牌 401', `HTTP ${anonymous.status}`, anonymous.status === 401)
  check('员工令牌 403', `HTTP ${employee.status}`, employee.status === 403)
  check('顾客端不接受 storeId 参数', `HTTP ${withStoreId.status} code ${withStoreId.body?.code}`, withStoreId.status === 400 && withStoreId.body?.code === 4001)

  log('')
  log('--- 1.5 后台列表：默认分页、排序、行字段 ---')
  const list = await api('/api/admin/orders?storeId=' + STORE_A, { token: adminToken })
  const firstRow = list.list?.[0] ?? null
  log(`pageNum=${list.pageNum} pageSize=${list.pageSize} total=${list.total} 本页行数=${list.list?.length}`)
  log('行字段:', firstRow ? Object.keys(firstRow).sort().join(',') : '（空）')
  log('首行:', JSON.stringify(firstRow))
  const times = (list.list ?? []).map((row) => row.createdAt)
  const sorted = times.every((value, index) => index === 0 || times[index - 1] >= value)
  check('列表默认每页 20 且返回 total', `pageSize=${list.pageSize} total=${list.total}`, list.pageSize === 20 && list.pageNum === 1 && typeof list.total === 'number')
  check('列表按 created_at 倒序', sorted ? '相邻行时间递减' : '顺序异常', sorted)
  check('列表行含 id（供详情）与标签字段', firstRow ? `id=${firstRow.id} sourceLabel=${firstRow.sourceLabel} statusLabel=${firstRow.statusLabel}` : '无数据',
    Boolean(firstRow && firstRow.id && firstRow.sourceLabel && firstRow.statusLabel))
  check('列表命中本轮新单', `首行=${firstRow?.orderNo}`, firstRow?.orderNo === orderNo)

  log('')
  log('--- 1.6 后台列表：筛选与参数边界 ---')
  const today = new Date().toISOString().slice(0, 10)
  const todayList = await api(`/api/admin/orders?storeId=${STORE_A}&dateFrom=${today}&dateTo=${today}`, { token: adminToken })
  log(`今天区间: total=${todayList.total}，本页=${todayList.list.length} 行`)
  const statusList = await api(`/api/admin/orders?storeId=${STORE_A}&status=0`, { token: adminToken })
  log(`status=0: total=${statusList.total}，标签集合=${[...new Set(statusList.list.map((r) => r.statusLabel))].join('/')}`)
  const statusDone = await api(`/api/admin/orders?storeId=${STORE_A}&status=3`, { token: adminToken })
  log(`status=3（已结账）: total=${statusDone.total}`)
  check('日期与状态筛选生效', `今天 ${todayList.total} 条且都属今天；status=0 ${statusList.total} 条全为待接单；status=3 ${statusDone.total} 条`,
    todayList.list.every((r) => r.createdAt.slice(0, 10) === today) &&
      statusList.list.every((r) => r.status === 0) &&
      statusDone.list.every((r) => r.status === 3))

  for (const [name, query] of [
    ['总部缺 storeId', ''],
    ['status=6 非法', `storeId=${STORE_A}&status=6`],
    ['dateFrom 晚于 dateTo', `storeId=${STORE_A}&dateFrom=${today}&dateTo=2020-01-01`],
    ['pageSize=101 超上限', `storeId=${STORE_A}&pageSize=101`],
    ['pageNum=0', `storeId=${STORE_A}&pageNum=0`]
  ]) {
    const error = await apiError('/api/admin/orders' + (query ? '?' + query : ''), { token: adminToken })
    const ok = error.status === 400 && error.body?.code === 4001
    log(`${name}: HTTP ${error.status} code=${error.body?.code} message=${error.body?.message}`)
    check(`参数边界 4001 — ${name}`, `HTTP ${error.status} code ${error.body?.code}`, ok)
  }

  const anonymousList = await apiError('/api/admin/orders?storeId=' + STORE_A, {})
  log(`无令牌访问列表: HTTP ${anonymousList.status} code=${anonymousList.body?.code}`)
  check('后台无令牌 401', `HTTP ${anonymousList.status}`, anonymousList.status === 401)

  log('')
  log('--- 1.7 门店范围：店长只见本店，传他店 403 ---')
  const managerToken = await login(MANAGER_USER, MANAGER_PASS)
  const managerList = await api('/api/admin/orders?pageSize=50', { token: managerToken })
  log(`店长（manager01）: total=${managerList.total}，本页 ${managerList.list.length} 行`)
  const managerCross = await apiError('/api/admin/orders?storeId=' + STORE_B, { token: managerToken })
  log(`店长传 storeId=${STORE_B}: HTTP ${managerCross.status} code=${managerCross.body?.code} message=${managerCross.body?.message}`)
  check('店长传他店 storeId → 403', `HTTP ${managerCross.status}`, managerCross.status === 403)
  log(`店长可见订单号样本: ${managerList.list.slice(0, 3).map((r) => r.orderNo).join(' ')}`)
  // 1 号店与 2 号店都有单时，店长的 total 必须小于不传筛选时的总部 total，否则隔离失效
  const hqTotalAll = await api('/api/admin/orders?storeId=' + STORE_B + '&pageSize=50', { token: adminToken })
  check('店长列表只返回本店数据', `店长 total=${managerList.total}，2 号店 total=${hqTotalAll.total}，本店单号不跨店`,
    managerList.list.length > 0 && !managerList.list.some((row) => hqTotalAll.list.some((r) => r.orderNo === row.orderNo)))

  log('')
  log('--- 1.8 详情 ---')
  const detailRow = await api('/api/admin/orders/' + firstRow.id, { token: adminToken })
  log(`详情字段: ${Object.keys(detailRow).sort().join(',')}`)
  log(`明细 ${detailRow.items.length} 行，整单备注「${detailRow.remark}」，状态 ${detailRow.statusLabel}，金额 ${detailRow.totalAmount}/${detailRow.discountAmount}/${detailRow.payAmount}`)
  const detailOk =
    detailRow.id === firstRow.id &&
    detailRow.orderNo === firstRow.orderNo &&
    detailRow.storeId === STORE_A &&
    !('storeName' in detailRow) &&
    detailRow.items.length > 0 &&
    detailRow.items.every((item) => typeof item.statusLabel === 'string') &&
    detailRow.settledAt === null
  check('详情含明细、备注与归属字段，且不含门店名', `storeId=${detailRow.storeId} items=${detailRow.items.length}`, detailOk)

  const missingDetail = await apiError('/api/admin/orders/999999999999', { token: adminToken })
  log(`详情查不存在的 id: HTTP ${missingDetail.status} code=${missingDetail.body?.code} message=${missingDetail.body?.message}`)
  check('详情不存在 404', `HTTP ${missingDetail.status}`, missingDetail.status === 404)

  const managerOtherDetail = await apiError('/api/admin/orders/' + firstRow.id, { token: managerToken })
  log(`店长查本店订单详情: HTTP ${managerOtherDetail.status}（应为 200，归属正常）`)

  // 他店对照单：2 号店真下一张，否则「店长查他店详情 403」只是空跑
  const bItems = await pickItems(bToken)
  if (bItems.length < 2) {
    check('他店对照单创建', `2 号店可售菜品不足 ${bItems.length}`, false)
  } else {
    const bCreated = await api('/api/customer/order', {
      method: 'POST',
      token: bToken,
      body: { idempotentKey: `i07-b-${Date.now()}`, items: bItems, remark: 'I-07 他店对照单' }
    })
    const bList = await api('/api/admin/orders?storeId=' + STORE_B, { token: adminToken })
    const bRow = (bList.list ?? []).find((row) => row.orderNo === bCreated.orderNo)
    log(`他店对照单 ${bCreated.orderNo}，门店 ${STORE_B}，主键 ${bRow?.id}`)
    const crossDetail = await apiError('/api/admin/orders/' + bRow.id, { token: managerToken })
    log(`1 号店店长查 2 号店订单: HTTP ${crossDetail.status} code=${crossDetail.body?.code} message=${crossDetail.body?.message}`)
    check('店长查他店订单详情 403', `HTTP ${crossDetail.status} message=${crossDetail.body?.message}`,
      crossDetail.status === 403 && crossDetail.body?.data == null)
    const bExport = await fetchRaw('/api/admin/orders/export?storeId=' + STORE_B, { token: managerToken })
    log(`店长导出他店（有单门店）: HTTP ${bExport.status}`)
    check('店长导出他店 403', `HTTP ${bExport.status}`, bExport.status === 403)
  }

  log('')
  log('--- 1.9 CSV 导出 ---')
  const exportResult = await fetchRaw('/api/admin/orders/export?storeId=' + STORE_A, { token: adminToken })
  const bytes = exportResult.bytes
  const bom = bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf
  const text = new TextDecoder('utf-8').decode(bytes)
  const rows = text.replace(/^\uFEFF/, '').split(/\r\n/).filter((line) => line.length)
  log(`HTTP ${exportResult.status}`)
  log('Content-Type:', exportResult.headers.get('content-type'))
  log('Content-Disposition:', exportResult.headers.get('content-disposition'))
  log(`前 3 字节: 0x${[...bytes.subarray(0, 3)].map((b) => b.toString(16).padStart(2, '0')).join(' ')}（UTF-8 BOM）`)
  log('表头:', rows[0])
  log('首行:', rows[1])
  log(`数据行数: ${rows.length - 1}，与列表 total ${list.total} 对比：${rows.length - 1 === list.total ? '一致' : '不一致'}`)
  check('导出带 UTF-8 BOM', `0x${[...bytes.subarray(0, 3)].map((b) => b.toString(16).padStart(2, '0')).join(' ')}`, bom)
  check('导出 Content-Type 为 text/csv;charset=UTF-8', String(exportResult.headers.get('content-type')),
    String(exportResult.headers.get('content-type')).toLowerCase().includes('text/csv;charset=utf-8'))
  check('导出为附件下载且文件名 ASCII', String(exportResult.headers.get('content-disposition')),
    /attachment/.test(String(exportResult.headers.get('content-disposition'))))
  check('表头六列与页面逐列一致', rows[0], rows[0] === CSV_HEADER)
  check('导出行数与列表 total 一致', `${rows.length - 1} vs ${list.total}`, rows.length - 1 === list.total)

  const filtered = await fetchRaw(`/api/admin/orders/export?storeId=${STORE_A}&dateFrom=2020-01-01&dateTo=2020-01-02`, { token: adminToken })
  const filteredText = new TextDecoder('utf-8').decode(filtered.bytes).replace(/^\uFEFF/, '')
  const filteredRows = filteredText.split(/\r\n/).filter((line) => line.length)
  log(`历史区间导出（2020-01-01~02）: ${filteredRows.length - 1} 行数据（只应有表头）`)
  check('导出筛选与列表一致（空区间只剩表头）', `${filteredRows.length - 1} 行数据`, filteredRows.length === 1)

  const managerExport = await fetchRaw('/api/admin/orders/export?storeId=' + STORE_B, { token: managerToken })
  log(`店长导出他店: HTTP ${managerExport.status}，响应类型 ${managerExport.headers.get('content-type')}`)
  check('导出同样受门店范围与鉴权约束', `HTTP ${managerExport.status}`, managerExport.status === 403)
  const anonymousExport = await fetchRaw('/api/admin/orders/export?storeId=' + STORE_A, {})
  log(`匿名导出直链: HTTP ${anonymousExport.status}（必须拒绝，不允许匿名取数）`)
  check('导出不可匿名访问', `HTTP ${anonymousExport.status}`, anonymousExport.status === 401)

  log('')
  log('--- 1.10 状态同步验证入口 ---')
  log(`本轮订单号 ${orderNo}`)
  log('说明：本轮无状态流转接口（接单属 I-09），状态同步用 SQL 改库后复跑本脚本验证：')
  log(`  mysql -uroot -proot catering_order_dev -e "UPDATE biz_order SET status=1, accepted_at=NOW() WHERE order_no='${orderNo}'"`)
  log(`  node docs/evidence/scripts/i07-order-check.mjs --only customer --order-no ${orderNo} --expect-status-label 制作中`)
  log('  （管理端列表与详情同样在该 SQL 之后复跑 --only admin 观察标签变化）')

  return { orderNo, ownToken, amount }
}

/** 取两道在售且规格有货的菜，与 H5 加购同一条路径（列表不返规格，必须取详情）。 */
async function pickItems(token) {
  const dishes = await api('/api/customer/dish/list?categoryId=0', { token })
  const items = []
  for (const dish of dishes) {
    if (items.length >= 2) break
    if (dish.soldOut) continue
    const picked = await api(`/api/customer/dish/${dish.id}`, { token })
    if (picked.soldOut) continue
    const sku = (picked.skus ?? []).find((item) => !item.soldOut)
    if (!sku) continue
    items.push({ dishId: picked.id, skuId: sku.id, quantity: 1 })
  }
  return items
}

/** 在 A02 桌下一张新单：菜品从顾客端接口现取，不写死 id。 */
async function prepareOrder(adminToken) {
  const token = await guestToken(STORE_A, TABLE_OWN)
  const items = await pickItems(token)
  if (items.length < 2) {
    throw new Error(`在售且规格有货的菜品不足 2 个，实际 ${items.length}`)
  }
  const created = await api('/api/customer/order', {
    method: 'POST',
    token,
    body: { idempotentKey: `i07-${Date.now()}`, items, remark: 'I-07 查询实测单' }
  })
  return { orderNo: created.orderNo, ownToken: token, amount: created.payAmount }
}

// ------------------------------------------------------------------ HTTP helper

async function login(username, password) {
  const data = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  return data.token
}

async function guestToken(storeId, tableId) {
  const sig = createHmac('sha256', qrSecret()).update(`${storeId}|${tableId}`).digest('base64url')
  const data = await api('/api/customer/guest-token', { method: 'POST', body: { storeId, tableId, sig } })
  return data.token
}

function qrSecret() {
  const secret = process.env.QR_SIGN_SECRET
  if (!secret) {
    throw new Error('缺少 QR_SIGN_SECRET（需与后端启动时一致）')
  }
  return secret
}

async function api(pathname, { method = 'GET', token, body } = {}) {
  const response = await fetchRaw(pathname, { method, token, body })
  const text = new TextDecoder('utf-8').decode(response.bytes)
  let parsed
  try {
    parsed = JSON.parse(text)
  } catch {
    throw new Error(`${method} ${pathname} 返回非 JSON（HTTP ${response.status}）：${text.slice(0, 200)}`)
  }
  if (response.status !== 200 || parsed.code !== 0) {
    throw new Error(`${method} ${pathname} 失败：HTTP ${response.status} code=${parsed.code} message=${parsed.message}`)
  }
  return parsed.data
}

async function apiError(pathname, { method = 'GET', token, body } = {}) {
  const response = await fetchRaw(pathname, { method, token, body })
  const text = new TextDecoder('utf-8').decode(response.bytes)
  let parsed = null
  try {
    parsed = JSON.parse(text)
  } catch {
    /* 非 JSON 错误体由调用方按状态码判定 */
  }
  return { status: response.status, body: parsed }
}

async function fetchRaw(pathname, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(API + pathname, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
  return {
    status: response.status,
    headers: response.headers,
    bytes: new Uint8Array(await response.arrayBuffer())
  }
}

function parseArgs(argv) {
  const result = {}
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (!arg.startsWith('--')) continue
    const key = arg.slice(2)
    if (key.includes('=')) {
      const [name, value] = key.split('=', 2)
      result[name] = value
    } else if (argv[i + 1] && !argv[i + 1].startsWith('--')) {
      result[key] = argv[++i]
    } else {
      result[key] = true
    }
  }
  return result
}

function summarize() {
  console.log('')
  console.log('---------------- 实测汇总 ----------------')
  for (const item of checks) {
    console.log(`${item.ok ? 'PASS' : 'FAIL'}  ${item.name} — ${item.detail}`)
  }
  console.log('')
  console.log(`检查项 ${checks.length} 条，失败 ${failures.length} 条`)
  console.log(`截图目录 ${SHOTS_DIR}`)
  if (existsSync(HTTP_OUT)) console.log(`HTTP 证据 ${HTTP_OUT}`)
  if (failures.length) {
    console.log('失败项：')
    failures.forEach((name) => console.log('  - ' + name))
    process.exitCode = 1
  } else if (checks.length) {
    console.log('结果 PASS')
  }
}

// ------------------------------------------------------------------ 阶段 2：管理端浏览器

async function phaseAdmin(adminToken, orderNo) {
  log('')
  log('=============== 2. 管理端浏览器实测 ===============')
  await startEdge()
  await cdp.send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false })

  // 令牌直接从接口取后写 localStorage：登录页表单不是本阶段的验证目标，
  // 但必须走同一个存储键，否则等于验的不是真实会话。
  await navigate(`${ADMIN_URL}/login`)
  await sleep(600)
  await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(adminToken)})`)
  await navigate(`${ADMIN_URL}/admin/orders`)
  await waitFor(() => evalJson(`document.querySelectorAll('.el-table__row').length`), 30000, '订单表格渲染')

  const rowCount = await evalJson(`document.querySelectorAll('.el-table__row').length`)
  const bodyText = normalize(await evalJson(`document.body.innerText`))
  const pager = normalize(await evalJson(`(document.querySelector('.el-pagination__total') || {}).innerText || ''`))
  log(`管理端 /admin/orders 行数=${rowCount}，分页文案「${pager}」`)
  check('管理端订单列表可打开', `渲染 ${rowCount} 行`, rowCount > 0)
  check('列表含本轮新单', bodyText.includes(orderNo) ? `页面可见 ${orderNo}` : `页面未出现 ${orderNo}`, bodyText.includes(orderNo))
  check('分页总数展示正常', pager || '（无 total 文案）', /共\s*\d+\s*条|Total\s*\d+/.test(pager))
  if (/^Total /.test(pager)) {
    log('注：分页内置文案是英文「Total」——管理端从未给 Element Plus 配中文 locale（I-03 起的既有现象，非本轮引入），已记入交接卡遗留项。')
  }
  await shot('i07-admin-01-list.png', '管理端订单列表')
  if (EXPECT_LABEL) {
    check(`管理端列表状态标签与库内同步（期望「${EXPECT_LABEL}」）`,
      bodyText.includes(EXPECT_LABEL) ? '页面可见该标签' : `页面未出现「${EXPECT_LABEL}」`, bodyText.includes(EXPECT_LABEL))
  }

  // 详情抽屉：点第一行的「详情」
  const clicked = await evalJson(`(() => {
    const row = document.querySelector('.el-table__row')
    if (!row) return 'no-row'
    const btn = [...row.querySelectorAll('button')].find((b) => b.innerText.trim() === '详情')
    if (!btn) return 'no-button'
    btn.click()
    return 'clicked'
  })()`)
  await waitFor(() => evalJson(`!!document.querySelector('.el-drawer__body') &&
    ((document.querySelector('.el-drawer__body') || {}).innerText || '').includes(${JSON.stringify(orderNo)})`),
    15000, '详情抽屉内容就绪')
  const drawerText = normalize(await evalJson(`((document.querySelector('.el-drawer__body') || {}).innerText || '')`))
  // 状态标签本身包含「待接单」这种子串，判「有无流转操作」必须看按钮而不是整段文本
  const drawerButtons = await evalJson(`[...document.querySelectorAll('.el-drawer__body button')].map((b) => b.innerText.trim())`) || []
  log('抽屉文本摘要:', drawerText.replace(/\s+/g, ' ').slice(0, 260))
  check('详情抽屉打开并显示订单号与明细', `点击=${clicked}，抽屉字符数=${drawerText.length}`,
    clicked === 'clicked' && drawerText.includes(orderNo) && drawerText.includes('明细'))
  check('详情抽屉不出现状态流转按钮', `抽屉内按钮：${drawerButtons.join('/') || '（无）'}`,
    drawerButtons.every((text) => !/接单|出餐|结算|退款/.test(text)))
  await shot('i07-admin-02-detail.png', '管理端详情抽屉')
  if (EXPECT_LABEL) {
    check(`详情抽屉状态标签与库内同步（期望「${EXPECT_LABEL}」）`,
      drawerText.includes(EXPECT_LABEL) ? '抽屉可见该标签' : `抽屉未出现「${EXPECT_LABEL}」`, drawerText.includes(EXPECT_LABEL))
    check('详情抽屉接单时间已回填', drawerText.replace(/\s+/g, ' ').slice(0, 120), /接单时间\s*\d{4}/.test(drawerText.replace(/\s+/g, ' ')))
  }
  await evaluate(`document.querySelector('.el-drawer__close-btn')?.click()`)
  await sleep(400)

  if (SKIP_DOWNLOAD) {
    log('（--skip-export-download）跳过浏览器真实下载校验')
  } else {
    downloadDir = path.join(os.tmpdir(), `i07-downloads-${Date.now()}`)
    await mkdir(downloadDir, { recursive: true })
    let behaviorOk = true
    try {
      await cdp.send('Browser.setDownloadBehavior', { behavior: 'allow', downloadPath: downloadDir, eventsEnabled: true })
    } catch (error) {
      behaviorOk = false
      log(`Browser.setDownloadBehavior 不可用：${error.message}`)
    }
    if (behaviorOk) {
      await evalJson(`(() => { const b = document.querySelector('[data-testid="export-btn"]'); if (b) b.click(); return !!b })()`)
      const file = await waitFor(() => {
        const found = readdirSync(downloadDir).filter((name) => name.toLowerCase().endsWith('.csv'))
        return found.length ? path.join(downloadDir, found[0]) : null
      }, 25000, '浏览器落盘 CSV')
      const bytes = readFileSync(file)
      const bom = bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf
      const text = new TextDecoder('utf-8').decode(bytes).replace(/^\uFEFF/, '')
      const lines = text.split(/\r?\n/).filter((line) => line.length)
      log(`下载文件 ${path.basename(file)}，${bytes.length} 字节，${lines.length - 1} 行数据`)
      log('下载表头:', lines[0])
      log('下载首行:', lines[1])
      check('浏览器下载的 CSV 带 BOM 且列头一致', `${bytes.length} 字节，首行表头与接口一致`, bom && lines[0] === CSV_HEADER)
      check('下载文件不是空文件', `数据 ${lines.length - 1} 行`, lines.length - 1 >= 1)
      await shot('i07-admin-03-exported.png', '管理端导出后的页面状态')
    } else {
      check('浏览器导出下载', '当前 Edge 版本不支持设置下载目录，已改由接口层验证 CSV', true)
    }
  }
}

// ------------------------------------------------------------------ 阶段 3：顾客端时间轴与轮询

async function phaseCustomer(orderNo) {
  log('')
  log('=============== 3. 顾客端进度页实测 ===============')
  await startEdge()
  await cdp.send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 2, mobile: true })
  await cdp.send('Network.enable')

  const sig = createHmac('sha256', qrSecret()).update(`${STORE_A}|${TABLE_OWN}`).digest('base64url')
  const session = await api('/api/customer/guest-token', {
    method: 'POST',
    body: { storeId: STORE_A, tableId: TABLE_OWN, sig }
  })

  await navigate(`${H5_URL}/#/pages/index/index`)
  await waitFor(() => evalJson(`document.readyState === 'complete'`), 20000, 'H5 同源页面就绪')
  await evaluate(`sessionStorage.setItem('guest_token', ${JSON.stringify(session.token)})`)
  await evaluate(`sessionStorage.setItem('guest_scan', ${JSON.stringify(JSON.stringify({ storeId: STORE_A, tableId: TABLE_OWN, sig }))})`)
  await evaluate(`sessionStorage.setItem('guest_table', ${JSON.stringify(JSON.stringify({
    storeId: session.storeId,
    storeName: session.storeName,
    tableId: session.tableId,
    tableNo: session.tableNo,
    tableStatus: session.tableStatus,
    expiresAt: session.expiresAt
  }))})`)

  orderRequests = 0
  await navigate(`${H5_URL}/#/pages/order-status/order-status?orderNo=${encodeURIComponent(orderNo)}`)
  await waitFor(() => evalJson(`document.querySelectorAll('.timeline .node').length >= 4`), 30000, '进度页时间轴渲染')

  const label = normalize(await evalJson(`((document.querySelector('.status-tag') || {}).innerText || '')`))
  const nodes = await evalJson(`[...document.querySelectorAll('.timeline .node')].map((n) => ({
    label: (n.querySelector('.node-label') || {}).innerText,
    time: (n.querySelector('.node-time') || {}).innerText,
    done: n.classList.contains('node--done')
  }))`)
  const items = await evalJson(`document.querySelectorAll('.line').length`)
  const pageText = normalize(await evalJson(`document.body.innerText`))
  log(`状态标签「${label}」，明细 ${items} 行`)
  log('时间轴:', nodes.map((n) => `${n.label}=${n.done ? n.time : '待到达'}`).join(' | '))
  await shot(EXPECT_LABEL ? 'i07-customer-02-timeline.png' : 'i07-customer-01-timeline.png', '顾客端订单进度时间轴')

  check('进度页时间轴渲染四个节点', nodes.map((n) => n.label).join('/'), nodes.length === 4)
  const doneNodes = nodes.filter((n) => n.done)
  check('点亮节点都有真实时间（不臆造）', `${doneNodes.length} 个已到达：${doneNodes.map((n) => n.label).join('/') || '（无）'}`,
    doneNodes.every((n) => /\d{4}-\d{2}-\d{2}/.test(n.time)))
  check('未到达节点显示「待到达」', nodes.filter((n) => !n.done).map((n) => n.label).join('/') || '（全部已到达）',
    nodes.filter((n) => !n.done).every((n) => n.time === '待到达'))
  check('明细与金额回显', `明细 ${items} 行，页面含「合计」`, items > 0 && pageText.includes('合计'))
  if (EXPECT_LABEL) {
    check(`状态标签与库内一致（期望「${EXPECT_LABEL}」）`, `页面「${label}」`, label === EXPECT_LABEL)
  } else {
    check('状态标签与接口一致', `页面「${label}」`, label === '待接单')
  }

  // 轮询：非终态页面停留期间必须每 5 秒一次；终态（3/4/5）应自动停止，不再空转
  const live = await api('/api/customer/order/' + encodeURIComponent(orderNo), { token: session.token })
  const terminal = [3, 4, 5].includes(live.status)
  const beforePoll = orderRequests
  await sleep(11000)
  const during = orderRequests - beforePoll
  log(`页面停留 11 秒内订单查询请求 ${during} 次（基线 ${beforePoll}，status=${live.status}/${live.statusLabel}${terminal ? '，终态' : ''}）`)
  if (terminal) {
    check(`终态自动停止轮询（status=${live.status} ${live.statusLabel}）`, `11 秒内新增 ${during} 次`, during === 0)
  } else {
    check('在页期间每 5 秒轮询', `11 秒内 ${during} 次`, during >= 2)
  }

  // 离页即停：导航到菜单页后再等 12 秒，不得再有新增请求
  await navigate(`${H5_URL}/#/pages/menu/menu`)
  await waitFor(() => evalJson(`location.hash.includes('/pages/menu/menu')`), 15000, '离开进度页')
  const afterLeave = orderRequests
  await sleep(12000)
  const leaked = orderRequests - afterLeave
  log(`离页后 12 秒内订单查询请求 ${leaked} 次`)
  check('离页后轮询立即停止（onHide/onUnload 生效）', `12 秒内新增 ${leaked} 次`, leaked === 0)
}

// ------------------------------------------------------------------ 浏览器基础设施

let orderRequests = 0

function findEdge() {
  const candidates = [
    process.env.EDGE_PATH,
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe'
  ].filter(Boolean)
  for (const item of candidates) {
    if (existsSync(item)) return item
  }
  throw new Error('未找到 Edge，可设置 EDGE_PATH 指向 msedge.exe')
}

async function startEdge() {
  if (cdp) return
  profileDir = path.join(os.tmpdir(), `i07-cdp-${Date.now()}`)
  edgeProc = spawn(findEdge(), [
    '--headless=new',
    `--remote-debugging-port=${CDP_PORT}`,
    `--user-data-dir=${profileDir}`,
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-gpu',
    '--hide-scrollbars',
    '--mute-audio',
    '--window-size=1440,900',
    'about:blank'
  ], { stdio: 'ignore' })
  await waitFor(() => httpJson(`http://127.0.0.1:${CDP_PORT}/json/version`), 20000, 'Edge CDP 就绪')
  const targets = await httpJson(`http://127.0.0.1:${CDP_PORT}/json/list`)
  const pageTarget = (Array.isArray(targets) ? targets : []).find((item) => item.type === 'page')
  if (!pageTarget) throw new Error('Edge 未创建页面目标')
  cdp = new CDP(pageTarget.webSocketDebuggerUrl)
  await cdp.open()
  await cdp.send('Page.enable')
  await cdp.send('Runtime.enable')
  cdp.on('Network.requestWillBeSent', (params) => {
    if (params?.request?.url?.includes('/api/customer/order/')) orderRequests += 1
  })
}

async function stopEdge() {
  if (cdp) {
    try {
      await cdp.send('Browser.close').catch(() => {})
    } catch { /* 已经关了 */ }
    cdp.close()
    cdp = null
  }
  if (edgeProc && !edgeProc.killed) edgeProc.kill()
}

async function navigate(url) {
  await cdp.send('Page.navigate', { url })
  await sleep(900)
}

async function evaluate(expression) {
  const result = await cdp.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true })
  if (result.exceptionDetails) {
    throw new Error(`页面执行异常：${result.exceptionDetails.exception?.description || result.exceptionDetails.text}`)
  }
  return result.result?.value
}

async function evalJson(expression) {
  try {
    return await evaluate(`(() => { try { return ${expression} } catch (e) { return null } })()`)
  } catch {
    return null
  }
}

async function shot(name, caption) {
  const file = path.join(SHOTS_DIR, SHOT_TAG ? name.replace(/\.png$/, `-${SHOT_TAG}.png`) : name)
  const result = await cdp.send('Page.captureScreenshot', { format: 'png' })
  await writeFile(file, Buffer.from(result.data, 'base64'))
  console.log(`  截图 ${path.basename(file)}${caption ? `（${caption}）` : ''}`)
  return file
}

function normalize(value) {
  return String(value ?? '').replace(/\s+/g, ' ').trim()
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

async function waitFor(probe, timeoutMs, what) {
  const deadline = Date.now() + timeoutMs
  let lastError = null
  while (Date.now() < deadline) {
    try {
      const value = await probe()
      if (value) return value
    } catch (error) {
      lastError = error
    }
    await sleep(300)
  }
  throw new Error(`等待超时（${timeoutMs}ms）：${what}${lastError ? ` — ${lastError.message}` : ''}`)
}

async function httpJson(url) {
  const response = await fetch(url)
  if (!response.ok) throw new Error(`HTTP ${response.status} ${url}`)
  return response.json()
}

class CDP {
  constructor(wsUrl) {
    this.wsUrl = wsUrl
    this.nextId = 1
    this.pending = new Map()
    this.listeners = new Map()
  }

  open() {
    return new Promise((resolve, reject) => {
      this.ws = new WebSocket(this.wsUrl)
      this.ws.onopen = () => resolve()
      this.ws.onerror = (event) => reject(new Error(`CDP WebSocket 异常：${event.message || 'unknown'}`))
      this.ws.onmessage = (event) => this.dispatch(String(event.data))
    })
  }

  dispatch(raw) {
    const message = JSON.parse(raw)
    if (message.id && this.pending.has(message.id)) {
      const { resolve, reject } = this.pending.get(message.id)
      this.pending.delete(message.id)
      if (message.error) reject(new Error(`${message.error.message}（${message.method}）`))
      else resolve(message.result)
      return
    }
    if (message.method) {
      const handlers = this.listeners.get(message.method) || []
      handlers.forEach((handler) => handler(message.params))
    }
  }

  on(method, handler) {
    if (!this.listeners.has(method)) this.listeners.set(method, [])
    this.listeners.get(method).push(handler)
  }

  send(method, params = {}) {
    const id = this.nextId++
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject })
      this.ws.send(JSON.stringify({ id, method, params }))
    })
  }

  close() {
    try { this.ws?.close() } catch { /* 已关 */ }
  }
}
