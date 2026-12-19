#!/usr/bin/env node
/**
 * I-21 · B1 短时高并发下单压测（库存充足场景，非长时间压测）
 *
 * 目的：补齐「高峰并发下订单提交成功率」的可复核数据（成功率 / QPS / 延迟分位 / 数据一致性）。
 * 与 I-16 的 20 并发（初始库存 15，混合场景）不同，本脚本库存充足（INITIAL_STOCK 远大于总并发数），
 * 因此理论上应全部成功；任何失败都会按 HTTP 状态 / 业务码归类打印。
 *
 * 口径：
 *   - 单机 localhost，Node 内置 fetch 一次性同时发出 N 个请求（每个请求一张独立桌台 + 独立幂等键）；
 *   - 全部请求使用同一规格（热点库存行），验证 Redis 预扣 + DB 条件扣减在最坏串行点上的表现；
 *   - 逐档位依次执行（默认 50 / 100 / 200 并发），不包含长时间稳定性运行（8h 长跑属 I-16 证据，不重跑）；
 *   - 结束后清理本次创建的门店数据（订单/明细/日志/桌台/菜品/规格/Redis 键），不污染开发库。
 *
 * 用法（demo1 根目录；后端 8080、MySQL、Redis 已启动）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='***'
 *   $env:QR_SIGN_SECRET='...'; $env:REDIS_PORT='6379'; $env:REDIS_DB_NUM='0'
 *   node docs/evidence/scripts/i21-load-check.mjs
 *
 * 环境变量：
 *   API_BASE            默认 http://localhost:8080
 *   STORE_ID            默认 1
 *   CONCURRENCY_LEVELS  默认 50,100,200
 *   INITIAL_STOCK       默认 5000
 *   QR_SIGN_SECRET      默认 dev 演示值（与本地启动时一致）
 *   REDIS_PORT/REDIS_DB_NUM  默认 6379 / 0
 *   MYSQL_BIN / REDIS_CLI_BIN / DB_NAME  默认本机路径与 catering_order_dev
 */

import { execFileSync } from 'node:child_process'
import { createHmac } from 'node:crypto'

const API = process.env.API_BASE || 'http://localhost:8080'
const STORE_ID = Number(process.env.STORE_ID || 1)
const LEVELS = String(process.env.CONCURRENCY_LEVELS || '50,100,200')
  .split(',')
  .map((v) => Number(v.trim()))
  .filter((v) => Number.isInteger(v) && v > 0)
const INITIAL_STOCK = Number(process.env.INITIAL_STOCK || 5000)
const QR_SECRET = process.env.QR_SIGN_SECRET || 'i14-dev-only-qr-secret-0123456789abcdef'
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const REDIS_CLI = process.env.REDIS_CLI_BIN || 'D:/Redis/redis-cli.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const REDIS_PORT = String(process.env.REDIS_PORT || 6379)
const REDIS_DB = String(process.env.REDIS_DB_NUM || 0)

const suffix = String(Date.now()).slice(-7)
const PREFIX = `i21-${suffix}-`
const TABLE_PREFIX = `I21L${suffix}-`
const created = { categoryId: 0, dishId: 0, skuId: 0, tableIds: [], tableNos: [] }
const checks = []
const failures = []

function check(name, detail, ok) {
  checks.push({ name, ok })
  if (!ok) failures.push(name)
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

function mysql(sql) {
  try {
    return execFileSync(
      MYSQL_BIN,
      ['-uroot', '-proot', '-N', '-B', '--default-character-set=utf8mb4', DB_NAME, '-e', sql],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }
    ).trim()
  } catch (error) {
    throw new Error(`mysql 失败: ${String(error.stderr || error.message).slice(0, 400)}`)
  }
}

function redisGet(key) {
  try {
    return execFileSync(REDIS_CLI, ['-p', REDIS_PORT, '-n', REDIS_DB, 'GET', key], {
      encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe']
    }).trim()
  } catch (error) {
    return `ERR:${String(error.stderr || error.message).slice(0, 120)}`
  }
}

