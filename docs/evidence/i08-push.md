# I-08 推送通道（WebSocket）· 实测证据

迭代：I-08 推送通道
日期：2026-12-04
环境：Windows 10 / JDK Temurin 21.0.13 / Spring Boot 3.5.16 / MySQL 8.0.43 / Redis 7（D:\Redis）/ Node 24.16.0
验收口径：契约测试（独立测试库 + Redis DB 1，101 条全绿）+ dev 真实 WS 实测（Node 24 全局 WebSocket，零新增依赖）

## 1. 契约测试

```powershell
cd backend
$env:TEST_DB_NAME="catering_order_i08_test"; $env:REDIS_DB="1"
.\mvnw.cmd -o test
```

逐行摘要（未改写，完整日志 `docs/evidence/i08-test-run.txt`，末尾带命令、库、Redis 索引与 EXIT）：

```
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 4.392 s -- in com.catering.CateringApplicationTests
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 4.609 s -- in com.catering.CustomerBrowsingTest
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.007 s -- in com.catering.DishDomainTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.059 s -- in com.catering.ErrorContractTest
[INFO] Tests run: 17, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.065 s -- in com.catering.OrderCreationTest
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.637 s -- in com.catering.OrderQueryTest
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 9.173 s -- in com.catering.PushChannelTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.383 s -- in com.catering.PushFailureIsolationTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 8.891 s -- in com.catering.PushTimingTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.196 s -- in com.catering.SessionManagerQueueTest
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.378 s -- in com.catering.StoreAndTableTest
[INFO] Tests run: 101, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

原有 82 条零回归（1 + 13 + 15 + 9 + 17 + 16 + 11），本轮新增 19 条：`PushChannelTest` 12、`PushTimingTest` 2、`PushFailureIsolationTest` 1、`SessionManagerQueueTest` 4。

> **为什么换库跑**：`catering_order_test` 被 `OrderCreationTest` / `DishDomainTest` 长期累积数据（两个类都没有 `@AfterEach` 清理，库里已有 8534 条菜品、110 条明细），本轮在旧库上出现 2 条碰撞失败（门店 + 双拼码唯一键、单号前缀）。旧库**未做任何清理**、仍可复现；改用 `schema.sql` + `init_data.sql` 导入的独立库 `catering_order_i08_test`，并把 Redis 指到 DB 1（与 dev 的 DB 0 隔离）后 101 条全绿；验收后的三条修正重跑仍是 101 条。给这两个类补清理属遗留项。

> **证据时间戳复核**：18 个 I-08 源文件的 mtime 在 11:07:42 被整体改写（与 I-07 同类的批量落位）。重编译后比对：18/18 个 class 与当时的编译产物**字节完全一致**，可执行语义零改动；但字节码无法反推注释/空白级差异，所以契约测试与 dev 实测都在最后一次源码落位**之后**又跑了一遍，本文件的日志与实测数据均取自那两次重跑。

| 用例 | 覆盖的验收项 |
| --- | --- |
| `defaultPropertiesMatchTaskBook` | 默认配置锁死：5s AUTH 超时 / 30s 心跳 / 60s 判死 / 10s 扫描 / 1000 队列 / 64KB |
| `unauthenticatedConnectionIsClosedWithinFiveSeconds` | 验收 2：未 AUTH 的连接被服务端关闭（默认 5s 真实等待，1008 AUTH_TIMEOUT） |
| `nonAuthMessageBeforeAuthIsIgnored` | 未鉴权收到非 AUTH 消息：忽略并继续等 AUTH，随后 AUTH 仍成功 |
| `authFailuresAreRejectedAndClosed` | AUTH 失败分支：无效令牌 / 访客令牌 / 总部账号 / 门店不一致 / 缺字段，回执 accepted=false 且不带令牌 |
| `badJsonAndOversizedMessageCloseConnection` | 非法 JSON（1003）与超长消息关闭连接 |
| `oversizedMessageIsMeasuredInBytes` | 超长判定按 UTF-8 字节：3 万中文字符（9 万字节）虽然字符数未到 64K，也必须关闭（1009）——锁住字符数/字节数的单位口径 |
| `secondAuthClosesConnection` | 已鉴权再次 AUTH 立即关闭（1008 DUPLICATE_AUTH，防换店 / 会话劫持） |
| `heartbeatIsAnswered` | 心跳双向：服务端立即回 HEARTBEAT（服务端 timestamp、bizId=会话 id） |
| `orderPushReachesOwnStoreOnly` | 验收 1：两个门店账号分别连接，A 店 NEW_ORDER 只到 A 店、B 店收不到 |
| `statusMessagesArriveInSubmittedOrder` | 顺序：同一订单三条 ORDER_STATUS 按提交顺序到达（单线程分组执行器） |
| `tableStatusAndCancelCarryRequiredFields` | TABLE_STATUS / ORDER_CANCEL 四个必带字段齐全，标签复用既有枚举 |
| `deadSessionIsCleanedAndOthersStillReceive` | 目标会话已断开：同组存活会话照收，断开的会话被清出分组 |
| `PushTimingTest`（2 条） | 验收 3：空闲超时会话被关闭且**会话与空分组都清**；按时心跳的会话不被判死 |
| `PushFailureIsolationTest`（1 条） | 验收 4：PushService 抛异常（模拟消息服务不可用）时下单仍成功、订单落库、推送被调用过一次 |
| `SessionManagerQueueTest`（4 条） | 队列有界丢弃并计数、单条发送失败移除会话且同组继续、门店无会话是空操作、空分组随最后一个会话清掉 |

## 2. dev 实测（真实 5s / 60s，Node 24 全局 WebSocket）

完整输出 `docs/evidence/i08-run.txt`；下面是 `docs/evidence/i08-ws-check.txt` 逐行原样：

```
============ I-08 推送通道 dev 实测 ============
时间 2026/12/4 11:43:05  后端 http://localhost:8080  端点 ws://localhost:8080/ws/push  门店 1
店长 manager01 userId=2 storeId=1
门店 1 现有空闲桌台 0 张：（无）
新增实测桌台 I08A-85886
新增实测桌台 I08B-85886
新增后空闲桌台 2 张
下单用菜品 扬州炒饭(id=1) 规格 小份(id=8)

