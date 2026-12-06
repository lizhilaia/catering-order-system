#!/usr/bin/env node
/**
 * I-12 补充证据：KDS 收到「同状态 ORDER_STATUS」（改单/退菜的内容变更信号）时走静默增量，
 * 不显示「已恢复连接，已补齐 N 单」横幅、不改变 recoveredCount。
 *
 * 只读：只发 GET（KDS list / incremental），并通过 dev-only 钩子 __kdsPush 注入一条同状态消息，
 * 不写 dev 库、不改任何订单状态。
 *
 * 用法（demo1 根目录，8080/5173 已启动且管理端为 dev 构建）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='<口令>'
 *   node docs/evidence/scripts/i12-kds-silent-check.mjs
 */

import { execFileSync, spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const API = process.env.API_BASE_URL || 'http://localhost:8080'
const ADMIN_URL = process.env.ADMIN_BASE_URL || 'http://localhost:5173'
const OUT = path.resolve(path.join(SCRIPT_DIR, '..', 'i12-kds-silent.txt'))
const SHOTS = path.resolve(path.join(SCRIPT_DIR, '..', 'shots-i12'))
const CDP_PORT = Number(process.env.CDP_PORT || 9343)
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'

const checks = []
const lines = []
let socket = null
let seq = 0
const pending = new Map()
let edge = null

function log(line) {
  console.log(line)
  lines.push(line)
}
function check(name, detail, ok) {
  checks.push({ name, ok })
  log(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}
function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

main()
  .catch((error) => {
    log(`FAIL  脚本异常 — ${error.message}`)
    process.exitCode = 1
  })
  .finally(async () => {
    await stopEdge()
    const passed = checks.filter((item) => item.ok).length
    log('')
    log(`=============== 汇总：${passed}/${checks.length} 通过 ===============`)
    if (passed !== checks.length) {
      process.exitCode = 1
    }
    await writeFile(OUT, lines.join('\n') + '\n', 'utf8').catch(() => {})
  })

async function main() {
  log('============ I-12 KDS 同状态消息静默增量（只读） ============')
  log(`时间 ${new Date().toLocaleString('zh-CN')}  后端 ${API}  管理端 ${ADMIN_URL}`)
  await mkdir(SHOTS, { recursive: true })

  const token = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))
  const orderNo = mysql('SELECT order_no FROM catering_order_dev.biz_order '
    + "WHERE table_no LIKE 'I12%' AND deleted = 0 ORDER BY id DESC LIMIT 1").trim()
  if (!orderNo) {
    throw new Error('dev 库没有 I12 订单，无法取真实订单号')
  }
  log(`[准备] 真实订单号 ${orderNo}（只读查询）`)

  await launchEdge()
  socket = await connectCdp()
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(String(event.data))
    if (message.id && pending.has(message.id)) {
      const item = pending.get(message.id)
      pending.delete(message.id)
      message.error ? item.reject(new Error(message.error.message)) : item.resolve(message.result)
    }
  })
  await send('Page.enable')
  await send('Runtime.enable')
  await send('Emulation.setDeviceMetricsOverride', { width: 1024, height: 768, deviceScaleFactor: 1, mobile: false })

  await send('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitFor(`location.pathname.includes('/login')`, 15000)
  await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(token)})`)
  await send('Page.navigate', { url: `${ADMIN_URL}/kds` })
  await waitFor(`!!document.querySelector('[data-testid="kds-page"]')`, 20000)
  await waitFor(`window.__kdsState && window.__kdsState().connection === 'connected'`, 20000)
  await waitFor(`document.querySelectorAll('[data-testid="kds-active"] > *').length > 0`, 20000)

  const before = await evaluate('window.__kdsState()')
  check('注入前连接正常且无补齐横幅', `connection=${before.connection} recoveredCount=${before.recoveredCount}`,
    before.connection === 'connected' && before.recoveredCount === null
      && (await evaluate(`document.querySelector('[data-testid="recovered"]') === null`)))

  await evaluate(`window.__kdsPush({
    type: 'ORDER_STATUS',
    storeId: 1,
    bizId: ${JSON.stringify(orderNo)},
    orderNo: ${JSON.stringify(orderNo)},
    oldStatus: 1,
    newStatus: 1,
    oldStatusLabel: '制作中',
    newStatusLabel: '制作中',
    timestamp: Date.now()
  })`)
  log(`[注入] ORDER_STATUS old=new=1 orderNo=${orderNo}`)
  await sleep(1600)

  const after = await evaluate('window.__kdsState()')
  const banner = await evaluate(`document.querySelector('[data-testid="recovered"]') === null`)
  const overflow = await evaluate(`document.querySelector('[data-testid="recovered-overflow"]') === null`)
  check('同状态推送后不显示「已补齐」横幅', `recovered banner absent=${banner}`, banner === true)
  check('recoveredCount 保持不变（仍为 null）', `recoveredCount=${after.recoveredCount}`, after.recoveredCount === null)
  check('未误触超限提示', `overflow absent=${overflow}`, overflow === true)
  check('连接仍正常、无操作错误', `connection=${after.connection} overflow=${after.overflow}`,
    after.connection === 'connected' && after.overflow === false)

  await screenshot('i12-08-kds-silent.png')
}

function env(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}`)
  }
  return value
}