function redisDel(keys) {
  for (const key of keys) {
    try {
      execFileSync(REDIS_CLI, ['-p', REDIS_PORT, '-n', REDIS_DB, 'DEL', key], { stdio: 'ignore' })
    } catch { /* 清理失败不阻断报告 */ }
  }
}

async function api(path, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(API + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(30000)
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
  if (!categoryId) throw new Error('门店没有可用分类，无法创建压测菜品')

  const dish = await api(`/api/admin/dishes?storeId=${STORE_ID}`, {
    method: 'POST',
    token: managerToken,
    body: {
      categoryId,
      dishName: `I21压测菜${suffix}`,
      price: 10.0,
      unit: '份',
      description: 'I-21 短时并发压测用（脚本自动清理）',
      sortNo: 0,
      skus: [{ skuName: '标准', priceExtra: 0.0, stock: INITIAL_STOCK, sortNo: 0 }]
    }
  })
  if (dish.json?.code !== 0) throw new Error(`建压测菜品失败: ${JSON.stringify(dish.json)}`)
  created.dishId = dish.json.data.id
  created.skuId = dish.json.data.skus[0].id

  const maxTables = Math.max(...LEVELS)
  const values = []
  for (let i = 1; i <= maxTables; i++) {
    const tableNo = `${TABLE_PREFIX}${String(i).padStart(3, '0')}`
    created.tableNos.push(tableNo)
    values.push(`(${STORE_ID}, '${tableNo}', 'I-21 压测区', 0, 4, 0)`)
  }
  mysql(`INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) VALUES ${values.join(',')};`)
  const rows = mysql(`SELECT id FROM dining_table WHERE store_id=${STORE_ID} AND table_no LIKE '${TABLE_PREFIX}%' ORDER BY id;`)
    .split(/\r?\n/)
    .filter(Boolean)
  created.tableIds = rows.map(Number)
  if (created.tableIds.length !== maxTables) {
    throw new Error(`预置桌台数量不符: 期望 ${maxTables} 实际 ${created.tableIds.length}`)
  }

  // 访客令牌：每个桌台一枚（分批并发，避免一次打太多建连）
  const tokens = new Array(created.tableIds.length)
  const batch = 50
  for (let start = 0; start < created.tableIds.length; start += batch) {
    const slice = created.tableIds.slice(start, start + batch)
    const granted = await Promise.all(slice.map((id) => guestToken(id)))
    granted.forEach((token, idx) => { tokens[start + idx] = token })
  }
  return tokens
}

function percentile(sorted, p) {
  if (sorted.length === 0) return 0
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1))
  return sorted[index]
}

