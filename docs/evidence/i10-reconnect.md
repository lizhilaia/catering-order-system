# I-10 断线补偿 · 实测证据

迭代：I-10 断线补偿（增量拉取 + 重连补齐 + 去重 + 断网提示）
日期：2026-12-04
环境：Windows 10 / JDK Temurin 21.0.13 / Spring Boot 3.5.16 / MySQL 8.0.43 / Redis 7 / Node 24.16.0 / Edge headless
验收口径：契约测试（`catering_order_test_iso`，140 条全绿）+ dev 真实 WS / HTTP / 浏览器交互自动化

> 实测脚本本次运行：时间 2026/12/4 19:33:09  阶段 http + ws + browser；后端 http://localhost:8080  管理端 http://localhost:5173  WS 断网 60000ms  浏览器断网 12000ms
> **clean 后全量重编译（2026-12-04 19:46:53–19:47:43）**：日志里主源码是「Compiling 128 source files ... to target\classes」、
> 测试源码 14 个，没有 `Nothing to compile`；`Deadlock` / `Lock wait timeout` / `未捕获异常` 三类日志各 0 条。
>
> 说明：19:42:50 有一批外部触碰——`KdsIncrementalTest.java` 被重写 mtime、`backend/target` 下若干已删临时件被还原。
> 重编译后 `KdsIncrementalTest.class` 与 19:37:06 的旧 class **字节一致**（sha256 `c2b8f255…`，含行号表也一致），
> 即测试源码执行语义未变化；但按「源码必须早于测试日志」的规则，仍以本次 clean 重跑覆盖证据。

## 1. 契约测试

```
cd backend; REDIS_DB=1 .\mvnw.cmd -o clean test
```

