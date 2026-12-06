# I-07 订单查询与导出 · 实测证据

迭代：I-07 订单查询与导出
日期：2026-12-04
环境：Windows 10 / JDK Temurin 21.0.13 / Spring Boot 3.5.16 / MySQL 8.0.43 / Redis 7（D:\Redis）/ Node 24.16.0
验收口径：后端契约测试（`catering_order_test`，82 条全绿）+ dev 库真实 HTTP + 管理端/H5 浏览器交互自动化（Edge headless + CDP）

## 1. 后端契约测试

```powershell
cd backend
.\mvnw.cmd -o test        # 全量，不做 -Dtest 过滤
```

全量输出逐行摘要（未改写，完整日志 `docs/evidence/i07-test-run.txt`，末尾带命令与 EXIT）：

```
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 4.171 s -- in com.catering.CateringApplicationTests
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 4.498 s -- in com.catering.CustomerBrowsingTest
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.984 s -- in com.catering.DishDomainTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.012 s -- in com.catering.ErrorContractTest
[INFO] Tests run: 17, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.995 s -- in com.catering.OrderCreationTest
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.654 s -- in com.catering.OrderQueryTest
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.002 s -- in com.catering.StoreAndTableTest
[INFO] Tests run: 82, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

原有 66 条零回归（1 + 13 + 15 + 9 + 17 + 11），本轮新增 `OrderQueryTest` 16 条，`Skipped: 0`。

> **证据时间戳复核（2026-12-04 10:20）**：13 个 I-07 后端源文件的 mtime 为 09:46:59，早于当时的所有证据。
> 已重跑全量测试（日志里 `Recompiling the module because of changed source code`，107 + 7 个源文件重新编译），
> 并比对重编译产物与 09:08 / 09:13 的旧 class：**13/13 字节完全一致**，可执行语义零改动。
> 但字节码无法反推注释/空白级差异，而本机没有 09:46 之前的源码副本（无 git，IntelliJ LocalHistory 的内容块解不开），
> 所以按「不能证明零改动」处理：重启后端（10:22:42）后把三阶段与三次复跑**全部重跑**，本文件的 HTTP 明细、运行日志与 9 张截图均为 10:23–10:24 的新产物。

> 踩过的坑：第一次跑全量时 `Tests run: 82, Skipped: 21`——`OrderCreationTest` 整类 17 条 + 另两类共 4 条
> 因本机 Redis 未常驻被 `assumeTrue` 跳过。跳过不是通过，先把 Redis 拉起来再跑才是真绿。

新增 16 条（`OrderQueryTest`，只连 `catering_order_test`；订单与明细用 SQL 直接铺，查询链路不依赖 Redis；
每个用例自建门店，`@AfterEach` 删掉自己的门店/订单/明细/桌台/账号，用例之间不串数据）：

| 用例 | 覆盖的验收项 |
| --- | --- |
| `customerQueryReturnsSnapshotWithoutInternalFields` | 顾客查询字段与明细快照齐全、三个流转时间为 null；**响应不含 id/storeId/tableId/idempotentKey** |
| `customerQueryReflectsStatusChangeImmediately` | 改库 status=1 后查询立即返回「制作中」与 acceptedAt，ready/settled 仍 null（验收 1） |
| `customerQueryRejectsOtherTableInSameStore` | 同店他桌令牌 → 4001「订单不存在」，不回任何数据（验收 2） |
| `customerQueryRejectsOtherStore` | 他店令牌 → 同一句 4001，与不存在不可区分（验收 2） |
| `customerQueryRejectsUnknownAndDeletedOrder` | 单号不存在、订单已逻辑删除 → 同一句 4001 |
| `customerQueryKeepsGuestScope` | 无令牌 401、员工令牌 403、顾客端带 storeId 参数 4001 |
| `adminListDefaultsTo20AndSortsByCreatedAtDesc` | 默认 pageNum=1/pageSize=20、total=25、`created_at desc` 且翻页不重不漏、行含 id（验收 4） |
| `adminListFiltersByDateAndStatus` | 日期含首尾两天（含 23:59:59 边界）、区间与状态组合筛选、total 同步 |
| `adminListEnforcesStoreScope` | 店长只见本店、店长传他店 storeId 403、总部缺 storeId 4001 |
| `adminListRejectsInvalidParams` | status=6/-1、dateFrom>dateTo、pageSize=101/0、pageNum=0、日期格式非法一律 4001 |
| `orderViewPermissionFollowsRoleLevel` | 无令牌 401；`order:view` 最小角色 CASHIER，收银员可读列表 |
| `adminDetailReturnsItemsAndEnforcesScope` | 详情含明细/备注/归属、**不含门店名**；不存在 404；店长查他店 403 |
| `exportCsvMatchesListColumns` | 前 3 字节 EF BB BF、表头六列同序、金额取 payAmount、桌号含逗号的引号转义、筛选生效（验收 3） |
| `exportKeepsAuthenticationAndScope` | 导出无令牌 401、店长传他店 403、总部缺 storeId 4001 且错误体是 JSON 而非半截 CSV |
| `labelsMatchSchemaComments` | 6 个订单状态、4 个明细状态、2 个来源标签与 `schema.sql` 注释逐字一致；终态判定只含 3/4/5 |
| `terminalStatusesWithoutTimestamps` | 已取消/已退款只回终态标签，三个流转时间仍为 null（不臆造时间、不改 schema） |

## 2. HTTP 实测（dev 库，后端 8080）

完整输出：`docs/evidence/i07-http-check.txt`。下面逐行摘自该文件，未改写：

```
新订单 S001202612040004 门店 1 桌台 A02 合计 23
响应字段: acceptedAt,createdAt,items,orderNo,payAmount,readyAt,remark,settledAt,status,statusLabel,tableNo,totalAmount
items[0]: {"dishName":"扬州炒饭","skuName":"小份","price":15,"quantity":1,"amount":15,"remark":"","status":0,"statusLabel":"待制作"}
同店他桌令牌: HTTP 400 code=4001 message=订单不存在
他店令牌: HTTP 400 code=4001 message=订单不存在
本桌令牌 + 不存在的订单号: HTTP 400 code=4001 message=订单不存在
无令牌: HTTP 401 code=401
员工令牌: HTTP 403 code=403 message=顾客端接口仅接受访客令牌，请重新扫码
带 storeId 参数: HTTP 400 code=4001 message=顾客端接口不接受 storeId，门店由扫码令牌确定
pageNum=1 pageSize=20 total=7 本页行数=7
行字段: createdAt,id,orderNo,payAmount,source,sourceLabel,status,statusLabel,tableNo,totalAmount
首行: {"id":23,"orderNo":"S001202612040004","tableNo":"A02","source":1,"sourceLabel":"扫码","status":0,"statusLabel":"待接单","totalAmount":23,"payAmount":23,"createdAt":"2026-12-04T10:22:56"}
今天区间: total=4，本页=4 行
status=3（已结账）: total=0
pageNum=0: HTTP 400 code=4001 message=页码至少为 1
店长（manager01）: total=7，本页 7 行
店长传 storeId=2: HTTP 403 code=403 message=无权访问其他门店的数据
店长可见订单号样本: S001202612040004 S001202612040003 S001202612040002
详情字段: acceptedAt,createdAt,discountAmount,guestCount,id,items,orderNo,payAmount,readyAt,remark,settledAt,source,sourceLabel,status,statusLabel,storeId,tableNo,totalAmount
详情查不存在的 id: HTTP 404 code=404 message=订单不存在
他店对照单 S002202612040003，门店 2，主键 24
1 号店店长查 2 号店订单: HTTP 403 code=403 message=无权访问其他门店的数据
店长导出他店（有单门店）: HTTP 403
Content-Type: text/csv;charset=UTF-8
Content-Disposition: attachment; filename="orders-all.csv"
前 3 字节: 0xef bb bf（UTF-8 BOM）
表头: "订单号","桌台","来源","金额","状态","下单时间"
首行: "S001202612040004","A02","扫码","23.00","待接单","2026-12-04 10:22:56"
数据行数: 7，与列表 total 7 对比：一致
历史区间导出（2020-01-01~02）: 0 行数据（只应有表头）
店长导出他店: HTTP 403，响应类型 application/json
```

## 3. 检查项汇总（48 条，0 失败）

脚本 `docs/evidence/scripts/i07-order-check.mjs` 的汇总输出，逐行原样（完整日志 `docs/evidence/i07-run.txt`）：

```
PASS  后台登录 — admin 取到令牌
PASS  顾客查询字段完整且时间为 null — statusLabel=待接单 items=2 三个流转时间均为 null
PASS  顾客查询不外泄内部字段 — 无 id/storeId/tableId/idempotentKey
PASS  越权/不存在统一 4001「订单不存在」— 同店他桌令牌 — HTTP 400 code 4001
PASS  越权/不存在统一 4001「订单不存在」— 他店令牌 — HTTP 400 code 4001
PASS  越权/不存在统一 4001「订单不存在」— 本桌令牌 + 不存在的订单号 — HTTP 400 code 4001
PASS  无令牌 401 — HTTP 401
PASS  员工令牌 403 — HTTP 403
PASS  顾客端不接受 storeId 参数 — HTTP 400 code 4001
PASS  列表默认每页 20 且返回 total — pageSize=20 total=7
PASS  列表按 created_at 倒序 — 相邻行时间递减
PASS  列表行含 id（供详情）与标签字段 — id=23 sourceLabel=扫码 statusLabel=待接单
PASS  列表命中本轮新单 — 首行=S001202612040004
PASS  日期与状态筛选生效 — 今天 4 条且都属今天；status=0 4 条全为待接单；status=3 0 条
PASS  参数边界 4001 — 总部缺 storeId — HTTP 400 code 4001
PASS  参数边界 4001 — status=6 非法 — HTTP 400 code 4001
PASS  参数边界 4001 — dateFrom 晚于 dateTo — HTTP 400 code 4001
PASS  参数边界 4001 — pageSize=101 超上限 — HTTP 400 code 4001
PASS  参数边界 4001 — pageNum=0 — HTTP 400 code 4001
PASS  后台无令牌 401 — HTTP 401
PASS  店长传他店 storeId → 403 — HTTP 403
PASS  店长列表只返回本店数据 — 店长 total=7，2 号店 total=2，本店单号不跨店
PASS  详情含明细、备注与归属字段，且不含门店名 — storeId=1 items=2
PASS  详情不存在 404 — HTTP 404
PASS  店长查他店订单详情 403 — HTTP 403 message=无权访问其他门店的数据
PASS  店长导出他店 403 — HTTP 403
PASS  导出带 UTF-8 BOM — 0xef bb bf
PASS  导出 Content-Type 为 text/csv;charset=UTF-8 — text/csv;charset=UTF-8
PASS  导出为附件下载且文件名 ASCII — attachment; filename="orders-all.csv"
PASS  表头六列与页面逐列一致 — "订单号","桌台","来源","金额","状态","下单时间"
PASS  导出行数与列表 total 一致 — 7 vs 7
PASS  导出筛选与列表一致（空区间只剩表头） — 0 行数据
PASS  导出同样受门店范围与鉴权约束 — HTTP 403
PASS  导出不可匿名访问 — HTTP 401
PASS  管理端订单列表可打开 — 渲染 4 行
PASS  列表含本轮新单 — 页面可见 S001202612040004
PASS  分页总数展示正常 — Total 4
PASS  详情抽屉打开并显示订单号与明细 — 点击=clicked，抽屉字符数=216
PASS  详情抽屉不出现状态流转按钮 — 抽屉内按钮：（无）
PASS  浏览器下载的 CSV 带 BOM 且列头一致 — 375 字节，首行表头与接口一致
PASS  下载文件不是空文件 — 数据 4 行
PASS  进度页时间轴渲染四个节点 — 下单/接单/出餐/结账
PASS  点亮节点都有真实时间（不臆造） — 1 个已到达：下单
PASS  未到达节点显示「待到达」 — 接单/出餐/结账
PASS  明细与金额回显 — 明细 2 行，页面含「合计」
PASS  状态标签与接口一致 — 页面「待接单」
PASS  在页期间每 5 秒轮询 — 11 秒内 2 次
PASS  离页后轮询立即停止（onHide/onUnload 生效） — 12 秒内新增 0 次
检查项 48 条，失败 0 条
结果 PASS
```

## 4. 浏览器实测与轮询证据

Edge headless + CDP（1440×900 管理端、390×844@2 顾客端），脚本已入库留存，零新增依赖。

```powershell
# 三阶段一起跑（HTTP + 管理端 + 顾客端），本轮自建订单 S001202612040004
$env:QR_SIGN_SECRET=<与后端一致的密钥>
node docs/evidence/scripts/i07-order-check.mjs