async function runLevel(concurrency, tokens) {
  const latencies = []
  const codes = new Map()
  let ok = 0
  let businessCodeZeroButStatusNot200 = 0
  const firedAt = performance.now()
  const tasks = []
  for (let i = 0; i < concurrency; i++) {
    const token = tokens[i]
    const key = `${PREFIX}c${concurrency}-${String(i).padStart(3, '0')}`
    tasks.push((async () => {
      const started = performance.now()
      try {
        const response = await fetch(`${API}/api/customer/order`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
          body: JSON.stringify({
            idempotentKey: key,
            remark: '',
            items: [{ dishId: created.dishId, skuId: created.skuId, quantity: 1 }]
          }),
          signal: AbortSignal.timeout(30000)
        })
        const elapsed = performance.now() - started
        let body = null
        try { body = await response.json() } catch { /* 非 JSON */ }
        latencies.push(elapsed)
        const code = body?.code ?? 'non-json'
        const label = `${response.status}/${code}`
        codes.set(label, (codes.get(label) || 0) + 1)
        if (response.status === 200 && code === 0) {
          ok++
        } else if (code === 0 && response.status !== 200) {
          businessCodeZeroButStatusNot200++
        } else {
          return { key, ok: false, status: response.status, code, message: body?.message || '' }
        }
        return { key, ok: true }
      } catch (error) {
        latencies.push(performance.now() - started)
        codes.set(`EXC/${String(error.name || 'Error')}`, (codes.get(`EXC/${String(error.name || 'Error')}`) || 0) + 1)
        return { key, ok: false, status: -1, code: -1, message: String(error.message || error) }
      }
    })())
  }
  const results = await Promise.all(tasks)
  const durationMs = performance.now() - firedAt
  latencies.sort((a, b) => a - b)
  const rate = (ok / concurrency) * 100
  const qps = durationMs > 0 ? (concurrency / durationMs) * 1000 : 0
  console.log('')
  console.log(`=== 并发 ${concurrency} ===`)
  console.log(`请求总数=${concurrency} 成功=${ok} 成功率=${rate.toFixed(2)}% 总耗时=${durationMs.toFixed(0)}ms QPS=${qps.toFixed(1)}`)
  console.log(`延迟: min=${latencies[0].toFixed(1)} p50=${percentile(latencies, 50).toFixed(1)} ` +
    `p95=${percentile(latencies, 95).toFixed(1)} p99=${percentile(latencies, 99).toFixed(1)} max=${latencies[latencies.length - 1].toFixed(1)} ms`)
  console.log(`响应分布: ${Array.from(codes.entries()).map(([k, v]) => `${k}×${v}`).join(' ')}`)
  const failed = results.filter((r) => !r.ok)
  if (failed.length > 0) {
    console.log(`失败样本(前5): ${JSON.stringify(failed.slice(0, 5))}`)
  }
  check(`并发 ${concurrency} 成功率 ≥ 99.5%`, `${ok}/${concurrency} = ${rate.toFixed(2)}%`, rate >= 99.5)
  const serverErrors = (codes.get('500/5000') || 0) + (codes.get('500/non-json') || 0)
  check(`并发 ${concurrency} 无 5000 服务异常`, `5000×${serverErrors}`, serverErrors === 0)
  check(`并发 ${concurrency} 全部有响应（无网络异常）`, `异常×${Array.from(codes.keys()).filter((k) => k.startsWith('EXC/')).length}`,
    !Array.from(codes.keys()).some((k) => k.startsWith('EXC/')))
  return { concurrency, ok, total: concurrency, durationMs, qps, failed }
}