```
编译行:
Compiling 128 source files with javac [debug parameters release 17] to target\classes
Compiling 14 source files with javac [debug parameters release 17] to target\test-classes

[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 6.916 s -- in com.catering.AccountManagementTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.589 s -- in com.catering.CateringApplicationTests
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.885 s -- in com.catering.CustomerBrowsingTest
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.931 s -- in com.catering.DishDomainTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.918 s -- in com.catering.ErrorContractTest
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.690 s -- in com.catering.KdsIncrementalTest
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.852 s -- in com.catering.KdsOrderTest
[INFO] Tests run: 17, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.433 s -- in com.catering.OrderCreationTest
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.655 s -- in com.catering.OrderQueryTest
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 9.217 s -- in com.catering.PushChannelTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.111 s -- in com.catering.PushFailureIsolationTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 8.499 s -- in com.catering.PushTimingTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.168 s -- in com.catering.SessionManagerQueueTest
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.991 s -- in com.catering.StoreAndTableTest
[INFO] Tests run: 140, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

基线 130 条零回归 + 本轮 10 条（`KdsIncrementalTest`），`Skipped: 0`。完整日志 `docs/evidence/i10-test-run.txt`。

> **前端 delta 说明（证据链对齐）**：dev 实测与浏览器截图产于 19:33–19:35（截图 `i10-01..05` 为 19:35:12–19:35:21）；
> 其后前端唯一改动是 19:46:36 的「种子失败降级 + 三个 DEV 钩子」（`ensureCursor` 正常路径仍是 `Date.now() + seedSkewMs`，
> `seedSkewMs` 默认 0；`pullIncremental` 未动），该改动由 `docs/evidence/i10-seed-fallback.txt`（9/9 PASS）与
> `docs/evidence/i10-typecheck.txt`（19:48:24，type-check / build EXIT=0、生产包钩子 0 命中）覆盖；
> 为避免再写 dev 库，未重跑 dev 实测。**本页不声称「dev 实测覆盖当前全部前端代码」**。


`KdsIncrementalTest` 的 10 条覆盖：

| 用例 | 锁住的语义 |
| --- | --- |
| `lookbackWindowCoversRowsJustBeforeSince` | `updated_at` 落在 `[since-10s, since)` 的订单必须返回；恰好 `-10s` 也返回（`>=` 边界）；`-11s` / `-60s` 不返回 |
| `returnsAllStatusesIncludingTerminal` | 返回全部状态 0–5（已结账 / 已取消 / 已退款也在结果里），标签取后端枚举，明细随卡片返回 |
| `sameSinceIsIdempotent` | 同一 `since` 连拉两次，结果集完全相同（重复由订单号 upsert 吸收） |
| `ordersAreSortedByUpdatedAtAsc` | 排序 `updated_at ASC`，最旧的变更先补 |
| `onlyOwnStoreRows` | 只返回本店变更，他店同时刻更新的单不出现 |
| `limitReturnsHasMoreInsteadOfSilentTruncation` | 命中 201 条时 `hasMore=true` 且恰好返回 200 条（不静默截断） |
| `sinceValidation` | `since` 缺失 / 非数字 / 0 / 负数 / 超前 10 分钟 → 400 + 4001，message 指向 since |
| `storeIdParameterAndHeaderRejected` | 带 `storeId` 参数或 `X-Store-Id` 头 → 4001 |
| `permissionLevels` | 无令牌 401；收银员 403；总部 403（message 含「总部」）；店长 200 |
| `emptyWhenNothingChanged` | 无变更返回空列表、`hasMore=false`、`serverTime` 秒对齐 |

## 2. WS 断线 60 秒（真实下单 + 真实增量）

脚本 `docs/evidence/scripts/i10-reconnect-check.mjs` 第 2 阶段：真 WS 连接并 AUTH → 记录游标 → 主动断开且不重连
（模拟「WS 断、HTTP 通」）→ 期间真实下单 3 单并推进成 0/1/2 → 等满 60 秒 → 重连 → 调增量接口。以下逐行摘自
`docs/evidence/i10-ws-check.txt`，未改写：

```
断线前看板 49 张
断线前游标 cursor=1796383989000（serverTime）
AUTH 回执：accepted=true storeId=1 bizId=2
断开码=1000 原因=（空）
下单用菜品 宫保鸡丁 / 中辣（当时库存 24）
断网期间已下单 3 张：S001202612040182 S001202612040183 S001202612040184
状态推进：S001202612040182=待接单(0)，S001202612040184=制作中(1)，S001202612040183=已出餐(2)
等待断网满 60000ms（还需 59896ms）
断网 60000ms 后增量：orders=3 hasMore=false serverTime=1796384050000
增量订单号：S001202612040183 S001202612040184 S001202612040182
三单状态：S001202612040182=0/待接单，S001202612040183=2/已出餐，S001202612040184=1/制作中
库内状态：S001202612040182=0，S001202612040183=2，S001202612040184=1
```

## 3. 浏览器实测（Edge headless + CDP）

第 3 阶段：CDP `offline` 同时断 HTTP 与 WS（覆盖“断网点接单”），客户端按真实心跳阈值判死；期间真实下单 2 单，
恢复网络后由 store 自动增量补齐。以下逐行摘自 `docs/evidence/i10-browser.txt`：

```
--- 3.1 断网（CDP offline，同时断 HTTP 与 WS）---
断网后 59976ms 客户端心跳判死：状态=已断开，横幅=true
截图：i10-01-offline.png
--- 3.2 断网期间点接单 ---
op-error 文案：操作未成功：网络或服务不可用，已尝试恢复真实状态，请稍后重试
Message 文案：网络异常，请稍后重试
截图：i10-02-offline-op.png
--- 3.3 恢复后自动增量补齐 ---
补齐提示：已恢复连接，已补齐 2 单
新单卡片数量：[1,1]（每单应为 1）
截图：i10-03-recovered.png
--- 3.4 重复 NEW_ORDER 只一张卡 ---
重复下发前后卡片数：47 → 47，该单卡片数=1
截图：i10-04-dup.png
--- 3.5 幂等：同一 since 连拉两次第二次 0 单 ---
第一次 recoveredCount=0，第二次 recoveredCount=0
游标推进：1796384121000 → 1796384121000
--- 3.6 终态从主区移除（SQL 模拟 4 已取消，I-12 未实现）---
已把 S001202612040186 置为 status=4（已取消），调用增量
移除后 recoveredCount=1，该单卡片数=0
截图：i10-05-terminal.png
```

> 「断网」的模拟方式与局限：CDP `offline` 会让 HTTP 与 WS 同时不可用（正好覆盖验收 3）；
> WS 断而 HTTP 通的场景由第 2 阶段主动断开连接模拟。**真实局域网断网属第 10 章验收缺口，本轮未验，
> 不得写成已验**。

## 4. HTTP 契约（权限与参数口径）

以下逐行摘自 `docs/evidence/i10-http-check.txt`：

```
since 缺失：HTTP 400 code=4001 message=since 不能为空，必须是毫秒时间戳
since=abc：HTTP 400 code=4001
since 超前 10 分钟：HTTP 400 code=4001 message=since 超前服务器时间，疑似把秒当毫秒
总部账号：HTTP 403 code=403 message=总部账号暂不支持后厨看板，请用门店账号登录
正常调用：serverTime=1796383989000 hasMore=false orders=0
```

## 5. 截图（`docs/evidence/shots-i10/`，6 张）

| 文件 | 字节 | 内容 |
| --- | --- | --- |
| `i10-01-offline.png` | 195218 | 断网后客户端心跳判死后：状态条红色 + 重连提示横幅 |
| `i10-02-offline-op.png` | 194381 | 断网期间点「接单」：op-error 红色横幅 + Element Plus message |
| `i10-03-recovered.png` | 175866 | 恢复网络后自动增量补齐：绿色横幅「已恢复连接，已补齐 2 单」 |
| `i10-04-dup.png` | 177800 | 同一条 NEW_ORDER 连续两次下发：卡片数不变、该单只有一张 |
| `i10-05-terminal.png` | 181314 | SQL 模拟已取消（status=4）后，增量把卡片移出主区 |
| `i10-06-seed-fallback.png` | 172524 | 种子 since 超前 10 分钟被 4001 拒绝后，看板仍正常显示（降级为整表模式） |

## 6. 检查项汇总（35 条，0 失败）

```
PASS  since 缺失 → 400/4001 — HTTP 400 code 4001
PASS  since 非数字 → 400/4001 — HTTP 400 code 4001
PASS  since=0 → 400/4001 — HTTP 400 code 4001
PASS  since 超前（秒当毫秒）→ 400/4001 — HTTP 400 code 4001
PASS  带 storeId 参数 → 400/4001 — HTTP 400 code 4001
PASS  带 X-Store-Id 头 → 400/4001 — HTTP 400 code 4001
PASS  无令牌 → 401 — HTTP 401
PASS  收银员无 kds:view → 403 — HTTP 403
PASS  总部账号 → 403 且提示用门店账号 — HTTP 403 message=总部账号暂不支持后厨看板，请用门店账号登录
PASS  正常响应字段齐全 — serverTime=1796383989000 hasMore=false
PASS  serverTime 秒对齐（游标取整到秒） — serverTime=1796383989000
PASS  游标秒对齐 — cursor=1796383989000
PASS  WS 连接并 AUTH 成功 — accepted=true
PASS  客户端主动断开 WS（停止重连） — closed={"code":1000,"reason":""}
PASS  断网后重连 AUTH 成功 — accepted=true
PASS  断网期间 3 单全部补齐 — 返回 3/3
PASS  补齐结果订单号无重复 — 去重后 3 条 / 返回 3 条
PASS  与断线前已收到的订单不重叠 — 断线前 49 张
PASS  超限标记可断言 — hasMore=false
PASS  增量包含 0 / 1 / 2 三种状态 — status=[0,2,1]
PASS  制作中与已出餐回填了流转时间 — acceptedAt=true readyAt=true
PASS  增量状态与库内一致 — 3 条比对
PASS  同一 since 重复拉取结果一致 — 第一次 3 条 / 第二次 3 条
PASS  开发构建暴露调试钩子（仅 dev） — cursor=1796384051000
PASS  断网后客户端在心跳阈值内判死并显示红条 — 判死耗时 59976ms，横幅=true
PASS  断网点接单出现用户可见提示 — op-error=true message=true
PASS  失败后卡片回到真实状态（没有假装成功） — 仍为待接单=true
PASS  恢复后显示「已补齐 N 单」 — 已恢复连接，已补齐 2 单
PASS  恢复后 op-error 已清空 — banner=false
PASS  补齐的卡片各只有一张（无重复） — counts=[1,1]
PASS  同一条 NEW_ORDER 重复下发只一张卡片 — count=1
PASS  第二次增量「值变化」为 0 单 — first=0 second=0
PASS  游标只由服务端 serverTime 推进 — cursor=1796384121000
PASS  终态订单被移出主区 — cards=0
PASS  移除计入「值变化」 — recoveredCount=1
检查项 35 条，失败 0 条
结果 PASS
```

## 7. dev 现场（未清理，供 I-11/I-12 使用）

```
+------------+
| i10_tables |
+------------+
|          8 |
+------------+
+------------+------+------+------+------+
| i10_orders | s0   | s1   | s2   | s4   |
+------------+------+------+------+------+
|          8 |    3 |    2 |    2 |    1 |
+------------+------+------+------+------+
+--------------+----------+-------+
| dish_name    | sku_name | stock |
+--------------+----------+-------+
| 宫保鸡丁     | 中辣     |    19 |
| 宫保鸡丁     | 微辣     |    23 |
| 宫保鸡丁     | 特辣     |    22 |
| 糖醋里脊     | 默认     |    20 |
| 鱼香肉丝     | 默认     |     0 |
| 凉拌黄瓜     | 默认     |    11 |
| 扬州炒饭     | 大份     |     8 |
| 扬州炒饭     | 小份     |    20 |
+--------------+----------+-------+
```

说明：

- 本轮两次实测运行（run-2 在浏览器阶段被脚本缺陷中断，run-3 通过）合计产生 **8 张 `I10W-*` / `I10B-*` 桌台、8 张订单**
  （3 待接单 + 2 制作中 + 2 已出餐 + 1 已取消）。其中 `status=4` 的那张是**用 SQL 模拟「已取消」**
  （取消接口属 I-12，本轮没有），只为验证终态移出主区，证据见 `i10-browser.txt` 3.6。
- 库存消耗与快照一致：run-2 的 3 单用「宫保鸡丁 · 特辣」**25 → 22**，run-3 的 5 单用「宫保鸡丁 · 中辣」**24 → 19**；
  两次都选当时库存最大的在售规格（24 与 25 的差异来自 run-2 已先扣过特辣）。
- 演示账号 `admin` / `manager01` / `cashier01` / `manager_off` / `manager02` 的状态与口令未改动；
  脚本只用 SQL 改过本轮自己创建的一张单（`status=4`），未触碰历史演示订单。

## 8. 未覆盖 / 已知限制

- **真实局域网断网未验**：本轮用 CDP offline 与主动断开 WS 两种方式模拟，属第 10 章验收缺口。
- **hasMore 的 dev 路径未触发**：需要单店 200+ 单同时变更，只在契约测试里造了 201 条验证；前端回退整表的
  分支由代码 + 契约保证，未在浏览器里实际走到。
- **`updated_at` 无索引**：增量查询走「本店订单扫描 + 过滤」。dev 量级（`store_id=1` 47 单、`store_id=2` 3 单、
  全库 50 单）+ 200 条上限下可接受；加索引要改 `sql/schema.sql`，需批准，本轮未做。
- **终态只到「表达与移除」**：3/4/5 的真实产生属 I-12/I-14；本轮 dev 用 SQL 模拟取消并已注明。
- **离线缓存与离线下单（P-10）未做**：按范围本轮只做「断线补偿」，P-10 仍待排轮次。
- **顾客端未接推送**：进度页仍是 I-07 的 5 秒轮询，`POLL_INTERVAL` 未动。

## 9. 本轮改动清单

后端新增：`dto/IncrementalPullVO`、`src/test/java/com/catering/KdsIncrementalTest`。
后端改动：`service/KdsOrderService`（`INCREMENTAL_LIMIT` / `CURSOR_LOOKBACK_SECONDS` / `incremental` / `parseSince`）、
`controller/KdsOrderController`（新增 `GET /incremental`，复用 `assertNoStoreId`）。

前端新增：无新文件。
前端补充（复核修正）：`stores/kds.ts` 的 `ensureCursor` 增加**种子失败降级**（`seedUnavailable`：失败后不再重试取游标、重连整表兜底），并新增 dev-only 钩子 `__kdsSeed` / `__kdsSeedSkew` / `__kdsResetSeed`（生产包已 grep 确认不存在）。
前端改动：`constants/orderStatus.ts`（`isTerminalStatus` 唯一终态口径）、`constants/kds.ts`（`RECOVERED_BANNER_MS`）、
`api/kds.ts`（`IncrementalPull` 与 `incremental`）、`ws/pushClient.ts`（`firstConnect` 标记、`lastOrderMessageAt`，
5s/30s/60s/退避数组/关闭码一律未动）、`stores/kds.ts`（游标、按 orderNo 合并、值变化计数、opError、dev 钩子）、
`views/kds/KdsHome.vue`（新增 `op-error` / `recovered` / `recovered-overflow` 提示，既有 testid 未改）。

未改动：`sql/schema.sql`、I-06 下单语义、I-07 四条路径与三个枚举、I-08 冻结契约、I-09 三条路径与口径、
`frontend-customer` 轮询、演示账号。

## 10. 种子游标时钟偏差降级（只读补充验证）

背景：种子 `since` 用本地时钟（只为拿 `serverTime`）。客户端时钟超前超过后端容忍（5 分钟）时种子请求会 4001，
若不做降级会卡在「无游标」甚至起不来。修正后：失败即置 `seedUnavailable`，不再重试取游标，重连整表兜底。

验证脚本 `docs/evidence/scripts/i10-seed-fallback-check.mjs` **只发 GET**（不创建订单、不写 dev 库）：
把种子 since 加 10 分钟偏移触发 4001 → 断言看板仍加载、`cursor=null`、`seedUnavailable=true`、不误报补齐；
偏差归零后能重新取到游标。以下逐行摘自 `docs/evidence/i10-seed-fallback.txt`：

```
PASS  超前 10 分钟的 since 被后端 4001 拒绝 — HTTP 400 code=4001 message=since 超前服务器时间，疑似把秒当毫秒
PASS  初始游标已取到（正常路径） — cursor=1796384944000
PASS  初始未降级 — seedUnavailable=false
PASS  种子请求确实收到 400 — 400 响应 1 条
PASS  种子失败后看板仍正常加载（页面与卡片都在） — page=true cards=44→44
PASS  降级生效：cursor 保持 null — cursor=null
PASS  降级标记置位 — seedUnavailable=true
PASS  不误报补齐条数 — recoveredCount=null recovered 横幅=false
PASS  偏差归零后重新取到游标、降级解除 — cursor=1796384944000 seedUnavailable=false
检查项 9 条，失败 0 条
结果 PASS
```

