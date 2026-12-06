# I-04 菜品域 · 实测证据

迭代：I-04 菜品域
日期：2026-12-03
环境：Windows 10 / JDK Temurin 21.0.13.1 / Spring Boot 3.5.16 / MySQL 8.0.43 / Redis 7（D:\Redis，6379）/ Node 24.16.0

## 1. 后端契约测试

```
mvnw.cmd -o test
```

```
[INFO] Tests run: 1,  Failures: 0, Errors: 0, Skipped: 0 -- CateringApplicationTests
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0 -- DishDomainTest
[INFO] Tests run: 9,  Failures: 0, Errors: 0, Skipped: 0 -- ErrorContractTest
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0 -- StoreAndTableTest
[INFO] Tests run: 36, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

菜品域 15 条中与本轮验收直接对应的：

| 用例 | 覆盖的验收项 |
| --- | --- |
| `pagedListKeysIncludePageNumber` | 键含页码，翻页不串数据；status 段也进键 |
| `illegalSortRejected` | 排序白名单，非法值 4001 |
| `cacheHitThenEvictedOnWrite` | 二次命中、改价后旧键消失、下一次返回新价 |
| `categoryEvictRespectsStorePrefix` | 清店铺 1 不误伤店铺 11 |
| `storeScopeRules` | 店长跨店 403、总部缺 storeId 4001、店长 total 只统计本店 |
| `idBasedOwnershipEnforcedInService` | 按 id 的读/改/删/上下架归属下沉服务层；收银员可读不可写 |
| `priceFromSoldOutAndOffShelf` | minPrice + 「起」、库存 0 派生 soldOut、下架从 status=1 消失 |
| `dishRequiresAtLeastOneSku` | 新增不带规格 4001 |
| `nameUniquePerStore` | 同店分类名/菜品名重复 4001，跨店可同名 |
| `categoryWithDishesAndDeletedDish` | 分类下有菜品时删/停用 4001；逻辑删除菜品再查 404 且 message 明确 |
| `cannotRemoveLastSku` | 删最后一条 SKU 4001；全量保存清空也 4001 |
| `skuDeleteIsLogical` | SKU 删除为逻辑删除，行仍在 deleted=1 |
| `uploadValidation` | .txt 改名 .jpg 魔数拦截 4001；3MB 4001；正常 jpg 返回 /uploads/ 相对 URL |
| `uploadStoreIdRules` | 总部缺 storeId 4001；店长传别家 403；店长落盘用令牌门店 |
| `degradesWhenRedisUnavailable` | Redis 异常时列表仍 200 且数据正确 |

## 2. 真实 HTTP 实测（dev 库，后端 8080）

### 验收 1：新增分类 → 新增带图、双规格菜品 → 列表与详情立即可见

```json
新增分类 {"code":0,"data":{"id":8,"storeId":1,"categoryName":"验收分类153137","sortNo":9,"status":1,"statusLabel":"启用","dishCount":0}}
上传图片 {"code":0,"data":"/uploads/1/202612/d40135521c26490f97eb4fe390c06ea0.png"}
新增双规格菜品 {"code":0,"data":{"id":11,"price":20,"unit":"份","minPrice":20.00,"priceFrom":true,"soldOut":false,
  "skus":[{"id":17,"skuName":"小份","priceExtra":0.00,"salePrice":20.00,"stock":10,"soldOut":false},
          {"id":18,"skuName":"大份","priceExtra":3.00,"salePrice":23.00,"stock":10,"soldOut":false}]}}
