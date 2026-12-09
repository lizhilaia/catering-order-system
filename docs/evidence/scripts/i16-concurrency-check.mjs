#!/usr/bin/env node
/**
 * I-16 · 10.2 第一项：单店 20 桌并发下单（localhost，单机）
 *
 * 口径（务必如实引用）：
 *   - 本脚本是**混合场景**（初始库存 15）：20 并发 → 成功 15 + 4003 5，证明「不超卖 + 不重复」，
 *     **不是「20 桌全部成功」**；如需该结论另跑库存充足的并发。
 *   - 这是**单机 localhost** 并发，不是局域网并发；表24 的「单店二十桌同时提交不出现超卖与重复订单」只验证服务端并发正确性。
 *   - 库存口径沿用 I-12 裁决 A：下单即扣 DB 是唯一扣减时点；Redis 预扣键是快路闸门。
 *
 * 断言：
 *   1) 20 个请求全部有响应（无 5000）
 *   2) 成功数 = 初始库存（15），其余为 4003，且 4003 数 = 20 - 成功数
 *   3) DB 订单行数 = 成功数（按本次幂等键前缀统计），无重复订单
 *   4) DB dish_sku.stock = 初始 - 成功数（且 >= 0，无超卖）
 *   5) Redis 预扣键 = DB stock（两侧一致；键由首次预扣播种）
 *   6) 同一幂等键并发双发：返回同一订单号，DB 只有 1 行
 *
 * 用法（demo1 根目录；后端与 MySQL/Redis 已启动）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='***'
 *   node docs/evidence/scripts/i16-concurrency-check.mjs
 */

import { execFileSync } from 'node:child_process'
import { createHmac } from 'node:crypto'

const API = process.env.API_BASE || 'http://localhost:8080'
const STORE_ID = Number(process.env.STORE_ID || 1)
const TABLE_COUNT = Number(process.env.TABLE_COUNT || 20)
const INITIAL_STOCK = Number(process.env.INITIAL_STOCK || 15)
const QR_SECRET = process.env.QR_SIGN_SECRET || 'i14-dev-only-qr-secret-0123456789abcdef'
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const REDIS_CLI = process.env.REDIS_CLI_BIN || 'D:/Redis/redis-cli.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const REDIS_DB = process.env.REDIS_DB_NUM || '2'
// 端口可用环境变量覆盖：默认 6379（本机 6379 被占用时用 REDIS_PORT=6380）
const REDIS_PORT = String(process.env.REDIS_PORT || 6379)

const suffix = String(Date.now()).slice(-6)
const AREA = 'I-16 并发区'
const checks = []
const failures = []
const created = { tables: [], dishId: 0, skuId: 0, dupDishId: 0, dupSkuId: 0 }

