# I-11 POS 桌台总览与开台 / 清台：验收证据

对应任务书 3.3 P-01/P-02、4.2 表12、6.2 legacy I-07、7.3 POS 适配、提示词包 §2.11。
本轮实现开台 0→1、清台 4→0、POS 桌台总览与 TABLE_STATUS 实时消费；开单/结算/打印/退款/交班不做，3/4 不写。

**结论**：契约测试 `PosTableTest` **11 条全绿**；全量 clean test **151 条 / 0 失败 / 0 跳过 / EXIT=0**；dev 实测 **33 项 / 0 失败**；type-check 与 build 均 **EXIT=0**，生产包 `__pos*` 钩子 **0 命中**。

---

## 1. 契约测试（PosTableTest，11 条）

真编译行（`docs/evidence/i11-test-run.txt`）：

```
[INFO] Compiling 132 source files with javac [debug parameters release 17] to target\classes
[INFO] Compiling 15 source files with javac [debug parameters release 17] to target\test-classes
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0 -- in com.catering.PosTableTest
[INFO] Tests run: 151, Failures: 0, Errors: 0, Skipped: 0
```

- `Nothing to compile - all classes are up to date.` 整行 **0 条**；`Deadlock` / `Lock wait timeout` / `未捕获异常` 各 **0 条**。
- 运行时间 20:29:33–20:30:33，`BUILD SUCCESS`，`EXIT=0`。

覆盖：

| # | 断言 | 方法 |
| --- | --- | --- |
| 1 | 列表只返回本店桌台，按区域/桌号升序 | `listReturnsOwnStoreTablesSorted` |
| 2 | 金额只算 0/1/2 的 pay_amount；3/4/5 与 deleted=1 不计；无单桌 0.00 | `amountSumsOnlyUnsettledPayAmount` |
| 3 | 开台 0→1，返回已开台；日志含操作人、服务人员、0→1、时间 | `openIdleTableWritesStatusAndLog` |
| 4 | 非 0 开台（1/2/3/4）一律 4002，message 带当前标签 | `openRejectsNonIdleStatuses` |
| 5 | 清台 4→0，日志含 4→0 与服务人员 | `clearPendingCleanTableWritesStatusAndLog` |
| 6 | 非 4 清台（0/1/2/3）一律 4002 | `clearRejectsNonPendingCleanStatuses` |
| 7 | 状态 4 但有未结账单（0/1/2）→ 4002，DB 仍 4 | `clearRejectsTableWithUnsettledOrders` |
| 8 | 401 / 总部 403 / 收银员与店长 200；总部+storeId 仍 4001 | `permissionAndHeadquartersScope` |
| 9 | 三个接口的 storeId 参数与 X-Store-Id 头均 4001（6 次） | `storeIdParamAndHeaderRejectedOnAllThree` |
| 10 | tableId 缺失 4001；请求体夹带 status 不生效 | `requestBodyCannotCarryStatus` |
| 11 | 桌台不存在 404；他店桌台 403 | `missingAndCrossStoreTables` |

> 「无 table:open 403」不伪造：判权是等级制，`table:open` 最小角色 CASHIER，所有员工角色 ≥ CASHIER，未知角色也按 CASHIER 处理，因此该分支不可构造；测试覆盖 401、总部 403、收银员/店长 200。

---

## 2. HTTP 实测（`i11-http-check.txt`）

dev 现场 store1：50 张既有桌台 + 本轮 4 张 I11 桌台 = **54 张**。

- 开台 0→1：I11A01 `status=1`；重复开台 4002「桌台当前为「已开台」，不允许开台」。
- 真实下单：`S001202612040191`，宫保鸡丁/特辣，payAmount=14；I11A01 变 2，列表金额=14。
- 已下单清台：4002「桌台当前为「已下单」，不允许清台」。
- `[模拟]` SQL 置 I11A02=4 → 清台 0 成功；`[模拟]` I11B01=4 + 一张未结账单 → 清台 4002「仍有 1 张未结账订单」，DB 仍 4；随后删除模拟订单并复位 0。
- `operation_log`：
  - `cashier01  dining_table  桌台 I11A01 0→1，服务人员=李收银  1`
  - `cashier01  dining_table  桌台 I11A02 4→0，服务人员=李收银  1`
