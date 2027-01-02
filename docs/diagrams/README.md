# 论文图表素材（docs/diagrams）

本目录是论文素材的唯一来源：**mermaid 源文件（.mmd）优先，渲染产物（SVG）可再生成**。
对应任务书 10.4「系统架构图 1、功能结构图 1、业务流程图 ≥3、数据模型图 1」。
本目录由 **M-01** 建立，I-10（断线补偿）、I-11（POS 桌台总览）、I-12（开单与结算）与 I-13（小票打印）增量更新；图号不占迭代号。

## 1. 文件清单

| 文件 | 图名 | 实现状态 | 事实来源（详见文件头注释） |
| --- | --- | --- | --- |
| `01-system-architecture.mmd` | 系统架构图（四端 + 单体后端 + 数据层 + 推送通道） | **I-16 重画**：四端全部实现态（无设计态节点）、14 张表、退款/交班/报表/小票、`/api/pos/**` 与 `/api/admin/report/summary`、KDS 推送 + 顾客端 5 秒轮询、Redis 键族 | README 2 / 5.1 / 5.2 / 7.8 / 7.10 / 7.12.3 / 7.12.4 / 7.15.1 / 7.16.1；schema L1-306 |
| `02-function-structure.mmd` | 功能结构图（**43 个功能点** = C8 + K8 + P10 + A9 + S8） | 已实现 **37**（I-16 把 C-07 置为已实现：收银端加菜并入原单 + 同桌多单分别结算，顾客端自助加菜未做）/ 部分实现 2（S-04、S-05）/ **P1 未实施 4**（C-08、K-08、P-10、A-09），无缺口节点 | `docs/task-book/doc1.txt` 3.1 L108-119、3.2 L121-132、3.3 L134-147、3.4 L149-161、3.5 L163-174；README 7.4~7.21；i02~i13 各轮 evidence；前后端页面清单 |
| `03-flow-order.mmd` | 下单流程 | 已实现（I-05 / I-06 / I-07） | README 7.12.1~7.12.5、7.13.1~7.13.4；CustomerOrderService、OrderService、StockPreDeductService |
| `04-flow-kitchen.mmd` | 出餐流程 | 已实现（I-08 推送 + I-09 看板） | README 7.15.6、7.16.1~7.16.6；i09-kds.md 第 3、5 节；KdsOrderService |
| `05-flow-settle.mmd` | 结算流程 | **I-16 重画**：现金/银行卡即时、微信/支付宝模拟支付单 + 轮询、订单 2→3 与桌台 3→4、小票、报表；含退款/取消/交班分支与对账口径 | `docs/task-book/doc1.txt` 4.1 表11 L178-189、4.2 表12 L190-200、4.4 L207-213、4.5 L214-216、4.6 表13 L217-226、3.3 P-05~P-08 L142-145；schema payment_record L216-234 / refund_record L239-260 / shift_record L265-284；README 7.8、7.14.1 |
| `06-data-model.mmd` | 数据模型图（13 张表） | 11 张已实现；payment_record 已实现（I-12），refund_record / shift_record 已建表、业务未实现 | schema L1-306 逐字 |
| `07-state-machine.mmd` | 订单状态机（0~5） | 0→1、1→2（I-09）、2→3（I-12）、3→5 与 0→4（I-14）均已实现（I-14 已重渲染；I-16 仅校正本行元数据） | README 7.14.1、7.16.1、7.16.2；OrderStatus / OrderItemStatus / OrderSource；schema L167、L174-176 |
| `08-reconnect-timeline.mmd` | 断线重连与增量补齐时序（I-10） | 已实现（I-10 当时 140 条契约测试 + 35 项 dev 实测 0 失败；I-11 后全量 151） | README 7.15 / 7.16 / 7.18；`doc1.txt` 6.4 L337-342、K-07 L125-132；KdsOrderService、pushClient、stores/kds；i10-ws-check.txt、i10-browser.txt |
| `09-incremental-merge.mmd` | 增量补偿与去重流程（I-10） | 已实现 | README 7.18 / 7.14.1 / 7.16.5；KdsOrderService（200 上限、10 秒回退窗口）、stores/kds（mergeOrders）、orderStatus.isTerminalStatus；i10-ws-check.txt、i10-browser.txt |
| `10-table-status-flow.mmd` | 桌台状态流转与谁产生谁写（I-11） | 0/1（I-11）、2（I-06）、3/4（I-12 发起结账/末单支付）均已实现；I-06 直接置 2、跳过 1 的差异已标注 | README 7.5 / 7.19.6 / 7.20.3；`doc1.txt` 4.2 表12 L190-200；DiningTableStatus、PosTableService、PosOrderService；i11/i12 evidence |
| `11-settle-sequence.mmd` | 结算时序（I-12） | 已实现：发起结账 2→3、现金/银行卡即时、微信/支付宝模拟支付单 + 1.5s 轮询 / 120s 超时、演示入口幂等、推送 ORDER_STATUS(2→3) 与 TABLE_STATUS(4) | README 7.20.1/7.20.3/7.20.5/7.20.9；PosOrderService、PushService、PaymentRecord；i12-http-check.txt、i12-ws-check.txt、i12-browser.txt |
| `12-modify-stock-flow.mmd` | 改单与库存流程（I-12） | 已实现：订单 0/1 可改；加菜/加量复用 Redis 预扣 + DB 条件扣减；减量/退菜 DB 加回 + Redis INCRBY；退空单 4001；同状态 ORDER_STATUS 静默增量 | README 7.20.2/7.20.6/7.20.7；PosOrderService、OrderService、StockPreDeductService、DishSkuMapper；i12-http-check.txt |
| `13-print-flow.mmd` | 小票打印流程（I-13） | 已实现：结账成功自动打印（beforeprint 观测 + 会话去重）、重打、BLOCKED/ERROR 记录、打印序号服务端统计；用户取消与硬件失败不可检测（图中虚线标注） | README 7.21；doc1 4.6 表13 L217-226、10.2 L439-443；PosReceiptService、PosReceiptController、PosReceipt.vue；i13-http-check.txt、i13-browser.txt |
| `14-refund-audit-flow.mmd` | 退款审核流程（I-14） | 发起 → 阈值（50 元 / 30% / 同日）→ 待审核 → 通过/驳回 → refund_item 逐条回补与 3→5；整单退款比例 100% 收银员一律待审核；ORDER_CANCEL 取消分支 | README 7.22；doc1 4.5、4.1 |
| `15-shift-summary.mmd` | 交班汇总与核对（I-14） | 开班（sys_user 行锁唯一）→ 窗口汇总（现金/线上/退款/优惠/订单数） → 独立新事务核对 → 交班 → 报表打印（I-13 三态） | README 7.22；doc1 3.3 P-09 |
| `16-report-metrics.mmd` | 报表指标口径与数据来源（I-15） | 订单 / 支付 / 退款 / 明细 → 毛额·净额·退款·待审核·订单量·取消·优惠 → 时段 24 桶 / TOP 10 / 门店明细；两条恒等式；退款按订单归属期、取消按 created_at | README 7.23；doc1 3.4 A-08、4.3、10.2 |
| `17-forecast-method.mmd` | 销量预测方法与口径（I-23） | 数据来源（统计订单集 S）→ 按日聚合（近 14 天缺数据日补 0）→ 有效性判定（有效历史天数 ≥3）→ 最小二乘线性回归（全 14 天拟合外推 vs 前 11 天回测）→ 回测误差（MAE 3 天全量 / MAPE 仅 actual>0）→ 输出与边界（insufficient 空态、负值截断、days 1–14） | README 7.26；ReportService.forecast、ReportForecastVO、ReportMapper.dailyOrders/dailyRefunds；i23-forecast.txt、ReportForecastTest |
| `18-member-balance-flow.mmd` | 会员储值最小闭环与口径（I-24） | 开卡（member，按门店隔离）→ 后台模拟充值（balance/total_recharge/RECHARGE 流水，不写 payment_record、不进交班/报表）→ POS 余额支付（lookup、method=5 必填 memberId、deductBalance 条件扣减、PAY 流水、订单 3/桌台 4）→ 退款回补（按 PAY 流水定位、balance 与 total_pay 同额回补、REFUND 流水、查不到 5000 回滚）→ 交班/报表口径（method=5 不计 cash/online 仍计入 orderCount，methods 含会员储值行）；含未做边界 | README 7.27；MemberService、PosMemberService、PosOrderService.settle、PosRefundService.executeRefund、PosShiftService.summarize；i24-member.txt、MemberTest、MemberSettleTest |
| `19-receipt-shift-print.mmd` | 储值小票信息补全、历史小票补打与交班对账打印版式（I-25） | 小票组装分支（仅 method=5 查 member_transaction type=2 最新流水取 balance_after + 同店会员手机号掩码；非储值两字段 null；无流水/会员缺失降级 null + warn 不 5000）→ 前端两行独立判空显示与打印三态 → 订单管理补打（canReprintReceipt：status=3 且非总部且有 order:settle；`router.push` 不带 `auto=1`）→ 交班核对（落库 vs 实时 matched、method=5 不计现金/线上）→ A4 打印版式（`body.shift-printing` 隐藏壳层 + 动态 `@page`）与 58mm 小票 `@page`（`58mm 297mm`） | README 7.21 / 7.22.5 / 7.28；PosReceiptService、PosReceiptVO、PosReceipt.vue、OrderList.vue、constants/receipt.ts、ShiftPanel.vue；i25-receipt.txt、PosReceiptTest、receipt.spec.ts |

