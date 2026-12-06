# I-09 后厨看板（KDS）· 实测证据

迭代：I-09 后厨看板
日期：2026-12-04
环境：Windows 10 / JDK Temurin 21.0.13 / Spring Boot 3.5.16 / MySQL 8.0.43 / Redis 7（D:\Redis）/ Node 24.16.0 / Edge headless
验收口径：契约测试（独立库 `catering_order_test_iso`，114 条全绿）+ dev 真实 HTTP + Edge headless CDP 浏览器自动化（零新增依赖）

## 1. 契约测试

```
cd backend
$env:REDIS_DB="1"; .\mvnw.cmd -o test
```

逐行摘要（未改写，完整日志 `docs/evidence/i09-test-run.txt`，末尾带命令、库、起止时间与 EXIT）：

```
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 4.375 s -- in com.catering.CateringApplicationTests
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 4.990 s -- in com.catering.CustomerBrowsingTest
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.271 s -- in com.catering.DishDomainTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.217 s -- in com.catering.ErrorContractTest
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 3.662 s -- in com.catering.KdsOrderTest
[INFO] Tests run: 17, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.491 s -- in com.catering.OrderCreationTest
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.660 s -- in com.catering.OrderQueryTest
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 9.257 s -- in com.catering.PushChannelTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.124 s -- in com.catering.PushFailureIsolationTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 8.539 s -- in com.catering.PushTimingTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.189 s -- in com.catering.SessionManagerQueueTest
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.025 s -- in com.catering.StoreAndTableTest
[INFO] Tests run: 114, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

基线 101 条零回归（82 + I-08 的 19）+ 本轮新增 13 条 `KdsOrderTest` = **114 条，0 失败 0 错误 0 跳过**。

> **前置 b（测试库卫生）本轮一并完成**：`OrderCreationTest` / `DishDomainTest` / `CustomerBrowsingTest` / `StoreAndTableTest` / `PushFailureIsolationTest` 全部补了 `@AfterEach`，按各自造的门店/桌台/菜品/分类前缀精确清理；
> `application-test.yml` 默认库改为 `catering_order_test_iso`（`TEST_DB_NAME` 仍可覆盖）。跑完 114 条后测试库回到初始状态：
> **8 菜品 / 11 规格 / 5 分类 / 2 门店 / 3 桌台 / 0 订单 / 0 操作日志**（旧库 `catering_order_test` 的 8534 条历史残留不动）。

> **红→绿验证（用例真的会抓回归）**：实现写完后 KdsOrderTest 首跑即绿，为了不拿「空断言」当证据，临时把 `KdsOrderService` 条件更新里的
> `.eq(BizOrder::getStatus, from)` 拿掉再跑一次：KdsOrderTest 13 条中 **3 条立刻变红**（`readyOnPendingReturns4004` / `acceptOnReadyReturns4004` / `concurrentAcceptOnlyOneSucceeds`），
> 恢复该条件后重跑全量，114 条重新全绿（本文件第 1 节的数据就是恢复后那一次）。

| 用例 | 覆盖的验收项 |
| --- | --- |
| `acceptThenReadyTransitionsEverything` | 0→1→2 状态、accepted_at/ready_at 写库、明细 0→1→2、两条操作日志、afterCommit 推送各一次 |
| `readyOnPendingReturns4004` | 验收 3：待接单直接出餐 4004，message 带「待接单」，data 为 null，库里不变 |
| `acceptOnReadyReturns4004` | 逆向：已出餐再接单 4004 |
| `concurrentAcceptOnlyOneSucceeds` | 10 线程并发接单，1 次 200、9 次 4004，accepted_at 只写一次 |
| `itemMismatchDoesNotRollbackOrder` | 明细与整单不同步时，明细 0 行不影响整单成功（规则 8） |
| `crossStoreOrderIsForbidden` | 店长操作他店订单 403，库内不变 |
| `hqAccountIsForbidden` | 总部账号列表与接单均 403，message 说明用门店账号 |
| `permissionLevels` | 无令牌 401 / 收银员 403 / 店长 200 |
| `storeIdParameterRejected` | 三个接口带 storeId（本店与他店）一律 4001 |
| `nonNumericIdReturns4001` | 路径 id 非数字实测为 400 + 4001（不靠猜） |
| `missingOrderReturns404` | 订单不存在 404 |
| `listKeepsCrossDayUnfinishedOrders` | 验收口径修正 1：昨天的待接单/制作中仍在、昨天的已出餐不在、今天已出餐在、已结账不在，按 created_at 倒序 |
| `listOnlyOwnStore` | 列表只含本店订单 |

## 2. HTTP 实测（dev 库，后端 8080）

完整输出 `docs/evidence/i09-ws-check.txt`。下面逐行原样：

```