- 权限：无令牌 401；总部 403「总部账号暂不支持收银台，请用门店账号登录」；总部+storeId 4001；列表/开台/清台带 storeId 参数或头均 4001。
- 判定顺序：401 → 403 → 4001 → 403（总部）→ 404/403 → 4002；总部+storeId 组合断言为 **4001**。

---

## 3. WS 实测（`i11-ws-check.txt`）

收银员令牌连接 `/ws/push`，AUTH accepted=true：

| 动作 | 收到的消息 | 断言 |
| --- | --- | --- |
| I11A03 开台 | `TABLE_STATUS status=1` | `bizId=桌台主键`、`statusLabel=已开台` |
| I11A03 下单 | `TABLE_STATUS status=2` + `NEW_ORDER` | 标签「已下单」；NEW_ORDER 的 orderNo 与下单响应一致（I-08 契约未变） |
| I11A02 清台（SQL 模拟 4 后） | `TABLE_STATUS status=0` | 标签「空闲」 |

TABLE_STATUS 的推送点：开台/清台事务 `afterCommit`；下单置 2 由 `OrderService.markTableOrdered` 成功后注册 `afterCommit`。推送失败只 warn、不补发；回调内吞异常，不影响已提交结果。

---

## 4. 浏览器实测（`i11-browser.txt` + `shots-i11/`，CDP 1024×768）

布局数值：

```
innerWidth=1024 docScrollWidth=1009 bodyScrollWidth=993
gridRight=676 actionsLeft=692 actionsRight=966
openHeight=48 clearHeight=48
```

- 1024×768 无横向滚动；网格与右侧操作区不重叠、操作区不出屏；开台/清台按钮高度 48px。
- 区域筛选「I-11 实测」：54 张 → 4 张。
- 搜索 `I11A03` + 回车：1 张，并选中 I11A03。
- 点击开台：I11A02 0→1；SQL 模拟 4 + 刷新后点击清台：4→0。
- 点击 I11A03（已下单）清台：`op-error` 显示「桌台当前为「已下单」，不允许清台」，卡片仍为 2。
- `__posPush` 注入 `TABLE_STATUS(3)` / `(4)`：边框色分别为 `rgb(214,69,69)` / `rgb(134,142,150)`，标签「待结账」/「待清台」——**消息消费验证，不是业务写入**；随后 `__posRefresh` 恢复 DB 的 2。
- dev 构建存在 `__posState`；生产构建 `__pos*` 0 命中（`i11-typecheck.txt`）。

截图（均 1024×768）：

| 文件 | 内容 |
| --- | --- |
| `i11-01-overview-1024.png` | 54 张桌台总览（全店、全部区域） |
| `i11-02-area-filter.png` | 区域「I-11 实测」筛选后 4 张 |
| `i11-03-search.png` | 搜索 I11A03 回车定位 |
| `i11-04-open-clear.png` | 开台 0→1、清台 4→0 后的空闲卡 |
| `i11-05-clear-rejected.png` | 已下单清台 4002：Toast + 红色横幅，卡片仍为 2 |
| `i11-06-status-pending-payment.png` | TABLE_STATUS(3) 待结账红（消息消费模拟） |
| `i11-07-status-pending-clean.png` | TABLE_STATUS(4) 待清台灰（消息消费模拟） |

---

## 5. 验收逐条对照

