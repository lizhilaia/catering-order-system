#!/usr/bin/env node
/**
 * I-06 顾客端 H5 下单交互实测（Edge headless + CDP，零新增依赖）。
 *
 * 覆盖流程：
 *   1. 扫码入口页粘贴桌码 → 进入菜单（默认 A01 桌）；
 *   2. 点菜品卡片「+」→ 规格弹窗 → 选规格加购两道菜 → 校验购物车数量与合计；
 *   3. 刷新菜单页 → 校验购物车仍在（uni storage / localStorage 持久化）；
 *   4. 进确认页提交 → 校验成功页订单号、金额、状态「待接单」；
 *   5. 刷新 → 校验购物车已清空；另把一条规格临时置 0 库存，截「售罄规格置灰」图后还原。
 *
 * 用法（在 demo1 根目录执行，后端 8080、H5 dev 5174 已启动）：
 *   $env:QR_SIGN_SECRET='<与后端启动时相同的密钥>'
 *   node docs/evidence/scripts/h5-order-check.mjs
 *
 * 常用参数：
 *   --base-url http://localhost:5174    H5 dev server
 *   --api-url  http://localhost:8080    后端（仅用于售罄截图的数据准备/还原）
 *   --store-id 1 --table-id 1           桌码门店/桌台，默认 1/1（A01）
 *   --qr "pages/menu?storeId=1&tableId=1&sig=..."  直接给桌码内容（优先于 QR_SIGN_SECRET）
 *   --out-dir  docs/evidence/shots-i06  截图目录
 *   --no-admin                          跳过售罄规格截图（不调后台接口）
 *   --keep-open                         跑完不关闭浏览器（调试用）
 *
 * 环境变量：
 *   QR_SIGN_SECRET   与后端一致的二维码签名密钥；未给 --qr 时用它现算 sig（HMAC-SHA256）
 *   ADMIN_USERNAME / ADMIN_PASSWORD   售罄截图的数据准备账号，默认取 init_data 的 admin / Admin@123
 *
 * 退出码：0 全部断言通过；1 有断言失败（会尽量补一张 i06-h5-99-failure.png）。
 */

import { spawn } from 'node:child_process'
import { createHmac } from 'node:crypto'
import { existsSync } from 'node:fs'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const opts = parseArgs(process.argv.slice(2))

const BASE_URL = String(opts['base-url'] || process.env.H5_BASE_URL || 'http://localhost:5174').replace(/\/$/, '')
const API_URL = String(opts['api-url'] || process.env.API_BASE_URL || 'http://localhost:8080').replace(/\/$/, '')
const STORE_ID = Number(opts['store-id'] || 1)
const TABLE_ID = Number(opts['table-id'] || 1)
const OUT_DIR = path.resolve(
  String(opts['out-dir'] || path.join(SCRIPT_DIR, '..', 'shots-i06'))
)
const CDP_PORT = Number(opts['cdp-port'] || 9333)
const SKIP_ADMIN = Boolean(opts['no-admin'])
const KEEP_OPEN = Boolean(opts['keep-open'])
const ADMIN_USER = String(process.env.ADMIN_USERNAME || 'admin')
const ADMIN_PASS = String(process.env.ADMIN_PASSWORD || 'Admin@123')

// 演示数据固定口径：A 店宫保鸡丁有 中辣/微辣/特辣 三条规格，取「特辣」临时置 0 演示置灰。
const SOLD_OUT_DISH_ID = 3
const SOLD_OUT_SKU_ID = 3
const SOLD_OUT_SKU_NAME = '特辣'
const ORDER_DISHES = [
  { name: '宫保鸡丁', spec: '中辣', price: '12.00' },
  { name: '扬州炒饭', spec: '大份', price: '18.00' }
]
const EXPECT_COUNT = '已选 2 件'
const EXPECT_TOTAL = '¥30.00'

const QR = resolveQrContent()
const CART_STORAGE_KEY = `cart:${STORE_ID}:${TABLE_ID}`

