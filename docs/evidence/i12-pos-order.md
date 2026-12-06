# I-12 POS 开单与结算：验收证据

对应任务书 3.3 P-04/P-05/P-06、4.1 表11、4.4、4.5、6.1、7.3；提示词包 §2.12。
本轮实现前台开单（source=2）、改单（加菜/加减数量/退菜/改备注）、优惠（整单折扣/单品赠送/抹零）、
发起结账与结算（现金/银行卡即时、微信/支付宝模拟支付单 + 轮询 + 演示入口）、支付记录与桌台 3/4 写入。
不做打印（I-13）、退款与交班（I-14）、整单取消（I-14）、C-07 合并结算（待排）、任何真实支付通道。

**结论**：契约测试新增 **24 条**（PosOrderTest 12 + PosSettleTest 12），全量 clean test **175 条 / 0 失败 / 0 跳过 / EXIT=0**；
dev 实测 **41 项** + KDS 同状态静默增量只读验证 **5 项**，均 **0 失败**；type-check 与 build **EXIT=0**，生产包 `__pos*` / `__kds*` 钩子 **0 命中**。

---

## 1. 契约测试（175 条）

真编译行（`docs/evidence/i12-test-run.txt`，21:37:32–21:38:33）：

```
[INFO] Compiling 151 source files with javac [debug parameters release 17] to target\classes
[INFO] Compiling 17 source files with javac [debug parameters release 17] to target\test-classes
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0 -- in com.catering.PosOrderTest
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0 -- in com.catering.PosSettleTest
[INFO] Tests run: 175, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

- `Nothing to compile - all classes are up to date.` 整行：**0**（真编译，不是旧 class）。
- `Deadlock`：**0**；`Lock wait timeout`：**0**。
- 日志里唯一一条 `未捕获异常` 来自 `ErrorContractTest` 故意抛出的 `IllegalStateException: deliberate`（5000 契约断言），
  是既有基线用例，不是本轮新增异常。

### PosOrderTest（12 条）

| # | 用例 | 锁住的语义 |
| --- | --- | --- |
| 1 | `menuReturnsDishesWithSkus` | 菜单复用顾客端可见性/定价，规格批量返回 |
| 2 | `openCreatesPosOrderAndDeductsStock` | source=2、status=0、桌台 2；DB 与 Redis 各扣 2；日志「前台开单」记操作人 |
| 3 | `openIsIdempotent` | 同一 idempotentKey 二次提交同单号，明细与库存不翻倍 |
| 4 | `openRejectsIdleAndPendingPaymentTable` | 空闲（请先开台）/ 待结账桌 4002，带标签，data=null |
| 5 | `addItemsDeductsStockAndPushesSameStatus` | 加菜扣库存、金额重算、推 ORDER_STATUS(0→0) |
| 6 | `secondOrderOnOrderedTableDoesNotPushTableStatus` | 桌台已 2 时再开单**不**推 TABLE_STATUS(2)（fix 6） |
| 7 | `changeQuantityDeductsAndRestoresStock` | 2→5 扣 3、5→1 回补 4，DB 与 Redis 一致 |
| 8 | `returnRejectsEmptyOrderThenRestoresStock` | 退最后一条 4001；有第二条时置 3、金额重算、库存回补 |
| 9 | `modifyRejectedOnReadyOrder` | 已出餐 4004「不允许改单」 |
| 10 | `updateRemarkPushesSameStatus` | 改备注推 ORDER_STATUS(1→1) |
| 11 | `permissionAndStoreIdContract` | 401 / 总部 403 / storeId 参数与头 4001 / 总部+storeId 先 4001 |
| 12 | `crossStoreAndMissingResources` | 他店桌台 403、他店订单 403、不存在 404 |

### PosSettleTest（12 条）

| # | 用例 | 锁住的语义 |
| --- | --- | --- |
| 1 | `checkoutGuardsAndSuccess` | 未出餐/空桌/非已下单桌 4002；全部出餐后 2→3 且推 TABLE_STATUS(3) |
| 2 | `cashSettleCompletesOrderAndTable` | 订单 3、桌台 4、payment status=1、amount=pay_amount、日志与推送 |
| 3 | `secondSettleRejected` | 二次结算 4004「已结账」，已支付仍 1 条 |
| 4 | `mockPaymentPendingThenSuccess` | 微信：订单仍 2、桌台仍 3、MOCKPAY 标识；演示成功 3/1/4；重复幂等 |
| 5 | `mockSuccessClosesResidualPendingWhenOrderSettled` | 现金结算后旧模拟单 200 关闭，不产生第二条已支付（fix 3） |
| 6 | `discountComboGiftRateRoundOff` | 赠送 10 + 9 折 + 抹零：total−discount=pay=payment.amount（fix 5） |
| 7 | `giftForbiddenForCashier` | 收银员赠送 403（fix 1） |
| 8 | `discountLimitByRole` | 收银员 85 折 403（上限 10%），店长 85 折通过（上限 30%） |
| 9 | `settleRequiresCheckoutAndReadyOrder` | 未发起结账 4002；订单 0/1 结算 4004 |
| 10 | `zeroAmountRejected` | 全部明细已退（0 元）4001，不产生支付记录（fix 4） |
| 11 | `multiOrderTableStaysPendingPaymentUntilLastPaid` | 同桌多单：先结一张桌台仍 3，末单才 3→4 |
| 12 | `settlePermissionAndStoreId` | 401 / 总部 403 / storeId 参数与头 4001 / 总部+storeId 先 4001 |

---

## 2. dev HTTP 实测（`docs/evidence/i12-http-check.txt`）

真实链路：开台 → 前台开单（source=2）→ KDS 接单 → 加菜 → 改数量 → 退菜 → KDS 出餐 → 发起结账 →
收银员赠送被拒 → 店长折扣+抹零结算 → 二次结算 4004 → 微信模拟支付 → 演示成功 → 现金结算残留单 → 权限。

关键摘录（完整 41 项见 `i12-run.txt`）：

```
PASS  前台开单 source=2/status=0 — orderNo=S001202612040203 source=2 status=0
PASS  开单扣库存（DB） — 19→17
PASS  开单扣库存（Redis 预扣） — redis=17
PASS  加菜后明细 2 行、金额重算 — items=2 total=36/36
PASS  加菜明细继承订单状态（制作中=1） — statuses=1,1
PASS  KDS 增量能看到新明细（改单靠整表重拉） — items=2
PASS  改数量 1→3：库存再扣 2、金额重算 — stock=14/14 total=60
PASS  改数量 3→1：库存回补 2 — stock=16/16 total=36
PASS  退菜置 3、保留快照、库存回补 — itemStatus=3 total=24 stock=17
PASS  退掉最后一条有效明细 → 4001（不能退成空单） — http=400 code=4001
PASS  发起结账：桌台 2→3，应收合计 — tableStatus=3 unpaidTotal=24/24
PASS  收银员赠送 → 403（不能绕过折扣上限） — http=403 msg=当前角色不允许单品赠送（仅店长及以上）
PASS  现金结算：订单 3、桌台 4、金额同源 — order=3 table=4 total=24 discount=3 pay=21
PASS  支付记录金额 = pay_amount、已支付恰好 1 条 — amount=21 paidRecords=1
PASS  二次结算 → 4004，句式带「已结账」 — http=400 code=4004 msg=订单当前为「已结账」，不允许结算
PASS  微信：待支付单、订单仍 2、桌台仍 3、内容为 MOCKPAY — payStatus=0 order=2 table=3 content=MOCKPAY:PAY17963913200346542
PASS  演示触发支付成功：支付 1、订单 3、桌台 4 — pay=1 order=3 table=4
PASS  重复触发 mock-success 幂等 — pay=1 paidRecords=1
PASS  现金结算后旧模拟单被关闭，mock-success 幂等 200 — oldStatusAfterCash=2 mockReturn=2 paidRecords=1
PASS  订单与桌台状态未被残留单改写 — order=3 table=4
PASS  无令牌 → 401 — http=401
PASS  总部 → 403（POS 是门店端） — http=403
PASS  带 storeId 参数 → 4001 — http=400 code=4001
PASS  带 X-Store-Id 头 → 4001 — http=400 code=4001
PASS  总部 + storeId → 4001（先判参数） — http=400 code=4001
```

金额口径核对（I12A01）：明细合计 24.00、店长 9 折 + 抹零 → discount 3.00、pay 21.00、payment.amount 21.00。

---

## 3. WS 实测（`docs/evidence/i12-ws-check.txt`）

收银员令牌连接 `/ws/push`，真实业务动作触发：

```
同状态 ORDER_STATUS: {"type":"ORDER_STATUS",...,"oldStatus":1,"oldStatusLabel":"制作中","newStatus":1,"newStatusLabel":"制作中"}
PASS  改单收到 ORDER_STATUS(old=new=制作中) — old=1 new=1
PASS  结算收到 ORDER_STATUS(2→3) — oldStatus=2 newStatus=3
PASS  发起结账收到 TABLE_STATUS(3) — tableId=81 label=待结账
PASS  末单支付成功收到 TABLE_STATUS(4) — tableId=81 label=待清台
```

改单复用 `ORDER_STATUS`（old=new），不新增第七种 type（I-08 六 type 冻结）；
KDS 收到同状态消息走**静默增量**（不显示「已恢复连接」横幅、不改 recoveredCount），只有重连才显示补齐。

---

## 4. 浏览器实测（`docs/evidence/i12-browser.txt` + `shots-i12/`）

Edge headless + CDP，设备指标 1024×768：

```
PASS  1024×768 无横向滚动 — scrollWidth=1009 innerWidth=1024
PASS  网格与右侧操作区不重叠 — gridRight=676 actionsLeft=692
PASS  开单/结账按钮高度 ≥48px — create=48 settle=48
PASS  页面开单：订单 0、桌台 2 — orderId=229 order=0
PASS  改单页退菜后仍有明细且金额重算 — count=2 total=合计 ¥30.00
PASS  页面内二次结算 → 4004（带「已结账」） — http=400 code=4004
PASS  结算页 1024 无横向滚动、按钮 ≥48px — submitHeight=48
PASS  页面现金结算：支付 1、订单 3 — payment=1 order=3
PASS  模拟支付面板内容为 MOCKPAY 且非链接 — content=MOCKPAY:PAY17963913272501047
PASS  演示入口支付成功：支付 1、订单 3 — payment=1 order=3
PASS  /pos/order/new 路由可直达（未被 :orderId 吃掉） — path=/pos/order/new
```

截图 8 张（均 1024×768；POS 7 张 + KDS 静默验证 1 张）：

| 文件 | 内容 |
| --- | --- |
| `i12-01-overview-1024.png` | 桌台总览 + 新增「开单 / 结账」入口 |
| `i12-02-order-created.png` | 前台开单成功（订单 0、桌台 2） |
| `i12-03-order-edit.png` | 改单页：加菜、改数量、退菜后 |
| `i12-04-settle-page.png` | 结算页：折扣/抹零/支付方式 |
| `i12-05-cash-paid.png` | 现金结算成功（支付 1、订单 3） |
| `i12-06-mock-pay.png` | 模拟支付面板（MOCKPAY + 「演示：触发支付成功（模拟）」） |
| `i12-07-mock-paid.png` | 演示入口支付成功（支付 1、订单 3） |
| `i12-08-kds-silent.png` | KDS 收到同状态 ORDER_STATUS 后无「已补齐」横幅、recoveredCount 不变 |

截图累计（截至 I-12，任务书要求每端不少于 8 张）：
- 后厨端 12 张：`shots-i09` 5 + `shots-i10` 6 + 本轮 `i12-08-kds-silent.png` 1；
- 收银端 14 张：`shots-i11` 7 + 本轮 POS 截图 7；
两端均已达标。

---

## 5. 验收标准对照

| # | 验收 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 改单后后厨收到状态更新 | ✅ 同状态 ORDER_STATUS + KDS 增量看到新明细；静默路径无「已补齐」横幅 | WS 摘录；PosOrderTest #5；i12-kds-silent.txt（5/5） |
| 2 | 结算金额与明细合计一致 | ✅ total−discount=pay=payment.amount（含赠送/折扣/抹零） | PosSettleTest #6；dev total 24/discount 3/pay 21 |
| 3 | 支付成功订单 3、桌台 4、推送到位 | ✅ 现金与模拟两条链路 | PosSettleTest #2/#4/#11；WS TABLE_STATUS(4) |
| 4 | 同一订单二次结算 4004 | ✅ 带「已结账」，data=null | PosSettleTest #3；dev HTTP 与页面内 fetch |
| 5 | 折扣超限 403、阈值可断言 | ✅ 10% / 30%；赠送仅店长 | PosSettleTest #7/#8；dev 收银员赠送 403 |
| 6 | 加菜扣减、退菜回补（DB+Redis） | ✅ 两侧数值一致 | PosOrderTest #2/#7/#8；dev stock 19→17→14→16→17 |
| 7 | 权限与门店 401/403/4001 | ✅ 含总部+storeId 先 4001 | PosOrderTest #11；PosSettleTest #12；dev 5 项 |
| 8 | 支付记录逐笔一致、一单一条已支付 | ✅ amount=pay_amount，status=1 恰好 1 条 | PosSettleTest #2/#3/#5；dev paidRecords 校验 |
| 9 | 全量测试绿（基线 151） | ✅ 175/0/0，EXIT=0 | `i12-test-run.txt` |

---

## 6. dev 现场（实测后保留，未清理）

```
I12A01  4   订单 3   total 24.00  discount 3.00  pay 21.00
I12A02  4   订单 3   total 12.00  discount 0.00  pay 12.00
I12A03  4   订单 3   total 12.00  discount 0.00  pay 12.00
I12A04  4   订单 3   total 30.00  discount 0.00  pay 30.00
I12A05  4   订单 3   total 12.00  discount 0.00  pay 12.00