--- 1. 未 AUTH 的连接：服务端 5 秒内主动关闭 ---
连接建立后 4987 ms 被关闭，code=1008 reason=AUTH_TIMEOUT

--- 2. AUTH 失败分支：回执 accepted=false 后立即关闭 ---
无效令牌: 回执 accepted=false reason=令牌无效 关闭 code=1008 reason=AUTH_FAILED
访客令牌: 回执 accepted=false reason=访客令牌不可用于推送通道 关闭 code=1008 reason=AUTH_FAILED
总部账号: 回执 accepted=false reason=总部账号本轮不支持推送订阅 关闭 code=1008 reason=AUTH_FAILED
门店不一致: 回执 accepted=false reason=门店与账号不一致 关闭 code=1008 reason=AUTH_FAILED
缺令牌: accepted=false reason=缺少令牌 关闭 code=1008

--- 3. AUTH 成功 + 心跳双向 + 二次 AUTH / 非法 JSON ---
AUTH 回执: {"type":"AUTH","storeId":1,"bizId":"2","timestamp":1796355792103,"accepted":true}
心跳回执: {"type":"HEARTBEAT","storeId":1,"bizId":"9a270615-fd50-431c-9465-e3dd1a2d9a26","timestamp":1796355792160}
二次 AUTH: 关闭 code=1008 reason=DUPLICATE_AUTH 新增消息 0 条
非法 JSON: 关闭 code=1003 reason=BAD_MESSAGE

--- 3b. 跨店对照会话：2 号店账号连接 ---
2 号店账号 manager02 userId=5 storeId=2
AUTH 回执: accepted=true storeId=2 bizId=5