const steps = []
const shots = []
let cdp = null
let edgeProc = null
let profileDir = ''
let orderNo = ''

main().catch(async (error) => {
  console.error(`\n✘ 失败：${error.message}`)
  try {
    await shot('i06-h5-99-failure.png')
    console.error('  已补失败现场截图 i06-h5-99-failure.png')
  } catch {
    /* 页面已不可用时连截图也拍不到，忽略 */
  }
  process.exitCode = 1
}).finally(async () => {
  await stopEdge()
  if (profileDir) {
    await rm(profileDir, { recursive: true, force: true }).catch(() => {})
  }
  printSummary()
})

async function main() {
  console.log('================ I-06 H5 下单交互实测 ================')
  console.log(`时间 ${new Date().toLocaleString('zh-CN')}  视口 390×844 @2x  CDP ${CDP_PORT}`)
  console.log(`H5 ${BASE_URL}  后端 ${API_URL}  桌台 storeId=${STORE_ID} tableId=${TABLE_ID}`)
  console.log(`桌码 ${QR}`)

  const edgePath = findEdge()
  console.log(`Edge ${edgePath}`)
  profileDir = path.join(os.tmpdir(), `i06-h5-cdp-${Date.now()}`)
  edgeProc = spawn(edgePath, [
    '--headless=new',
    `--remote-debugging-port=${CDP_PORT}`,
    `--user-data-dir=${profileDir}`,
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-gpu',
    '--hide-scrollbars',
    '--mute-audio',
    '--window-size=390,900',
    'about:blank'
  ], { stdio: 'ignore' })

  await waitFor(() => httpJson(`http://127.0.0.1:${CDP_PORT}/json/version`), 20000, 'Edge CDP 端口就绪')
  const targets = await httpJson(`http://127.0.0.1:${CDP_PORT}/json/list`)
  const pageTarget = (Array.isArray(targets) ? targets : []).find((t) => t.type === 'page')
  if (!pageTarget) {
    throw new Error('未找到可用的页面目标（Edge 未创建标签页）')
  }

  cdp = new CDP(pageTarget.webSocketDebuggerUrl)
  await cdp.open()
  await cdp.send('Page.enable')
  await cdp.send('Runtime.enable')
  await cdp.send('Page.bringToFront')
  await cdp.send('Emulation.setDeviceMetricsOverride', {
    width: 390,
    height: 844,
    deviceScaleFactor: 2,
    mobile: true
  })

  await mkdir(OUT_DIR, { recursive: true })

  // ---------- 1. 扫码入口 → 粘贴桌码 → 菜单 ----------
  await load(`${BASE_URL}/#/pages/index/index`)
  await waitSelector('.manual-input input', 30000, '扫码入口的桌码输入框')
  expect(textIncludes(await pageText('.title'), '扫码点餐'), '扫码入口标题应为「扫码点餐」')
  record('扫码入口渲染', '标题「扫码点餐」')

  await typeInto('.manual-input input', QR)
  await waitFor(
    () => evaluate(`(() => { const b = document.querySelector('.ghost'); return !!b && !b.disabled })()`),
    10000,
    '「进入点餐页」按钮可用'
  )
  await clickSelector('.ghost')
  await waitFor(
    () => evaluate(`location.hash.includes('/pages/menu/menu') && document.querySelectorAll('.card').length > 0`),
    45000,
    '跳转菜单页并渲染菜品卡片'
  )
  await waitCartReady()

  const storeText = normalize(await pageText('.header .store'))
  const tableText = normalize(await pageText('.header .table'))
  expect(storeText.includes('一号店'), `菜单门店应为「一号店（演示店）」，实际「${storeText}」`)
  expect(tableText.includes('A01'), `菜单桌台应为 A01，实际「${tableText}」`)
  const cardCount = await evaluate(`document.querySelectorAll('.card').length`)
  expect(cardCount >= 4, `A 店应有至少 4 个在售菜品，实际 ${cardCount}`)
  await shot('i06-h5-01-menu.png')
  record('粘贴桌码进入菜单', `${storeText} / ${tableText}，菜品 ${cardCount} 个`)

  // ---------- 2. 规格弹窗 → 加购两道菜 → 校验购物车 ----------
  await openSpecPopup(ORDER_DISHES[0].name)
  const specs = await evaluate(
    `[...document.querySelectorAll('.sheet .sku')].map((s) => s.textContent.replace(/\\s+/g, ' ').trim())`
  )
  expect(specs.length >= 3, `宫保鸡丁应有 3 条规格，实际 ${specs.length}`)
  await shot('i06-h5-02-spec-popup.png')
  record('点「+」打开规格弹窗', `规格 ${specs.join(' | ')}`)

  await pickSkuAndConfirm(ORDER_DISHES[0].name, ORDER_DISHES[0].spec, ORDER_DISHES[0].price)
  record('加购第 1 道菜', `${ORDER_DISHES[0].name} / ${ORDER_DISHES[0].spec}（¥${ORDER_DISHES[0].price}）`)

  await pickSkuAndConfirm(ORDER_DISHES[1].name, ORDER_DISHES[1].spec, ORDER_DISHES[1].price)
  record('加购第 2 道菜', `${ORDER_DISHES[1].name} / ${ORDER_DISHES[1].spec}（¥${ORDER_DISHES[1].price}）`)

  const bar = await readCartBar()
  expect(bar && bar.count === EXPECT_COUNT, `购物车数量应为「${EXPECT_COUNT}」，实际「${bar && bar.count}」`)
  expect(bar && bar.amount === EXPECT_TOTAL, `购物车合计应为「${EXPECT_TOTAL}」，实际「${bar && bar.amount}」`)
  const cartBefore = await readCartStorage()
  expect(cartBefore && cartBefore.lines.length === 2, `uni storage 应存 2 行，实际 ${cartBefore && cartBefore.lines.length}`)
  expect(cartBefore.idempotentKey === '', '未结算前购物车快照不应有幂等键')
  await shot('i06-h5-03-cart.png')
  record('购物车数量与合计', `${bar.count} / ${bar.amount}；storage 行=${cartBefore.lines.length}`)

  // ---------- 3. 刷新菜单页 → 购物车仍在 ----------
  await reload()
  await waitFor(
    () => evaluate(`document.querySelectorAll('.card').length > 0 && !!document.querySelector('.bar')`),
    45000,
    '刷新后菜单与购物车条恢复'
  )
  const barAfterReload = await readCartBar()
  expect(
    barAfterReload && barAfterReload.count === EXPECT_COUNT && barAfterReload.amount === EXPECT_TOTAL,
    `刷新后购物车应仍为「${EXPECT_COUNT} / ${EXPECT_TOTAL}」，实际「${barAfterReload && barAfterReload.count} / ${barAfterReload && barAfterReload.amount}」`
  )
  const cartAfterReload = await readCartStorage()
  expect(cartAfterReload && cartAfterReload.lines.length === 2, '刷新后 uni storage 应仍有 2 行')
  await shot('i06-h5-04-cart-persist.png')
  record('刷新后购物车仍在', `${barAfterReload.count} / ${barAfterReload.amount}（localStorage ${CART_STORAGE_KEY}）`)

  // ---------- 4. 确认页 → 提交 → 成功页 ----------
  await clickSelector('.bar .checkout')
  await waitSelector('.submit-bar', 30000, '确认页提交栏')
  await waitFor(
    () => evaluate(`document.querySelectorAll('.line').length === 2`),
    20000,
    '确认页渲染 2 行明细'
  )
  const lineTexts = await evaluate(
    `[...document.querySelectorAll('.line')].map((l) => l.textContent.replace(/\\s+/g, ' ').trim())`
  )
  const confirmTotal = normalize(await pageText('.total-row .total'))
  expect(confirmTotal === EXPECT_TOTAL, `确认页合计应为「${EXPECT_TOTAL}」，实际「${confirmTotal}」`)
  expect(lineTexts.some((t) => t.includes(ORDER_DISHES[0].name) && t.includes(ORDER_DISHES[0].spec)), '确认页缺少第 1 行明细')
  expect(lineTexts.some((t) => t.includes(ORDER_DISHES[1].name) && t.includes(ORDER_DISHES[1].spec)), '确认页缺少第 2 行明细')
  await shot('i06-h5-05-confirm.png')
  record('确认页明细与合计', `${lineTexts.join(' || ')}；合计 ${confirmTotal}`)

  await clickSelector('.primary--bar')
  await waitFor(
    () => evaluate(`!!document.querySelector('.ok') || !!document.querySelector('.error')`),
    40000,
    '提交订单返回成功或错误'
  )
  const errorText = normalize(await pageText('.error'))
  expect(!errorText, `提交订单失败：${errorText}`)
  const successRows = await evaluate(`(() => {
    const map = {};
    document.querySelectorAll('.panel .row').forEach((row) => {
      const label = (row.querySelector('.label') || {}).textContent || '';
      const value = (row.querySelector('.value') || {}).textContent || '';
      map[label.trim()] = value.trim();
    });
    return map;
  })()`)
  orderNo = String(successRows['订单号'] || '')
  expect(/^S001\d{12}$/.test(orderNo), `订单号应形如 S001 + 8 位日期 + 4 位序号，实际「${orderNo}」`)
  expect(normalize(successRows['应付金额'] || '') === EXPECT_TOTAL, `成功页应付金额应为「${EXPECT_TOTAL}」，实际「${successRows['应付金额']}」`)
  expect(normalize(successRows['订单状态'] || '') === '待接单', `成功页状态应为「待接单」，实际「${successRows['订单状态']}」`)
  await shot('i06-h5-06-success.png')
  record('提交成功页', `订单号 ${orderNo}，应付 ${successRows['应付金额']}，状态 ${successRows['订单状态']}`)

  // ---------- 5. 刷新 → 购物车已清空 ----------
  await reload()
  await waitFor(
    () => evaluate(`document.body.textContent.includes('购物车是空的')`),
    30000,
    '确认页刷新后显示购物车为空'
  )
  await shot('i06-h5-07-cart-cleared.png')
  const cartAfterOrder = await readCartStorage()
  expect(cartAfterOrder && cartAfterOrder.lines.length === 0, '下单后 uni storage 应为空车')
  record('刷新后购物车已清空', `storage 行=${cartAfterOrder.lines.length}`)

  await load(`${BASE_URL}/#/pages/menu/menu`)
  await waitFor(
    () => evaluate(`document.querySelectorAll('.card').length > 0`),
    45000,
    '回到菜单页'
  )
  const hasBar = await evaluate(`!!document.querySelector('.bar')`)
  expect(!hasBar, '下单后回菜单不应再出现购物车条')
  record('回菜单无购物车条', '空车不渲染')

  // ---------- 6. 售罄规格置灰截图（临时置 0 后还原） ----------
  if (!SKIP_ADMIN) {
    const adminToken = await adminLogin()
    const skus = await api(`/api/admin/dishes/${SOLD_OUT_DISH_ID}/skus`, { token: adminToken })
    const sku = (skus || []).find((item) => Number(item.id) === SOLD_OUT_SKU_ID)
    expect(sku, `后台接口未找到 dishId=${SOLD_OUT_DISH_ID} skuId=${SOLD_OUT_SKU_ID}`)
    const priorStock = Number(sku.stock)
    let restored = false
    try {
      await api(`/api/admin/dishes/${SOLD_OUT_DISH_ID}/skus/${SOLD_OUT_SKU_ID}/stock`, {
        method: 'PATCH',
        token: adminToken,
        body: { stock: 0 }
      })
      record('临时置售罄', `${SOLD_OUT_SKU_NAME} 库存 ${priorStock} → 0（后台接口，截图后还原）`)

      await reload()
      await waitFor(
        () => evaluate(`document.querySelectorAll('.card').length > 0`),
        45000,
        '售罄状态下菜单页'
      )
      await openSpecPopup('宫保鸡丁')
      await waitFor(
        () => evaluate(`document.querySelectorAll('.sheet .sku--sold-out').length > 0`),
        15000,
        '规格弹窗出现置灰规格'
      )
      const soldOutInfo = await evaluate(`[...document.querySelectorAll('.sheet .sku')].map((s) => ({
        text: s.textContent.replace(/\\s+/g, ' ').trim(),
        soldOut: s.classList.contains('sku--sold-out'),
        badge: !!s.querySelector('.sku-badge')
      }))`)
      const soldOut = soldOutInfo.find((s) => s.text.includes(SOLD_OUT_SKU_NAME))
      expect(soldOut && soldOut.soldOut, `${SOLD_OUT_SKU_NAME} 应带 sku--sold-out 置灰样式`)
      expect(soldOut.badge, `${SOLD_OUT_SKU_NAME} 应显示「售罄」角标`)
      expect(
        soldOutInfo.some((s) => !s.soldOut && s.text.includes('中辣')),
        '未售罄规格不应被置灰'
      )

      const activeBefore = normalize(await pageText('.sheet .sku--active'))
      expect(activeBefore, '规格弹窗应有默认选中的可用规格')
      await clickSku(SOLD_OUT_SKU_NAME)
      const activeAfter = normalize(await pageText('.sheet .sku--active'))
      expect(
        activeAfter === activeBefore,
        `点击售罄规格应无反应，选中项应保持「${activeBefore}」，实际「${activeAfter}」`
      )
      await shot('i06-h5-08-sku-sold-out.png')
      record('售罄规格置灰', `${SOLD_OUT_SKU_NAME} 置灰+角标，点击不改变选中（仍为${activeBefore}）`)
      await clickSelector('.sheet .close')
    } finally {
      await api(`/api/admin/dishes/${SOLD_OUT_DISH_ID}/skus/${SOLD_OUT_SKU_ID}/stock`, {
        method: 'PATCH',
        token: adminToken,
        body: { stock: priorStock }
      }).then(() => {
        restored = true
      }).catch((e) => {
        console.error(`  ! 还原 ${SOLD_OUT_SKU_NAME} 库存失败：${e.message}`)
      })
      if (restored) {
        record('还原售罄前置库存', `${SOLD_OUT_SKU_NAME} 库存已回 ${priorStock}`)
      }
    }
  } else {
    record('售罄规格截图', '已按 --no-admin 跳过')
  }

  console.log('\n全部断言通过。')
}

