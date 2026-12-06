# I-05 顾客端浏览 · 实测证据

迭代：I-05 顾客端浏览
日期：2026-12-03
环境：Windows 10 / JDK Temurin 21.0.13 / Spring Boot 3.5.16 / MySQL 8.0.43 / Redis 7（D:\Redis）/ Node 24.16.0
验收口径：H5 浏览器（Edge headless + CDP，390×844 移动视口）+ 微信开发者工具编译；**真机未验**

## 1. 后端契约测试

```
mvnw.cmd -o test
```

```
[INFO] Tests run: 1,  Failures: 0, Errors: 0, Skipped: 0 -- CateringApplicationTests
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0 -- CustomerBrowsingTest   ← 本轮新增
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0 -- DishDomainTest
[INFO] Tests run: 9,  Failures: 0, Errors: 0, Skipped: 0 -- ErrorContractTest
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0 -- StoreAndTableTest
[INFO] Tests run: 49, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

本轮新增 13 条（全部只连 `catering_order_test`）：

| 用例 | 覆盖的验收项 |
| --- | --- |
| `issuesGuestTokenForStoreA` | A 店桌码换令牌成功，返回 token/expiresAt(≈30 分钟)/门店名/桌台号 |
| `tamperedSignatureGetsUnifiedError` | 篡改 sig 一位、缺 sig、门店不存在、桌台不存在 → 同一句 4001 |
| `unavailableTableAndClosedStoreUseDistinctMessages` | 状态 3/4 → 4002「桌台不可用」；门店停用 → 4002「门店暂停营业」，两句分开；状态 0/1/2 可用 |
| `scopeIsolationBothWays` | 无令牌 401；员工令牌访顾客端 403；访客令牌访 admin/pos 403 |
| `storeIdParameterRejected` | 顾客端带 storeId 参数或 `X-Store-Id` 头 → 4001 |
| `storeBSeesOnlyOwnMenu` | B 店只看到 B 店菜品；B 令牌取 A 店 dishId → 4001「菜品不存在」 |
| `soldOutDerivedAndOffShelfHidden` | 库存清零 → soldOut=true；详情带只读 skus 且不含 stock/sortNo/status；下架后列表与详情都取不到 |
| `customerCategoriesOnlyEnabled` | 顾客端只返回启用分类，停用后立即消失 |
| `customerListCacheHit` | 连打两次列表命中 `catering:customer:dish:*`，TTL 在 60–2000 秒 |
| `evictionClearsAllFourKeyClasses` | 改价后顾客端列表键、顾客端分类键、后台分类键同时消失，再查返回新价 |
| `newCategoryVisibleImmediately` | 新增分类后顾客端分类接口立即返回，不等 TTL |
| `degradesWhenRedisDown` | 非法 JSON 触发反序列化失败，列表与分类仍 200 |
| `listTruncatedAtLimit` | 505 条数据 → 返回 500 条、HTTP 200 |

## 2. 真实 HTTP 实测（dev 库，后端 8080）

完整输出：`docs/evidence/i05-http-check.txt`（临时数据已在验收脚本末尾清理）。

### 验收 1：A 店桌码换令牌成功

```
A 店桌台 tableId=1 tableNo=A01 status=0
二维码内容 pages/menu?storeId=1&tableId=1&sig=cVbG1dI_MHvFYnmTzVHUrWPvew5yDMRzBNm7tWfkWIw
A 店换令牌 HTTP 200 storeName=一号店（演示店） tableNo=A01 tableStatus=0
令牌片段 eyJhbGciOiJIUzM4NCJ9…  剩余有效期约 1800 秒
```

### 验收 2：篡改 sig 统一 4001，不透露门店是否存在

```
篡改 sig 一位 HTTP 400 {"code":4001,"message":"二维码无效或已失效"}
不存在的门店与桌台 HTTP 400 {"code":4001,"message":"二维码无效或已失效"}
缺 sig HTTP 400 {"code":4001,"message":"二维码无效或已失效"}
```

### 验收 3：桌台不可用与门店停用 4002，两句提示分开

```
桌台状态 3 时换令牌 HTTP 400 {"code":4002,"message":"桌台不可用，请联系服务员"}
桌台状态 4 时换令牌 HTTP 400 {"code":4002,"message":"桌台不可用，请联系服务员"}
桌台状态 0 时换令牌 HTTP 200（应 200）
门店停用时换令牌 HTTP 400 {"code":4002,"message":"门店暂停营业，请联系服务员"}
```

### 验收 4：scope 双向隔离

```
无令牌访问 /api/customer/dish/list HTTP 401 {"code":401,"message":"未登录或登录已过期"}
员工令牌访问顾客端 HTTP 403 {"code":403,"message":"顾客端接口仅接受访客令牌，请重新扫码"}
访客令牌访问 /api/admin/dishes HTTP 403 {"code":403,"message":"访客令牌仅可用于顾客端"}
访客令牌访问 /api/pos/** HTTP 403
顾客端带 storeId 参数 HTTP 400 {"code":4001,"message":"顾客端接口不接受 storeId，门店由扫码令牌确定"}
```

### 验收 5：门店隔离 —— B 店只看到 B 店菜品

```
A 店分类 3 条：热菜/凉菜/主食
A 店菜单 4 条：扬州炒饭/凉拌黄瓜/宫保鸡丁/鱼香肉丝
B 店桌台 B01 换令牌 HTTP 200 菜单 3 条：黑椒牛柳/酸梅汤/蒜香排骨
B 店菜单中 A 店菜品数：0
```

### 验收 6：售罄派生与下架不可见

```
售罄前 dishId=1 规格库存：7:30 | 8:40
库存置 0 后 列表 soldOut=True 详情 soldOut=True 规格 soldOut=True,True
恢复库存后 列表 soldOut=False
下架后 列表包含该菜：False 详情 HTTP 400 {"code":4001,"message":"菜品不存在"}
```

（库存通过 `PATCH /api/admin/dishes/{id}/skus/{skuId}/stock` 调整，顺带覆盖写操作的缓存失效；演示数据已还原。）

### 验收 7：详情字段与越店探测

```
A 店菜品详情 HTTP 200 名称=扬州炒饭 规格=小份¥15.0 / 大份¥18.0
详情字段清单：id,dishName,imageUrl,description,unit,minPrice,priceFrom,categoryId,categoryName,soldOut,skus
A 店令牌取 B 店 dishId=9 HTTP 400 {"code":4001,"message":"菜品不存在"}
```

列表的 `skus` 恒为 `null`，整店菜单不塞规格（响应体记录见 `i05-http-check.txt` 第 4 节）。

## 3. 缓存证据

### 3.1 四类键存在 / 消失

完整输出：`docs/evidence/i05-cache-evict.txt`。

```
-- 改动前 --
K1 后台分类    exists=1 ttl=1659s  catering:dish:1:cat
K2 后台列表    exists=1 ttl=1621s  catering:dish:1:list:3:1:20:sort_asc:all
K3 顾客端列表  exists=1 ttl=1962s  catering:customer:dish:1:3
K4 顾客端分类  exists=1 ttl=1962s  catering:customer:cat:1

SCAN catering:dish:1:list:*      -> ['catering:dish:1:list:3:1:20:sort_asc:all']
SCAN catering:customer:dish:1:*  -> ['catering:customer:dish:1:3', 'catering:customer:dish:1:0']

-- 后台改价 dishId=1 15.0 -> 16.00 HTTP 200（走接口触发 afterCommit 失效）--
K1 后台分类    exists=0
K2 后台列表    exists=0
K3 顾客端列表  exists=0
K4 顾客端分类  exists=0

SCAN catering:dish:1:list:*      -> ['(空)']
SCAN catering:customer:dish:1:*  -> ['(空)']

改价后顾客端列表该菜 minPrice=16.0（期望 16.00）
新增分类 缓存证据分类1387 id=9 → 顾客端分类接口包含：True
```

### 3.2 三条清除模式的实际日志

```
DishCacheEvictor : 菜品缓存失效 storeId=1 type=菜品 清除模式A catering:dish:1:list:* 命中=1
                   清除模式B catering:customer:dish:1:* 命中=2 精确DEL catering:dish:1:cat 与 catering:customer:cat:1 合计列表键=3
DishCacheEvictor : 菜品缓存失效 storeId=1 type=菜品 清除模式A catering:dish:1:list:* 命中=0
                   清除模式B catering:customer:dish:1:* 命中=1 精确DEL catering:dish:1:cat 与 catering:customer:cat:1 合计列表键=1
DishCacheEvictor : 菜品缓存失效 storeId=1 type=分类 清除模式A catering:dish:1:list:* 命中=0
                   清除模式B catering:customer:dish:1:* 命中=0 精确DEL catering:dish:1:cat 与 catering:customer:cat:1 合计列表键=0
```

说明：**分类、菜品、SKU、库存四类写操作都走同一套四类键**（不按改动类型拆分）。分类键 `catering:dish:{storeId}:cat` 与 `catering:customer:cat:{storeId}` 因不在 `:list:` 模式下，单独精确 DEL。模式一律「前缀 + 结尾冒号 + `*`」，无 KEYS、无 `*{storeId}*`。

### 3.3 Redis 降级

停掉 Redis 进程（PID 22692）后请求顾客端：

```
顾客端列表 HTTP 200 code=0 条数=4
  菜品：扬州炒饭/凉拌黄瓜/宫保鸡丁/鱼香肉丝
顾客端分类 HTTP 200 code=0 条数=3
```

后端日志：

```
WARN DishCacheService : 菜品缓存读取失败，降级直查数据库 key=catering:customer:dish:1:0 err=org.springframework.dao.QueryTimeoutException: Redis command timed out
WARN DishCacheService : 菜品缓存读取失败，降级直查数据库 key=catering:customer:cat:1 err=org.springframework.dao.QueryTimeoutException: Redis command timed out
```

Redis 已重新启动（`redis-cli ping` → PONG）。

## 4. H5 浏览器实测

运行记录 `i05-h5-run.txt`（Edge `--headless=new` + CDP，390×844、deviceScaleFactor=2）。

```
1. 扫码入口页已渲染（标题「扫码点餐」）
2. 扫码进入成功：一号店（演示店） / 桌台 A01；菜品 4 个：扬州炒饭/凉拌黄瓜/宫保鸡丁/鱼香肉丝
3. 分类切换：热菜/凉菜/主食 → 选中「凉菜」，该分类 1 个菜品
4. 菜品详情：宫保鸡丁；规格 3 条：微辣 ¥12.00 | 中辣 ¥12.00 | 特辣 ¥14.00
5. 401 自动重换：伪造令牌后菜单仍正常渲染，令牌已被换新=true
   重换后令牌 scope=guest
```

| 文件 | 内容 |
| --- | --- |
| `i05-01-scan-entry.png` | 扫码入口页（扫一扫 + 粘贴桌码内容） |
| `i05-02-menu.png` | 点餐页：门店名 / 桌台 A01 / 分类 tab / 菜品卡片 |
| `i05-03-category-switch.png` | 切到「凉菜」分类，列表随之变化 |
| `i05-04-dish-detail.png` | 菜品详情：图片、描述、最低价、只读规格与价格 |
| `i05-05-401-auto-refresh.png` | 把 sessionStorage 里的令牌改成非法值后刷新，401 自动重换并重放，菜单照常渲染 |

## 5. 前端构建

```
npm run type-check        # vue-tsc --noEmit，无输出即通过
npm run build:h5          # DONE Build complete.
npm run build:mp-weixin   # DONE Build complete.  产物 dist/build/mp-weixin
```

> 微信开发者工具**未在本机安装**，因此「微信开发者工具编译通过截图」缺失，仅以 CLI 编译通过为证，见第 7 节遗留问题。

## 6. 文档四处一致

| 位置 | 改了什么 |
| --- | --- |
| 任务书 6.2 | 关键接口清单追加 3 行（编号列 `—`）：`POST /api/customer/guest-token`、`GET /api/customer/dish-categories`、`GET /api/customer/dish/{dishId}`；`GET /api/customer/dish/list` 原行保持不变 |
| 任务书 7.3 | 顾客端适配行追加访客令牌口径（scope=guest、门店只从令牌取、只读、401 自动重换、不跳登录页） |
| README | 新增 7.12「顾客端鉴权与扫码流程」七小节；7.1 公开路径表理由更新；7.4 接口表补 4 行；7.10 失效口径改为四类键；第 8 节补 4 条常见问题 |
| 提示词包 2.5 | I-05 段整段重写为 13 段（依据/范围/不做/已有输入/接口/鉴权规则/令牌/门店来源/DTO/缓存/前端/验收/执行方式），其余迭代未动 |

## 7. 未覆盖 / 已知限制

- **微信开发者工具编译截图缺**：本机未安装微信开发者工具，只做到 `npm run build:mp-weixin` 编译通过；真机与开发者工具内运行均未验。
- H5 扫码依赖 `uni.scanCode`，H5 无相机能力，入口页给的是「粘贴桌码内容」路径；小程序端才走真实扫码。
- 列表上限 500 的截断只做了并行插入造数验证，未做真实超大盘点。
- 分类/菜品同名并发无索引兜底（I-04 遗留问题，本轮未改）。