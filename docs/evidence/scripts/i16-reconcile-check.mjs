#!/usr/bin/env node
/**
 * I-16 · 10.2 第五项：订单 / 支付 / 退款逐笔对账（dev 库，只读）
 *
 * 口径（README 7.22 冻结）：
 *   - 实收 = Σ payment_record.amount(status=1) − Σ refund_record.amount(audit_status=1)；
 *   - 每张已结账/已退款订单：pay_amount = 该订单 status=1 支付记录 amount 之和；
 *   - 每条退款单：amount = Σ refund_item.amount；
 *   - 每张订单：Σ 已通过退款 ≤ pay_amount。
 * 五道检查的差异必须为 0；本脚本只读，不写任何数据。
 *
 * 用法：node docs/evidence/scripts/i16-reconcile-check.mjs
 */

import { execFileSync } from 'node:child_process'

const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
const DB_NAME = process.env.DB_NAME || 'catering_order_dev'
const STORE_ID = process.env.STORE_ID || ''

const checks = []
const failures = []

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

function scalar(sql) {
  const out = mysql(sql)
  return out === '' ? '0' : out
}

const scopeOrder = STORE_ID ? ` AND o.store_id=${Number(STORE_ID)}` : ''
const scopeRefund = STORE_ID ? ` AND r.store_id=${Number(STORE_ID)}` : ''

const q1 = `
SELECT COUNT(*) FROM biz_order o
 WHERE o.deleted=0 AND o.status IN (3,5)${scopeOrder}
   AND (SELECT COALESCE(SUM(p.amount),0) FROM payment_record p
         WHERE p.order_id=o.id AND p.status=1 AND p.deleted=0) <> o.pay_amount`;

const q2 = `
SELECT COUNT(*) FROM biz_order o
 WHERE o.deleted=0 AND o.status IN (3,5)${scopeOrder}
   AND NOT EXISTS (SELECT 1 FROM payment_record p
                    WHERE p.order_id=o.id AND p.status=1 AND p.deleted=0)`;

const q3 = `
SELECT COUNT(*) FROM (
  SELECT p.order_id FROM payment_record p
   WHERE p.status=1 AND p.deleted=0
   GROUP BY p.order_id HAVING COUNT(*) > 1
) t`;

const q4 = `
SELECT COUNT(*) FROM refund_record r
 WHERE r.deleted=0${scopeRefund}
   AND (SELECT COALESCE(SUM(ri.amount),0) FROM refund_item ri
         WHERE ri.refund_id=r.id AND ri.deleted=0) <> r.amount`;

const q5 = `
SELECT COUNT(*) FROM refund_record r JOIN biz_order o ON o.id=r.order_id
 WHERE r.deleted=0 AND r.audit_status=1${scopeRefund}
   AND r.amount > o.pay_amount`;

const qTotals = `
SELECT
  (SELECT COUNT(*) FROM biz_order WHERE deleted=0 AND status IN (3,5)${STORE_ID ? ` AND store_id=${Number(STORE_ID)}` : ''}),
  (SELECT COALESCE(SUM(pay_amount),0) FROM biz_order WHERE deleted=0 AND status IN (3,5)${STORE_ID ? ` AND store_id=${Number(STORE_ID)}` : ''}),
  (SELECT COALESCE(SUM(p.amount),0) FROM payment_record p JOIN biz_order o ON o.id=p.order_id
     WHERE p.status=1 AND p.deleted=0 AND o.deleted=0 AND o.status IN (3,5)${scopeOrder}),
  (SELECT COALESCE(SUM(r.amount),0) FROM refund_record r JOIN biz_order o ON o.id=r.order_id
     WHERE r.audit_status=1 AND r.deleted=0 AND o.deleted=0 AND o.status IN (3,5)${scopeRefund}),
  (SELECT COALESCE(SUM(ri.amount),0) FROM refund_item ri JOIN refund_record r ON r.id=ri.refund_id
     WHERE ri.deleted=0 AND r.deleted=0 AND r.audit_status=1${scopeRefund})`;

const qOrders = `
SELECT o.order_no, o.status, o.pay_amount,
       (SELECT COALESCE(SUM(p.amount),0) FROM payment_record p
         WHERE p.order_id=o.id AND p.status=1 AND p.deleted=0) AS paid,
       (SELECT COALESCE(SUM(r.amount),0) FROM refund_record r
         WHERE r.order_id=o.id AND r.audit_status=1 AND r.deleted=0) AS refunded
  FROM biz_order o
 WHERE o.deleted=0 AND o.status IN (3,5)${scopeOrder}
 ORDER BY o.order_no DESC
 LIMIT 30`;

