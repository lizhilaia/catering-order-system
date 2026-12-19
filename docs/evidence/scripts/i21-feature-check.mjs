#!/usr/bin/env node
/**
 * I-21 · 五项能力的端到端 API 实测（dev 环境，localhost）
 *
 * 覆盖：
 *   A. 模拟支付回调：签名/时间戳/状态机/幂等 + 10 次样本处理时延（要求 < 2000ms）
 *   B. 订单评价：结账后可评、未结账 4004、重复 4001、后台评价列表
 *   C. 后厨制作单：内容组装、打印计数（打印/重打）、状态限制、权限与门店口径
 *   D. 总部统一菜库：模板创建（storeId=0）、下发到门店、再次下发覆盖模板字段并保留门店库存/上下架
 *
 * 用法（demo1 根目录；后端 8080、MySQL、Redis 已启动）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='***'
 *   $env:ADMIN_USERNAME='admin'; $env:ADMIN_PASSWORD='***'
 *   $env:CASHIER_USERNAME='cashier01'; $env:CASHIER_PASSWORD='***'
 *   node docs/evidence/scripts/i21-feature-check.mjs
 */

import { execFileSync } from 'node:child_process'
import { createHmac } from 'node:crypto'

const API = process.env.API_BASE || 'http://localhost:8080'
const STORE_ID = Number(process.env.STORE_ID || 1)
const QR_SECRET = process.env.QR_SIGN_SECRET || 'i14-dev-only-qr-secret-0123456789abcdef'
const CALLBACK_SECRET = process.env.PAY_CALLBACK_SECRET || QR_SECRET
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'

const suffix = String(Date.now()).slice(-7)
const TABLE_NO = `I21F${suffix}`
const checks = []
const failures = []
const cleanupState = { orderIds: [], reviewIds: [], tableId: 0, tplCategoryId: 0, tplDishId: 0, tplSkuIds: [], storeId: 0, storeName: `I21Store${suffix}` }

