# 权限点清单（唯一引用来源）

## 判权口径（先读这条）

**唯一依据 = 角色等级 ≥ 权限点最小角色**（`CASHIER` 1 < `MANAGER` 2 < `HQ_ADMIN` 3），总部 `admin:*` 通配全部权限点。判权逻辑只有 `StoreScopeInterceptor.isGranted` 一处，新增接口只标注权限码。

`sys_role.permission` 里的权限串**只用于 `/api/auth/me` 展示与前端菜单渲染，不参与判权，也不是安全边界**。即使库里给某角色授了某权限码，服务端仍按角色等级判定——授串不能放行。`init_data.sql` 的授权串与下表保持一致，只为防止误导，不承担鉴权职责。

## 三个文件必须同步

自 I-02 起，全系统权限点以本文件与下列两个代码文件为准，三者必须保持同步：

| 位置 | 文件 | 作用 |
| --- | --- | --- |
| 后端权威 | `backend/src/main/java/com/catering/security/PermissionCode.java` | 枚举，编译期约束 |
| 前端常量 | `frontend-admin/src/auth/perms.ts` | 常量，菜单/按钮引用 |
| 文档快照 | 本文件 | 人工查阅与评审 |

**规则**

1. 新增权限点先改 `PermissionCode`，再同步 `perms.ts` 与本文件，最后才在 `sys_role.permission` 中授予。
2. 菜单、按钮、守卫、`@RequirePermission` 一律引用常量，不写死权限码字符串。
3. `/api/auth/me` 返回的 `permissions` 由角色配置派生，并按本清单归一化；清单外的码会被丢弃。
4. 端（`End`）取值：`admin` 管理后台、`pos` 收银端、`kds` 后厨端、`customer` 顾客端（顾客不走账号登录，保留）。
5. 最小可访问角色按等级递增：`CASHIER`(1) < `MANAGER`(2) < `HQ_ADMIN`(3)。`HQ_ADMIN` 即总部管理员角色编码（`sys_role.role_code = 'HQ_ADMIN'`），旧值 `HQ` 已废弃。
6. **能用权限点表达的判断一律用权限点**，不得再在权限点之外加布尔旁路（如曾经的 `hqOnly`）。判权只有一条规则：当前角色等级 ≥ 权限点最小角色；总部 `admin:*` 通配全部。

## 清单

| 权限码 | 中文名 | 所属端 | 最小可访问角色 | 说明 |
| --- | --- | --- | --- | --- |
| `admin:*` | 全部权限 | admin | HQ_ADMIN | 总部通配，视为拥有全部权限点 |
| `store:view` | 门店查看 | admin | MANAGER | 店长只看本店（SQL 层过滤），总部看全部 |
| `store:manage` | 门店维护 | admin | HQ_ADMIN | 新增/修改/停用启用，仅总部 |
| `table:manage` | 桌台维护 | admin | MANAGER | 店长管本店桌台，总部管全部；含二维码（I-03） |
| `dish:view` | 菜品查看 | admin | CASHIER | 菜品/分类/SKU 只读；I-12 开单加菜须能读，故最小角色为 CASHIER（I-04） |
| `dish:manage` | 菜品与规格维护 | admin | MANAGER | 分类、菜品、SKU、库存、图片上传（I-04） |
| `dish:template` | 总部菜库模板 | admin | HQ_ADMIN | 总部菜库（storeId=0）模板下发到门店（I-21，仅 HQ_ADMIN） |
| `review:view` | 评价管理 | admin | MANAGER | 查看本店/指定门店订单评价（I-21；总部后台菜单隐藏该项，收银员不可见） |
| `member:view` | 会员查看 | admin | MANAGER | 会员列表与余额流水（I-24；收银员不可见） |
| `member:manage` | 会员维护 | admin | MANAGER | 开卡 / 模拟充值 / 停用启用（I-24） |
| `account:manage` | 员工账号维护 | admin | MANAGER | 含禁用与重置密码 |
| `report:view` | 统计报表 | admin | MANAGER | 总部跨店、店长本店（I-15） |
| `order:view` | 订单查询 | admin | CASHIER | 后台订单列表与导出（I-07） |
| `table:open` | 开台清台 | pos | CASHIER | 收银端桌台总览（I-11） |
| `order:create` | 前台开单 | pos | CASHIER | 前台开单与改单（I-12） |
| `order:settle` | 结算收款 | pos | CASHIER | 含模拟支付（I-12） |
| `refund:apply` | 发起退款 | pos | CASHIER | 阈值内直接执行（I-14） |
| `refund:audit` | 退款审核 | pos | MANAGER | 超阈值或跨日订单审核（I-14） |
| `kds:view` | 后厨看板 | kds | MANAGER | **I-09 直接引用此码，不再另行约定** |

## 角色默认授权（`init_data.sql` 中的 `sys_role.permission`）

| 角色 | 授权权限码 |
| --- | --- |
| `HQ_ADMIN` | `admin:*` |
| `MANAGER` | `store:view,table:manage,dish:view,dish:manage,report:view,order:view,refund:audit,kds:view,review:view,member:view,member:manage` |
| `CASHIER` | `order:view,table:open,order:create,order:settle,refund:apply,dish:view` |

> 注意：`store:manage` 的最小角色是 `HQ_ADMIN`，因此 MANAGER 默认授权里**不含** `store:manage`。
> 即使误在库里给 MANAGER 授了 `store:manage`，服务端也会因角色等级不足而拒绝——权限串短路不了等级判定。

## 变更记录

| 日期 | 变更 | 来源 |
| --- | --- | --- |
| 2026-12-03 | 建立清单；新增 `kds:view`（后厨看板，店长与后厨可见） | I-02 验收整改第 7 点 |
| 2026-12-03 | 新增 `store:view`（最小角色 MANAGER）；`store:manage` 最小角色由 MANAGER 收紧到 `HQ_ADMIN`；删除权限点之外的 `hqOnly` 布尔旁路 | I-03 验收整改第 1 条 |
| 2026-12-03 | 角色码 `HQ` 全链路改名 `HQ_ADMIN`；写明权限串不参与判权 | I-03 验收整改第 1、2 条 |
| 2026-12-03 | 新增 `dish:view`（菜品查看，最小角色 **CASHIER**：I-12 开单加菜须能读菜品）；`dish:manage` 说明扩展为分类/菜品/SKU/库存/图片上传 | I-04 菜品域 |
| 2026-12-28 | 新增 `member:view` / `member:manage`（会员查看 / 会员维护，最小角色均为 MANAGER；POS 选会员复用 `order:settle`，不新增第三个码；收银员不可见会员管理菜单） | I-24 会员储值 |