## 2. 图内命名与配色约定

- 图内**实线 + 绿色** = 已实现且有验收证据；**黄色虚线** = 部分实现（K-07、S-04、S-05，缺口写在节点文本里）；**橙色实线** = 待实现；**蓝色虚线** = 整图设计态（05）。缺口标记（红色粗边）保留定义，M-02 补齐 A-06 后当前没有任何节点使用。
- 节点文本一律 `["..."]` 包裹；中文括号、冒号、斜杠都写在引号内，避免解析失败。
- 不使用 `erDiagram` 画数据模型：它不支持 `classDef`，无法在图上区分「已建表但业务未实现」；改用 `flowchart` 画实体框，字段名仍与 `schema.sql` 逐字一致。

## 3. 渲染（SVG）

渲染需要 `@mermaid-js/mermaid-cli`，**不写进任何 package.json、不新增项目依赖**，用 `npx` 临时执行：

```bash
# 单张
npx --yes @mermaid-js/mermaid-cli -i docs/diagrams/01-system-architecture.mmd -o docs/diagrams/rendered/01-system-architecture.svg -b white

# 全量（PowerShell，本仓库根目录）
Get-ChildItem docs/diagrams/*.mmd | ForEach-Object {
  npx --yes @mermaid-js/mermaid-cli -i $_.FullName -o "docs/diagrams/rendered/$($_.BaseName).svg" -b white
}
```

