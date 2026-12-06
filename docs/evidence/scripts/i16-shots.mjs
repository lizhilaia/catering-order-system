#!/usr/bin/env node
/**
 * I-16 · 四类异常截图补齐（库存不足 4003 / 桌台不可用 4002 / API 403 / Swagger 页面）
 *
 * 全部为真实数据驱动：
 *   - 4003：后台建一道「库存 1」的菜品，H5 加购 2 份后提交 → 服务端 4003「库存不足」，截订单确认页报错；
 *   - 4002：用 I-15 遗留的待清台桌台 I15A01（status=4）换访客令牌 → 服务端 4002「桌台不可用，请联系服务员」，截扫码入口报错；
 *   - API 403：用一号店店长令牌打开二号店订单的小票页 → `GET /api/pos/order/{id}/receipt` 返回 403「无权操作其他门店的订单」，截小票页报错；
 *   - Swagger：截 /swagger-ui.html 页面。
 *
 * 不修改业务代码；新增数据（测试菜品）留在 dev 库并在交接卡登记；不清理 I-15 现场。
 *
 * 用法（demo1 根目录；后端 8080、管理端 5173、顾客端 5174 已启动）：
 *   $env:MANAGER_USERNAME='manager01'; $env:MANAGER_PASSWORD='***'
 *   node docs/evidence/scripts/i16-shots.mjs
 */

import { spawn } from 'node:child_process'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import { createHmac } from 'node:crypto'
import os from 'node:os'
import path from 'node:path'

const API = process.env.API_BASE || 'http://localhost:8080'
const ADMIN = process.env.ADMIN_URL || 'http://localhost:5173'
const CUSTOMER = process.env.CUSTOMER_URL || 'http://localhost:5174'
const STORE_ID = Number(process.env.STORE_ID || 1)
const QR_SECRET = process.env.QR_SIGN_SECRET || 'i14-dev-only-qr-secret-0123456789abcdef'
const OUT_DIR = String.raw`C:\Users\abstract\Desktop\demo1\docs\evidence\shots-i16`
const PORT = Number(process.env.CDP_PORT || 9477)
const WIDTH = 1024
const HEIGHT = 768

const suffix = String(Date.now()).slice(-6)
const checks = []
const failures = []