payment_record：6 条（5 条已支付 + 1 条已关闭，来自 I12A03 的残留模拟单）
库存：宫保鸡丁 中辣 14、特辣 15（I-11 收尾为 19 / 20，本轮实测累计消耗 5 / 5，其余规格未动）
I-10 实测区 8 桌、I-11 实测区 4 桌：未动
```

实测脚本启动时只清理 `table_no LIKE 'I12%'` 的桌台/订单/支付记录与包含 I12 的日志，不触碰其他轮次数据。

---

## 7. 未覆盖 / 偏离登记（不夸大）

1. **真实支付通道未接入**：微信/支付宝只生成 `MOCKPAY:<payNo>` 模拟支付单，不生成可扫码图片、不含任何真实链接；
   与 I-03 桌台二维码「只展示内容文本」一致，属项目级偏离（README 7.20.5 登记，I-16 素材盘点再决定是否补渲染，需新增依赖）。
2. **doc1 4.4「超时未支付扫描回补库存」不做**：桌台点单是先吃后付，当前流程没有「超时未支付」状态；
   自动取消会把用餐中的订单回补掉。README 7.20.8 登记为口径偏离。
3. **单品赠送无独立字段**：不改 schema，赠送只沉淀在 `discount_amount` 与 operation_log；I-07 详情看不到「哪行是赠品」。
4. **C-07 合并至同一订单分别结算**未做（登记待排）；同桌多单按整桌聚合结账，但结算仍逐单进行。
5. **opened_by/opened_at 未落列**：开台操作人与服务人员在 operation_log（I-11 已登记），本轮未改 schema。
6. **1024×768 为 CDP 设备指标模拟**，不是物理显示器；按钮高度与滚动宽度为页面实测值。
7. **权限码等级制**：「无 order:create / order:settle 的 403」不可构造（所有员工角色 ≥ CASHIER），未伪造。
8. **真实局域网断网**未验；POS 结算页轮询超时为前端常量控制，未制造真实网络中断。
9. 打印（I-13）、退款/交班（I-14）、整单取消（I-14）按计划未实现。

---

## 8. 时序与自检

| 事件 | 时间 |
| --- | --- |
| 后端源码最后修改（29 个文件同秒批量保存） | 21:26:56 |
| 前端源码最后修改（PosSettle.vue） | 21:33:53 |
| dev 实测（HTTP/WS/浏览器 + 截图） | 21:35:28 |
| clean test（真编译 151/17，175 绿） | 21:37:32–21:38:33 |
| type-check + build（含 dist 钩子扫描） | 21:38:58 |
| KDS 同状态静默增量只读验证（5/5） | 21:47:16 |
| 本文档 | 之后 |

- 源码 mtime 早于对应证据；dev 实测早于 clean test，但前端最后一处改动（21:33:53）早于实测（21:35:28），
  后端源码（21:26:56）早于测试日志（21:38:33），无「证据早于源码」。
- 21:26:56 有 29 个后端文件同秒保存（本轮后端全部新增/改动文件，含测试）。**来源无法区分**（可能是编码保存也可能是外部还原），
  因此不断言「外部触碰」；测试在 21:37–21:38 以 clean 重跑覆盖，之后未再改任何源码。
- `target` 清理（I-12 收尾，原始命令输出见交接卡）：`.mjs` 计数 0、`.js` 计数 0、`i12*` 计数 0、`target\i12-fe` 不存在。

---

## 9. 本轮改动清单

**后端新增**：`PosOrderController`、`PosOrderService`、`PosDiscountPolicy`、`PaymentRecord`、`PaymentRecordMapper`、
`PaymentMethod`、`PaymentStatus`、`DishSkuMapper.addStock`、DTO（PosMenuVO、PosTableOrdersVO、PosOrderDetailVO、
PosOrderItemVO、PosOpenOrderRequest、PosAddItemsRequest、PosQuantityRequest、PosRemarkRequest、PosCheckoutRequest、
PosSettleRequest、PosPaymentVO、PosSettleVO）。

**后端最小改动（语义不变）**：`OrderService`（source/操作人参数化 + appendItems/deductStockForSku/releaseStock +
置 2 仅在状态变化时推）、`CustomerOrderService`（createPos 复用编排）、`PushService`（pushOrderStatusAfterCommit）、
`PermissionCode`（两个常量）、`StoreScopeInterceptor`（order:create/order:settle 豁免）、`BizOrder`（SOURCE_POS）、
`OrderItem`（status 常量）、`DiningTableStatus`/`OrderItemStatus` 无逻辑改动。

**前端新增**：`constants/payment.ts`、`api/posOrder.ts`、`stores/posOrder.ts`、`views/pos/PosOrderEdit.vue`、
`views/pos/PosSettle.vue`；`router/index.ts` 新增 `/pos/order/new`、`/pos/order/:orderId(\d+)`、`/pos/settle`（new 在前）；
`TableOverview.vue` 新增开单/结账按钮（既有 testid 未改）；`stores/kds.ts` 同状态 ORDER_STATUS → 静默增量。

**未改**：`sql/schema.sql`、`GlobalExceptionHandler`、`AuthenticationFilter`/`PUBLIC_ENDPOINTS`、
`/api/admin/tables` 入参、`frontend-customer` 轮询、演示账号、KdsHome/TableOverview 既有 testid、
DishController 的 @Min/@Max、I-06 下单语义、I-07~I-11 冻结契约。