function check(name, detail, ok) {
  checks.push({ name, ok })
  if (!ok) failures.push(name)
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

function mysql(sql) {
  try {
    return execFileSync(MYSQL_BIN, ['-uroot', '-proot', '-N', '--default-character-set=utf8mb4', DB_NAME, '-e', sql], {
      encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe']
    }).trim()
  } catch (error) {
    throw new Error(`mysql 失败: ${String(error.stderr || error.message).slice(0, 300)}`)
  }
}

function redisGet(key) {
  try {
    return execFileSync(REDIS_CLI, ['-p', REDIS_PORT, '-n', REDIS_DB, 'GET', key], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim()
  } catch (error) {
    throw new Error(`redis-cli 失败: ${String(error.stderr || error.message).slice(0, 200)}`)
  }
}

async function api(path, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(API + path, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(20000)
  })
  let json = null
  try { json = await response.json() } catch { /* 非 JSON */ }
  return { status: response.status, json }
}

async function login(username, password) {
  const r = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  if (r.json?.code !== 0) throw new Error(`登录失败 ${username}: ${r.status} ${JSON.stringify(r.json)}`)
  return r.json.data.token
}

function sign(storeId, tableId) {
  return createHmac('sha256', QR_SECRET).update(`${storeId}|${tableId}`).digest('base64url')
}

async function guestToken(tableId) {
  const r = await api('/api/customer/guest-token', {
    method: 'POST', body: { storeId: STORE_ID, tableId, sig: sign(STORE_ID, tableId) }
  })
  if (r.json?.code !== 0) throw new Error(`换访客令牌失败 table=${tableId}: ${JSON.stringify(r.json)}`)
  return r.json.data.token
}

async function prepare(managerToken) {
  const categories = await api(`/api/admin/dish-categories?storeId=${STORE_ID}&pageNum=1&pageSize=100`, { token: managerToken })
  const categoryId = categories.json?.data?.list?.[0]?.id
  if (!categoryId) throw new Error('没有可用分类，无法建测试菜品')

  const dish = await api(`/api/admin/dishes?storeId=${STORE_ID}`, {
    method: 'POST', token: managerToken,
    body: {
      categoryId, dishName: `I16并发菜${suffix}`, price: 10.00, unit: '份', description: 'I-16 并发压测用', sortNo: 0,
      skus: [{ skuName: '标准', priceExtra: 0.00, stock: INITIAL_STOCK, sortNo: 0 }]
    }
  })
  if (dish.json?.code !== 0) throw new Error(`建菜品失败: ${JSON.stringify(dish.json)}`)
  created.dishId = dish.json.data.id
  created.skuId = dish.json.data.skus[0].id

  const dupDish = await api(`/api/admin/dishes?storeId=${STORE_ID}`, {
    method: 'POST', token: managerToken,
    body: {
      categoryId, dishName: `I16幂等菜${suffix}`, price: 8.00, unit: '份', description: 'I-16 幂等测试', sortNo: 0,
      skus: [{ skuName: '标准', priceExtra: 0.00, stock: 5, sortNo: 0 }]
    }
  })
  if (dupDish.json?.code !== 0) throw new Error(`建幂等菜品失败: ${JSON.stringify(dupDish.json)}`)
  created.dupDishId = dupDish.json.data.id
  created.dupSkuId = dupDish.json.data.skus[0].id

  for (let i = 1; i <= TABLE_COUNT; i++) {
    const tableNo = `I16C${suffix}${String(i).padStart(2, '0')}`
    const r = await api(`/api/admin/tables?storeId=${STORE_ID}`, {
      method: 'POST', token: managerToken, body: { tableNo, area: AREA, seats: 4 }
    })
    if (r.json?.code !== 0) throw new Error(`建桌台失败 ${tableNo}: ${JSON.stringify(r.json)}`)
    created.tables.push({ id: r.json.data.id, tableNo })
  }
  console.log(`[准备] 菜品 ${created.dishId} / 规格 ${created.skuId} 初始库存 ${INITIAL_STOCK}；桌台 ${TABLE_COUNT} 张（区域 ${AREA}）`)
}

async function main() {
  if (!process.env.MANAGER_USERNAME || !process.env.MANAGER_PASSWORD) {
    throw new Error('缺少 MANAGER_USERNAME / MANAGER_PASSWORD 环境变量')
  }
  const managerToken = await login(process.env.MANAGER_USERNAME, process.env.MANAGER_PASSWORD)
  await prepare(managerToken)

  const tokens = []
  for (const table of created.tables) tokens.push(await guestToken(table.id))

  const keyPrefix = `i16c-${suffix}-`
  const startedAt = Date.now()
  const results = await Promise.all(tokens.map((token, index) => api('/api/customer/order', {
    method: 'POST', token,
    body: {
      idempotentKey: `${keyPrefix}${index + 1}`,
      items: [{ dishId: created.dishId, skuId: created.skuId, quantity: 1 }],
      remark: 'I-16 并发'
    }
  })))
  const elapsed = Date.now() - startedAt

  const success = results.filter((r) => r.json?.code === 0)
  const stockShort = results.filter((r) => r.json?.code === 4003)
  const other = results.filter((r) => r.json?.code !== 0 && r.json?.code !== 4003)
  console.log(`[并发] ${TABLE_COUNT} 个请求耗时 ${elapsed}ms；成功 ${success.length}、4003 ${stockShort.length}、其他 ${other.length}`)
  if (other.length) console.log(`[其他响应] ${JSON.stringify(other.map((r) => ({ s: r.status, c: r.json?.code, m: r.json?.message })))}`)

  check('20 个请求全部有响应（无 5000）', `other=${other.length}`, other.length === 0)
  check('成功数 = 初始库存（不超卖）', `success=${success.length} expected=${INITIAL_STOCK}`, success.length === INITIAL_STOCK)
  check('4003 数 = 20 - 成功数', `4003=${stockShort.length}`, stockShort.length === TABLE_COUNT - INITIAL_STOCK)
  check('成功响应都带订单号', `orders=${success.filter((r) => r.json?.data?.orderNo).length}`, success.every((r) => r.json?.data?.orderNo))

  const orderRows = Number(mysql(`SELECT COUNT(*) FROM biz_order WHERE store_id=${STORE_ID} AND deleted=0 AND idempotent_key LIKE '${keyPrefix}%'`))
  const orderNos = Number(mysql(`SELECT COUNT(DISTINCT order_no) FROM biz_order WHERE store_id=${STORE_ID} AND deleted=0 AND idempotent_key LIKE '${keyPrefix}%'`))
  check('DB 订单行数 = 成功数', `rows=${orderRows} success=${success.length}`, orderRows === success.length)
  check('订单号无重复', `distinct=${orderNos} rows=${orderRows}`, orderNos === orderRows)

  const stockDb = Number(mysql(`SELECT stock FROM dish_sku WHERE id=${created.skuId}`))
  const stockRedis = redisGet(`catering:stock:${STORE_ID}:${created.skuId}`)
  check('DB stock = 初始 - 成功数，且 >= 0', `db=${stockDb} expected=${INITIAL_STOCK - success.length}`, stockDb === INITIAL_STOCK - success.length && stockDb >= 0)
  check('Redis 预扣键 = DB stock', `redis=${stockRedis === '' ? '(nil)' : stockRedis} db=${stockDb}`, stockRedis === String(stockDb))

  // 同一幂等键并发双发
  const dupKey = `i16dup-${suffix}`
  const dupToken = tokens[0]
  const dupBody = { idempotentKey: dupKey, items: [{ dishId: created.dupDishId, skuId: created.dupSkuId, quantity: 1 }], remark: 'I-16 幂等' }
  const dup = await Promise.all([
    api('/api/customer/order', { method: 'POST', token: dupToken, body: dupBody }),
    api('/api/customer/order', { method: 'POST', token: dupToken, body: dupBody })
  ])
  const dupRows = Number(mysql(`SELECT COUNT(*) FROM biz_order WHERE store_id=${STORE_ID} AND deleted=0 AND idempotent_key='${dupKey}'`))
  const dupOk = dup.filter((r) => r.json?.code === 0)
  const dupBusy = dup.filter((r) => r.json?.code === 4001)
  const dupNos = dupOk.map((r) => r.json.data.orderNo)
  check('同键并发双发只落 1 行', `rows=${dupRows}`, dupRows === 1)
  const dupSemantics = (dupOk.length === 2 && new Set(dupNos).size === 1)
    || (dupOk.length === 1 && dupBusy.length === 1
      && String(dupBusy[0].json?.message || '').includes('订单正在提交'))
  check('同键双发：返回同一订单号，或一侧 4001「订单正在提交，请稍后重试」',
    `codes=${dup.map((r) => r.json?.code).join('/')} msg=${dup.map((r) => r.json?.message).join('|')} nos=${dupNos.join(',')}`,
    dupSemantics)
  const retry = await api('/api/customer/order', { method: 'POST', token: dupToken, body: dupBody })
  check('同键串行重试回放原单（不再新建）', `code=${retry.json?.code} no=${retry.json?.data?.orderNo}`,
    retry.json?.code === 0 && retry.json?.data?.orderNo === dupNos[0])
  const dupRowsAfter = Number(mysql(`SELECT COUNT(*) FROM biz_order WHERE store_id=${STORE_ID} AND deleted=0 AND idempotent_key='${dupKey}'`))
  check('重试后订单行数仍为 1', `rows=${dupRowsAfter}`, dupRowsAfter === 1)

  const stockAfterDup = Number(mysql(`SELECT stock FROM dish_sku WHERE id=${created.dupSkuId}`))
  check('幂等请求不二次扣库存（幂等菜 stock=4）', `db=${stockAfterDup} redis=${redisGet(`catering:stock:${STORE_ID}:${created.dupSkuId}`)}`,
    stockAfterDup === 4)

  console.log('')
  const passed = checks.filter((c) => c.ok).length
  console.log(`合计 ${checks.length} 项，通过 ${passed}，失败 ${failures.length}`)
  if (failures.length) console.log(`失败项：${failures.join('；')}`)
  console.log(`[新增数据] 并发菜 ${created.dishId}/规格 ${created.skuId}（库存 0）、幂等菜 ${created.dupDishId}/规格 ${created.dupSkuId}（库存 4）；桌台 ${created.tables.map((t) => t.tableNo).join(',')}`)
  console.log(`[口径] 单机 localhost 并发，非局域网；库存口径 A（下单即扣 DB）。`)
  process.exit(failures.length === 0 ? 0 : 1)
}

main().catch((error) => {
  console.error(`脚本异常：${error.stack || error.message}`)
  process.exit(2)
})