async function main() {
  const username = process.env.MANAGER_USERNAME || 'manager01'
  const password = process.env.MANAGER_PASSWORD
  if (!password) throw new Error('缺少 MANAGER_PASSWORD 环境变量')
  console.log(`=== I-21 短时高并发下单压测（库存充足） ===`)
  console.log(`时间=${new Date().toISOString()} API=${API} storeId=${STORE_ID} 档位=${LEVELS.join('/')} 初始库存=${INITIAL_STOCK}`)
  console.log(`口径：localhost 单机；每请求独立桌台+独立幂等键；同规格热点库存；非长时间压测`)
  const managerToken = await login(username, password)
  let summary = []
  try {
    const tokens = await prepare(managerToken)
    for (const level of LEVELS) {
      summary.push(await runLevel(level, tokens))
    }

    // 一致性核对：DB 订单数、库存、Redis 预扣键、订单号唯一
    const totalSuccess = summary.reduce((sum, item) => sum + item.ok, 0)
    const totalRequests = summary.reduce((sum, item) => sum + item.total, 0)
    const successRate = (totalSuccess / totalRequests) * 100
    console.log('')
    console.log('=== 汇总与一致性 ===')
    console.log(`总请求=${totalRequests} 总成功=${totalSuccess} 总成功率=${successRate.toFixed(2)}%`)
    const dbOrders = Number(mysql(`SELECT COUNT(*) FROM biz_order WHERE store_id=${STORE_ID} AND idempotent_key LIKE '${PREFIX}%';`))
    const distinctNos = Number(mysql(`SELECT COUNT(DISTINCT order_no) FROM biz_order WHERE store_id=${STORE_ID} AND idempotent_key LIKE '${PREFIX}%';`))
    const dbStock = Number(mysql(`SELECT stock FROM dish_sku WHERE id=${created.skuId};`))
    const redisStock = redisGet(`catering:stock:${STORE_ID}:${created.skuId}`)
    check('DB 订单数 = 成功数', `db=${dbOrders} success=${totalSuccess}`, dbOrders === totalSuccess)
    check('订单号无重复', `distinct=${distinctNos} rows=${dbOrders}`, distinctNos === dbOrders)
    check('DB 库存 = 初始库存 − 成功数', `db=${dbStock} expected=${INITIAL_STOCK - totalSuccess}`,
      dbStock === INITIAL_STOCK - totalSuccess)
    check('Redis 预扣键 = DB 库存', `redis=${redisStock} db=${dbStock}`, String(redisStock) === String(dbStock))
    check('汇总成功率 ≥ 99.5%', `${totalSuccess}/${totalRequests} = ${successRate.toFixed(2)}%`, successRate >= 99.5)
  } finally {
    cleanup()
  }
  console.log('')
  console.log(`合计 ${checks.length} 项，通过 ${checks.filter((c) => c.ok).length}，失败 ${failures.length}`)
  if (failures.length > 0) {
    console.log(`FAILED: ${failures.join(' | ')}`)
    process.exitCode = 1
  }
}

function cleanup() {
  try {
    const orderIds = mysql(`SELECT id FROM biz_order WHERE store_id=${STORE_ID} AND idempotent_key LIKE '${PREFIX}%';`)
      .split(/\r?\n/).filter(Boolean).join(',')
    if (orderIds) {
      mysql(`DELETE FROM operation_log WHERE object_type='biz_order' AND object_id IN (${orderIds});`)
      mysql(`DELETE FROM order_item WHERE order_id IN (${orderIds});`)
    }
    mysql(`DELETE FROM operation_log WHERE object_type='biz_order' AND object_id IN (SELECT id FROM biz_order WHERE store_id=${STORE_ID} AND idempotent_key LIKE '${PREFIX}%');`)
    mysql(`DELETE FROM biz_order WHERE store_id=${STORE_ID} AND idempotent_key LIKE '${PREFIX}%';`)
    if (created.tableIds.length > 0) {
      mysql(`DELETE FROM dining_table WHERE id IN (${created.tableIds.join(',')});`)
    }
    if (created.dishId > 0) {
      mysql(`DELETE FROM operation_log WHERE object_type IN ('dish','dish_sku') AND (object_id=${created.dishId} OR object_id IN (SELECT id FROM dish_sku WHERE dish_id=${created.dishId}));`)
      mysql(`DELETE FROM dish_sku WHERE dish_id=${created.dishId};`)
      mysql(`DELETE FROM dish WHERE id=${created.dishId};`)
    }
    const keys = [`catering:stock:${STORE_ID}:${created.skuId}`]
    try {
      const storeCode = mysql(`SELECT store_code FROM store WHERE id=${STORE_ID};`)
      const today = new Date()
      const pad = (n) => String(n).padStart(2, '0')
      const datePart = `${today.getFullYear()}${pad(today.getMonth() + 1)}${pad(today.getDate())}`
      keys.push(`catering:order:no:${storeCode}:${datePart}`)
    } catch { /* ignore */ }
    redisDel(keys)
    console.log('清理完成：已删除本次压测的订单/明细/日志/桌台/菜品/规格及 Redis 键')
  } catch (error) {
    console.log(`清理告警: ${String(error.message || error).slice(0, 300)}`)
  }
}

main().catch((error) => {
  console.error(`FATAL ${error.stack || error.message}`)
  cleanup()
  process.exit(1)
})