// ---------------------------------------------------------------- 页面动作

async function load(url) {
  await cdp.send('Page.navigate', { url })
}

async function reload() {
  // Page.reload 后旧执行上下文还会存活一小段时间，必须等“新文档”就绪，
  // 否则后续 evaluate 可能仍在旧 DOM 上执行（首轮实测踩中）。
  const marker = `i06-reload-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`
  await evaluate(`window.__i06ReloadMarker = ${JSON.stringify(marker)}`)
  await cdp.send('Page.reload', { ignoreCache: false })
  await waitFor(
    () => evaluate(`window.__i06ReloadMarker !== ${JSON.stringify(marker)} && document.readyState === 'complete'`),
    45000,
    '页面重新加载完成（新执行上下文）'
  )
}

async function waitSelector(selector, timeout, label) {
  await waitFor(
    () => evaluate(`!!document.querySelector(${JSON.stringify(selector)})`),
    timeout,
    label || `元素 ${selector}`
  )
}

async function waitCartReady() {
  await waitFor(
    () => evaluate(`document.body.textContent.includes('桌台') && document.querySelectorAll('.card').length > 0`),
    45000,
    '菜单页数据就绪'
  )
}

async function openSpecPopup(dishName) {
  const clicked = await evaluate(`(() => {
    const cards = [...document.querySelectorAll('.card')];
    const card = cards.find((c) => ((c.querySelector('.name') || {}).textContent || '').includes(${JSON.stringify(dishName)}));
    if (!card) return false;
    const add = card.querySelector('.add');
    if (!add) return false;
    add.scrollIntoView({ block: 'center' });
    add.click();
    return true;
  })()`)
  expect(clicked, `未找到「${dishName}」的加购「+」`)
  await waitSelector('.mask .sheet', 20000, `「${dishName}」规格弹窗`)
  await waitFor(
    () => evaluate(`((document.querySelector('.sheet .head .name') || {}).textContent || '').includes(${JSON.stringify(dishName)})`),
    15000,
    `弹窗标题为「${dishName}」`
  )
  await waitFor(
    () => evaluate(`document.querySelectorAll('.sheet .sku').length > 0`),
    15000,
    '规格列表渲染'
  )
}