- 首次执行会下载 `mermaid-cli`（本轮实测 npx 缓存约 360MB），**需要联网**；离线环境只能交付 `.mmd`，由答辩机器再渲染。
- 本轮实际执行的命令（复用本机 Edge，跳过 Chromium 下载，`docs/diagrams/puppeteer.json` 内写 `executablePath`）：

```powershell
$env:PUPPETEER_SKIP_DOWNLOAD="true"
npx --yes @mermaid-js/mermaid-cli -i docs/diagrams/07-state-machine.mmd `
  -o docs/diagrams/rendered/07-state-machine.svg -b white -p docs/diagrams/puppeteer.json
```
- 若公司网络拦 Chromium 下载，可复用本机 Edge：
  `PUPPETEER_EXECUTABLE_PATH="C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe" npx --yes @mermaid-js/mermaid-cli ... -p puppeteer.json`（`puppeteer.json` 内写 `{"executablePath": "..."}`）。
- 渲染产物按 `rendered/<同名>.svg` 存放；`.mmd` 是唯一事实来源，SVG 可随时重生成，**不入库手工编辑的 SVG**。

## 4. 任务书原文（已入库）与编号对照

任务书原文已抽取为带行号的纯文本并入库，后续轮次**直接按行号引用**，不再出现「原文不在仓库」这类标注：

| 文件 | 位置 | 内容 |
| --- | --- | --- |
| `docs/task-book/doc1.txt` | 本仓库（486 行，40,313 字节） | 任务书正文。第 3 章功能点 L108-174、第 4 章核心规则 L176-226、5.1 数据表 L228-246、6.2 接口清单 L281-325、6.3 消息协议 L326-336、6.4 断线重连 L337-342、7.3 界面适配 L366-374、10.4 论文素材 L445-456 |
| `doc2.txt` | `C:/Users/abstract/Documents/Qoder/2026-12-03/a4ba8ece/doc2.txt`（**外部，未入库**） | 提示词包（各迭代的交付物与硬性规则）。与 doc1 冲突时以 doc1 为准，冲突点见第 5 节第 3 条 |

`02-function-structure.mmd` 的 **43 个功能点**（C8 + K8 + P10 + A9 + S8）名称与优先级全部取自 doc1.txt 第 3 章，
逐条来源与「已实现 / 部分实现 / 待实现」的判断依据写在文件头注释里；**不再存在「名称待核对」节点**。
状态按 README 7.4~7.16、i02~i09 各轮 evidence 与前后端页面清单逐条复核，不凭印象。

## 5. 待补清单（M-01 盘点出的缺口，本轮不实现）

### 5.1 A-06 账号管理（P0）—— 已解决（M-02）

M-01 盘点时 A-06 的状态是「权限点两侧都登记了，但没有任何 Controller / Service / 页面引用它」。
M-02 已补齐，任务书要求的三项全部落地：

| 能力 | 落地位置 |
| --- | --- |
| 账号列表（分页 + 关键词/角色/状态筛选） | `GET /api/admin/accounts` |
| 新增账号 | `POST /api/admin/accounts` |
| 修改（姓名/手机/角色/状态，含停用与启用） | `PUT /api/admin/accounts/{id}` |
| 重置密码 | `POST /api/admin/accounts/{id}/reset-password` |
| 管理端页面与菜单 | `frontend-admin/src/views/admin/AccountList.vue`、`/admin/accounts` |
| 权限点常量 | `PermissionCode.ACCOUNT_MANAGE_CODE`（新增常量，**未新增权限码**） |

实测：15 条契约测试（`AccountManagementTest`）+ dev 实测，见 `docs/evidence/m02-account.md`；
02 功能结构图里 A-06 已从「缺口（红框）」改为「已实现 M-02」。

**M-02 顺带发现的关联问题**：前端菜单与按钮此前只按 `/me` 返回的 `permissions` 串判可见性，
而 `sys_role.permission` 本就不是判权依据，于是「最小角色够、但串里没写该码」的权限点看不到入口。
M-02 起前端改为「角色等级 ≥ 权限点最小角色」，与后端同口径（见 README 7.8 与 7.17）。

### 5.2 4.4 的取消与回补链路无轮次覆盖 —— I-12 已定库存口径 A

- 顾客或收银员在**待接单**取消（doc1 4.1 L186、L189）、取消后按明细回补库存（4.4 L211）、超时未支付定时扫描回补（4.4 L213）——三项**均无实现**；
- 4.4 L211「支付成功或菜品出餐后**确认扣减**」与 I-06 现状「**下单即做 DB 条件扣减**」语义冲突：I-06 比任务书扣得更早，且取消不回补；
- **I-12 已裁决口径 A**：下单即扣 DB 是唯一扣减时点；加菜复用「Redis 预扣 + DB 条件扣减」，退菜/减量按明细回补；
  `accepted_at / ready_at / settled_at` 只作确认留痕，不二次扣减；超时未支付扫描**不做**（先吃后付，自动取消会回补用餐中订单）。
  取消 / 整单回补仍归 I-14，见 README 7.20.6。
- `05-flow-settle.mmd` 里「超时未支付释放占用并回补」节点已标「无轮次覆盖」，与本条对应。

### 5.3 提示词包内部矛盾：开台 / 清台归属 —— 已裁决（I-11）

doc2.txt 里 I-11 的交付物含开台/清台接口，但同一轮硬性规则句写「开台/结账/清台属 I-12」；§2.12（I-12）的范围里又没有开台/清台。
I-11 已按 doc1 4.2 裁决并落地：

- 开台 0→1、清台 4→0 是业务流程动作，由 I-11 实现（不是「手工改状态入口」）；
- 3 待结账、4 待清台仍由 I-12 结账写入，I-11 不写、不模拟业务写入；
- 证据见 README 7.19、`docs/evidence/i11-pos-table.md` 与 `10-table-status-flow.mmd`。

### 5.4 既有偏差：DishController 的 @Min/@Max 从未生效（本轮不改）

`backend/.../controller/DishController.java` L70-71 在 `@RequestParam` 上写了 `@Min(1) @Max(100)`，
但全项目没有类级 `@Validated`，`@RequestParam` 的参数校验不会触发，`DishService` 又没有服务层校验。
结果：**后台菜品列表「每页上限 100」实际不生效，`pageSize=1000` 会被静默接受**。

M-02 的账号列表没有照抄这个写法，改为在 `AccountService.assertPage` 里手工校验成 4001。
菜品列表这一处**本轮未修**（属 I-04 范围），登记在此；修的时候照 `assertPage` 的写法补服务层校验，
不要只在 Controller 上加注解——注解在这里本来就不会生效。

### 5.5 死锁 / 锁等待没有专门的异常分支（后续轮次处理）

`GlobalExceptionHandler` 目前只按 `BizException` 与少量框架异常分类，`DeadlockLoserDataAccessException` /
`CannotAcquireLockException` 会落到通用 `Exception` 分支：HTTP 500 + code 5000 + `log.error`。行为合规，
但第 10 章「20 桌并发不超卖」的验收里，瞬时死锁会表现为 5000，对演示与排障都不友好。

**建议后续轮次**加一个专门分支：`@ExceptionHandler({DeadlockLoserDataAccessException.class, CannotAcquireLockException.class})`
→ HTTP 500 / code 5000 + 文案「系统繁忙，请重试」，日志降为 warn。这属于跨切面组件（`GlobalExceptionHandler`），
M-02 复核时明确**本轮不动**，只登记。

### 5.6 增量查询用 updated_at 但该列没有索引（I-10 登记）

`biz_order` 只有 `idx_order_store_created / idx_order_store_status / idx_order_table`，**没有 `updated_at` 索引**，
`WHERE store_id = ? AND updated_at >= ?` 只能用到 `store_id` 前缀，实际是「本店订单扫描 + 过滤」。
本轮可接受：dev 单店量级（`store_id=1` 47 单、`store_id=2` 3 单、全库 50 单）+ 200 条上限 + 只在重连与新单合并窗口触发。
要缩小范围需加 `idx_order_store_updated (store_id, updated_at)`，即改 `sql/schema.sql`，**需单独批准，本轮未做**。

## 6. 后续约定（I-10 起）

1. 每轮新增或更新功能时**同步补 mermaid**：新增接口补时序图、新增页面补流程图、状态变化补状态机；源文件仍放本目录，按 `<迭代号>-<主题>.mmd` 命名。
2. 每轮补**可入论文的截图**：仍存 `docs/evidence/shots-<迭代号>/`，本目录只做索引，不复制图片。
3. 每轮在论文「测试用例表」追加条目，累计 **≥20 条**（对应 10.4 的工作量口径）；表中每条要能指到 `docs/evidence/iXX-*.md` 的具体小节。
4. **I-16 之前做一次素材盘点**：核对图表与代码是否仍然一致（尤其 02 的功能状态、06 的字段名），过期的图必须重画而不是留旧图。
5. 图表与文档冲突时，**以 `sql/schema.sql`、`README 7.x` 与 `docs/evidence/` 为准**，先改图再改文档。

## 7. 本轮未做

- ~~未渲染 SVG~~ 已渲染，18 张 SVG 见第 8 节；
- 测试用例表已随轮次维护（31 条）；截图累计（**只数 `shots-*/` 目录**；散落 PNG 在括号里注记，不迁移、不改动既有证据文件）：
  **管理端 37** = `shots-i07` 6（`i07-admin-*`；同目录另有 3 张 `i07-customer-*` 属顾客端）+ `shots-m02` 10 + `shots-i15` 5（散落：`i03*` 8 + `i04*` 8）；
  **顾客端 18** = `shots-i06` 8 + `shots-i07` 3（`i07-customer-*`）+ `shots-i16` 的 `i16-01`（4003）/`i16-02`（4002）2（散落：`i05*` 5）；
  **后厨端 14** = `shots-i09` 5 + `shots-i10` 6 + `shots-i12` 的 `i12-08-kds-silent` 1 + `shots-i14` 的 2；
  **收银端 25** = `shots-i11` 7 + `shots-i12` 的 POS 7 + `shots-i13` 5 + `shots-i14` 的 POS 5 + `shots-i16` 的 `i16-03`（API 403）1；四端均已满足「每端 ≥8」；
  **接口文档截图 1** = `shots-i16` 的 `i16-04-swagger`（Swagger UI；**不属于四端**，不计入上面四类）；
- 时序图见 08（I-10 断线补偿）；I-11 新增 10 桌台状态流转图；I-12 新增 11 结算时序与 12 改单与库存流程；I-13 新增 13 打印流程；I-14 新增 14 退款审核与 15 交班汇总；I-15 新增 16 报表指标口径；I-16 重画 01 与 05、更新 02 与 06；I-23 新增 17 销量预测方法；I-24 新增 18 会员储值闭环；I-25 新增 19 储值小票/补打/交班打印版式。

## 8. 渲染结果（2026-12-05；I-14、I-15、I-16 更新后均已重渲染）

19 张图全部渲染成功（`mermaid-cli 12.2.0`，复用本机 Edge，未下载 Chromium），逐张 `EXIT=0`。M-01 补名时重渲染 02 与 05；M-02 把 A-06 置为已实现后重渲染 02；I-10 把 K-07 置为已实现、并新增 08 与 09；I-11 把 P-01/P-02 置为已实现并新增 10；I-12 把 P-03~P-06 置为已实现、新增 11 与 12，并重渲染 02 / 11 / 12；I-13 把 P-07 置为已实现、新增 13，并重渲染 02。07 同步改为 2→3 已实现并重渲染；I-16 重画 01 与 05、更新 02（C-07 置为已实现）与 06（14 张表），四张均重渲染；I-23 新增 17（销量预测方法）；I-24 新增 18（会员储值闭环）；I-25 新增 19（储值小票/补打/交班打印版式）：

| 文件 | 字节 | 校验 |
| --- | --- | --- |
| `rendered/01-system-architecture.svg` | 247,203 | 含「四端」「/ws/push」「14 张表」「/api/admin/report/summary」「PosRefund」「顾客端 5 秒轮询」，无「设计态」，无错误节点 |
| `rendered/02-function-structure.svg` | 233,473 | **43/43 编号全部入图**；C-07 已实现（I-16：收银端加菜并入原单 + 同桌多单分别结算；顾客端自助加菜未做）；样式落地 done 37 / partial 2 / P1 未实施 4（**无 gap 节点**，43 = 37+2+4） |
| `rendered/08-reconnect-timeline.svg` | 219,912 | 含「KDS页面」「incremental?since=cursor」「已补齐 N 单」「serverTime」，无错误节点 |
| `rendered/09-incremental-merge.svg` | 280,907 | 含「hasMore 为 true」「逐单按 orderNo 合并」「recoveredCount」「终态」，无错误节点 |
| `rendered/10-table-status-flow.svg` | 211,996 | 含「清台 4→0」「差异登记 7.19.6」「写入方 0/1」，无错误节点 |
| `rendered/11-settle-sequence.svg` | 217,194 | 含「POST /api/pos/order/checkout」「MOCKPAY:」「TABLE_STATUS(4)」「status=1」，无错误节点 |
| `rendered/12-modify-stock-flow.svg` | 227,062 | 含「4001 订单至少要保留一条有效明细」「ORDER_STATUS(old=当前, new=当前)」「DB stock=stock+n」，无错误节点 |
| `rendered/13-print-flow.svg` | 220,831 | 含「beforeprint」「BLOCKED」「第N次」「用户取消/缺纸/离线不可检测」，无错误节点 |
| `rendered/14-refund-audit-flow.svg` | 223,451 | 含「阈值判定」「待审核」「审核通过」「驳回」「refund_item」「ORDER_CANCEL」，无错误节点 |
| `rendered/15-shift-summary.svg` | 213,586 | 含「开班」「汇总」「核对」「交班」「打印交班报表」，无错误节点 |
| `rendered/16-report-metrics.svg` | 234,521 | 含「净营业额 = 毛 − 退」「Σ hours.revenue」「待审核退款」「按订单归属期」，无错误节点 |
| `rendered/17-forecast-method.svg` | 218,606 | 含「最小二乘」「Σ pay_amount」「sampleDays」「MAPE」「HALF_UP」「insufficient」「1–14」，无 `class="error-icon"` 与 `Syntax error in text` |
| `rendered/18-member-balance-flow.svg` | 233,439 | 含「deductBalance」「余额不足」「GREATEST」「会员储值」「PAY」「REFUND」，无 `class="error-icon"` 与 `Syntax error in text` |
| `rendered/19-receipt-shift-print.svg` | 236,063 | 含「memberPhoneMasked」「balance_after」「补打小票」「A4 portrait」「shift-printing」，无 `class="error-icon"` 与 `Syntax error in text` |
| `rendered/03-flow-order.svg` | 237,687 | 含「guest-token」「uk_order_idempotent」「4003 库存不足」 |
| `rendered/04-flow-kitchen.svg` | 231,811 | 含「accepted_at」「4004」「ORDER_STATUS」 |
| `rendered/05-flow-settle.svg` | 219,457 | 含「现金 / 银行卡」「模拟支付单」「3→4」「退款（P-08，I-14）」「整单取消」「交班」「实收 = Σpayment(1) − Σrefund(1)」；无「设计态」，无错误节点 |
| `rendered/06-data-model.svg` | 244,036 | 含「biz_order」「refund_record」「refund_item」「operation_log」「payment_record 支付记录 I-12 已实现」，14 张表 |
| `rendered/07-state-machine.svg` | 223,116 | 含「待接单」「已退款」「ready_at」「已实现 I-12」 |

校验方式：读 SVG 文本断言关键节点文本存在、且不含 `class="error-icon"` 与 `Syntax error in text`
（mermaid 内置样式表里本来就有 `.error-icon` 规则，只查样式名会误报）。
`.mmd` 的静态自检另有一道：双引号成对、括号配平、`subgraph`/`end` 与 `note`/`end note` 配对，10 个文件全通过。
