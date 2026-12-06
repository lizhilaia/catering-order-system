# I-15 统计报表：验收证据

对应任务书 3.4 A-08、4.3、6.2 legacy `/api/admin/report/summary`、7.3、10.2、10.3 第 6 步；提示词包 §2.15。
本轮实现营业汇总、订单量、菜品销量排行（销量/金额双口径）、时段分布、内联 SVG 图表与门店切换
（总部跨店汇总 + 单店下钻）。不做预测、会员分析、报表导出图片、财务对账、任何第三方接口。

**结论**：契约测试 `ReportTest` **14 条全绿**；全量 clean test **225 条 / 0 失败 / 0 跳过 / EXIT=0**；
dev 实测 **36 项 / 0 失败**（HTTP 27 + 浏览器 9）；type-check 与 build 均 **EXIT=0**，生产包钩子 **0 命中**；
截图 **5 张**（均 1366×768）。

---

## 1. 契约测试（ReportTest，14 条）

真编译行（`docs/evidence/i15-test-run.txt`，**13:39:37–13:40:48**，即 13:25:55 触碰后的覆盖性重跑）：

```
[INFO] Compiling 185 source files with javac [debug parameters release 17] to target\classes
[INFO] Compiling 21 source files with javac [debug parameters release 17] to target\test-classes
[INFO] Tests run: 14, Failures: 0, Errors: 0, Skipped: 0 -- in com.catering.ReportTest
[INFO] Tests run: 225, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

- `Nothing to compile - all classes are up to date.` 整行 **0**；`Deadlock` / `Lock wait timeout` / `未捕获异常` **0 / 0 / 0**。
- 覆盖：汇总与订单/支付/退款三方一致、`status=5` 计毛额与退款且净额 0、待审核不扣净额、驳回不计、
  已取消按 `created_at` 且不进时段恒等式、两条恒等式、24 桶补零、已退明细排除、名称取快照且按 `dish_id` 合并规格、
  排行双口径排序、店长本店/他店 403、`storeId=abc` 4001、`storeId=` 空串回退、总部 ALL 列全店（零营业补 0）与下钻、
  下钻不存在门店 404、权限（401 / 收银员 403）、时间窗（默认今日 / from>to / 93 天 / 92 天边界 / 日期格式 / sort 非法）、
  半开区间边界（00:00:00 计入、次日 00:00:00 排除）、空窗口全 0。

---

## 2. dev 实测（36 项 = HTTP 27 + 浏览器 9）

逐项明细按阶段分文件保存；`i15-run.txt` 只有汇总行（「合计 36 项，通过 36，失败 0」）与 dev 现场：

| 阶段 | 文件 | PASS | FAIL |
| --- | --- | --- | --- |
| HTTP 契约 | `i15-http-check.txt` | 27 | 0 |
| 浏览器（1366×768） | `i15-browser.txt` | 9 | 0 |
| 合计 | — | **36** | **0** |

`i15-browser.txt` 末行原为脚本用全局累计数写的「共 36 项」，与本阶段 9 条 PASS 不符；脚本已改为阶段增量计数，
最终证据由修正后的脚本重新生成，末行为「浏览器阶段 9 项（HTTP 27 + 浏览器 9 = 合计 36）」。

### 2.1 演示脚本第 6 步（真实链路）

```
PASS  默认时间窗为今日且与服务端时区一致 — from=2026-12-05 to=2026-12-05 db=2026-12-05
PASS  开台 0→1（结算前置）
PASS  前台开单成功（source=2）
PASS  后厨接单与出餐（订单 2 已出餐）
PASS  发起结账并现金结算（现金即时）
PASS  演示第 6 步：结算后报表订单量 +1、营业额 +本单金额
```

### 2.2 口径与恒等式

```
PASS  恒等式 Σhours.revenue = 毛营业额
PASS  恒等式 Σhours.orderCount = 订单量
PASS  时段固定 24 桶（0–23）且空桶补 0
PASS  毛额 = 订单表 Σpay_amount
PASS  毛额 = 支付表 Σamount(status=1)
PASS  退款额 = 退款表 Σamount(audit_status=1)
PASS  净额 = 毛额 − 退款
PASS  取消订单计入 cancelledCount、不进订单量
PASS  取消订单不影响两条时段恒等式
```

三方核对在脚本里用 SQL 直查（不复用服务实现）：

```sql
-- 毛额：统计订单集 S = status ∈ (3,5) 且 settled_at 落在今日
SELECT COALESCE(SUM(o.pay_amount),0) FROM biz_order o
 WHERE o.store_id=1 AND o.deleted=0 AND o.status IN (3,5)
   AND o.settled_at >= '2026-12-05 00:00:00' AND o.settled_at < DATE_ADD('2026-12-05', INTERVAL 1 DAY);
-- 支付：同一批订单的已支付记录
SELECT COALESCE(SUM(p.amount),0) FROM payment_record p JOIN biz_order o ON o.id=p.order_id
 WHERE p.status=1 AND p.deleted=0 AND o.store_id=1 AND o.deleted=0 AND o.status IN (3,5) AND …窗口…;
