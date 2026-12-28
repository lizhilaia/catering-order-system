#!/usr/bin/env node
/**
 * I-23 销量预测 dev 实测（Node 24 全局 WebSocket + Edge headless CDP，零新增依赖）。
 *
 * 阶段：
 *   1. HTTP：GET /api/admin/report/forecast 的口径与边界 ——
 *      401（无令牌）/ 403（收银员）/ 店长本店 200 / 店长他店 403「无权访问其他门店的数据」/
 *      总部 ALL 与单店 / 总部不存在门店 404 / days=0、15、abc → 4001，days=1、3、7、14 → 200；
 *      history 14 天日期连续、forecast 从明天起连续且长度=days、响应无 NaN/Infinity/-0.00；
 *      正常态（当前 dev 有近 14 天订单）accuracy 非空且 sampleDays=3、预测值非负；
 *      临时空态门店（SQL 插入，结束删除）→ 200 + insufficient=true + forecast 全 0 + accuracy=null。
 *   2. 浏览器（1366×768）：销量预测卡片有数据态（历史实线 14 点 + 预测虚线 8 点 + 起点标记 +
 *      图例在绘图区外 + 算法/样本/回测误差/仅供参考文案）、指标切换「净营业额 ↔ 订单量」、
 *      1366 下无横向滚动、SVG 内全部 text 两两矩形不相交、图例与绘图区不相交；
 *      总部切到临时空态门店 → 空态「历史样本不足，暂不预测」且不渲染 SVG；切回全部门店恢复。
 *      截图存 docs/evidence/shots-i23/。
 *
 * 用法（demo1 根目录，8080/5173/Redis/MySQL 已启动）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='<口令>'
 *   $env:ADMIN_USERNAME='admin'; $env:ADMIN_PASSWORD='<口令>'
 *   $env:CASHIER_USERNAME='cashier01'; $env:CASHIER_PASSWORD='<口令>'
 *   node docs/evidence/scripts/i23-forecast-check.mjs
 * 可选：ONLY=http|browser 只跑一段；MYSQL_BIN / EDGE_BIN / API_BASE / ADMIN_URL / CDP_PORT。
 * 自清理：临时门店（store_code 前缀 I23TMP）在脚本结束时删除（含异常路径）。
 */

import { execFileSync, spawn } from 'node:child_process'
import { mkdtemp, rm, writeFile, mkdir } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(SCRIPT_DIR, '../../..')
const OUT_DIR = path.join(ROOT, 'docs/evidence')
const SHOT_DIR = path.join(OUT_DIR, 'shots-i23')

const API = process.env.API_BASE || 'http://localhost:8080/api'
const ADMIN_URL = process.env.ADMIN_URL || 'http://localhost:5173'
const EDGE = process.env.EDGE_BIN || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const MYSQL = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const CDP_PORT = Number(process.env.CDP_PORT || 9571)
const ONLY = (process.env.ONLY || '').toLowerCase()
const TODAY = localDate(new Date())

const httpLines = []
const browserLines = []
const runLines = []
const checks = []
const failures = []
let activeLog = null

function log(lines, text) {
  const target = lines || activeLog || runLines
  target.push(text)
  console.log(text)
}

function check(name, detail, ok) {
  checks.push({ name, ok })
  if (!ok) {
    failures.push(name)
  }
  log(null, `${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

function env(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}`)
  }
  return value
}

function localDate(date) {
  const pad = (value) => String(value).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

function addDays(ymd, delta) {
  const [y, m, d] = ymd.split('-').map(Number)
  const dt = new Date(y, m - 1, d)
  dt.setDate(dt.getDate() + delta)
  return localDate(dt)
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

async function api(pathname, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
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
    json = null
  }
  return { status: response.status, json, text }
}

async function login(username, password) {
  const result = await api('/auth/login', { method: 'POST', body: { username, password } })
  if (result.json?.code !== 0) {
    throw new Error(`登录失败 ${username}: ${result.status} ${result.text.slice(0, 120)}`)
  }
  return result.json.data.token
}

function mysql(sql) {
  try {
    return execFileSync(MYSQL, ['-uroot', '-proot', '-N', '--default-character-set=utf8mb4', DB_NAME, '-e', sql], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe']
    }).trim()
  } catch (error) {
    throw new Error(`mysql 失败: ${String(error.stderr || error.message).slice(0, 300)}`)
  }
}