async function login(username, password) {
  const response = await fetch(`${API}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password })
  })
  const body = await response.json()
  if (!body.data?.token) {
    throw new Error(`登录失败：${JSON.stringify(body)}`)
  }
  return body.data.token
}

function mysql(sql) {
  return String(execFileSync(MYSQL_BIN, ['-uroot', '-proot', '--default-character-set=utf8mb4', '-N', '-e', sql],
    { encoding: 'utf8' }))
}

async function launchEdge() {
  const candidates = [
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe'
  ]
  const executable = candidates.find((file) => existsSync(file))
  if (!executable) {
    throw new Error('未找到 msedge.exe')
  }
  const profileDir = path.join(os.tmpdir(), `i12-kds-${Date.now()}`)
  const proc = spawn(executable, [
    '--headless=new', `--remote-debugging-port=${CDP_PORT}`, `--user-data-dir=${profileDir}`,
    '--no-first-run', '--disable-gpu', '--window-size=1024,768', 'about:blank'
  ], { stdio: 'ignore' })
  const deadline = Date.now() + 20000
  while (Date.now() < deadline) {
    try {
      if ((await fetch(`http://127.0.0.1:${CDP_PORT}/json/version`)).ok) {
        edge = { proc, profileDir }
        return
      }
    } catch {
      // 还没起来
    }
    await sleep(200)
  }
  throw new Error('Edge 调试端口未就绪')
}

async function connectCdp() {
  const targets = await (await fetch(`http://127.0.0.1:${CDP_PORT}/json/list`)).json()
  const page = targets.find((target) => target.type === 'page')
  if (!page) {
    throw new Error('没有可用的页面 target')
  }
  const ws = new WebSocket(page.webSocketDebuggerUrl)
  await new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve, { once: true })
    ws.addEventListener('error', () => reject(new Error('CDP 连接失败')), { once: true })
  })
  return ws
}

async function send(method, params = {}) {
  const id = ++seq
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject })
    socket.send(JSON.stringify({ id, method, params }))
    setTimeout(() => {
      if (pending.has(id)) {
        pending.delete(id)
        reject(new Error(`CDP 超时：${method}`))
      }
    }, 30000)
  })
}

async function evaluate(expression) {
  const result = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true })
  if (result.exceptionDetails) {
    throw new Error(`页面执行异常：${result.exceptionDetails.text}`)
  }
  return result.result.value
}

async function waitFor(expression, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      if (await evaluate(expression)) return true
    } catch {
      // 页面还在加载
    }
    await sleep(120)
  }
  throw new Error(`等待超时：${expression}`)
}

async function screenshot(name) {
  const result = await send('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOTS, name), Buffer.from(result.data, 'base64'))
  log(`[截图] ${name}`)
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