function check(name, detail, ok) {
  checks.push({ name, ok })
  if (!ok) failures.push(name)
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} — ${detail}`)
}

function sleep(ms) { return new Promise((resolve) => setTimeout(resolve, ms)) }

async function api(pathname, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(API + pathname, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(20000)
  })
  let json = null
  try { json = await response.json() } catch { /* ignore */ }
  return { status: response.status, json }
}

async function login(username, password) {
  const r = await api('/api/auth/login', { method: 'POST', body: { username, password } })
  if (r.json?.code !== 0) throw new Error(`登录失败: ${JSON.stringify(r.json)}`)
  return r.json.data.token
}

function sign(storeId, tableId) {
  return createHmac('sha256', QR_SECRET).update(`${storeId}|${tableId}`).digest('base64url')
}

function qrContent(tableId) {
  return `pages/menu?storeId=${STORE_ID}&tableId=${tableId}&sig=${sign(STORE_ID, tableId)}`
}

class CDP {
  constructor(url) { this.url = url; this.ws = null; this.id = 0; this.pending = new Map() }
  async open() {
    this.ws = new WebSocket(this.url)
    await new Promise((resolve, reject) => {
      this.ws.addEventListener('open', resolve, { once: true })
      this.ws.addEventListener('error', reject, { once: true })
    })
    this.ws.addEventListener('message', (event) => {
      const message = JSON.parse(event.data)
      if (message.id && this.pending.has(message.id)) {
        const { resolve, reject } = this.pending.get(message.id)
        this.pending.delete(message.id)
        if (message.error) reject(new Error(message.error.message))
        else resolve(message.result)
      }
    })
  }
  send(method, params = {}) {
    const id = ++this.id
    this.ws.send(JSON.stringify({ id, method, params }))
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }))
  }
  close() { try { this.ws.close() } catch { /* ignore */ } }
}

async function findEdge() {
  const candidates = [
    process.env.EDGE_PATH,
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe'
  ].filter(Boolean)
  for (const file of candidates) {
    try { await import('node:fs').then((fs) => fs.accessSync(file)); return file } catch { /* next */ }
  }
  throw new Error('未找到 msedge.exe，可用 EDGE_PATH 指定')
}

let cdp = null

async function evaluate(expression) {
  const result = await cdp.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true })
  if (result.exceptionDetails) throw new Error(`页面脚本异常：${result.exceptionDetails.text}`)
  return result.result ? result.result.value : undefined
}

async function waitFor(fn, timeout, label) {
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    const value = await Promise.resolve(fn()).catch(() => false)
    if (value) return value
    await sleep(120)
  }
  throw new Error(`等待超时: ${label}`)
}

async function navigate(url) {
  await cdp.send('Page.navigate', { url })
  await waitFor(() => evaluate(`document.readyState === 'complete'`), 30000, `加载 ${url}`)
}

async function shot(name) {
  const { data } = await cdp.send('Page.captureScreenshot', { format: 'png', fromSurface: true })
  await writeFile(path.join(OUT_DIR, name), Buffer.from(data, 'base64'))
  console.log(`[截图] shots-i16/${name}`)
}

async function setInput(selector, value) {
  const ok = await evaluate(`(() => {
    const el = document.querySelector(${JSON.stringify(selector)});
    if (!el) return false;
    el.focus();
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
    setter.call(el, ${JSON.stringify(value)});
    el.dispatchEvent(new Event('input', { bubbles: true }));
    return true;
  })()`)
  if (!ok) throw new Error(`输入框不存在: ${selector}`)
}

async function main() {
  if (!process.env.MANAGER_USERNAME || !process.env.MANAGER_PASSWORD) throw new Error('缺少 MANAGER_USERNAME / MANAGER_PASSWORD')
  const managerToken = await login(process.env.MANAGER_USERNAME, process.env.MANAGER_PASSWORD)

  // 准备：库存 1 的测试菜品 + 一张空闲桌台
  const categories = await api(`/api/admin/dish-categories?storeId=${STORE_ID}&pageNum=1&pageSize=100`, { token: managerToken })
  const categoryId = categories.json?.data?.list?.[0]?.id
  const dish = await api(`/api/admin/dishes?storeId=${STORE_ID}`, {
    method: 'POST', token: managerToken,
    body: {
      categoryId, dishName: `I16异常菜${suffix}`, price: 12.00, unit: '份', description: 'I-16 4003 截图用', sortNo: 0,
      skus: [{ skuName: '标准', priceExtra: 0.00, stock: 1, sortNo: 0 }]
    }
  })
  if (dish.json?.code !== 0) throw new Error(`建菜品失败: ${JSON.stringify(dish.json)}`)
  const dishName = dish.json.data.dishName
  const table = await api(`/api/admin/tables?storeId=${STORE_ID}`, {
    method: 'POST', token: managerToken, body: { tableNo: `I16X${suffix}`, area: 'I-16 异常区', seats: 4 }
  })
  if (table.json?.code !== 0) throw new Error(`建桌台失败: ${JSON.stringify(table.json)}`)
  const tableId = table.json.data.id
  console.log(`[准备] 菜品「${dishName}」库存 1；桌台 ${table.json.data.tableNo}(id=${tableId})`)

  await mkdir(OUT_DIR, { recursive: true })
  const profile = await mkdtemp(path.join(os.tmpdir(), 'i16-cdp-'))
  const edge = spawn(await findEdge(), ['--headless=new', `--remote-debugging-port=${PORT}`,
    `--user-data-dir=${profile}`, '--no-first-run', '--disable-gpu', '--hide-scrollbars', 'about:blank'], { stdio: 'ignore' })
  try {
    let version = null
    for (let i = 0; i < 60; i++) {
      try {
        const r = await fetch(`http://127.0.0.1:${PORT}/json/version`)
        if (r.ok) { version = await r.json(); break }
      } catch { /* retry */ }
      await sleep(250)
    }
    if (!version) throw new Error('Edge 调试端口未就绪')
    console.log(`[环境] ${version.Browser}`)
    const created = await fetch(`http://127.0.0.1:${PORT}/json/new?${encodeURIComponent('about:blank')}`, { method: 'PUT' })
    const target = await created.json()
    cdp = new CDP(target.webSocketDebuggerUrl)
    await cdp.open()
    await cdp.send('Page.enable')
    await cdp.send('Runtime.enable')
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: WIDTH, height: HEIGHT, deviceScaleFactor: 1, mobile: false })

    // ---------- 1. 库存不足 4003 ----------
    await navigate(`${CUSTOMER}/#/pages/index/index`)
    await waitFor(() => evaluate(`!!document.querySelector('.manual-input input')`), 30000, '扫码入口输入框')
    await setInput('.manual-input input', qrContent(tableId))
    await waitFor(() => evaluate(`(() => { const b = document.querySelector('.ghost'); return !!b && !b.disabled })()`), 10000, '进入按钮可用')
    await evaluate(`document.querySelector('.ghost').click()`)
    await waitFor(() => evaluate(`location.hash.includes('/pages/menu/menu') && document.querySelectorAll('.card').length > 0`), 45000, '菜单页')

    const addTwice = async () => {
      for (let i = 0; i < 2; i++) {
        const clicked = await evaluate(`(() => {
          const card = [...document.querySelectorAll('.card')].find((c) =>
            ((c.querySelector('.name') || {}).textContent || '').includes(${JSON.stringify(dishName)}));
          if (!card) return false;
          const add = card.querySelector('.add');
          if (!add) return false;
          add.scrollIntoView({ block: 'center' });
          add.click();
          return true;
        })()`)
        if (!clicked) throw new Error('未找到测试菜品的加购按钮')
        await waitFor(() => evaluate(`!!document.querySelector('.mask .sheet')`), 15000, '规格弹窗')
        await waitFor(() => evaluate(`!!document.querySelector('.sheet .confirm')`), 10000, '弹窗确认按钮')
        await evaluate(`document.querySelector('.sheet .confirm').click()`)
        await waitFor(() => evaluate(`!document.querySelector('.mask')`), 15000, '弹窗关闭')
        await sleep(300)
      }
    }
    await addTwice()
    await waitFor(() => evaluate(`!!document.querySelector('.bar .checkout')`), 15000, '购物车结算按钮')
    await evaluate(`document.querySelector('.bar .checkout').click()`)
    await waitFor(() => evaluate(`!!document.querySelector('.submit-bar')`), 30000, '确认页')
    // 再 +1：确认页购物车已有 2 份（同一道菜），此处仅校验
    const lineQty = await evaluate(`(() => {
      const line = [...document.querySelectorAll('.line')].find((l) => l.textContent.includes(${JSON.stringify(dishName)}));
      if (!line) return '';
      const nums = [...line.querySelectorAll('.stepper .step')].map((s) => s.textContent.trim());
      const value = line.querySelector('.stepper') ? line.querySelector('.stepper').textContent.replace(/\\s+/g, ' ').trim() : '';
      return value || nums.join('');
    })()`)
    console.log(`[4003 前置] 确认页明细：${lineQty}`)
    await evaluate(`document.querySelector('.primary--bar').click()`)
    await waitFor(() => evaluate(`!!document.querySelector('.error') || !!document.querySelector('.ok')`), 40000, '提交结果')
    const errorText = await evaluate(`(document.querySelector('.error') || {}).textContent || ''`)
    check('库存不足提交返回 4003「库存不足」', `error=${String(errorText).trim()}`, String(errorText).includes('库存不足'))
    await shot('i16-01-stock-4003.png')

    // ---------- 2. 桌台不可用 4002 ----------
    await navigate(`${CUSTOMER}/#/pages/index/index`)
    await waitFor(() => evaluate(`!!document.querySelector('.manual-input input')`), 30000, '扫码入口输入框')
    await setInput('.manual-input input', qrContent(116))
    await waitFor(() => evaluate(`(() => { const b = document.querySelector('.ghost'); return !!b && !b.disabled })()`), 10000, '进入按钮可用')
    await evaluate(`document.querySelector('.ghost').click()`)
    await waitFor(() => evaluate(`!!document.querySelector('.error')`), 30000, '桌台不可用提示')
    const tableError = await evaluate(`(document.querySelector('.error') || {}).textContent || ''`)
    check('待清台桌台换令牌返回 4002「桌台不可用」', `error=${String(tableError).trim()}`, String(tableError).includes('桌台不可用'))
    await shot('i16-02-table-4002.png')

    // ---------- 3. API 403（他店订单小票） ----------
    await navigate(`${ADMIN}/login`)
    await evaluate(`localStorage.setItem('catering.admin.token', ${JSON.stringify(managerToken)})`)
    await navigate(`${ADMIN}/pos/receipt/20`)
    await waitFor(() => evaluate(`!!document.querySelector('[data-testid="pos-receipt-error"]')`), 30000, '小票页错误提示')
    const apiError = await evaluate(`(document.querySelector('[data-testid="pos-receipt-error"]') || {}).textContent || ''`)
    check('他店订单小票返回 403「无权操作其他门店的订单」', `error=${String(apiError).trim()}`, String(apiError).includes('无权操作其他门店'))
    await shot('i16-03-api-403.png')

    // ---------- 4. Swagger 页面 ----------
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: 1366, height: 768, deviceScaleFactor: 1, mobile: false })
    await navigate(`${API}/swagger-ui.html`)
    await waitFor(() => evaluate(`!!document.querySelector('.swagger-ui') || document.body.textContent.includes('Swagger UI')`), 30000, 'Swagger UI')
    const title = await evaluate(`document.title`)
    check('Swagger UI 页面可打开', `title=${title}`, true)
    await shot('i16-04-swagger.png')

    console.log('')
    const passed = checks.filter((c) => c.ok).length
    console.log(`合计 ${checks.length} 项，通过 ${passed}，失败 ${failures.length}`)
    console.log(`[新增数据] 菜品「${dishName}」(id=${dish.json.data.id}) 库存 1；桌台 ${table.json.data.tableNo}；本脚本未下成功单`)
    process.exit(failures.length === 0 ? 0 : 1)
  } finally {
    if (cdp) cdp.close()
    edge.kill()
    await sleep(300)
    await rm(profile, { recursive: true, force: true }).catch(() => {})
  }
}

main().catch((error) => {
  console.error(`脚本异常：${error.stack || error.message}`)
  process.exit(2)
})