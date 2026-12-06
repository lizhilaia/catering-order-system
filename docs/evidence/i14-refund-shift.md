# I-14 退款、整单取消与交班：验收证据

对应任务书 3.3 P-08/P-09、4.1 表11、4.5、5.1 表14、6.1、7.5、7.3；提示词包 §2.14。
本轮实现整单/单品退款、退款原因与分级审核、审核通过后的库存回补、整单取消（0→4）、
交班（开班/交班/汇总/与支付记录核对/报表打印）。不做财务对账、跨店汇总、发票、退款小票、交班小票、
顾客端取消、C-07 合并结算、任何真实退款通道（退款是模拟记账，只写 refund_record/refund_item）。

**结论**：契约测试新增 **24 条**（`PosRefundTest` 16 + `PosShiftTest` 8），全量 clean test **211 条 / 0 失败 / 0 跳过 / EXIT=0**；
dev 实测 **45 项 / 0 失败**（HTTP 32 + WS 3 + 浏览器 10，明细见第 3 节）；type-check 与 build 均 **EXIT=0**，生产包 `__pos*` / `__kds*` / `__shift*` 钩子 **0 命中**；
截图 **7 张**（均 1024×768）。

---

## 1. schema 变更（2026-12-05 已批准，仅三处）

| # | 变更 | 说明 |
| --- | --- | --- |
| 1 | 新增表 `refund_item` | 单品/整单退款都按明细落一行；`uk_refund_item(refund_id, order_item_id)`、`idx_refund_item_order_item(order_item_id)` |
| 2 | `refund_record` 增加 `audit_remark VARCHAR(255)` | 驳回原因落库（此前只能写 operation_log） |
| 3 | `shift_record` 增加 `discount_amount DECIMAL(10,2)` | 本班优惠合计落库（此前只能报表实时聚合） |

执行方式：dev 库先查 `information_schema` 再 `ALTER`（MySQL 8 无 `ADD COLUMN IF NOT EXISTS`），可重复执行；
测试库 `catering_order_test_iso` 按 README 3.1 做法重建并导入（**14 张表 / 4 个演示账号**）。
原始输出见 `docs/evidence/i14-ddl.txt`（含执行前后 `SHOW CREATE TABLE refund_record`、`SHOW CREATE TABLE shift_record`、
`DESC refund_item`）。关键片段：

```
`audit_remark`    varchar(255)  NOT NULL DEFAULT '' COMMENT '审核备注（驳回原因）',
`discount_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '本班优惠合计（元）',
```

`sql/schema.sql` 仍是权威 DDL，其余表/列/索引/注释未动。

---

## 2. 契约测试（24 条）

真编译行（`docs/evidence/i14-test-run.txt`，**12:59:36–13:00:45**，即 12:44:55 整批回写后的覆盖性重跑，见第 9 节）：

```
[INFO] Compiling 181 source files with javac [debug parameters release 17] to target\classes
[INFO] Compiling 20 source files with javac [debug parameters release 17] to target\test-classes
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0 -- in com.catering.PosRefundTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.catering.PosShiftTest
[INFO] Tests run: 211, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

- `Nothing to compile - all classes are up to date.` 整行：**0**；`Deadlock` / `Lock wait timeout` / `未捕获异常`：**0 / 0 / 0**。
- `PosRefundTest` 覆盖：收银员单品直通（10 元 / 10%）、超金额（60 元）待审核且订单冻结、超比例（40%）待审核、
  跨日待审核、审核通过回补（DB + Redis）、重复审核 4004 且只回补一次、驳回写 `audit_remark` 与日志、
  单品分摊（33.33×81/100=27.00）、三行舍入与末次兜底（Σ=81.00、订单 5）、已退明细不可重复退、
  待审核互斥、已退款不可结算、取消 0→4（明细 3、库存回补、桌台 2→1、ORDER_CANCEL 推送）、
  取消非 0 被拒、权限与门店口径（401 / 收银员审核 403 / 总部 403 / storeId 参数与头 4001 / 总部+storeId 4001 / 他店 403 / 404）、
  退款不改支付记录。
- `PosShiftTest` 覆盖：开班唯一进行中班次、不同收银员可各自开班、交班汇总与支付记录逐项一致（matched=true）、
  无班次交班 4004、重复交班 4004、权限与门店口径、打印交班报表写日志且不产生支付/退款记录。

---

## 3. dev 实测（45 项 = HTTP 32 + WS 3 + 浏览器 10）