function cleanupTmpStore(tmpStoreId) {
  if (!tmpStoreId) {
    return ''
  }
  mysql(`DELETE FROM store WHERE id=${Number(tmpStoreId)} AND store_code LIKE 'I23TMP%'`)
  return mysql(`SELECT COUNT(*) FROM store WHERE id=${Number(tmpStoreId)}`)
}

// ---------------------------------------------------------------- 阶段一：HTTP

async function phaseHttp(ctx) {
  activeLog = httpLines
  const { managerToken, cashierToken, hqToken } = ctx

  const stores = (await api('/admin/stores?pageNum=1&pageSize=200', { token: hqToken })).json.data.list
  const s1 = stores.find((item) => item.storeCode === 'S001')
  const s2 = stores.find((item) => item.storeCode === 'S002')
  if (!s1 || !s2) {
    throw new Error('缺少 S001/S002 演示门店，请先执行 sql/reset_dev.sql')
  }
  const dbDate = mysql('SELECT CURDATE()')
  log(httpLines, `[环境] S001.id=${s1.id} S002.id=${s2.id}；服务端今日=${TODAY}；DB CURDATE()=${dbDate}`)
  check('服务端今日与 DB CURDATE() 一致', `server=${TODAY} db=${dbDate}`, TODAY === dbDate)

  // 1) 权限：401 / 403
  const anonymous = await api('/admin/report/forecast')
  check('无令牌 → 401', `status=${anonymous.status} code=${anonymous.json?.code}`,
    anonymous.status === 401 && anonymous.json?.code === 401)
  const cashier = await api('/admin/report/forecast', { token: cashierToken })
  check('收银员无 report:view → 403', `status=${cashier.status} code=${cashier.json?.code}`,
    cashier.status === 403 && cashier.json?.code === 403)

  // 2) 店长：本店 200、他店 403（文案与其它门店隔离接口一致）
  const own = await api('/admin/report/forecast', { token: managerToken })
  const ownData = own.json?.data
  check('店长不传 storeId → 200 且为本店 STORE 模式',
    `status=${own.status} mode=${ownData?.scope?.mode} store=${ownData?.scope?.storeId}`,
    own.status === 200 && own.json?.code === 0 && ownData.scope.mode === 'STORE'
      && Number(ownData.scope.storeId) === Number(s1.id))
  const cross = await api(`/admin/report/forecast?storeId=${s2.id}`, { token: managerToken })
  check('店长传他店 → 403「无权访问其他门店的数据」',
    `status=${cross.status} message=${cross.json?.message}`,
    cross.status === 403 && cross.json?.code === 403 && cross.json?.message === '无权访问其他门店的数据')

  // 3) 总部：ALL / 单店 / 不存在门店 404
  const all = await api('/admin/report/forecast', { token: hqToken })
  check('总部不传 storeId → 200 跨店汇总 ALL',
    `mode=${all.json?.data?.scope?.mode} storeId=${all.json?.data?.scope?.storeId}`,
    all.status === 200 && all.json?.data?.scope?.mode === 'ALL' && all.json?.data?.scope?.storeId === null)
  const drill = await api(`/admin/report/forecast?storeId=${s1.id}`, { token: hqToken })
  check('总部传 storeId → 200 单店下钻 STORE',
    `mode=${drill.json?.data?.scope?.mode} store=${drill.json?.data?.scope?.storeId}`,
    drill.status === 200 && drill.json?.data?.scope?.mode === 'STORE'
      && Number(drill.json?.data?.scope?.storeId) === Number(s1.id))
  const missing = await api('/admin/report/forecast?storeId=987654321', { token: hqToken })
  check('总部传不存在门店 → 404', `status=${missing.status} code=${missing.json?.code}`,
    missing.status === 404 && missing.json?.code === 404)

  // 4) days 参数边界：0 / 15 / abc → 4001；1 / 3 / 14 → 200 且长度一致
  for (const bad of ['0', '15', 'abc', '-1']) {
    const resp = await api(`/admin/report/forecast?days=${bad}`, { token: managerToken })
    check(`days=${bad} → 4001`, `status=${resp.status} code=${resp.json?.code}`,
      resp.status === 400 && resp.json?.code === 4001)
  }
  for (const days of [1, 3, 14]) {
    const resp = await api(`/admin/report/forecast?days=${days}`, { token: managerToken })
    const fc = resp.json?.data?.forecast ?? []
    check(`days=${days} → 200 且 forecast 长度=${days}`,
      `horizonDays=${resp.json?.data?.horizonDays} len=${fc.length}`,
      resp.status === 200 && resp.json?.data?.horizonDays === days && fc.length === days
        && fc[0]?.date === addDays(TODAY, 1) && fc[fc.length - 1]?.date === addDays(TODAY, days))
  }

  // 5) 默认 days=7 的结构与口径
  const data = ownData
  const clean = !/NaN|Infinity|-0\.00/.test(own.text)
  check('响应文本无 NaN / Infinity / -0.00', `len=${own.text.length}`, clean)
  const history = data.history ?? []
  const histOk = history.length === 14
    && history.every((day, index) => day.date === addDays(TODAY, index - 13))
  check('historyDays=14 且 history 14 天日期连续（今日-13 .. 今日）',
    `len=${history.length} first=${history[0]?.date} last=${history[13]?.date}`, histOk)
  const forecast = data.forecast ?? []
  const fcOk = data.horizonDays === 7 && forecast.length === 7
    && forecast.every((day, index) => day.date === addDays(TODAY, index + 1))
  check('horizonDays=7 且 forecast 从明天起连续 7 天',
    `len=${forecast.length} first=${forecast[0]?.date} last=${forecast[6]?.date}`, fcOk)
  const params = data.model?.params ?? {}
  check('模型名含「最小二乘线性回归」且参数齐全',
    `name=${data.model?.name} historyDays=${params.historyDays} backtestFitDays=${params.backtestFitDays} backtestHoldoutDays=${params.backtestHoldoutDays}`,
    String(data.model?.name).includes('最小二乘') && params.historyDays === 14
      && params.backtestFitDays === 11 && params.backtestHoldoutDays === 3 && params.minValidDays === 3)
  const validDays = history.filter((day) => Number(day.orderCount) > 0).length
  log(httpLines, `[信息] 近 14 天有效历史天数=${validDays}；insufficient=${data.insufficient}`)
  if (data.insufficient) {
    check('当前 dev 窗口不足（insufficient=true）→ accuracy=null、forecast 全 0',
      `accuracy=${JSON.stringify(data.accuracy)}`,
      data.accuracy === null
        && forecast.every((day) => day.orderCount === 0 && Number(day.netRevenue) === 0))
  } else {
    const accuracy = data.accuracy
    check('样本充足：insufficient=false 且 accuracy 非空、sampleDays=3',
      `insufficient=${data.insufficient} accuracy=${JSON.stringify(accuracy)}`,
      data.insufficient === false && accuracy !== null && accuracy.sampleDays === 3)
    check('MAPE 为 null 或非负数值、MAE 为非负数值',
      `mapeNet=${accuracy.mapeNetRevenue} maeNet=${accuracy.maeNetRevenue} mapeOrders=${accuracy.mapeOrderCount} maeOrders=${accuracy.maeOrderCount}`,
      (accuracy.mapeNetRevenue === null || Number(accuracy.mapeNetRevenue) >= 0)
        && (accuracy.mapeOrderCount === null || Number(accuracy.mapeOrderCount) >= 0)
        && Number(accuracy.maeNetRevenue) >= 0 && Number(accuracy.maeOrderCount) >= 0)
    check('预测值非负（订单量 ≥ 0、净营业额 ≥ 0）',
      `sample=${JSON.stringify(forecast[0])}`,
      forecast.every((day) => day.orderCount >= 0 && Number(day.netRevenue) >= 0))
  }

  // 6) 临时空态门店：无近期订单 → 200 + insufficient=true
  const tmpCode = `I23TMP${Date.now() % 100000}`
  mysql(`INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, deleted) `
    + `VALUES ('${tmpCode}', 'I23 预测空态门店', '示例市示例区', '0551-00000000', 1, 0, 0)`)
  const tmpId = Number(mysql(`SELECT id FROM store WHERE store_code='${tmpCode}'`))
  mysql(`UPDATE store SET store_id=${tmpId} WHERE id=${tmpId}`)
  ctx.tmpStoreId = tmpId
  ctx.tmpStoreName = 'I23 预测空态门店'
  log(httpLines, `[临时门店] id=${tmpId} code=${tmpCode}（无任何订单，用于空态实测；结束删除）`)
  const empty = await api(`/admin/report/forecast?storeId=${tmpId}`, { token: hqToken })
  const ed = empty.json?.data
  check('临时无订单门店 → 200、insufficient=true、accuracy=null、forecast 全 0（日期仍返回）',
    `status=${empty.status} insufficient=${ed?.insufficient} accuracy=${JSON.stringify(ed?.accuracy)} fc0=${JSON.stringify(ed?.forecast?.[0])}`,
    empty.status === 200 && ed?.insufficient === true && ed.accuracy === null
      && ed.forecast.length === 7
      && ed.forecast.every((day) => day.orderCount === 0 && Number(day.netRevenue) === 0)
      && ed.history.length === 14
      && ed.history.every((day) => day.orderCount === 0 && Number(day.netRevenue) === 0)
      && ed.model?.name?.includes('最小二乘'))

  ctx.expected = {
    insufficient: data.insufficient,
    validDays,
    historyFirst: history[0]?.date,
    forecastFirst: forecast[0]?.date
  }
  log(httpLines, `[完成] HTTP 阶段 ${checks.length} 项，失败 ${failures.length}`)
}