-- 退款：同一批订单的已通过退款
SELECT COALESCE(SUM(r.amount),0) FROM refund_record r JOIN biz_order o ON o.id=r.order_id
 WHERE r.audit_status=1 AND r.deleted=0 AND o.store_id=1 AND o.deleted=0 AND o.status IN (3,5) AND …窗口…;
```

### 2.3 门店与参数

```
PASS  总部不传 storeId = 跨店汇总（ALL），stores[] 列全部门店
PASS  总部传 storeId = 单店下钻，且与 stores[] 对应行一致
PASS  店长传他店 storeId → 403（拦截器）
PASS  店长 storeId=abc → 4001（参数绑定，非 403/500）
PASS  店长 storeId 空串 → 视为未传、取令牌门店 200
PASS  from 晚于 to → 4001        PASS  跨度 93 天以上 → 4001
PASS  跨度恰 92 天 → 200（边界通过）
PASS  sort 非白名单 → 4001
PASS  收银员无 report:view → 403  PASS  无令牌 → 401
```

### 2.4 执行时点与数字对应（避免误引）

- 最终证据（`i15-http-check` / `i15-browser` / `i15-run` 均为 **13:44:13**）：订单量 **9**、毛额 **360.00**、
  退款 **255.00**、净额 **105.00**；I15 订单 8 张（023–030：023/025/027/029 已结账各 15.00，024/026/028/030 已取消）。
- 中间证据（13:41:34，订单量 8 / 毛额 345.00）与旧证据（13:21:05，订单量 6 / 毛额 315.00）均已被覆盖，**不再引用**。
- 13:44:04 一次 `ONLY=browser` 尝试失败（浏览器阶段依赖 HTTP 阶段数据），三个证据文件被截断；随后完整重跑覆盖，最终文件完整。
- 报表为「今日 + 总部 ALL」口径，订单量包含非 I15 的其他演示订单；核对以 2.2 的 SQL 三方直查为准。

### 2.5 浏览器（1366×768）

```
PASS  报表页 KPI 净额与接口一致
PASS  1366 宽度下无横向滚动 — scrollWidth=1366 innerWidth=1366
PASS  SVG 内全部 text 两两矩形不相交 — text=18 重叠=0
PASS  图例与绘图区不相交 — legendIntersects=false
PASS  时段柱已渲染（有营业额的小时）
PASS  总部点击门店「查看」后下钻为单店（数据刷新）
PASS  排行口径可切换到「按金额」
PASS  空时间窗展示空状态且 KPI 为 0
PASS  收银员访问 /admin/reports → 403 页
```

---

## 3. 截图（`shots-i15/`，5 张，均 1366×768）

| 文件 | 内容 |
| --- | --- |
| `i15-01-report-overview.png` | 报表全貌：7 个 KPI + 时段图（柱 + 折线）+ 菜品 TOP 10 + 门店明细 |
| `i15-02-drill-down.png` | 总部点「查看」后下钻单店（scope 变 STORE） |
| `i15-03-sort-amount.png` | 排行口径切换为「按金额」 |
| `i15-04-empty.png` | 空时间窗（2020-01-01）空状态，KPI 全 0 |
| `i15-05-cashier-403.png` | 收银员访问 `/admin/reports` 落到 403 页 |

---

## 4. 关键口径（与 README 7.23 一致）

- **统计订单集** = `status IN (3,5)` 且 `settled_at ∈ 窗口`；`status=5` 纳入，毛额与退款同时计入、净额 0。
- **净营业额** = 毛额 − 已通过退款；**待审核退款**单列 `pendingRefundAmount`，不扣净额。
- **时段**统一按 `settled_at`，服务端补 0–23；两条恒等式成立（**毛额**，不是净额）。
- **已取消**按 `created_at` 归集，不参与时段恒等式（字段口径差异已在 VO 与 README 写明）。
- **菜品排行**：`dish_id` 聚合（跨规格合并）、名称取 `MAX(dish_name)` 快照（不 join dish 表）、排除 `status=3` 明细；
  金额是**折前小计**，合计 ≠ 净营业额（页面有可见小字说明）。
- **门店明细**：`store LEFT JOIN 聚合`，零营业门店补 0，清单不随数据变化。
- **退款归期**：报表按订单归属期（join 订单），I-14 交班按 `audit_at`，**两者不可直接相减**。
- **时区**：默认今日取 JVM `LocalDate.now()`，窗口 `[from 00:00, to+1 00:00)` 右开；dev 实测记录
  `服务端今日 2026-12-05 = DB CURDATE() 2026-12-05`。
- **4001 来源**：`storeId=abc` 与日期格式错由参数绑定 → `MethodArgumentTypeMismatchException` → 现有处理器 4001；
  `from>to`、跨度 > 92 天、`sort` 非白名单由服务层显式抛 4001。
- **图表**：内联 SVG + CSS，无任何图表库；图例在绘图区外、x 轴每 2 小时一刻度 + 末尾 23、柱宽 ≤ 24px；无数据走空状态。

---

## 5. 时序与自检（全部为命令实测输出，非脚本写死）

| 事件 | 实测时间 |
| --- | --- |
| 后端源码最后修改（6 个文件同秒：PermissionCode / ReportSummaryVO / ReportMapper / ReportService / ReportController / ReportTest） | 13:25:55 |
| 前端源码最后修改（ReportHome.vue 13:18:47；router / menus / AdminHome 13:18:56） | 13:18:56 |
| clean test（真编译 185/21、225 绿、0 跳过、EXIT=0；日志 mtime 13:40:48） | 13:39:37–13:40:48 |
| dev 实测重跑（`i15-http/browser/run` 均 13:44:13，修正后的脚本生成） | 13:44:13 |
| type-check + build（含 dist 钩子扫描） | 13:42:44 |
| 本文档 | 之后 |

**13:25:55 那次触碰**：本轮六个后端文件（本轮全部后端改动文件）同秒保存，晚于上一版 13:22:45 的测试日志；
来源无法确认（无 IDE / 同步工具留痕），按「保存触碰」处理，不做「外部还原」断言。它使旧日志失效，
因此按用户要求整体重跑：clean test、dev 实测、type-check/build 全部在它之后重新生成，旧日志与旧 dev 证据已被覆盖。

判定命令与原始输出（在测试日志写完之后同一时刻执行）：

```
$ Get-ChildItem backend\src,frontend-admin\src -Recurse -Include *.java,*.ts,*.vue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 10 LastWriteTime,FullName
2026/12/5 13:25:55 ...\ReportTest.java
2026/12/5 13:25:55 ...\ReportController.java
2026/12/5 13:25:55 ...\ReportService.java
2026/12/5 13:25:55 ...\ReportMapper.java
2026/12/5 13:25:55 ...\ReportSummaryVO.java
2026/12/5 13:25:55 ...\PermissionCode.java
2026/12/5 13:18:56 ...\AdminHome.vue
2026/12/5 13:18:56 ...\menus.ts
2026/12/5 13:18:56 ...\router\index.ts
2026/12/5 13:18:47 ...\ReportHome.vue