# 改库模拟接单后复跑，验证状态同步与时间轴点亮；--tag 让截图带后缀，不覆盖上一轮同名图
node docs/evidence/scripts/i07-order-check.mjs --only admin    --order-no S001202612040004 --tag after-cooking --expect-status-label 制作中
node docs/evidence/scripts/i07-order-check.mjs --only customer --order-no S001202612040004 --tag after-cooking --expect-status-label 制作中

# 把上一轮留下的 S001202612040001 改成已取消（终态 4），验证轮询自己停下
node docs/evidence/scripts/i07-order-check.mjs --only customer --order-no S001202612040001 --tag cancelled --expect-status-label 已取消
```

截图（`docs/evidence/shots-i07/`，9 张）：

| 文件 | 内容 |
| --- | --- |
| `i07-admin-01-list.png` | 管理端订单列表：筛选栏（门店/日期/状态）、六列数据、分页 |
| `i07-admin-02-detail.png` | 详情抽屉：订单信息 + 明细表 + 合计/优惠/应收，无任何状态流转按钮 |
| `i07-admin-03-exported.png` | 点击「导出 CSV」并成功落盘后的页面状态 |
| `i07-customer-01-timeline.png` | 顾客端进度页：状态待接单，仅「下单」节点点亮，其余灰显「待到达」 |
| `i07-admin-01-list-after-cooking.png` | SQL 接单后列表标签变为「制作中」 |
| `i07-admin-02-detail-after-cooking.png` | SQL 接单后详情：接单时间已回填，出餐/结账仍为「—」 |
| `i07-admin-03-exported-after-cooking.png` | 接单后再次导出，状态列同步为「制作中」 |
| `i07-customer-02-timeline-after-cooking.png` | 接单后时间轴两个节点点亮（下单/接单），出餐与结账待到达 |
| `i07-customer-02-timeline-cancelled.png` | 已取消（终态）：标签「已取消」，仅「下单」节点亮（schema 无 cancelled_at，不臆造时间），轮询已停 |

复跑阶段汇总（同样摘自 `docs/evidence/i07-run.txt`）：

```
# --only admin（SQL 接单后）
PASS  后台登录 — admin 取到令牌
PASS  管理端订单列表可打开 — 渲染 4 行
PASS  列表含本轮新单 — 页面可见 S001202612040004
PASS  分页总数展示正常 — Total 4
PASS  管理端列表状态标签与库内同步（期望「制作中」） — 页面可见该标签
PASS  详情抽屉打开并显示订单号与明细 — 点击=clicked，抽屉字符数=234
PASS  详情抽屉不出现状态流转按钮 — 抽屉内按钮：（无）
PASS  详情抽屉状态标签与库内同步（期望「制作中」） — 抽屉可见该标签
PASS  详情抽屉接单时间已回填 — 订单号 S001202612040004 桌台 A02 来源 扫码 状态 制作中 下单时间 2026-12-04 10:22:56 接单时间 2026-12-04 10:23:33 出餐时间 — 结账时间 — 就餐人数 1 整单备注 I-0
PASS  浏览器下载的 CSV 带 BOM 且列头一致 — 375 字节，首行表头与接口一致
PASS  下载文件不是空文件 — 数据 4 行

