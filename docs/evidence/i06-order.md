# I-06 顾客端下单 · 实测证据

迭代：I-06 顾客端下单
日期：2026-12-03
环境：Windows 10 / JDK Temurin 21.0.13 / Spring Boot 3.5.16 / MySQL 8.0.43 / Redis 7（D:\Redis）/ Node 24.16.0
验收口径：后端契约测试（`catering_order_test`）+ dev 库真实 HTTP + 前端 type-check 与双端构建 + **H5 浏览器交互自动化**（Edge headless + CDP，2026-12-03 补充并于 22:37 复跑，见第 7 节）

## 1. 后端契约测试

```
mvnw.cmd -o test
```

```
[INFO] Tests run: 1,  Failures: 0, Errors: 0, Skipped: 0 -- CateringApplicationTests
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0 -- CustomerBrowsingTest
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0 -- DishDomainTest
[INFO] Tests run: 9,  Failures: 0, Errors: 0, Skipped: 0 -- ErrorContractTest
[INFO] Tests run: 17, Failures: 0, Errors: 0, Skipped: 0 -- OrderCreationTest   ← 本轮新增
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0 -- StoreAndTableTest
[INFO] Tests run: 66, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

本轮新增 17 条（全部只连 `catering_order_test`；每个用例自建门店，Redis 键按门店/规格天然隔离并在 `@AfterEach` 清理）：

| 用例 | 覆盖的验收项 |
| --- | --- |
| `createsOrderWithSnapshotsAndDeductsStock` | 订单号格式、source=1、status=0、金额三件套、明细名称/单价快照、库存 50→48、桌台 0→2、预扣键=48、锁已释放 |
| `sameIdempotentKeyReturnsOriginalOrder` | 同键重复提交返回原单号，订单 1 行、明细 1 行、库存只扣一次 |
| `idempotentKeyReusedByAnotherTableIsRejected` | 同键被另一桌复用 → 4001「幂等键已被占用」，不返回他人订单 |
| `concurrentSameKeyCreatesSingleOrder` | 两个线程同键并发：抢锁失败的一次按前端逻辑同键重试，最终两边同一单、库存只扣 1 |
| `heldTableLockRejectsSubmission` | 锁被他人持有 → 4001「订单正在提交，请稍后重试」；释放后同键下单成功 |
| `insufficientStockLeavesNoDirtyData` | 库存 1 买 2 → 4003「库存不足」，订单/明细/库库存/预扣键四处无脏数据，桌台状态未变 |
| `zeroStockReturns4003` | 库存 0 → 4003，不产生订单 |
| `clientPriceFieldsAreIgnored` | 请求体夹带 price/amount/totalAmount → 服务端仍按 12+4 ×2 = 60.00 落库 |
| `tableUnavailableAndClosedStoreReturn4002` | 桌台 3 → 4002「桌台不可用，请联系服务员」；门店停用 → 4002「门店暂停营业，请联系服务员」 |
| `crossStoreOffShelfAndDisabledSkuAreRejected` | 越店、下架、已删菜品、禁用规格统一 4001「菜品不存在」 |
| `specSelectionRules` | 多规格缺 skuId → 4001「请选择规格」；单规格自动选中；跨菜品 skuId → 4001 |
| `dishWithoutSkuUsesBasePrice` | 无规格菜品：sku_id=0、单价=基础价、跳过预扣 |
| `quantityAndLineLimitsAreEnforced` | 数量 0/100、51 行明细、缺幂等键、空白键、65 字符键一律 4001 |
| `orderNoIsSequentialPerStoreAndDay` | 同店连续两单 = 门店编码 + yyyyMMdd + 递增四位序号 |
| `evictsDishViewCachesButKeepsStockKey` | 下单后四类视图键全消失、stock 键仍为扣减后的值 |
| `adminStockChangeDeletesStockKey` | 后台调库存后按 skuId 精确删掉 stock 键，并清顾客端列表键 |
| `orderEndpointKeepsGuestScope` | 无令牌 401、员工令牌 403，且不产生订单 |

## 2. 真实 HTTP 实测（dev 库，后端 8080）

完整输出：`docs/evidence/i06-http-check.txt`（临时订单与状态已在脚本末尾还原：桌台回 0 空闲、库存回 50、预扣/发号键删除）。

```
--- 2. 正常下单：宫保鸡丁 微辣 x2（12.00 基础价 + 0 加价）---
下单前 sku=2 库存 50
HTTP 200 code=0 orderNo=S001202612030001 status=0 total=24.00 pay=24.00
biz_order 行：S001202612030001 | 1 | 1 | A01 | 1 | 0 | 1 | 24.00 | 0.00 | 24.00
order_item 行：宫保鸡丁 | 2 | 微辣 | 12.00 | 2 | 24.00 | 少辣
库存与桌台状态：sku=2 stock=48；桌台 A01 status=2
Redis 预扣键 catering:stock:1:2 = 48；桌台锁残留 = 0
```

```
--- 3. 同键重复提交（连点）---
HTTP 200 orderNo=S001202612030001 是否与原单一致=True
该幂等键的订单行数 = 1；明细行数 = 1；sku=2 库存 = 48
```

```
--- 4. 并发双发（同一桌同一幂等键，两个独立进程同时提交）---
并发 A: code=0 orderNo=S001202612030002
并发 B: code=0 orderNo=S001202612030002
两边订单号一致=True；该键订单行数=1；sku=2 库存=47
```

```
--- 5. 桌台锁被占用时返回 4001，释放后同键可继续 ---
锁被占用时提交 -> HTTP 400 code=4001 message=订单正在提交，请稍后重试
锁释放后同键重试 -> HTTP 200 orderNo=S001202612030003
```

```
--- 6. 库存不足：鱼香肉丝（库存 0）返回 4003，且不留脏数据 ---
库存 0 下单 -> HTTP 400 code=4003 message=库存不足
该键订单行数=0；sku=5 库存=0；Redis 预扣键=0
```

```
--- 7. 下单时复核桌台与门店状态（两句 4002 原话）---
桌台状态 3（待结账） -> HTTP 400 code=4002 message=桌台不可用，请联系服务员
门店停业 -> HTTP 400 code=4002 message=门店暂停营业，请联系服务员
```

```
--- 8. 鉴权与越权 ---
无令牌 -> HTTP 401 code=401 message=未登录或登录已过期
员工令牌 -> HTTP 403 code=403 message=顾客端接口仅接受访客令牌，请重新扫码
A 店令牌下 B 店菜品 -> HTTP 400 code=4001 message=菜品不存在
同店另一桌复用同一幂等键 -> HTTP 400 code=4001 message=幂等键已被占用
```

## 3. 缓存证据（下单 vs 后台改库存）

```
--- 9. 缓存：下单清四类视图键、不清 stock 键；后台改库存按 skuId 清 stock 键 ---
下单前 四类键 exists: 后台列表=1 后台分类=1 顾客端列表=1 顾客端分类=1
下单 HTTP 200 orderNo=S001202612030004
下单后 四类键 exists: 后台列表=0 后台分类=0 顾客端列表=0 顾客端分类=0；stock 键=45
后台把库存改回 45 -> HTTP 200；stock 键 exists=0
```

说明：四类键是「可重算的视图」，下单动了库存就可能让后台列表里的库存数与 `soldOut` 变脏，所以每次实际扣减都清；
`catering:stock:{storeId}:{skuId}` 存的就是刚扣完的余量，下单路径**不清**；后台改库存/改删停用规格时才按 skuId 精确删，
下一次下单会按库内现值重新播种。

## 4. 清理结果

> 本节是当晚第一轮 HTTP 实测（约 21:20）临时数据的清理快照，不含 22:37 的补测复跑；dev 库的最终现状以第 8 节为准（第 7 节的补测单 `S001202612030004` 有意保留）。

```
--- 10. 清理本轮临时数据 ---
剩余 i06-http 订单 = 0；残留明细 = 0；桌台 A01 状态 = 0；sku=2 库存 = 50
```

## 5. 前端构建

```
npm run type-check        # vue-tsc --noEmit，无输出即通过
npm run build:h5          # DONE Build complete.
npm run build:mp-weixin   # DONE Build complete.  产物 dist/build/mp-weixin
```

## 5.5 操作日志（任务书 7.5）

每笔下单在业务事务内写 `operation_log`，顾客没有账号所以 `user_id=0`、`username=扫码顾客`：

```
SELECT action,store_id,user_id,username,object_type,detail FROM catering_order_test.operation_log
WHERE action='ORDER_CREATE' ORDER BY id DESC LIMIT 3;