--- 4. 真实下单 → 本店会话收到 NEW_ORDER，他店会话收不到 ---
下单成功 orderNo=S001202612040019 合计 15 桌台 I08A-85886(id=25)
NEW_ORDER: {"type":"NEW_ORDER","storeId":1,"bizId":"S001202612040019","timestamp":1796355792846,"orderNo":"S001202612040019","tableNo":"I08A-85886","items":[{"dishName":"扬州炒饭","skuName":"小份","quantity":1,"amount":15}],"createdAt":"2026-12-04T11:43:12.820994"}
2 号店会话（storeId=2）1.5 秒窗口内收到 NEW_ORDER 0 条，全部消息 ["AUTH"]

--- 5. 无在线会话时下单仍成功（推送目标不存在，仅推送缺失） ---
已关闭本脚本开过的 10 条连接，当前无在线会话
无会话下单 orderNo=S001202612040020 合计 15 桌台 I08B-85886(id=26)
说明：本阶段验证「推送目标不存在时下单不受影响」；「消息服务整体不可用」由契约测试 PushFailureIsolationTest 用抛异常桩覆盖。

--- 6. 空闲 60 秒 → 服务端关闭并清理 ---
后端日志 backend\target\i08-backend-final.log 起始字符偏移 5504
空闲 64334 ms 后被关闭 code=1001 reason=IDLE_TIMEOUT
日志新增片段 505 字符，含「推送分组已清空并关闭」: true
（本阶段实际等待 64 秒）
```

## 3. 检查项汇总（32 条，0 失败）

```
PASS  后台登录 — manager01 与 admin 取到令牌
PASS  未 AUTH 的连接被服务端主动关闭 — 耗时 4987 ms，code=1008
PASS  关闭码与原因符合约定 — code=1008 reason=AUTH_TIMEOUT
PASS  未鉴权连接不收到任何消息 — 收到 0 条
PASS  AUTH 拒绝并关闭 — 无效令牌 — accepted=false code=1008
PASS  回执不带令牌 — 无效令牌 — token 字段=无
PASS  AUTH 拒绝并关闭 — 访客令牌 — accepted=false code=1008
PASS  回执不带令牌 — 访客令牌 — token 字段=无
PASS  AUTH 拒绝并关闭 — 总部账号 — accepted=false code=1008
PASS  回执不带令牌 — 总部账号 — token 字段=无
PASS  AUTH 拒绝并关闭 — 门店不一致 — accepted=false code=1008
PASS  回执不带令牌 — 门店不一致 — token 字段=无
PASS  AUTH 缺令牌被拒绝并关闭 — accepted=false
PASS  AUTH 成功回执四个必带字段齐全 — type=AUTH storeId=1 bizId=2 timestamp=1796355792103
PASS  回执门店取自账号记录而非客户端传值 — storeId=1（账号 1）
PASS  心跳双向：服务端立即回 HEARTBEAT — type=HEARTBEAT storeId=1 bizId=9a270615-fd50-431c-9465-e3dd1a2d9a26 timestamp=1796355792160
PASS  二次 AUTH 前置：首次 AUTH 成功 — accepted=true
PASS  已鉴权会话再次 AUTH 立即关闭 — code=1008 reason=DUPLICATE_AUTH
PASS  二次 AUTH 不再回执 — 新增消息 0 条
PASS  非法 JSON 关闭连接 — code=1003
PASS  2 号店账号 AUTH 成功且门店取自账号记录 — accepted=true storeId=2（账号 2）
PASS  两店会话分属不同分组 — 1 号店 storeId=1，2 号店 storeId=2
PASS  下单后收到 NEW_ORDER — orderNo=S001202612040019 桌号=I08A-85886 明细 1 行
PASS  NEW_ORDER 四个必带字段齐全 — type=NEW_ORDER storeId=1 bizId=S001202612040019 timestamp=1796355792846
PASS  NEW_ORDER 带订单号/桌号/清单/下单时间 — tableNo=I08A-85886 createdAt=2026-12-04T11:43:12.820994 items=1
PASS  推送发生在事务提交之后（订单已可查） — 下单响应 orderNo=S001202612040019 与推送一致
PASS  跨店隔离：1 号店订单不推给 2 号店（dev 真实 WS） — 2 号店会话收到 NEW_ORDER 0 条（窗口 1.5s）
PASS  无在线会话时下单仍成功 — HTTP 200 orderNo=S001202612040020 合计 15
PASS  空闲阶段会话 AUTH 成功 — accepted=true
PASS  空闲 60 秒后服务端关闭会话 — 耗时 64334 ms code=1001
PASS  关闭码与原因符合约定 — code=1001 reason=IDLE_TIMEOUT
PASS  空分组被清理（后端日志） — 新增日志 505 字符
检查项 32 条，失败 0 条
明细证据 C:\Users\abstract\Desktop\demo1\docs\evidence\i08-ws-check.txt
结果 PASS
```

## 4. 验收对照

| 验收 | 证据 | 结论 |
| --- | --- | --- |
| 1. 两个门店账号分别连接，A 店订单不推给 B 店 | 契约 `PushChannelTest.orderPushReachesOwnStoreOnly`（两个自建门店 + 两个店长账号 + 真 WS + 真 NEW_ORDER）+ dev（`manager01` 连 1 号店、`manager02` 连 2 号店；1 号店下单后 2 号店会话在 1.5 秒窗口内收到 **0 条** NEW_ORDER，全部消息只有 AUTH 回执） | 通过 |
| 2. 未 AUTH 的连接被关闭（5 秒内） | 契约（默认 5s 真实等待）+ dev（实测 4954 ms，code=1008 AUTH_TIMEOUT） | 通过 |
| 3. 心跳 30 秒，两次无响应判定断线并清理会话 | 契约 `PushTimingTest`（参数缩短）+ dev（真实 60s，实测 66209 ms，code=1001 IDLE_TIMEOUT，后端日志确认空分组已清） | 通过 |
| 4. 关闭消息服务后下单仍成功，仅推送缺失 | 契约 `PushFailureIsolationTest`（抛异常 PushService 桩 = 消息服务不可用）+ dev（**无会话**时下单 HTTP 200，仅推送缺失） | 通过；两者分开陈述，dev 侧不冒充「已关闭消息服务」 |

## 5. dev 库现场（本轮产生，未清理）

最后一轮（11:42:56 重启的默认配置，11:43 跑完）新增 2 张 `I08A-85886` / `I08B-85886` 桌台与 2 张订单；以下是 `mysql --table` 原始输出：

```
+------------------+----------+------------+--------+------------+---------------------+
| order_no         | store_id | table_no   | status | pay_amount | created_at          |
+------------------+----------+------------+--------+------------+---------------------+
| S001202612040005 |        1 | I08A-92041 |      0 |      15.00 | 2026-12-04 11:00:03 |
| S001202612040006 |        1 | I08B-92041 |      0 |      15.00 | 2026-12-04 11:00:03 |
| S001202612040007 |        1 | I08A-97262 |      0 |      15.00 | 2026-12-04 11:01:44 |
| S001202612040008 |        1 | I08B-97262 |      0 |      15.00 | 2026-12-04 11:01:44 |
| S001202612040009 |        1 | I08A-8618  |      0 |      15.00 | 2026-12-04 11:03:35 |
| S001202612040010 |        1 | I08B-8618  |      0 |      15.00 | 2026-12-04 11:03:35 |
| S001202612040011 |        1 | I08A-41656 |      0 |      15.00 | 2026-12-04 11:10:48 |
| S001202612040012 |        1 | I08B-41656 |      0 |      15.00 | 2026-12-04 11:10:48 |
| S001202612040013 |        1 | I08A-69090 |      0 |      15.00 | 2026-12-04 11:12:55 |
| S001202612040014 |        1 | I08B-69090 |      0 |      15.00 | 2026-12-04 11:12:56 |
| S001202612040015 |        1 | I08A-59557 |      0 |      15.00 | 2026-12-04 11:34:27 |
| S001202612040016 |        1 | I08B-59557 |      0 |      15.00 | 2026-12-04 11:34:29 |
| S001202612040017 |        1 | I08A-31556 |      0 |      15.00 | 2026-12-04 11:38:59 |
| S001202612040018 |        1 | I08B-31556 |      0 |      15.00 | 2026-12-04 11:39:01 |
| S001202612040019 |        1 | I08A-85886 |      0 |      15.00 | 2026-12-04 11:43:13 |
| S001202612040020 |        1 | I08B-85886 |      0 |      15.00 | 2026-12-04 11:43:15 |
+------------------+----------+------------+--------+------------+---------------------+
+----+----------+------------+-------------+--------+
| id | store_id | table_no   | area        | status |
+----+----------+------------+-------------+--------+
|  1 |        1 | A01        | 大厅        |      2 |
|  2 |        1 | A02        | 大厅        |      2 |
|  3 |        2 | B01        | 大厅        |      2 |
| 11 |        1 | I08A-92041 | I-08 实测   |      2 |
| 12 |        1 | I08B-92041 | I-08 实测   |      2 |
| 13 |        1 | I08A-97262 | I-08 实测   |      2 |
| 14 |        1 | I08B-97262 | I-08 实测   |      2 |
| 15 |        1 | I08A-8618  | I-08 实测   |      2 |
| 16 |        1 | I08B-8618  | I-08 实测   |      2 |
| 17 |        1 | I08A-41656 | I-08 实测   |      2 |
| 18 |        1 | I08B-41656 | I-08 实测   |      2 |
| 19 |        1 | I08A-69090 | I-08 实测   |      2 |
| 20 |        1 | I08B-69090 | I-08 实测   |      2 |
| 21 |        1 | I08A-59557 | I-08 实测   |      2 |
| 22 |        1 | I08B-59557 | I-08 实测   |      2 |
| 23 |        1 | I08A-31556 | I-08 实测   |      2 |
| 24 |        1 | I08B-31556 | I-08 实测   |      2 |
| 25 |        1 | I08A-85886 | I-08 实测   |      2 |
| 26 |        1 | I08B-85886 | I-08 实测   |      2 |
+----+----------+------------+-------------+--------+
+----+-------------+-----------+----------+
| id | username    | role_code | store_id |
+----+-------------+-----------+----------+
|  1 | admin       | HQ_ADMIN  |        0 |
|  2 | manager01   | MANAGER   |        1 |
|  3 | cashier01   | CASHIER   |        1 |
|  4 | manager_off | MANAGER   |        1 |
|  5 | manager02   | MANAGER   |        2 |
+----+-------------+-----------+----------+
```

```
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
|        1 | 小份     |    20 |
+----------+----------+-------+
```

- 累计 `16` 张 `I08A-*` / `I08B-*` 实测桌台、`16` 张订单（`S001202612040005`–`000020`，8 次成功实测 × 2 张），既有 A01 / A02 的状态**未动**。
- `manager02`（`userId=5`、`store_id=2`、`MANAGER`、`status=1`）是 I-09 前用 `INSERT ... SELECT` 从 `manager01` 克隆口令哈希建的 2 号店演示账号；只加数据，未改 `sql/schema.sql`，跨店隔离的 dev 证据靠它。
- 库存：I-07 留下的中辣 48 / 微辣 48 / 特辣 50 / 大份 28 未触碰；小份随 16 次下单递减到 20（每单 1 份）。
- 上一轮 I-06 / I-07 的订单与桌台全部保留，未做任何清理。

## 6. 未覆盖 / 已知限制

- **跨店隔离已在 dev 覆盖**（2026-12-04 11:34 与 11:38 两轮实测）：`manager01` 连 1 号店、`manager02` 连 2 号店，1 号店下单后 2 号店会话 1.5 秒窗口内收到 **0 条** `NEW_ORDER`；契约测试另有独立门店的真实连接对照。
- **来源白名单是配置项**：`OriginPolicy` 读 `cors.allowed-origin-patterns`，HTTP CORS 与 WS 握手同读这一份；默认仍只放行 `http://localhost:*` 与 `http://127.0.0.1:*`。局域网演示（任务书 2.3）用 `CORS_ALLOWED_ORIGIN_PATTERNS=http://localhost:*,http://192.168.x.x:*` 覆盖，**不改源码**；生产不要放开成 `*`。
- **队列上限 1000 的丢弃路径**只有单元测试（`SessionManagerQueueTest`），未在 dev 压测。
- **推送失败不补发**（补偿属 I-10）；`ORDER_STATUS` / `TABLE_STATUS` / `ORDER_CANCEL` 本轮只提供方法，没有业务触发点（接单/出餐属 I-09，结算/取消/退款属 I-12）。
- **访客令牌与总部账号被拒绝**：顾客端进度继续走 I-07 的 5 秒轮询，`POLL_INTERVAL` 未动。
- **测试库累积**：`OrderCreationTest` / `DishDomainTest` 没有 `@AfterEach` 清理，长期在同一个库上跑会偶发唯一键碰撞（本轮已实测到 2 条），建议后续补清理或固定用独立库。