店长 manager01 userId=2 storeId=1

（--reset-seed：已清理上一轮 I09* 桌台的订单并把桌台恢复为空闲，仅限本脚本自己的实测数据）

=============== 1. HTTP 契约检查 ===============

--- 1.1 鉴权与权限 ---
无令牌: HTTP 401 code=401
收银员: HTTP 403 code=403
店长:   HTTP 200

--- 1.2 带 storeId 参数一律 4001（门店只从令牌取）---
列表带 storeId: HTTP 400 code=4001 message=门店由登录令牌决定，不接受 storeId 参数
接单带 storeId: HTTP 400 code=4001 message=门店由登录令牌决定，不接受 storeId 参数
出餐带 storeId: HTTP 400 code=4001 message=门店由登录令牌决定，不接受 storeId 参数

--- 1.3 20 单准备（真实下单，覆盖 0/1/2 三态）---
桌台：I09-01(id=27) I09-02(id=28) I09-03(id=29) I09-04(id=30) I09-05(id=31) I09-06(id=32) I09-07(id=33) I09-08(id=34) I09-09(id=35) I09-10(id=36) I09-11(id=37) I09-12(id=38) I09-13(id=39) I09-14(id=40) I09-15(id=41) I09-16(id=42) I09-17(id=43) I09-18(id=44) I09-19(id=45) I09-20(id=46)
下单用菜品 扬州炒饭(id=1) 规格 大份(id=7) 当前库存 28
已下单 20 张：S001202612040155 … S001202612040174

--- 1.4 待接单直接出餐必须 4004 ---
待接单直接出餐: HTTP 400 code=4004 message=订单当前为「待接单」，不允许出餐

--- 1.5 状态推进（真实 accept / ready）---
状态分布：待接单 6 / 制作中 7 / 已出餐 7

--- 1.6 ORDER_STATUS 推送（验收 2 的「收银端同步」只用推送与后台列表体现）---
WS 收到 ORDER_STATUS 21 条，样本={"type":"ORDER_STATUS","storeId":1,"bizId":"S001202612040174","timestamp":1796369455540,"orderNo":"S001202612040174","oldStatus":1,"oldStatusLabel":"制作中","newStatus":2,"newStatusLabel":"已出餐"}

--- 1.7 顾客端查询与后台订单列表同步 ---
顾客端查询 S001202612040174: status=2 label=已出餐 readyAt=2026-12-04T15:30:55
后台列表 status=2: total=7，找到目标单=true，标签=已出餐

