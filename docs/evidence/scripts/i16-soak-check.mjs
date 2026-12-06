#!/usr/bin/env node
/**
 * I-16 · 10.2 第四项：连续运行采样（默认 8 小时，每 10 分钟一次）
 *
 * 采集：
 *   - JVM 堆与 GC：`jcmd <pid> GC.heap_info`、`jstat -gcutil <pid>`
 *   - 接口延迟：`GET /api/health` ×3（取 P50）与 `GET /api/admin/report/summary`（店长令牌）
 *   - 错误数：本样本内非 200 / code≠0 的次数
 *   - WebSocket：连接 + AUTH（成功耗时），采样后立即关闭，避免占用会话
 *
 * 输出：追加写入 `docs/evidence/i16-soak-<yyyyMMdd>.txt`，每样本一行块，随时可查看。
 * 说明：**交付时通常未满 8 小时**，如实标注，不作"8 小时通过"结论；进程被中断时以已写样本为准。
 *
 * 用法：
 *   $env:JAVA_PID='12345'; $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='***'
 *   node docs/evidence/scripts/i16-soak-check.mjs            # 8 小时
 *   $env:DURATION_MS='3600000'; node ...                     # 仅 1 小时（抽样）
 */

import { execFileSync } from 'node:child_process'
import { appendFileSync, existsSync } from 'node:fs'