// ---------------------------------------------------------------- 阶段二：浏览器（待续）
// ---------------------------------------------------------------- 阶段二：浏览器（1366×768）

async function pickStore(cdp, textFragment) {
  const opened = await evaluate(cdp, `(() => {
    const root = document.querySelector('[data-testid="report-store-switch"]')
    if (!root) return false
    const trigger = root.querySelector('.el-select__wrapper') || root.querySelector('.el-input__wrapper') || root
    trigger.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))
    trigger.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }))
    trigger.click()
    return true
  })()`)
  if (!opened) {
    return false
  }
  try {
    await waitFor(cdp, `document.querySelectorAll('.el-select-dropdown__item').length > 0`, 8000)
  } catch {
    return false
  }
  await sleep(300)
  return evaluate(cdp, `(() => {
    const items = [...document.querySelectorAll('.el-select-dropdown__item')]
    const target = items.find((li) => li.textContent.trim().includes(${JSON.stringify(textFragment)}))
    if (!target) return false
    target.click()
    return true
  })()`)
}

async function phaseBrowser(ctx) {
  activeLog = browserLines
  const phaseStart = checks.length
  await mkdir(SHOT_DIR, { recursive: true })
  const profile = await mkdtemp(path.join(os.tmpdir(), 'i23-cdp-'))
  const edge = spawn(EDGE, ['--headless=new', `--remote-debugging-port=${CDP_PORT}`, `--user-data-dir=${profile}`,
    '--no-first-run', '--disable-gpu', '--hide-scrollbars', 'about:blank'], { stdio: 'ignore' })

  try {
    const target = await openTarget()
    const cdp = await connect(target.webSocketDebuggerUrl)
    await cdp.send('Page.enable')
    await cdp.send('Runtime.enable')
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: 1366, height: 768, deviceScaleFactor: 1, mobile: false })

    // 1) 店长视角（本店）：有数据态或空态
    await navigate(cdp, `${ADMIN_URL}/login`)
    await evaluate(cdp, `localStorage.setItem('catering.admin.token', ${JSON.stringify(ctx.managerToken)})`)
    await navigate(cdp, `${ADMIN_URL}/admin/reports`)
    await waitFor(cdp, `!!document.querySelector('[data-testid="forecast-card"]')`, 20000)
    await waitFor(cdp, `!!document.querySelector('[data-testid="forecast-svg"]') || !!document.querySelector('[data-testid="forecast-empty"]')`, 20000)
    await sleep(600)

    const hint = await evaluate(cdp, `document.querySelector('[data-testid="forecast-window-hint"]')?.textContent?.trim()`)
    check('卡片副标题写明窗口「近 14 天 + 未来 7 天，独立于页面日期筛选」',
      `hint=${hint}`,
      Boolean(hint) && hint.includes('近 14 天 + 未来 7 天') && hint.includes('独立于页面日期筛选'))

    const meta = await evaluate(cdp, `({
      algo: document.querySelector('[data-testid="forecast-algo"]')?.textContent?.trim(),
      samples: document.querySelector('[data-testid="forecast-samples"]')?.textContent?.trim(),
      accuracy: document.querySelector('[data-testid="forecast-accuracy"]')?.textContent?.trim(),
      disclaimer: document.querySelector('[data-testid="forecast-disclaimer"]')?.textContent?.trim(),
      hasSvg: !!document.querySelector('[data-testid="forecast-svg"]'),
      hasEmpty: !!document.querySelector('[data-testid="forecast-empty"]'),
      emptyText: document.querySelector('[data-testid="forecast-empty"]')?.textContent?.trim()
    })`)
    check('卡片写明算法名称与一句话说明', `algo=${meta.algo}`,
      Boolean(meta.algo) && meta.algo.includes('最小二乘线性回归'))
    check('卡片写明有效历史样本天数与回测留出天数', `samples=${meta.samples}`,
      Boolean(meta.samples) && meta.samples.includes('/ 14 天') && meta.samples.includes('回测留出 3 天'))
    check('卡片写明回测误差（MAPE / MAE 或「样本不足」）', `accuracy=${meta.accuracy}`,
      Boolean(meta.accuracy) && (meta.accuracy.includes('MAPE') || meta.accuracy.includes('样本不足')))
    check('卡片写明「预测仅供参考，非真实经营数据」', `disclaimer=${meta.disclaimer}`,
      meta.disclaimer === '预测仅供参考，非真实经营数据')

    if (meta.hasSvg) {
      check('有数据态渲染 SVG 且无空态', `hasSvg=${meta.hasSvg} hasEmpty=${meta.hasEmpty}`,
        meta.hasSvg && !meta.hasEmpty)
      const layout = await evaluate(cdp, `(() => {
        const svg = document.querySelector('[data-testid="forecast-svg"]')
        const legend = document.querySelector('[data-testid="forecast-legend"]')
        if (!svg || !legend) return { error: 'chart missing' }
        const texts = [...svg.querySelectorAll('text')].map((t) => t.getBoundingClientRect())
        const overlaps = []
        for (let i = 0; i < texts.length; i++) {
          for (let j = i + 1; j < texts.length; j++) {
            const a = texts[i], b = texts[j]
            if (a.width > 0 && b.width > 0 && a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom) {
              overlaps.push([i, j])
            }
          }
        }
        const s = svg.getBoundingClientRect(), l = legend.getBoundingClientRect()
        const legendIntersects = l.left < s.right && s.left < l.right && l.top < s.bottom && s.top < l.bottom
        const count = (selector) => (svg.querySelector(selector)?.getAttribute('points') || '').trim().split(/\\s+/).filter(Boolean).length
        return {
          error: null,
          metric: svg.dataset.metric,
          textCount: texts.length,
          textOverlaps: overlaps.length,
          legendIntersects,
          scrollWidth: document.documentElement.scrollWidth,
          innerWidth: window.innerWidth,
          historyPts: count('[data-testid="forecast-history-line"]'),
          futurePts: count('[data-testid="forecast-future-line"]'),
          startMarker: !!svg.querySelector('[data-testid="forecast-start-marker"]'),
          titleCount: svg.querySelectorAll('title').length
        }
      })()`)
      check('1366×768 宽度下无横向滚动', `scrollWidth=${layout.scrollWidth} innerWidth=${layout.innerWidth}`,
        layout.scrollWidth <= layout.innerWidth)
      check('SVG 内全部 text 两两矩形不相交', `text=${layout.textCount} 重叠=${layout.textOverlaps}`,
        layout.textCount > 0 && layout.textOverlaps === 0)
      check('图例在绘图区外且不相交', `legendIntersects=${layout.legendIntersects}`,
        layout.legendIntersects === false)
      check('历史实线 14 点 + 预测虚线 8 点（今日连接点 + 7 预测）且预测起点有标记',
        `historyPts=${layout.historyPts} futurePts=${layout.futurePts} startMarker=${layout.startMarker}`,
        layout.historyPts === 14 && layout.futurePts === 8 && layout.startMarker === true)
      check('数据点带原生 <title> 提示（不少于 21 个）', `titles=${layout.titleCount}`,
        layout.titleCount >= 21)
      check('默认指标为净营业额', `metric=${layout.metric}`, layout.metric === 'netRevenue')
      await screenshot(cdp, 'i23-01-forecast-net.png')

      // 指标切换：订单量
      await evaluate(cdp, `document.querySelector('[data-testid="forecast-metric-orders"]')?.click()`)
      await waitFor(cdp, `document.querySelector('[data-testid="forecast-svg"]')?.dataset.metric === 'orderCount'`, 10000)
      await sleep(400)
      const ordersInfo = await evaluate(cdp, `({
        metric: document.querySelector('[data-testid="forecast-svg"]')?.dataset.metric,
        accuracy: document.querySelector('[data-testid="forecast-accuracy"]')?.textContent?.trim(),
        yLabels: [...document.querySelectorAll('[data-testid="forecast-svg"] text')].slice(0, 5).map((t) => t.textContent.trim())
      })`)
      check('切换「订单量」后图表刷新（data-metric=orderCount，误差单位切为「单」）',
        `metric=${ordersInfo.metric} accuracy=${ordersInfo.accuracy} y=${ordersInfo.yLabels.join('/')}`,
        ordersInfo.metric === 'orderCount' && Boolean(ordersInfo.accuracy)
          && (ordersInfo.accuracy.includes('单') || ordersInfo.accuracy.includes('—')))
      await screenshot(cdp, 'i23-02-forecast-orders.png')
    } else {
      check('本店窗口样本不足时展示空态「历史样本不足，暂不预测」且不渲染 SVG',
        `empty=${meta.emptyText} hasSvg=${meta.hasSvg}`,
        meta.hasSvg === false && meta.emptyText === '历史样本不足，暂不预测')
      check('空态下仍展示「样本不足」与「仅供参考」',
        `accuracy=${meta.accuracy} disclaimer=${meta.disclaimer}`,
        Boolean(meta.accuracy) && meta.accuracy.includes('样本不足')
          && meta.disclaimer === '预测仅供参考，非真实经营数据')
      await screenshot(cdp, 'i23-01-forecast-empty-manager.png')
    }

    // 2) 总部视角：切到临时空态门店 → 空态「历史样本不足，暂不预测」；再切回「全部门店（汇总）」
    await navigate(cdp, `${ADMIN_URL}/admin`)
    await evaluate(cdp, `localStorage.setItem('catering.admin.token', ${JSON.stringify(ctx.hqToken)})`)
    await navigate(cdp, `${ADMIN_URL}/admin/reports`)
    await waitFor(cdp, `!!document.querySelector('[data-testid="forecast-card"]')`, 20000)
    await waitFor(cdp, `!!document.querySelector('[data-testid="report-store-switch"]')`, 15000)
    await sleep(700)

    const picked = await pickStore(cdp, ctx.tmpStoreName)
    check('总部视角门店下拉可选临时空态门店', `picked=${picked}`, picked === true)
    await waitFor(cdp, `!!document.querySelector('[data-testid="forecast-empty"]')`, 15000)
    await sleep(500)
    const emptyState = await evaluate(cdp, `({
      text: document.querySelector('[data-testid="forecast-empty"]')?.textContent?.trim(),
      hasSvg: !!document.querySelector('[data-testid="forecast-svg"]'),
      accuracy: document.querySelector('[data-testid="forecast-accuracy"]')?.textContent?.trim(),
      disclaimer: document.querySelector('[data-testid="forecast-disclaimer"]')?.textContent?.trim(),
      scope: document.querySelector('[data-testid="report-scope-tag"]')?.textContent?.trim()
    })`)
    check('空态门店：显示「历史样本不足，暂不预测」且不渲染 SVG',
      `scope=${emptyState.scope} empty=${emptyState.text} hasSvg=${emptyState.hasSvg}`,
      emptyState.text === '历史样本不足，暂不预测' && emptyState.hasSvg === false)
    check('空态下回测误差写「样本不足」且保留「仅供参考」',
      `accuracy=${emptyState.accuracy} disclaimer=${emptyState.disclaimer}`,
      Boolean(emptyState.accuracy) && emptyState.accuracy.includes('样本不足')
        && emptyState.disclaimer === '预测仅供参考，非真实经营数据')
    await screenshot(cdp, 'i23-03-forecast-insufficient.png')

    const backPicked = await pickStore(cdp, '全部门店')
    await waitFor(cdp, `document.querySelector('[data-testid="report-scope-tag"]')?.textContent?.includes('全部门店') === true`, 15000)
    await sleep(800)
    const back = await evaluate(cdp, `({
      hasSvg: !!document.querySelector('[data-testid="forecast-svg"]'),
      scope: document.querySelector('[data-testid="report-scope-tag"]')?.textContent?.trim()
    })`)
    check('切回「全部门店（汇总）」后预测卡片随门店刷新',
      `backPicked=${backPicked} scope=${back.scope} hasSvg=${back.hasSvg}`,
      backPicked === true && String(back.scope).includes('全部门店')
        && (back.hasSvg === true || ctx.expected.insufficient === true))
    await screenshot(cdp, 'i23-04-forecast-all-mode.png')

    await cdp.close()
  } finally {
    edge.kill()
    await sleep(300)
    await rm(profile, { recursive: true, force: true }).catch(() => {})
  }
  log(browserLines, `[完成] 浏览器阶段 ${checks.length - phaseStart} 项（HTTP ${phaseStart} + 浏览器 ${checks.length - phaseStart} = 合计 ${checks.length}），失败 ${failures.length}`)
}