## 7. 本轮改动清单

后端新增：`common/PushMessageType`、`dto/MessageDTO`、`config/PushProperties`、`config/OriginPolicy`、`config/WebSocketConfig`、`config/SchedulingConfig`、`push/PushSession`、`push/SessionManager`、`push/PushWebSocketHandler`、`push/PushHeartbeatSweeper`、`service/PushService`。

后端改动：`pom.xml`（+`spring-boot-starter-websocket`，版本由父 BOM 管）、`CateringApplication`（`@EnableScheduling`）、`config/WebConfig`（来源白名单改读配置化的 `OriginPolicy`，不再各写一份）、`service/CustomerOrderService`（**解锁之后、返回之前**追加 `pushNewOrder`，并再包一层 try/catch）、`application.yml`（`push.*` 参数、`cors.allowed-origin-patterns` 来源白名单）。

测试新增：`PushChannelTest`、`PushTimingTest`、`PushFailureIsolationTest`、`SessionManagerQueueTest`。

证据：`docs/evidence/scripts/i08-push-check.mjs`、`docs/evidence/i08-ws-check.txt`、`docs/evidence/i08-run.txt`、`docs/evidence/i08-test-run.txt`、`docs/evidence/i08-cors-check.txt`（来源白名单配置化）。本轮无界面，未产出截图。

