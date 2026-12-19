# I-21 能力补齐（2026-12-18）

> 范围：按用户确认的「方案 B 前 5 条」执行，**不做长时间压力测试**（8h 长跑仍属 I-16 证据，未重跑）：
> ① 短时高并发压测 ② 模拟支付回调接口与时延 ③ 订单评价功能 ④ 后厨打印（制作单） ⑤ 总部统一菜库（模板 + 门店下发/覆盖）。
> 不包含真实微信/支付宝支付通道对接（任务书 4.5 明确排除真实资金通道）。

## 1. 改动总览

| 能力 | 后端 | 前端 | 数据/Schema |
| --- | --- | --- | --- |
| 模拟支付回调 | `PayCallbackController`（`POST /api/pay/callback/mock`，公开 + HMAC 签名 + 时间戳窗口 300s）；`PaymentCallbackSigner`；`PosOrderService.mockCallback`；`application.yml` 新增 `payment.callback-secret`（`PAY_CALLBACK_SECRET`，未设回退 `QR_SIGN_SECRET`）与 `payment.callback-max-skew-seconds`（`PAY_CALLBACK_MAX_SKEW_SECONDS`，默认 300）；`AuthenticationFilter.PUBLIC_ENDPOINTS` 登记 | 无（后端接口，供模拟支付通道回调语义使用） | 无新表；写 `payment_record` / `biz_order` / `dining_table` / `operation_log` |
| 订单评价 | 新表 `order_review`；`OrderReview` / `OrderReviewMapper`；`OrderReviewService`；顾客端 `POST/GET /api/customer/order/{orderNo}/review`；后台 `GET /api/admin/reviews`（`review:view`，最小角色 MANAGER） | 顾客端新页面 `pages/review/review` + 订单进度页「用餐评价」面板（已结账订单显示「去评价」或已评内容）；管理端新页面 `/admin/reviews`「评价管理」+ 菜单/路由/快捷入口说明 | `order_review`（第 15 张表，`uk_review_order`）；`sql/schema.sql`、`sql/reset_dev.sql` 已同步 |
| 后厨制作单 | `KdsTicketService`；`KdsOrderController` 新增 `GET /api/kds/order/{id}/ticket` 与 `POST /api/kds/order/{id}/ticket/log`（`kds:view`）；打印日志复用 `operation_log`（`打印制作单 / 重打制作单`） | KDS 卡片新增「打印制作单」按钮（`data-testid="ticket-btn"`，字号 27px 保持后厨口径）；新打印页 `/kds/ticket/:orderId`（80mm 浏览器打印，`@media print` 只显示制作单，`beforeprint` 观测三态） | 无新表 |
| 总部统一菜库 | 模板行存 `store_id=0`（复用现有分类/菜品/SKU 接口与缓存失效）；`PermissionCode.DISH_TEMPLATE`（`dish:template`，HQ_ADMIN）；`DishTemplateService.publish`；`DishTemplateController`（`POST /api/admin/dish-templates/publish`）；`Dish`/`DishSku`/`DishCategory` 实体加 `templateId` | 菜品管理页（总部）门店选择器新增「总部菜库（模板）」选项（`storeId=0`）+ 模板提示条 +「下发到门店」弹窗（勾选门店、默认库存）；`perms.ts` 同步 `dish:template` | `dish_category` / `dish` / `dish_sku` 各加 `template_id BIGINT NOT NULL DEFAULT 0` + `(store_id, template_id, deleted)` 索引；开发库与测试库均已执行迁移 |
| 短时并发压测 | 无业务代码改动（复用现有下单链路）；脚本 `docs/evidence/scripts/i21-load-check.mjs`（结束后自动清理测试数据） | — | — |

**下发/覆盖口径**：模板只下发启用（status=1）的分类/菜品/规格；门店侧先按 `template_id` 匹配，找不到再按同名分类/菜名/规格名认领（首次下发可接管既有菜），否则新建；覆盖名称/分类/基础价/单位/简介/图片/排序/规格名与规格加价；**保留门店上下架状态与库存**（新建规格用请求的 `defaultStock`，缺省 100）；门店自建项不受影响；再次下发幂等，只更新不重复建菜；单次最多 200 家门店。

**评价口径**：仅已结账（status=3）订单可评，否则 4004；评分 1–5 星、内容选填最多 500 字；一单一条（`uk_review_order` 兜底并发），重复 4001「该订单已评价」；顾客端按订单号 + 访客令牌门店 + 令牌桌台三重校验，不一致统一 4001「订单不存在」；后台列表门店口径同订单列表（总部必传 `storeId`、店长本店，`StoreScopeInterceptor` 拦截跨店）。

**制作单口径**：仅待接单(0)/制作中(1) 可打印，已出餐/结账/终态 4004；只含未退明细且不含金额；打印记录写 `operation_log` 不改变订单状态；可观测三态 PRINTED/BLOCKED/ERROR 与 POS 小票同白名单；门店只从令牌取（带 `storeId` 4001，总部/收银员 403）；浏览器无法检测用户取消与缺纸/离线，日志只表示「已调起打印」。

## 2. 验证结果（全部为最终源码后的重跑）

