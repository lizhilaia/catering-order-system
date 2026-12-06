#!/usr/bin/env node
/**
 * I-10 种子游标「时钟超前 → 降级」只读验证（Edge headless + CDP，零新增依赖）。
 *
 * 验证目标（必做 3）：
 *   1) 把种子 since 加 10 分钟的偏移（模拟客户端时钟超前）→ 后端 4001；
 *   2) 看板仍正常加载（卡片仍在）、cursor 保持 null、seedUnavailable=true、不误报「已补齐」；
 *   3) 偏差归零后可重新取到游标，降级标记解除。
 *
 * 本脚本**只发 GET**（列表 / 增量），不创建订单、不写 dev 库。
 *
 * 用法（demo1 根目录，后端 8080、管理端 5173 已启动，管理端为 dev 构建）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='<口令>'
 *   node docs/evidence/scripts/i10-seed-fallback-check.mjs
 *
 * 输出：docs/evidence/i10-seed-fallback.txt + docs/evidence/shots-i10/i10-06-seed-fallback.png
 * 退出码：0 全部断言通过；1 有断言失败。
 */

import { spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const opts = parseArgs(process.argv.slice(2))
const API = String(opts.api || process.env.API_BASE_URL || 'http://localhost:8080').replace(/\/$/, '')
const ADMIN_URL = String(opts.admin || process.env.ADMIN_BASE_URL || 'http://localhost:5173').replace(/\/$/, '')
const OUT = path.resolve(String(opts.out || path.join(SCRIPT_DIR, '..', 'i10-seed-fallback.txt')))
const SHOTS_DIR = path.resolve(String(opts['shots-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i10')))
const CDP_PORT = Number(opts['cdp-port'] || 9341)
const SKEW_MS = 10 * 60 * 1000

const checks = []
const failures = []
const lines = []
let socket = null
let seq = 0
const pending = new Map()
let edge = null
const errorResponses = []

function check(name, detail, ok) {
  checks.push({ name, detail, ok })
  if (!ok) failures.push(name)
  const line = `${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`
  console.log(line)
  lines.push(line)
}

main()
  .catch((error) => {
    console.error(`脚本异常：${error.message}`)
    failures.push(`脚本异常：${error.message}`)
    process.exitCode = 1
  })
  .finally(async () => {
    await stopEdge()
    if (!socket) {
      await writeFile(OUT, lines.join('\n') + '\n', 'utf8').catch(() => {})
    } else {
      const summary = [``, `检查项 ${checks.length} 条，失败 ${failures.length} 条`, `结果 ${failures.length ? 'FAIL' : 'PASS'}`]
      for (const line of summary) console.log(line)
      await writeFile(OUT, [...lines, ...summary].join('\n') + '\n', 'utf8').catch(() => {})
    }
    if (failures.length > 0) process.exitCode = 1
  })

async function main() {
  console.log('============ I-10 种子游标降级验证（只读）============')
  console.log(`时间 ${new Date().toLocaleString('zh-CN')}  后端 ${API}  管理端 ${ADMIN_URL}`)
  await mkdir(SHOTS_DIR, { recursive: true })
  const token = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))

  // 先独立确认「超前 10 分钟」的 since 确实被后端 4001 拒绝（不依赖页面）
  const future = Date.now() + SKEW_MS
  const probe = await fetch(`${API}/api/kds/order/incremental?since=${future}`, {
    headers: { Authorization: `Bearer ${token}` }
  })
  const probeBody = await probe.json()
  check('超前 10 分钟的 since 被后端 4001 拒绝',
    `HTTP ${probe.status} code=${probeBody.code} message=${probeBody.message}`,
    probe.status === 400 && probeBody.code === 4001)

  edge = await launchEdge()
  socket = await connectCdp()
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data)
    if (message.id && pending.has(message.id)) {
      const { resolve, reject } = pending.get(message.id)
      pending.delete(message.id)
      if (message.error) reject(new Error(`${message.error.message} (${message.error.code})`))
      else resolve(message.result)
      return
    }
    if (message.method === 'Network.responseReceived') {
      const { url, status } = message.params.response
      if (url.includes('/api/kds/order/incremental')) {
        errorResponses.push({ url, status })
      }
    }
  })

  await cdpSend('Page.enable')
  await cdpSend('Runtime.enable')
  await cdpSend('Network.enable')
  await cdpSend('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false })

  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/login` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  await evaluate(`window.localStorage.setItem('catering.admin.token', ${JSON.stringify(token)})`)
  await cdpSend('Page.navigate', { url: `${ADMIN_URL}/kds` })
  await waitForExpression("document.readyState === 'complete'", 15000)
  await waitForExpression("document.querySelector('[data-testid=\"kds-page\"]') !== null", 20000)
  await waitForExpression("document.querySelectorAll('[data-order-id]').length > 0", 20000)
  await waitForExpression(
    "document.querySelector('[data-testid=\"conn-state\"]')?.innerText.includes('已连接')",
    20000
  )

  const state0 = await evaluate('window.__kdsState()')
  console.log(`初始状态：cursor=${state0.cursor} seedUnavailable=${state0.seedUnavailable}`)
  check('初始游标已取到（正常路径）', `cursor=${state0.cursor}`, typeof state0.cursor === 'number')
  check('初始未降级', `seedUnavailable=${state0.seedUnavailable}`, state0.seedUnavailable === false)

  const cardsBefore = await evaluate("document.querySelectorAll('[data-testid=\"kds-active\"] [data-order-id]').length")
  console.log(`看板当前卡片 ${cardsBefore} 张`)

  // 触发：种子 since 超前 10 分钟
  errorResponses.length = 0
  await evaluate('window.__kdsResetSeed()')
  await evaluate(`window.__kdsSeedSkew(${SKEW_MS})`)
  await evaluate('window.__kdsIncremental()')
  await waitForExpression('window.__kdsState().seedUnavailable === true', 15000)

  const state1 = await evaluate('window.__kdsState()')
  const cardsAfter = await evaluate("document.querySelectorAll('[data-testid=\"kds-active\"] [data-order-id]').length")
  const recoveredBanner = await evaluate("Boolean(document.querySelector('[data-testid=\"recovered\"]'))")
  const pageAlive = await evaluate("Boolean(document.querySelector('[data-testid=\"kds-page\"]'))")
  const incremental400 = errorResponses.filter((item) => item.status === 400)

  console.log(`降级后：cursor=${state1.cursor} seedUnavailable=${state1.seedUnavailable} ` +
    `recoveredCount=${state1.recoveredCount} 卡片=${cardsAfter}`)
  console.log(`增量请求响应：${JSON.stringify(errorResponses)}`)
  check('种子请求确实收到 400', `400 响应 ${incremental400.length} 条`, incremental400.length > 0)
  check('种子失败后看板仍正常加载（页面与卡片都在）', `page=${pageAlive} cards=${cardsBefore}→${cardsAfter}`,
    pageAlive && cardsAfter === cardsBefore)
  check('降级生效：cursor 保持 null', `cursor=${state1.cursor}`, state1.cursor === null)
  check('降级标记置位', `seedUnavailable=${state1.seedUnavailable}`, state1.seedUnavailable === true)
  check('不误报补齐条数', `recoveredCount=${state1.recoveredCount} recovered 横幅=${recoveredBanner}`,
    state1.recoveredCount === null && recoveredBanner === false)
  await screenshot('i10-06-seed-fallback.png')
  lines.push('截图：i10-06-seed-fallback.png（看板在种子 400 之后仍正常显示）')

  // 偏差归零后可重新取到游标
  await evaluate('window.__kdsSeedSkew(0)')
  await evaluate('window.__kdsResetSeed()')
  await evaluate('window.__kdsSeed()')
  await waitForExpression('typeof window.__kdsState().cursor === "number"', 10000)
  const state2 = await evaluate('window.__kdsState()')
  console.log(`恢复后：cursor=${state2.cursor} seedUnavailable=${state2.seedUnavailable}`)
  check('偏差归零后重新取到游标、降级解除', `cursor=${state2.cursor} seedUnavailable=${state2.seedUnavailable}`,
    typeof state2.cursor === 'number' && state2.seedUnavailable === false)
}

function env(name) {
  const value = process.env[name]
  if (!value) throw new Error(`缺少环境变量 ${name}（证据脚本不硬编码演示账号口令）`)
  return value
}

async function login(username, password) {
  const response = await fetch(`${API}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password })
  })
  const body = await response.json()
  if (!response.ok || body.code !== 0) throw new Error(`登录失败：${body.message}`)
  return body.data.token
}