# --only customer（SQL 接单后）
PASS  后台登录 — admin 取到令牌
PASS  进度页时间轴渲染四个节点 — 下单/接单/出餐/结账
PASS  点亮节点都有真实时间（不臆造） — 2 个已到达：下单/接单
PASS  未到达节点显示「待到达」 — 出餐/结账
PASS  明细与金额回显 — 明细 2 行，页面含「合计」
PASS  状态标签与库内一致（期望「制作中」） — 页面「制作中」
PASS  在页期间每 5 秒轮询 — 11 秒内 2 次
PASS  离页后轮询立即停止（onHide/onUnload 生效） — 12 秒内新增 0 次

# --only customer（已取消，终态）
PASS  后台登录 — admin 取到令牌
PASS  进度页时间轴渲染四个节点 — 下单/接单/出餐/结账
PASS  点亮节点都有真实时间（不臆造） — 1 个已到达：下单
PASS  未到达节点显示「待到达」 — 接单/出餐/结账
PASS  明细与金额回显 — 明细 2 行，页面含「合计」
PASS  状态标签与库内一致（期望「已取消」） — 页面「已取消」
PASS  终态自动停止轮询（status=4 已取消） — 11 秒内新增 0 次
PASS  离页后轮询立即停止（onHide/onUnload 生效） — 12 秒内新增 0 次
```

轮询证据靠 CDP 的 `Network.requestWillBeSent` 计数 `/api/customer/order/` 请求，不是肉眼看（逐行取自日志）：

```
页面停留 11 秒内订单查询请求 2 次（基线 1，status=0/待接单）
离页后 12 秒内订单查询请求 0 次
```

导出下载证据：`Browser.setDownloadBehavior` 指定临时目录 → 点导出 → 轮询到 CSV 落盘 → 校验前 3 字节 BOM 与表头，
证明导出走的是带 `Authorization` 的 axios 请求而不是匿名直链。

## 5. 状态同步验证（验收 1）

本轮没有状态流转接口（接单属 I-09），用 SQL 模拟 I-09 与 I-12 的写入结果，再复跑三类查询。

### 5.1 接单（0 → 1）

```sql
UPDATE catering_order_dev.biz_order SET status = 1, accepted_at = NOW() WHERE order_no = 'S001202612040004';
```

```
order_no         status  accepted_at          ready_at  settled_at
S001202612040004      1   2026-12-04 10:23:33  NULL      NULL