ORDER_CREATE | 71 | 0 | 扫码顾客 | biz_order | 扫码下单 S0617400202612030001 桌台 A17 明细 1 行 合计 10.00
ORDER_CREATE | 69 | 0 | 扫码顾客 | biz_order | 扫码下单 S0661100202612030001 桌台 A05 明细 1 行 合计 15.00
ORDER_CREATE | 67 | 0 | 扫码顾客 | biz_order | 扫码下单 S0631800202612030001 桌台 A03 明细 1 行 合计 18.00
```

## 6. 未覆盖 / 已知限制

- **H5 交互未实测（已于 2026-12-03 补充闭环）**：脚本 `docs/evidence/scripts/h5-order-check.mjs`（Edge headless + CDP，零新增依赖）
  实测通过 14 条断言，运行记录 `docs/evidence/i06-h5-run.txt`，截图 8 张见 `docs/evidence/shots-i06/`；微信开发者工具仍未安装，只有 CLI 编译通过。
- **加菜未做**：本桌已有进行中订单时再来一单不会被拦截（规范只要求并发提交只成功一单），加菜属 C-07 / I-12。
- **四位序号上限**：单店单日超过 9999 单会发五位序号并打 warn，未做截断或拒绝。
- **预扣键与库的短暂偏差**：Redis 值来自播种或上次扣减，后台改库存会清键重新对齐；偏差只会导致「少卖」不会超卖，
  但极端交错下可能出现一次误判 4003。
- **Redis 不可用即不能下单**（fail-closed，按本轮规则）：与菜品浏览的降级口径不同，已在 README 4.0 与 7.13 写明。


## 7. H5 交互实测（2026-12-03 22:37 补测复跑，覆盖此前 0003 记录）

> **补测复跑，覆盖此前 0003 记录**：同一脚本、同一环境于 22:36:57 重跑一遍，本次订单 `S001202612030004`。
> `shots-i06/` 下 8 张截图与 `i06-h5-run.txt` 已由本次运行覆盖，与下文数据一一对应；
> 首轮 `S001202612030003`（21:42）的结论不变，但证据文件不再对应首轮，本节为 I-07 开工前的权威记录。

运行方式（demo1 根目录，后端 8080 与 H5 dev 5174 已启动）：

```powershell
$env:QR_SIGN_SECRET='<与后端启动时一致的密钥>'
node docs/evidence/scripts/h5-order-check.mjs
```

本次环境：Edge `--headless=new` + CDP（9333），390×844 @2x；后端 `mvnw spring-boot:run`（`QR_SIGN_SECRET` 为会话临时值，未落库），
H5 dev `http://localhost:5174`。脚本零新增依赖（Node 内置 `fetch` / `WebSocket` / `crypto`），本轮**未改动脚本与任何业务代码**。