逐项明细按阶段分文件保存；`i14-run.txt` 只有汇总行「合计 45 项，通过 45，失败 0」与 dev 现场，
复核时在该文件里找不到明细属正常，请按下面三份文件核对：

| 阶段 | 文件 | PASS | FAIL |
| --- | --- | --- | --- |
| HTTP 契约 | `i14-http-check.txt` | 32 | 0 |
| WS 推送 | `i14-ws-check.txt` | 3 | 0 |
| 浏览器（1024×768） | `i14-browser.txt` | 10 | 0 |
| 合计 | — | **45** | **0** |

计数口径：对每个文件按行匹配 `^PASS` / `^FAIL`（2026-12-05 实测 32 / 3 / 10）。
下面 3.1 只摘录 HTTP 的关键断言，完整 32 条以文件为准。

### 3.1 HTTP（32 条，下面为关键断言摘录）

```
PASS  现金结算：订单 3、桌台 4、支付记录 1 条 — order=3 table=4 paid=1
PASS  收银员整单退款（比例 100%）进入待审核，金额 = pay_amount — status=0 amount=60
PASS  待审核期间订单仍 3、明细未退、库存未动 — order=3 item=2 stock=9
PASS  店长审核通过：退款单 1、订单 5、库存回补 4
PASS  重复审核 4004「退款单当前为「已通过」」
PASS  已退款订单不可再结算（4004 带「已退款」）
PASS  收银员单品退款 15 元 / 14.3% 直接通过，订单仍 3
PASS  店长退剩余：末次兜底 = pay − 已退，订单 3→5
PASS  商品退款合计 = pay_amount（逐笔可对账）
PASS  Σ refund_item.amount = Σ refund_record.amount
PASS  取消后订单 4、明细 3、库存回补 2、桌台 2→1
PASS  非 0 状态取消 4004「订单当前为「已取消」」
PASS  无令牌 401 / 收银员看待审核列表 403 / 收银员审核 403 / 总部发起退款 403
PASS  总部 + storeId 先 4001 / storeId 参数 4001 / X-Store-Id 头 4001 / 不存在订单 404
PASS  开班：status=0、shiftNo 以 SF 开头；重复开班 4004
PASS  交班：status=1、end_time 非空、核对 matched=true
PASS  交班汇总与支付记录逐项一致（落库=实时=SQL）— cash=84/84 online=0/0 refund=132/132 orders=1
PASS  无进行中班次交班 4004；打印交班报表写日志；交班接口带 storeId 4001；总部开班 403
```

### 3.2 WS（3 条）

```
PASS  取消收到 ORDER_CANCEL（带订单号与原因） — type=ORDER_CANCEL orderNo=S001202612050019 reason=WS 取消验证
PASS  取消后桌台回退推 TABLE_STATUS(1) — tableId=112 status=1
PASS  整单退款收到 ORDER_STATUS(3→5) — old=3 new=5
```

### 3.3 浏览器（10 条，1024×768）

```
PASS  退款页按订单定位并显示状态 — status=已结账
PASS  收银员整单退款提交后进入待审核提示 — 已提交店长审核：整单退款 ¥48.00（订单状态未变）
PASS  退款记录表出现 1 条
PASS  店长待审核列表有数据
PASS  店长审核通过并提示 — 已审核通过：¥60.00（库存已回补）
PASS  交班页展示进行中班次与汇总
PASS  页面交班后显示已交班与核对结果（matched=true）
PASS  交班报表打印已上报（非 ERROR）
PASS  打印交班报表日志已落库
PASS  KDS 收到 ORDER_CANCEL 后卡片消失 — before=48 after=47
```

---

## 4. 截图（`shots-i14/`，7 张，均 1024×768）

| 文件 | 内容 |
| --- | --- |
| `i14-01-refund-apply.png` | 收银员退款申请（订单定位、整单/单品、原因） |
| `i14-02-pending-audit.png` | 店长待审核列表 |
| `i14-03-approved.png` | 审核通过后的提示与记录 |
| `i14-04-shift-report.png` | 交班页：进行中班次、汇总、按支付方式 |
| `i14-05-shift-print.png` | 交班后报表与打印上报 |
| `i14-06-kds-before-cancel.png` | KDS 看板（取消前卡片） |
| `i14-07-kds-cancelled.png` | KDS 收到 ORDER_CANCEL 后卡片消失 |

---

## 5. 关键口径（与 README 7.22 一致）

