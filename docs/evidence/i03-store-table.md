# I-03 门店与桌台 · 实测记录

日期：2026-12-03　验证方式：后端契约测试（独立库）+ 服务端权限矩阵实测 + 无头浏览器 E2E（1366×900）

## 后端测试

```
CateringApplicationTests   1 passed
ErrorContractTest          9 passed
StoreAndTableTest         10 passed
合计 20 / 20
```

## 服务端权限矩阵（实测 HTTP）

| 角色 | 操作 | 权限点 | 结果 |
| --- | --- | --- | --- |
| 店长 | `GET /api/admin/stores` | `store:view` | 200（只本店） |
| 店长 | `GET /api/admin/stores/3` | `store:view` | 403（跨店） |
| 店长 | `POST /api/admin/stores` | `store:manage` | **403** |
| 店长 | `PATCH /api/admin/stores/1/status` | `store:manage` | **403** |
| 收银员 | `GET /api/admin/stores` | `store:view` | 403 |
| 收银员 | `POST /api/admin/stores` | `store:manage` | 403 |
| 店长 | `POST /api/admin/tables?storeId=1` | `table:manage` | 200（本店） |
| 店长 | `POST /api/admin/tables?storeId=3` | `table:manage` | 403（跨店） |
| 收银员 | `POST /api/admin/tables?storeId=1` | `table:manage` | 403 |
| 总部 | `PATCH /api/admin/stores/1/status` | `admin:*` | 200 |

店长的门店写被拒来自权限点本身（`store:manage` 最小角色 `HQ_ADMIN`），不是额外布尔判断。

## 浏览器 E2E

```
总部 新增门店按钮 = 1，门店切换器 = 1
店长 门店行数 = 1，新增门店按钮 = 0，门店切换器 = 0
店长 桌台新增按钮 = 1（table:manage 最小角色 MANAGER），桌台切换器 = 0
店长服务端 POST store = 403，PATCH status = 403
```

截图：`i03b-store-hq.png`、`i03b-store-manager.png`。

## 缺少密钥时启动失败（实测）

```
$env:QR_SIGN_SECRET = $null
java -jar target/catering-backend-0.1.0-SNAPSHOT.jar
→ 进程退出
Caused by: PlaceholderResolutionException: Could not resolve placeholder 'QR_SIGN_SECRET' in value "${QR_SIGN_SECRET}"
```

配置密钥后启动正常，日志首行：

```
WARN ... DatasourceBanner : === 连接数据库: catering_order_dev ===
```

## schema 变更

`dining_table.qr_code` 列已删除（`schema.sql`、`init_data.sql`、任务书 5.1 表同步），二维码内容只由接口实时签名生成，库里不存签名。

## 验证中发现并修复的问题

1. **老桌台二维码缺 sig**：`init_data.sql` 把 `tableId` 写死（B01 的值曾为 `tableId=1`）且无签名。修复：删除 `qr_code` 列，接口按 `storeId + tableId` 实时签名。
2. **`init_data` 给 MANAGER 授了 `store:manage`**：权限串短路会让最小角色形同虚设。修复：MANAGER 改授 `store:view`，并让判权以「角色等级 ≥ 最小角色」为准。
3. **测试污染开发库**：首轮契约测试写了 `catering_order_dev`。修复：`application-test.yml` 指向 `catering_order_test`，测试类统一 `@ActiveProfiles("test")`，启动打印库名；开发库已用 `init_data.sql` 重建。

## 误判记录（澄清）

本轮曾误报「店长看到 4 条桌台是越权」，查库后确认 B01 属 `store_id=3`，返回的 4 条全是本店，**不构成越权**。教训：报越权前先 `select id, store_id from ...` 核对数据归属。