function check(name, detail, ok) {
  checks.push({ name, ok })
  if (!ok) failures.push(name)
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

function mysql(sql) {
  try {
    return execFileSync(MYSQL_BIN, ['-uroot', '-proot', '-N', '-B', '--default-character-set=utf8mb4', DB_NAME, '-e', sql],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim()
  } catch (error) {
    throw new Error(`mysql 失败: ${String(error.stderr || error.message).slice(0, 400)}`)
  }
}

async function api(path, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const started = performance.now()
  const response = await fetch(API + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(20000) })
  const elapsed = performance.now() - started
  let json = null
  try { json = await response.json() } catch { /* 非 JSON */ }
  return { status: response.status, json, elapsed }
}

async function login(username, password) {
  const r = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  if (r.json?.code !== 0) throw new Error(`登录失败 ${username}: ${r.status} ${JSON.stringify(r.json)}`)
  return r.json.data.token
}

function hmac(secret, payload) {
  return createHmac('sha256', secret).update(payload).digest('base64url')
}

function qrSign(storeId, tableId) {
  return hmac(QR_SECRET, `${storeId}|${tableId}`)
}

async function guestToken(tableId) {
  const r = await api('/api/customer/guest-token', { method: 'POST', body: { storeId: STORE_ID, tableId, sig: qrSign(STORE_ID, tableId) } })
  if (r.json?.code !== 0) throw new Error(`换访客令牌失败: ${JSON.stringify(r.json)}`)
  return r.json.data.token
}

function seedOrder({ tag, status, tableId, tableNo }) {
  const orderNo = `${tag}${suffix}${String(cleanupState.orderIds.length + 1).padStart(2, '0')}`
  mysql(`INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, created_at, updated_at, deleted) ` +
    `VALUES ('${orderNo}', ${STORE_ID}, ${tableId}, '${tableNo}', 2, ${status}, 1, 30.00, 0.00, 30.00, '', 'i21f-${orderNo}', NOW(), NOW(), 0);`)
  const id = Number(mysql(`SELECT id FROM biz_order WHERE order_no='${orderNo}';`))
  cleanupState.orderIds.push(id)
  return { id, orderNo }
}

function cleanup() {
  try {
    const ids = cleanupState.orderIds.join(',')
    if (ids) {
      mysql(`DELETE FROM operation_log WHERE object_type='biz_order' AND object_id IN (${ids});`)
      mysql(`DELETE FROM payment_record WHERE order_id IN (${ids});`)
      mysql(`DELETE FROM order_item WHERE order_id IN (${ids});`)
      mysql(`DELETE FROM order_review WHERE order_id IN (${ids});`)
      mysql(`DELETE FROM biz_order WHERE id IN (${ids});`)
    }
    if (cleanupState.reviewIds.length > 0) {
      mysql(`DELETE FROM operation_log WHERE object_type='order_review' AND object_id IN (${cleanupState.reviewIds.join(',')});`)
    }
    if (cleanupState.tableId > 0) {
      mysql(`DELETE FROM dining_table WHERE id=${cleanupState.tableId};`)
    }
    if (cleanupState.tplDishId > 0) {
      mysql(`DELETE FROM operation_log WHERE object_type IN ('dish','dish_category','dish_sku') AND (object_id=${cleanupState.tplDishId} OR object_id=${cleanupState.tplCategoryId} OR object_id IN (${[cleanupState.tplSkuIds.join(',') || '0'].join(',')}));`)
      mysql(`DELETE FROM dish_sku WHERE dish_id=${cleanupState.tplDishId};`)
      mysql(`DELETE FROM dish WHERE id=${cleanupState.tplDishId};`)
    }
    if (cleanupState.tplCategoryId > 0) {
      mysql(`DELETE FROM dish_category WHERE id=${cleanupState.tplCategoryId};`)
    }
    if (cleanupState.storeId > 0) {
      const localDishIds = mysql(`SELECT id FROM dish WHERE store_id=${cleanupState.storeId};`).split(/\r?\n/).filter(Boolean).join(',')
      if (localDishIds) {
        mysql(`DELETE FROM operation_log WHERE object_type IN ('dish','dish_sku') AND object_id IN (${localDishIds});`)
      }
      mysql(`DELETE FROM dish_sku WHERE store_id=${cleanupState.storeId};`)
      mysql(`DELETE FROM dish WHERE store_id=${cleanupState.storeId};`)
      mysql(`DELETE FROM dish_category WHERE store_id=${cleanupState.storeId};`)
      mysql(`DELETE FROM operation_log WHERE store_id=${cleanupState.storeId};`)
      mysql(`DELETE FROM store WHERE id=${cleanupState.storeId};`)
    }
    if (cleanupState.storeName) {
      mysql(`DELETE FROM operation_log WHERE action='DISH_TEMPLATE_PUBLISH' AND detail LIKE '%${cleanupState.storeName}%';`)
    }
  } catch (error) {
    console.log(`清理告警: ${String(error.message || error).slice(0, 300)}`)
  }
}

async function main() {
  const manager = await login(process.env.MANAGER_USERNAME || 'manager01', process.env.MANAGER_PASSWORD || 'Store@123')
  const admin = await login(process.env.ADMIN_USERNAME || 'admin', process.env.ADMIN_PASSWORD || 'Admin@123')
  const cashier = await login(process.env.CASHIER_USERNAME || 'cashier01', process.env.CASHIER_PASSWORD || 'Cashier@123')

  mysql(`INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) VALUES (${STORE_ID}, '${TABLE_NO}', 'I21 API', 2, 4, 0);`)
  cleanupState.tableId = Number(mysql(`SELECT id FROM dining_table WHERE store_id=${STORE_ID} AND table_no='${TABLE_NO}';`))
  console.log(`=== I-21 端到端 API 实测 时间=${new Date().toISOString()} storeId=${STORE_ID} table=${TABLE_NO} ===`)

  // ------------------------------------------------------------ A. 模拟支付回调
  console.log('\n--- A. 模拟支付回调（签名 + 状态机 + 幂等 + 时延）---')
  const latencies = []
  let firstCallback = null
  for (let i = 1; i <= 10; i++) {
    const order = seedOrder({ tag: 'P21F', status: 2, tableId: cleanupState.tableId, tableNo: TABLE_NO })
    mysql(`UPDATE dining_table SET status=3 WHERE id=${cleanupState.tableId};`)
    const payNo = `PAY21${suffix}${String(i).padStart(2, '0')}`
    mysql(`INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, status, operator_id, paid_at, created_at, updated_at, deleted) ` +
      `VALUES ('${payNo}', ${STORE_ID}, ${order.id}, '${order.orderNo}', 1, 30.00, 0, 0, NULL, NOW(), NOW(), 0);`)
    const ts = Date.now()
    const sign = hmac(CALLBACK_SECRET, `${payNo}|${ts}`)
    const response = await api('/api/pay/callback/mock', { method: 'POST', body: { payNo, timestamp: ts, sign } })
    latencies.push(response.elapsed)
    if (i === 1) firstCallback = { payNo, ts, sign, order }
    check(`样本${i} 回调 200 且支付单已支付`, `status=${response.status} code=${response.json?.code} paymentStatus=${response.json?.data?.paymentStatus}`,
      response.status === 200 && response.json?.code === 0 && response.json?.data?.paymentStatus === 1)
    const dbState = mysql(`SELECT CONCAT((SELECT status FROM payment_record WHERE pay_no='${payNo}'), '/', (SELECT status FROM biz_order WHERE id=${order.id}), '/', (SELECT status FROM dining_table WHERE id=${cleanupState.tableId}));`)
    check(`样本${i} DB 状态：支付单1/订单3/桌台4`, dbState, dbState === '1/3/4')
  }
  latencies.sort((a, b) => a - b)
  const p = (arr, q) => arr[Math.min(arr.length - 1, Math.ceil((q / 100) * arr.length) - 1)]
  console.log(`回调处理时延 10 样本: min=${latencies[0].toFixed(1)} p50=${p(latencies, 50).toFixed(1)} p95=${p(latencies, 95).toFixed(1)} max=${latencies[latencies.length - 1].toFixed(1)} ms`)
  check('支付回调处理时延 < 2000ms（max）', `max=${latencies[latencies.length - 1].toFixed(1)}ms`, latencies[latencies.length - 1] < 2000)
  check('支付回调处理时延 < 2000ms（P95）', `p95=${p(latencies, 95).toFixed(1)}ms`, p(latencies, 95) < 2000)

  const replay = await api('/api/pay/callback/mock', { method: 'POST', body: { payNo: firstCallback.payNo, timestamp: firstCallback.ts, sign: firstCallback.sign } })
  check('重复回调幂等 200', `status=${replay.status} paymentStatus=${replay.json?.data?.paymentStatus}`,
    replay.status === 200 && replay.json?.data?.paymentStatus === 1)
  const replayLogs = Number(mysql(`SELECT COUNT(*) FROM operation_log WHERE object_id=${firstCallback.order.id} AND action='模拟支付回调';`))
  check('重复回调不重复写日志', `logs=${replayLogs}`, replayLogs === 1)

  // 错误分支：用新的待支付单
  const orderBad = seedOrder({ tag: 'P21B', status: 2, tableId: cleanupState.tableId, tableNo: TABLE_NO })
  mysql(`UPDATE dining_table SET status=3 WHERE id=${cleanupState.tableId};`)
  const payBad = `PAY21B${suffix}`
  mysql(`INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, status, operator_id, paid_at, created_at, updated_at, deleted) ` +
    `VALUES ('${payBad}', ${STORE_ID}, ${orderBad.id}, '${orderBad.orderNo}', 1, 30.00, 0, 0, NULL, NOW(), NOW(), 0);`)
  const tsBad = Date.now()
  const badSign = await api('/api/pay/callback/mock', { method: 'POST', body: { payNo: payBad, timestamp: tsBad, sign: hmac(CALLBACK_SECRET, `${payBad}|${tsBad}`) + 'x' } })
  check('错误签名 403', `status=${badSign.status} code=${badSign.json?.code}`, badSign.status === 403 && badSign.json?.code === 403)
  const oldTs = Date.now() - 301000
  const expired = await api('/api/pay/callback/mock', { method: 'POST', body: { payNo: payBad, timestamp: oldTs, sign: hmac(CALLBACK_SECRET, `${payBad}|${oldTs}`) } })
  check('过期时间戳 4001', `status=${expired.status} code=${expired.json?.code} message=${expired.json?.message}`,
    expired.status === 400 && expired.json?.code === 4001)
  const unknown = await api('/api/pay/callback/mock', { method: 'POST', body: { payNo: `PAY-UNKNOWN-${suffix}`, timestamp: Date.now(), sign: hmac(CALLBACK_SECRET, `PAY-UNKNOWN-${suffix}|${Date.now()}`) } })
  check('未知支付单 404', `status=${unknown.status}`, unknown.status === 404)

  // ------------------------------------------------------------ B. 评价
  console.log('\n--- B. 订单评价（顾客端 + 后台查看）---')
  mysql(`UPDATE dining_table SET status=2 WHERE id=${cleanupState.tableId};`)
  const guest = await guestToken(cleanupState.tableId)
  const revOrder = seedOrder({ tag: 'R21F', status: 3, tableId: cleanupState.tableId, tableNo: TABLE_NO })
  const before = await api(`/api/customer/order/${revOrder.orderNo}/review`, { token: guest })
  check('未评价状态 reviewed=false', `status=${before.status} reviewed=${before.json?.data?.reviewed}`, before.status === 200 && before.json?.data?.reviewed === false)
  const submit = await api(`/api/customer/order/${revOrder.orderNo}/review`, { method: 'POST', token: guest, body: { rating: 5, content: '很好吃的 I21 自动化评价' } })
  check('已结账订单提交评价 200', `status=${submit.status} rating=${submit.json?.data?.rating}`, submit.status === 200 && submit.json?.data?.rating === 5)
  const dup = await api(`/api/customer/order/${revOrder.orderNo}/review`, { method: 'POST', token: guest, body: { rating: 4, content: '重复' } })
  check('重复评价 4001', `status=${dup.status} code=${dup.json?.code} message=${dup.json?.message}`, dup.status === 400 && dup.json?.code === 4001)
  const after = await api(`/api/customer/order/${revOrder.orderNo}/review`, { token: guest })
  check('评价后状态 reviewed=true', `reviewed=${after.json?.data?.reviewed} rating=${after.json?.data?.rating}`, after.json?.data?.reviewed === true && after.json?.data?.rating === 5)
  const reviewIds = mysql(`SELECT id FROM order_review WHERE order_id=${revOrder.id};`).split(/\r?\n/).filter(Boolean)
  cleanupState.reviewIds.push(...reviewIds.map(Number))
  const pendingOrder = seedOrder({ tag: 'R21P', status: 2, tableId: cleanupState.tableId, tableNo: TABLE_NO })
  const notSettled = await api(`/api/customer/order/${pendingOrder.orderNo}/review`, { method: 'POST', token: guest, body: { rating: 5, content: '' } })
  check('未结账订单评价 4004', `status=${notSettled.status} code=${notSettled.json?.code}`, notSettled.status === 400 && notSettled.json?.code === 4004)
  const badRating = await api(`/api/customer/order/${revOrder.orderNo}/review`, { method: 'POST', token: guest, body: { rating: 0, content: '' } })
  check('评分越界 4001', `status=${badRating.status} code=${badRating.json?.code}`, badRating.status === 400 && badRating.json?.code === 4001)
  const today = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  const day = `${today.getFullYear()}-${pad(today.getMonth() + 1)}-${pad(today.getDate())}`
  const adminList = await api(`/api/admin/reviews?storeId=${STORE_ID}&dateFrom=${day}&dateTo=${day}&pageSize=100`, { token: admin })
  check('后台评价列表（总部按门店）含本单', `status=${adminList.status} contains=${adminList.json?.data?.list?.some((r) => r.orderNo === revOrder.orderNo)}`,
    adminList.status === 200 && adminList.json?.data?.list?.some((r) => r.orderNo === revOrder.orderNo))
  const managerList = await api(`/api/admin/reviews?dateFrom=${day}&dateTo=${day}&pageSize=100`, { token: manager })
  check('店长评价列表（本店）200', `status=${managerList.status} total=${managerList.json?.data?.total}`, managerList.status === 200)
  const hqMissingStore = await api('/api/admin/reviews', { token: admin })
  check('总部未传 storeId 4001', `status=${hqMissingStore.status} code=${hqMissingStore.json?.code}`, hqMissingStore.status === 400 && hqMissingStore.json?.code === 4001)

  // ------------------------------------------------------------ C. 后厨制作单
  console.log('\n--- C. 后厨制作单（内容 + 打印记录 + 状态/权限）---')
  const ticketOrder = seedOrder({ tag: 'K21F', status: 0, tableId: cleanupState.tableId, tableNo: TABLE_NO })
  mysql(`INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) VALUES ` +
    `(${STORE_ID}, ${ticketOrder.id}, '${ticketOrder.orderNo}', 0, 'I21 Dish A', 0, 'Big', 12.00, 2, 24.00, 'no peanut', 0, NOW(), NOW(), 0), ` +
    `(${STORE_ID}, ${ticketOrder.id}, '${ticketOrder.orderNo}', 0, 'I21 Dish B', 0, '', 6.00, 1, 6.00, '', 0, NOW(), NOW(), 0), ` +
    `(${STORE_ID}, ${ticketOrder.id}, '${ticketOrder.orderNo}', 0, 'I21 Refunded', 0, '', 8.00, 1, 8.00, '', 3, NOW(), NOW(), 0);`)
  const tk = await api(`/api/kds/order/${ticketOrder.id}/ticket`, { token: manager })
  check('制作单内容 200 且只有 2 条有效明细', `status=${tk.status} items=${tk.json?.data?.items?.length} printCount=${tk.json?.data?.printCount}`,
    tk.status === 200 && tk.json?.data?.items?.length === 2 && tk.json?.data?.printCount === 0)
  check('制作单含桌号/订单号/门店/时间', `tableNo=${tk.json?.data?.tableNo} orderNo=${tk.json?.data?.orderNo} store=${tk.json?.data?.storeName}`,
    tk.json?.data?.tableNo === TABLE_NO && tk.json?.data?.orderNo === ticketOrder.orderNo && !!tk.json?.data?.storeName && !!tk.json?.data?.printedAt)
  const log1 = await api(`/api/kds/order/${ticketOrder.id}/ticket/log`, { method: 'POST', token: manager, body: { result: 'PRINTED' } })
  const log2 = await api(`/api/kds/order/${ticketOrder.id}/ticket/log`, { method: 'POST', token: manager, body: { result: 'BLOCKED' } })
  check('首次打印日志：printCount=1 打印制作单', `count=${log1.json?.data?.printCount} action=${log1.json?.data?.action}`, log1.json?.data?.printCount === 1 && log1.json?.data?.action === '打印制作单')
  check('重打日志：printCount=2 重打制作单', `count=${log2.json?.data?.printCount} action=${log2.json?.data?.action}`, log2.json?.data?.printCount === 2 && log2.json?.data?.action === '重打制作单')
  const badResult = await api(`/api/kds/order/${ticketOrder.id}/ticket/log`, { method: 'POST', token: manager, body: { result: 'OK' } })
  check('非法打印结果 4001', `status=${badResult.status} code=${badResult.json?.code}`, badResult.status === 400 && badResult.json?.code === 4001)
  const storeParam = await api(`/api/kds/order/${ticketOrder.id}/ticket?storeId=${STORE_ID}`, { token: manager })
  check('KDS 带 storeId 参数 4001', `status=${storeParam.status} code=${storeParam.json?.code}`, storeParam.status === 400 && storeParam.json?.code === 4001)
  const hqTicket = await api(`/api/kds/order/${ticketOrder.id}/ticket`, { token: admin })
  check('总部账号访问制作单 403', `status=${hqTicket.status}`, hqTicket.status === 403)
  const cashierTicket = await api(`/api/kds/order/${ticketOrder.id}/ticket`, { token: cashier })
  check('收银员访问制作单 403', `status=${cashierTicket.status}`, cashierTicket.status === 403)
  mysql(`UPDATE biz_order SET status=2 WHERE id=${ticketOrder.id};`)
  const readyTicket = await api(`/api/kds/order/${ticketOrder.id}/ticket`, { token: manager })
  check('已出餐订单不允许打印制作单 4004', `status=${readyTicket.status} code=${readyTicket.json?.code}`, readyTicket.status === 400 && readyTicket.json?.code === 4004)

  // ------------------------------------------------------------ D. 总部统一菜库
  console.log('\n--- D. 总部统一菜库（模板 storeId=0 + 下发/覆盖）---')
  // 开发库演示数据可能自带总部模板（sql/demo_data.sql）；按当前启用模板基数计算本次下发期望
  const tplBase = {
    cat: Number(mysql("SELECT COUNT(*) FROM dish_category WHERE store_id=0 AND deleted=0 AND status=1;")),
    dish: Number(mysql("SELECT COUNT(*) FROM dish WHERE store_id=0 AND deleted=0 AND status=1;")),
    sku: Number(mysql("SELECT COUNT(*) FROM dish_sku WHERE store_id=0 AND deleted=0 AND status=1;"))
  }
  const expectPub = { cat: tplBase.cat + 1, dish: tplBase.dish + 1, sku: tplBase.sku + 2 }
  const catResp = await api('/api/admin/dish-categories?storeId=0', { method: 'POST', token: admin, body: { categoryName: `I21TplCat${suffix}`, sortNo: 1 } })
  cleanupState.tplCategoryId = catResp.json?.data?.id || 0
  check('总部创建模板分类 200', `status=${catResp.status} id=${cleanupState.tplCategoryId}`, catResp.status === 200 && cleanupState.tplCategoryId > 0)
  const dishResp = await api('/api/admin/dishes?storeId=0', {
    method: 'POST', token: admin,
    body: {
      categoryId: cleanupState.tplCategoryId, dishName: `I21TplDish${suffix}`, imageUrl: '', price: 12.0, unit: 'u',
      description: '', sortNo: 1,
      skus: [{ skuName: 'Small', priceExtra: 0.0, stock: 0, sortNo: 1 }, { skuName: 'Large', priceExtra: 5.0, stock: 0, sortNo: 2 }]
    }
  })
  cleanupState.tplDishId = dishResp.json?.data?.id || 0
  cleanupState.tplSkuIds = (dishResp.json?.data?.skus || []).map((s) => s.id)
  check('总部创建模板菜品（2 规格）200', `status=${dishResp.status} dishId=${cleanupState.tplDishId} skus=${cleanupState.tplSkuIds.length}`,
    dishResp.status === 200 && cleanupState.tplDishId > 0 && cleanupState.tplSkuIds.length === 2)

  mysql(`INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, deleted) VALUES ('I21S${suffix}', '${cleanupState.storeName}', '', '', 1, 0, 0);`)
  cleanupState.storeId = Number(mysql(`SELECT id FROM store WHERE store_code='I21S${suffix}';`))
  mysql(`UPDATE store SET store_id=id WHERE id=${cleanupState.storeId};`)
  const pub1 = await api('/api/admin/dish-templates/publish', { method: 'POST', token: admin, body: { storeIds: [cleanupState.storeId], defaultStock: 42 } })
  const r1 = pub1.json?.data?.results?.[0] || {}
  check('首次下发：全部启用模板（含演示模板 + 本次 1/1/2）都新建', `status=${pub1.status} c=${r1.categoriesCreated}/${expectPub.cat} d=${r1.dishesCreated}/${expectPub.dish} s=${r1.skusCreated}/${expectPub.sku}`,
    pub1.status === 200 && r1.categoriesCreated === expectPub.cat && r1.dishesCreated === expectPub.dish && r1.skusCreated === expectPub.sku)
  const localDish = mysql(`SELECT CONCAT(id, '/', template_id, '/', price, '/', status) FROM dish WHERE store_id=${cleanupState.storeId} AND template_id=${cleanupState.tplDishId};`)
  check('门店副本 template_id 关联正确、价格 12.00', localDish, localDish.startsWith('') && localDish.split('/')[1] === String(cleanupState.tplDishId) && localDish.split('/')[2] === '12.00')
  const localDishId = Number(localDish.split('/')[0])
  const localSkuStocks = mysql(`SELECT GROUP_CONCAT(stock ORDER BY id) FROM dish_sku WHERE dish_id=${localDishId};`)
  check('新建规格默认库存 42', localSkuStocks, localSkuStocks === '42,42')
  const storeList = await api(`/api/admin/dishes?storeId=${cleanupState.storeId}&pageSize=100`, { token: admin })
  check('门店菜品列表可见下发菜品', `status=${storeList.status} contains=${JSON.stringify(storeList.json?.data?.list || []).includes('I21TplDish' + suffix)}`,
    storeList.status === 200 && JSON.stringify(storeList.json?.data?.list || []).includes(`I21TplDish${suffix}`))

  // 门店本地覆盖：下架菜品 + 库存改为 7；总部改模板价 12→15
  mysql(`UPDATE dish SET status=0 WHERE id=${localDishId};`)
  mysql(`UPDATE dish_sku SET stock=7 WHERE dish_id=${localDishId};`)
  mysql(`UPDATE dish SET price=15.00 WHERE id=${cleanupState.tplDishId};`)
  const pub2 = await api('/api/admin/dish-templates/publish', { method: 'POST', token: admin, body: { storeIds: [cleanupState.storeId], defaultStock: 42 } })
  const r2 = pub2.json?.data?.results?.[0] || {}
  check('再次下发：只更新不再新建', `status=${pub2.status} cU=${r2.categoriesUpdated}/${expectPub.cat} dU=${r2.dishesUpdated}/${expectPub.dish} sU=${r2.skusUpdated}/${expectPub.sku} cC=${r2.categoriesCreated} dC=${r2.dishesCreated} sC=${r2.skusCreated}`,
    pub2.status === 200 && r2.categoriesUpdated === expectPub.cat && r2.dishesUpdated === expectPub.dish && r2.skusUpdated === expectPub.sku && r2.categoriesCreated === 0 && r2.dishesCreated === 0 && r2.skusCreated === 0)
  const afterOverride = mysql(`SELECT CONCAT(price, '/', status, '/', (SELECT GROUP_CONCAT(stock ORDER BY id) FROM dish_sku WHERE dish_id=${localDishId})) FROM dish WHERE id=${localDishId};`)
  check('覆盖模板价 15.00，保留门店下架状态与库存 7', afterOverride, afterOverride === '15.00/0/7,7')

  const managerPublish = await api('/api/admin/dish-templates/publish', { method: 'POST', token: manager, body: { storeIds: [cleanupState.storeId] } })
  check('店长下发 403', `status=${managerPublish.status}`, managerPublish.status === 403)
  const managerTemplateRead = await api('/api/admin/dishes?storeId=0', { token: manager })
  check('店长读模板 403', `status=${managerTemplateRead.status}`, managerTemplateRead.status === 403)
}

main()
  .catch((error) => {
    console.error(`FATAL ${error.stack || error.message}`)
    process.exitCode = 1
  })
  .finally(() => {
    cleanup()
    console.log(`\n合计 ${checks.length} 项，通过 ${checks.filter((c) => c.ok).length}，失败 ${failures.length}`)
    if (failures.length > 0) {
      console.log(`FAILED: ${failures.join(' | ')}`)
      process.exitCode = 1
    } else {
      console.log('清理完成：本次测试的订单/支付单/评价/桌台/模板/门店与日志已删除')
    }
  })