原始输出：`docs/evidence/i06-h5-run.txt`（本次运行，退出码 0）。

```
✔ 扫码入口渲染 — 标题「扫码点餐」
✔ 粘贴桌码进入菜单 — 一号店（演示店） / 桌台 A01，菜品 4 个
✔ 点「+」打开规格弹窗 — 规格 微辣¥12.00 | 中辣¥12.00 | 特辣¥14.00
✔ 加购第 1 道菜 — 宫保鸡丁 / 中辣（¥12.00）
✔ 加购第 2 道菜 — 扬州炒饭 / 大份（¥18.00）
✔ 购物车数量与合计 — 已选 2 件 / ¥30.00；storage 行=2
✔ 刷新后购物车仍在 — 已选 2 件 / ¥30.00（localStorage cart:1:1）
✔ 确认页明细与合计 — 宫保鸡丁中辣¥12.00−1+ || 扬州炒饭大份¥18.00−1+；合计 ¥30.00
✔ 提交成功页 — 订单号 S001202612030004，应付 ¥30.00，状态 待接单
✔ 刷新后购物车已清空 — storage 行=0
✔ 回菜单无购物车条 — 空车不渲染
✔ 临时置售罄 — 特辣 库存 50 → 0（后台接口，截图后还原）
✔ 售罄规格置灰 — 特辣 置灰+角标，点击不改变选中（仍为微辣¥12.00）
✔ 还原售罄前置库存 — 特辣 库存已回 50
结果 PASS，断言步骤 14 条
```

截图（`docs/evidence/shots-i06/`，8 张均生成于 22:37:00–22:37:03）：

| 文件 | 内容 |
| --- | --- |
| `i06-h5-01-menu.png` | 粘贴桌码进入菜单：一号店（演示店）/ 桌台 A01，菜品 4 个 |
| `i06-h5-02-spec-popup.png` | 点「+」打开规格弹窗：微辣 ¥12.00 / 中辣 ¥12.00 / 特辣 ¥14.00 |
| `i06-h5-03-cart.png` | 加购两道菜后：已选 2 件 / ¥30.00（含「已加入购物车」toast） |
| `i06-h5-04-cart-persist.png` | 刷新菜单页后购物车仍在：已选 2 件 / ¥30.00（uni storage → localStorage） |
| `i06-h5-05-confirm.png` | 确认页两行明细（宫保鸡丁·中辣 / 扬州炒饭·大份）与合计 ¥30.00 |
| `i06-h5-06-success.png` | 成功页：订单号 S001202612030004、应付 ¥30.00、状态待接单 |
| `i06-h5-07-cart-cleared.png` | 下单后刷新：购物车是空的（storage 行=0，回菜单无购物车条） |
| `i06-h5-08-sku-sold-out.png` | 特辣库存置 0：规格置灰 + 「售罄」角标，点击不改变选中（仍为微辣） |