| 验收 | 结果 | 证据 |
| --- | --- | --- |
| 1 真实下单后桌台变已下单色 | **通过**：I-06 置 2 + afterCommit TABLE_STATUS(2)，WS 收到，卡片黄 | HTTP 第 2 节；WS 第 3 节；`shots-i11/i11-02-area-filter.png` |
| 1 全部出餐后待结账色（I-12 才能产生） | 契约测试锁状态/消息；前端用 `__posPush` 3/4 证明着色映射，**注明非业务写入** | 第 1、4 节；`i11-06/07` 截图 |
| 2 已下单不能清台 4002 + 页面提示 | **通过**：HTTP 4002；页面 op-error + Toast；DB 仍 2 | `i11-http-check.txt`；`i11-05-clear-rejected.png` |
| 3 区域筛选与桌号搜索 | **通过**：54→4→1，回车选中 | `i11-browser.txt`；`i11-02/03` 截图 |
| 4 1024×768 无遮挡/无横向滚动 | **通过**：scrollWidth 1009/993 ≤ 1024；矩形不重叠；按钮 48 | 第 4 节布局数值 |
| 5 开台/清台写 operation_log（人/时间） | **通过**：action、object_type、username、detail 服务人员、created_at | `i11-http-check.txt`；`PosTableTest` |
| 6 401 / 403 / 4001 | **通过**；「无 table:open 403」等级制不可构造，如实登记 | `PosTableTest`；第 1 节 |
| 7 全量测试绿 | **通过**：151 / 0 / 0 / EXIT=0 | `i11-test-run.txt` |

---

## 6. dev 现场（实测后保留，未清理）

```
I11A01  2   I-11 实测   ¥14.00（真实订单 S001202612040191）
I11A02  0   I-11 实测   ¥0.00（开台→SQL 模拟 4→清台 0）
I11A03  2   I-11 实测   ¥15.00（真实订单 S001202612040192）
I11B01  0   I-11 实测   ¥0.00（模拟未结账单已删除并复位）
```

I-10 的 8 张桌台与 8 张订单未动；本轮真实下单新增 2 张 I11 订单，并消耗 2 份宫保鸡丁/特辣库存（22→20），这是 I-11 dev 实测的业务写入，已在此登记。新增的 I11 桌台用于本轮截图与后续演示。

---

## 7. 模拟与未验声明（不夸大）

1. **3/4 不是 I-11 业务写入**：I-11 只写 0/1。HTTP/浏览器里出现的 4 是 SQL 模拟的「清台前置」，已在日志逐处标注 `[模拟]`；3/4 的真实产生属 I-12。
2. **3/4 着色**：`__posPush` 只调用前端 store 的消息处理函数，证明「收到 TABLE_STATUS 后如何渲染」，不改 DB；日志/文档均注明「消息消费验证，不是业务写入」。
3. **POS 断线重连整表刷新**：代码路径已实现（非首次 connected → `loadAll()`），本轮**未单独制造真实断线**验证；不写成已实测。
4. **hasMore / 真实局域网断网**：属 I-10 KDS 口径，本轮不涉及，保持原登记。
5. **单店上千桌服务端筛选**：未做，当前为前端筛选；dev 54 张。
6. **1024×768**：CDP `Emulation.setDeviceMetricsOverride` 设备指标模拟，不是物理显示器实测。

---

## 8. 差异与遗留登记

- **I-06 直接置 2、跳过 1**：任务书表12 写「首单落在未开台桌时随下单置 1」，I-06 冻结实现直接置 2。本轮不改；开台 1 只由 POS 开台产生。详见 README 7.19.6。
- **opened_by / opened_at 未落列**：`dining_table` 无此两列，本轮不改 schema；操作人与时间写 `operation_log`（user_id/username/created_at，detail 含「服务人员=」）。独立字段需加列并单独批准。
- **交付物偏离**：提示词包写 `views/pos/table`；本轮未新增 `/pos/table` 路由，组件为 `views/pos/TableOverview.vue`，`PosHome.vue` 作为 `/pos` 入口渲染它。
- **无 table:open 403 不可构造**：等级制判权，所有员工角色 ≥ CASHIER；已写入 README 7.19。不伪造测试。
- **业务边界**：开单/加菜退菜/结算/打印/退款/交班不做；顾客端仍 5 秒轮询；I-10 增量接口不给 POS 用。

---

## 9. 改动清单

**后端**