顾客查询：statusLabel=制作中，acceptedAt 已回显，readyAt/settledAt 仍为 null
管理端列表与详情：标签「制作中」，接单时间 10:23:33，出餐/结账显示「—」
顾客进度页：时间轴「下单 + 接单」两个节点点亮，出餐与结账显示「待到达」
```

### 5.2 终态（4 已取消）与轮询停止

```sql
UPDATE catering_order_dev.biz_order SET status = 4 WHERE order_no = 'S001202612040001';
```

该单三个流转时间全为 NULL（schema 里没有 `cancelled_at`），页面只点亮「下单」，其余三个节点灰显「待到达」；
轮询在首个请求拿到终态后立即停下（下面三行原样取自日志）：

```
页面停留 11 秒内订单查询请求 0 次（基线 1，status=4/已取消，终态）
✔ 终态自动停止轮询（status=4 已取消） — 11 秒内新增 0 次
离页后 12 秒内订单查询请求 0 次
```

## 6. dev 库现场（本轮产生，未清理）

排查时重新 `SELECT` 一次（`mysql --table` 原始输出，未改写）：

```
+------------------+----------+----------+--------+------------+---------------------+---------------------+----------+------------+----------------------+
| order_no         | store_id | table_id | status | pay_amount | created_at          | accepted_at         | ready_at | settled_at | remark               |
+------------------+----------+----------+--------+------------+---------------------+---------------------+----------+------------+----------------------+
| S001202612030003 |        1 |        1 |      0 |      30.00 | 2026-12-03 21:42:10 | NULL                | NULL     | NULL       |                      |
| S001202612030004 |        1 |        1 |      0 |      30.00 | 2026-12-03 22:37:03 | NULL                | NULL     | NULL       |                      |
| S001202612030005 |        1 |        1 |      0 |      32.00 | 2026-12-03 22:54:34 | NULL                | NULL     | NULL       |                      |
| S001202612040001 |        1 |        2 |      4 |      23.00 | 2026-12-04 09:21:03 | NULL                | NULL     | NULL       | I-07 查询实测单      |
| S001202612040002 |        1 |        2 |      1 |      23.00 | 2026-12-04 09:22:32 | 2026-12-04 09:23:41 | NULL     | NULL       | I-07 查询实测单      |
| S002202612040001 |        2 |        3 |      0 |      34.00 | 2026-12-04 09:22:33 | NULL                | NULL     | NULL       | I-07 他店对照单      |
| S001202612040003 |        1 |        2 |      1 |      23.00 | 2026-12-04 09:35:38 | 2026-12-04 09:36:16 | NULL     | NULL       | I-07 查询实测单      |
| S002202612040002 |        2 |        3 |      0 |      34.00 | 2026-12-04 09:35:38 | NULL                | NULL     | NULL       | I-07 他店对照单      |
| S001202612040004 |        1 |        2 |      1 |      23.00 | 2026-12-04 10:22:56 | 2026-12-04 10:23:33 | NULL     | NULL       | I-07 查询实测单      |
| S002202612040003 |        2 |        3 |      0 |      34.00 | 2026-12-04 10:22:57 | NULL                | NULL     | NULL       | I-07 他店对照单      |
+------------------+----------+----------+--------+------------+---------------------+---------------------+----------+------------+----------------------+
+----+----------+----------+--------+
| id | store_id | table_no | status |
+----+----------+----------+--------+
|  1 |        1 | A01      |      2 |
|  2 |        1 | A02      |      2 |
|  3 |        2 | B01      |      2 |
+----+----------+----------+--------+
+----------+----------+-------+
| store_id | sku_name | stock |
+----------+----------+-------+
|        1 | 中辣     |    48 |
|        1 | 微辣     |    48 |
|        1 | 特辣     |    50 |
|        1 | 默认     |    20 |
|        1 | 默认     |     0 |
|        1 | 默认     |    75 |
|        1 | 大份     |    28 |
|        1 | 小份     |    36 |
|        2 | 标准     |    25 |
|        2 | 标准     |    27 |
|        2 | 标准     |    97 |
+----------+----------+-------+
```

说明：

- `S001202612040004` 是本轮全绿那一轮（48 项，10:23）脚本自己下的单，也是截图与复跑用的靶单；`S001202612040001` / `0002` / `0003` 是前面几轮留下的同构单。
- `S002202612040001` / `002` / `003` 是故意开在 2 号店的他店对照单，专用于验证店长跨店访 403，不能删（删了那两条断言就失去取数）。
- `S001202612040004` 的 `status=1 / accepted_at` 与 `S001202612040001` 的 `status=4` 都是第 5 节的 SQL 写的，本轮接口不写任何状态。
- 上一轮 I-06 保留的 `S001202612030003` / `0004` / `0005` 三张 A01 待接单仍在库内（`0004` 仍是留给后续迭代的待接单）。
- 库存：本轮接口全程只读，表中数值变化全部来自四轮实测下单的条件扣减（本店单每行 1 份：扬州炒饭小份 + 凉拌黄瓜默认；他店对照单：黑椒牛柳 + 酸梅汤），与 `order_item` 对得上；I-06 记录的中辣 48 / 微辣 48 / 特辣 50 / 大份 28 本轮未触碰。
- `S001202612040001` 虽被 SQL 改成终态 4，库存却不回补——回补只在下单事务回滚时发生（I-06 口径），取消回补属 I-12。
- 桌台 A01=A02=B01=2（已下单），与下单链路写入一致，本轮查询不改桌台。

## 7. 未覆盖 / 已知限制

- **导出 1 万行截断路径未做自动化验证**：需要 10001 行数据，代价过高。逻辑由「先 `selectCount` 再 `LIMIT 10000`」保证，
  超出时 `log.warn` 一条并仍返回文件；本轮用 0 行（空区间）/ 1 行（契约测试里的逗号转义单）/ 7 行（dev 当前存量）三档验证了列序、BOM、转义与筛选一致性。
- **管理端 Element Plus 未配置中文 locale**（既有现象，非本轮引入）：分页内置文案是 `Total N` 而非「共 N 条」，
  I-03 起的门店/桌台/菜品页同样如此（本轮日志里是「分页总数展示正常 — Total 4」）。已记入交接卡遗留项，建议单独一轮在 `main.ts` 统一配 `zh-cn`。
- **时间轴是轮询而非推送**：WebSocket 属 I-08；间隔常量集中在页面顶部，I-08 一并删除。
- **订单号仍可预测**：单号是「门店码+日期+序号」，三重校验把可见范围收到本桌；I-12 起可评估一次性查询凭证。
- **详情用内部主键**：列表行因此多带一个 `id`（仅后台返回，顾客端响应无 id）。

## 8. 本轮改动清单

后端新增：`common/OrderStatus`、`common/OrderItemStatus`、`common/OrderSource`、
`dto/CustomerOrderDetailVO`、`dto/AdminOrderRowVO`、`dto/AdminOrderDetailVO`、`dto/OrderItemVO`、
`service/CustomerOrderQueryService`、`service/AdminOrderQueryService`、`controller/OrderController`、`src/test/java/com/catering/OrderQueryTest`。

后端改动：`security/PermissionCode`（新增 `ORDER_VIEW_CODE` 常量）、
`controller/CustomerOrderController`（**仅新增 GET 方法**；POST 下单与 `OrderService` / `CustomerOrderService` 零改动）。

管理端新增：`src/constants/orderStatus.ts`、`src/api/order.ts`、`src/views/admin/OrderList.vue`。
管理端改动：`src/api/http.ts`（blob 透传 + Blob 错误体还原）、`src/router/index.ts`、`src/router/menus.ts`。

顾客端新增：`src/constants/orderStatus.ts`、`src/pages/order-status/order-status.vue`。
顾客端改动：`src/api/customer.ts`（`fetchOrder` 与类型）、`src/pages.json`（注册页面并开下拉刷新）、
`src/pages/order-confirm/order-confirm.vue`（成功页新增「查看订单进度」；状态标签改由常量映射，不再写死中文）。

未改动：`sql/schema.sql`、`pom.xml`（无新依赖）、I-06 下单链路的两个服务。