async function openTarget() {
  for (let i = 0; i < 60; i++) {
    try {
      const created = await fetch(`http://127.0.0.1:${CDP_PORT}/json/new?about:blank`, { method: 'PUT' })
      if (created.ok) {
        return created.json()
      }
    } catch {
      /* retry */
    }
    await sleep(250)
  }
  throw new Error('Edge CDP 未就绪')
}

async function connect(url) {
  const socket = new WebSocket(url)
  await new Promise((resolve, reject) => {
    socket.addEventListener('open', resolve, { once: true })
    socket.addEventListener('error', reject, { once: true })
  })
  let id = 0
  const pending = new Map()
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data)
    if (message.id && pending.has(message.id)) {
      const { resolve, reject } = pending.get(message.id)
      pending.delete(message.id)
      if (message.error) {
        reject(new Error(message.error.message))
      } else {
        resolve(message.result)
      }
    }
  })
  return {
    send(method, params = {}) {
      const current = ++id
      socket.send(JSON.stringify({ id: current, method, params }))
      return new Promise((resolve, reject) => pending.set(current, { resolve, reject }))
    },
    close() {
      socket.close()
    }
  }
}

async function evaluate(cdp, expression) {
  const result = await cdp.send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true })
  if (result.exceptionDetails) {
    throw new Error(`evaluate 失败: ${result.exceptionDetails.text}`)
  }
  return result.result.value
}