列表 {"code":0,"data":{"total":1,"list":[{"id":11,"minPrice":20.00,"priceFrom":true,"skus":null}]}}
```

### 验收 2：缓存可证

```
第一次请求后 exists=1 ttl=1863
第二次请求命中同一键（键仍在）: exists=1
改价后旧键 exists=0（期望 0）
改价后下一次返回新价: minPrice=25.00
分类键 exists=1
改分类后分类键 exists=0（期望 0）
```

### 验收 3：库存置 0 → soldOut；下架 → 从在售列表消失

```
单个 SKU 返回 soldOut=True
菜品 soldOut=True 各SKU soldOut=True,True
下架后 status=1 列表数量=0（期望 0）
后台不限状态列表数量=1（期望 1，下架仍可见）
```

### 验收 4：门店隔离

```
店长 ?storeId=2   HTTP 403 {"code":403,"message":"无权访问其他门店的数据"}
总部不带 storeId  HTTP 400 {"code":4001,"message":"总部调用须指定门店 storeId"}
店长列表 total=8 非本店条目=0（期望 0）
```

### 验收 5：图片上传

```
文本改名 .jpg（伪装 Content-Type 与文件名）
{"code":4001,"message":"仅支持 jpg / jpeg / png 图片"}  HTTP:400
3MB png
{"code":4001,"message":"图片不能超过 2MB"}  HTTP:400
正常 png
{"code":0,"data":"/uploads/1/202612/8c7d952d745a433286e11cdd752081f2.png"}
图片可访问: /uploads/1/202612/8c7d952d745a433286e11cdd752081f2.png -> 200 image/png
```

### 验收 6：分类/菜品删除约束

```
删除仍有菜品的分类
HTTP 400 {"code":4001,"message":"该分类下仍有 1 个菜品，请先删除或移出菜品后再删除分类"}
查询已逻辑删除的菜品
HTTP 404 {"code":404,"message":"菜品不存在或已删除"}
菜品删空后删除分类
HTTP 200 {"code":0}
```

### 验收 7：排序白名单

```
非法 sort (?sort=id%3Bdrop)
HTTP 400 {"code":4001,"message":"排序参数非法：id;drop，可选值 sort_asc/sort_desc/price_asc/price_desc/name_asc/updated_desc"}
```

### 验收 8：停掉 Redis 降级

停掉 Redis（`redis-cli shutdown nosave`）后请求 `GET /api/admin/dishes?storeId=1&pageSize=3`：

```
HTTP 200，body.code=0，data.list 为 3 条真实菜品（宫保鸡丁 / 凉拌黄瓜 / 扬州炒饭，价格与库存正确）
```

后端日志（GBK 编码，VSCode 中以 GBK 打开可读）：

```
WARN com.catering.service.DishCacheService : 菜品缓存读取失败，降级直查数据库 key=catering:dish:1:list:0:1:3:sort_asc:all err=org.springframework.dao.QueryTimeoutException: Redis command timed out
WARN com.catering.service.DishCacheService : 菜品缓存写入失败，忽略并继续返回数据库结果 key=catering:dish:1:list:0:1:3:sort_asc:all err=org.springframework.dao.QueryTimeoutException: Redis command timed out
```

## 3. 浏览器实测（Vite dev + Chromium，headless）

```text
- 登录 admin 成功，落地 /admin
- 分类管理页 5 行
- 菜品管理页初始 8 行
- 新增接口：POST /api/admin/dishes -> 200
- 新增后列表出现：是
- 改价接口：PUT /api/admin/dishes/14 -> 200
- 改价后刷新即新价：页面显示 ¥26.00
- 下架后后台列表可见并标下架：是
- 写操作调用：POST /api/admin/dishes -> 200 | PUT /api/admin/dishes/14 -> 200 | PATCH /api/admin/dishes/14/status -> 200
- 店长端门店切换器数量：0（期望 0）
```

截图：

| 文件 | 内容 |
| --- | --- |
| `i04-01-login-landing.png` | 登录后落地页 |
| `i04-02-categories.png` | 分类管理页，5 行（S001 有 3 个分类 + 顶部/分页） |
| `i04-03-dishes-before.png` | 菜品页初始列表 |
| `i04-04-dish-drawer.png` | 新增菜品抽屉（规格表格在抽屉内） |
| `i04-05-dishes-after-create.png` | 新增后列表出现 |
| `i04-06-dishes-price-updated.png` | 刷新后显示新价 ¥26.00 |
| `i04-07-dishes-off-shelf.png` | 下架后标为「下架」 |
| `i04-08-manager-dishes.png` | 店长端无门店切换器 |

## 4. 前端构建

```
npm run type-check   # vue-tsc --noEmit，无输出即通过
npm run build        # ✓ built in 5.84s（仅 chunk > 500kB 的既有提示）
```

## 5. 未覆盖 / 已知限制

- 浏览器实测只在 headless Chromium 上进行，未在微信小程序 / 真机验证（顾客端属 I-05）。
- 并发同名未做索引兜底（同一门店同时提交同名分类或菜品），详见交接卡遗留问题。
- 击穿（热点键同时失效）未做分布式锁，本轮为单机部署，见 `DishCacheService` 类注释。