- **待审核期间订单状态、库存、推送都不变**；审核通过才按 `refund_item` 逐条「明细 status != 3 → 3」并回补，
  `rows=1` 才回补（`releaseStock` 无幂等）。
- **单品分摊**：`HALF_UP(item.amount × pay_amount / total_amount, 2)`；覆盖全部有效明细时最后一行用
  `pay_amount − 已通过退款合计` 兜底；`Σ refund_item.amount = refund_record.amount`，累计不超过已支付金额。
- **整单退款比例恒为 100%**：收银员发起一律待审核；店长及以上发起直接执行（视同自审，日志同时记申请人与审核人）。
- **取消**推 `ORDER_CANCEL`（不是 `ORDER_STATUS`），桌台回退时再推 `TABLE_STATUS(1)`；任何情况不把桌台置 0。
- **交班核对**：交班写入后用独立新事务（REQUIRES_NEW）重新查库，差异只 warn、`matched=false` 不影响交班结果。
- **退款不改 payment_record**：对账口径 `实收 = 支付合计(status=1) − 退款合计(audit_status=1)`。
- **打印三态**复用 I-13（`PosReceiptService.RESULTS`），打印记录是「已发起打印」，不是出纸凭证。

---

## 6. 时序与自检

| 事件 | 时间 |
| --- | --- |
| 后端源码最后修改（I-14 编码） | 00:47:57 |
| 前端源码最后修改（kds.ts / router / TableOverview） | 00:48:21 |
| 首次 clean test（真编译 181/20，211 绿） | 00:48:39–00:49:43 |
| dev 实测（HTTP + WS + 浏览器 + 截图） | 00:50:50–00:53:44 |
| type-check + build（含 dist 钩子扫描） | 00:54:05 |
| 文档数字修正（diagrams/README、本页 45 项分布） | 12:42:48 |
| **32 个后端 java 原地覆盖 + 12 个暂存文件重建（来源无法区分，见第 9 节）** | **12:44:55** |
| 字节码比对（240 个 class，same=240 / diff=0 / missing=0） | 12:58–12:59 |
| **覆盖性 clean test（真编译 181/20，211 绿、0 跳过、EXIT=0）** | **12:59:36–13:00:45** |
| 本文档（第 9 节登记后） | 之后 |

- **最终时序**：32 个后端 java（12:44:55）早于覆盖性测试日志（13:00:45），判定同一时刻实测「晚于日志的源码 count=0」；
  首次日志（00:49:43）早于 12:44:55 的回写，已由这次重跑覆盖，旧日志不保留（见第 9 节）。
  测试日志两个真编译行（181 / 20）齐全，`Nothing to compile` 整行 0 条。
- 数量断言均在判定同一时刻用命令实测，且**用能看见隐藏文件的写法**（`Get-ChildItem -Force`）：
  211 绿、截图 7 张、`backend` 顶层 `*.js`（含隐藏）= 0、`backend/target` 的 `.js` + `.mjs` = 0、
  `.i14-docs` / `.i14-fe` 已删除（`Test-Path` 均 False）。
- 文档补丁脚本放在 `backend/` 根目录（隐藏文件名，**不放 `backend/target`**），执行后立即删除，并在同一批命令里复核。
  **口径修正**：`ls backend/*.js` / `Get-ChildItem backend\*.js` 这类通配符看不见隐藏文件，
  本轮起清理断言一律用 `Get-ChildItem -Force` + `Measure-Object`（此前正是这个漏洞漏掉了 `.i14-fix-tests.js`、`.i14-patch-schema.js`）。

---

## 7. 未覆盖 / 登记（不夸大）

1. 退款是**模拟记账**，未接入任何真实退款通道；顾客端取消未做（登记待排）。
2. 退款小票、交班小票未做（任务书未要求，登记待排）。
3. `refund_item` 只记录金额与明细主键，未记录「退款时的菜品快照」；菜品快照来自 order_item。
4. 交班核对在无并发写入时 matched=true；若窗口内恰有延迟提交的支付，会出现 matched=false（按设计只 warn 并展示两组数值）。
5. 交班报表打印复用浏览器 `window.print`；无头环境下用户取消与硬件失败不可检测（与 I-13 同口径）。
6. 单品退款审核依赖「同一订单同时只允许一条待审核退款单」；并发申请由订单行锁串行化。
7. Redis 回补偏低（`restore` 用 INCRBY，键已过期时会凭空建键）沿用 I-06 口径：偏低最多短暂假售罄，不超卖，README 7.22.8 登记。

---

## 8. 本轮改动清单