async function pickSkuAndConfirm(dishName, specName, expectedPrice) {
  await openSpecPopup(dishName)
  await clickSku(specName)
  const activeText = normalize(await pageText('.sheet .sku--active'))
  expect(activeText.includes(specName), `点击规格「${specName}」未生效，当前选中「${activeText}」`)
  const confirmText = normalize(await pageText('.sheet .confirm'))
  expect(confirmText.includes(expectedPrice), `「${dishName} / ${specName}」按钮金额应含 ¥${expectedPrice}，实际「${confirmText}」`)
  await clickSelector('.sheet .confirm')
  await waitFor(
    () => evaluate(`!document.querySelector('.mask')`),
    15000,
    '规格弹窗关闭'
  )
  await sleep(350) // 等「已加入购物车」toast 淡出，避免遮挡下一次点击
}

async function clickSku(specName) {
  await waitFor(
    () => evaluate(`[...document.querySelectorAll('.sheet .sku')].some((s) =>
      ((s.querySelector('.sku-name') || {}).textContent || '').trim() === ${JSON.stringify(specName)}
    )`),
    15000,
    `规格「${specName}」出现`
  )
  const ok = await evaluate(`(() => {
    const sku = [...document.querySelectorAll('.sheet .sku')].find((s) =>
      ((s.querySelector('.sku-name') || {}).textContent || '').trim() === ${JSON.stringify(specName)}
    );
    if (!sku) return false;
    sku.click();
    return true;
  })()`)
  if (!ok) {
    const names = await evaluate(
      `[...document.querySelectorAll('.sheet .sku')].map((s) => ((s.querySelector('.sku-name') || {}).textContent || '').trim())`
    )
    const popupDish = normalize(await pageText('.sheet .head .name'))
    throw new Error(`规格弹窗中未找到「${specName}」（当前弹窗「${popupDish}」，规格 ${JSON.stringify(names)}）`)
  }
}