数据库与 Redis 落库核对（dev 库，脚本跑完立即读取，I-07 开工前再次复核）：

```
biz_order     S001202612030004 | store=1 table_id=1 | source=1 status=0 | 30.00 / 0.00 / 30.00 | created_at 2026-12-03 22:37:03
order_item    宫保鸡丁 中辣 12.00×1=12.00；扬州炒饭 大份 18.00×1=18.00（status=0）
dish_sku      中辣 48、大份 28（本次复跑各扣 1，首轮 0003 已各扣 1）；特辣 50（售罄演示后已还原）
dining_table  A01 status=2（按 4.2「已下单」）
operation_log ORDER_CREATE | store=1 user_id=0 扫码顾客 | 扫码下单 S001202612030004 桌台 A01 明细 2 行 合计 30.00 | 22:37:02
Redis         catering:stock:1:1=48、catering:stock:1:7=28 与库内一致；catering:stock:1:3 因后台改库存被按 skuId 删除；
              EXISTS catering:lock:table:1:1 = 0（桌台锁无残留）
```

说明：

- 上表 Redis 一行是**脚本跑完当场**读到的（当时 Redis 在运行）；I-07 开工前复核时本机 Redis 已停止连接，
  键已不在，不影响本节结论（下单当场已提交、锁已释放），但 I-07 测试需要先把 Redis 拉起来。
- 本次复跑与首轮一样**未发现业务缺陷**：售罄规格置灰且点击无效、购物车刷新不丢（`localStorage cart:1:1`）、提交成功后才清空。
- dev 库另有 `S001202612030005`（22:54:34，微辣×2 + 凉拌黄瓜×1，合计 32.00），明细构成与脚本固定加购口径不同，
  **非本脚本产生**（脚本只加购「宫保鸡丁·中辣 + 扬州炒饭·大份」），推断为服务保持运行期间的人工下单；
  它使微辣库存落到 48，不影响上文 0004 与中辣/大份/特辣三处核对。
- 第 2~4 节的 HTTP 实测数据（含「清理结果」）针对的是第 2 节的临时订单，与本节复跑无关；dev 库当前状态以第 8 节为准。
- **单号已复用**：第 3 节里出现的 `S001202612030004` 属于当时那次 HTTP 实测，已在第 4 节被删除；
  当前库内的 0004（22:37，中辣+大份）是本次 H5 复跑重建的，两者不是同一张单。读证时以 created_at 与明细为准。
- 日志里的桌码 `sig` 由会话临时 `QR_SIGN_SECRET` 现算（`HMAC-SHA256("1|1")` base64url），换密钥重启后需同步脚本环境变量。

## 8. 交接卡回填（I-07 开工前更新）

- 遗留项「**H5 交互未实测**」关闭并经 2026-12-03 22:37 复跑确认：脚本 `docs/evidence/scripts/h5-order-check.mjs`
  （Edge headless + CDP，零新增依赖，可复用，本轮未改动），运行记录 `docs/evidence/i06-h5-run.txt`，
  截图文件名：`i06-h5-01-menu.png`、`i06-h5-02-spec-popup.png`、`i06-h5-03-cart.png`、`i06-h5-04-cart-persist.png`、
  `i06-h5-05-confirm.png`、`i06-h5-06-success.png`、`i06-h5-07-cart-cleared.png`、`i06-h5-08-sku-sold-out.png`
  （目录 `docs/evidence/shots-i06/`）。
- **dev 库数据现状（原「全部清理」表述作废，以本节为准）**：
  - 保留待接单订单 `S001202612030004`（本次复跑产生，明细 2 行 / 合计 30.00），供 I-07 订单查询自测；
    同店另有 `S001202612030003`（首轮复跑）与 `S001202612030005`（22:54 人工下单，合计 32.00），三张均为 status=0 待接单。
  - 库存：中辣 48、大份 28、特辣 50、微辣 48、小份 40；售罄演示用的临时置 0 已还原，无漂移。
  - 桌台 A01 `status=2`（已下单），未复位空闲；桌台锁无残留。
  - 上述数据均不清理，直接作为 I-07 的输入现场。
- 自检项「目标分辨率无横向滚动/遮挡」：复跑后 390×844 截图中菜单、规格弹窗、购物车、确认页、成功页均无横向滚动。
- 其余遗留项不变：加菜/重复开单未拦截（I-12）、单日 9999 单上限、预扣键短暂偏差、Redis 不可用 fail-closed。