$ (Get-ChildItem backend\src,frontend-admin\src -Recurse -Include *.java,*.ts,*.vue |
    Where-Object LastWriteTime -gt (Get-Item docs\evidence\i15-test-run.txt).LastWriteTime).Count
0
```

- 测试日志含两个真编译行（185 / 21），`Nothing to compile` 整行 0 条；`Deadlock` / `Lock wait timeout` / `未捕获` 各 0。
- 证据 mtime：test-run 13:40:48、http/browser/run 13:44:13、typecheck 13:42:44 —— 全部晚于源码 13:25:55。
- 本轮改文档只用 `%TEMP%` 脚本或 stdin 执行，**不落 `backend/target`、也不留 `backend/` 根目录**。

---

## 6. 未覆盖 / 登记（不夸大）

1. `settled_at` / `paid_at` / `audit_at` **无索引**：dev 订单量级小（今日 9 单）可接受；
   要加 `(store_id, settled_at)` 等索引需改 `sql/schema.sql`，登记为「待批准」。
2. 时段只提供 `settled_at` 口径（可加总核对）；`created_at` 下单时段本轮不做，登记待排。
3. 菜品金额为折前小计，不做优惠到行的分摊（优惠是整单级，分摊规则未定义）。
4. 排行固定 TOP 10 截断，不提供全量排行明细。
5. 报表不做导出（图片/CSV 均未做）、不做预测、会员分析、财务对账、跨店合并到班次口径。
6. 门店明细的「下钻」复用同一个接口参数，不是独立子接口。
7. 空状态与无重叠在 1366×768 下断言；更窄视口（<1180px）仅保证纵向堆叠，不做逐像素断言。

---

## 7. 本轮改动清单

**后端新增**：`ReportController`（`GET /api/admin/report/summary`）、`ReportService`、`ReportMapper`（6 段聚合 SQL）、
`ReportSummaryVO`（含 Scope / Range / Kpi / Hour / DishRow / StoreRow）、`PermissionCode.REPORT_VIEW_CODE`。

**前端新增**：`api/report.ts`、`views/admin/ReportHome.vue`（内联 SVG + CSS 图表）；路由 `/admin/reports`、
菜单「统计报表」（`ADMIN_ALL` / `REPORT_VIEW`）；`AdminHome` 提示文案同步（结构未动）。

**未改**：`sql/schema.sql`（三处 I-14 变更之外的既有一律未动）、`GlobalExceptionHandler`、`AuthenticationFilter`、
既有接口与 testid、演示账号、`frontend-customer` 轮询；dev 现场新增 I15 桌台 2 张与 8 张演示订单（023–030，四次执行累计），已在交接卡登记。