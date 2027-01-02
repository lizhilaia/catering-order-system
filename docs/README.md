# 连锁餐饮点单系统 · 环境与启动说明

本文随迭代推进更新。**I-01 工程骨架与数据模型**已完成；**I-02 认证与权限**已完成（登录、令牌、默认拒绝鉴权闸门、后台登录页、权限点清单）；**I-03 门店与桌台**已完成（门店增改查停、桌台维护、二维码签名约定）；**I-04 菜品域**已完成（分类与菜品维护、SKU 规格、库存、图片上传、菜品缓存、后台分类页与菜品页）。

> **接口文档方案已变更（2026-12-03）**：任务书 2.1 原写「Knife4j 或 Swagger」，现统一改为 **springdoc-openapi 官方 Swagger UI**（`/swagger-ui.html`、`/v3/api-docs`）。原因见 4.2 节。**后续一律按 springdoc，不再使用 Knife4j。**

## 1. 环境版本

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | Temurin 21（21.0.13.1 LTS） | 构建基线；`pom.xml` 中 `maven.compiler.release` 固定为 **17**，源码按 Java 17 编写 |
| Maven | 3.9.11 | 可用 `backend/mvnw`（Maven Wrapper）免安装使用 |
| Spring Boot | 3.5.16 | 单体应用，不拆分微服务 |
| MyBatis-Plus | 3.5.19 | 另引入 `mybatis-plus-jsqlparser`（分页插件依赖） |
| MySQL | 8.0.43 | 字符集 `utf8mb4`，排序规则 `utf8mb4_0900_ai_ci` |
| Node.js | 24.16.0 | 前端构建 |
| npm | 11.13.0 | 包管理 |
| Vue | 3.5.x | 两个前端工程共用 |
| Vite | 7.3.x（管理端）/ 5.2.8（顾客端） | 顾客端受 UniApp 插件 peer 约束锁定 5.2.8 |
| Element Plus | 2.14.x | 管理端组件库 |
| UniApp | 3.0.0-5030420261029002（vue3） | 顾客端，单工程输出 H5 与微信小程序 |
| Redis | 7.x（Windows 版 `D:\Redis`） | I-04 起用于菜品缓存，**非唯一数据源**；不可用时自动降级 |

> 本轮（I-04）引入 **Redis**，仅用于菜品分类与列表缓存，不用于库存预扣（预扣属 I-06）。
> 仍未引入 WebSocket、消息队列。
>
> 两端工具链版本不一致（Vite 7.3.x / 5.2.8）为 UniApp 插件锁定所致，不要升级。

## 2. 目录结构

```
demo1/
├── sql/
│   ├── schema.sql        建表脚本（仅 CREATE TABLE IF NOT EXISTS，不含任何删除语句）
│   ├── init_data.sql     演示数据（2 门店 / 3 桌台 / 5 分类 / 8 菜品 / 11 规格 / 3 角色 / 4 账号）
│   ├── demo_data.sql     演示增强数据（仅开发库：二号店账号、扩展桌台/菜单、22 订单、评价/退款/交班、总部菜库模板）
│   └── reset_dev.sql     开发库重置（仅限开发库，会清空数据；依次导入 schema + init_data + demo_data）
├── backend/              Spring Boot 后端
│   ├── pom.xml
│   ├── mvnw / mvnw.cmd   Maven Wrapper
│   └── src/main/java/com/catering/
│       ├── CateringApplication.java
│       ├── common/       Result、PageResult、ErrorCode、BizException、GlobalExceptionHandler
│       ├── config/       MybatisPlusConfig、WebConfig、PasswordConfig
│       ├── controller/   AuthController、StoreController、DiningTableController、
│       │                 DishCategoryController、DishController、UploadController、HealthController
│       ├── service/      UserService、StoreService、TableService、DishStoreGuard、
│       │                 DishCategoryService、DishService、DishCacheService、
│       │                 ImageUploadService、OperationLogService
│       ├── mapper/       SysUserMapper、SysRoleMapper、StoreMapper、DiningTableMapper、
│       │                 DishCategoryMapper、DishMapper、DishSkuMapper、OperationLogMapper
│       ├── entity/       SysUser、SysRole、Store、DiningTable、DishCategory、Dish、DishSku、OperationLog
│       ├── dto/          LoginRequest、LoginResponse、AuthUserVO、StoreVO、StoreSaveRequest、
│       │                 StoreStatusRequest、TableVO、TableSaveRequest、
│       │                 DishCategoryVO、DishCategorySaveRequest、DishVO、DishSaveRequest、
│       │                 DishSkuVO、DishSkuSaveRequest、SkuStockRequest、StatusRequest、DishSort
│       ├── security/     JwtUtil、AuthenticationFilter、StoreScopeInterceptor、UserContext、
│       │                 LoginUser、PermissionCode、RequirePermission、QrSignUtil
│       └── common/       含 DiningTableStatus（桌台状态枚举）
├── frontend-admin/       Vite + Vue3 + TS + Element Plus，登录页 + 后台门店/桌台/分类/菜品页
│                         + /pos 桌台总览（I-11）、/kds 看板（I-09）；菜品规格在菜品编辑抽屉内维护
├── frontend-customer/    UniApp 骨架，含一个空白首页
└── docs/
    ├── README.md         本文件
    ├── permissions.md    权限点清单（唯一引用来源）
    └── evidence/         各迭代实测记录（含 i04-dish.md）
```

## 3. 数据库

### 3.0 库名约定

| 库名 | 用途 | 是否可写 |
| --- | --- | --- |
| `catering_order_dev` | 后续全部迭代的开发库，由 `reset_dev.sql` 初始化（基础数据 + 演示增强数据） | 可写 |
| `catering_order_test_iso` | 契约测试专用库，干净基线 = `schema.sql` + `init_data.sql`（不含演示增强数据） | 测试可写 |
| `catering_order_legacy` | 早期演练遗留库，**保留只读**，不删、不复用、不作为基线 | 只读 |

脚本、`application.yml` 与本文档统一使用 `catering_order_dev`；`catering_order_legacy` 仅供查阅历史数据，任何脚本都不应指向它。
`catering_order_test`（历史测试库）与 `catering_order_i08_test` 已于 2026-12-18 清理删除；当前只保留开发库、测试专用库与只读归档 legacy 三座库。

### 3.1 首次导入（空库或已有库）

`schema.sql` 只建表，不含删除能力，可安全重复执行：

```bash
mysql -uroot -p < sql/schema.sql
mysql -uroot -p < sql/init_data.sql
```

脚本开头会 `CREATE DATABASE IF NOT EXISTS catering_order_dev`，无需手工建库。

演示环境如需更丰富的最近一周数据，可在 `init_data.sql` 之后追加执行（**仅开发库，勿导入测试库**）：

```bash
mysql -uroot -p < sql/demo_data.sql
```

### 3.2 开发库重置（会清空数据）

```bash
cd sql
mysql -uroot -p < reset_dev.sql
```

**仅限开发库 `catering_order_dev`。** 该脚本会建库（若不存在）、DROP 本库全部十七张表后重建并写入演示数据；内部依次 `SOURCE schema.sql` / `SOURCE init_data.sql` / `SOURCE demo_data.sql`，因此需在 `sql/` 目录下执行。执行后开发库为「基础演示 + 演示增强」：2 门店 / 6 账号 / 10 桌台 / 11 分类 / 32 菜品 / 35 规格 / 22 订单 / 12 评价 / 2 退款 / 4 已交班记录，日期相对执行日生成（今天及近 6 天）。清理前后的表行数、逻辑校验与 40 项 API 实测见 `docs/evidence/demo-data-cleanup.txt`。

### 3.3 数据表清单（17 张）

`sys_role`、`store`、`sys_user`、`dining_table`、`dish_category`、`dish`、`dish_sku`、`biz_order`、`order_item`、`payment_record`、`refund_record`、`refund_item`、`shift_record`、`operation_log`、`order_review`、`member`、`member_transaction`

> I-21 起：`order_review` 为新增的第 15 张表（一单至多一条评价）；`dish_category` / `dish` / `dish_sku` 各新增 `template_id` 列（总部菜库模板主键，0 表示门店自建）。开发库与测试库已同步执行迁移，`sql/schema.sql` 与 `sql/reset_dev.sql` 已更新。

> I-24 起：`member`（会员）与 `member_transaction`（会员余额流水）为第 16、17 张表；会员按门店隔离（`uk_member_store_phone(store_id, phone)`，手机号仅店内唯一、两店可同号），不提供删除接口只停用；`payment_record.method` 新增 `5 会员储值`（列定义不变，仅注释追加）；`init_data.sql` 的 MANAGER 授权展示串追加 `member:view,member:manage`。`demo_data.sql` **不预置会员**（演示现场开卡或由 `i24-member-check.mjs` 自建自清）；建表与核对见 `docs/evidence/i24-ddl.txt`。

所有业务表均含 `store_id`、`created_at`、`updated_at`、`deleted`；金额字段统一 `decimal(10,2)`；不使用物理外键。

I-02 起 `init_data.sql` 额外写入 **S002 二号店（隔离验证店）**，仅含一个桌台（B01）且不配置账号，用于验证店长跨店访问返回 403。**`demo_data.sql` 仅用于开发库演示**：它为二号店补上 `manager02` / `cashier02` 账号，并把两店扩展为 S001 A01–A06、S002 B01–B04 与更丰富的菜单、订单、评价、退款、交班记录和总部菜库模板；契约测试库 `catering_order_test_iso` 只导入 `schema.sql` + `init_data.sql`（2 门店 / 3 桌台 / 5 分类 / 8 菜品 / 11 规格 / 3 角色 / 4 账号），不导入 `demo_data.sql`。

I-04 起两店都有独立菜单：S001 有 3 个分类（热菜/凉菜/主食）5 个菜品（多规格、售罄、已下架、双规格各一例），S002 有 2 个分类（二号店·招牌/二号店·饮品）3 个菜品。两店菜品名完全不同，用于验证「A 店桌码只显示 A 店菜品」。

### 3.4 演示账号（仅开发环境）

| 用户名 | 口令 | 角色 | 所属门店 | 说明 |
| --- | --- | --- | --- | --- |
| admin | Admin@123 | 总部管理员（HQ_ADMIN） | 总部（store_id=0） | 可跨门店 |
| manager01 | Store@123 | 店长（MANAGER） | 一号店 S001 | 只能访问本店数据 |
| cashier01 | Cashier@123 | 收银员（CASHIER） | 一号店 S001 | 仅收银相关权限 |
| manager02 | Store@123 | 店长（MANAGER） | 二号店 S002 | 二号店店长（由 `demo_data.sql` / `reset_dev.sql` 写入，**仅开发库演示数据**；`init_data.sql` 与测试库没有） |
| cashier02 | Cashier@123 | 收银员（CASHIER） | 二号店 S002 | 二号店收银员（由 `demo_data.sql` / `reset_dev.sql` 写入，**仅开发库演示数据**；`init_data.sql` 与测试库没有） |
| manager_off | Store@123 | 店长（MANAGER） | 一号店 S001 | **已停用**，登录返回 4005 |

口令以 BCrypt 加盐哈希存储，接口永不返回 `password`。

> 登录页 `/login` 底部提供「演示账号 · 点击一键填入」：4 张角色卡片（总部管理员 `admin`、店长 `manager01`、收银员 `cashier01`、二号店店长 `manager02`），桌面 2×2 等宽、≤520px 单列；点击即把对应用户名与口令写入表单（不自动提交），仅用于演示，公网部署前应移除该区块并更换全部口令。实测见 `docs/evidence/login-demo-fill.txt`（10 项）。登录页视觉升级（暖橙品牌卡、玻璃特性行、演示角色卡片）的桌面/移动端实测与截图见 `docs/evidence/login-ui-redesign.txt`（15 项）与 `docs/evidence/shots-login/login-1440.png`、`login-375.png`。

### 3.5 订单号规则

门店编码 + `yyyyMMdd` + 四位序号，例如 `S001202612020001`。I-06 已实现：发号器用 Redis `INCR catering:order:no:{storeCode}:{yyyyMMdd}`，键不存在时以当日 `MAX(order_no)` 播种（SET NX）、48 小时 TTL；撞 `uk_order_no` 时整单换号重试一次。

## 4. 后端启动

**启动前必须先设置 `QR_SIGN_SECRET`**（二维码签名密钥），否则后端启动直接失败——该密钥没有默认值，代码里也不写兜底值。生成方式：

```bash
openssl rand -base64 32
```

PowerShell 无 openssl 时：

```powershell
[Convert]::ToBase64String((1..32 | ForEach-Object { Get-Random -Max 256 }))
```

每台开发机、每个环境各用一把，不要提交到仓库。**轮换该密钥会让已打印的桌台二维码全部失效，须全部重打**。`backend/.env.example` 列出全部环境变量。

> `DB_PASSWORD`、`JWT_SECRET`、`QR_SIGN_SECRET` **三项没有默认值**，未设置时后端启动直接失败。
> `JWT_SECRET` 一旦公开，任何人都能离线签发合法令牌冒充任意角色（含总部管理员），且同一环境内须保持固定。

```bash
cd backend
$env:DB_PASSWORD  = "<本机 MySQL 口令>"     # PowerShell；bash 用 export
$env:JWT_SECRET   = "<32 字节以上随机串>"
$env:QR_SIGN_SECRET = "<粘贴这里>"
# 方式一：使用 Maven Wrapper（推荐，无需本机装 Maven）
mvnw.cmd spring-boot:run          # Windows
./mvnw spring-boot:run            # macOS / Linux

# 方式二：本机已装 Maven
mvn spring-boot:run

# 方式三：打包后运行
mvnw.cmd -DskipTests package
java -jar target/catering-backend-0.1.0-SNAPSHOT.jar
```

启动日志首行会打印实际连接的数据库名（`=== 连接数据库: xxx ===`），跑测试或演示前先确认一次没连错库。

默认端口 `8080`。数据库连接通过环境变量覆盖，无需改代码：

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `DB_PASSWORD` | **无，必填** | 本机 MySQL 口令；未设置时启动失败 |
| `JWT_SECRET` | **无，必填** | 令牌签名密钥，至少 32 字节；泄露即可伪造任意角色令牌；同环境内须固定 |
| `QR_SIGN_SECRET` | **无，必填** | 桌台二维码 HMAC 签名密钥，至少 32 字节；未设置时启动失败 |
| `DB_HOST` | `localhost` | |
| `DB_PORT` | `3306` | |
| `DB_NAME` | `catering_order_dev` | |
| `DB_USERNAME` | `root` | |
| `REDIS_HOST` | `localhost` | 菜品缓存用 Redis（I-04） |
| `REDIS_PORT` | `6379` | |
| `REDIS_PASSWORD` | 空 | 本机演示 Redis 无口令 |
| `UPLOAD_DIR` | `uploads` | 菜品图片落盘根目录；对外映射为 `/uploads/**` |

### 4.0 Redis 启动（I-04 起）

Redis 计划任务已禁用，需要时手动启动：

```powershell
D:\Redis\RedisService.exe run --foreground -c D:\Redis\redis.conf --dir D:\Redis\data
# 另开一个窗口自检
D:\Redis\redis-cli.exe -p 6379 ping    # 期望 PONG
```

**Redis 不是必需品**：菜品接口在 Redis 不可用时自动降级直查数据库（日志打 `WARN ... 降级直查数据库`），仍返回 HTTP 200。缓存细节见 7.9，图片上传见 7.10。

> **例外：下单链路 fail-closed（I-06）**。`POST /api/customer/order` 依赖 Redis 做桌台锁、库存预扣与发号，Redis 不可用时返回 **5000**，不做「无锁直连数据库」的降级——降级会让并发窗口绕过预扣，与防超卖的目标相悖。

> **测试库隔离（固定规则）**：后端契约测试一律跑在独立库 `catering_order_test_iso`（`src/test/resources/application-test.yml` + 各类 `@ActiveProfiles("test")`），测试类不得继承指向开发库的数据源。开发库 `catering_order_dev` 只允许 `init_data.sql` 与手工验证写入。
> 历史库 `catering_order_test`（曾被长期无清理的测试写脏）与 `catering_order_i08_test` 已于 2026-12-18 清理删除；需要临时换库时用 `TEST_DB_NAME` 覆盖，不改配置文件。测试专属库 `catering_order_test_iso` 的干净基线为 `schema.sql` + `init_data.sql`，不导入 `demo_data.sql`。
> `OrderCreationTest` / `DishDomainTest` / `CustomerBrowsingTest` / `StoreAndTableTest` / `PushFailureIsolationTest` 五个类都已带 `@AfterEach`，按各自造的门店 / 桌台 / 菜品 / 分类主键或命名前缀精确清理，跑完回到初始状态（8 菜品 / 11 规格 / 5 分类 / 2 门店 / 3 桌台 / 0 订单 / 0 操作日志）。首次运行前建库并导入（把 3.1 脚本里的库名换成测试库）：

```powershell
mysql -uroot -proot -e "CREATE DATABASE IF NOT EXISTS catering_order_test_iso CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"
# 再以 catering_order_test_iso 为目标库导入 schema.sql 与 init_data.sql（库名要先替换）；mvnw test 走 application-test.yml
```

测试用固定密钥写在 `application-test.yml`，不复用开发或生产密钥。若开发库被误写入，用 `init_data.sql` 重建并在交接卡记录，不手工改回去。

### 4.1 验证

```bash
curl http://localhost:8080/api/health
```

期望返回：

```json
{"code":0,"message":"操作成功","data":{"status":"up"},"timestamp":1796215500000}
```

`/api/health` 是公开探针，返回体不含业务数据、不做写操作、不暴露服务名/版本/主机名/依赖或数据库连接状态。需要库连通性探测时另建需登录的 `GET /api/admin/health/db`，不并入公开端点。

访问不存在的路径（如 `/api/not-exist`）返回 **HTTP 404**，响应体为统一结构：

```json
{"code":404,"message":"请求的资源不存在","data":null,"timestamp":...}
```

未捕获异常返回 **HTTP 500**，响应体 `code` 为 `5000`。两者都不允许出现 HTTP 200 包裹错误的情况。

### 4.2 接口文档（springdoc-openapi 官方 Swagger UI）

```text
http://localhost:8080/swagger-ui.html
http://localhost:8080/v3/api-docs/admin
```

> **方案变更说明**：任务书 2.1 原写「Knife4j 或 Swagger」。实测 Knife4j 4.5.0（最后一个版本）无法用于本项目：其内置 springdoc 2.3.0 在 Spring Boot 3.5 / Spring Framework 6.2 下抛 `NoSuchMethodError: ControllerAdviceBean.<init>(Object)`；改指定 springdoc 2.8.x 后，Knife4j 自身的 `Knife4jOpenApiCustomizer` 又调用了 springdoc 的已删方法 `getGroupConfigs()`。两者互斥且无可用兼容版本，故改用 springdoc 2.8.17 官方 UI。接口仍用 OpenAPI 3 注解标注错误响应（401/403/400/404/500）。**后续迭代一律按 springdoc，不再引入 Knife4j。**

## 5. 前端启动

### 5.1 管理端（admin / pos / kds 三端共用工程）

```bash
cd frontend-admin
npm install
npm run dev          # http://localhost:5173
```

| 路径 | 页面 |
| --- | --- |
| http://localhost:5173/admin | 管理后台首页 |
| http://localhost:5173/admin/stores | 门店管理 |
| http://localhost:5173/admin/tables | 桌台管理 |
| http://localhost:5173/admin/dish-categories | 分类管理（I-04） |
| http://localhost:5173/admin/dishes | 菜品管理 + 规格编辑抽屉（I-04） |
| http://localhost:5173/pos | 收银台 · 桌台总览（I-11） |
| http://localhost:5173/kds | 后厨看板（I-09） |

`/api` 已配置代理到 `http://localhost:8080`。其他命令：`npm run build`（含 `vue-tsc` 类型检查）、`npm run type-check`。

### 5.2 顾客端（UniApp）

```bash
cd frontend-customer
npm install
npm run dev:h5            # H5，http://localhost:5174
npm run dev:mp-weixin     # 微信小程序，产物在 dist/dev/mp-weixin
npm run build:h5          # H5 生产构建
npm run build:mp-weixin   # 小程序生产构建
```

## 6. 统一响应约定

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `code` | int | 业务状态码，`0` 表示成功 |
| `message` | string | 可直接展示的提示信息 |
| `data` | object | 业务数据，可为空；分页时含 `list`、`total`、`pageNum`、`pageSize` |
| `timestamp` | long | 服务端毫秒时间戳 |

**HTTP 状态与 `code` 双写一致**（第 6.1 条状态码表编号与含义不变，仅补充传输层映射）：

| HTTP | code | 含义 |
| --- | --- | --- |
| 200 | 0 | 成功 |
| 401 | 401 | 未登录 / 令牌无效或过期 |
| 403 | 403 | 越权 / 跨门店 |
| 404 | 404 | 请求的资源不存在 |
| 400 | 4001–4005 | 业务拒绝（参数校验 4001、桌台不可用 4002、库存不足 4003、订单状态不允许 4004、账号或密码错误 4005），body 保留具体业务码 |
| 500 | 5000 | 服务异常 |

前端 axios 拦截器按 HTTP 状态分流：`401` 清令牌并跳登录页，`403` 提示无权限，其余读取 body 的 `code` 与 `message`。

## 7. 认证与权限（I-02）

### 7.1 接口