async function navigate(cdp, url) {
  await cdp.send('Page.navigate', { url })
  for (let i = 0; i < 80; i++) {
    const ready = await evaluate(cdp, `document.readyState === 'complete'`).catch(() => false)
    if (ready) {
      return
    }
    await sleep(150)
  }
}

async function waitFor(cdp, expression, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const ok = await evaluate(cdp, `Boolean(${expression})`).catch(() => false)
    if (ok) {
      return
    }
    await sleep(200)
  }
  throw new Error(`等待超时: ${expression}`)
}

async function screenshot(cdp, name) {
  // 把预测卡片滚进视口，让截图完整展示历史实线 + 预测虚线（不影响 DOM 与几何断言）
  await evaluate(cdp, `(() => { const el = document.querySelector('[data-testid="forecast-card"]'); if (el) el.scrollIntoView({ block: 'start' }) })()`).catch(() => {})
  await sleep(300)
  const shot = await cdp.send('Page.captureScreenshot', { format: 'png' })
  await writeFile(path.join(SHOT_DIR, name), Buffer.from(shot.data, 'base64'))
  log(browserLines, `[截图] shots-i23/${name}`)
}

// ---------------------------------------------------------------- 主流程

async function main() {
  await mkdir(OUT_DIR, { recursive: true })
  const managerToken = await login(env('MANAGER_USERNAME'), env('MANAGER_PASSWORD'))
  const cashierToken = await login(env('CASHIER_USERNAME'), env('CASHIER_PASSWORD'))
  const hqToken = await login(env('ADMIN_USERNAME'), env('ADMIN_PASSWORD'))
  const ctx = { managerToken, cashierToken, hqToken, tmpStoreId: null, tmpStoreName: '', expected: null }

  try {
    if (!ONLY || ONLY === 'http') {
      await phaseHttp(ctx)
    }
    if (ONLY === 'browser' && !ctx.tmpStoreId) {
      // 只跑浏览器阶段时，临时空态门店在这里创建（HTTP 阶段会自建）
      const tmpCode = `I23TMP${Date.now() % 100000}`
      mysql(`INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, deleted) `
        + `VALUES ('${tmpCode}', 'I23 预测空态门店', '示例市示例区', '0551-00000000', 1, 0, 0)`)
      ctx.tmpStoreId = Number(mysql(`SELECT id FROM store WHERE store_code='${tmpCode}'`))
      mysql(`UPDATE store SET store_id=${ctx.tmpStoreId} WHERE id=${ctx.tmpStoreId}`)
      ctx.tmpStoreName = 'I23 预测空态门店'
      ctx.expected = { insufficient: false }
    }
    if (!ONLY || ONLY === 'browser') {
      await phaseBrowser(ctx)
    }
  } finally {
    const remain = cleanupTmpStore(ctx.tmpStoreId)
    log(runLines, `[清理] 临时门店 id=${ctx.tmpStoreId} 删除后 store 表剩余行数=${remain || 'n/a'}`)
    check('临时空态门店已清理（store 表剩余 0 行）', `tmpId=${ctx.tmpStoreId} remain=${remain}`, remain === '0')
  }

  log(runLines, '')
  log(runLines, '=============== 汇总 ===============')
  const passed = checks.filter((item) => item.ok).length
  log(runLines, `=============== 汇总：${passed} 通过 / ${failures.length} 失败（断言 ${checks.length} 条）===============`)
  if (failures.length > 0) {
    log(runLines, `失败项：${failures.join('；')}`)
  }
  log(runLines, '')
  log(runLines, '=============== 清理后核对 ===============')
  log(runLines, `临时门店(I23TMP%)剩余=${mysql("SELECT COUNT(*) FROM store WHERE store_code LIKE 'I23TMP%'")}`)
  log(runLines, `演示门店数=${mysql('SELECT COUNT(*) FROM store WHERE deleted=0')}`)
  log(runLines, `近14天有结账订单天数=${mysql(`SELECT COUNT(DISTINCT DATE(settled_at)) FROM biz_order WHERE deleted=0 AND status IN (3,5) AND settled_at >= '${addDays(TODAY, -13)} 00:00:00'`)}`)

  const content = [...httpLines, '', ...browserLines, '', ...runLines, ''].join('\n')
  await writeFile(path.join(OUT_DIR, 'i23-forecast.txt'), content, 'utf8')
  console.log(`\n合计 ${checks.length} 项，通过 ${passed}，失败 ${failures.length}`)
  process.exit(failures.length === 0 ? 0 : 1)
}

main().catch(async (error) => {
  console.error('script failed:', error)
  log(null, `FAIL  脚本异常 — ${error.message}`)
  const content = [...httpLines, '', ...browserLines, '', ...runLines, ''].join('\n')
  await writeFile(path.join(OUT_DIR, 'i23-forecast.txt'), content, 'utf8').catch(() => {})
  process.exit(1)
})