async function clickSelector(selector) {
  const ok = await evaluate(`(() => {
    const el = document.querySelector(${JSON.stringify(selector)});
    if (!el) return false;
    el.scrollIntoView({ block: 'center' });
    el.click();
    return true;
  })()`)
  expect(ok, `点击失败，页面无元素 ${selector}`)
}

async function typeInto(selector, value) {
  const focused = await evaluate(`(() => {
    const el = document.querySelector(${JSON.stringify(selector)});
    if (!el) return false;
    el.focus();
    return true;
  })()`)
  expect(focused, `未找到输入框 ${selector}`)
  await cdp.send('Input.insertText', { text: value })
  const current = await evaluate(
    `(document.querySelector(${JSON.stringify(selector)}) || {}).value || ''`
  )
  if (current !== value) {
    // 部分 headless 组合下 insertText 不触发 uni-input 的 v-model，退回原生 setter + input 事件
    await evaluate(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)});
      const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
      setter.call(el, ${JSON.stringify(value)});
      el.dispatchEvent(new Event('input', { bubbles: true }));
    })()`)
  }
}

async function pageText(selector) {
  return evaluate(
    `((document.querySelector(${JSON.stringify(selector)}) || {}).textContent || '').trim()`
  )
}

async function readCartBar() {
  return evaluate(`(() => {
    const bar = document.querySelector('.bar');
    if (!bar) return null;
    const count = ((bar.querySelector('.count') || {}).textContent || '').replace(/\\s+/g, ' ').trim();
    const amount = ((bar.querySelector('.amount') || {}).textContent || '').replace(/\\s+/g, ' ').trim();
    return { count, amount };
  })()`)
}

async function readCartStorage() {
  return evaluate(`(() => {
    const raw = localStorage.getItem(${JSON.stringify(CART_STORAGE_KEY)});
    if (!raw) return { lines: [], idempotentKey: '' };
    try {
      let snapshot = JSON.parse(raw);
      if (typeof snapshot === 'string') snapshot = JSON.parse(snapshot);
      return {
        lines: Array.isArray(snapshot.lines) ? snapshot.lines : [],
        idempotentKey: snapshot.idempotentKey || ''
      };
    } catch (e) {
      return { lines: [], idempotentKey: '', raw: String(raw).slice(0, 120) };
    }
  })()`)
}

async function evaluate(expression) {
  const result = await cdp.send('Runtime.evaluate', {
    expression,
    awaitPromise: true,
    returnByValue: true
  })
  if (result.exceptionDetails) {
    const detail = result.exceptionDetails.exception && result.exceptionDetails.exception.description
    throw new Error(`页面脚本异常：${detail || result.exceptionDetails.text}`)
  }
  return result.result ? result.result.value : undefined
}

async function shot(fileName) {
  const { data } = await cdp.send('Page.captureScreenshot', { format: 'png', fromSurface: true })
  await writeFile(path.join(OUT_DIR, fileName), Buffer.from(data, 'base64'))
  shots.push(fileName)
  console.log(`  截图 ${fileName}`)
}

// ---------------------------------------------------------------- 后端数据准备

async function adminLogin() {
  const data = await api('/api/auth/login', {
    method: 'POST',
    body: { username: ADMIN_USER, password: ADMIN_PASS }
  })
  expect(data && data.token, '管理员登录失败：响应缺少 token')
  return data.token
}

async function api(pathname, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  const response = await fetch(`${API_URL}${pathname}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  let json = null
  try {
    json = await response.json()
  } catch {
    /* 非 JSON 响应，下方统一报错 */
  }
  if (!response.ok || !json || json.code !== 0) {
    throw new Error(`${method} ${pathname} 失败：HTTP ${response.status} ${json && json.message ? json.message : ''}`.trim())
  }
  return json.data
}