async function launchEdge() {
  const candidates = [
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe'
  ]
  const executable = candidates.find((file) => existsSync(file))
  if (!executable) throw new Error('未找到 msedge.exe')
  const profileDir = path.join(os.tmpdir(), `i10-seed-edge-${Date.now()}`)
  const proc = spawn(executable, [
    '--headless=new',
    `--remote-debugging-port=${CDP_PORT}`,
    `--user-data-dir=${profileDir}`,
    '--no-first-run',
    '--disable-gpu',
    '--window-size=1600,1000',
    'about:blank'
  ], { stdio: 'ignore' })
  await waitForDebugger(CDP_PORT)
  return { proc, profileDir }
}

async function waitForDebugger(port) {
  const deadline = Date.now() + 20000
  while (Date.now() < deadline) {
    try {
      const response = await fetch(`http://127.0.0.1:${port}/json/version`)
      if (response.ok) return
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
  const client = new WebSocket(page.webSocketDebuggerUrl)
  await new Promise((resolve, reject) => {
    client.addEventListener('open', resolve, { once: true })
    client.addEventListener('error', () => reject(new Error('CDP 连接失败')), { once: true })
  })
  return client
}

async function cdpSend(method, params = {}) {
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
  const result = await cdpSend('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true })
  if (result.exceptionDetails) {
    throw new Error(`页面执行异常：${result.exceptionDetails.text} ${result.exceptionDetails.exception?.description || ''}`)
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

async function screenshot(name) {
  const result = await cdpSend('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOTS_DIR, name), Buffer.from(result.data, 'base64'))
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

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function parseArgs(argv) {
  const result = {}
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i]
    if (!arg.startsWith('--')) continue
    const key = arg.slice(2)
    const next = argv[i + 1]
    if (next === undefined || next.startsWith('--')) result[key] = true
    else {
      result[key] = next
      i += 1
    }
  }
  return result
}