const API = process.env.API_BASE || 'http://localhost:8080'
const PID = process.env.JAVA_PID || ''
const INTERVAL_MS = Number(process.env.INTERVAL_MS || 10 * 60 * 1000)
const DURATION_MS = Number(process.env.DURATION_MS || 8 * 60 * 60 * 1000)
const JCMD = process.env.JCMD_PATH || 'C:/Program Files/Eclipse Adoptium/jdk-21.0.13.10002-hotspot/bin/jcmd.exe'
const JSTAT = process.env.JSTAT_PATH || 'C:/Program Files/Eclipse Adoptium/jdk-21.0.13.10002-hotspot/bin/jstat.exe'
const today = new Date().toISOString().slice(0, 10).replace(/-/g, '')
const OUT = process.env.SOAK_OUT || `C:/Users/abstract/Desktop/demo1/docs/evidence/i16-soak-${today}.txt`

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const now = () => { const d = new Date(); const p = (n) => String(n).padStart(2, '0'); return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}` }

function run(file, args) {
  try {
    return execFileSync(file, args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], timeout: 15000 }).trim()
  } catch (error) {
    return `ERR ${String(error.stderr || error.message).slice(0, 200)}`
  }
}

async function httpSample(path, token) {
  const headers = token ? { Authorization: `Bearer ${token}` } : {}
  const started = Date.now()
  try {
    const r = await fetch(API + path, { headers, signal: AbortSignal.timeout(10000) })
    const ms = Date.now() - started
    let code = null
    try { code = (await r.json()).code } catch { /* not json */ }
    return { status: r.status, code, ms }
  } catch (error) {
    return { status: 0, code: null, ms: Date.now() - started, error: String(error.message).slice(0, 120) }
  }
}

async function login() {
  if (!process.env.MANAGER_USERNAME || !process.env.MANAGER_PASSWORD) return ''
  try {
    const r = await fetch(API + '/api/auth/login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: process.env.MANAGER_USERNAME, password: process.env.MANAGER_PASSWORD }),
      signal: AbortSignal.timeout(10000)
    })
    const json = await r.json()
    return json?.code === 0 ? json.data.token : ''
  } catch {
    return ''
  }
}

async function wsSample(token) {
  if (!token) return { ok: false, ms: -1, reason: 'no-token' }
  const started = Date.now()
  return await new Promise((resolve) => {
    let done = false
    const finish = (ok, reason) => {
      if (done) return
      done = true
      try { ws.close() } catch { /* ignore */ }
      resolve({ ok, ms: Date.now() - started, reason })
    }
    let ws
    try {
      ws = new WebSocket(`${API.replace(/^http/, 'ws')}/ws/push`)
    } catch (error) {
      resolve({ ok: false, ms: Date.now() - started, reason: String(error.message) })
      return
    }
    const timer = setTimeout(() => finish(false, 'timeout'), 6000)
    ws.addEventListener('open', () => {
      ws.send(JSON.stringify({ type: 'AUTH', storeId: Number(process.env.STORE_ID || 1), bizId: '0', timestamp: Date.now(), token }))
    })
    ws.addEventListener('message', (event) => {
      try {
        const msg = JSON.parse(event.data)
        if (msg.type === 'AUTH') {
          clearTimeout(timer)
          finish(msg.accepted === true, msg.accepted === true ? 'ok' : 'rejected')
        }
      } catch { /* ignore */ }
    })
    ws.addEventListener('error', () => {
      clearTimeout(timer)
      finish(false, 'error')
    })
  })
}

async function sample(index, token) {
  const lines = []
  lines.push(`===== 样本 ${index} @ ${now()} =====`)

  if (PID) {
    if (existsSync(JCMD)) {
      lines.push('[jcmd GC.heap_info]')
      lines.push(run(JCMD, [PID, 'GC.heap_info']).split(/\r?\n/).filter((x) => x.trim()).slice(0, 5).join('\n'))
    } else {
      lines.push(`[jcmd] 未找到 ${JCMD}`)
    }
    if (existsSync(JSTAT)) {
      lines.push('[jstat -gcutil] ' + run(JSTAT, ['-gcutil', PID]).split('\n').filter(Boolean).slice(-1)[0])
    } else {
      lines.push(`[jstat] 未找到 ${JSTAT}`)
    }
  } else {
    lines.push('[jvm] 未提供 JAVA_PID，跳过堆/GC 采样')
  }

  const health = []
  for (let i = 0; i < 3; i++) health.push(await httpSample('/api/health'))
  const healthMs = health.map((h) => h.ms).sort((a, b) => a - b)
  lines.push(`[health] status=${health.map((h) => h.status).join('/')} ms=${healthMs.join('/')} P50=${healthMs[1]}ms`)

  let report = { status: 0, code: null, ms: 0 }
  if (token) {
    report = await httpSample('/api/admin/report/summary', token)
    lines.push(`[report] status=${report.status} code=${report.code} ms=${report.ms}ms`)
  } else {
    lines.push('[report] 未提供店长令牌，跳过')
  }

  const ws = await wsSample(token)
  lines.push(`[ws] ok=${ws.ok} ms=${ws.ms}ms reason=${ws.reason}`)

  const errors = health.filter((h) => h.status !== 200).length
    + (token ? (report.status !== 200 || report.code !== 0 ? 1 : 0) : 0)
    + (ws.ok ? 0 : 1)
  lines.push(`[errors] ${errors}`)
  lines.push('')

  const text = lines.join('\n')
  appendFileSync(OUT, text + '\n', 'utf8')
  console.log(text)
  return errors
}

async function main() {
  const token = await login()
  const startedAt = Date.now()
  const plannedSamples = Math.max(1, Math.ceil(DURATION_MS / INTERVAL_MS))
  appendFileSync(OUT, [
    `# I-16 连续运行采样`,
    `# 开始: ${now()}`,
    `# 计划: 每 ${INTERVAL_MS / 60000} 分钟一次，共 ${plannedSamples} 次（${(DURATION_MS / 3600000).toFixed(1)} 小时）`,
    `# PID: ${PID || '(未提供)'}   API: ${API}`,
    `# 说明: 交付时未满 8 小时则不作"8 小时通过"结论；以已写样本为准`,
    ''
  ].join('\n'), 'utf8')

  let index = 0
  while (Date.now() - startedAt < DURATION_MS) {
    index += 1
    try {
      await sample(index, token)
    } catch (error) {
      appendFileSync(OUT, `样本 ${index} 异常: ${String(error.message)}\n`, 'utf8')
      console.error(`样本 ${index} 异常`, error.message)
    }
    const elapsed = Date.now() - startedAt
    if (elapsed >= DURATION_MS) break
    await sleep(Math.min(INTERVAL_MS, DURATION_MS - elapsed))
  }
  appendFileSync(OUT, `# 结束: ${now()}，已采样 ${index} 次\n`, 'utf8')
  console.log(`采样结束：${index} 次`)
}

main().catch((error) => {
  console.error('采样脚本异常', error)
  process.exit(1)
})