# I-03 验收整改（第二轮）· 实测记录

日期：2026-12-03

## 1. 角色码 HQ → HQ_ADMIN 全链路改名（残留清单）

搜索范围：全仓 `*.java / *.ts / *.vue / *.sql / *.yml / *.md / .env.example`，排除 `node_modules`、`target`、`dist`、`package-lock.json`。

| 位置 | 处理 |
| --- | --- |
| `backend/.../security/LoginUser.java:13` `ROLE_HQ = "HQ"` | 改为 `ROLE_HQ_ADMIN = "HQ_ADMIN"` |
| `backend/.../security/LoginUser.java:29` `ROLE_HQ.equals(...)` | 改为 `ROLE_HQ_ADMIN.equals(...)` |
| `backend/.../security/PermissionCode.java:95` `case LoginUser.ROLE_HQ` | 改为 `case LoginUser.ROLE_HQ_ADMIN` |
| `sql/init_data.sql:20` `VALUES ('HQ', ...)` | 改为 `('HQ_ADMIN', ...)` |
| `sql/init_data.sql:50` 用户 `role_code='HQ'` | 改为 `'HQ_ADMIN'` |
| `sql/init_data.sql:7` 注释 | 改为 `（HQ_ADMIN，store_id=0）` |
| `sql/schema.sql:24` 注释 | 改为 `HQ_ADMIN-总部管理员` |
| `frontend-admin/src/router/landing.ts:7` `HQ: '/admin'` | 改为 `HQ_ADMIN: '/admin'` |
| `frontend-admin/src/stores/user.ts:19` `=== 'HQ'` | 改为常量 `ROLE_HQ_ADMIN`，不写裸串 |
| `docs/README.md:102/284/297` | 改为 HQ_ADMIN |
| `docs/permissions.md:17/43` | 改为 HQ_ADMIN |
| 两份 docx | 无 `HQ` 命中（任务书只用中文「总部管理员」） |
| `frontend-*/package-lock.json` 若干 `HQ==` | **误命中**：base64 校验串里的字符，非角色码 |

数据库实测（dev + test 两库）：`sys_role.role_code = HQ_ADMIN / MANAGER / CASHIER`，`admin` 账号 `role_code = HQ_ADMIN`。

接口实测：登录响应与 `/api/auth/me` 均返回 `roleCode = HQ_ADMIN`、`roleName = 总部管理员`。

代码中已无裸字符串角色码参与判断（仅 `LoginUser.java:16` 注释保留了「旧值 "HQ" 已废弃」这句说明）。

## 2. 桌台路径统一（四处实际字符串）

| 位置 | 实际字符串 |
| --- | --- |
| 代码 `DiningTableController` | `@RequestMapping("/api/admin/tables")` + `@GetMapping("/{tableId}/qr-code")` |
| 任务书 6.2 表17 | `/api/admin/tables/{tableId}/qr-code` |
| 提示词包 I-03 依据 | `/api/admin/table/qrcode/{tableId}` → `/api/admin/tables/{tableId}/qr-code` |
| README 7.4 / 7.6 | `/api/admin/tables/{tableId}/qr-code` |
| 前端 `api/store.ts` | `` `/admin/tables/${tableId}/qr-code` `` |

实测：
```
GET /api/admin/tables/1/qr-code    -> 200  {"data":"pages/menu?storeId=1&tableId=1&sig=..."}
GET /api/admin/tables/1/qrcode     -> 404
GET /api/admin/table/qrcode/1      -> 404
```

## 3. 二维码接口约束（沿用 table:manage）

```
店长 GET /api/admin/tables/1/qr-code -> 200
店长 GET /api/admin/tables/3/qr-code -> 403（别家门店的桌台）
返回内容含密钥      -> false
返回内容含其他门店   -> false
```

管理员账号返回的内容只有 `pages/menu?storeId=1&tableId=1&sig=...` 一串。

## 4. DatasourceBanner 脱敏

只输出库名：`=== 连接数据库: catering_order_dev ===`。不打印连接串、账号、密码、主机；非 dev profile（如 prod）降到 debug。解析失败返回 `unknown`，不回退到打印原始 URL。

## 5. 测试

```
CateringApplicationTests   1 passed
ErrorContractTest          9 passed
StoreAndTableTest         11 passed（新增二维码契约用例）
合计 21 / 21
前端 vue-tsc --noEmit      通过
```

## 6. 浏览器 E2E

```
HQ_ADMIN landing = /admin
二维码弹窗 = pages/menu?storeId=1&tableId=1&sig=...，含 sig=true，含密钥=false
二维码请求 = GET /api/admin/tables/1/qr-code
MANAGER landing = /admin
店长本店二维码 = 200，越店 = 403
店长内容含密钥 = false，含他店 = false
```

截图：`i03c-qrcode.png`。