// ---------------------------------------------------------------- 基础设施

function resolveQrContent() {
  const direct = String(opts.qr || process.env.QR_CONTENT || '').trim()
  if (direct) return direct
  const secret = process.env.QR_SIGN_SECRET
  if (!secret) {
    console.error('缺少桌码：请传 --qr，或设置 QR_SIGN_SECRET（与后端启动时一致）')
    process.exit(1)
  }
  const sig = createHmac('sha256', secret)
    .update(`${STORE_ID}|${TABLE_ID}`)
    .digest('base64url')
  return `pages/menu?storeId=${STORE_ID}&tableId=${TABLE_ID}&sig=${sig}`
}

function findEdge() {
  const candidates = [
    process.env.EDGE_PATH,
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
    process.env.LOCALAPPDATA ? path.join(process.env.LOCALAPPDATA, 'Microsoft', 'Edge', 'Application', 'msedge.exe') : ''
  ].filter(Boolean)
  const found = candidates.find((file) => existsSync(file))
  if (!found) {
    throw new Error('未找到 msedge.exe，可用 EDGE_PATH 指定')
  }
  return found
}

function parseArgs(argv) {
  const parsed = {}
  for (let i = 0; i < argv.length; i += 1) {
    const token = argv[i]
    if (!token.startsWith('--')) continue
    const key = token.slice(2)
    const next = argv[i + 1]
    if (next && !next.startsWith('--')) {
      parsed[key] = next
      i += 1
    } else {
      parsed[key] = true
    }
  }
  return parsed
}