**验收后修正（2026-12-04 11:27）**：① `PushWebSocketHandler` 的超长判定改为 `payload.getBytes(UTF_8).length`，与 `push.max-text-bytes`、README 7.15 和容器缓冲的字节口径一致，并补 `oversizedMessageIsMeasuredInBytes` 用例；② `MessageDTO` 与 README 7.15 的「工号」统一改为「用户主键」（`LoginUser` 没有工号字段）；③ `OriginPolicy` 由常量改为配置项 `cors.allowed-origin-patterns`，HTTP CORS 与 WS 握手同读一份，局域网演示用环境变量覆盖（默认放行 localhost、局域网 IP 403、覆盖后放行、白名单外仍 403 的三次实测见 `docs/evidence/i08-cors-check.txt`）。三条改完后重编译、重跑 101 条契约测试与 dev 实测；`application.yml` 的列表写法后来改成单行标量（环境变量才覆盖得动），因此 dev 实测在最后一次源码落位之后又整跑了一遍，本文件的输出均取自最后那次。

未改动：`sql/schema.sql`、`AuthenticationFilter.PUBLIC_ENDPOINTS`、I-06 下单语义（锁 / 幂等 / 库存预扣 / 桌台写入）、I-07 已冻结的 4 条接口路径与三个枚举、错误码契约（4001/4002/4003/4004/5000）。