- `PermissionCode`：新增 `TABLE_OPEN_CODE = "table:open"`（不新增权限码）。
- `DiningTableStatus` javadoc：1/0 改为 I-11；登记 I-06 直接置 2。
- `OperationLogService`：新增 `OBJECT_TABLE = "dining_table"`。
- `PushService`：新增 `pushTableStatusAfterCommit`（与 `KdsOrderService.pushAfterCommit` 同构：事务同步判断 + afterCommit + 回调吞异常 + 失败只 warn 不补发）；触发点更新为 NEW_ORDER/ORDER_STATUS/TABLE_STATUS。
- `OrderService`：`markTableOrdered` 成功后注册 TABLE_STATUS(2) 提交后推送；订单语义、置 2 时机、事务边界、失败回滚、接口契约不变。
- 新增 `PosTableService` / `PosTableController` / `PosTableVO` / `TableActionRequest`：列表、开台、清台；持桌台行锁后判定，普通 UPDATE，无 EXISTS 子查询。
- `StoreScopeInterceptor`：`table:open` 跳过 storeId 参数比对（下沉 controller 统一 4001），权限判定不变。

**前端**

- `src/auth/tableStatus.ts` → `src/constants/tableStatus.ts`（唯一映射，含 hex/isTableStatusValue）；`TableList.vue` 一行 import 同步。
- 新增 `constants/pos.ts`、`api/pos.ts`、`stores/pos.ts`、`views/pos/TableOverview.vue`；`PosHome.vue` 改为入口渲染。
- `ws/pushClient.ts`：只补 `PushMessage` 的 `tableId/status/statusLabel` 可选类型字段，连接参数与行为未改。
- `KdsHome` 既有 testid、`menus.ts`、`router`、`landing.ts` 未改。

**文档/素材**

- `docs/README.md` 7.5 改写、新增 7.19、入口表更新。
- `docs/evidence/i11-pos-table.md`、`i11-*.txt`、`shots-i11/`、`scripts/i11-pos-table-check.mjs`。
- `docs/diagrams/10-table-status-flow.mmd` + SVG；`02-function-structure.mmd` P-01/P-02 已实现并重渲染；diagrams README 更新。
- `docs/测试用例表.md` 追加 12/13/14，累计 14 条。

---

## 10. 时序与自检

| 事件 | 时间 |
| --- | --- |
| 后端源码最后修改 | 20:24:20（11 个文件同秒保存） |
| 前端源码最后修改 | 20:25:08 |
| dev 实测（HTTP/WS/浏览器 + 截图） | 20:26:58 |
| type-check + build | 20:28:30（dist grep 输出 20:33:54 追加） |
| clean test（真编译 132/15，151 绿） | 20:29:33–20:30:33 |
| 本文档 | 之后 |

- 20:24:20 有 **11 个后端文件**同秒保存：`DiningTableStatus`、`PermissionCode`、`PosTableVO`、`TableActionRequest`、
  `PosTableController`、`PosTableService`、`OrderService`、`PushService`、`OperationLogService`、`StoreScopeInterceptor`、`PosTableTest`
  （即本轮 I-11 的全部改动文件）。**来源无法区分**（可能是编码保存，也可能是外部还原），因此不做「外部触碰」一类断言；
  为满足「源码早于测试日志」，clean test 在 20:29 重跑覆盖。重跑后未再改动任何源码：晚于测试日志（20:30:33）的后端源码
  **0 个**（`Get-ChildItem backend\src -Recurse -Include *.java` 按 LastWriteTime 比较计数 0）。
  dev 实测产自同一份源码（前端 20:25 后未再改）。
- 测试日志含主源码与测试类真编译行；`Nothing to compile` 0 行。
- 本文档所有数量断言对应实际文件/日志；截图 7 张；生产包 `__pos*` 0 命中。
- 未改：`sql/schema.sql`、`GlobalExceptionHandler`、`PUBLIC_ENDPOINTS`、I-06 下单语义、I-07/I-08/I-09/I-10 冻结契约、`/api/admin/tables` 入参、`frontend-customer` 轮询、演示账号、`DishController` 的 @Min/@Max、`KdsHome` testid。