function normalize(value) {
  return String(value || '').replace(/\s+/g, ' ').trim()
}

function textIncludes(value, expected) {
  return normalize(value).includes(expected)
}

function expect(condition, message) {
  if (!condition) throw new Error(message)
}

function record(name, detail) {
  steps.push({ name, detail })
  console.log(`  ✔ ${name}${detail ? ` — ${detail}` : ''}`)
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

async function waitFor(fn, timeout, label) {
  const startedAt = Date.now()
  let lastError = null
  while (Date.now() - startedAt < timeout) {
    try {
      const value = await fn()
      if (value) return value
    } catch (error) {
      lastError = error
    }
    await sleep(150)
  }
  throw new Error(`等待超时：${label}${lastError ? ` / ${lastError.message}` : ''}`)
}

async function httpJson(url) {
  const response = await fetch(url)
  if (!response.ok) throw new Error(`HTTP ${response.status}`)
  return response.json()
}

async function stopEdge() {
  if (!edgeProc || edgeProc.exitCode !== null || KEEP_OPEN) return
  try {
    const version = await httpJson(`http://127.0.0.1:${CDP_PORT}/json/version`)
    const browser = new CDP(version.webSocketDebuggerUrl)
    await browser.open()
    await browser.send('Browser.close').catch(() => {})
    browser.close()
  } catch {
    /* 浏览器已退出或端口已关闭 */
  }
  const exited = await waitFor(
    () => edgeProc.exitCode !== null,
    5000,
    'Edge 进程退出'
  ).catch(() => false)
  if (!exited) {
    edgeProc.kill()
  }
  if (cdp) {
    cdp.close()
    cdp = null
  }
}

function printSummary() {
  console.log('\n---------------- 实测结果 ----------------')
  if (steps.length) {
    steps.forEach((step, index) => {
      console.log(`${index + 1}. ${step.name}${step.detail ? ` — ${step.detail}` : ''}`)
    })
  }
  if (shots.length) {
    console.log(`截图目录 ${OUT_DIR}`)
    shots.forEach((name) => console.log(`  ${name}`))
  }
  if (orderNo) {
    console.log(`本次订单号 ${orderNo}（dev 库留下 1 张待接单，桌台 A01 状态按 4.2 置 2；售罄演示库存已还原）`)
  }
  console.log(`结果 ${process.exitCode === 1 ? 'FAIL' : 'PASS'}，断言步骤 ${steps.length} 条`)
}

class CDP {
  constructor(url) {
    this.url = url
    this.ws = null
    this.seq = 0
    this.pending = new Map()
  }

  async open() {
    this.ws = new WebSocket(this.url)
    await new Promise((resolve, reject) => {
      const onOpen = () => {
        this.ws.removeEventListener('error', onError)
        resolve()
      }
      const onError = () => {
        this.ws.removeEventListener('open', onOpen)
        reject(new Error(`CDP 连接失败：${this.url}`))
      }
      this.ws.addEventListener('open', onOpen, { once: true })
      this.ws.addEventListener('error', onError, { once: true })
    })
    this.ws.addEventListener('message', (event) => {
      let message
      try {
        message = JSON.parse(typeof event.data === 'string' ? event.data : String(event.data))
      } catch {
        return
      }
      if (!message.id || !this.pending.has(message.id)) return
      const { resolve, reject } = this.pending.get(message.id)
      this.pending.delete(message.id)
      if (message.error) {
        reject(new Error(`${message.error.message || 'CDP 调用失败'}（${message.error.code || ''}）`))
      } else {
        resolve(message.result)
      }
    })
    this.ws.addEventListener('close', () => {
      for (const { reject } of this.pending.values()) {
        reject(new Error('CDP 连接已关闭'))
      }
      this.pending.clear()
    })
  }

  send(method, params = {}) {
    const id = ++this.seq
    return new Promise((resolve, reject) => {
      if (!this.ws || this.ws.readyState !== WebSocket.OPEN) {
        reject(new Error(`CDP 未连接，无法发送 ${method}`))
        return
      }
      this.pending.set(id, { resolve, reject })
      this.ws.send(JSON.stringify({ id, method, params }))
    })
  }

  close() {
    try {
      this.ws && this.ws.close()
    } catch {
      /* 已关闭 */
    }
  }
}
