# I-13 POS 小票打印：验收证据

对应任务书 3.3 P-07、4.6 表13、10.2、10.3 第 5 步、提示词包 §2.13。
本轮实现 58mm 小票模板、结账成功自动打印、手动重打/补打、打印记录与失败提示；
不做云打印厂商对接、交班小票、退款小票、任何打印 SDK 或第三方服务。

**结论**：契约测试 `PosReceiptTest` **12 条全绿**；全量 clean test **187 条 / 0 失败 / 0 跳过 / EXIT=0**；
dev 实测 **39 项 / 0 失败**；type-check 与 build 均 **EXIT=0**，生产包 `__pos*` / `__kds*` 钩子 **0 命中**；
截图 **5 张**（均 1024×768）。

---

## 1. 契约测试（PosReceiptTest，12 条）

真编译行（`docs/evidence/i13-test-run.txt`，00:02:09–00:03:09）：

```
[INFO] Compiling 157 source files with javac [debug parameters release 17] to target\classes
[INFO] Compiling 18 source files with javac [debug parameters release 17] to target\test-classes
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0 -- in com.catering.PosReceiptTest
[INFO] Tests run: 187, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

`Nothing to compile - all classes are up to date.` 整行 **0**；`Deadlock` **0** / `Lock wait timeout` **0** /
`Unhandled|未捕获` **0**。

覆盖点：

| # | 测试 | 断言要点 |
| --- | --- | --- |
| 1 | receiptMatchesSettledOrder | 门店/桌号/订单号/两个时间/明细（菜名规格数量单价金额）/合计优惠应收/支付方式/收银员/printedAt 格式；首次 `printCount=0`；响应不含 password/token |
| 2 | refundedItemsExcludedFromReceipt | 已退（status=3）行不出现；金额取订单落库值 |
| 3 | paymentMethodUsesPaidRecordOnly | 待支付与已关闭残留单不干扰，支付方式取 `status=1` 最新一条 |
| 4 | mockPaymentFlagForWechat | 微信/支付宝已支付记录标记 `mockPayment=true` |
| 5 | cashierFallsBackWhenOperatorSoftDeleted | 操作人账号软删后改用店长令牌仍能打印，收银员取被删账号姓名（`selectRawById` 不过滤 deleted） |
| 6 | cashierFallsBackToTokenWhenOperatorMissing | `operator_id=0` 回退当前令牌姓名 |
| 7 | rejectUnsettledOrder | 未结账 4004，message 带「已出餐」且 data=null；打印日志同样 4004 |
| 8 | notFoundAndOtherStore | 不存在 404；他店订单 403 |
| 9 | storeScopeAndPermissions | 401 / 总部 403 / 总部+storeId 先 4001 / 参数与头各 4001 |
| 10 | printLogFirstThenReprint | 首次「打印小票」第1次/PRINTED；重打「重打小票」第2次/BLOCKED；detail 含行数与应收；支付记录与订单状态不变；`printCount` 递增 |
| 11 | printLogValidation | 非法值 4001、缺字段 4001、小写/空格规范化接受 |
| 12 | lastSettledLookup | 取最近已结账；无则 404；他店桌台 403；带 storeId 4001；只返回 3 个字段 |

只写测试库 `catering_order_test_iso`（`REDIS_DB=1`），`@AfterEach` 精确清理；未写 dev 库。

---

## 2. dev 实测（`docs/evidence/i13-run.txt`，39/39）

### 2.1 HTTP（`i13-http-check.txt`）

```
PASS  现金结算：订单 3、桌台 4、支付记录 1 条 — order=3 table=4
PASS  门店与桌号 — store=一号店（演示店） table=I13A01
PASS  订单编号一致 — receipt=S001202612040208 order=S001202612040208
PASS  下单/结账/打印时间为服务端格式化字符串 — created=2026-12-04 22:47:45 settled=2026-12-04 22:47:45 printed=2026-12-04 22:47:45
PASS  明细 1 行且菜名/规格/数量/单价/金额一致 — items=1 宫保鸡丁/微辣 x2
PASS  合计/优惠/应收 = 订单落库值 — total=24 discount=0 pay=24
PASS  支付方式取 status=1（现金）、收银员取结算操作人 — method=3/现金 cashier=李收银
PASS  首次访问 printCount=0（页脚显示第 1 次） — printCount=0
PASS  首次打印：printCount=1、action=打印小票、detail 含第1次与应收 — detail=订单 S001202612040208 第1次打印 结果=PRINTED 明细1行 合计=24.00 优惠=0.00 应收=24.00
PASS  首次打印前后支付记录与订单状态不变 — paid=1 status=3
PASS  重打：printCount=2、action=重打小票、detail 含第2次与 BLOCKED — count=2 action=重打小票
PASS  重打后支付记录仍 1 条、金额不变、订单仍 3 — paid=1 amount=24 status=3
PASS  日志后 printCount 递增为 2 — printCount=2
PASS  未结账打印被拒 4004，message 带「制作中」且 data=null — http=400 code=4004 message=订单当前为「制作中」，不允许打印小票
PASS  未结账写打印日志同样 4004 — code=4004
PASS  无令牌 401 — http=401
PASS  总部 403 — http=403
PASS  总部 + storeId 先 4001（不写成 403） — http=400 code=4001
PASS  storeId 参数 4001 — code=4001
PASS  X-Store-Id 头 4001 — code=4001
PASS  他店账号访问本店订单 403 — http=403 code=403
PASS  不存在订单 404 — http=404
PASS  last-settled 取本桌最近已结账订单，只返回 3 个定位字段 — orderId=231 keys=orderId,orderNo,settledAt
PASS  未结账桌台 last-settled 404 — http=404
PASS  他店桌台 last-settled 403 — table=3 http=403
PASS  last-settled 带 storeId 4001 — code=4001
```

### 2.2 浏览器（`i13-browser.txt`，Edge headless + CDP，1024×768）

```
PASS  微信结算后进入小票页（auto 参数已被消费） — url=/pos/receipt/233
PASS  轮询 + 演示入口双路径只自动打印一次（日志恰好 1 条） — logs=1 paid=1
PASS  DOM 门店/桌号/订单号一致 — store=一号店（演示店） table=I13B01 order=S001202612040210
PASS  DOM 下单/结账时间与接口一致 — created=2026-12-04 22:47:46 settled=2026-12-04 22:47:47
PASS  DOM 合计/优惠/应收一致 — total=¥12.00 discount=-¥0.00 pay=¥12.00
PASS  DOM 支付方式与收银员一致 — method=微信（模拟支付） cashier=李收银
PASS  页脚首次为「第 1 次打印」且时间为服务端格式 — seq=第 1 次打印 printedAt=2026-12-04 22:47:47
PASS  小票为 58mm 宽、页面无横向滚动、打印按钮 ≥48px — sheet=219 scroll=1009/1024 btn=48
PASS  重打后页脚刷新为「第 2 次打印」 — seq=第 2 次打印
PASS  重打后日志 2 条、支付记录仍 1 条、订单仍 3、桌台 4 — logs=2 paid=1 order=3 table=4
PASS  BLOCKED 有提示且写日志（detail 含 结果=BLOCKED） — logs=3 detail=订单 S001202612040210 第3次打印 结果=BLOCKED 明细1行 合计=12.00 优惠=0.00 应收=12.00
PASS  print 媒体下按钮/导航隐藏、小票可见 — header=hidden sheet=visible
PASS  总览补打入口直达小票页且不自动打印（日志仍 3 条） — url=/pos/receipt/233 logs=3->3
```

截图 5 张（均 1024×768）：

| 文件 | 内容 |
| --- | --- |
| `i13-01-receipt-auto.png` | 结算成功后自动进入小票预览（第 1 次打印已完成） |
| `i13-02-receipt-reprint.png` | 重打后页脚刷新为「第 2 次打印」 |
| `i13-03-blocked.png` | BLOCKED 提示（dev 钩子关闭 beforeprint 观测构造）与第 3 次打印 |
| `i13-04-print-media.png` | print 媒体模拟：导航/按钮隐藏，只显示 58mm 小票 |
| `i13-05-overview-reprint.png` | 待清台桌台（I13B01）的「重打小票」入口 |

---

## 3. 验收标准对照

| # | 验收 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 结账成功自动打印、内容逐项一致 | ✅ 现金与微信两条链路；DOM 与接口逐项相等 | 2.1/2.2；`PosReceiptTest` #1 |
| 2 | 取消打印不影响已结账状态 | ✅ 打印/重打/拦截后订单仍 3、payment_record 不变；**取消本身不可构造**（见 5） | `PosReceiptTest` #10；2.1/2.2 |
| 3 | 重打次数与内容有记录、不生成支付记录 | ✅ 日志第 N 次 + 摘要；支付记录条数/金额不变 | `PosReceiptTest` #10；2.1/2.2 |
| 4 | 未结账订单 4004 | ✅ 带「制作中」与 data=null | `PosReceiptTest` #7；2.1 |
| 5 | 401 / 总部 403 / 4001 / 他店 403 / 404 | ✅ 含总部+storeId 先 4001 | `PosReceiptTest` #8/#9；2.1 |
| 6 | 失败有提示与记录、不阻塞结算 | ✅ BLOCKED 提示 + 日志；订单状态不变 | 2.2；`shots-i13/i13-03-blocked.png` |
| 7 | 全量测试绿（基线 175） | ✅ 187/0/0，EXIT=0 | `i13-test-run.txt` |

---

## 4. 打印记录与不可观测项（如实）

- 记录写 `operation_log`：action 第 1 次「打印小票」、之后「重打小票」；detail 含订单号、第 N 次、结果、
  明细行数、合计/优惠/应收；不建新表、不改 schema。
- 前端只上报可观测三态：`PRINTED`（beforeprint 已触发，**不是出纸凭证**）、`BLOCKED`（1 秒内未触发）、
  `ERROR`（JS 异常）。
- **用户取消**不可检测：`window.print()` 无返回值，`afterprint` 在对话框关闭时触发、无法区分取消与确认。
- **硬件失败（缺纸/离线）**完全不可检测，不做任何声称。
- 页脚序号以服务端统计为准；并发下两个终端可能同号，不作为对账依据。
- 重打/补打不生成 `payment_record`、不改订单与桌台状态。

---

## 5. 未覆盖 / 偏离登记（不夸大）

1. **BLOCKED 分支在无头环境不可真实构造**：headless Edge 调用 `window.print()` 会触发 `beforeprint`，
   自动打印必然得到 PRINTED。实测用 dev-only 钩子 `__posReceiptDisableBeforeprint()` 关闭观测来覆盖
   BLOCKED 提示与日志；**不声称已在真实拦截场景验证**。生产构建该钩子被摇树删除（dist grep 0）。
2. **用户取消**：无头环境不弹打印对话框，无法构造取消；只验证「打印/重打/拦截后订单仍 3、支付记录不变」，
   不声称能检测取消。
3. **物理打印机**：58mm 为 CSS 尺寸，1024×768 为 CDP 设备指标模拟；未在物理热敏打印机上验证出纸。
4. **云打印/交班小票/退款小票**：未做（后者待排，交班/退款属 I-14）。
5. 印章/签名/条码等增强项：未做（doc1 未要求）。

---

## 6. dev 现场（实测后保留，未清理）

```
I13A01  4   I13A02  2   I13B01  4
S001202612040208  I13A01  3  24.00 0.00 24.00
S001202612040209  I13A02  1  12.00 0.00 12.00
S001202612040210  I13B01  3  12.00 0.00 12.00
支付：208 现金 24 已支付；210 微信 12 已支付
打印日志：208 第1次 PRINTED / 第2次 BLOCKED；210 第1次 PRINTED / 第2次 BLOCKED / 第3次 BLOCKED
```

脚本启动时只清理 `table_no LIKE 'I13%'` 的桌台、订单、支付记录与对应打印日志，不触碰 I-10/I-11/I-12 现场。

---

## 7. 时序与自检

| 事件 | 时间 |
| --- | --- |
| 后端源码首版最后修改（PosReceiptService 等） | 22:41:36（测试 22:43:16） |
| 前端源码最后修改（PosReceipt.vue） | 22:45:06（PosSettle/TableOverview/api/router 22:44:50） |
| dev 实测（HTTP + 浏览器 + 截图） | 22:47:32–22:47:53 |
| 首次 clean test（真编译 157/18，187 绿） | 22:48:47–22:49:46 |
| type-check + build（含 dist 钩子扫描） | 22:50:12 |
| 8 个后端文件同秒保存（含测试；来源无法区分） | 22:57:07 |
| printCount 语义注释补充（PosReceiptVO / ReceiptLogVO，仅注释） | 23:00 前 |
| 首次覆盖性 clean test（真编译 157/18，187 绿） | 23:01:58–23:02:59 |
| PosReceiptVO / ReceiptLogVO 同秒保存（来源无法区分） | 23:55:39 |
| 最终覆盖性 clean test（真编译 157/18，187 绿、0 跳过、EXIT=0） | 00:02:09–00:03:09（12-05） |
| 本文档 | 之后 |

- 22:57:07 有 **8 个后端文件**（本轮全部后端文件，含 PosReceiptTest）同秒保存；同一秒 `target/i13-fe` 里
  已删除的临时文件也被还原。**来源无法区分**（可能是编辑器批量保存，也可能是外部还原），不做断言。
- 用 22:48 测试产物与新编译 class 做 SHA-256 对比，8 个 class **字节完全一致**，说明这次保存未改变语义：

```
SysUserMapper.class        same=True  sha256=089B2F4B1DC846D5
PosReceiptVO.class         same=True  sha256=5936FF34FB8B9384
ReceiptLogRequest.class    same=True  sha256=5530299BBF2364FC
ReceiptLogVO.class         same=True  sha256=C1CF77C80A5E6737
LastSettledOrderVO.class   same=True  sha256=0612865856E26C1D
PosReceiptService.class    same=True  sha256=D0EE6EE65EBD9E99
PosReceiptController.class same=True  sha256=16F760711FECA389
PosReceiptTest.class       same=True  sha256=4F0A13C64A1665E9
```

- 随后只补充 `printCount` 语义注释（`PosReceiptVO` 不含本次 / `ReceiptLogVO` 含本次），23:01:58 的 clean test 覆盖；
  但 23:55:39 这两个 VO 又被同秒保存了一次（**来源无法区分**）。当前内容为 23:01 的注释版本，重编译 class 与
  23:02 产物字节一致（`PosReceiptVO` `889360C6…`、`ReceiptLogVO` `83C585C0…`）——**字节一致只能说明可执行语义未变，
  不能证明注释未变**，因此证据链以 00:02:09 的 clean test 覆盖为准。
- 最终覆盖性 clean test：00:02:09–00:03:09，真编译行 157/18、`Nothing to compile` 0 行、187 绿 / 0 跳过 / EXIT=0；
  同一时间点实测「晚于测试日志（00:03:09）的源码」**count=0**。
- dev 实测产自首版源码（22:45:06 前），其后仅注释变更，未重跑 dev 实测（避免再写 dev 库）。
- target 临时件已随 clean 清理，清理结果见交接卡原始命令输出。

---

## 8. 本轮改动清单

**后端新增**：`PosReceiptController`、`PosReceiptService`、`PosReceiptVO`、`ReceiptLogRequest`、
`ReceiptLogVO`、`LastSettledOrderVO`、`SysUserMapper.selectRawById`（含软删账号查询）、`PosReceiptTest`（12 条）。

**前端新增**：`constants/receipt.ts`、`views/pos/PosReceipt.vue`、路由 `/pos/receipt/:orderId`；
`api/posOrder.ts` 增加 receipt/logReceipt/lastSettled；`PosSettle.vue` 结算成功自动进小票页 + 去重守卫 +
「查看/重打小票」；`TableOverview.vue` 待清台「重打小票」入口（既有 testid 未改）。

**未改**：`sql/schema.sql`、`GlobalExceptionHandler`、`AuthenticationFilter`/`PUBLIC_ENDPOINTS`、
`/api/admin/tables` 入参、`frontend-customer` 轮询、演示账号、KdsHome/TableOverview 既有 testid、
I-06~I-12 冻结契约；未新增依赖。