| 项 | 结果 | 证据文件 |
| --- | --- | --- |
| 后端全量契约测试 | **247 通过 / 0 失败 / 0 错误 / 0 跳过**，`BUILD SUCCESS`，真实编译 205 主源码 + 25 测试源码（新增 4 个测试类 22 条：`PaymentCallbackTest` 9、`OrderReviewTest` 5、`KdsTicketTest` 4、`DishTemplateTest` 4） | `docs/evidence/i21-backend-test.txt` |
| 短时高并发下单 | 库存充足（初始 5000）、每请求独立桌台+独立幂等键、localhost 单机；**50 / 100 / 200 / 400 并发 = 750 请求全部成功（100.00%）**；QPS 86.3 / 129.6 / 136.0 / 130.9；P95 560.2 / 729.9 / 1411.3 / 2973.7 ms；**17 项校验全过**（DB 订单数 = 成功数、订单号无重复、DB 库存 = 初始 − 成功数、Redis 预扣键 = DB 库存）；结束后自动清理测试数据 | `docs/evidence/i21-load-test.txt` |
| 端到端 API 实测 | **55 项全过**：支付回调 10 样本处理时延 min 9.6 / P50 10.9 / P95 33.7 / max 33.7 ms（均 < 2000ms），幂等/签名错 403/过期 4001/未知 404；评价全链路；制作单内容/计数/状态/权限；总部菜库模板创建、首次下发、再次下发覆盖并保留门店库存与下架状态、权限拦截 | `docs/evidence/i21-feature-check.txt` |
| 前端校验 | `frontend-admin` type-check `EXIT=0`、vitest 2 文件 10 用例全过、build `EXIT=0`（新增 `ReviewList`、`KdsTicketPrint` chunk；dist 危险钩子 `__pos/__kds/__shift/__appErrors/__kdsTicket` 命中均为 0）；`frontend-customer` type-check `EXIT=0`、`build:h5` 与 `build:mp-weixin` 均 `EXIT=0` | `docs/evidence/i21-frontend-check.txt` |
| 浏览器冒烟（headless Edge） | 管理端（店长）/admin/reviews 渲染「评价管理」+ 表格；`/admin/dishes` 门店选择器含「总部菜库（模板）」；`/kds` 118 张卡片均有「打印制作单」按钮；`/kds/ticket/365` 渲染制作单与打印按钮，无控制台错误 | 本轮实测输出（未单独立文件，见对话记录） |
| 菜单可见性与路由拦截（2026-12-18 追加） | 总部管理员菜单无「桌台管理」「评价管理」（直接访问 `/admin/tables`、`/admin/reviews` 均跳 `/403`，`/pos`、`/kds` 仍 403）；店长菜单含两项且可正常打开（桌台管理/评价管理）；收银员菜单无两项且直接访问均 `/403`；控制台错误 0。评价后台接口权限收紧为 `review:view`（最小角色 MANAGER），收银员调用 403 | `docs/evidence/i21-menu-visibility.txt`、`docs/evidence/i21-backend-test.txt` |

## 3. 文档同步

- `docs/README.md`：§3.3 数据表清单 14→15 并列出 `order_review` 与 `template_id`；§7.1 公开端点新增 `POST /api/pay/callback/mock` 并补充「唯一例外」鉴权说明；§7.8 权限表新增 `dish:template`；新增 §7.24 I-21 能力补齐（接口、口径、验证证据）。
- `docs/部署说明.md`：建表数量 14→15。
- `docs/permissions.md`：权限表新增 `dish:template`（HQ_ADMIN）。
- `docs/交接卡.md`：头部状态更新并追加 §12（I-21 本轮改动、证据、运行状态）。
- `backend/.env.example`：补充可选 `PAY_CALLBACK_SECRET` / `PAY_CALLBACK_MAX_SKEW_SECONDS` 说明。

## 4. 如实登记的限制

1. **支付回调是模拟通道**：HMAC-SHA256 签名 + 时间戳窗口（默认 300 秒）+ 状态机 + 幂等，不是微信/支付宝官方验签；没有商户号、证书、真实资金链路（任务书 4.5 明确排除真实支付通道）；`PAY_CALLBACK_SECRET` 未设置时回退 `QR_SIGN_SECRET`。
2. **总部菜库**：模板行存在 `store_id=0`，复用现有菜品/分类接口；模板不含库存字段，新建规格用请求 `defaultStock`；不删除门店侧多余的自建/历史规格；每次下发全量覆盖模板来源字段并保留门店上下架与库存。
3. **评价**：只提供提交与查看，无删除/审核/回复；评价提交无图片；后台列表权限沿用 `order:view`（最小角色 CASHIER）。
4. **后厨制作单**：浏览器 80mm 打印，未接热敏/云打印硬件；用户取消与缺纸/离线不可检测；日志只代表「已调起打印」。
5. **压测口径**：单机 localhost、短时（50/100/200/400 并发各一轮，共 750 请求），不是长时间稳定性压测，也不是局域网/多机压测；400 并发时最大延迟约 3.03s（成功率仍 100%，单机 Hikari 默认连接池排队所致）。
6. **前端新增页面**：仅做了类型检查、构建、开发服务器模块编译与管理员端路由冒烟；顾客端评价页的完整点击链路以 API 实测（55 项）与构建通过为证，未在真机/小程序开发者工具中点击验证。