--- 1.8 KDS 列表口径与排序 ---
KDS 列表共 42 张，其中 I09-* 20 张
首行: {"id":194,"orderNo":"S001202612040174","tableNo":"I09-20","status":2,"statusLabel":"已出餐","createdAt":"2026-12-04T15:30:55","acceptedAt":"2026-12-04T15:30:55","readyAt":"2026-12-04T15:30:55","remark":"","items":[{"dishNam
```

## 3. 浏览器实测（Edge headless + CDP，1600×1000）

完整输出 `docs/evidence/i09-browser.txt`。逐行原样：

```

=============== 2. 浏览器实测（Edge headless + CDP）===============
看板已渲染，卡片 42 张
连接状态：已连接（页面渲染后 0ms 内落到已连接）
截图：i09-kds-00-conn.png

--- 2.2 新单两秒上屏 + 提示音 ---
下单响应 1796369456911 → NEW_ORDER 1796369456927（+16ms）→ 卡片出现 1796369457365（+454ms）
提示音计数 0 → 1

--- 2.3 提示音合并窗口（2 秒内不重复）---
合并窗口内再下 3 单，提示音计数 1 → 1
计数区文案：待接单 29 张 · 列表 46 张

--- 2.4 20 单布局（不重叠 / 不溢出 / 无横向滚动）---
卡片 20 张；重叠 0 对；内容横向溢出 0 张；页面 scrollWidth=1585 innerWidth=1600
逐字段字号：桌号 42px（20 个），状态标签 27px（20 个），下单/出餐时间 27px（20 个），菜品行 28px（20 个），明细备注 27px（20 个），整单备注 27px（1 个），操作按钮与出餐文案 27px（20 个）
操作按钮尺寸：370.34375×64
截图：i09-kds-01-20-orders.png

--- 2.5 状态筛选 ---
筛选「待接单」：6 张，标签集合=待接单
筛选「制作中」：7 张，标签集合=制作中
截图：i09-kds-02-filter-cooking.png
筛选「已出餐」：7 张，标签集合=已出餐

--- 2.6 桌号搜索 ---
搜索「I09-03」：1 张，桌号=I09-03
截图：i09-kds-03-search.png

--- 2.7 已出餐 5 分钟归档 ---
已把 S001202612040174 的 ready_at 改为 6 分钟前（状态仍为已出餐）
归档靶单 S001202612040174（readyAt=2026-12-04T15:30:55）
归档后：主区=false 历史区=true
截图：i09-kds-04-archive.png

--- 2.8 连接状态兜底 ---
最终连接状态：已连接
```

截图（`docs/evidence/shots-i09/`，5 张，本轮字号修正后重拍）：

| 文件 | 内容 |
| --- | --- |
| `i09-kds-00-conn.png` | 顶部连接状态「已连接」+ 看板初始渲染 |
| `i09-kds-01-20-orders.png` | 20 张 I09 单同屏（搜索过滤后），卡片无重叠无溢出，字段字号均已 ≥27px |
| `i09-kds-02-filter-cooking.png` | 筛选「制作中」：7 张，标签全为制作中 |
| `i09-kds-03-search.png` | 桌号搜索 `I09-03`：只剩 1 张 |
| `i09-kds-04-archive.png` | 已出餐 6 分钟的单进入下方历史区，主区不再出现 |

## 4. 检查项汇总（45 条，0 失败）

```
PASS  无令牌 401 — HTTP 401
PASS  收银员无 kds:view 403 — HTTP 403
PASS  店长列表 200 — HTTP 200
PASS  storeId 参数 4001 — 列表 — HTTP 400 code 4001
PASS  storeId 参数 4001 — 接单 — HTTP 400 code 4001
PASS  storeId 参数 4001 — 出餐 — HTTP 400 code 4001
PASS  待接单直接出餐 4004 且 message 带「待接单」 — HTTP 400 code 4004 message=订单当前为「待接单」，不允许出餐
PASS  4004 的 data 为 null — data=null
PASS  WS 订阅者 AUTH 成功 — accepted=true storeId=1
PASS  20 单覆盖 0/1/2 三种状态 — 0=6 1=7 2=7
PASS  WS 订阅者收到 ORDER_STATUS（四字段齐全） — 条数=21 bizId=S001202612040174 newStatus=2
PASS  ORDER_STATUS 标签取自后端枚举 — newStatusLabel=已出餐
PASS  顾客端查询同步到「已出餐」 — status=2 label=已出餐
PASS  后台订单列表（I-07）同步到「已出餐」 — orderNo=S001202612040174 label=已出餐
PASS  KDS 列表包含 20 张 I09-* 单 — 数量=20
PASS  列表按 created_at 倒序（新单在顶） — 相邻行时间递减
PASS  卡片字段齐全（桌号/时间/状态标签/明细/备注） — tableNo=I09-20 statusLabel=已出餐 items=1
PASS  卡片不带金额（后厨不关心钱） — payAmount 字段=无
PASS  顶部连接状态落到「已连接」 — 已连接 / 0ms
PASS  下单到 NEW_ORDER 到达 ≤2000ms — 16ms
PASS  下单到卡片上屏 ≤2000ms — 454ms
PASS  卡片确实新增一张 — 42 → 43
PASS  新单触发提示音（首单必响） — chimeCount=1
PASS  窗口内连续到达不重复响 — 1 → 1
PASS  20 张卡片全部渲染 — count=20
PASS  卡片两两不重叠 — overlaps=0 []
PASS  卡片内容无横向溢出 — overflowing=0 []
PASS  页面无横向滚动 — scrollWidth=1585 ≤ innerWidth=1600
PASS  卡片字段都有实例（否则字号量不到） — 无实例：无
PASS  字号 ≥20pt（26.67px）— 桌号 — 42px / 20 个实例
PASS  字号 ≥20pt（26.67px）— 状态标签 — 27px / 20 个实例
PASS  字号 ≥20pt（26.67px）— 下单/出餐时间 — 27px / 20 个实例
PASS  字号 ≥20pt（26.67px）— 菜品行 — 28px / 20 个实例
PASS  字号 ≥20pt（26.67px）— 明细备注 — 27px / 20 个实例
PASS  字号 ≥20pt（26.67px）— 整单备注 — 27px / 1 个实例
PASS  字号 ≥20pt（26.67px）— 操作按钮与出餐文案 — 27px / 20 个实例
PASS  按钮触控目标 ≥44×44 — 370.34375×64
PASS  筛选「待接单」只显示该状态 — count=6 标签全一致=true
PASS  筛选「制作中」只显示该状态 — count=7 标签全一致=true
PASS  筛选「已出餐」只显示该状态 — count=7 标签全一致=true
PASS  三种筛选数量之和等于 20 — 待接单+制作中+已出餐=20
PASS  桌号搜索精确过滤 — count=1 tableNo=I09-03
PASS  已出餐超过 5 分钟移入历史区 — 主区=false 历史区=true
PASS  页面全程保持已连接 — 已连接
PASS  已连接时不显示断线横幅 — banner=false
检查项 45 条，失败 0 条
结果 PASS
```

> 分布：HTTP 阶段 18 条 + 浏览器阶段 27 条。字号断言由「容器 27px」改成
> 「逐 7 个字段 ≥26.6px」并加一条「字段都有实例」前置断言后，浏览器阶段由 20 条变 27 条（+8 条字段/实例断言，-1 条容器断言）。

## 5. 验收对照

| 验收 | 证据 | 结论 |
| --- | --- | --- |
| 1. 新单两秒内出现并置顶，同时播放提示音 | 下单响应 → NEW_ORDER **16ms** → 卡片上屏 **454ms**（两个口径均 ≤2000ms）；`__chimeCount` 0→1（首单必响），随后 3 单在同一 2s 窗口内不重复响；卡片数 42→43 且新单在列表顶部（created_at desc） | 通过 |
| 2. 接单后顾客端与收银端状态同步 | **顾客端**：I-07 轮询接口查到 `status=2 / statusLabel=已出餐 / readyAt` 已回填；**收银端（诚实口径）**：本轮没有收银端页面（I-12），只用「WS 订阅者收到 ORDER_STATUS（21 条，四字段齐全、标签取自 OrderStatus）」+「后台订单列表（I-07）`status=2` 能查到该单」两项体现，不声称收银端页面已同步 | 通过（口径见左） |
| 3. 待接单直接点出餐返回 4004 | HTTP 实测 `待接单直接出餐: HTTP 400 code=4004 message=订单当前为「待接单」，不允许出餐`，data 为 null；契约测试 `readyOnPendingReturns4004` 同断言 | 通过 |
| 4. 连续 20 单不重叠不溢出 | 卡片 20 张；重叠 0 对；内容横向溢出 0 张；页面 scrollWidth=1585 innerWidth=1600；逐字段字号：桌号 42px（20 个），状态标签 27px（20 个），下单/出餐时间 27px（20 个），菜品行 28px（20 个），明细备注 27px（20 个），整单备注 27px（1 个），操作按钮与出餐文案 27px（20 个）；按钮 64px 高 | 通过 |

## 6. dev 库现场（本轮产生，未清理）

I09 系**桌台 24 张** = 20 张验收桌台 `I09-01`…`I09-20` + 4 张上屏/合并桌台 `I09P-01`…`I09P-04`；I09 系**订单 24 张**（一桌一单）。`--reset-seed` 只删本脚本的订单并把桌台复位为空闲，**不删桌台**，脚本按桌号复用（I09-01…I09-20、I09P-01…I09P-04），不会重复新建，因此桌台固定是这 24 张；订单则每轮重跑都会换号。原始输出：

```
+------------------+----------+--------+------------+---------------------+---------------------+---------------------+-----------------------------------------+
| order_no         | table_no | status | pay_amount | created_at          | accepted_at         | ready_at            | remark                                  |
+------------------+----------+--------+------------+---------------------+---------------------+---------------------+-----------------------------------------+
| S001202612040155 | I09-01   |      0 |      18.00 | 2026-12-04 15:30:55 | NULL                | NULL                | 整单备注：不要葱，米饭两碗              |
| S001202612040156 | I09-02   |      0 |      18.00 | 2026-12-04 15:30:55 | NULL                | NULL                |                                         |
| S001202612040157 | I09-03   |      0 |      18.00 | 2026-12-04 15:30:55 | NULL                | NULL                |                                         |
| S001202612040158 | I09-04   |      0 |      18.00 | 2026-12-04 15:30:55 | NULL                | NULL                |                                         |
| S001202612040159 | I09-05   |      0 |      18.00 | 2026-12-04 15:30:55 | NULL                | NULL                |                                         |
| S001202612040160 | I09-06   |      0 |      18.00 | 2026-12-04 15:30:55 | NULL                | NULL                |                                         |
| S001202612040161 | I09-07   |      1 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | NULL                |                                         |
| S001202612040162 | I09-08   |      1 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | NULL                |                                         |
| S001202612040163 | I09-09   |      1 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | NULL                |                                         |
| S001202612040164 | I09-10   |      1 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | NULL                |                                         |
| S001202612040165 | I09-11   |      1 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | NULL                |                                         |
| S001202612040166 | I09-12   |      1 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | NULL                |                                         |
| S001202612040167 | I09-13   |      1 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | NULL                |                                         |
| S001202612040168 | I09-14   |      2 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 |                                         |
| S001202612040169 | I09-15   |      2 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 |                                         |
| S001202612040170 | I09-16   |      2 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 |                                         |
| S001202612040171 | I09-17   |      2 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 |                                         |
| S001202612040172 | I09-18   |      2 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 |                                         |
| S001202612040173 | I09-19   |      2 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 |                                         |
| S001202612040174 | I09-20   |      2 |      18.00 | 2026-12-04 15:30:55 | 2026-12-04 15:30:55 | 2026-12-04 15:25:00 |                                         |
| S001202612040175 | I09P-01  |      0 |      12.00 | 2026-12-04 15:30:57 | NULL                | NULL                |                                         |
| S001202612040176 | I09P-02  |      0 |      12.00 | 2026-12-04 15:30:58 | NULL                | NULL                |                                         |
| S001202612040177 | I09P-03  |      0 |      12.00 | 2026-12-04 15:30:58 | NULL                | NULL                |                                         |
| S001202612040178 | I09P-04  |      0 |      12.00 | 2026-12-04 15:30:58 | NULL                | NULL                |                                         |
+------------------+----------+--------+------------+---------------------+---------------------+---------------------+-----------------------------------------+
+----+----------+----------+--------+
| id | store_id | table_no | status |
+----+----------+----------+--------+
| 27 |        1 | I09-01   |      2 |
| 28 |        1 | I09-02   |      2 |
| 29 |        1 | I09-03   |      2 |
| 30 |        1 | I09-04   |      2 |
| 31 |        1 | I09-05   |      2 |
| 32 |        1 | I09-06   |      2 |
| 33 |        1 | I09-07   |      2 |
| 34 |        1 | I09-08   |      2 |
| 35 |        1 | I09-09   |      2 |
| 36 |        1 | I09-10   |      2 |
| 37 |        1 | I09-11   |      2 |
| 38 |        1 | I09-12   |      2 |
| 39 |        1 | I09-13   |      2 |
| 40 |        1 | I09-14   |      2 |
| 41 |        1 | I09-15   |      2 |
| 42 |        1 | I09-16   |      2 |
| 43 |        1 | I09-17   |      2 |
| 44 |        1 | I09-18   |      2 |
| 45 |        1 | I09-19   |      2 |
| 46 |        1 | I09-20   |      2 |
| 47 |        1 | I09P-01  |      2 |
| 48 |        1 | I09P-02  |      2 |
| 49 |        1 | I09P-03  |      2 |
| 50 |        1 | I09P-04  |      2 |
+----+----------+----------+--------+
+--------------+
| tables_total |
+--------------+
|           24 |
+--------------+
```

库存快照（`mysql --table` 原始输出）：

```
+--------------+----------+-------+
| dish_name    | sku_name | stock |
+--------------+----------+-------+
| 宫保鸡丁     | 中辣     |    24 |
| 宫保鸡丁     | 微辣     |    23 |
| 宫保鸡丁     | 特辣     |    25 |
| 糖醋里脊     | 默认     |    20 |
| 鱼香肉丝     | 默认     |     0 |
| 凉拌黄瓜     | 默认     |    11 |
| 扬州炒饭     | 大份     |     8 |
| 扬州炒饭     | 小份     |    20 |
+--------------+----------+-------+
```

- 20 张验收单覆盖 **0/1/2 三种状态**（6 待接单 / 7 制作中 / 7 已出餐），状态全部由真实 `accept` / `ready` 推进，没有为了凑数改成终态。
- `I09-20` 的 `ready_at` 被脚本用 SQL 改成 6 分钟前，只为触发「5 分钟归档」规则，状态仍是 2（订单号每轮重跑会变，以快照为准）。
- `I09-01` 带整单备注「整单备注：不要葱，米饭两碗」，让卡片的「整单备注」字段有真实实例、字号断言量得到。
- 库存：本轮最后一次复跑 20 张验收单用「扬州炒饭 · 大份」（**28 → 8**），4 张上屏/合并单用「宫保鸡丁 · 中辣」（**28 → 24**）；同一轮的首次复跑用「凉拌黄瓜 · 默认」（31 → 11）与「宫保鸡丁 · 特辣」（29 → 25）；更早的试跑还扣过 **扬州炒饭 · 小份 26 → 20**（-6）。最终数值以本节快照为准。
- 上屏/合并实测用的 4 张桌台前缀是 `I09P-`（与验收桌台 `I09-` 区分，搜索过滤时不干扰 20 张布局断言）。
- 上一轮 I-06 / I-07 / I-08 的订单与桌台全部保留，未清理。

## 7. 未覆盖 / 已知限制

- **列表 200 上限的 warn 未自动化验证**：需要 200+ 张活动订单，代价过高；逻辑是「先 selectCount，超过就 log.warn 并返回最新 200 张」。
- **断线重连的退避序列未在 dev 实测**：脚本全程保持连接，只断言了「已连接」与「已连接时不显示断线横幅」；1/2/4/8/16/30 秒退避与 60 秒判死写在 `pushClient.ts`，没有对应的单元测试（前端无测试框架）。
- **归档是用 SQL 改 ready_at 触发的**：等真实 5 分钟太慢，改的是时间不改状态；规则本身由 `ARCHIVE_AFTER_MS` 常量 + `computed` 分区保证。
- **收银端页面不存在**（I-12）：验收 2 的「收银端同步」只用推送与后台列表体现，已在第 5 节写明。
- **Element Plus 未配中文 locale**（I-07 遗留）：KDS 页面不用分页，不受影响。

## 8. 本轮改动清单

后端新增：`controller/KdsOrderController`、`service/KdsOrderService`、`dto/KdsOrderVO`。
后端改动：`security/PermissionCode`（新增 `KDS_VIEW_CODE`，**未新增权限码**）、`security/StoreScopeInterceptor`（KDS 端（`kds:*`）的门店参数校验下沉到 controller，统一 4001）。
测试新增：`src/test/java/com/catering/KdsOrderTest`（13 条）。
测试改动（前置 b）：`OrderCreationTest`、`DishDomainTest`、`CustomerBrowsingTest`、`StoreAndTableTest`、`PushFailureIsolationTest` 补 `@AfterEach`；`application-test.yml` 默认库改 `catering_order_test_iso`。
前端新增：`src/ws/pushClient.ts`、`src/api/kds.ts`、`src/stores/kds.ts`、`src/components/KdsOrderCard.vue`、`src/constants/kds.ts`；替换占位 `src/views/kds/KdsHome.vue`。
前端改动：`vite.config.ts`（新增 `/ws` proxy，`ws: true`）。

未改动：`sql/schema.sql`、`OrderService`、`AuthenticationFilter.PUBLIC_ENDPOINTS`、I-06 下单语义、I-07 四条路径与三个枚举、I-08 冻结契约、错误码契约、`frontend-customer` 的轮询。

## 9. 验收后修正（字号 / 文档 / 证据补充）

> 本节记录 I-09 验收通过后的 4 条收尾改动，均在**不改变任何冻结契约**的前提下完成。

1. **卡片字段字号**：`.meta`（下单/出餐时间）、`.item-remark`（明细备注）、`.order-remark`（整单备注）由 24px、`.status-pill`（状态标签）由 26px、`.action-done`（出餐文案）由 24px 统一抬到 **27px**（= 20.25pt ≥ 20pt）。字号断言随之从「容器 27px」改为**逐 7 个字段**量 `getComputedStyle(fontSize)` 并断言 ≥26.6px，另加一条「字段都有实例」的前置断言——字段若不在页面上就会被这条挡住，不会静默跳过。
2. **README 测试库段更新**：删掉「`CustomerBrowsingTest` 的 500 条批量用例与 `StoreAndTableTest` 目前仍会留下数据（见 7.16 待确认）」这句过期表述与指向不存在小节的悬空引用，改成五个测试类都已自带 `@AfterEach` 的现状。
3. **类型检查与构建证据**：`docs/evidence/i09-typecheck.txt`，含 `npm run type-check`（`vue-tsc --noEmit`）与 `npm run build`（`vue-tsc -b && vite build`）的命令、工作目录、原始输出与 EXIT，两条均 **EXIT=0**，`KdsHome` 产物 12.55 kB。
4. **dev 现场登记**：I09 系桌台 24 张 = 20 张 `I09-` 验收桌台 + 4 张 `I09P-` 上屏/合并桌台；库存按第 6 节快照登记，含早期试跑的 小份 26 → 20（-6）。

> 复跑时另修了一处**脚本自身的时序缺陷**（不是业务缺陷）：2.1 原断言在页面刚渲染时就读连接状态，WS 握手比 HTTP 列表慢，会偶发读到「重连中」而误红。改为「15 秒内有界等待落到已连接再断言」，并记录实际耗时；2.8 仍保留「页面全程保持已连接」的稳态断言，覆盖范围没有缩小。