const qRefunds = `
SELECT r.refund_no, r.order_no, r.refund_type, r.amount,
       (SELECT COALESCE(SUM(ri.amount),0) FROM refund_item ri
         WHERE ri.refund_id=r.id AND ri.deleted=0) AS item_sum, r.audit_status
  FROM refund_record r
 WHERE r.deleted=0${scopeRefund}
 ORDER BY r.id DESC
 LIMIT 30`;

function main() {
  console.log('=== 对账口径 ===')
  console.log('实收 = Σ payment(status=1) − Σ refund(audit_status=1)；逐笔：pay_amount = Σ 该单已支付；refund.amount = Σ refund_item.amount。')
  console.log(`库=${DB_NAME} 门店过滤=${STORE_ID || '(全部)'}`)
  console.log('')

  console.log('=== SQL 1/5：订单 pay_amount ≠ Σ 已支付 ===')
  console.log(q1.trim())
  const m1 = Number(scalar(q1))
  console.log(`结果: ${m1}`)
  check('订单金额与支付记录逐笔一致（差异 0）', `mismatch=${m1}`, m1 === 0)

  console.log('\n=== SQL 2/5：已结账订单缺少已支付记录 ===')
  console.log(q2.trim())
  const m2 = Number(scalar(q2))
  console.log(`结果: ${m2}`)
  check('每张已结账订单都有已支付记录', `missing=${m2}`, m2 === 0)

  console.log('\n=== SQL 3/5：同一订单多条已支付记录 ===')
  console.log(q3.trim())
  const m3 = Number(scalar(q3))
  console.log(`结果: ${m3}`)
  check('一单最多一条已支付记录', `duplicate=${m3}`, m3 === 0)

  console.log('\n=== SQL 4/5：退款单 amount ≠ Σ refund_item.amount ===')
  console.log(q4.trim())
  const m4 = Number(scalar(q4))
  console.log(`结果: ${m4}`)
  check('Σ refund_item.amount = refund_record.amount（差异 0）', `mismatch=${m4}`, m4 === 0)

  console.log('\n=== SQL 5/5：已通过退款 > 订单实付 ===')
  console.log(q5.trim())
  const m5 = Number(scalar(q5))
  console.log(`结果: ${m5}`)
  check('Σ 已通过退款 ≤ pay_amount（超额 0）', `overpay=${m5}`, m5 === 0)

  console.log('\n=== 总量（对账三方）===')
  console.log('orders | Σpay_amount | Σpaid | Σrefund | Σrefund_item')
  const totals = mysql(qTotals).split('\t')
  console.log(`${totals[0]} | ${totals[1]} | ${totals[2]} | ${totals[3]} | ${totals[4]}`)
  check('Σpay_amount = Σ已支付', `${totals[1]} vs ${totals[2]}`, totals[1] === totals[2])
  check('Σ退款 = Σ退款明细', `${totals[3]} vs ${totals[4]}`, totals[3] === totals[4])
  console.log(`净实收 = Σpaid − Σrefund = ${(Number(totals[2]) - Number(totals[3])).toFixed(2)}`)

  console.log('\n=== 逐订单明细（最近 30 张已结账/已退款）===')
  console.log('order_no | status | pay_amount | paid | approved_refund | net')
  for (const line of mysql(qOrders).split('\n').filter(Boolean)) {
    const [orderNo, status, pay, paid, refunded] = line.split('\t')
    const net = (Number(paid) - Number(refunded)).toFixed(2)
    console.log(`${orderNo} | ${status} | ${pay} | ${paid} | ${refunded} | ${net}`)
  }

  console.log('\n=== 逐退款单明细（最近 30 条）===')
  console.log('refund_no | order_no | type | amount | item_sum | audit_status')
  for (const line of mysql(qRefunds).split('\n').filter(Boolean)) {
    console.log(line.split('\t').join(' | '))
  }

  console.log('')
  const passed = checks.filter((c) => c.ok).length
  console.log(`合计 ${checks.length} 项，通过 ${passed}，失败 ${failures.length}`)
  if (failures.length) console.log(`失败项：${failures.join('；')}`)
  process.exit(failures.length === 0 ? 0 : 1)
}

main()