**后端新增**：`RefundRecord` / `RefundItem` / `ShiftRecord` 实体与 mapper、`RefundType` / `RefundAuditStatus` / `ShiftStatus` 枚举、
`RefundPolicy`、`PosRefundService`、`PosShiftService`、`PosRefundController`、`PosShiftController`、8 个 DTO、
`PosOrderService.detailByOrderNo`、`PermissionCode.REFUND_APPLY_CODE / REFUND_AUDIT_CODE`、
`OperationLogService.OBJECT_SHIFT`、`PushService.pushOrderCancelAfterCommit`、`PosReceiptService.RESULTS` 包内共享；
`StoreScopeInterceptor` 豁免加入 refund:apply / refund:audit。

**前端新增**：`constants/refund.ts`、`constants/shift.ts`、`api/posRefund.ts`、`api/shift.ts`、
`stores/posRefund.ts`、`stores/shift.ts`、`views/pos/RefundPanel.vue`、`views/pos/ShiftPanel.vue`；
路由 `/pos/refund`、`/pos/shift`；`TableOverview.vue` 增加「退款 / 交班」入口（既有 testid 未改）；
`pushClient.ts` 补 `ORDER_CANCEL` 类型；`kds.ts` 消费 `ORDER_CANCEL` 移除卡片。

**schema**：三处变更（见第 1 节）；其余未动。

---

## 9. 12:44:55 整批回写登记（必读）

2026-12-05 12:44:55，下列文件被整批改写，mtime 因此晚于首次测试日志（00:49:43），原时序失效：

- **32 个后端 java 文件**（I-14 本轮全部后端文件，含 `PosRefundTest` / `PosShiftTest`）：**原地覆盖**——
  `CreationTime` 仍是 00:40:58 / 00:43:37 等原值，说明是内容被写回，不是删除重建；
- **12 个已删除的暂存文件被重建**：`backend/.i14-docs/`（8 个）与 `backend/.i14-fe/`（10 个），`CreationTime` 均为 12:44:55；
  其中 `.i14-docs/i14-refund-shift.md` 是 **11,060 B 的 I-14 中期版本**（正式证据页 11,748 B），
  说明被回写的是 I-14 收尾前的整份工作集快照，连当时已删除的暂存目录一起回来。

**成因**：本会话在 12:42:48 只写入了 2 个文档（`docs/diagrams/README.md`、本页），未对任何 java 或暂存文件执行写/删/复制；
IDE 的 LocalHistory 在 12:45:45 记录到这批变化（`changes.storageData` 的 mtime）。形态与「把旧工作集整批还原到磁盘」一致，
**具体来源无法区分**（IDE Local History 还原 / 编辑器批量回写 / 备份同步工具），不做单点归因，也不写成「源码未改动」。

**内容一致性证据（可复现）**：

1. 快照 `target\classes` / `target\test-classes`（00:48:45 / 00:48:48 的测试产物）；
2. 用 12:44:55 的当前源码重新编译（`mvnw -o -DskipTests test-compile`，真编译 181 / 20）；
3. 逐字节比对 **240 个 class（211 main + 29 test）：same=240 / diff=0 / missing=0**；
   12 个核心类逐个 `same=True`：`PosRefundService`、`PosShiftService`、`PosRefundTest`、`PosShiftTest`、
   `PosRefundController`、`PosShiftController`、`StoreScopeInterceptor`、`PermissionCode`、`PushService`、
   `PosOrderService`、`PosReceiptService`、`OperationLogService`。
   编译带 `-g`（含 LineNumberTable），行数或空行位置变化都会改变字节，因此可执行语义与行结构一致。
   **边界**：注释文本本身不进 class，同一行内改写注释无法由字节比对证伪。

**因此仍重跑了一次全量测试**，让 mtime 链重新成立：`REDIS_DB=1 mvnw -o clean test`，**12:59:36–13:00:45**，
真编译 181 / 20，**211 绿 / 0 跳过 / EXIT=0**，`Deadlock` / `Lock wait timeout` / `未捕获异常` 各 0；
`docs/evidence/i14-test-run.txt` 已被这次运行覆盖（旧日志不再保留）。

**未受影响的证据**：`i14-http-check.txt` / `i14-ws-check.txt` / `i14-browser.txt` / `i14-run.txt`（45 项，00:53:44 产出）
与 `shots-i14/` 内容未改；它们产自与当前源码字节一致的版本（上条比对），仍然有效。**未重跑 dev 实测**（会再写 dev 库）。