认证是四端共用的**公共入口**，路径不带端前缀（任务书 6.2：认证类接口与端前缀并列，不编入编号序列）。

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/auth/login` | 公开 | 用户名 + 口令换取令牌，有效期 12 小时；返回 `token`、`expiresIn`、`expiresAt`、`user` |
| GET | `/api/auth/me` | 需令牌 | 返回当前账号、角色、门店、权限，并带 `expiresAt` |
| POST | `/api/auth/logout` | 需令牌 | 语义占位，前端清本地令牌 |
| GET | `/api/health` | 公开 | 依赖探针，返回体固定为 `{"status":"up"}` |
| GET | `/api/admin/stores` | 需令牌 | 门店列表（分页，I-03 实现） |
| GET | `/api/admin/stores/{storeId}` | 需令牌 | 门店详情，I-03 门店管理的提前实现（见 7.4） |

令牌放在请求头 `Authorization: Bearer <token>`。

**鉴权口径为「默认拒绝 + 白名单」**：`/api/**` 下除下表登记在案的公开端点外，一律要求令牌，缺失/非法/过期返回 HTTP 401 + code 401。未登记的路径同样先返回 401，不再依赖逐个登记受保护前缀——「漏登记」不会再变成「默认放行」。

闸门由 `AuthenticationFilter`（Servlet 过滤器）实现而非 `HandlerInterceptor`：拦截器只在请求已匹配到控制器后才执行，未匹配的路径会被 MVC 直接抛 404 而跳过鉴权；过滤器运行在 MVC 之前，才能保证未登记路径也是 401。带合法令牌访问不存在的路径仍返回 404（见 4.1），两条口径不冲突。

| 公开路径 | 原因 |
| --- | --- |
| `POST /api/auth/login` | 登录：唯一的口令换令牌入口 |
| `POST /api/customer/guest-token` | 扫码换访客令牌（I-05 实现；须校验二维码签名） |
| `POST /api/pay/callback/mock` | **I-21 新增**：模拟支付回调，以 HMAC-SHA256 签名（`payNo\|timestamp`）+ 时间戳窗口鉴权，不依赖登录令牌（见 7.24） |
| `GET /api/health` | 依赖探针：返回体不含业务数据，不做写操作 |
| `GET /uploads/**` | **I-04 新增**：菜品图片只读访问。顾客端 `<img>` 无法携带令牌，且图片本身即公开展示内容；只映射 GET，落盘路径全部由服务端生成（UUID 文件名），静态资源解析器会把 `../` 逃逸限制在 uploads 根内 |
| `/v3/api-docs/**` | 接口文档数据 |
| `/swagger-ui/**`、`/swagger-ui.html` | 接口文档 UI |
| 静态资源、错误页 | 不在 `/api` 之下，不经过鉴权闸门 |

白名单准入标准：**只有「返回体不含任何业务数据、不做写操作」的端点才可进入**，业务接口一律不在白名单内。白名单逐条登记并注明原因，唯一来源是 `AuthenticationFilter.PUBLIC_ENDPOINTS`；新增公开路径必须同时改该清单与本节表格，并在交接卡写明理由，不接受「先放行、后补登记」。

> **唯一例外（I-21）**：`POST /api/pay/callback/mock` 是模拟支付通道的服务端回调入口，无法携带员工/访客令牌，因此以 HMAC-SHA256 签名（`payNo|timestamp`）+ 300 秒时间戳窗口鉴权；未通过验签一律 403 且不写任何数据，返回体仅含支付单号、订单号与支付状态，不暴露金额与收银信息。它只推进「订单已出餐且支付单待支付」的模拟支付单，不接任何真实资金通道。

### 7.2 角色与门店隔离

角色编码全链路统一（`sys_role.role_code`、`sys_user.role_code`、令牌声明、`/api/auth/me` 返回值、前端 `landing.ts` 与 `user.ts` 均用同一套），**代码里不得出现裸字符串角色码参与判断**：

| 角色编码 | 门店范围 | 说明 |
| --- | --- | --- |
| `HQ_ADMIN` 总部管理员 | 任意门店 | 权限 `admin:*` |
| `MANAGER` 店长 | 仅令牌门店 | 跨店一律 403，且不返回任何数据 |
| `CASHIER` 收银员 | 仅令牌门店 | 跨店一律 403 |

> 旧角色码 `HQ` 已废弃（2026-12-03 全链路改名）。后端常量 `LoginUser.ROLE_HQ_ADMIN`，前端常量 `user.ts` 的 `ROLE_HQ_ADMIN`。

**判权唯一依据 = 角色等级 ≥ 权限点最小角色**（`CASHIER` 1 < `MANAGER` 2 < `HQ_ADMIN` 3），总部 `admin:*` 通配全部权限点。**`sys_role.permission` 的权限串只用于 `/api/auth/me` 展示与前端菜单渲染，不参与判权，也不是安全边界**——即使库里给某角色授了某权限码，服务端仍按角色等级拒绝。`init_data.sql` 的授权串仍与权限点清单保持一致，只为防止误导，不承担鉴权职责。

- **门店标识只从令牌解析**，任何接口都不读取前端传入的 `storeId` 作为权限依据；
  请求中若显式携带 `storeId`（参数或 `X-Store-Id` 头），与令牌门店不一致即 403。
- 角色与权限以服务端判定为准（`sys_role.permission`），前端仅作菜单展示控制。
- 令牌载荷只放用户主键/角色/门店，每次请求以用户主键重新查库，账号停用即时生效（以一次主键查询换停用即时生效，为设计权衡，不加缓存）。

### 7.3 前端

登录页 `/login`、Pinia `user` store、路由守卫、按 `/api/auth/me` 返回的 `permissions` 渲染菜单。菜单项只绑定当前已存在的路由（`/admin`、`/pos`、`/kds`），具体业务菜单待各页面就绪后追加。

**登录落地页按角色显式配置**（`src/router/landing.ts` 的 `DEFAULT_ROUTE_BY_ROLE`），不用「第一个可访问菜单」的顺序推导：`HQ_ADMIN`/`MANAGER` → `/admin`，`CASHIER` → `/pos`。菜单排序变化时不会改变登录落点。

### 7.4 门店与桌台接口（I-03）

路径统一用复数 `/api/admin/stores`、`/api/admin/tables`，`StoreVO` 不另起字段。

| 方法 | 路径 | 权限点 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/admin/stores` | `store:view` | 分页列表。总部返回全部；店长只返回本店一条，**过滤在 SQL 层**（`where id = token.storeId`），`total` 是过滤后的数量，不泄露门店总数 |
| GET | `/api/admin/stores/{storeId}` | `store:view` | 详情；店长跨店 403 |
| POST | `/api/admin/stores` | `store:manage` | 新增，编码全局唯一、创建后不可改 |
| PUT | `/api/admin/stores/{storeId}` | `store:manage` | 修改名称/地址/电话 |
| PATCH | `/api/admin/stores/{storeId}/status` | `store:manage` | 停用与启用；门店下仍有桌台时拒绝（4004） |
| GET | `/api/admin/tables` | `table:manage` | 分页；店长只返回本店，总部可用 `storeId` 过滤 |
| POST | `/api/admin/tables` | `table:manage` | 新增，状态固定为 0 空闲；桌号门店内唯一 |
| PUT | `/api/admin/tables/{tableId}` | `table:manage` | 修改桌号、区域、人数；**不接受状态入参** |
| DELETE | `/api/admin/tables/{tableId}` | `table:manage` | 仅空闲桌台可删（逻辑删除） |
| GET | `/api/admin/tables/{tableId}/qr-code` | `table:manage` | 返回 `pages/menu?storeId=..&tableId=..&sig=..`；越店 403，不返回密钥 |
| POST | `/api/customer/guest-token` | 公开 | **I-05**：扫码换访客令牌，见 7.6 |
| GET | `/api/customer/dish-categories` | 访客令牌 | **I-05**：顾客端分类，见 7.6 |
| GET | `/api/customer/dish/list` | 访客令牌 | **I-05**：顾客端整店菜单（不分页），见 7.6 |
| GET | `/api/customer/dish/{dishId}` | 访客令牌 | **I-05**：顾客端菜品详情（含只读规格），见 7.6 |

`store:view` 最小角色 MANAGER、`store:manage` 最小角色 HQ_ADMIN、`table:manage` 最小角色 MANAGER，与服务端判定同源（见 7.8）。店长调门店写接口由权限点直接判 403，不存在「权限点通过后再补一道布尔判断」。

> I-04 起 `dish:view` 最小角色为 **CASHIER**（I-12 开单加菜须能读菜品），`dish:manage` 仍为 MANAGER；菜品接口见 7.9 节。

分页字段沿用 `PageResult`（`pageNum`、`pageSize`、`total`、`list`），默认每页 20 条。写操作在 `@RequirePermission` 之上再加「仅总部」判定，店长调用返 403。

**前端门店切换器只对总部渲染**：店长端不渲染该控件（不是置灰禁用——禁用态仍暗示存在切换能力），门店列表接口直接复用，不另建 `/api/admin/stores/options`。

### 7.5 桌台状态（四处对齐）

状态为「数字 + 中文名 + 颜色」，四个来源必须一致：`schema.sql` 的 `dining_table.status` 注释、`DiningTableStatus` 枚举、前端 `src/constants/tableStatus.ts`、任务书 4.2 表12。

| 值 | 名称 | 颜色 | 写入方（谁产生谁写） |
| --- | --- | --- | --- |
| 0 | 空闲 | 绿 | **I-11 清台完成（4→0）**；I-03 新建桌台时写 0 |
| 1 | 已开台 | 蓝 | **I-11 开台（0→1）** |
| 2 | 已下单 | 黄 | I-06 下单成功（未开台桌也直接置 2、不经过 1，差异见 7.19.6） |
| 3 | 待结账 | 红 | I-12 发起结账（未实现） |
| 4 | 待清台 | 灰 | I-12 结账完成（未实现） |

状态与产生它的事务同生共死，失败一起回滚。**不提供任何手工改状态的接口或后台入口**；I-11 只实现开台/清台两个业务流程动作（0/1），3/4 由 I-12 写，本轮不写、不模拟业务写入。I-03 只在新建桌台时写 0。前端只读映射接口/WS 给的状态值，不推导、不修正；模板禁止出现裸数字，一律引用 `tableStatus.ts`。

### 7.6 桌台二维码与访客令牌

二维码内容 `pages/menu?storeId={storeId}&tableId={tableId}&sig={sig}`，其中
`sig = Base64Url(HMAC-SHA256("{storeId}|{tableId}", qr.sign-secret))`。

`sig` 由 `GET /api/admin/tables/{tableId}/qr-code` 按主键实时计算，**库里不存二维码内容**（`dining_table` 已删除 `qr_code` 列）——避免过期签名成为第二份真相。若将来打印需要缓存，缓存放 Redis 并带 TTL，不入库。签名密钥 `QR_SIGN_SECRET` 无默认值，未配置时启动失败。

**管理端二维码渲染与自动弹出（2026-12-19）**：`sig` 不含时间戳，同一 `storeId|tableId` 永远算出同一签名，所以二维码**永久有效**（`dining_table` 仍不存二维码，实时计算）。管理端「桌台管理」用前端依赖 `qrcode`（`frontend-admin/package.json`）把桌码渲染成 PNG 二维码图片：
- 列表每行「二维码」打开弹窗：门店名 + 桌号 + 区域 + 260px 二维码图片 + 扫码链接 + 「复制链接」「下载 PNG」（`桌台{桌号}-二维码.png`）。
- **新增桌台成功后自动弹出该桌二维码**（新增接口返回的 `TableVO.qrCode` 直接使用，不再请求一次）。
- 编码内容是顾客端 H5 完整链接：`${VITE_CUSTOMER_H5_BASE:-http://localhost:5174}/#/pages/index/index?storeId=..&tableId=..&sig=..`（H5 hash 路由，`pages/index/index` 的 `onLoad` 识别 query 后自动换访客令牌进入点餐页）；基址默认 `http://localhost:5174`，可用前端环境变量 `VITE_CUSTOMER_H5_BASE` 覆盖。
- 永久有效的边界：改桌号/区域/人数不影响旧码（绑定 `tableId`）；删除桌台（逻辑删除，同名重建为新 id）旧码失效；更换 `QR_SIGN_SECRET` 全部旧码失效；门店停用或桌台待结账/待清台时扫码返回 4002（可用性限制，不是二维码失效）。
- 实测（无头 Edge：弹窗渲染、jsQR 真实解码、H5 换访客令牌并拉菜单、下载 PNG 解码）见 `docs/evidence/table-qr-auto.txt`（16 项）；单测见 `frontend-admin/tests/tableQr.spec.ts`（5 条）。

接口约束：只接受令牌所属门店的 `tableId`，越店返回 403；响应内容只有 `pages/menu?storeId=..&tableId=..&sig=..` 这一串，**不返回密钥，也不会返回其他门店的码**。二维码贴在桌上本就对顾客公开，真正需要保密的是 `QR_SIGN_SECRET` 本身，因此不单设权限点，沿用 `table:manage`。

**密钥轮换即全部重打**：`QR_SIGN_SECRET` 一旦更换，已打印并贴出的所有桌台二维码立即失效（签名对不上，I-05 换令牌会被拒），必须重新生成并重打全部桌台码。轮换前先确认无可用的旧码，轮换窗口放在非营业时段。

I-05 的 `POST /api/customer/guest-token`（白名单、已登记）校验 `sig` 与桌台可用状态后，签发 30 分钟、`scope=guest`、绑定 storeId+tableId 的令牌；缺 sig 一律拒绝。该端点已由 I-05 实现，详见 7.12。

### 7.7 门店接口的定位

`GET /api/admin/stores/{storeId}` 在 I-02 作为门店隔离的只读探针提前实现，I-03 已补全列表、新增、修改、停用，**沿用同一路径与同一 `StoreVO`**，未另起一套。

### 7.8 权限点清单（唯一引用来源）

| 文件 | 作用 |
| --- | --- |
| `backend/src/main/java/com/catering/security/PermissionCode.java` | 后端权威枚举：权限码、中文名、所属端、最小可访问角色 |
| `frontend-admin/src/auth/perms.ts` | 前端常量，与后端枚举一一对应，菜单/按钮只引用常量 |
| `docs/permissions.md` | 文档快照 |

| 权限码 | 中文名 | 所属端 | 最小可访问角色 |
| --- | --- | --- | --- |
| `admin:*` | 全部权限 | admin | HQ_ADMIN |
| `store:view` | 门店查看 | admin | MANAGER |
| `store:manage` | 门店维护 | admin | HQ_ADMIN |
| `table:manage` | 桌台维护 | admin | MANAGER |
| `dish:view` | 菜品查看 | admin | CASHIER |
| `dish:manage` | 菜品与规格维护 | admin | MANAGER |
| `dish:template` | 总部菜库模板 | admin | HQ_ADMIN |
| `review:view` | 评价管理 | admin | MANAGER |
| `member:view` | 会员查看 | admin | MANAGER |
| `member:manage` | 会员维护 | admin | MANAGER |
| `account:manage` | 员工账号维护 | admin | MANAGER |
| `report:view` | 统计报表 | admin | MANAGER |
| `order:view` | 订单查询 | admin | CASHIER |
| `table:open` | 开台清台 | pos | CASHIER |
| `order:create` | 前台开单 | pos | CASHIER |
| `order:settle` | 结算收款 | pos | CASHIER |
| `refund:apply` | 发起退款 | pos | CASHIER |
| `refund:audit` | 退款审核 | pos | MANAGER |
| `kds:view` | 后厨看板 | kds | MANAGER |

`/api/auth/me` 返回的 `permissions` 由角色配置派生，并按本清单归一化（丢弃清单外的码）。**I-09 后厨看板直接引用 `kds:view`，不再另行约定。**

**判权只有一条规则**：当前角色等级 ≥ 权限点的最小角色（`CASHIER` 1 < `MANAGER` 2 < `HQ_ADMIN` 3），总部 `admin:*` 通配全部。判权实现在 `StoreScopeInterceptor.isGranted` 一处，新增接口只标注权限码。

**不得用布尔旁路补充判权**：曾经用 `@RequirePermission(hqOnly = true)` 表达「门店写操作仅总部」，结果权限点清单写 `store:manage = MANAGER`、服务端另拦一道，两套并行必然改漏一处。**能用权限点表达的判断，一律改权限点的最小角色**，不要在注解或拦截器里加第二个开关；这条同时写在 `RequirePermission` 的类注释与 `docs/permissions.md` 头部，代码注释会随重构丢失，本文件不会。

#### 7.8.1 前端可见性口径（M-02 起）

判权只有一条规则：**角色等级 ≥ 权限点最小角色**（CASHIER 1 < MANAGER 2 < HQ_ADMIN 3）。
前端菜单与按钮的可见性从 M-02 起与后端同口径：`frontend-admin/src/auth/perms.ts` 提供 `roleLevelOf` 与
`minRoleLevelOf`，`stores/user.ts` 的 `can(permission)` = 「权限串里显式有（含 `admin:*` 通配）」或「等级够」，
`router/menus.ts` 的菜单过滤与页面里的按钮都改用它。

- `/me` 返回的 `permissions` 来自 `sys_role.permission`，**只用于展示**，不是安全边界；
- 典型场景：`MANAGER` 的角色串里**没有** `account:manage`，但该权限点的最小角色就是 MANAGER，
  所以店长能看到「员工账号」菜单——这是预期结果，不是漏配；
- 三种角色实测（`docs/evidence/m02-account.md` 4.1 节）：与"只看权限串"的旧规则相比，
  **只有店长多出「员工账号」一项**，总部（9 项）与收银员（4 项）零增量；
- 前端只是展示控制，服务端仍按 `@RequirePermission` 独立判定：前端藏起来的按钮，后端一样会拒。

- **会员管理菜单（I-24）**：`/admin/members`「会员管理」权限 `[admin:*, member:view]`（最小角色 MANAGER），收银员不可见（与 I-22 收银菜单收口一致）；总部与店长可见。

- **菜单可见性 ≠ 接口权限（I-22）**：自 I-22 起「分类管理」「菜品管理」菜单权限由 `dish:view` 改为 `dish:manage`（最小角色 MANAGER），`CASHIER` 侧栏不再出现这两项；但后端 `dish:view` 仍对 `CASHIER` 开放（POS 开单读菜品接口需要），`cashier01` 令牌调 `GET /api/admin/dishes`、`GET /api/admin/dish-categories` 仍返回 200。菜单收口只在前端菜单层，`PermissionCode` / `perms.ts` / `permissions.md` 与后端判权均未改；收银员直达 `/admin/dishes`、`/admin/dish-categories` 由路由守卫落 `/403`。

### 7.9 菜品与分类接口（I-04）

路径用复数 `/api/admin/dish-categories`、`/api/admin/dishes`，规格作为菜品子资源 `/api/admin/dishes/{dishId}/skus`，不单独成页。参照任务书「第 6.2 条 + 方法 + 路径」引用，不用接口编号。

| 方法 | 路径 | 权限点 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/admin/dish-categories` | `dish:view` | 分类分页；**pageSize 上限 100**（菜品编辑抽屉的分类下拉直接复用本接口，不另建 `/options`） |
| POST | `/api/admin/dish-categories` | `dish:manage` | 新增；同店分类名唯一，冲突 4001 |
| PUT | `/api/admin/dish-categories/{categoryId}` | `dish:manage` | 改名称与排序号 |
| PATCH | `/api/admin/dish-categories/{categoryId}/status` | `dish:manage` | 启用停用；停用时分类下仍有未删菜品 → 4001 |
| DELETE | `/api/admin/dish-categories/{categoryId}` | `dish:manage` | 逻辑删除；分类下仍有未删菜品 → 4001 |
| GET | `/api/admin/dishes` | `dish:view` | 分页；`categoryId` 空/0 表示全部分类，`status` 空表示不限，`sort` 取白名单 |
| GET | `/api/admin/dishes/{dishId}` | `dish:view` | 详情带 SKU；逻辑删除后 404 + message 明确 |
| POST | `/api/admin/dishes` | `dish:manage` | 新增；`skus` 至少一条；同店菜品名唯一 |
| PUT | `/api/admin/dishes/{dishId}` | `dish:manage` | 全量保存菜品与 SKU；未提交的既有 SKU 逻辑删除；保存后仍须至少一条 |
| PATCH | `/api/admin/dishes/{dishId}/status` | `dish:manage` | 上下架；与售罄是两件事 |
| DELETE | `/api/admin/dishes/{dishId}` | `dish:manage` | 逻辑删除，级联逻辑删除 SKU |
| GET | `/api/admin/dishes/{dishId}/skus` | `dish:view` | 规格列表，含 `salePrice`、`soldOut` |
| POST | `/api/admin/dishes/{dishId}/skus` | `dish:manage` | 新增规格，入参不得带 id |
| PUT | `/api/admin/dishes/{dishId}/skus/{skuId}` | `dish:manage` | 改规格 |
| PATCH | `/api/admin/dishes/{dishId}/skus/{skuId}/stock` | `dish:manage` | 手工调库存；置 0 后输出 `soldOut=true`；同时按 skuId 精确删 `catering:stock:{storeId}:{skuId}`（I-06 起） |
| DELETE | `/api/admin/dishes/{dishId}/skus/{skuId}` | `dish:manage` | 逻辑删除（订单明细将来引用 sku_id）；删最后一条 → 4001 |

**门店维度与归属校验**：

- 所有查询在 SQL 层带 `store_id` 过滤，`total` 是过滤后的数量，不含「全表查出再在 Java 里筛」。
- 列表与新增：总部必须显式带 `storeId`，缺省 4001；店长忽略传入值、一律取令牌门店（传别家由拦截器 403）。
- **按 id 的读、改、删、上下架与 SKU 操作**：路径里没有 storeId，拦截器管不到，归属校验全部下沉到 `DishService` / `DishCategoryService`——先按 id 查出记录，再比对 `store_id` 与令牌门店，不一致 403。Controller 不做这类判断。

**价格与售罄**：

- 实际售价 = 菜品 `base_price` + 所选 SKU 的 `price_extra`；列表返回 `minPrice`（最低可售价）并在任一规格更高时置 `priceFrom=true`（前端标「起」）。
- 售罄**不落库**，由该菜品全部启用规格的库存派生（全为 0 即 `soldOut=true`），避免出现第二真相。上下架用 `status`，与售罄互不影响：下架的菜品不进顾客端列表（I-05），后台仍可见。

**排序白名单**（`DishSort`）：`sort_asc`（默认）、`sort_desc`、`price_asc`、`price_desc`、`name_asc`、`updated_desc`。非法值直接 4001，不会拼进 SQL 或缓存键。

### 7.10 菜品缓存（I-04 引入 Redis）

**键设计：店在前，覆盖全部影响结果的参数。四类键（I-05 起）见 7.12.4。**

```text
catering:dish:{storeId}:cat
catering:dish:{storeId}:list:{categoryId}:{pageNum}:{pageSize}:{sort}:{status}
```

- 页码与页长必须进键：分页接口若只按店与分类做键，第 2 页会读到第 1 页的内容。
- `sort` 是 `DishSort` 白名单规范化后的码；`status` 段（`all` / `0` / `1`）同样影响结果集，少写这一段会让「只看上架」与「不限状态」互相串数据。
- **只缓存 DTO 的 JSON**，不缓存实体。

**TTL**：正常 30 分钟并加 ±10% 抖动；空结果缓存 60 秒，防空列表穿透。

**失效**：任何分类、菜品、SKU、库存写操作在**事务提交后**（`TransactionSynchronization.afterCommit`）经 `DishCacheEvictor` 清掉该店四类键（见 7.10 与 7.12.4）。用 `SCAN` 匹配，**禁用 KEYS**；前缀带结尾冒号，**不写 `*{storeId}*`**——否则清店铺 1 会误伤店铺 11。清缓存失败只记 warn，不影响业务返回。

> I-05 起后台 SCAN 模式收窄为 `catering:dish:{storeId}:list:*`：分类键 `catering:dish:{storeId}:cat` 不再被该模式命中，由 `DishCacheEvictor` 单独精确 DEL。

**降级**：Redis 任何异常一律 fall through 直查数据库并打 `WARN`，接口不得因此返回 500；缓存不是唯一数据源。已实测：停掉 Redis 后菜品列表仍返回 HTTP 200 且数据正确。

**击穿/雪崩/穿透**：本轮单机部署，**不做分布式锁**（击穿不做互斥重建，代码注释已写明）；雪崩靠 TTL 抖动；穿透靠空值短缓存。

### 7.11 图片上传（I-04，本轮落本地磁盘）

| 方法 | 路径 | 权限点 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/admin/uploads/images` | `dish:manage` | multipart，字段名 `file`；返回 `/uploads/{storeId}/yyyymm/{uuid}.{ext}` 相对 URL |

规则：

- 只收 **jpg / jpeg / png**，单张 **≤ 2MB**；**按文件头魔数**判定真实类型（JPEG `FF D8 FF`、PNG 8 字节签名），不信任扩展名与 `Content-Type`；**svg、gif 一律拒绝**（改名的 .txt 也拦得住，返回 4001）。
- UUID 重命名，落盘到 `uploads/{storeId}/yyyymm/`；`storeId` 由服务端确定（总部须显式传，缺省 4001；店长忽略传入值、用令牌门店），**前端文件名不参与路径拼装**，杜绝 `../` 穿越。
- 返回 **相对 URL**，不带域名；由 `WebConfig` 把 `/uploads/**` 映射到上传根目录，静态资源解析器把逃逸限制在根内；`GET /uploads/**` 已登记进公开白名单（见 7.1）。

> 本轮不接对象存储；将来切换只需替换 `ImageUploadService` 的落盘实现与 URL 前缀，接口契约不变。

### 7.12 顾客端鉴权与扫码流程（I-05）

顾客端不建账号体系，顾客扫码进店拿到的是一枚**访客令牌**。整条链路的可信来源只有一个：二维码里的 `sig`。

#### 7.12.1 扫码流程

```text
桌面二维码  pages/menu?storeId=1&tableId=1&sig=cVbG1dI...
      │  前端解析出 storeId / tableId / sig（不解析域名）
      ▼
POST /api/customer/guest-token   { storeId, tableId, sig }   ← 公开端点
      │  服务端先验签（常量时间比较），再查门店/桌台，再判可用性
      ▼
{ token, expiresAt, storeId, storeName, tableId, tableNo, tableStatus }
      │  前端存会话级存储（H5 sessionStorage / 小程序 uni storage）
      ▼
GET /api/customer/dish-categories
GET /api/customer/dish/list?categoryId=0
GET /api/customer/dish/{dishId}          ← 全部只读，Token 走 Authorization: Bearer
```

二维码内容是**相对路径**，不含域名、手机号或任何密钥；`sig` 由 `GET /api/admin/tables/{tableId}/qr-code`
按主键实时计算（见 7.6），库里不存。

#### 7.12.2 签名校验与两种错误

| 情形 | HTTP | code | message |
| --- | --- | --- | --- |
| 签名不匹配 / 缺 sig / 门店不存在 / 桌台不存在 | 400 | 4001 | `二维码无效或已失效` |
| 签名正确，桌台状态为 3 待结账或 4 待清台 | 400 | 4002 | `桌台不可用，请联系服务员` |
| 签名正确，门店已停用 | 400 | 4002 | `门店暂停营业，请联系服务员` |

- **先验签、后查库**：签名不通过就不查门店与桌台，四种失败合并成同一句 4001，攻击者无法用返回差异枚举门店/桌台主键。
- **签名通过后**才可能出现「码是真的、桌台现在不能用」，此时两种情形**用两句提示分开**：桌台状态与门店停业的下一步动作不同（换桌 vs 找服务员）。
- 桌台可用 = 状态属于 0 空闲 / 1 已开台 / 2 已下单。

#### 7.12.3 令牌与 scope 隔离

| 项 | 员工令牌 | 访客令牌 |
| --- | --- | --- |
| 签发入口 | `POST /api/auth/login` | `POST /api/customer/guest-token` |
| 有效期 | 12 小时 | 30 分钟 |
| `scope` 声明 | 无 | `guest` |
| 载荷 | 用户主键、角色、门店 | 门店、桌台 |
| 可用路径 | `/api/**` 中除 `/api/customer/**` | 仅 `/api/customer/**` |

`AuthenticationFilter` 解析令牌后读 `scope`，**按 scope 显式判断**而不是靠路径前缀：员工令牌访问 `/api/customer/**` 返回 403，访客令牌访问 `/api/admin`、`/api/pos`、`/api/kds` 返回 403。访客上下文存于 `GuestContext`（ThreadLocal），由 `GuestScopeInterceptor.afterCompletion` 清理。

**顾客端接口不接受 `storeId` 参数**：请求带 `storeId` 或 `X-Store-Id` 头一律 4001，门店只从令牌取（`GuestScopeInterceptor`）。这是任务书 4.3「按令牌门店过滤、不接受前端指定门店」在顾客端的落地。

#### 7.12.4 四类视图键与 I-06 新增的三个键族

| 键 | 归属 | 说明 |
| --- | --- | --- |
| `catering:dish:{storeId}:cat` | 后台分类 | 精确 DEL |
| `catering:dish:{storeId}:list:{categoryId}:{pageNum}:{pageSize}:{sort}:{status}` | 后台列表 | SCAN `catering:dish:{storeId}:list:*` |
| `catering:customer:dish:{storeId}:{categoryId}` | 顾客端列表 | SCAN `catering:customer:dish:{storeId}:*` |
| `catering:customer:cat:{storeId}` | 顾客端分类 | 精确 DEL |

**失效矩阵**：分类、菜品、SKU、库存的任何写操作，都经 `DishCacheEvictor` 在事务提交后**清掉四类键**。

> 为什么不再按改动类型拆分：后台分类缓存里有 `dishCount`（`dish` 表的派生值），菜品增删改若不同步清 `:cat`，后台分类页会显示最多 30 分钟前的数量。这类「看着像对、其实错了」的数比过期价更难被发现，所以一律清四类，少一处判断就少一处漏。将来确有必要放开，须同时改 `DishCacheEvictor` 与本表。

三条清除模式（SCAN 两条 + 精确 DEL 两个键）；SCAN 一律「前缀 + 结尾冒号 + `*`」，**禁用 KEYS**，**不写 `*{storeId}*`**。降级同 7.10：Redis 异常 fall through 直查库并 warn，不返 500。

**I-06 新增的三个键族**（都不是「第五类菜品视图键」，用途与失效时机各不相同）：

| 键 | 用途 | TTL | 谁写 | 谁清 |
| --- | --- | --- | --- | --- |
| `catering:lock:table:{storeId}:{tableId}` | 桌台锁（`SET NX PX 10s` + Lua 比对 token 解锁） | 10 秒 | `TableLockService` | 提交/回滚后由持锁请求释放；进程崩溃靠 TTL |
| `catering:stock:{storeId}:{skuId}` | 库存预扣余量（值与 `dish_sku.stock` 同义） | 1 小时 | `StockPreDeductService`（缺键时按库内现值 SET NX 播种） | **后台改库存/改删停用规格按 skuId 精确 DEL**；下单扣减**不清**（它已是最新值） |
| `catering:order:no:{storeCode}:{yyyyMMdd}` | 当日订单号序号 | 48 小时 | `OrderNoGenerator`（冷启动按当日 `MAX(order_no)` 播种） | 不主动清，靠 TTL |

下单提交后只清上表**四类视图键**（后台列表里有库存数与 `soldOut`，会脏），不清 `stock` 键；Redis 异常时下单链路 fail-closed 返回 5000（见 4.0 的例外说明）。

#### 7.12.5 顾客端只读接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/customer/dish-categories` | 只取启用分类，按排序号升序 |
| GET | `/api/customer/dish/list` | 整店上架菜品，**不分页**；`categoryId` 缺省/0 为全部；上限 500 条，超出截断并 warn，仍 200 |
| GET | `/api/customer/dish/{dishId}` | 详情含 `skus[]`（`id`、`specName`、已叠加基础价的 `price`、`soldOut`），**不缓存**；越店/下架统一 4001 `菜品不存在`。`id` 是 I-06 下单引用的 `skuId` |

顾客端 DTO 只含顾客可见字段：`id`、`dishName`、`imageUrl`（相对 URL）、`description`、`unit`、`minPrice`、`priceFrom`、`categoryId`、`categoryName`、`soldOut`，详情另带 `skus`。**不含**库存数值、成本、创建人、排序权重、上下架状态等运营字段。列表的 `skus` 恒为 `null`，整店菜单不塞规格。价格与售罄算式集中在 `DishPricing`，后台与顾客端共用同一份。

#### 7.12.6 前端请求封装与 401 自动重换

`frontend-customer/src/api/request.ts` 统一带令牌；请求返回 **401** 时，用本地留存的扫码参数自动调一次 `guest-token` 重换令牌，成功后**重放原请求**；重换失败则清会话并提示「二维码已失效，请重新扫码」——**不跳登录页、不弹账号框**（顾客没有账号）。令牌只存会话级存储，退出或重换失败即清。

#### 7.12.7 小程序域名与验收口径

微信小程序真机需在公众平台配置**业务域名**（请求域名）与 **downloadFile 合法域名**（`/uploads/**` 图片）。本轮验收以 **H5 浏览器 + 微信开发者工具编译** 为准，真机未验（见 `docs/evidence/i05-customer.md` 遗留问题）。

### 7.13 顾客端下单（I-06）

写入接口只有一条：**`POST /api/customer/order`**（任务书 6.2 I-02），访客令牌，门店与桌台只从 `GuestContext` 取，请求体里没有 `storeId`（带了会被拦截器 4001）。I-07 又在同一个 `CustomerOrderController` 上加了只读的 **`GET /api/customer/order/{orderNo}`**，下单链路的类与方法零改动（见 7.14）。

#### 7.13.1 请求与响应

```json
POST /api/customer/order
{
  "idempotentKey": "c-8f3a…",          // 必填，≤64 字符，前端每次结算生成一次
  "items": [
    { "dishId": 3, "skuId": 2, "quantity": 2, "remark": "少辣" }
  ],
  "remark": "整单备注"
}
→ { "orderNo": "S001202612030001", "status": 0, "totalAmount": 24.00,
    "payAmount": 24.00, "createdAt": "2026-12-03T21:19:10" }
```

- **请求体没有任何金额字段**：单价、小计、合计一律由服务端按 `DishPricing`（基础价 + 规格加价）重算，夹带 `price`/`totalAmount` 会被 Jackson 忽略。`total_amount = Σ(price×qty)`，`discount_amount` 恒为 0，`pay_amount = total_amount`。
- 规格解析：`skuId` 必须属于该菜品且启用（否则 4001 `菜品不存在`）；多规格缺 `skuId` 返回 4001 `请选择规格`；单规格自动选中；**无规格菜品**按基础价成交，明细 `sku_id = 0` 并跳过库存预扣与条件扣减。
- 落库：`source=1`（扫码）、`status=0`（待接单）、`guest_count=1`；桌台快照 `table_no` 与菜品/规格名、成交单价全部写进 `order_item` 快照，事后改菜名改价不影响历史订单。

#### 7.13.2 并发与幂等（四层）

```text
1 幂等快路：按 uk_order_idempotent 查一次，命中即返回原订单（同店同桌才认，他桌复用返回 4001 幂等键已被占用）
2 桌台锁  ：SET catering:lock:table:{storeId}:{tableId} {uuid} NX PX 10s；抢不到 4001 订单正在提交，请稍后重试
3 锁内复查：两个同键请求可能同时穿过第 1 层，拿锁后再查一次
4 唯一索引：插入撞 DuplicateKeyException 时先查幂等键——查到=同键并发（返回原单）；查不到=撞单号（换号重试一次）
```

**锁在事务提交或回滚之后释放**：`CustomerOrderService` 拿锁 → 调 `OrderService` 的 `@Transactional` 方法（Spring 代理，返回即已提交）→ `finally` 解锁。提交前解锁会让并发的第二单读到未提交的库存。

#### 7.13.3 库存预扣与回滚

```text
Redis 快路：一个 Lua 脚本对 catering:stock:{storeId}:{skuId} 先全检后统一 DECRBY，任一不足整单 4003（一个都不扣）
数据库兜底：UPDATE dish_sku SET stock = stock - ? WHERE id=? AND store_id=? AND stock>=? AND status=1 AND deleted=0
回滚补偿：事务内注册 TransactionSynchronization，afterCompletion 非 COMMITTED 则把本次扣减 INCRBY 还回 Redis
```

- 同一 `skuId` 的多行明细（分开加购）先合并数量再预扣，避免两次单行检查都放行。
- 条件扣减影响 0 行时**复查规格**：已下架/已删/停用 → 4001 `菜品不存在`；否则 → 4003 `库存不足`。
- Redis 异常 fail-closed 返回 5000（见 4.0）；回补失败只记 warn——此时 Redis 偏高，结果只会是「预扣放行、数据库条件更新再拒绝」，不会超卖。

#### 7.13.4 错误对照

| 情形 | HTTP | code | message |
| --- | --- | --- | --- |
| 参数/幂等键缺失或超长、菜品越店/下架/已删/规格禁用、多规格未选、幂等键被他桌占用、抢锁失败 | 400 | 4001 | 具体一句，如 `菜品不存在`、`请选择规格`、`幂等键已被占用`、`订单正在提交，请稍后重试` |
| 桌台状态 3/4 | 400 | 4002 | `桌台不可用，请联系服务员` |
| 门店停用 | 400 | 4002 | `门店暂停营业，请联系服务员` |
| 库存不足（Redis 或数据库任一不足） | 400 | 4003 | `库存不足` |
| Redis 不可用 | 500 | 5000 | `服务异常，请稍后重试` |

#### 7.13.5 前端（frontend-customer）

| 文件 | 职责 |
| --- | --- |
| `components/DishSpecPopup.vue` | 规格弹窗：售罄规格置灰不可选、数量 1–99、单品备注；必选规格未选时按钮不可点 |
| `stores/cart.ts` | 购物车：`uni storage` 持久化，键 `cart:{storeId}:{tableId}`（退出重进不丢）；幂等键随车走，车一改就作废旧键 |
| `components/CartBar.vue` | 底部购物车条：件数、合计、去结算 |
| `pages/order-confirm/order-confirm.vue` | 确认页：明细增减、整单备注、提交按钮 loading 防连点；抢锁失败用同一幂等键自动重试一次 |
| `components/DishCard.vue` / `pages/menu` / `pages/dish-detail` | 加购入口「+」与「加入购物车」，点开规格弹窗前先取详情拿 `skuId` |

401 仍由 `api/request.ts` 自动重换令牌并重放（见 7.12.6），顾客感知不到。

> I-25 注记：本轮不改顾客端下单链路；储值小票会员信息、订单管理历史补打与交班打印版式见 7.28。

#### 7.13.6 本轮未做

支付、WebSocket 推送（I-08）、优惠与会员抵扣、加菜（C-07 属 I-12）、拦截「本桌已有进行中订单」的重复开单——同桌只保证**并发提交**只成功一单（靠锁），非并发的第二单当前按普通下单处理。订单跟踪与状态时间轴已由 I-07 实现（见 7.14）。

### 7.14 订单查询与导出（I-07）

对应任务书 3.1 C-06、3.4 A-07、6.2 I-03 的查询部分。**全程只读**：接单与出餐属 I-09、结算与优惠属 I-12，本轮不提供任何状态流转接口，后台详情抽屉里也不出现流转按钮。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/customer/order/{orderNo}` | 访客令牌 | 订单号 + 令牌门店 + 令牌桌台**三重校验**；不一致与不存在统一 4001「订单不存在」；**不碰缓存**，`CustomerOrderQueryService` 不引用 `DishCacheService`，每次读库 |
| GET | `/api/admin/orders` | `order:view` | 列表：`storeId` / `dateFrom` / `dateTo` / `status` / `pageNum` / `pageSize`（默认 1/20，上限 100），排序 `created_at desc, id desc` |
| GET | `/api/admin/orders/{orderId}` | `order:view` | 详情含明细与备注；`StoreScopeInterceptor.assertStoreAccess(order.storeId)` 校归属，店长查他店 403，不存在 404 |
| GET | `/api/admin/orders/export` | `order:view` | CSV：与列表同筛选、不分页、`text/csv;charset=UTF-8` 带 BOM、附件下载、上限 1 万行 |

`order:view` 最小角色 **CASHIER**（收银台看单与后台订单列表共用），后端常量 `PermissionCode.ORDER_VIEW_CODE`，前端 `src/auth/perms.ts` 的 `PERMISSIONS.ORDER_VIEW`；菜单项 `/admin/orders` 绑 `[admin:*, order:view]`。**本轮未新增权限码**，判权仍只有「角色等级 ≥ 最小角色」一条规则（见 7.8）。

#### 7.14.1 状态标签唯一来源（三套，不可互换）

| 枚举 | 值 → 标签 | 引用处 |
| --- | --- | --- |
| `common/OrderStatus` | 0 待接单、1 制作中、2 已出餐、3 已结账、4 已取消、5 已退款 | 列表、详情、导出、顾客查询 |
| `common/OrderItemStatus` | 0 待制作、1 制作中、2 已出餐、3 已退 | 明细行标签 |
| `common/OrderSource` | 1 扫码、2 前台 | 来源列 |

三套标签与 `schema.sql` 的列注释逐字一致，`OrderQueryTest` 有一条用例专门锁住这份对应关系。前端 `frontend-admin/src/constants/orderStatus.ts` 与 `frontend-customer/src/constants/orderStatus.ts` 一一对应，模板里不出现裸数字。整单「已出餐」与明细「已出餐」只是文字巧合，**不能共用一个枚举**。

已取消、已退款在库里没有时间列（无 `cancelled_at` / `refunded_at`），因此只展示终态标签，三个流转时间仍为 null，前端灰显「待到达」——既不臆造时间，也不为它改 schema。

#### 7.14.2 顾客查询的三重校验

规范要求「订单号 + 门店」双重校验，本轮再加一道 `tableId`：访客令牌只绑桌不绑人，缺了桌台条件就能拿同一门店里递增的订单号枚举到别桌的单。三个条件写在同一条 SQL 里，任何一项不命中都返回同一句 4001「订单不存在」，**不给「存在但不属于你」这种可枚举的反馈**。响应体不含 `id`、`storeId`、`tableId`、`idempotentKey` 与操作人。

接口加在现有 `CustomerOrderController` 上（只新增 GET 方法），查询逻辑独立在 `CustomerOrderQueryService`，不复用下单编排，`OrderService` / `CustomerOrderService` 零改动。

#### 7.14.3 后台列表与导出约定

- 门店口径与菜品列表同源：总部必传 `storeId`（缺省 4001），店长取令牌门店、传他店由拦截器 403；解析复用 `DishStoreGuard.resolveReadStore`。
- 分页边界在 `AdminOrderQueryService.assertPage` 显式校验成 4001，**没有用 `@Min/@Max`**：`GlobalExceptionHandler` 不处理 `ConstraintViolationException`，注解越界会掉进 500 + 5000，与错误契约不符。
- 日期按 `created_at` 过滤且取右开区间 `< (dateTo + 1 天) 00:00`，避免 `<= 23:59:59` 漏掉带小数秒的记录。
- CSV 手写（**不引入 POI / EasyExcel**）：UTF-8 BOM、每个字段加引号、内部引号翻倍、`\r\n` 行尾；列固定为「订单号、桌台、来源、金额、状态、下单时间」，金额取 `pay_amount`，与页面数据列由同一个 `toRow` 产出，杜绝两处口径漂移。
- 导出先 `selectCount` 再 `LIMIT 10000`：只 LIMIT 无从得知还剩多少没导出来；超出记 warn 一条并仍返回文件。
- 前端导出必须走带 `Authorization` 的 axios 请求（`responseType: blob` → `createObjectURL` 下载），不用匿名直链；`http.ts` 对 blob 响应原样透传（否则读不到 `Content-Disposition`），并把 Blob 形式的错误体还原成 JSON，否则 4001/403 在页面上只剩一句「请求失败」。

#### 7.14.4 前端

| 文件 | 职责 |
| --- | --- |
| `frontend-admin/src/views/admin/OrderList.vue` | 列表页：门店（总部必选、店长隐藏选择器）+ 日期区间（默认今天）+ 状态筛选、分页 20、详情抽屉、按当前筛选导出 |
| `frontend-admin/src/api/order.ts` | `page` / `detail` / `exportCsv` 与类型定义 |
| `frontend-admin/src/constants/orderStatus.ts` | 三套状态元信息与着色，与后端枚举一一对应 |
| `frontend-admin/src/router/index.ts`、`menus.ts` | 新增 `/admin/orders`（title 订单管理），菜单权限 `[admin:*, order:view]` |
| `frontend-customer/src/pages/order-status/order-status.vue` | 时间轴 下单→接单→出餐→结账；`onShow` 起 5 秒轮询，轮询到终态(3/4/5)与 `onHide`/`onUnload` 停止；支持下拉刷新 |
| `frontend-customer/src/api/customer.ts` | `fetchOrder(orderNo)` 与订单类型；401 仍由 `request.ts` 自动重换令牌 |

> I-25 注记：订单管理操作列在「详情」旁新增「补打小票」（只读跳转 `/pos/receipt/{id}`，不带 `auto=1`，可见性纯函数 `canReprintReceipt`，操作列宽 100→160，见 7.28.2）；后端列表/详情/导出接口与权限码未改。

#### 7.14.5 本轮未做

状态流转（接单/出餐 I-09、结算/取消/退款 I-12）、WebSocket 实时推送（I-08，本轮时间轴用轮询代替）、顾客端订单列表与历史订单（C-08，P1）、报表与图表、打印、交班、导出加门店列（导出与页面列表严格同六列，不加门店）。

证据：`docs/evidence/i07-order.md`、`docs/evidence/i07-http-check.txt`、`docs/evidence/i07-run.txt`（三阶段与复跑日志）、`docs/evidence/i07-test-run.txt`（全量测试输出）、`docs/evidence/shots-i07/`（9 张）、可复用脚本 `docs/evidence/scripts/i07-order-check.mjs`（含终态停轮询检查）。

> **证据脚本的账号兜底（仅 dev）**：`i07-order-check.mjs` 里的 `ADMIN_USERNAME` / `ADMIN_PASSWORD`（默认 `admin` / `Admin@123`）与 `MANAGER_USERNAME` / `MANAGER_PASSWORD`（默认 `manager01` / `Store@123`）**只是 dev 库演示账号的兜底**，与 3.4 演示账号同源，可用同名环境变量覆盖；`QR_SIGN_SECRET` 没有兜底、缺失即报错。脚本只用于取证，不参与鉴权链路，也不进生产。双端类型检查的原始输出见 `docs/evidence/i07-typecheck.txt`。

### 7.15 推送通道（I-08）

对应任务书 2.4 实时通信架构、6.3 消息协议（表18）、6.4 心跳与重连。**本轮只做服务端**：端点、鉴权、按门店分组、心跳、服务端推送封装与消息类型枚举；后厨界面与 ws 客户端封装属 I-09。

#### 7.15.1 端点与握手

| 项 | 值 |
| --- | --- |
| 端点 | `GET /ws/push`（`WebSocketConfig` 注册，`TextWebSocketHandler` 实现） |
| 握手鉴权 | **不校验令牌**：浏览器 WebSocket 带不了自定义请求头，鉴权全部放在 AUTH 消息里 |
| 为何不被拦 | `AuthenticationFilter` 只注册在 `/api/*`，首行即 `!path.startsWith("/api/") → chain.doFilter`；**不改 `PUBLIC_ENDPOINTS`，也不把它登记成免鉴权公开端点** |
| 来源白名单 | 配置项 `cors.allowed-origin-patterns`（`OriginPolicy`），HTTP CORS 与 WS 握手**同读这一份**；默认 `http://localhost:*`、`http://127.0.0.1:*`，局域网演示用 `CORS_ALLOWED_ORIGIN_PATTERNS` 覆盖，不改源码。`application.yml` 必须写**单行逗号分隔的标量**：YAML 列表会生成 `[0]/[1]` 索引属性，环境变量覆盖不掉索引项，写成列表时覆盖会失效 |
| 容器缓冲 | 128KB（= `push.max-text-bytes` 的两倍）；64KB–128KB 由处理器自己关连接并记 warn |

#### 7.15.2 AUTH 时序

连接建立 → 立刻挂 `push.auth-timeout-seconds`（默认 5s）的超时任务 → 收到 `type=AUTH` 才算鉴权：

- 成功：`JwtUtil.parse` → `isGuest` 判定 → `UserService.loadByUserId`（账号与角色状态以库为准）→ 客户端传的 `storeId` 必须与**账号记录**的 `storeId` 一致 → 取消超时任务 → 按账号门店入组→ 回 `AUTH accepted=true`（`storeId` 取账号记录、`bizId` = 用户主键 userId）。
- 失败（令牌无效/过期、账号停用、访客令牌 `scope=guest`、总部账号 `storeId` 为 0/null、门店不一致、缺 token 或 storeId）：回 `AUTH accepted=false` + `reason` 后**立即关闭**（1008 AUTH_FAILED）。
- 超时：服务端主动关闭（1008 AUTH_TIMEOUT）。
- 已鉴权会话再次收到 AUTH：立即关闭（1008 DUPLICATE_AUTH，防换店 / 会话劫持）；未鉴权会话收到非 AUTH 消息：忽略并继续等 AUTH；非法 JSON（1003）与超长消息（1009）：关闭并记 warn。
- 日志只打 sessionId / userId / storeId / 结果与原因，**绝不打印令牌原文**（`MessageDTO.token` 是 `WRITE_ONLY`，回执里也不带）。

> **对表18 的扩展**：表18 写 AUTH 方向为「客户端 → 服务端」，本轮增加了服务端回执（仍用 `type=AUTH` + `accepted` 字段，不新增类型）。I-09 的客户端封装靠这条回执判断鉴权结果。

#### 7.15.3 消息结构（六个 type）

四个字段任何消息都带：`type`、`storeId`、`bizId`、`timestamp`（epoch 毫秒）。`storeId` 一律由服务端按分组填，**不接受消息里的值覆盖分组**。

| type | 方向 | bizId | 附加字段 |
| --- | --- | --- | --- |
| `AUTH` | 客户端 → 服务端（+ 本轮扩展的服务端回执） | 用户主键 userId（回执） | 请求：`token`、`storeId`；回执：`accepted`、`reason` |
| `NEW_ORDER` | 服务端 → 客户端 | 订单号 | `orderNo`、`tableNo`、`items[{dishName,skuName,quantity,amount}]`、`createdAt` |
| `ORDER_STATUS` | 服务端 → 客户端 | 订单号 | `orderNo`、`oldStatus`/`oldStatusLabel`、`newStatus`/`newStatusLabel`（标签取自 `OrderStatus`） |
| `TABLE_STATUS` | 服务端 → 客户端 | 桌台主键 | `tableId`、`status`、`statusLabel`（标签取自 `DiningTableStatus`） |
| `ORDER_CANCEL` | 服务端 → 客户端 | 订单号 | `orderNo`、`reason` |
| `HEARTBEAT` | 双向 | 会话 id | `timestamp`（服务端回执带服务端时间） |

#### 7.15.4 分组与顺序

- 分组 key 只有 AUTH 阶段从账号记录读到的 `storeId`，跨店不可能串消息。
- 每个门店分组一个**单线程**执行器：该店消息按提交顺序串行发送，同一订单的状态消息不乱序，同一个 Session 不会被并发写；鉴权回执与心跳回执走 `SessionManager.send`，与广播共用同一把会话锁。
- 投递前判会话是否 open；单条发送失败立即把该会话移出分组并继续下一条（**不重试**，补偿属 I-10）；队列有界（`push.queue-capacity` 默认 1000），满则丢弃整条广播并记 warn。
- 最后一个会话离开时关闭执行器并删除分组（会话与空分组都清）。
- 执行器线程不做任何数据库访问：消息体（含 NEW_ORDER 的明细清单）在调用线程组装完再投递。

#### 7.15.5 心跳与清理

| 参数 | 默认 | 说明 |
| --- | --- | --- |
| `push.auth-timeout-seconds` | 5 | 连接后必须完成 AUTH 的时限 |
| `push.heartbeat-seconds` | 30 | 客户端心跳间隔（服务端只用它推算判死阈值） |
| `push.idle-timeout-seconds` | 60 | 判死阈值；实际取 `max(idleTimeout, 2 × heartbeat)` |
| `push.sweep-interval-ms` | 10000 | `@Scheduled` 扫描周期（`@EnableScheduling` 在 `CateringApplication`） |
| `push.queue-capacity` | 1000 | 每店投递队列上限 |
| `push.max-text-bytes` | 65536 | 单条文本消息上限（**UTF-8 字节**，按 `getBytes(UTF_8).length` 判定） |
| `push.container-limits` | true | 是否给容器设缓冲上限（MockMvc 测试环境关，见 `application-test.yml`） |

服务端收到 HEARTBEAT **立即回一条**（带服务端 timestamp）。**服务端最长断开延迟 = idle-timeout + 扫描周期 = 70s**，I-09 的客户端不要假设 60s 整点断开。

#### 7.15.6 触发点与降级

- 本轮唯一业务触发点：I-06 下单提交后推 `NEW_ORDER`。调用点在 `CustomerOrderService` **解锁之后、返回之前**（不在持锁期间查明细），`OrderService` 零改动；`PushService` 按 `order_id` 查 `order_item` 组装清单，在调用线程完成后才投递到执行器。
- 幂等重放（返回原单）**不推**，只有本次真正新建的单才推。
- 推送是旁路：`PushService` 内部全部 `try/catch` 只记 warn，调用方再包一层 try/catch —— 消息服务整体不可用时下单仍成功，仅推送缺失。
- `ORDER_STATUS` / `TABLE_STATUS` / `ORDER_CANCEL` 本轮只提供 `PushService` 方法，**不接触发点**（接单/出餐属 I-09，结算/取消/退款属 I-12）。
- 访客令牌与总部账号本轮**拒绝并关闭**；顾客端进度继续走 I-07 的 5 秒轮询（`POLL_INTERVAL` 未动）。

#### 7.15.7 本轮未做

后厨界面与 ws 客户端封装（I-09）、增量拉取接口（I-10）、离线消息存储、多端互踢、顾客端接入推送、任何状态流转接口。跨店隔离已由 dev 真实 WS 覆盖（`manager01` 连 1 号店、`manager02` 连 2 号店，1 号店下单后 2 号店会话 1.5 秒窗口内收到 **0 条** `NEW_ORDER`）；局域网演示不再改源码，用 `CORS_ALLOWED_ORIGIN_PATTERNS` 覆盖 `cors.allowed-origin-patterns`（见 7.15.1）。

#### 7.15.8 依赖

只新增 `spring-boot-starter-websocket`（版本由父 BOM 管），它带来 `spring-websocket` + `spring-messaging`；容器用内置 Tomcat 自带的 `tomcat-embed-websocket`。不引入 Netty、消息队列或独立推送服务。

**这三个 artifact 本地仓库原本没有，需要一次联网解析**；拉完之后 `mvnw -o` 仍可离线构建，换机器或 CI 需同样处理一次。

证据：`docs/evidence/i08-push.md`、`docs/evidence/i08-ws-check.txt`、`docs/evidence/i08-run.txt`、`docs/evidence/i08-test-run.txt`、`docs/evidence/i08-cors-check.txt`（来源白名单配置化的三次实测）、可复用脚本 `docs/evidence/scripts/i08-push-check.mjs`。

> **证据脚本的账号兜底（仅 dev）**：`i08-push-check.mjs` 的 `MANAGER_USERNAME` / `MANAGER_PASSWORD`（默认 `manager01` / `Store@123`）、
> `MANAGER2_USERNAME` / `MANAGER2_PASSWORD`（默认 `manager02` / `Store@123`）、`ADMIN_USERNAME` / `ADMIN_PASSWORD`（默认 `admin` / `Admin@123`）
> **只是 dev 库演示账号的兜底**，可用同名环境变量覆盖；`QR_SIGN_SECRET` 没有兜底、缺失即报错。
> `manager02` 是 I-09 前用 `INSERT ... SELECT` 从 `manager01` 克隆口令哈希建的 2 号店演示账号（只加演示数据，未改 `sql/schema.sql`）。

### 7.16 后厨看板（I-09）

对应任务书 3.2 K-01~K-06、4.1 订单状态机、7.3 后厨适配。**只做 KDS 一端**：收银端页面属 I-12，顾客端继续用 I-07 的 5 秒轮询；
KDS 自己不吃轮询，靠 I-08 的推送通道实时更新。

#### 7.16.1 三条接口与权限

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/kds/order/list` | `kds:view` | 本店活动订单（口径见 7.16.3），排序 `created_at desc`，上限 200 |
| POST | `/api/kds/order/{id}/accept` | `kds:view` | 只允许 待接单(0) → 制作中(1)，写 `accepted_at` |
| POST | `/api/kds/order/{id}/ready` | `kds:view` | 只允许 制作中(1) → 已出餐(2)，写 `ready_at` |

`kds:view` 最小角色 **MANAGER**（收银员看不到后厨队列）；后端常量 `PermissionCode.KDS_VIEW_CODE`，**本轮未新增权限码**。
总部账号（`storeId=0`）拒绝进入 KDS，返回 **403**（与 I-08 推送通道口径一致），message 说明用门店账号登录。

三个接口都**不接受 `storeId` 参数**：带了就 4001。为了让「传本店 4001、传他店 403」不打架，`StoreScopeInterceptor` 对
`kds:*` 端点的参数比对下沉到 controller，由它统一返回 4001。

#### 7.16.2 状态流转与 4004

- 条件更新 `WHERE id=? AND store_id=? AND status=<from>`：影响行数 0 就是状态不允许（跳级、逆向、并发重复点击），一律 **4004**。
- 4004 的 message 固定句式「订单当前为「<标签>」，不允许<动作>」，**`data` 为 null**；前端不解析 message，收到后整表刷新拿真实状态。
- 明细随整单推进：`0→1→2`，条件 `WHERE order_id=? AND status=<from>`；**明细 0 行不回滚整单**——整单的条件更新才是权威。
- 时间戳与状态同事务：`accepted_at = NOW()` / `ready_at = NOW()`；操作日志同事务（`action` 接单/出餐，`object_type=biz_order`）。
- 推送在 `afterCommit`：`pushOrderStatus(storeId, orderNo, from, to)`；异常只记 warn、不影响状态结果、不补发（补偿属 I-10）。

#### 7.16.3 列表口径

- **待接单 / 制作中：不限创建时间**——昨晚 22:59 下单、今早仍在制作的单不能因为跨天从看板消失。
- **已出餐：只保留「今日创建或今日出餐」**，给历史区留数据，又不会让历史单无限堆积。
- `ORDER BY created_at DESC LIMIT 200`；命中超过 200 张时 `log.warn` 一条并只返回最新 200 张，不静默截断。
- 不分页；明细用 `IN (orderIds)` 批量查，没有 N+1。

#### 7.16.4 卡片字段与配色

卡片：桌号、下单时间、出餐时间、**状态标签（一律用接口给的 `statusLabel`，前端不推断）**、明细（菜名/规格/数量/明细备注）、整单备注；不带金额。

字号与布局（7.3 后厨适配）：桌号 42px；卡片上**每一个字段**——状态标签、下单/出餐时间、菜品行、明细备注、整单备注、操作按钮与出餐文案——都不低于 **27px**（CSS 用 px 时 20pt = 20 × 96/72 ≈ 26.67px，27px ≈ 20.25pt）；按钮高 64px（≥44px 触控目标）。证据脚本按**逐字段**量 `getComputedStyle(fontSize)` 断言 ≥26.6px，不量容器字号（容器会把子元素偏小掩盖掉）。
`grid repeat(auto-fill, minmax(320px, 1fr))` 自适应列、只纵向滚动、`overflow-x: hidden`、卡片 `min-width: 0` + `overflow-wrap: anywhere`。

配色只在 `src/constants/kds.ts` 定义一次：待接单红 / 制作中黄 / 已出餐绿；状态值引用 `ORDER_STATUS`，模板里不出现裸数字。

#### 7.16.5 归档规则

已出餐且 `readyAt + 5 分钟` 已过 → 从主区移到下方「已出餐归档」折叠区（默认展开，按 `ready_at` 倒序，最多显示当天）。
纯前端 30 秒定时器 + `computed` 分区，不改表；刷新后历史区仍有数据（因为列表本身保留「今日已出餐」）。

#### 7.16.6 ws 客户端参数

`src/ws/pushClient.ts` 按 I-08 冻结契约实现：

- 握手后**立刻**发 AUTH（token + storeId），5 秒内没收到 `accepted=true` 就关掉重连；令牌只进消息体，不进 URL、不打日志。
- 心跳 30 秒一次，**连续两次（60 秒）没有回包就判断线**；重连前**必须先 close 旧连接**——I-08 不做多端互踢，旧连接不关会在服务端堆到 70 秒才被清。
- 退避 1/2/4/8/16/30 秒；重连成功后页面整表刷新一次兜底（**不做增量拉取、不做离线缓存**，那是 I-10）。
- 与 I-08 的上界存在刻意错位：**客户端 60 秒先断先重连，服务端 70 秒才判死**；两侧都不假设对方整点断开。

#### 7.16.7 提示音

WebAudio 振荡器（零新增依赖，`src/assets` 不放音频文件）；首次 `pointerdown` / `keydown` 解锁 `AudioContext`；
**首单立即响，2 秒窗口内连续到达的只累计不重复响**（K-03）；静音开关存 `localStorage`（`catering.kds.muted`）。
取证靠 Edge headless 在页面加载前 patch `AudioContext.prototype.createOscillator` 计数，不靠肉眼。

#### 7.16.8 本轮未做

分区分屏、语音播报、断线补偿与增量拉取（I-10）、离线缓存、多端互踢、收银端页面（I-12）、改单退菜（P-04，I-12）、顾客端接入推送。

证据：`docs/evidence/i09-kds.md`、`docs/evidence/i09-ws-check.txt`、`docs/evidence/i09-browser.txt`、`docs/evidence/i09-run.txt`、
`docs/evidence/i09-test-run.txt`、`docs/evidence/i09-typecheck.txt`（`vue-tsc --noEmit` 与 `vite build` 的原始输出与 EXIT）、
`docs/evidence/shots-i09/`（5 张）、可复用脚本 `docs/evidence/scripts/i09-kds-check.mjs`。

### 7.17 员工账号管理（M-02）

对应任务书 3.4 A-06（P0）。M-01 盘点时这一项是「权限点在两侧都登记了，但没有任何接口和页面引用」，M-02 补齐。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/admin/accounts` | `account:manage` | 列表：`storeId` / `keyword`（用户名或姓名）/ `roleCode` / `status` / `pageNum`=1 / `pageSize`=20（≤100） |
| POST | `/api/admin/accounts` | `account:manage` | 新增：username / password / realName / phone / roleCode，新账号默认启用 |
| PUT | `/api/admin/accounts/{id}` | `account:manage` | 修改 realName / phone / roleCode / status；**username 与 storeId 不可改**；**停用与启用也走这里** |
| POST | `/api/admin/accounts/{id}/reset-password` | `account:manage` | 重置密码，BCrypt 落库，响应不回显 |

`account:manage` 最小角色 **MANAGER**，常量 `PermissionCode.ACCOUNT_MANAGE_CODE`；**本轮未新增权限码**。
列表响应**不含 password**；`roleName` / `storeName` / `statusLabel` 由服务端给出（与 I-09 同口径，前端不推断）。

#### 7.17.1 角色与门店矩阵

| 操作者 | 可见范围 | 可管理对象 | 禁止（403） |
| --- | --- | --- | --- |
| CASHIER | — | — | 无 `account:manage`，四个接口一律 403 |
| MANAGER | 令牌门店；列表仅返回本店员工账号（当前 CASHIER，不含店长/总部） | 本店 **CASHIER**（收银员等员工账号） | 查看/管理 MANAGER 或 HQ_ADMIN、管他店、操作自己、筛选非员工角色 |
| HQ_ADMIN | 必须显式传 `storeId`（0 = 总部账号；门店 = 该店全部账号，收银员只读） | 任意门店的 **MANAGER**（新增/编辑/停用启用/重置） | 新增或操作 CASHIER、创建/改/停 HQ_ADMIN（含自己）、操作自己、把店长降级为收银员 |

通用约束：

- **严格分层（2026-12-18）**：总部管理员只管理店长账号，店长只管理本店收银员等员工账号，不允许越级或跨店管理；
  角色分配同口径——总部只能分配 `MANAGER`，店长只能分配 `CASHIER`；总部把店长降级为收银员同样 403；
- **「其他员工账号」的扩展点**：当前角色体系只有 `HQ_ADMIN / MANAGER / CASHIER`，店长可管理的员工角色集合为后端
  `AccountService.STAFF_ROLES`（当前 `{CASHIER}`）；后续新增低于 `MANAGER` 的员工岗位角色时纳入该集合即可自动归店长管理；
- **列表可见性**：店长只看到本店员工账号（不展示店长/总部账号，`roleCode` 仅允许筛 `CASHIER`）；总部可选门店查看该店全部
  账号（店长行可操作、收银员行只读，前端只展示「由门店店长管理」提示）；
- **不能停用该门店最后一名启用中的 MANAGER**（`store_id=0` 的总部账号不参与这条）；
- 按 id 操作的接口在服务层校验归属（路径里没有 storeId，`StoreScopeInterceptor` 管不到），复用 `DishStoreGuard.assertOwned`；
- 角色只允许 `MANAGER` / `CASHIER`，且 `sys_role` 里必须存在并启用；
- 用户名 4~32 位字母数字下划线、全局唯一；密码 8~32 位且同时含字母与数字。
- 严格分层实测：`docs/evidence/account-hierarchy-check.txt`（接口 20/20）、`docs/evidence/account-hierarchy-ui.txt`（页面 12 项）；契约用例见 `AccountManagementTest.hqManagesManagersOnly` / `managerListsAndManagesOwnStoreStaffOnly`。

#### 7.17.2 错误码口径

一条可陈述的规则，测试逐条断言 `code`：

| 码 | 含义 | 本轮的场景 |
| --- | --- | --- |
| 403 | 当前操作者不被允许对该目标执行该动作 | 跨店（他店 storeId 或他店账号 id）、越级（总部管/建收银员、店长查看/管/建 MANAGER、总部把店长降级、店长筛选店长/总部角色）、操作自己（停用 / 改角色 / 重置密码）、目标账号是 HQ_ADMIN（含总部自己） |
| 4001 | 请求本身不合法或与业务规则冲突 | 用户名重复、密码不合规、roleCode 不在 {MANAGER, CASHIER, HQ_ADMIN} 内、角色未配置或已停用、status 非法、pageNum/pageSize 越界、总部缺 storeId、门店不存在、**该门店最后一名启用店长不可停用**（降级角色会先被严格分层 403 拦下） |
| 404 | 账号 id 不存在 | `PUT` / `reset-password` 传了不存在的 id |

「操作自己」判在「目标账号角色」之前，所以店长停用自己会得到「不能停用自己的账号」，
而不是容易误导的「店长只能管理本店收银员等员工账号」。

#### 7.17.3 密码与停用语义

- 口令只在入参里出现，`BCryptPasswordEncoder` 编码后落库；**不进响应、不进日志、不进 `operation_log.detail`**；
- **停用即时生效**：`loadByUserId` 每次请求查库，账号被停用后已签发的令牌下一次请求即 401（M-02 加了测试锁住）；
- **重置密码不会让旧令牌失效**：JWT 无状态、有效期 12 小时，重置后旧令牌仍可用到期。要"改密即踢下线"需要令牌版本号，**本轮不做**；
- 自助改密本轮不做（记入遗留），重置只能由其他管理员发起，且不能重置自己；
- **4005 文案统一**（M-02 修正）：账号不存在、密码错误、账号停用、角色未配置或已停用四种原因一律返回
  `4005` 与同一句「账号或密码错误」，真实原因只写服务端 `log.warn`，不给任何可枚举账号或探测状态的差异化反馈。
  四种原因都有测试锁住（`AccountManagementTest.loginFailuresShareOneMessage`，含 role_code 指向不存在角色）。
- **角色被停用时，持有中的令牌下一次请求返回 4005（不是 401）**：`loadByUserId` 复用 `toLoginUser`，
  角色缺失或停用抛 `LOGIN_FAILED`。这是既有口径，本轮不改；401 只留给「账号不存在或已停用」。

#### 7.17.4 最后一名店长：先锁后判（`SELECT … FOR UPDATE` 当前读）

停用店长时，先在**同一事务**里把本店全部启用店长加锁读出，再判「是否还有别人」
最后执行普通 UPDATE，锁保持到事务提交（`@Transactional`）：

```sql
SELECT id FROM sys_user
 WHERE store_id = ? AND role_code = 'MANAGER' AND status = 1 AND deleted = 0
 FOR UPDATE;                       -- 当前读 + 行锁（走 idx_user_store），锁保持到提交
-- hasOther = 结果里存在 id ≠ 目标；没有就 4001，不做任何写入
UPDATE sys_user SET real_name = ?, phone = ?, role_code = ?, status = ? WHERE id = ?;
```

**为什么不再把 `EXISTS` 写进 UPDATE**：M1 的双连接实测（`docs/evidence/m02-account.md` 第 1.1 节）显示
InnoDB 会把 DML 子查询当作**隐式锁定读**——它确实挡住了「两条都生效」，但第二条请求会被阻塞到
`innodb_lock_wait_timeout`（实测 50.6s 后抛 `Lock wait timeout exceeded`），且该行为依赖执行计划与隔离级别。
所以「单语句原子」的说法不成立：真正兜底的是隐式锁，代价是合法请求长阻塞或死锁。

改成显式加锁后：第二条请求在锁释放时以**当前读**看到最新状态，直接 4001 拒绝，不再依赖隐式锁、不再有长阻塞。

**锁的实际范围**：`FOR UPDATE` 的条件是 `store_id + role_code + status=1`（MyBatis-Plus 再追加 `deleted=0`），
而 `idx_user_store` 只有 `(store_id, deleted)`，所以 InnoDB 实际锁住的是**本店 `deleted=0` 的全部账号行**，
不只是启用中的店长——同店并发的账号修改 / 重置密码会短暂排队。事务里只有一条 UPDATE、排队很短，可以接受；
要缩小锁范围需要给 `role_code` / `status` 加索引，那要改 `sql/schema.sql`，需单独批准，本轮不动。

**回归防线**：`AccountManagementTest.concurrentDisableKeepsAtLeastOneManager`（走真实 endpoint）断言
「两个并发请求恰好一个 0、一个 4001，且都在 10 秒内返回」。变异验证（把守卫改回 `UPDATE + EXISTS`）下它拿到
`code=[0, 5000]`（死锁），因此能防回归。双连接用例 `lastManagerGuardRejectsSecondAfterFirstCommits`
（原名 `…UnderWriteSkew`）只锁定「第一条提交后第二条以当前读拒绝」的语义——同一个变异下它是绿的，
**不承担回归防线职责**。日志：`docs/evidence/m02-m1-mutation-exists.txt`。

> 实现时的真 bug（保留记录）：第一版把条件写成 `NOT EXISTS`，语义正好反了（没有其他店长时反而放行），
> 被 `lastManagerCannotBeDisabledOrDowngraded` 当场抓红，改成 `EXISTS` 后才转绿；M1 再把它换成现在的「先锁后判」。

#### 7.17.5 前端

| 文件 | 职责 |
| --- | --- |
| `frontend-admin/src/views/admin/AccountList.vue` | 列表（门店/关键词/角色/状态筛选、分页 20）+ 新增/编辑抽屉 + 停用启用确认 + 重置密码弹窗；自己那一行禁用停用与重置按钮 |
| `frontend-admin/src/api/account.ts` | 四个接口与类型、用户名/密码规则常量 |
| `frontend-admin/src/constants/roles.ts` | 角色编码与中文名（对齐 `LoginUser.ROLE_*`），可分配角色只有 MANAGER / CASHIER |
| `src/router/index.ts`、`router/menus.ts` | 新增 `/admin/accounts`（title 员工账号），菜单权限 `[admin:*, account:manage]` |

失败处理：服务端返回 4001 / 403 时由 `http.ts` 统一 `ElMessage.error`，页面随后**整表重拉**，
不做乐观更新（停用最后一名店长失败后，卡片状态必须回到真实值）。

#### 7.17.6 本轮未做

角色增删改（`sys_role` 不动）、账号删除（只停用，`deleted` 保持 0）、账号跨店转移（storeId 不可改）、
登录失败锁定、自助修改密码、令牌版本号（让旧令牌立即失效）、任何 P1 增强。

证据：`docs/evidence/m02-account.md`、`docs/evidence/m02-http-check.txt`、`docs/evidence/m02-run.txt`、
`docs/evidence/m02-test-run.txt`、`docs/evidence/m02-typecheck.txt`（type-check / build 原始输出与 EXIT）、
`docs/evidence/m02-m1-red-test-run.txt`（M1 红跑日志）、`docs/evidence/m02-m1-mutation-exists.txt`（变异验证：改回 EXISTS 后
双连接用例绿、端到端并发用例红）、`docs/evidence/shots-m02/`（10 张）、
可复用脚本 `docs/evidence/scripts/m02-account-check.mjs`。

### 7.18 断线补偿（I-10）

对应任务书 6.4（断线重连与消息补偿）、3.2 K-07、10.2「断网一分钟后重连，遗漏订单可完整补齐」。
I-08 的「推送失败不补发」不变；补齐一律走增量拉取。**不做离线缓存、不做离线开单**（P-10 仍待排）。

#### 7.18.1 接口

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/kds/order/incremental?since=<epochMillis>` | `kds:view`（最小角色 MANAGER） | 本店 `updated_at >= since - 10 秒` 的订单；返回 `serverTime` / `hasMore` / `orders`；总部账号 403；带 `storeId` 参数或 `X-Store-Id` 头 4001；`since` 缺失 / 非数字 / 非正数 / 超前服务器 5 分钟一律 4001 |

- 单次上限 `INCREMENTAL_LIMIT = 200`：命中超过 200 条时 `hasMore=true` 并 `log.warn`，前端回退整表 `GET /api/kds/order/list`，**不静默截断**。
- `orders` 与看板卡片同构（`KdsOrderVO`，含明细），**包含全部状态 0–5**：断网期间被结账 / 取消 / 退款的单也要能被表达，终态由前端移除。
- 排序 `updated_at ASC, id ASC`（最旧的变更先补）；展示顺序仍由前端按 `created_at DESC, id DESC` 归一化。

#### 7.18.2 游标与 since 语义

- 游标 = 响应里的 `serverTime`（服务端在**执行查询之前**取的当前时间，取整到秒）；前端原样保存，下次作为 `since` 回传，**不用客户端本地时钟**。
- 查询边界 `updated_at >= (since − 10 秒)`：
  - `>=` 含边界，同一秒产生的多条订单不漏；
  - 10 秒回退窗口覆盖「事务先写 `updated_at`、后提交」那段：若增量恰好在两者之间并推进了游标，该行的 `updated_at` 会早于新游标，不回退就永远查不到（永久缺卡）；
  - 重复行由前端按 `orderNo` upsert 幂等吸收——**宁可重复不可漏**。
- `PushClient.lastOrderMessageAt` 只做观测，**不推进 since**：推送失败只 warn 不补发，消息时间晚于已提交的变更，拿它当游标会跳过「已提交但推送丢了」的订单。
- 首次进入没有游标：先整表 list，再向增量接口要一次 `serverTime` 作为种子（本地时钟**只用于这一次的 since**，游标一律用服务端 `serverTime`）。客户端时钟超前超过 5 分钟（后端对「超前」直接 4001）或网络异常时，前端**降级为整表模式**并停止重试取游标：首次进入已经 `loadAll()`，看板照常加载，之后重连一律整表兜底，不会因为种子失败起不来。

#### 7.18.3 去重与终态

- 唯一键 `orderNo`（`uk_order_no`）：增量重复返回、同一条 `NEW_ORDER` 重复下发，都只留一张卡；操作成功后的替换也改为按订单号 upsert。
- 终态（3 已结账 / 4 已取消 / 5 已退款）一律**移除**，不进主区也不进历史区；判断只在前端 `constants/orderStatus.ts` 的 `isTerminalStatus` 一处。
- 已出餐（2）不特殊处理：继续按 `readyAt + 5 分钟` 归档，不因「增量来的」跳过。

#### 7.18.4 补齐条数

`recoveredCount` = 一次增量合并中**本地状态真正发生变化**的订单数（新增卡片 / 字段值不同 / 终态移除），
内容完全相同的重复行不计入——所以同一 `since` 连拉两次，第二次为 0（dev 实测见 `i10-browser.txt` 3.5）。

#### 7.18.5 断网提示与操作

- WS 断开 ≠ HTTP 不通（单机与局域网都常见），接单 / 出餐**不看 connection 状态**，以请求实际结果为准。
- 失败顺序：**先置 `opError`（保证一定显示）**，再尝试 `loadAll()` 回滚真实状态；断网时刷新同样失败也只保留提示，不吞掉——`data-testid="op-error"` 红色横幅 + Element Plus message，不做乐观更新、不假装成功；重连成功清空。
- 连接状态条沿用既有 `conn-state` / `conn-banner`，新增 `recovered`（已补齐 N 单）与 `recovered-overflow`（增量超限，已整表刷新）。

#### 7.18.6 updated_at 无索引（遗留）

`biz_order` 只有 `idx_order_store_created / idx_order_store_status / idx_order_table`，**没有 `updated_at` 索引**；
增量查询走 `store_id` 前缀 + 回表过滤（本店订单扫描 + 过滤）。本轮可接受：dev 单店量级（`store_id=1` 47 单、`store_id=2` 3 单、全库 50 单）
+ 200 条上限 + 只在重连与新单合并窗口触发。若单店到万级，建议加 `idx_order_store_updated(store_id, updated_at)`——需改 `sql/schema.sql`，本轮未做。

#### 7.18.7 本轮未做

离线缓存、离线开单（任务书 P-10，P1，未排轮次）、增量翻页（超限直接整表）、多端登录互踢、
顾客端接入推送（进度页仍走 I-07 的 5 秒轮询）、终态的真实产生（3/4/5 属 I-12/I-14，dev 证据里用 SQL 模拟取消并注明）。

证据：`docs/evidence/i10-reconnect.md`、`i10-run.txt`、`i10-ws-check.txt`、`i10-browser.txt`、`i10-http-check.txt`、
`i10-test-run.txt`、`i10-typecheck.txt`、`i10-seed-fallback.txt`（种子降级只读验证）、`shots-i10/`（6 张）、
可复用脚本 `docs/evidence/scripts/i10-reconnect-check.mjs`、`docs/evidence/scripts/i10-seed-fallback-check.mjs`。

### 7.19 POS 桌台总览与开台 / 清台（I-11）

对应任务书 3.3 P-01/P-02、4.2 表12、6.2 legacy I-07、7.3 POS 适配、提示词包 §2.11。

**归属裁决**：开台（0→1）与清台（4→0）是业务流程动作，由 I-11 实现；「只读展示」指前端不推导、不修正状态，也不提供任意状态改写入口。3 待结账、4 待清台仍由 I-12 结账写入，本轮不写、不模拟业务写入。任务书 6.2 里编号 I-10 是 `/api/admin/report/summary`（报表），与本轮无关。

#### 7.19.1 接口与权限

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/pos/table/list` | `table:open` | 本店全部桌台（不分页），按 `area ASC, table_no ASC`；每卡带未结账金额 |
| POST | `/api/pos/table/open` | `table:open` | body `{tableId}`；只允许 0→1；与 6.2 legacy I-07 同路径 |
| POST | `/api/pos/table/clear` | `table:open` | body `{tableId}`；只允许 4→0，且该桌没有未结账订单 |

- 三个接口都**不接受** `storeId` 参数或 `X-Store-Id` 头，带了 4001（与 KDS 同句）；无令牌 401；总部账号 403「总部账号暂不支持收银台，请用门店账号登录」。
- 列表不分页：总览需要全店数据（dev 单店 54 张），区域筛选与桌号搜索在前端完成；单店上千桌再登记服务端筛选。
- 入参只有 `tableId`，`/api/admin/tables` 的 `TableSaveRequest` 保持不含 `status`；全系统没有「设置桌台状态」的接口或后台入口。
- 判定顺序固定为：401 → 403（无 `table:open`，等级制下不可构造）→ 4001（storeId）→ 403（总部）→ 404/403（桌台）→ 4002（状态）。

#### 7.19.2 状态只读映射

| 值 | 名称 | 颜色 | 本轮写入方 | 本轮不写 |
| --- | --- | --- | --- | --- |
| 0 | 空闲 | 绿 | I-11 清台 4→0 | 前端不写、不推导 |
| 1 | 已开台 | 蓝 | I-11 开台 0→1 | I-06 不写 1（直接 2，见 7.19.6） |
| 2 | 已下单 | 黄 | I-06 下单（已有，不改） | I-11 不写 2 |
| 3 | 待结账 | 红 | I-12 结账（未实现） | I-11 不写、不模拟业务写入 |
| 4 | 待清台 | 灰 | I-12 结账（未实现） | I-11 只读；清台时要求当前为 4 |

前端唯一来源是 `frontend-admin/src/constants/tableStatus.ts`（`TABLE_STATUS` / `TABLE_STATUS_LIST` / `tableStatusMeta` / `isTableStatusValue`）：值、名称、颜色、Element Plus 语义色、卡片十六进制色都只在这里定义一次。卡片只渲染接口/WS 给的状态值，再经常量映射；**不根据金额、订单数或出餐情况反推状态**。WS 收到未知状态值时忽略并 warn，不猜测。

#### 7.19.3 开台 / 清台前置、并发与错误码

- 开台与清台都先 `SELECT ... FROM dining_table WHERE id=? AND store_id=? AND deleted=0 FOR UPDATE`（当前读 + 行锁），持锁后再判定状态/未结账订单，最后执行**不带子查询**的普通 `UPDATE ... WHERE id=? AND store_id=? AND status=<from>`；影响 0 行即拒绝。
- **不把 `EXISTS` 塞进 UPDATE**：M-02 已实测，InnoDB 对 DML 子查询做隐式锁定读，并发下会把第二条合法请求卡到 `innodb_lock_wait_timeout`（50s）或死锁，最终变成 5000。本轮沿用 M-02 的修法，锁与判定放在 UPDATE 之前。
- **持锁后查订单为什么安全**：I-06 的下单事务必须先 UPDATE 同一张桌台（`OrderService.markTableOrdered`）才能提交，那条 UPDATE 会被本事务的行锁挡住，因此锁内不会出现新的、对本事务可见的未结账订单。锁外到达的下单会在清台提交后把桌台置 2，不会留下「已清台但仍挂着未结账单」的状态。
- 清台前置：桌台必须是 4，且 `biz_order` 中不存在 `status ∈ {0,1,2} 且 deleted=0` 的订单；空闲（0）不允许清台。
- 状态不允许统一 4002（`TABLE_UNAVAILABLE`，不挪用订单专用的 4004），`data` 为 null：
  - 「桌台当前为「已下单」，不允许开台」
  - 「桌台当前为「已下单」，不允许清台」
  - 「桌台当前为「待清台」，仍有 N 张未结账订单，不允许清台」
- 桌台不存在 404；他店桌台 403；参数/门店口径 4001。

#### 7.19.4 金额口径

卡片「当前金额」= 该桌未结账订单（`status ∈ {0,1,2}` 且 `deleted=0`）的 `pay_amount` 合计；已结账/已取消/已退款不计入。列表阶段固定两条 SQL：一次查本店桌台、一次查本店未结账订单（只取 `table_id` 与 `pay_amount`），再在内存中按桌台求和——**无 N+1**。开台/清台返回的单卡金额同样只算 0/1/2。

#### 7.19.5 实时消费与兜底

- POS 使用自己的 `PushClient` 实例；I-08 的 AUTH 5 秒、心跳 30 秒、判死 60 秒、退避 1/2/4/8/16/30 秒与关闭码**一项未改**。
- `TABLE_STATUS`：按 `tableId` 就地更新卡片状态；桌台不在本地（如刚新建）则整表重拉；未知状态忽略。
- 金额刷新：`NEW_ORDER` / `ORDER_STATUS` / `ORDER_CANCEL` 到达后 300ms 防抖整表重拉；`TABLE_STATUS=2` 也触发一次（金额可能已变），与 NEW_ORDER 合并成一次请求。
- 断线重连成功：整表重拉。POS 不做增量拉取（I-10 的增量接口是 `kds:view`，不给 POS 用）。
- 动作失败：先置 `opError`（保证显示），再尝试整表回滚；断网时刷新失败只保留提示，不做乐观更新、不假装成功。

#### 7.19.6 I-06 直接置 2 的差异登记

任务书 4.2 表12 写「I-06 首单落在未开台桌时随下单置 1」，但 I-06 已冻结的实现是 `OrderService.markTableOrdered` **直接置 2**、不经过 1（见 7.13）。本轮**不改 I-06**：开台 1 只由 POS 开台动作产生；未开台桌首单仍直接 2。影响是「1 已开台」只代表「服务员已开台、尚未下单」，不代表首单路径。若后续要让 I-06 走 1→2，必须先改冻结契约并重跑 I-06 基线，不属本轮。

#### 7.19.7 服务人员与 opened_by / opened_at

- 令牌账号同时作为操作人与服务人员写入 `operation_log`：`user_id` / `username` 快照、`action` 为「开台」/「清台」、`object_type = dining_table`、`detail` 含桌号、状态变化与服务人员，如「桌台 A01 0→1，服务人员=李收银」；时间由 `operation_log.created_at` 记录。
- `dining_table` **没有** `opened_by` / `opened_at` 列，本轮**不改 `sql/schema.sql`**。若论文或后续需求要求桌台上独立保存服务人员/开台时间，需要加列并单独批准；现有日志表已满足「记录操作人与时间」。

#### 7.19.8 交付物偏离说明

提示词包 §2.11 的交付物写 `views/pos/table` 页面。本轮**未新增 `/pos/table` 路由**：总览组件落在 `frontend-admin/src/views/pos/TableOverview.vue`，`PosHome.vue` 作为 `/pos` 入口直接渲染它；路由表、`landing.ts`、`menus.ts` 的收银台权限口径均未改。交付物以 `views/pos/` 下组件为准。

#### 7.19.9 本轮未做

开单/加菜退菜/结算/打印/退款/交班（I-12~I-14）、离线缓存与离线开单（P-10）、POS 增量拉取、3/4 的真实业务写入（I-12）、单店上千桌的服务端筛选、独立的 `opened_by/opened_at` 列。

#### 7.19.10 证据

`docs/evidence/i11-pos-table.md`、`i11-run.txt`、`i11-http-check.txt`、`i11-ws-check.txt`、`i11-browser.txt`、`i11-test-run.txt`、`i11-typecheck.txt`、`shots-i11/`（7 张）、可复用脚本 `docs/evidence/scripts/i11-pos-table-check.mjs`。契约测试 `PosTableTest` 11 条，全量 151 条绿；dev 实测 33 项 0 失败。

### 7.20 POS 开单、改单与结算（I-12）

对应任务书 3.3 P-04/P-05/P-06、4.1 表11、4.4、4.5、6.1、7.3；提示词包 §2.12。
本轮实现前台开单（source=2）、改单（加菜 / 加减数量 / 退菜 / 改备注）、优惠（整单折扣 / 单品赠送 / 抹零）、
结算（管理端一键结算，后端自动补做发起结账 2→3；现金/银行卡即时、微信/支付宝模拟支付单 + 轮询 + 演示入口）、支付记录与桌台 3/4 写入。
打印（I-13）、退款与交班（I-14）、整单取消（I-14）、C-07 合并结算（待排）、任何真实支付通道均不做。

#### 7.20.1 接口与权限

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/pos/order/menu` | `order:create` | 本店在售分类 + 菜品 + 规格；复用顾客端可见性/定价，规格批量查（无 N+1） |
| GET | `/api/pos/order/table/{tableId}` | `order:create` | 桌台当前未结账订单（0/1/2）+ 服务端聚合的 `unpaidTotal` |
| GET | `/api/pos/order/{orderId}` | `order:create` | 订单详情（明细带主键/规格/状态标签），改单与结算页共用 |
| POST | `/api/pos/order/open` | `order:create` | 前台开单：source=2、status=0；桌台必须 1/2（空闲先开台） |
| POST | `/api/pos/order/{orderId}/items` | `order:create` | 加菜 |
| PATCH | `/api/pos/order/{orderId}/items/{itemId}` | `order:create` | 改数量（传目标值，≥1） |
| POST | `/api/pos/order/{orderId}/items/{itemId}/return` | `order:create` | 退菜（明细置 3，保留快照） |
| PATCH | `/api/pos/order/{orderId}` | `order:create` | 改整单备注 |
| POST | `/api/pos/order/checkout` | `order:settle` | 发起结账（兼容保留）：桌台 2→3，要求该桌所有未结账单都已出餐；管理端已隐藏按钮，点击结算时后端自动补做 |
| POST | `/api/pos/order/{orderId}/settle` | `order:settle` | 结算（一键）：订单 2→3；桌台 2 已下单时在同一事务内自动补做发起结账 2→3（未全部出餐 4002「仍有 N 张订单未出餐」）；现金/银行卡即时，微信/支付宝落待支付模拟单 |
| GET | `/api/pos/pay/{payNo}` | `order:settle` | 轮询支付状态（只读） |
| POST | `/api/pos/pay/{payNo}/mock-success` | `order:settle` | **演示**触发模拟支付成功（UI 标注模拟，不接真实通道） |

- 门店只从令牌取：全部接口不接受 `storeId` 参数或 `X-Store-Id` 头，带了 4001（与 KDS / I-11 同句）；
  总部 403；判定顺序 401 → 403（无权限，等级制下不可构造）→ 4001 → 403（总部）→ 404 → 403（他店）→ 4004 → 4002。
- 与 6.2 legacy：`POST /api/pos/order/settle` 路径一致；legacy「I-08」是结算、「I-09」是退款（I-14），本轮按迭代 I-12 做。

#### 7.20.2 改单状态边界

- 只允许订单 **0 待接单 / 1 制作中** 改单；2 已出餐只能结算；3/4/5 一律 4004。
- 收银端**不改订单状态**：不替后厨接单（0→1）、不出餐（1→2）；改单只改内容。
- 加菜的新明细**继承订单当前明细状态**（订单 0 → 新行 0；订单 1 → 新行 1），
  避免「整单已出餐、明细还待制作」。后厨不单独接单新增菜品，KDS 靠整表重拉看到新明细；
  「新增菜品」提示本轮不做（登记待排）。
- 退菜置 `order_item.status=3`（已退）并保留价格快照用于对账；退掉最后一条有效明细返回 **4001**，
  不允许把订单退成空单（结算侧再兜一道：`pay_amount` 必须 > 0）。

#### 7.20.3 桌台 3 / 4 的聚合规则

- 一键结算（2026-12-19 方案 A）：管理端「发起结账」按钮已隐藏，收银员选中未结账订单直接点右侧「结算」即可。桌台仍为 **2 已下单** 时，后端在**同一事务、同一把桌台行锁**内自动补做发起结账：校验该桌存在未结账订单且**全部为 2 已出餐** → 桌台 2→3 → 记「发起结账」日志（detail 含「2→3（结算时自动发起结账）」）→ 推 `TABLE_STATUS(3)`，随后继续结算。
- 未全部出餐：桌台 2 时直接结算返回 4002「桌台当前为「已下单」，仍有 N 张订单未出餐，不允许结算」，桌台与订单均不改动；桌台已为 3 待结账且订单未出餐仍按订单口径 4004。管理端「结算」按钮对未出餐订单也可点击，以展示后端提示。
- 其他桌台状态：0 空闲 / 1 已开台 / 4 待清台直接结算一律 4002，不自动开台或清台。`POST /api/pos/order/checkout` 接口保留兼容（现有脚本/联调仍可调用）；自动发起结账后若结算失败（如折扣超限 403），整笔事务回滚，桌台保持 2 且不留日志/推送。
- 支付成功：订单 2→3 后，若该桌已无 `status ∈ {0,1,2}` 的订单，桌台 3→4；仍有未结账单则保持 3。
- 同桌多单（I-06 允许，dev 现场存在）按整桌聚合判断，但**结算逐单进行**；C-07「合并同一订单分别结算」待排。
- 并发：发起结账/结算先锁桌台行再锁订单行；改单只锁订单行，任何路径都不锁桌台行（避免成环）。
  I-11 清台的「先 SELECT ... FOR UPDATE 再判定再普通 UPDATE」写法复用，不把 EXISTS 塞进 UPDATE。

#### 7.20.4 金额与优惠

- 服务端重算：`total_amount = Σ有效明细 amount`；`pay_amount = 明细合计 − discount_amount`；
  `discount_amount` 含整单折扣 + 赠送 + 抹零；`payment_record.amount` 与 `pay_amount` 同源写入。
- 顺序（不重复优惠）：**先剔除赠送行 → 对剩余金额打折 → 最后抹零**，`discount = total − pay` 恒等。
- 阈值（常量 `PosDiscountPolicy`，不按门店/账号配置）：

| 角色 | 折扣总额上限 | 单品赠送 | 抹零 |
| --- | --- | --- | --- |
| CASHIER 收银员 | 明细合计的 10% | **不允许（403）** | 允许，差额 ≤1.00 元且计入上限 |
| MANAGER 店长 | 30% | 允许（金额计入上限） | 同上 |
| HQ_ADMIN 总部 | 50%（仅登记，POS 403 不可达） | — | — |

- 收银员整单赠送会被 403 拒绝，不能借赠送绕过 10% 上限；赠送金额与折扣、抹零合并计算后再校验上限。
- 对账口径：**只统计 `payment_record.status=1`**；`status=2`（已关闭）保留追溯（切换支付方式 / 现金结算后的残留模拟单）。
  一单一条已支付记录由「订单状态条件更新 2→3」作为闸门 + 桌台行锁串行化保证（schema 未加唯一键）。

#### 7.20.5 模拟支付与演示入口（含项目级偏离）

- 微信 / 支付宝：`settle` 生成 `payment_record(status=0)` 与 `pay_no`，返回 `mockContent = MOCKPAY:<payNo>`；
  订单保持 2、桌台保持 3；前端 1.5 秒轮询、120 秒超时（`constants/payment.ts` 常量）。
- 「演示：触发支付成功」按钮在 UI 上明确标注「模拟」；`mock-success` 幂等，订单已结算时返回 200 并把残留待支付单置 2。
- **项目级偏离**：doc1 4.5 要求前端展示二维码，但本项目没有任何二维码图片生成能力（2026-12-19 起管理端为桌台二维码引入前端 `qrcode` 依赖并渲染图片，但模拟支付的 `MOCKPAY` 仍按文本展示）
  （后端无 zxing/qrcode，`/qr-code` 返回内容字符串；前端 `qrcode` 依赖仅用于桌台二维码）。
  因此本轮同样只展示 `MOCKPAY:<payNo>` 文本，不生成可扫码图片、不含任何真实支付链接；
  I-16 素材盘点时再决定是否补渲染（需新增依赖，需单独批准）。
- **会员储值（I-24）**：`method=5` 为即时支付，结算同事务扣减会员余额后直接落 `payment_record(status=1)`，**不走模拟支付单与回调 mock**（`PaymentMethod.MEMBER_BALANCE.isImmediate()=true`）；仅支持整单余额支付，不支持组合支付。I-25 起储值单小票在服务端补 `memberPhoneMasked` / `memberBalanceAfter` 两字段（见 7.28.1）。

#### 7.20.6 库存口径 A 的落地（已裁决）

- **下单即扣 DB 是唯一扣减时点**：I-06 与本轮开单/加菜共用同一套
  `Redis 预扣（StockPreDeductService）→ DB 条件扣减（dish_sku.stock >= n）`，不另写一套。
- 加菜/加数量：预扣失败 4003，Redis 异常 fail-closed 5000；事务回滚时 Redis 自动回补。
- 减数量/退菜：DB `stock = stock + n` 条件加回 + Redis `INCRBY`；任一侧失败只 warn（与 I-06 restore 同口径），
  不让「回补失败」把退菜变成失败。
- 确认时点只留痕：`accepted_at / ready_at / settled_at` 就是确认时点，**不二次扣减、不新增列、不改 schema**。
- **不做超时未支付扫描任务**：桌台点单是先吃后付，当前流程没有「超时未支付」状态；
  自动取消会把用餐中的订单回补掉。登记为 doc1 4.4 第 6 条的口径偏离。

#### 7.20.7 为复用做的最小重构（I-06 语义不变）

- `OrderService.create` 参数化 `source` 与操作人：扫码入口仍写 `SOURCE_QR`、日志仍为「扫码下单 …」；
  新增 `createPos` 只把来源改为 2、日志改为「前台开单 …」。金额重算、预扣、条件扣减、幂等键、
  置 2 时机、事务边界、失败回滚全部不变；`OrderCreationTest` 17 条与全量 175 条守护。
- `CustomerOrderService` 抽出 `createInternal`，扫码与前台开单共用「幂等三层 → 桌台锁 → 撞单号重试 →
  解锁后推 NEW_ORDER」；扫码入口行为逐字不变。
- `OrderService.markTableOrdered` 收紧为「状态真的变化才推 TABLE_STATUS(2)」：条件更新 `status <> 2`，
  同桌第二张单不再推一条无意义的 TABLE_STATUS（最终状态不变）。
- 改单推送复用 `ORDER_STATUS(old=当前, new=当前)`，不新增第七种 type；KDS 收到同状态消息走**静默增量**
  （不显示「已恢复连接」横幅、不改 `recoveredCount`），只有重连后的增量才显示补齐条数。
  该静默路径有独立只读验证（5/5：注入同状态消息后无横幅、recoveredCount 仍为 null，见 `i12-kds-silent.txt`）。

#### 7.20.8 本轮未做与遗留

- 打印（I-13）、退款与交班（I-14）、整单取消（I-14，与退款共用回补逻辑）。
- C-07 用餐中继续下单合并至同一订单并分别结算（P1，登记待排）。
- 单品赠送无独立字段：不改 schema，赠送只体现在 `discount_amount` 与 operation_log，
  I-07 详情看不到「哪行是赠品」；需要加列时单独批准。
- `opened_by/opened_at` 仍未落列（I-11 起登记），操作人与服务人员在 operation_log。
- 真实支付通道未接入（模拟支付仍以 MOCKPAY 文本展示，见 7.20.5）；桌台二维码已在管理端渲染为图片（见 7.6）。
- 真实局域网断网未验；POS 结算页只做前端轮询超时。

#### 7.20.9 关键操作日志

开单「前台开单」、改单「改单」、退菜「退菜」、发起结账「发起结账」、结算「结算」/「支付成功」、
演示入口「模拟支付成功」，均写 `operation_log`：门店、操作人、动作、对象类型与主键、明细与时间。
结算明细含支付方式、应收、优惠、赠送金额与支付单号。

#### 7.20.10 证据

`docs/evidence/i12-pos-order.md`、`i12-run.txt`（43 项，2026-12-19 已适配「隐藏发起结账按钮 + 未出餐提示 + 直接结算」）、`i12-http-check.txt`、`i12-ws-check.txt`、
`i12-browser.txt`、`i12-kds-silent.txt`（KDS 静默增量 5/5）、`i12-test-run.txt`（历史 I-12 记录 175 条）、`i12-typecheck.txt`、
`shots-i12/`（8 张：POS 7 + KDS 1）、可复用脚本 `docs/evidence/scripts/i12-pos-order-check.mjs` 与
`docs/evidence/scripts/i12-kds-silent-check.mjs`。
契约测试：PosOrderTest 12 + PosSettleTest 14（2026-12-19 改为 14 条，含桌台 2 自动发起结账、未出餐提示、回滚与同桌多单）；最新全量 251 条绿（`docs/evidence/i21-backend-test.txt`）。dev 实测 43 项 + KDS 静默增量只读验证 5 项，均 0 失败。
### 7.21 POS 小票打印（I-13）

对应任务书 3.3 P-07、4.6 表13、10.2、10.3 第 5 步、提示词包 §2.13。
本轮实现 58mm 小票模板、结账成功自动打印、手动重打/补打、打印记录与失败提示；
**不做**云打印厂商对接、交班小票、退款小票、任何打印 SDK 或第三方服务。

#### 7.21.1 接口与权限

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/pos/order/{orderId}/receipt` | `order:settle` | 服务端组装小票；只允许已结账订单（3）；只读，预览不计打印次数 |
| POST | `/api/pos/order/{orderId}/receipt/log` | `order:settle` | 上报可观测打印结果；第 1 次记「打印小票」，之后记「重打小票」 |
| GET | `/api/pos/order/table/{tableId}/last-settled` | `order:settle` | 补打入口：本桌最近一张已结账订单，只返回 `orderId/orderNo/settledAt` |

统一口径：门店只从令牌取，带 `storeId` 参数或 `X-Store-Id` 头一律 4001；总部 403；他店 403、不存在 404；
未结账 4004（句式「订单当前为「<标签>」，不允许打印小票」，data=null）；判定顺序与 I-11/I-12 同构。
`last-settled` 为本轮新增的只读接口，无副作用，不改任何既有接口。

#### 7.21.2 模板字段与取值来源（doc1 4.6 逐项）

| 小票字段 | 取值来源 |
| --- | --- |
| 门店 | `store.store_name`（storeId 取自令牌） |
| 桌号 / 订单编号 | `biz_order.table_no`（下单快照） / `biz_order.order_no` |
| 下单 / 结账 / 打印时间 | 服务端按 `yyyy-MM-dd HH:mm:ss` 格式化，**前端不取本地时钟、不再加工** |
| 菜品与规格数量 | `order_item` 有效行（`status != 3`）：菜名、规格、×数量、单价、金额 |
| 合计 / 优惠 / 应收 | `total_amount / discount_amount / pay_amount`（应收 = 实收） |
| 支付方式 | 该订单 `payment_record.status=1` 的最新一条；微信/支付宝标注「（模拟支付）」 |
| 收银员 | 支付记录操作人（含软删账号）`real_name` → `username` → 当前令牌 `realName/username` → 「未知」 |
| 页脚序号 | 「第 `printCount + 1` 次打印」：`printCount` 是已完成日志条数，不含本次；重打后按日志接口返回刷新 |
| 已退明细 | `status=3` **不显示**（退菜发生在结算前，小票只呈现有效消费） |

页脚序号以服务端统计为准；并发下两个终端可能得到同一序号，**不作为对账依据**。
`sys_user` 有 `@TableLogic`，收银员账号被软删/停用后仍通过 `SysUserMapper.selectRawById`（不过滤 `deleted`）
取到姓名，避免小票退化成「未知」；认证过滤器会拒绝已软删账号的令牌，因此重打需由其他在岗账号操作。

#### 7.21.3 触发方式、手势限制与去重

- 现金/银行卡：结算返回 `payment.status=1` → 前端进入 `/pos/receipt/{id}?auto=1`。
- 微信/支付宝：轮询到 `status=1` 或「演示：触发支付成功」返回 `status=1` → 同上去小票页。
- 去重两层：结算页 `receiptOpened` 守卫（同一页面生命周期只跳一次）；小票页模块级 `Set` 记录本会话已自动打印的订单。
  因此「轮询成功 + mock-success 返回」双路径只自动打印一次，`operation_log` 恰好 1 条（dev 实测断言）。
- 自动打印在小票页挂载后执行一次；执行后 `router.replace` 去掉 `auto` 参数，刷新不会再次自动打印。
- **手势限制**：`window.print()` 没有返回值；自动打印发生在异步跳转之后（无用户手势），
  kiosk/浏览器策略可能拦截。兜底：监听 `beforeprint`，**1 秒内未触发即提示「可能被浏览器拦截」并保留手动按钮**，
  该次记为 `BLOCKED`；手动「打印小票 / 重打小票」按钮常驻（高度 48px）。
- 手动入口三处：小票页「打印/重打小票」；结算成功面板「查看 / 重打小票」；
  桌台总览在**待清台（4）**时显示「重打小票」（经 `last-settled` 定位，不自动打印）。

#### 7.21.4 打印记录口径（不建新表）

- 写 `operation_log`：`action` = 第 1 次「打印小票」、之后「重打小票」；`object_type=OBJECT_ORDER`，
  `object_id=订单主键`；`detail` 含订单号、第 N 次、结果、明细行数、合计/优惠/应收。沿用 512 字符截断。
- 次数统计：`operation_log` 中该订单 `action IN ('打印小票','重打小票')` 的条数。
  **两个 `printCount` 语义不同**：`GET receipt` 返回「不含本次」（页脚显示 +1），`POST receipt/log` 返回「含本次」
  （重打后直接用它刷新）；字段名相同但不可互换，后续轮次不得替代。
- 结果三态（只记录**可观测**事实）：`PRINTED` = `beforeprint` 已触发（**已调起打印，不是出纸凭证**）；
  `BLOCKED` = 1 秒内未观测到 `beforeprint`（疑似拦截）；`ERROR` = JS 异常。
- **用户取消与硬件失败（缺纸/离线）不可检测**；浏览器不提供打印结果，`afterprint` 在对话框关闭时触发、
  无法区分取消与确认。本项目不做任何「打印成功/失败」的硬件层声称。
- 重打只调小票接口 + 写一条日志：**不生成支付记录、不改订单/桌台状态**（契约测试断言支付记录条数与金额不变）。
- 不建表理由：次数与摘要可由日志聚合，`operation_log` 字段足够；建表需改 `sql/schema.sql`，待单独批准。

#### 7.21.5 58mm 排版与打印预览

- `@page { size: 58mm auto; margin: 0 }`，由小票页挂载时动态注入、卸载时移除，不污染其他页面打印。
  - **I-25 修正**：文件底部非 scoped `<style>` 的静态 `@page` 已删除（原先会常驻文档）；且实测 Chromium 丢弃非法的 `size: 58mm auto`（回退 Letter 612pt），动态声明改为合法的 `@page { size: 58mm 297mm; margin: 0 }`（PDF 页宽 163.92pt），详见 7.28.3。
- 32 列/行口径：`width: 58mm`、`padding: 2mm`、`font: 10px Consolas/'Courier New'/monospace`；
  单字符约 5.5px，32 字符约 46.6mm，落在约 54mm 可打印宽度内。
- 明细两行：第 1 行菜名/规格 `word-break: break-all` 自动换行；第 2 行 `flex space-between`，
  左「×数量 单价」、右「金额」，右对齐不靠空格凑位；金额统一两位小数。
- 预览用**同页路由**（不开新窗口、不用 iframe）：轮询成功时无用户手势，`window.open` 会被弹窗拦截；
  iframe 的打印目标在不同 Chromium 版本不一致；同页 DOM 可被 CDP 逐项断言，也天然支持重打。
- `@media print` 通过挂载时给 `body` 加 `receipt-printing` 类：隐藏导航、按钮、提示，只输出 `.receipt-sheet`；
  卸载时移除类。dev 实测在 print 媒体下断言「导航 hidden / 小票 visible」。

#### 7.21.6 方案与厂商（doc1 4.6 要求写明）

**方案：浏览器 `window.print()` + 58mm CSS 打印，无云打印厂商、无打印 SDK、无第三方服务。**
原因：项目目标环境为 Edge/Chromium 触摸一体机；引入云打印厂商需要新增依赖与外部账号，且本项目红线禁止接入第三方服务。
doc1 4.6 的「可选云打印服务」在本项目中不选；该表要求「论文中须明确所选方案与厂商」，此处明确为「浏览器打印，无厂商」。

#### 7.21.7 本轮新增接口登记

`GET /api/pos/order/table/{tableId}/last-settled` 为 I-13 新增的只读接口，仅用于补打入口：
权限 `order:settle`、桌台必须属本店（他店 403）、无已结账订单 404、只返回 `orderId/orderNo/settledAt`，
不返回金额等业务数据；不修改任何既有接口与冻结契约。

#### 7.21.8 本轮未做与如实登记

- 云打印对接、交班小票、退款小票：未做（交班/退款属 I-14，退款小票待排）。
- 用户取消、缺纸/离线等硬件失败：**不可检测**，只记录前端上报的可观测三态，不做任何成功/失败声称。
- `BLOCKED` 分支在无头 Edge 下无法真实构造（`beforeprint` 会触发），dev 实测用 dev-only 钩子
  `__posReceiptDisableBeforeprint()` 关闭观测来覆盖；生产构建该钩子被摇树删除（dist grep 0 命中）。
- 1024×768 为 CDP 设备指标模拟，不是物理显示器；58mm 为 CSS 尺寸，未在物理热敏打印机上验证。
- 打印序号并发可能重复（以服务端统计为准，不对账）；`printCount` 不参与金额对账。

#### 7.21.9 证据

`docs/evidence/i13-receipt.md`、`i13-run.txt`（39 项）、`i13-http-check.txt`、`i13-browser.txt`、
`i13-test-run.txt`（187 条，新增 PosReceiptTest 12 条）、`i13-typecheck.txt`（type-check/build EXIT=0、dist 钩子 0）、
`shots-i13/`（5 张：自动打印预览、重打、BLOCKED、print 媒体、总览补打入口）、
可复用脚本 `docs/evidence/scripts/i13-receipt-check.mjs`。

### 7.22 POS 退款、整单取消与交班（I-14）

对应任务书 3.3 P-08/P-09、4.1 表11、4.5、5.1 表14、6.1、7.5、7.3；提示词包 §2.14。
本轮实现整单/单品退款、退款原因与分级审核、审核通过后的库存回补、整单取消（0→4）、
交班（开班/交班/汇总/与支付记录核对/报表打印）。不做财务对账、跨店汇总、发票、退款小票、
交班小票、顾客端取消、C-07 合并结算、任何真实退款通道（退款是模拟记账，只写 refund_record / refund_item）。

#### 7.22.1 接口与权限

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/pos/order/refund` | `refund:apply` | body `{orderId, refundType(1整单/2单品), itemIds[], reason}`；超阈值落待审核 |
| GET | `/api/pos/order/{orderId}/refunds` | `refund:apply` | 该订单退款记录（含逐行金额） |
| POST | `/api/pos/order/cancel` | `refund:apply` | 整单取消 0→4 |
| GET | `/api/pos/order/by-no/{orderNo}` | `refund:apply` | 退款入口按订单号定位（只读，本店范围；他店订单号 404） |
| GET | `/api/pos/refund/pending` | `refund:audit` | 待审核列表（店长） |
| POST | `/api/pos/refund/{id}/approve` | `refund:audit` | 审核通过并执行退款 + 回补 |
| POST | `/api/pos/refund/{id}/reject` | `refund:audit` | 驳回，原因写 `audit_remark` |
| POST | `/api/pos/shift/open` | `order:settle` | 开班（同一收银员唯一进行中班次） |
| POST | `/api/pos/shift/close` | `order:settle` | 交班 + 汇总 + 独立核对 |
| GET | `/api/pos/shift/current` | `order:settle` | 当前班次（进行中；无则 null） |
| GET | `/api/pos/shift/{id}` | `order:settle` | 班次报表 |
| POST | `/api/pos/shift/{id}/print-log` | `order:settle` | 打印交班报表上报（三态复用 I-13） |

门店只从令牌取，带 `storeId` 参数或 `X-Store-Id` 头一律 4001；总部 403；无令牌 401；
判定顺序与 I-11/I-12 同构（401 → 403 → 4001 → 总部 403 → 404/403 → 4004）。
`StoreScopeInterceptor` 的豁免清单加入 `refund:apply` / `refund:audit`（权限判定不变）。

#### 7.22.2 退款状态与阈值

- 只允许订单 **3 已结账**；整单退款 3→5；单品退款订单保持 3，累计退完时置 5。
- 收银员直通（三条全满足）：单笔 ≤ **50.00 元**、比例 ≤ **30%**、`settled_at` 与当前**同自然日**；
  跨日或 `settled_at` 为空一律待审核。**整单退款金额等于 `pay_amount`、比例恒为 100%，
  因此收银员发起整单退款一律待审核**；店长及以上发起直接执行（视同自审，日志同时记申请人与审核人）。
- 待审核期间订单状态、库存、推送都不变；审核通过才按 `refund_item` 逐条「明细 status != 3 → 3」并回补
  （`rows=1` 才回补，`releaseStock` 无幂等）。
- 驳回原因写 `refund_record.audit_remark`（I-14 新增列）与 `operation_log`。
- 同一订单同时只允许一条待审核退款单（整单/单品共用）；同一明细不得重复退。

#### 7.22.3 金额分摊与对账

```
单品退款额 = HALF_UP(item.amount × pay_amount / total_amount, 2)
覆盖全部有效明细时最后一行 = pay_amount − 已通过退款合计（兜底）
累计退款 ≤ pay_amount
```

- `Σ refund_item.amount = refund_record.amount`（整单退款也逐行落 `refund_item`）。
- 对账：`实收 = Σ payment_record(status=1).amount − Σ refund_record(audit_status=1).amount`；
  退款**不写也不改** `payment_record`；`refund_record.payment_id` 指向该订单 `status=1` 的支付记录。
- 示例：total=100、pay=81，明细 33.33/33.33/33.34 → 两次 27.00 + 末次兜底 27.00 = 81.00。

#### 7.22.4 整单取消与桌台回退

- 只允许 **0→4**（收银端；顾客端取消未做，登记待排）；条件更新 `WHERE status=0`，影响 0 行即 4004。
- 明细逐条置 3 并回补；取消后若该桌已无 status ∈ {0,1,2} 的订单**且桌台为 2**，桌台 2→1；任何情况不置 0。
- 推送 `ORDER_CANCEL`（I-08 六 type 之一，带取消原因，不是 `ORDER_STATUS`）；桌台回退时再推 `TABLE_STATUS(1)`。
- KDS 端消费 `ORDER_CANCEL` 移除对应卡片（不改 `recoveredCount`、不显示「已补齐」横幅）。

#### 7.22.5 交班汇总与核对

- 开班：锁 `sys_user` 行后查再插，保证同一收银员同时只有一个进行中班次（`shift_record` 无该维度唯一键）。
- 窗口 `[start_time, 交班时刻]`：
  - `cash_amount` = 窗口内已支付且 method=3；`online_amount` = method ∈ {1,2,4}；**method=5（会员储值，I-24）既不计现金也不计线上**（储值消费是预收款消耗，不产生当班现金流），但仍计入 `order_count`；`methods[]` 随 `PaymentMethod` 枚举自动多出「会员储值」行；
  - `refund_amount` = 窗口内已通过退款按 `audit_at` 归集（跨班退款落退款发生的班次）；
  - `discount_amount` = 窗口内订单（`settled_at` 落窗）的优惠合计（I-14 新增列）；
  - `order_count` = 窗口内已支付记录的 distinct 订单数。
- 交班写入后用**独立新事务**（REQUIRES_NEW）重新查库，逐项比较：相等 `matched=true`；
  不相等只 warn 并在报表显示两组数值，**不让交班失败**。
- 交班报表打印复用 I-13 的 `window.print` 与三态；打印记录写 `operation_log`（action「打印交班报表」）。
- I-25 修正打印版式：交班页挂载 `body.shift-printing` 并动态注入 `@page { size: A4 portrait; margin: 10mm; }`，`@media print` 隐藏 `.shell-aside` / `.shell-header`，只输出 A4 报表（见 7.28.3）。

#### 7.22.6 4004 句式族

| 对象 | 句式 |
| --- | --- |
| 订单 | 「订单当前为「<标签>」，不允许退款 / 取消 / 结算 / 审核退款」 |
| 退款单 | 「退款单当前为「已通过 / 已驳回」，不允许审核」 |
| 班次 | 「班次当前为「进行中 / 已交班」，不允许交班」 |

这是 I-09 订单句式的同构扩展，4004 不是订单专用。

#### 7.22.7 schema 三处变更（2026-12-05 已批准）

- 新增 `refund_item`（逐行退款明细，`uk_refund_item(refund_id, order_item_id)`）；
- `refund_record` 增加 `audit_remark`；`shift_record` 增加 `discount_amount`。
- dev 库用「先查 information_schema 再 ALTER」的可重复方式；测试库重建导入；其余表/列/索引/注释未动。

#### 7.22.8 Redis 回补偏低（沿用 I-06，不超卖）

`StockPreDeductService.restore` 用 INCRBY：键已过期时会凭空建键（值 = 回补量而非库内现值 + 回补量），
Redis 偏低、最多短暂假售罄，**不会超卖**；DB 以 `dish_sku.stock` 为准。本轮不改实现，仅登记。

#### 7.22.9 本轮未做

财务对账、跨店汇总、发票、退款小票、交班小票、顾客端取消、C-07 合并结算、真实退款通道；
退款是模拟记账（只写退款表，不产生资金流）。

#### 7.22.10 证据

`docs/evidence/i14-refund-shift.md`、`i14-run.txt`（45 项）、`i14-http-check.txt`、`i14-ws-check.txt`、
`i14-browser.txt`、`i14-test-run.txt`（211 条，新增 PosRefundTest 16 + PosShiftTest 8）、`i14-typecheck.txt`、
`i14-ddl.txt`（DDL 前后）、`shots-i14/`（7 张）、可复用脚本 `docs/evidence/scripts/i14-refund-shift-check.mjs`。

### 7.23 统计报表（I-15）

对应任务书 3.4 A-08、4.3、6.2 legacy `/api/admin/report/summary`、7.3、10.2、10.3 第 6 步；提示词包 §2.15。
本轮实现营业汇总、订单量、菜品销量排行（销量/金额双口径）、时段分布、内联 SVG 图表与门店切换（总部跨店汇总 + 单店下钻）。
会员分析、报表导出图片、财务对账、任何第三方接口均不做；销量预测由 **I-23 新增**（`GET /api/admin/report/forecast`，见 7.26）。

#### 7.23.1 接口与权限

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/admin/report/summary` | `report:view`（最小 MANAGER） | 一次返回 scope / range / kpi / hours[24] / topDishes[≤10] / stores[]（仅 ALL 模式） |

参数：`storeId`（总部可选）、`dateFrom` / `dateTo`（`yyyy-MM-dd`，默认今日）、`sort`（`sales` 默认 / `amount`）。
错误：401 未登录；403 无 `report:view`（收银员）或店长跨店；404 总部下钻的门店不存在；
4001 = `storeId` 非数字、日期格式错、`from > to`、跨度 > 92 天、`sort` 非白名单；空窗口返回 200 + 全 0（不是错误）。

4001 有**两类来源**，都不改 `GlobalExceptionHandler`：
① `storeId=abc` / 日期格式错 → 参数绑定 `MethodArgumentTypeMismatchException` → 现有处理器 4001
（拦截器的 `readStoreId` 对非数字是静默 null，兜不住，只能靠参数绑定）；
② `from > to`、跨度超限、`sort` 非法 → `ReportService` 显式抛 4001。
`storeId=`（空串）按 Spring 的绑定规则视为未传 → 取令牌门店，200（契约测试有断言）。

#### 7.23.2 指标口径表（与订单/支付/退款三方核对）

统计订单集 **S** = `biz_order` 中 `deleted=0`、**`status IN (3,5)`**、`settled_at ∈ [from 00:00, to+1 00:00)`。

| 指标 | 口径 | 说明 |
| --- | --- | --- |
| 毛营业额 `grossRevenue` | `Σ pay_amount(S)` | 与订单列表「金额」列同源 |
| 退款额 `refundAmount` | `Σ refund_record.amount`（`audit_status=1`、`deleted=0`、按 `order_id` 关联 S） | 按**订单归属期**归集 |
| 净营业额 `netRevenue` | 毛 − 退 | doc2「营业额扣除退款」 |
| 待审核退款 `pendingRefundAmount` | `Σ amount(audit_status=0)`，同归期 | **不扣净额**，用于解释净额偏高 |
| 订单量 `orderCount` | `count(S)` | Σ 时段订单量 = 该值 |
| 已取消 `cancelledCount` | `count(status=4)`，按 **`created_at`** | 取消无 `settled_at`，**不参与**时段恒等式 |
| 优惠合计 `discountAmount` | `Σ discount_amount(S)` | — |
| 菜品销量 / 金额 | `Σ quantity` / `Σ amount`，明细 `deleted=0 AND status<>3` 且 `order_id ∈ S` | 金额为**折前小计**，合计 ≠ 净营业额 |
| 时段分布 | 24 桶，按 `HOUR(settled_at)` | 服务端补 0–23 |

**手工核对步骤**（证据页有实测输出）：① `status,COUNT(*),SUM(pay_amount)` 对订单量与毛额；
② `payment_record(status=1)` 按同一订单集 join，合计应等于毛额；③ `refund_record(audit_status=1)` 同 join 应等于退款额；
④ 净额 = 毛 − 退。契约测试把 ①②③④ 全部断言为「三方一致」。

**为什么 `status=5` 要纳入**：整单退款订单仍有 `settled_at`；若排除，它的毛额与退款会同时消失，KPI 的「退款额」漏统计。
纳入后该订单毛额与退款同时计入，净额自然为 0。**为什么待审核不扣**：未通过的退款不构成资金流出，
单列 `pendingRefundAmount` 让人能解释「净额为什么高于预期」。

#### 7.23.3 门店口径（与 `DishStoreGuard` 的**有意差异**）

| 账号 | 不传 `storeId` | 传 `storeId` |
| --- | --- | --- |
| 总部 | **全部门店汇总**（`mode=ALL`，`stores[]` 列全部未删除门店，零营业补 0） | **单店下钻**（`mode=STORE`）；门店不存在 404 |
| 店长 | 令牌门店（`mode=STORE`） | 本店 → 200；他店 → 拦截器 **403**（本权限点**不**加入 `skipsStoreParamCheck`） |
| 收银员 | 403（无 `report:view`） | 同左 |

与订单/菜品读接口（`DishStoreGuard.resolveReadStore`「总部缺 `storeId` 即 4001」）不同：
doc1 4.3 明确「总部看板提供跨店汇总与单店下钻」，报表的缺省语义就是汇总。
拦截器只对非总部做 storeId 比对，总部天然可跨店，因此报表不需要额外豁免或拦截逻辑。

#### 7.23.4 退款归期与交班的差异（**不可直接相减**）

- 报表：退款按**订单归属期**归集（`refund_record join 统计订单集 on order_id`），用于「同一批订单的收入与退款」对齐；
- 交班（I-14）：`shift_record.refund_amount` 按 **`audit_at`** 归集，用于「本班次现金流出」核对。
- 跨期退款（今日结算、次日审核通过）会让两者不同。**这是有意差异**，报表与交班**不可直接相减**；
  契约测试也不把两者放一起断言。

#### 7.23.5 时间窗与时区

默认「今日」：服务端 `LocalDate.now()`（JVM 默认时区），窗口 `[今日 00:00:00, 明日 00:00:00)` **右开**
（与 I-07 一致，避免丢 `23:59:59.5`）。**不混用** MySQL 的 `CURDATE()`；dev 实测记录过一次
「服务端今日 = DB CURDATE()」，两者一致才继续。
`dateFrom` 只传一个时，`dateTo` 缺省为今天；跨度上限 **92 天**（常量），93 天即 4001。

#### 7.23.6 图表实现（零依赖）

- 时段：**内联 SVG**，柱 = 营业额（左轴）、折线 = 订单量（右轴），`viewBox` 自适应；
  x 轴**每 2 小时一个刻度 + 末尾 23**（12 个标签，1366 宽度下间距 ≥ 68px），柱宽 `min(24, slot×0.6)`；
  图例是绘图区**之外**的独立元素，不与绘图区相交；每根柱带 `<title>` 原生提示。
- 菜品排行：CSS 横条（`div` 宽度百分比），标签定宽 + 省略号，数值右对齐；标题标 **TOP 10**（截断非全量），
  卡片副标题固定写明「金额为折前小计，优惠是整单级、无法分摊到行，因此合计不等于净营业额」。
- 饼图不做（手绘收益低、可读性差），用横向柱替代，登记。
- 无数据：展示空状态文案，KPI 仍渲染 0，不渲染 SVG/排行，不报错。
- 断言（dev 实测）：`documentElement.scrollWidth ≤ innerWidth`、SVG 内**全部 `text` 两两矩形不相交**、
  图例与绘图区不相交（1366×768）。

#### 7.23.7 遗留与未做

- **索引**：`settled_at` / `paid_at` / `audit_at` 均无索引，报表按时间过滤走现有 `(store_id, created_at)` 组合；
  dev 体量（今日 6 单、全库 80 余单）可接受。要加 `(store_id, settled_at)` 等索引需改 `sql/schema.sql`，**待批准**。
- 时段只提供 `settled_at`（结账）口径；`created_at` 下单时段**本轮不做**，登记待排。
- 菜品金额不做优惠分摊；排行固定 TOP 10；报表不做导出（图片/CSV）、会员分析、财务对账（预测由 I-23 新增，见 7.26）。
- 空状态与无重叠只在 1366×768 断言；< 1180px 仅保证纵向堆叠。

#### 7.23.8 证据

`docs/evidence/i15-report.md`、`i15-run.txt`（36 项）、`i15-http-check.txt`（27）、`i15-browser.txt`（9）、
`i15-test-run.txt`（225 条，新增 `ReportTest` 14）、`i15-typecheck.txt`、`shots-i15/`（5 张，均 1366×768）、
可复用脚本 `docs/evidence/scripts/i15-report-check.mjs`（口令走环境变量）。
图表素材：`docs/diagrams/16-report-metrics.mmd`（指标口径与数据来源 + 两条恒等式）。

### 7.24 I-21 能力补齐（支付回调模拟 / 订单评价 / 后厨制作单 / 总部统一菜库 / 并发压测）

**新增接口与页面**

| 能力 | 接口 / 页面 | 关键口径 |
| --- | --- | --- |
| 模拟支付回调 | `POST /api/pay/callback/mock`（公开，签名鉴权） | 入参 `payNo` + `timestamp`（毫秒）+ `sign`；签名 = Base64Url(HMAC-SHA256(`payNo\|timestamp`, 密钥))，密钥 `PAY_CALLBACK_SECRET`（未设回退 `QR_SIGN_SECRET`）；时间戳窗口 300 秒；仅订单已出餐(2)且支付单待支付(0)可推进为支付单已支付(1)、订单已结账(3)、桌台待清台(4)；重复回调 200 当前状态且不重复写日志；签名错 403；时间戳过期 4001；支付单已关闭/订单状态不允许 4004；未知支付单 404。不接真实资金通道 |
| 订单评价（顾客端） | `POST /api/customer/order/{orderNo}/review`、`GET /api/customer/order/{orderNo}/review`；H5 页面 `pages/review/review`、订单进度页「用餐评价」面板 | 仅已结账(3)订单可评（否则 4004）；评分 1–5 星、内容可选 ≤500 字；一单一条（`uk_review_order`），重复 4001「该订单已评价」；订单号 + 令牌门店 + 令牌桌台三重校验，不一致统一 4001「订单不存在」 |
| 订单评价（后台） | `GET /api/admin/reviews`（`review:view`，最小角色 MANAGER）；后台页面 `/admin/reviews`「评价管理」 | 门店口径同订单列表：总部传 `storeId`、店长本店；支持评价时间区间、评分筛选、分页上限 100。评价管理与桌台管理交给各门店店长负责，总部管理员后台菜单/路由对两项隐藏（`hiddenForRoles: [HQ_ADMIN]`）；收银员无 `review:view` 调评价列表 403 |
| 后厨制作单 | `GET /api/kds/order/{id}/ticket`、`POST /api/kds/order/{id}/ticket/log`（`kds:view`）；后厨卡片「打印制作单」→ 页面 `/kds/ticket/:orderId` | 仅待接单(0)/制作中(1)可打印；只含有效明细（已退不显示）且不含金额；打印记录写 `operation_log`（「打印制作单 / 重打制作单」），可观测三态 PRINTED/BLOCKED/ERROR；不改变订单状态；门店只从令牌取，带 storeId 4001、总部/收银员 403；80mm 浏览器打印，无硬件/取消检测 |
| 总部统一菜库 | 模板维护复用 `/api/admin/dishes`、`/api/admin/dish-categories`（`storeId=0`，仅总部）；下发 `POST /api/admin/dish-templates/publish`（`dish:template`，仅 HQ_ADMIN）；菜品管理页门店选择器新增「总部菜库（模板）」与「下发到门店」按钮 | 模板存于 `store_id=0` 的启用分类/菜品/规格；下发按 `template_id` 幂等，首次可按同名认领门店既有菜；覆盖名称/分类/基础价/单位/简介/图片/排序/规格名与加价；**保留门店上下架状态与库存**；新建规格用 `defaultStock`（缺省 100）；门店自建项不受影响；再次下发只更新不重复建菜 |
| 数据库变更 | `sql/schema.sql`、`sql/reset_dev.sql` | 新增 `order_review` 表（第 15 张）；`dish_category`/`dish`/`dish_sku` 各加 `template_id` 列与 `(store_id, template_id, deleted)` 索引；开发库与测试库已迁移 |

**验证证据（2026-12-18）**

- 后端全量：`docs/evidence/i21-backend-test.txt` — **247 通过 / 0 失败 / 0 跳过**，真实编译 205 主源码 + 25 测试源码（新增 `PaymentCallbackTest` 9、`OrderReviewTest` 5、`KdsTicketTest` 4、`DishTemplateTest` 4，合计 22 条）。
- 短时高并发压测：`docs/evidence/i21-load-test.txt` — 库存充足（初始 5000）、每请求独立桌台+独立幂等键、localhost 单机；50 / 100 / 200 / 400 并发共 **750 请求全部成功（成功率 100%）**；订单号无重复、DB 订单数 = 成功数、DB 库存 = 初始 − 成功数、Redis 预扣键 = DB 库存；延迟 P95 分别为 323 / 686 / 1353 / 2810 ms。**非长时间压测**（8h 长跑见 i16 证据）。
- 端到端 API 实测：`docs/evidence/i21-feature-check.txt` — **55 项全过**：支付回调 10 个样本处理时延 min 9.3 / P50 10.3 / P95 26.0 / max 26.0 ms（均 < 2000ms），幂等/签名/时间戳/状态分支全过；评价、制作单、总部菜库下发/覆盖/权限全过。
- 前端：`frontend-admin` type-check `EXIT=0`、vitest 10/10、build `EXIT=0`；`frontend-customer` type-check `EXIT=0`、`build:h5` 与 `build:mp-weixin` 均 `EXIT=0`。
- 汇总登记：`docs/evidence/i21-enhancements.md`。

### 7.25 I-22 导师意见整改（两店隔离演示 + 收银菜单收口 + 主线含评价）

**依据**：导师对交付视频 5 点意见中的第 1、2、3 点——① 两个不同门店账号现场验证「店长 A 看不到店 B 数据」；② 收银端侧栏仍有「分类管理、菜品管理」，收银菜单要收口/只读化，并体现总部「仅管店长」约束；③ 下单→后厨→结账→评价主线连贯演示。**后端零改动**：不修改任何 backend 代码、`sql/schema.sql`、权限点清单（`PermissionCode` / `perms.ts` / `permissions.md`），不新增权限码与依赖，不改动既有演示数据。

**改动清单**

| 文件 | 内容 |
| --- | --- |
| `frontend-admin/src/router/menus.ts` | `/admin/dish-categories`、`/admin/dishes` 两个菜单项的 `permissions` 由 `[PERMISSIONS.ADMIN_ALL, PERMISSIONS.DISH_VIEW]` 改为 `[PERMISSIONS.ADMIN_ALL, PERMISSIONS.DISH_MANAGE]`（最小角色 MANAGER），收银员侧栏不再出现分类管理/菜品管理；路由守卫未改（最长匹配菜单 + `menusFor`），收银直达这两个地址自动落 `/403` |
| `frontend-admin/tests/menus.spec.ts`（新增） | 3 条菜单可见性契约：`CASHIER` 侧栏恰为「订单管理 + 收银台」（不含分类/菜品/门店/桌台/员工/报表/评价/后厨/管理后台）；`MANAGER` 10 项含分类/菜品管理、不含门店管理；`HQ_ADMIN` 7 项不含桌台/评价/收银台/后厨看板。构造 `AuthUser` 只用最小字段 + 类型断言，不 mock 接口 |
| `frontend-admin/src/views/LoginView.vue` | `DEMO_ACCOUNTS` 增加 `{ role: '二号店店长', username: 'manager02', password: 'Store@123' }`（`demo-chip-manager02`，仍只填入不自动提交）；演示账号区由三列改为 2×2 等宽（≤520px 单列） |
| `docs/演示脚本.md` | 重写为「V2（导师意见整改版）」：新增 0 角色分层与两店隔离验证、1 收银端菜单只读化、主线含评价（配置→扫码下单→后厨出餐→收银结算/小票→顾客端进度+评价→店长评价管理→报表）；保留 I-16 两次跑通记录为附录 A（标注 2026-12-05 历史，不作当前行为引用） |
| `docs/evidence/scripts/i22-advisor-check.mjs`（新增） | 零依赖 headless Edge + CDP 证据脚本，覆盖 A/B/C 三组与自清理 |
| 证据与截图 | `docs/evidence/i22-advisor.txt`、`docs/evidence/shots-i22/`（9 张）；刷新 `login-demo-fill.txt`、`login-ui-redesign.txt`、`i21-frontend-check.txt` 及 `shots-login/login-1440.png`、`login-375.png` |

**账号数据前提**：`manager02` / `cashier02` 仅存在于开发库演示数据（`sql/demo_data.sql`，已接入 `sql/reset_dev.sql`）；`sql/init_data.sql` 与测试库 `catering_order_test_iso` **没有**这两个账号，演示二号店账号前须确认开发库执行过 `demo_data.sql` 或 `reset_dev.sql`。

**实测结果（2026-12-26，真实输出见 `docs/evidence/i22-advisor.txt`）**

- `i22-advisor-check.mjs`：**57/57 通过**（截图 9 张）。
  - **A 组 两店隔离**：运行时从 `/api/admin/stores` 查得 S001 id=1、S002 id=2；`manager01` 跨店访问 S002 的订单列表/桌台/菜品/评价/员工账号/对方订单详情 6 项全部 403「无权访问其他门店的数据」，`manager02` 反向访问 S001 6 项同样 403；`admin` 两店各 6 类资源均 200。UI：`manager01` 订单管理 17 行全部 `S001` 前缀、桌台仅 `A01–A06`；`manager02` 订单 7 行全部 `S002` 前缀、桌台仅 `B01–B04`。截图 `manager01-orders.png`、`manager01-tables.png`、`manager02-orders.png`、`manager02-tables.png`。
  - **B 组 收银菜单收口**：`cashier01` 侧栏两侧栏项仅 `[订单管理, 收银台]`（无分类/菜品管理），直达 `/admin/dishes`、`/admin/dish-categories` 均落 `/403`；接口侧 `cashier01` `GET /api/admin/dishes`、`GET /api/admin/dish-categories`、`GET /api/pos/order/menu` 均 200（菜单收口≠接口权限）；`manager01` 侧栏保留分类/菜品/评价/员工/报表，不含门店管理。截图 `cashier01-sidebar.png`、`cashier01-403.png`、`manager01-sidebar.png`。
  - **C 组 主线含评价（API 驱动 + 自清理）**：动态挑空闲桌 `A03`（避开 A01/A02）→ 桌码换访客令牌 → 选 `扬州炒饭/小份`（skuId=8，库存 37）→ 下单 `S001202612260002`（¥15）→ KDS 接单/出餐 → 顾客端 progress status=2 → 现金结算（自动发起结账）订单 3 / 支付 1 / 桌台 4 → 顾客端 status=3 → 提交 5 星评价（含文字）→ `GET review` 返回 `reviewed=true, rating=5` → `manager01` `/api/admin/reviews?storeId=1&pageSize=100` 命中 → 今日报表订单量 0→1。截图 `review-submitted.png`（顾客端本单已评价）、`reviews-admin.png`（店长评价管理列表显示本单）。
  - **清理与残留**：清理前后全表行数快照一致（`2/6/10/11/32/35/24/83/19/12/2/4/4/2`），`order/item/payment/review/log = 0/0/0/0/0`；桌台 A03 恢复 `status=0`，规格 skuId=8 恢复 `stock=37`；Redis `catering:stock:1:8` 已删除（下次下单按 DB 重播种）；`catering:lock:table:*` 扫描无残留；全店当日共享序号键 `catering:order:no:S001:20261226` **保留未删除**（value=2，按约定不清）。
- 登录页 4 卡证据：`login-demo-fill.txt` **10/10**（4 张卡标签与填入、manager02 提示、账号跳转 `/admin`、0 错误）；`login-ui-redesign.txt` **15/15**（1440 桌面 4 卡 2×2 两行、375 宽度 ≤520px 单列不溢出、截图重截 `shots-login/login-1440.png`、`login-375.png`）。（旧登录页证据脚本未入库，本轮用同款 headless Edge + CDP 临时脚本重跑，断言明细见两份 txt。）
- 前端校验：`i21-frontend-check.txt` — admin `type-check` EXIT=0、`vitest` 4 文件 18 用例全过（含 `menus.spec.ts` 3 条）、`build` EXIT=0；customer `type-check`/`build:h5`/`build:mp-weixin` 全 EXIT=0。

### 7.26 I-23 销量预测（近 14 天 → 未来 7 天，最小二乘线性回归）

**依据**：导师第 5 点意见「数据分析与预测，比如销量预测」。在 I-15 统计报表基础上新增 `GET /api/admin/report/forecast`；不改 `summary` 路径/参数/响应，不做菜品级预测、会员分析、AI/第三方预测服务，不改 `sql/schema.sql`，不新增依赖与权限点。

#### 7.26.1 接口

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/admin/report/forecast` | `report:view`（最小 MANAGER） | 返回 `scope` / `historyDays=14` / `horizonDays=days` / `history[14]` / `forecast[days]` / `model` / `accuracy` / `insufficient` |

- 参数：`storeId` 口径与 `/summary` **完全一致**（总部不传=ALL 跨店汇总、传=单店下钻且门店不存在 404；店长不传=本店、传他店 403「无权访问其他门店的数据」；收银员 403；无令牌 401）；`days` 预测天数，默认 7、允许 1–14，越界或非数字 4001（非数字走参数绑定 `MethodArgumentTypeMismatchException`）。
- 响应（`ReportForecastVO`，record）：`scope`（同 summary 的 `ALL/STORE` 结构）、`historyDays`、`horizonDays`、`history[{date, orderCount, netRevenue}]`、`forecast[{date, orderCount, netRevenue}]`、`model{name, description, params{historyDays, xOriginOffset, backtestFitDays, backtestHoldoutDays, minValidDays, orderCountAllFit, orderCountBacktestFit, netRevenueAllFit, netRevenueBacktestFit}}`、`accuracy{mapeNetRevenue, maeNetRevenue, mapeOrderCount, maeOrderCount, sampleDays}` 或 `null`、`insufficient`。
- SQL 用 `GROUP BY DATE(settled_at)` 聚合（`ReportMapper.dailyOrders` / `dailyRefunds`），不落新表、不缓存。

#### 7.26.2 口径

- **历史窗口**：固定近 14 个自然日（含今日），`[今日-13 00:00, 今日+1 00:00)` 右开，与 7.23.5 时区口径一致（`LocalDate.now()`）。
- **日聚合**：统计订单集 S（`status IN (3,5)`、`settled_at` 落窗）按 `DATE(settled_at)` 分组；`orderCount = count(S)`、`netRevenue = Σ pay_amount(S) − 同单归属期已通过退款`（`audit_status=1`，口径同 7.23.2）；缺数据日补 0。
- **有效历史天数** = 窗口内 `orderCount > 0` 的天数；`< 3` 或全 0 → `insufficient=true`、`forecast` 全 0（仍返回明天起连续 `days` 天）、`accuracy=null`、`model.params` 各 Fit 为 `null`，**仍返回 200**；响应不出现 `NaN` / `Infinity`，预测值一律非负。

#### 7.26.3 算法与回测（零依赖、可解释、可回测）

- **算法**：最小二乘线性回归（`b = (nΣxy − ΣxΣy) / (nΣx² − (Σx)²)`、`a = (Σy − bΣx) / n`；BigDecimal DECIMAL128 计算，零依赖）。
- **x 轴**：窗口首日（今日-13）= 0，今日 = 13，明天 = 14。**回测与最终拟合分离**：回测用前 11 天（x=0..10）拟合、预测 x=11..13 对比真实值；最终预测用全部 14 天拟合外推 x=14 .. 14+days-1。`model.params.*AllFit` 为全 14 天拟合、`*BacktestFit` 为前 11 天拟合（展示保留 6 位小数，预测计算用全精度）。
- **截断**：订单量 `max(0, 四舍五入)`；净营业额 `max(0, HALF_UP 2 位)`，且不出现 `-0.00`。
- **回测误差**（留出最近 3 天，`accuracy.sampleDays` 固定 3）：
  - MAE 在全部 3 个验证日上计算（缺数据日 actual 按 0），单位：元 / 单（2 位小数）；
  - MAPE 只对 `actual > 0` 的验证日计算，**百分数数值**（如 `12.34` 表示 12.34%，2 位小数）；若某指标 3 个验证日均无正样本，则该指标的 `mape` **单独为 `null`**（`accuracy` 仍非 null）；`insufficient=false` 时 `accuracy` 恒非空。
- 卡片展示：算法名与一句话说明、有效历史样本天数 / 14 天（回测留出 3 天）、回测 MAPE/MAE（`mape=null` 显示「—（回测期无成交）」、`accuracy=null` 显示「样本不足」）、「预测仅供参考，非真实经营数据」；指标可切换「净营业额 / 订单量」；`insufficient=true` 显示空态「历史样本不足，暂不预测」且不渲染 SVG。

#### 7.26.4 前端卡片（`ReportHome.vue`）

- 「销量预测」卡片位于 KPI 与营业时段分布之间，**独立于页面日期筛选**（副标题写明「近 14 天 + 未来 7 天，独立于页面日期筛选」），随门店切换自动刷新（总部可选全部门店或单店）。
- 图表沿用 I-15 零依赖内联 SVG：历史实线（14 点）+ 预测虚线（从今日连接点起 8 点）+ 预测起点空心圆标记 + 今日/明天分隔虚线；图例在绘图区外；数据点带 `<title>` 原生提示；x 轴约每 3 天一个刻度 + 末点（21 点 → 8 个标签，最小间距 2 slot）。
- 1366×768 断言（dev 实测）：`documentElement.scrollWidth ≤ innerWidth`、SVG 内全部 `text` 两两矩形不相交、图例与绘图区不相交。

#### 7.26.5 未做与边界

- 不做菜品级预测、不做会员分析、不接任何 AI / 第三方预测服务；不做滚动评估与模型自动选型；不落预测结果表、不缓存。
- `sql/schema.sql` 未改；`summary` 既有路径/参数/响应未改；`settled_at` 仍无索引（同 7.23.7）。
- **演示数据日期提示**：`sql/demo_data.sql` 的订单日期相对 `reset_dev.sql` 执行日生成（今天及近 6 天）——若距上次 reset 超过 14 天，预测历史窗口会全 0 走 `insufficient=true` 空态；答辩演示前需重跑 `sql/reset_dev.sql` 或确认库内有近 14 天结账订单。

#### 7.26.6 证据

- 契约测试：`ReportForecastTest` 9 条（线性序列两套拟合、回测 MAE/MAPE 口径、MAPE 按指标单独 null、有效历史 <3 与全 0 空态、缺数据日补 0 与日期连续、负值截断、days 边界、storeId 口径与权限）；`ReportTest` 既有零回归（全量 `clean test` **260 通过 / 0 失败 / 0 跳过**，真编译 206 主 + 26 测试；`docs/evidence/i21-backend-test.txt`）。
- dev 实测：`docs/evidence/i23-forecast.txt`（**41/41 通过**：HTTP 23 + 浏览器 17 + 清理核对 1；可复用脚本 `docs/evidence/scripts/i23-forecast-check.mjs`，零依赖 headless Edge + CDP），截图 `docs/evidence/shots-i23/` 4 张（1366×768）：`i23-01-forecast-net.png`、`i23-02-forecast-orders.png`、`i23-03-forecast-insufficient.png`、`i23-04-forecast-all-mode.png`。
- 实测时 dev 近 14 天有效历史 5 天（演示数据 12-15..12-19）、最近 3 天无成交 → 回测 `MAPE=null`、`MAE=0.00`，预测值为 0.00；空态用临时门店（SQL 插入、结束删除，无残留）。
- 前端校验：`docs/evidence/i21-frontend-check.txt` — admin type-check EXIT=0、vitest 4 文件 18 用例通过、build EXIT=0；customer type-check / build:h5 / build:mp-weixin 全 EXIT=0。
- 图表素材：`docs/diagrams/17-forecast-method.mmd`（数据来源 → 日聚合 → 算法 → 回测 → 输出与边界），渲染产物 `docs/diagrams/rendered/17-forecast-method.svg`。

### 7.27 I-24 会员储值（最小闭环）

> 依据：导师第 4 点意见「可增加…会员储值…等服务性功能」。范围已定：**1A 最小闭环（开卡 / 模拟充值 / 余额支付 / 退款回补 / 交班体现）· 2A 后台模拟充值、交班增行但不改 `shift_record` · 3A 仅整单余额支付**。顾客端不做、无组合支付、无充值赠送/积分/等级、无真实支付通道、会员按门店隔离、不提供删除接口（只停用）。

#### 7.27.1 表与字段（新增 2 张表，共 17 张）

- `member`：`id`、`store_id`、`phone`、`name`、`balance`、`total_recharge`、`total_pay`、`status`(1 正常 0 停用)、`created_at`、`updated_at`、`deleted`；`UNIQUE KEY uk_member_store_phone(store_id, phone)`（不提供删除接口，uk 不带 deleted）、`KEY idx_member_store_status(store_id, status)`。
- `member_transaction`：`id`、`store_id`、`member_id`、`type`(1 充值 2 消费 3 退款回补)、`amount`(正数)、`balance_after`、`order_id`、`order_no`、`refund_no`、`operator_id`、`operator_name`、`remark`、`created_at`、`updated_at`、`deleted`；`KEY (member_id, created_at)`、`(store_id, created_at)`、`(order_id)`。
- `payment_record.method` 注释追加「5 会员储值」（列定义不变）；`shift_record` 表与 `ShiftReportVO` 结构不改；`sql/schema.sql`、`sql/reset_dev.sql`（DROP 列表）、`sql/init_data.sql`（MANAGER 授权展示串追加 `member:view,member:manage`，仅展示）已同步；开发库与测试库已建表，前后快照见 `docs/evidence/i24-ddl.txt`。

#### 7.27.2 权限（新增 2 个权限码）

| 权限码 | 中文名 | 所属端 | 最小角色 | 说明 |
| --- | --- | --- | --- | --- |
| `member:view` | 会员查看 | admin | MANAGER | 会员列表与余额流水；菜单 `/admin/members`「会员管理」`[admin:*, member:view]` |
| `member:manage` | 会员维护 | admin | MANAGER | 开卡 / 模拟充值 / 停用启用 |

- POS 选会员查询 `GET /api/pos/member/lookup` 复用 `order:settle`（最小角色 CASHIER），不新增第三个码；收银员看不到「会员管理」菜单（与 I-22 收银菜单收口一致），调 `/api/admin/members*` 全部 403。

#### 7.27.3 接口

- 后台（`/api/admin/members`）：
  - `GET /api/admin/members?storeId=&keyword=&status=&pageNum=1&pageSize=20`（`member:view`）：门店口径同员工账号列表——总部必传 `storeId`（缺 4001），店长本店（传他店 403）；`keyword` 匹配手机号或姓名；`pageSize ≤ 100`。
  - `POST /api/admin/members?storeId=`（`member:manage`）：手机号 `^1[3-9]\d{9}$`、姓名 1–32；同店手机号已存在（含停用）→ 4001「该手机号已开卡」，并发同店同号由 `uk_member_store_phone` 兜底、`DuplicateKeyException` 同样转 4001（不是 5000）；开卡余额 0，不自动充值；写操作日志。
  - `PATCH /api/admin/members/{id}/status`（`member:manage`）：`status` 0/1；按 id 归属校验（越店 403，不存在 404）；开卡、停用启用、充值三类操作都写 `operation_log`。
  - `POST /api/admin/members/{id}/recharge`（`member:manage`）：金额 0.01–50000.00 且最多两位小数；仅启用会员可充，停用 4001「会员已停用，不能充值」；**模拟充值**只加 `balance`/`total_recharge`、写 `member_transaction(RECHARGE, balance_after)` 与操作日志，**不写 `payment_record`、不进交班、不进报表**。
  - `GET /api/admin/members/{id}/transactions?type=&pageNum=&pageSize=`（`member:view`）：时间倒序，含 `type`/`typeLabel`/`amount`/`balanceAfter`/`orderNo`/`refundNo`/`operatorName`/`createdAt`。
- 收银台（`/api/pos`）：
  - `GET /api/pos/member/lookup?keyword=`（`order:settle`）：仅令牌门店启用会员，手机号或姓名匹配，最多 10 条，返回 `id/name/phone/balance`；空关键字返回空列表；不接受 `storeId` 参数或头（带即 4001）；总部账号 403。
  - `POST /api/pos/order/{id}/settle` 扩展 `memberId`（可空）；`method=5` 必填（缺 4001「请选择会员」），`method≠5` 忽略。

#### 7.27.4 余额支付 / 退款回补 / 交班口径

- **余额支付（method=5）**：`common/PaymentMethod` 新增 `MEMBER_BALANCE(5, "会员储值")`，`isImmediate()` 纳入（即时到账、不走模拟支付单与回调 mock）。同一 `@Transactional` 内：校验会员存在/本店/启用（否则 4001「会员不存在或已停用」）→ 条件扣减 `UPDATE member SET balance=balance-?, total_pay=total_pay+? WHERE id=? AND store_id=? AND status=1 AND deleted=0 AND balance>=?` → 0 行区分「会员不存在或已停用」/「会员余额不足」（均 4001）→ 写 `payment_record(method=5, status=PAID, paid_at=now)`、`member_transaction(PAY, amount=应收实付, balance_after, order_id/order_no)` 与操作日志；订单 3、桌台 4、推送沿用即时支付分支；任何失败整笔事务回滚，不留脏数据；并发由条件更新兜底，余额不得为负。
- **退款回补**：`PosRefundService.executeRefund`（直接执行与审核通过共用）在库存回补之后，若该单已支付记录 `method=5`：按 `member_transaction(type=PAY, order_id)` 定位会员 → 余额同额回补、`total_pay` 同额回退（`GREATEST(total_pay-amount, 0)`，保持净消费口径）→ 写 `member_transaction(REFUND, amount=本次退款额, order_no, refund_no, balance_after)` 与操作日志；查不到 PAY 流水按数据异常 5000 回滚；非储值单退款不变，`refund_record` / `payment_record` 口径不变。
- **交班**：`PosShiftService.summarize` 中 `method=5` 既不计 `cash` 也不计 `online`（储值消费是预收款消耗，不产生当班现金流），但仍计入 `order_count`（已支付记录的 distinct 订单数）；`report().methods[]` 随枚举自动多出「会员储值」行；`shift_record` 不加列、`matched` 比较字段不变。
- **报表**：`ReportService` 零改动；营业额按订单 `pay_amount`，与支付方式无关（储值支付订单照常计入）。
- **错误码**：沿用 4001 / 403 / 404 / 5000，不新增业务错误码。

#### 7.27.5 前端

- 管理端新增「会员管理」页 `/admin/members`（`views/admin/MemberList.vue`、`api/member.ts`，菜单 `[admin:*, member:view]`，收银员不可见）：门店选择（总部必选、店长隐藏）、关键字/状态筛选、分页 20；开卡弹窗（手机号/姓名校验）；模拟充值弹窗（0.01–50000.00）；详情抽屉含会员汇总 + 余额流水分页（类型/金额/变动后余额/订单号/退款单号/操作人/时间）与类型筛选；停用/启用确认。
- 收银端：`constants/payment.ts` 新增 `MEMBER_BALANCE: 5`（「会员储值」）；`PosSettle.vue` 新增会员区（搜索 `/api/pos/member/lookup` → 选择本店会员 → 显示姓名/手机/余额/清除），按「当前应收（含已填折扣/抹零后的预计应收，与后端 `computeDiscount` 同口径）」判断「会员储值」可选性：未选会员或余额不足时该选项禁用并显示提示；提交带 `memberId`；结算成功 notice 显示后端返回的「会员储值」，失败时原样展示后端 4001 文案（「会员余额不足」「请选择会员」「会员不存在或已停用」）；既有 4 种方式与模拟支付流程不变。
- 顾客端不动（自助注册 / 余额查询不做）。

#### 7.27.6 测试与证据

- 契约测试：新增 `MemberTest` 6 条（开卡校验/重复含停用/两店同号/并发同号唯一键 4001 非 5000、充值边界与停用不可充、流水倒序筛选分页、状态切换与列表门店口径、lookup 仅本店启用/最多 10 条/空关键字/参数 4001/总部 403、权限 401/403）与 `MemberSettleTest` 12 条（余额支付 happy path 与优惠后按应收实付扣款、余额不足整笔回滚无脏数据、会员不存在/停用/他店/缺 memberId 4001 与非 5 忽略 memberId、并发两单不超扣、单品直接退款与整单审核通过退款回补余额与 `total_pay`、非储值单不回补、缺 PAY 流水 5000 回滚、交班储值不计现金/线上但计入订单数且 methods 含会员储值行 matched=true、报表含储值支付订单、权限 401/403/4001）；全量 `clean test` **278 通过 / 0 失败 / 0 跳过**（真编译 221 主 + 28 测试；基线 260 + 新增 18），**0 条既有断言需改**（`docs/evidence/i21-backend-test.txt`）。
- dev 实测：`docs/evidence/scripts/i24-member-check.mjs`（零依赖 Node + 无头 Edge CDP）→ `docs/evidence/i24-member.txt` **93/93 通过**：A 组后台会员管理（开卡/充值/列表/流水/lookup/权限）；B 组主线（临时收银员 + 动态空闲桌 → 扫码下单 → KDS 接单/出餐 → 低余额 4001 无脏数据 → 对照桌现金结算 → 开放班次 → POS 页面选会员并点「会员储值」结算 → 页面交班 + 已交班报表「会员储值」行 → 店长整单退款回补）；C 组后台页面截图与 1366×768 无横向滚动断言；D 组自清理（16 张表快照一致、残留 0/0/0/0/0/0/0/0、临时收银员 0、库存恢复 37、Redis stock 键删除、桌台锁无残留、当日共享序号键保留）。
- 截图：`docs/evidence/shots-i24/` 6 张（1366×768）：`members-admin.png`、`member-recharge.png`、`member-ledger.png`、`pos-member-pay.png`、`pos-member-settled.png`、`shift-member-row.png`。
- DDL 证据：`docs/evidence/i24-ddl.txt`（两库 15→17 张、列/索引核对、method 注释、MANAGER 授权串）。
- 前端校验：`docs/evidence/i21-frontend-check.txt` —— admin `type-check` EXIT=0、vitest 4 文件 18 用例通过（`menus.spec.ts` 期望随新增「会员管理」菜单同步）、`build` EXIT=0；customer `type-check` / `build:h5` / `build:mp-weixin` 全 EXIT=0。
- 流程图素材：`docs/diagrams/18-member-balance-flow.mmd`（开卡 → 模拟充值 → 余额支付 → 退款回补 → 交班/报表），渲染产物 `docs/diagrams/rendered/18-member-balance-flow.svg`。

#### 7.27.7 未做与边界

- 不做顾客端自助注册/余额查询；不做组合支付（仅整单余额支付）；不做充值赠送、积分、等级、优惠券、库存预警；不接真实支付通道；不做跨店通用会员（会员按门店隔离）；不提供会员删除接口（只停用）；不做余额提现。
- `demo_data.sql` 不预置会员：演示现场开卡（或由脚本自建自清）；`shift_record` 不加列；`ReportService` 不改。
### 7.28 I-25 储值小票信息补全、历史小票补打与交班对账打印版式修正

> 依据：导师意见④「可增加扫码点餐、会员储值、小票打印与对账等服务性功能」。核查确认扫码点餐（I-05/I-06）、小票打印主体（I-13：58mm 小票、三态上报、打印/重打日志、待清台补打最近一张）、交班对账主体（I-14：交班汇总、落库 vs 实时核对 `matched`、交班打印上报）与会员储值（I-24）均已上线；本轮只修真实缺口与版式缺陷，不重复建设，**零 DDL、零新权限码**。

#### 7.28.1 储值消费小票补会员信息（后端）

- `PosReceiptVO` 末尾新增两个可空字段：`String memberPhoneMasked`、`BigDecimal memberBalanceAfter`（`record` 现有构造点仅 `PosReceiptService.receipt` 一处，无测试直接 `new`）。
- `PosReceiptService.receipt`：仅当已支付记录 `paid != null` 且 `paid.method == PaymentMethod.MEMBER_BALANCE(5)` 时查询消费流水——`member_transaction` 中 `store_id=本店`、`order_id=本订单`、`type=2`（消费）、`deleted=0`，按 `id DESC LIMIT 1`：
  - 查到流水：`memberBalanceAfter = balance_after`（money 2 位小数；是该笔消费后的历史快照，不随后续消费变化）；再按流水 `member_id` 查同店未删除 `member`，`phone` 非空时按掩码规则：11 位 → 前 3 位 + `****` + 后 4 位（如 `199****4391`）；非 11 位非空 → 统一 `****`。
  - 查不到 `type=2` 消费流水，或查不到对应会员 / 手机号为空：对应字段置 `null`，`log.warn` 记录 `orderNo/storeId`，小票仍正常返回 200（只读预览不做强一致阻断），**绝不抛 5000**。
  - `method != 5`（微信/支付宝/现金/银行卡）：两字段固定 `null`，不查询会员表。
- 既有契约全部保持不变：仅 `status=3` 可打（4004）、`order:settle`、总部 403、他店 403、404、`storeId` 参数/头 4001、`mockPayment` 仍只对微信/支付宝为 true、预览不计 `printCount`。

#### 7.28.2 小票前端展示与历史补打入口

- `PosReceipt.vue`：在「支付方式」行下方、「收银员」行上方，仅 `receipt.paymentMethod === PAY_METHOD.MEMBER_BALANCE` 且对应字段非空时追加两行（**两行各自独立判空**，不互相绑定）：
  - 会员卡号：`data-testid="pos-receipt-member-phone"`（`memberPhoneMasked` 为 null 时不渲染该行）；
  - 消费后余额：`¥xx.xx`（`data-testid="pos-receipt-member-balance"`，`memberBalanceAfter` 为 null 时不渲染该行）。
  - 非储值订单两行都不渲染；不改变既有 58mm 版式、`data-testid` 和打印逻辑。
- 订单管理 `OrderList.vue` 操作列在「详情」旁新增「补打小票」（`data-testid="reprint-receipt-btn"` + 行级 `reprint-receipt-${row.id}`），操作列宽度 100→160，保证 1366×768 无横向滚动。
  - 可见性抽为纯函数 `canReprintReceipt({ isHq, canSettle }, rowStatus)`（`constants/receipt.ts`，不 import pinia）：`rowStatus === 3 && !isHq && canSettle`；`OrderList.vue` 调用时传 `{ isHq: userStore.isHq, canSettle: userStore.can(PERMISSIONS.ORDER_SETTLE) }`。
  - 点击 `router.push('/pos/receipt/' + row.id)`，**不带 `auto=1`**，不自动弹打印对话框，进入小票页后由用户点「打印小票 / 重打小票」；只是只读跳转，不改订单状态、不放状态变更按钮；后端 OrderList/详情/导出接口与权限码零改动。
  - 收银员角色（CASHIER）同样可见「订单管理」（菜单权限 `order:view` 最小角色 CASHIER）且拥有 `order:settle`，对本店已结账订单可见并可用「补打小票」；跨店/总部边界仍由后端兜底（总部访问小票 403、他店 403、带 `storeId` 参数/头 4001）。

#### 7.28.3 打印版式两处真实缺陷：根因与修法

- **小票 `@page` 残留与非法尺寸**：
  - 根因一：`PosReceipt.vue` 除 `onMounted` 动态注入 / `onUnmounted` 移除的 `pageStyle` 外，文件底部非 scoped `<style>` 还写了一段静态 `@page { size: 58mm auto; margin: 0; }`；Vite/SFC 样式加载后常驻文档，离开小票页也不消失。修法：删除静态 `@page`（保留非 scoped `@media print` 的 `body.receipt-printing` 规则），动态注入/卸载移除逻辑不变。
  - 根因二（实测发现）：Chromium 会丢弃非法的 `size: 58mm auto` 声明（CSSOM 中 `@page` 仅剩 `margin: 0px`，`Page.printToPDF` 回退 Letter 612pt）。修法：动态 `pageStyle` 改为合法 `@page { size: 58mm 297mm; margin: 0; }`（宽保持热敏 58mm，PDF MediaBox 宽 163.92pt）。
- **交班对账打印未隐藏应用壳层**：
  - 根因：`ShiftPanel.vue` 自身顶栏/按钮带 `.no-print`，但 `@media print` 只有 `.no-print{display:none}`、`.pos-shift-page{padding:0}`、`.card{...}`，未隐藏 `App.vue` 壳层的 `.shell-aside` / `.shell-header`，打印会带出侧栏与顶栏。
  - 修法：挂载时给 `document.body` 加 `shift-printing` 并动态注入 `@page { size: A4 portrait; margin: 10mm; }`，卸载时移除 class 与该 `<style>`；非 scoped `@media print` 在 `body.shift-printing` 作用域下隐藏 `.shell-aside` / `.shell-header`（`display:none !important`）、重置 `.shell-main` / `.shell-content` 的 margin/padding/width、保留 `.no-print`；核对结果标签打印时黑字加粗 + 黑色边框（黑白打印可读，不只靠颜色）；「打印交班报表」按钮与三态 print-log 上报复用既有逻辑，不改后端 `PosShiftController` / `PosShiftService` / printLog。
  - CDP 硬验收：`Emulation.setEmulatedMedia({media:'print'})` 下壳层 `display=none`、报表容器可见、核对「一致」标签 `font-weight:700` + 黑色边框；`Page.printToPDF({printBackground:true, preferCSSPageSize:true})` 导出交班 PDF 页宽 594.96pt（A4）、小票 PDF 页宽 163.92pt（58mm）。

#### 7.28.4 测试与证据

- 后端 `PosReceiptTest` 12→16 条：储值单返回 `method=5`、11 位掩码、`memberBalanceAfter` 取本单消费流水 `balance_after`（后续消费不改写历史值）；现金/微信两字段 null；`method=5` 无 `type=2` 流水仍 200 两字段 null 不抛 5000；非 11 位掩码 `****` 且会员缺失时仅卡号 null、余额仍取流水。全量 `clean test` **282/282**，真编译 221 主源码 + 28 测试源码，`BUILD SUCCESS`（`docs/evidence/i21-backend-test.txt`）。
- 前端新增 `frontend-admin/tests/receipt.spec.ts` 4 条（`canReprintReceipt` 状态/角色矩阵）；admin `type-check` EXIT=0、vitest **5 文件 22 用例**通过、`build` EXIT=0；customer `type-check` / `build:h5` / `build:mp-weixin` 全 EXIT=0（`docs/evidence/i21-frontend-check.txt`）。
- dev 实测 `node docs/evidence/scripts/i25-receipt-check.mjs` → `docs/evidence/i25-receipt.txt` **60/60 通过**，截图与 PDF 共 8 个在 `docs/evidence/shots-i25/`（`order-management-reprint.png`、`receipt-member-reprint.png`、`receipt-reprint-count.png`、`receipt-cash-no-member.png`、`cashier-orders-reprint.png`、`shift-print-preview.png`、`shift-report.pdf`、`receipt-58mm.pdf`）：A 组储值单 pay=15、余额 100→85、小票 `199****4391` / 85.00，现金单两字段 null；B 组店长/收银员补打入口、不带 auto、打印/重打页脚与服务端 printCount=1/2 一致、非 3 状态无按钮；C 组 @page 无 58mm 残留、A4 594.96pt / 58mm 163.92pt；D 组 16 表行数快照与桌台状态一致、残留 `0/0/0/0/0/0/0/0`。
- 图表：`docs/diagrams/19-receipt-shift-print.mmd` → `rendered/19-receipt-shift-print.svg`（236,063 字节，EXIT=0，无 error 节点）。

#### 7.28.5 本轮未做（红线）

- 零 DDL：不改 `sql/schema.sql`、`sql/reset_dev.sql`、`sql/init_data.sql`、`sql/demo_data.sql`，不新建表/不加列，不碰 `shift_record` 结构。
- 不推翻 I-13 小票状态契约：已退款(5)/已取消(4)/未结账订单仍不允许打小票（4004），不做退款小票、不做部分退款小票。
- 不做热敏打印机硬件直连、USB/串口/ESC-POS、真实税控发票；不接真实支付通道。
- 不做交班对账单 CSV 新导出接口、不做财务级对账、不做日结跨班次汇总新报表；不改菜单结构与权限码（`docs/permissions.md` 权限矩阵不变，无新增 member/order 权限点）。
- 不改 `PosMemberService.pay/refund` 资金逻辑与 `PosShiftService.summarize` 汇总口径，不改 `report/summary`。

### 7.29 I-26 前端 UI 去模板化与视觉统一（门店 PC 四端 + 顾客 H5 轻量收敛）

> 目标：去掉 AI 生成模板感（渐变、光晕、玻璃拟态、大圆角胶囊、卡片套卡片、整片橙填充、解释性废话文案），走「门店每天用的工具软件」风格（对标收银工具的高密度、平面、克制）。保留品牌暖橙 `#e8590c` 作动作强调色。**纯前端视觉与构建配置改动**：后端 `backend/`、SQL、接口、权限码、菜单、路由、既有 `data-testid` 一律不改；`sql/reset_dev.sql` 不执行（预测卡按真实窗口渲染，样本不足如实空态）；新增 0 依赖、0 外部字体/CDN。

#### 7.29.1 根因修复：`el-radio-button` 全站缺样式（退化为原生小圆圈）

- **根因**：`frontend-admin/vite.config.ts` 自定义 resolver（`elementPlusDeepResolver`）把 `ElRadioButton` 的组件入口映射为 `element-plus/es/components/radio/index`（EP 2.14 中 `ElRadioButton` 确实从 `radio/index.mjs` 导出），并按 `from` 推导样式目录 → `element-plus/es/components/radio/style/css`（只含 `el-radio.css`），漏掉了按钮专属样式 `element-plus/es/components/radio-button/style/css`（`theme-chalk/el-radio-button.css`）。因此全站 `el-radio-button` 只有原生 radio 输入，没有 `.el-radio-button__inner` 按钮外观（浮层/结算/KDS/报表/退款面板全部中招）。
- **修法**：resolver 增加样式目录例外表 `EP_STYLE_DIR_OVERRIDES = { ElRadioButton: 'radio-button' }`，组件入口保持 `radio/index`（不动按需引入与 `manualChunks` 分包），`sideEffects` 改为 `element-plus/es/components/radio-button/style/css`。
- **统一样式（`src/styles/base.css`）**：EP 选中态真实选择器为 `.el-radio-button.is-active .el-radio-button__original-radio:not(:disabled)+.el-radio-button__inner`（特异性 0,5,1），且非首项 `__inner` 默认 `border-left:0`、选中框用 `box-shadow` 画；因此：
  - 选中配色走 EP 官方变量（`html .el-radio-button` 上设 `--el-radio-button-checked-bg-color:#fff7f2`、`--el-radio-button-checked-text-color:#e8590c`、`--el-radio-button-checked-border-color:#e8590c`），不靠裸类名硬压；
  - `html .el-radio-button .el-radio-button__inner` 统一 `border:1px solid`（含 `border-left`）、`border-radius:3px`、`box-shadow:none`、`outline:none`、白底；`:first-child` / `:last-child` / `--large` / `--small` 的单侧圆角规则覆盖为统一 3px；
  - 选中态与焦点态补 `box-shadow:none`；禁用态统一灰底灰字；`el-radio-group` 组内 `gap:6px`。收银结算页 `.methods` 另用 scoped 规则改为 3 列 grid（`gap:8px`、`__inner` 高 52px、四边 1px 边框、选中浅橙底 `#fff7f2` + 橙字 `#e8590c`），**同样遵守变量 + 四边边框 + 统一圆角**。

#### 7.29.2 统一 token 值表（`src/styles/tokens.css`，变量名不变只改值）

| 变量 | 改前 | 改后 | 用途 |
| --- | --- | --- | --- |
| `--radius-sm` | 6px | 3px | 小标签 / 小按钮 / radio-button |
| `--radius-md` | 10px | 4px | 卡片/面板/图标块 |
| `--radius-lg` | 14px | 4px | 卡片/弹窗 |
| `--el-border-radius-base` / `-small` | 8px / 6px | 4px / 3px | Element Plus 控件圆角 |
| `--shadow-xs` / `--shadow-sm` | 两层轻阴影 | `none` | 普通卡片/表格/指标卡一律无阴影，改 1px 边框 |
| `--shadow-md` / `--shadow-lg` | 不变 | 不变 | 仅弹窗/抽屉/下拉等浮层保留 |
| `--bg-subtle` | `#fafafa` | `#fafbfc` | 表头 / 淡底区块 |
| `--border-subtle` | `#ebeef5` | `#e3e5e8` | 卡片/表格 1px 细边框 |

`base.css` 同步：`.el-card` 与 `.el-table` 改 `box-shadow:none; border:1px solid var(--border-subtle); border-radius:4px`（去掉表格四角圆角拼接的悬浮白块）；表头 `#fafbfc`、字重 500、字号 13px、字色 `#4e5560`；表格单元格上下 padding 10px；`td.el-table__cell` 加 `font-variant-numeric: tabular-nums`；`.el-tag` 3px 圆角、12px 字号（保留语义色与 `el-tag` DOM）；按钮字重 500、圆角 4px、主按钮去阴影；`.el-dialog` 4px 圆角。

#### 7.29.3 各端落点与刻意保留的兼容点

- **壳层（`App.vue`）**：侧栏 208px（折叠 64px），`.brand-logo` 去实心橙方块改无底单色 Bowl（`#e8590c`），「连锁餐饮 / 智能点餐系统」文字不变；菜单项 `margin:0`、高 40px、圆角 0；选中态 `.is-active` 改深灰底 `#2b2f37` + `box-shadow: inset 3px 0 0 #e8590c`（折叠态同样完整）+ 白字，hover `#2a2f37`；顶栏 48px（`box-sizing: border-box` 含 1px 底边）、右侧「退出」改深灰常规文字 hover 主色。
- **登录页（`LoginView.vue`）**：去全部渐变/径向光斑/点阵/光晕/`backdrop-filter`/大阴影；底色 `#f4f5f7`，平面 1px 边框面板 4px 圆角；左栏 `#1f2329` 纯色 + 单色 Bowl + 1px 细线平铺卖点（`BRAND_POINTS` 文案不变）；右栏副标改「使用总部或门店账号登录」并删 `.form-accent`；主按钮纯色 `#e8590c` 4px 圆角；演示区白底 1px 边框 + 白底 3px 小圆角 chips；≤860px 上下堆叠并收起卖点，≤520px 演示卡单列（375×812 下账号/密码输入框与登录按钮都在可视区可直接点击）。**兼容钩子原样保留**：`.login-form`（内部 input）、`.login-btn`、`data-testid="demo-accounts"`、`data-testid="demo-chip-${username}"`、`.demo-chip-role`、`.demo-chip-user`、4 个演示账号数据与点击填入逻辑。
- **后台通用（`PageShell.vue` 及各列表页）**：标题 18px/600，不再渲染装饰 icon（`icon` prop 保留仅为兼容 10 个调用方，不渲染）；subtitle 12px `#646a73`；subtitle 只保留含口径/范围/约束的 4 页（员工账号「越级/跨店」、统计报表「按门店汇总或下钻」、评价管理「已结账订单」、会员管理「按门店隔离/充值不进交班与报表」），删除 6 页纯功能复述（管理后台、分类管理、菜品管理、订单管理、门店管理、桌台管理）；`AdminHome` 渐变横幅改纯色平面 + 左 3px 主色边；订单管理 I-25 的 `reprint-receipt-*` 与 `canReprintReceipt` 不动。
- **统计报表（`ReportHome.vue`）**：KPI 卡平面白底 1px 边框、数值 24px/700 `tabular-nums`；`forecast-algo` 收敛为单行摘要「模型：最小二乘线性回归 · 近 14 天拟合 · 回测留 3 天」（`data-testid="forecast-algo"` 保留、高度 20px ≤40px、仍含模型名「最小二乘线性回归」供既有证据断言），完整公式说明收进旁边 ⓘ `el-tooltip`，并去掉原来「最小二乘线性回归 — 最小二乘线性回归…」的重复文案；`report-sort`/`forecast-metric` 的 `el-radio-button` 随根因修复恢复按钮外观；预测图历史实线（主色）/预测虚线（warning 色虚线）与图例保持不变；全部既有 `data-testid` 保留。
- **收银结算（`PosSettle.vue`）**：对齐 `docs/design/i26-ref-pos-settle.html` 参考稿——左栏平面边框容器内的行式待结订单列表（行高 52px、行间 1px 细线，选中行左 3px 橙条 + `#fff7f2` 浅底），左下紧凑明细表（金额右对齐等宽），右侧 408px 平面结算面板（4px 圆角无阴影）；**应收大字区**真实放置既有 `pos-amount-pay`（放大为 34px 等宽主体）、`pos-amount-total` / `pos-amount-discount` 小字摘要（三者文本格式 `¥xx.xx` 不变）；`.methods` 3 列 grid 52px 方块按钮；结算主按钮高 52px 纯色橙双行：上行方式名（选中会员储值时含「会员储值」）、下行「收款 ¥xx」，其金额与 `pos-amount-pay` **共用同一 `payable` 数据源**（未调整优惠取服务端 `detail.payAmount`，调整折扣/赠送/抹零后用与后端 `computeDiscount` 同口径的预计应收），两处数值恒等；`pos-roundoff` 仍为 `el-switch`、`pos-discount` 仍为 `el-input-number`；全部既有 `data-testid`、计算与提交逻辑不变。
- **后厨看板（`KdsHome.vue` / `KdsOrderCard.vue`）**：卡片 14px→6px 圆角、重阴影改 1px 细边框（保留左侧粗色条与 ≥27px 大字号高对比）；`filter-group` 随根因修复恢复按钮组并放大到 52px 高/22px 字；筛选切换逻辑不变。
- **顾客 H5（`frontend-customer`）**：只改色值/圆角/阴影/渐变，**不改任何 DOM、class、data-testid、组件与跳转逻辑**；`App.vue` 的 `page` 选择器集中 `--h5-brand:#ff6b35`、`--h5-brand-deep:#d4380d`、`--h5-text:#1a1a1a`、`--h5-muted:#888888`、`--h5-bg:#f7f7f7`、`--h5-border:#f0f0f0`；散落 `#ff4d2d` 12 处统一为 `#ff6b35`（按压/错误深色保留 `#d4380d`）；`index.vue` 顶部渐变改纯色 `#f7f7f7`；主按钮/输入框/卡片圆角统一约 8px（`16rpx`，小标签 4px=`8rpx`），大胶囊主按钮（46/44/40/38rpx）与购物车条收敛为 16rpx；底部栏/购物车条重阴影改 1px 细边框或极轻阴影。
- **不做全局键盘快捷键**：参考稿里的「按数字键 1–5 切支付方式 / Enter 收款」仅作视觉示意，正式实现不绑定任何全局数字键或 Enter 监听——收银台有折扣输入框、会员搜索框等文本输入场景，全局按键会误触发切换支付方式甚至结算；同时不在 UI 上写不存在的快捷键提示。

#### 7.29.4 验证与证据

- 前端全检（`docs/evidence/i21-frontend-check.txt`，I-26 后刷新）：admin `type-check` EXIT=0、vitest 5 文件 22 用例通过、`build` EXIT=0；customer `type-check` / `build:h5` / `build:mp-weixin` 全 EXIT=0；产物核验：`dist` 无 `fonts.googleapis` 等外部字体/CDN 引用，打包 CSS 含 `.el-radio-button__inner`（element-plus 分包）与 `--el-radio-button-checked-bg-color`（index CSS）。
- dev 实测 `node docs/evidence/scripts/i26-ui-check.mjs` → `docs/evidence/i26-ui.txt` **82/82 通过**，截图 8 张在 `docs/evidence/shots-i26/`：`login-1366.png`、`admin-orders.png`、`members-admin.png`、`report-forecast.png`、`pos-settle-member.png`、`kds-filter.png`、`h5-index.png`、`h5-menu.png`。A 组为 `getComputedStyle` 硬断言（无渐变/#1f2329 品牌栏/375 可点击；侧栏选中非实橙 + inset 3px 橙条 + 208px/48px；表格/卡片无阴影 4px；`forecast-algo` 单行 20px 且无重复文案、指标切换；`.methods` grid + 四边 1px 边框 52px 浅橙选中 + 原生 input opacity 0；主按钮双行含「会员储值」「收款」且与 `pos-amount-pay` 同值；KDS 卡片 6px + 筛选切换）；B/C 组 1366×768 与 390×844 截图且 `scrollWidth ≤ innerWidth`、控制台 0 error、`__appErrors()` 为空；D 组 16 表快照一致、残留 `0/0/0/0/0/0/0/0`、库存 37、Redis stock 键删除、桌台锁空、当日共享序号键保留。
- 后端零改动：`git status --porcelain -- backend` 为空，`docs/evidence/i21-backend-test.txt` 保持原文件（282/282，2027-01-02 21:00:46）未重跑、未覆盖。
- 说明：本轮为纯视觉统一，无业务行为变化，不新增 mermaid 流程图；界面素材增量为 `shots-i26/` 8 张高清截图，可与 `shots-login/login-1440.png`、`shots-i24/pos-member-pay.png`、`shots-i23/i23-01-forecast-net.png` 构成改版前/后对照。

### 7.30 I-27 收银结算页二次优化（对齐参考稿 `docs/design/i26-ref-pos-settle.png` 细节）

> 背景：I-26 已按参考稿完成平面化与信息层级重排，但对照参考稿仍有差距（左栏缺表头/页签/圆点状态、明细缺单价列与底部汇总、会员区缺扣款预览与更换/清除、面板缺优惠合计/本次收款行与单号尾号、标题区缺快捷入口）。本轮为**纯前端视觉与布局的二次优化**：零后端、零 SQL、零新依赖、不动菜单权限，全部既有 `data-testid`、按钮文本与金额口径保留。

#### 7.30.1 改动点（`PosSettle.vue` / `App.vue`）

- **左栏 · 待结订单**：新增浅灰表头行（`订单号 / 摘要 / 状态 / 应收`，背景 `#fafbfc`、总高 34px）；工具条改「待结账 N」页签（2px 橙下划线）+ 右侧搜索框；`pos-settle-hint` 文案收敛为一行小字「选中订单即可结算；未全部出餐会提示」；状态由 `el-tag` 胶囊改为「圆点 + 文字」（已出餐绿 `#2f9e44`、制作中/待接单琥珀；行内文本仍含状态名）；行高 52px、选中行浅橙底 `#fff7f2` + 左 3px 橙竖条保持不变。
- **左下 · 点菜单明细**：头部改「{桌台} 点菜单 · 下单 yyyy-MM-dd HH:mm:ss」+ 订单号小字 + 状态；明细改五列表格 `菜品 / 规格 / 单价 / 数量 / 小计`（数据取 `dishName / skuName / price / quantity / amount`，金额右对齐 `tabular-nums`）；赠送勾选保留在菜品列（`pos-gift-{id}`，收银员仍不渲染）；底部新增汇总条「共 N 项 · 数量 M 份 · 无退菜/已退 K 项 ｜ 明细合计 ¥xx」。
- **右栏 · 结算面板**：头部加「· 单号尾号 xxxx」；折扣/抹零仍为 `el-input-number` / `el-switch`，标签收敛为「整单折扣（上限 X%）」「抹零（抹到元）」；折扣下方新增「优惠合计」「本次收款」两行（未调优惠取服务端 `discountAmount`，本地调整后按 `明细合计 - payable`）；主按钮保持双行 52px 且与 `pos-amount-pay` 同源；按钮下方加静态小字「收款后自动打印小票」（真实 `auto=1` 行为）；支付方式说明并入标签行右侧（`.field-hint`）。
- **会员区**：未选会员=搜索框 + 搜索按钮 + 候选 + `pos-member-hint`；选中后收起搜索，显示浅灰卡条 `会员 姓名·手机号` / `卡内余额 ¥xxx` + 虚线分隔行 `本次扣款 ¥payable` / `扣后余额 ¥(余额-应收)`，右上角「更换 / 清除」（`更换` 重新展开搜索且保留已选卡条，`清除` 回到未选态）；`pos-member-selected` 仍含完整手机号（旧脚本断言依赖）。
- **标题区与壳层**：标题「收银台」+ 桌台状态纯标签（保留返回桌台）；右侧新增快捷入口「退款与取消 / 交班对账 / 小票补打」（复用 `/pos/refund`、`/pos/shift`、`/admin/orders`）；顶栏右侧改「门店 ｜ 姓名（角色） ｜ 退出登录」（`.sep` 细分隔线），侧栏 208px / 顶栏 48px 等 I-26 尺寸不变。
- **刻意不照搬参考稿的部分**：参考稿的「点击或按数字键 1–5」「快捷键 Enter」不实现（不绑定全局快捷键，也不写不存在的提示）；分段「不抹零 / 抹到元」不替换 `el-switch`；订单摘要列数据只有 `itemCount`，行内显示「N 项」；支付方式按钮内不显示数字角标。

#### 7.30.2 调试中发现并修复的两处实现问题

- **`.right` 类名碰撞**：模板里用于数字右对齐的 `class="right"` 与结算面板 `.right`（`flex:0 0 408px; padding; border`）同名，导致应收/单价/数量/小计等列被撑成 408px 面板并丢字。修复：对齐类改名 `num-col`。
- **flex 压缩主按钮**：右栏内容变高后，`.right` 为 `flex-direction: column` 且 `overflow-y:auto`，52px 主按钮被 `flex-shrink` 压到 36px。修复：`.right > * { flex-shrink: 0; }`，并收紧面板间距、支付方式提示并入标签行、`.body` 高度调为 `calc(100vh - 138px)`，1366×768 免滚动整屏呈现。

#### 7.30.3 验证与证据

- 前端全检 `docs/evidence/i21-frontend-check.txt` 六项全 `EXIT=0`（admin type-check / vitest 5 文件 22 用例 / build；customer type-check / build:h5 / build:mp-weixin），`dist` 外部字体/CDN 引用 0、打包 CSS 含 `.el-radio-button__inner`。
- 新证据脚本 `docs/evidence/scripts/i27-ui-check.mjs` → `docs/evidence/i27-ui.txt` **51/51 通过**，截图 `docs/evidence/shots-i27/` 3 张：`pos-settle-initial.png`、`pos-settle-change.png`、`pos-settle-optimized.png`。
- 回归 `i26-ui-check.mjs` 82/82 通过（`i26-ui.txt` / `shots-i26/` 已按二次优化后的界面刷新）；后端零改动（`git status --porcelain -- backend` 为空，`i21-backend-test.txt` 未重跑未覆盖）。
- 截图对照：`shots-i24/pos-member-pay.png`（I-24 原版）→ `shots-i26/pos-settle-member.png`（I-26 首轮平面化）→ `shots-i27/pos-settle-optimized.png`（I-27 对齐参考稿细节）。

## 8. 常见问题

| 现象 | 处理 |
| --- | --- |
| 启动报 `Access denied for user` | 用 `DB_USERNAME` / `DB_PASSWORD` 环境变量指定本机数据库账号 |
| 脚本导入出现中文乱码 | 使用 `mysql --default-character-set=utf8mb4`，并以 UTF-8 保存 SQL 文件 |
| 顾客端 `npm install` 报 peer 冲突 | 顾客端的 `vite` 必须是 `5.2.8`（UniApp 插件约束），不要升级 |
| 访问不存在的接口得到 HTTP 404 / code 404 | 属预期行为，本系统不使用框架默认错误页 |
| 启动时未设置 `JWT_SECRET` | 启动直接失败：`Could not resolve placeholder 'JWT_SECRET'`。该密钥没有默认值（fail-fast），按第 3 节设置 `DB_PASSWORD`、`JWT_SECRET`、`QR_SIGN_SECRET` 三项后重启 |
| 店长访问其他门店返回 403 | 属预期行为，门店标识只从令牌解析 |
| 菜品列表日志出现 `降级直查数据库` | Redis 未启动或超时，接口仍正常返回；需要缓存时按 4.0 启动 Redis |
| 上传图片返回 4001「仅支持 jpg / jpeg / png」 | 按文件内容判定，改扩展名无效；请上传真实的 jpg/png |
| 上传返回 5000 | `/uploads` 目录不可写；用 `UPLOAD_DIR` 指定可写目录 |
| 顾客端提示「二维码无效或已失效」 | 签名不匹配或桌台/门店已不存在；密钥轮换后会全部失效，需重打桌码（见 7.6、7.12.2） |
| 顾客端提示「桌台不可用，请联系服务员」 | 桌台处于待结账(3)/待清台(4)，换桌或找服务员 |
| 顾客端提示「门店暂停营业，请联系服务员」 | 门店已停用，找服务员 |
| 员工令牌调顾客端返回 403 | 预期行为：两类令牌 scope 隔离（7.12.3） |
| 下单返回 4003「库存不足」 | 规格库存为 0 或不足；顾客端会置灰售罄，后台补库存后立即恢复（`catering:stock` 键随后台改库存清除） |
| 下单返回 4001「订单正在提交，请稍后重试」 | 同一桌台上一笔提交还在处理（桌台锁 10 秒 TTL）；前端会自动用同一幂等键重试一次 |
| 下单返回 4001「幂等键已被占用」 | 幂等键被另一张桌用过；前端每次结算重新生成 UUID，正常流程不会遇到 |
| 下单返回 5000 而菜品列表正常 | 下单链路 fail-closed：Redis 不可用时不允许下单（见 4.0），先确认 Redis 已启动 |

## 9. 论文图表素材（docs/diagrams）

对应任务书 10.4 的论文配图要求。**M-01 只补图，不动业务代码**；源文件一律 mermaid（`.mmd`），
渲染产物（`rendered/*.svg`）可随时重生成，`.mmd` 是唯一事实来源。索引、逐张事实来源与渲染命令见
`docs/diagrams/README.md`。任务书原文已抽取为带行号的纯文本入库：`docs/task-book/doc1.txt`（486 行），图表里的事实来源一律引用该文件的行号。

| 图 | 源文件 | 实现状态 |
| --- | --- | --- |
| 系统架构图 | `docs/diagrams/01-system-architecture.mmd` | I-16 已按现状重画：四端全部实现态、14 张表、退款/交班/报表/小票、KDS 推送 + 顾客端 5 秒轮询 |
| 功能结构图 | `docs/diagrams/02-function-structure.mmd` | 43 个功能点：已实现 37 / 部分实现 2（S-04、S-05）/ P1 未实施 4（C-08、K-08、P-10、A-09）；C-07 已实现（收银端加菜并入原单 + 同桌多单分别结算，顾客端自助加菜未做） |
| 下单流程 | `docs/diagrams/03-flow-order.mmd` | 已实现（I-05 / I-06 / I-07） |
| 出餐流程 | `docs/diagrams/04-flow-kitchen.mmd` | 已实现（I-08 推送 + I-09 看板） |
| 结算流程 | `docs/diagrams/05-flow-settle.mmd` | I-16 已按现状重画：现金/模拟支付、订单 2→3、桌台 3→4、小票、报表；含退款/取消/交班与对账口径 |
| 数据模型图 | `docs/diagrams/06-data-model.mmd` | 14 张表；payment_record（I-12）、refund_record / refund_item / shift_record（I-14）均已实现 |
| 订单状态机 | `docs/diagrams/07-state-machine.mmd` | 0→1、1→2（I-09）、2→3（I-12）、3→5 与 0→4（I-14）均已实现（I-14 重渲染） |
| 断线重连时序 | `docs/diagrams/08-reconnect-timeline.mmd` | 已实现（I-10；见 7.18 与 `docs/evidence/i10-reconnect.md`） |
| 增量补偿与去重 | `docs/diagrams/09-incremental-merge.mmd` | 已实现（I-10） |
| 桌台状态流转 | `docs/diagrams/10-table-status-flow.mmd` | 0/1（I-11）、2（I-06）、3/4（I-12）均已实现 |
| 结算时序 | `docs/diagrams/11-settle-sequence.mmd` | 已实现（I-12；现金即时 + 模拟支付轮询 + 推送） |
| 改单与库存流程 | `docs/diagrams/12-modify-stock-flow.mmd` | 已实现（I-12；加菜/加减量/退菜 × Redis/DB） |
| 小票打印流程 | `docs/diagrams/13-print-flow.mmd` | 已实现（I-13；自动打印/重打/拦截与不可检测分支） |
| 退款审核流程 | `docs/diagrams/14-refund-audit-flow.mmd` | 已实现（I-14；阈值 / 待审核 / 通过驳回 / refund_item 回补 / ORDER_CANCEL） |
| 交班汇总与核对 | `docs/diagrams/15-shift-summary.mmd` | 已实现（I-14；开班 / 汇总 / 独立新事务核对 / 报表打印） |
| 报表指标口径 | `docs/diagrams/16-report-metrics.mmd` | 已实现（I-15；订单 / 支付 / 退款 / 明细 → 指标 + 两条恒等式） |
| 销量预测方法 | `docs/diagrams/17-forecast-method.mmd` | 已实现（I-23；数据来源 → 日聚合 → 最小二乘回归 → 回测 → 输出与边界） |
| 会员储值闭环 | `docs/diagrams/18-member-balance-flow.mmd` | 已实现（I-24；开卡 → 模拟充值 → 余额支付 → 退款回补 → 交班/报表；含未做边界） |
| 储值小票与交班打印版式 | `docs/diagrams/19-receipt-shift-print.mmd` | 已实现（I-25；储值小票会员信息与降级 → 打印三态 → 订单管理补打 → 交班核对与 A4/58mm 打印版式） |

渲染（不写入任何 package.json，用 npx 临时执行）：

```bash
npx --yes @mermaid-js/mermaid-cli -i docs/diagrams/01-system-architecture.mmd \
  -o docs/diagrams/rendered/01-system-architecture.svg -b white
```

从 I-10 起，每轮新增或更新功能都要同步补对应 mermaid 与可入论文的截图（约定见 `docs/diagrams/README.md` 第 6 节；缺口清单见第 5 节）。

---

## 10. 交付文档索引（I-16）

| 文档 | 内容 |
| --- | --- |
| `docs/部署说明.md` | 环境版本、全部配置项、导库顺序、启动步骤、局域网注意、常见问题、演示前检查清单 |
| `docs/测试记录.md` | 20 条以上测试记录（前置/步骤/预期/实际结果/证据来源） |
| `docs/演示脚本.md` | 演示六步、单步耗时、两次完整计时 |
| `docs/evidence/i16-acceptance.md` | 10.1 七项 / 10.2 五项 / 表21 七行交付物对照 |
| `docs/diagrams/README.md` | 论文图表索引与渲染清单 |
