# M-02 员工账号管理 · 实测证据

迭代：M-02 员工账号管理（任务书 3.4 A-06，P0）
日期：2026-12-04
环境：Windows 10 / JDK Temurin 21.0.13 / Spring Boot 3.5.16 / MySQL 8.0.43 / Redis 7 / Node 24.16.0 / Edge headless
验收口径：契约测试（`catering_order_test_iso`，130 条全绿）+ dev 库真实 HTTP + 管理端浏览器交互（CDP）

> **M-02 复核修正后的最终证据**：M1（最后一名店长守卫改为先锁后判）、M2（演示账号改为全程只读 + manager01.phone 已恢复）、
> 4005 第四种原因补测、`AccountCreateRequest.storeId` 死字段删除、前端 `storeId=0` 假值判断、doc1 行数 486。
> **第二轮复核**：双连接用例做变异验证后确认它**不是回归防线**（变异下为绿），已改名并补强端到端并发用例
> （变异下 `code=[0, 5000]`，红）；结论修正：写偏斜在 InnoDB 上不成立，该判断已撤回。

## 1. 契约测试

```
cd backend; REDIS_DB=1 .\mvnw.cmd -o test
```

```
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 6.880 s -- in com.catering.AccountManagementTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.649 s -- in com.catering.CateringApplicationTests
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.837 s -- in com.catering.CustomerBrowsingTest
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.874 s -- in com.catering.DishDomainTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.948 s -- in com.catering.ErrorContractTest
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.857 s -- in com.catering.KdsOrderTest
[INFO] Tests run: 17, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.365 s -- in com.catering.OrderCreationTest
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 1.667 s -- in com.catering.OrderQueryTest
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 9.083 s -- in com.catering.PushChannelTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.104 s -- in com.catering.PushFailureIsolationTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 8.206 s -- in com.catering.PushTimingTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.168 s -- in com.catering.SessionManagerQueueTest
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.963 s -- in com.catering.StoreAndTableTest
[INFO] Tests run: 130, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

基线 114 条零回归 + 本轮 16 条（`AccountManagementTest`），`Skipped: 0`。完整日志 `docs/evidence/m02-test-run.txt`。

> 本次记录取自 2026-12-04 19:12:38–19:13:25 的全量重跑：日志里主源码是「Compiling 127 source files ... to target\classes」
> （**真编译**，不是 `Nothing to compile`），覆盖 `AccountService.java` 最后一次注释修订（19:04:14）——
> 该文件可执行代码零改动，仅 javadoc 与两处行内注释；`Deadlock` / `Lock wait timeout` / `未捕获异常` 三类日志各 0 条。

### 1.1 M1：最后一名店长守卫（红 → 绿 → 变异验证）

> **结论修正**：写偏斜（write skew）在 MySQL/InnoDB 上**不成立**（InnoDB 对 DML 子查询做隐式锁定读），该判断已撤回。
> 「EXISTS 不能当权威」的结论保留，依据是下面的红跑事实：隐式锁确实挡住了并发，但代价是 50.6s 锁等待 / 死锁 → 5000。

**红跑（旧实现：单条 UPDATE + EXISTS 子查询）**，两条独立连接、固定顺序交错：

```
连接 1：BEGIN → SELECT id（普通读，固定 RR 读视图）→ UPDATE ... WHERE EXISTS(...)（1 行）→ 不提交
连接 2：BEGIN → SELECT id（普通读，固定 RR 读视图）→ UPDATE ... WHERE EXISTS(...)
        → 被连接 1 持有的行锁挡住 → 阻塞 50.6s → Lock wait timeout（MySQLTransactionRollbackException）
```

关键行（逐行取自 `docs/evidence/m02-m1-red-test-run.txt`；当时用例名还是 `lastManagerGuardIsAtomicUnderWriteSkew`，
本轮已改名。中文部分因 JVM 控制台 GBK 编码在捕获时已乱码，此处只引 ASCII 片段）：

```
[ERROR] com.catering.AccountManagementTest.lastManagerGuardIsAtomicUnderWriteSkew -- Time elapsed: 50.60 s <<< ERROR!
[ERROR]   AccountManagementTest.lastManagerGuardIsAtomicUnderWriteSkew:350->disableWithExistsGuard:678 ? MySQLTransactionRollback Lock wait timeout exceeded; try restarting transaction
com.mysql.cj.jdbc.exceptions.MySQLTransactionRollbackException: Lock wait timeout exceeded; try restarting transaction
[ERROR] Tests run: 130, Failures: 0, Errors: 1, Skipped: 0
```

同一个红跑里，MockMvc 端到端并发用例（两条真实请求）打出了**死锁**，被 `GlobalExceptionHandler` 当成未处理异常（500）：

```
### SQL: UPDATE sys_user  SET real_name=?,phone=?,role_code=?,status=?   WHERE deleted=0     AND (id = ? AND store_id = ? AND EXISTS (SELECT 1 FROM (SELECT id FROM sys_user WHERE store_id = ? AND role_code = ? AND status = 1 AND deleted = 0 AND id <> ?) keep))
org.springframework.dao.DeadlockLoserDataAccessException
```

**绿跑（新实现：`SELECT ... FOR UPDATE` 当前读 + 行锁，判完再普通 UPDATE）**：

```
连接 1：BEGIN → SELECT id → SELECT ... FOR UPDATE（锁住本店启用店长）→ hasOther=true → UPDATE → COMMIT
连接 2：BEGIN → SELECT id → SELECT ... FOR UPDATE（等连接 1 提交）→ 当前读只见自己 → hasOther=false
        → 不写库、直接拒绝 → COMMIT
结果：恰好一个成功；门店保留 1 名启用店长；无死锁、无锁等待超时
```

**变异验证（把守卫临时改回 `UPDATE + EXISTS`，其余代码不动，跑完立即恢复）**：

| 用例 | 变异下结果 | 说明 |
| --- | --- | --- |
| `lastManagerGuardRejectsSecondAfterFirstCommits`（双连接） | **绿**（该次 `AccountManagementTest` 16 条只有 1 条失败，不是它） | 「先提交再判」的顺序下旧实现同样安全 → **它不是回归防线**，只锁定修复后的语义 |
| `concurrentDisableKeepsAtLeastOneManager`（MockMvc，走真实 endpoint） | **红**，`code=[0, 5000]` | 旧实现死锁 → `DeadlockLoserDataAccessException` → 5000，不是干净的 4001 |

变异日志：`docs/evidence/m02-m1-mutation-exists.txt`（该次本机 Redis 未启动，22 条依赖 Redis 的用例被跳过，与变异无关；
两个并发用例都走 MySQL）。结论：**端到端并发用例才是回归防线**，它已按「恰好一个 0、一个 4001、且都在 10 秒内返回」补强；
双连接用例则在 javadoc 里写明「不是回归防线」。


新增 / 变更的 16 条覆盖：

| 用例 | 覆盖点 |
| --- | --- |
| `listPagingFieldsAndBounds` | 默认 20、行字段齐全且无 password、pageSize=101 / pageNum=0 / status=2 / roleCode=BOSS 一律 4001 |
| `listStoreScopeByRole` | 总部缺 storeId 4001、storeId=0 只返回总部账号、店长只见本店、店长传他店 403 |
| `authAndPermissionBranches` | 无令牌 401、收银员无 account:manage 403 |
| `createValidationBranches` | 用户名重复 / 弱密码 / 角色非法 / 角色停用 / 门店不存在 / 缺 storeId 一律 4001 |
| `createRoleEscalationForbidden` | 总部建 HQ_ADMIN 403、店长建 MANAGER 403、店长建收银员成功 |
| `hqCreatesAccountInOtherStore` | 总部跨店建成功、落在目标门店、无 password、新密码可登录 |
| `updateIgnoresUsernameAndStoreId` | 请求体带 username/storeId 也不生效 |
| `updateCrossStoreAndSelfForbidden` | 店长改他店 403、停用自己 403、改自己角色 403、重置自己密码 403 |
| `lastManagerCannotBeDisabledOrDowngraded` | 停用最后店长 4001、降级最后店长 4001、有第二名店长后可停用 |
| `lastManagerGuardRejectsSecondAfterFirstCommits` | **M1 新增（原名 …UnderWriteSkew）**：双连接固定顺序，第一条提交后第二条以当前读拒绝；变异验证下为**绿**，不是回归防线 |
| `concurrentDisableKeepsAtLeastOneManager` | **回归防线**：两个真实请求恰好一个 0、一个 4001，且都在 10 秒内返回；变异验证（改回 EXISTS）下为 `[0, 5000]` |
| `disableTakesEffectImmediately` | 停用后旧令牌 401、停用后不能登录、启用后可再登录 |
| `resetPasswordFlow` | 新密码可登录、旧密码 4005、响应无明文、日志无明文与哈希 |
| `operationLogRecordsAllActions` | 新增/修改/停用/启用/重置五种动作都落库，detail 无口令 |
| `loginFailuresShareOneMessage` | **四者**（不存在 / 密码错 / 停用 / role_code 指向不存在角色）message 完全一致 |
| `unknownIdIsNotFound` | 不存在的 id 返回 404（不是 4001、也不是 403） |

> 历史记录（保留）：实现第一版把「还有别的店长」写成 `NOT EXISTS`，语义反了，被 `lastManagerCannotBeDisabledOrDowngraded` 当场抓红；
> 变异验证也做过一次：临时注释掉「店长只能创建收银员」，`createRoleEscalationForbidden` 恰好变红、其余仍绿。

## 2. HTTP 实测（dev 库，后端 8080）

完整输出：`docs/evidence/m02-http-check.txt`。下面整段原样取自该文件（未改写）：

```

=============== 1. HTTP 契约检查 ===============
已清理上一轮 m02dev_ 前缀账号（演示账号 admin / manager01 / cashier01 / manager_off / manager02 全程只读，本脚本不对其写库）

--- 1.1 列表：门店口径与权限 ---
总部缺 storeId: HTTP 400 code=4001 message=总部调用须指定门店 storeId
storeId=0: total=1 角色集合=HQ_ADMIN
storeId=1: total=3 本页=3
行字段: createdAt,id,phone,realName,roleCode,roleName,status,statusLabel,storeId,storeName,updatedAt,username
首行: {"id":4,"username":"manager_off","realName":"王停用","phone":"13800000004","roleCode":"MANAGER","roleName":"店长","storeId":1,"storeName":"一号店（演示店）","status":0,"statusLabel":"停用","createdAt":"2026-12-03T15:38:41","updatedAt":"2026-12-03T15:38:41"}
店长不传 storeId: total=3 门店集合=1
店长传 storeId=2: HTTP 403 code=403
收银员: HTTP 403 code=403 message=无权限执行该操作
无令牌: HTTP 401 code=401

--- 1.2 列表：参数边界 ---
pageSize=101: HTTP 400 code=4001 message=每页条数允许 1–100
pageNum=0: HTTP 400 code=4001 message=页码至少为 1
status=2: HTTP 400 code=4001 message=状态只能是 0（停用）或 1（启用）
roleCode=BOSS: HTTP 400 code=4001 message=角色筛选值非法，允许 HQ_ADMIN / MANAGER / CASHIER

--- 1.3 新增：校验与越级 ---
新增 m02dev_cashier: HTTP 200 code=0 id=8 响应含 password=false
用户名重复: HTTP 400 code=4001 message=用户名已存在：m02dev_cashier
弱口令（纯字母）: HTTP 400 code=4001 message=password：密码须同时包含字母与数字
总部建 HQ_ADMIN: HTTP 403 code=403 message=无权创建或修改总部账号
店长建 MANAGER: HTTP 403 code=403 message=店长只能创建或调整为收银员账号
店长建收银员: HTTP 200 code=0 id=9

--- 1.4 修改：不可改字段、跨店、操作自己、最后一名店长 ---
改姓名（请求体带 username/storeId）: HTTP 200 code=0 库内=m02dev_cashier|1|M02 改名后
店长改他店账号: HTTP 403 code=403
（对照）店长改本店账号: HTTP 200 code=0
停用自己（admin 停 admin）: HTTP 403 code=403 message=不能停用自己的账号
停用 1 号店唯一店长 manager01: HTTP 400 code=4001 message=该门店至少需要保留一名启用中的店长，不能停用或降级最后一名店长
manager01 只读靶子：status=1 phone=13800000002（请求被 4001 拒绝，未写库）
自建门店 6 的唯一店长: HTTP 200 code=0 id=10
停用自建门店唯一店长: HTTP 400 code=4001
（不误伤）只改自建唯一店长的姓名: HTTP 200 code=0

--- 1.5 停用即时生效 / 启用 / 重置密码 ---
停用前 /me: HTTP 200
停用 m02dev_cashier: code=0；旧令牌 /me: HTTP 401
停用后登录: HTTP 400 code=4005 message=账号或密码错误
启用后: code=0；重新登录 HTTP 200
重置密码: HTTP 200 code=0 响应含明文=false data=null
旧密码登录: code=4005；新密码登录: HTTP 200

--- 1.6 404 与 4005 文案 ---
不存在的 id: HTTP 404 code=404 message=账号不存在
账号不存在: code=4005 message=账号或密码错误
密码错误:   code=4005 message=账号或密码错误
账号停用:   code=4005 message=账号或密码错误

--- 1.7 操作日志与口令存储 ---
该账号操作日志 5 条：
  新增账号|账号 m02dev_cashier（CASHIER，门店 1）
  修改账号|账号 m02dev_cashier（角色 CASHIER→CASHIER，状态 1→1）
  停用账号|账号 m02dev_cashier（角色 CASHIER→CASHIER，状态 1→0）
  启用账号|账号 m02dev_cashier（角色 CASHIER→CASHIER，状态 0→1）
  重置密码|账号 m02dev_cashier
库内口令前缀: $2a$10$（长度 60）
```

## 3. 检查项汇总（57 条，0 失败）

```
PASS  三种角色登录 — admin/manager01/cashier01
PASS  总部缺 storeId → 4001 — code 4001
PASS  storeId=0 只返回总部账号 — total=1 全为 HQ_ADMIN
PASS  列表响应不含 password — 无 password 字段
PASS  列表带 roleName/storeName/statusLabel — roleName=店长 storeName=一号店（演示店） statusLabel=停用
PASS  列表默认每页 20 — pageSize=20 pageNum=1
PASS  店长只见本店（无他店行） — 门店集合 1
PASS  店长传他店 → 403 — HTTP 403
PASS  收银员无 account:manage → 403 — HTTP 403
PASS  无令牌 → 401 — HTTP 401
PASS  参数边界 pageSize=101 → 4001 — code 4001
PASS  参数边界 pageNum=0 → 4001 — code 4001
PASS  参数边界 status=2 → 4001 — code 4001
PASS  参数边界 roleCode=BOSS → 4001 — code 4001
PASS  总部跨店新增收银员成功 — id=8 storeId=1
PASS  新增响应不含 password — raw 出现 password 字段: false
PASS  用户名重复 → 4001 — code 4001
PASS  密码不合规 → 4001 — code 4001
PASS  总部建 HQ_ADMIN → 403 — code 403
PASS  店长建 MANAGER → 403 — code 403
PASS  店长建本店收银员成功 — id=9
PASS  username 与 storeId 不可改 — 库内 m02dev_cashier/1
PASS  姓名已更新 — realName=M02 改名后
PASS  店长改他店账号 → 403 — code 403
PASS  停用自己 → 403 — code 403
PASS  停用最后一名店长 → 4001 — code 4001
PASS  最后一名店长未被停用且资料未变 — status=1 phone=13800000002
PASS  自建门店唯一店长创建成功 — store=6 id=10
PASS  自建门店唯一店长不可停用 → 4001 — code 4001
PASS  只改姓名不受最后店长规则影响 — code 0
PASS  停用后台状态为「停用」 — statusLabel=停用
PASS  停用后旧令牌 → 401 — HTTP 401
PASS  停用后不能登录 → 4005 — code 4005
PASS  启用后可再次登录 — HTTP 200
PASS  重置密码响应不含明文 — raw 含新密码: false
PASS  重置后旧密码失效 → 4005 — code 4005
PASS  重置后新密码可登录 — HTTP 200
PASS  账号 id 不存在 → 404 — code 404
PASS  4005 三种情况文案一致 — 账号或密码错误 / 账号或密码错误 / 账号或密码错误
PASS  操作日志覆盖五种动作 — 新增账号/修改账号/停用账号/启用账号/重置密码
PASS  操作日志不含明文/哈希 — 无明文、无 $2a$
PASS  口令以 BCrypt 落库 — $2a$10$…
PASS  列表页渲染成功 — 本页 5 行
PASS  新增抽屉打开且标题正确 — 新增员工账号
PASS  空表单提交被校验拦下 — 错误提示 3 条
PASS  编辑时用户名只读 — disabled=true
PASS  停用前有二次确认 — true
PASS  停用最后一名店长被前端明确提示 — 该门店至少需要保留一名启用中的店长，不能停用或降级最后一名店长
PASS  重置密码弹窗打开 — reset-dialog 可见
PASS  admin 菜单与「等级判定」推算一致（DOM = 新规则） — DOM 9 项 / 推算 9 项
PASS  admin 菜单没有任何增量 — 增量=[]
PASS  manager 菜单与「等级判定」推算一致（DOM = 新规则） — DOM 8 项 / 推算 8 项
PASS  店长菜单增量只有「员工账号」一项 — 增量=[员工账号]
PASS  cashier 菜单与「等级判定」推算一致（DOM = 新规则） — DOM 4 项 / 推算 4 项
PASS  cashier 菜单没有任何增量 — 增量=[]
PASS  收银员看不到「员工账号」菜单 — cashier 菜单：分类管理 / 菜品管理 / 订单管理 / 收银台
PASS  店长能看到「员工账号」菜单 — manager 菜单：管理后台 / 桌台管理 / 分类管理 / 菜品管理 / 订单管理 / 员工账号 / 收银台 / 后厨看板
检查项 57 条，失败 0 条
结果 PASS
```

## 4. 浏览器实测（Edge headless + CDP）

```powershell
node docs/evidence/scripts/m02-account-check.mjs
```

截图（`docs/evidence/shots-m02/`，10 张）：

| 文件 | 内容 |
| --- | --- |
| `m02-01-list.png` | 账号列表：门店选择器、筛选栏、列（用户名/姓名/手机/角色/门店/状态/创建时间/操作） |
| `m02-02-create.png` | 新增账号抽屉（用户名、初始密码、姓名、手机号、角色） |
| `m02-03-form-invalid.png` | 空表单提交被前端校验拦下（逐字段错误提示） |
| `m02-04-edit.png` | 编辑抽屉：用户名只读、无密码字段 |
| `m02-05-disable-confirm.png` | 停用二次确认弹窗 |
| `m02-06-last-manager-blocked.png` | 停用 1 号店唯一店长被拒：页面弹出 4001 提示、状态未变（演示账号只读） |
| `m02-07-reset-password.png` | 重置密码弹窗（明文不回显，附「旧令牌不失效」说明） |
| `m02-08-menu-admin.png` | 总部菜单（9 项） |
| `m02-08-menu-manager.png` | 店长菜单（8 项，含员工账号） |
| `m02-08-menu-cashier.png` | 收银员菜单（4 项，无员工账号） |

### 4.1 三角色菜单差异（决策 B 的增量证明）

实测读取侧边栏 DOM，并与「角色等级 ≥ 权限点最小角色」的推算逐项比对；同时用**旧规则**（只看 `/me` 的 permissions 串）
算一遍，比较改动前后差异：

```
admin 菜单（9 项）：管理后台 / 门店管理 / 桌台管理 / 分类管理 / 菜品管理 / 订单管理 / 员工账号 / 收银台 / 后厨看板
manager 菜单（8 项）：管理后台 / 桌台管理 / 分类管理 / 菜品管理 / 订单管理 / 员工账号 / 收银台 / 后厨看板
cashier 菜单（4 项）：分类管理 / 菜品管理 / 订单管理 / 收银台
admin: 旧规则 9 项 → 新规则 9 项，增量=[无]
manager: 旧规则 7 项 → 新规则 8 项，增量=[员工账号]
cashier: 旧规则 4 项 → 新规则 4 项，增量=[无]
```

结论：三种角色的实际菜单都与「等级判定」推算完全一致；与旧规则相比**只有店长多出「员工账号」一项**，
总部与收银员零增量。收银员菜单里确实没有「员工账号」——这正是 `/me` 不含 `account:manage` 但最小角色为 MANAGER 的预期结果。

## 5. 操作日志与口令存储

实测账号的一次完整生命周期在 `operation_log` 里留下 5 类动作，`detail` 只写账号与角色/状态变化：

```
该账号操作日志 5 条：
  新增账号|账号 m02dev_cashier（CASHIER，门店 1）
  修改账号|账号 m02dev_cashier（角色 CASHIER→CASHIER，状态 1→1）
  停用账号|账号 m02dev_cashier（角色 CASHIER→CASHIER，状态 1→0）
  启用账号|账号 m02dev_cashier（角色 CASHIER→CASHIER，状态 0→1）
  重置密码|账号 m02dev_cashier
库内口令前缀: $2a$10$（长度 60）
```

口令以 BCrypt 落库（`$2a$` 前缀、60 字符），响应体、操作日志、控制台都没有明文或哈希。

## 6. dev 现场（本轮产生，未清理）

| 项 | 值 |
| --- | --- |
| 新增账号 | `m02dev_cashier`（1 号店 · 收银员 · 启用）、`m02dev_manager`（1 号店 · 收银员 · 启用）、`m02dev_solomanager`（M02DEV_SOLO 门店 · 店长 · 启用） |
| 新增门店 | `M02DEV_SOLO`（M02 实测专用门店，id=6）——「唯一店长不被误伤」在它上面验，**不动演示门店** |
| 演示账号 | `admin` / `manager01` / `cashier01` / `manager02` / `manager_off` 全程只读，状态与密码均未改动 |
| 关于 manager01.phone | 复核发现上一轮实测曾把 `manager01.phone` 清空（16:36:41）；**已恢复为 `13800000002`**（与 `sql/init_data.sql` 一致），脚本现在还会断言它没被改动 |
| 说明 | 脚本每次重跑会先删掉 `m02dev_` 前缀账号再重建，门店按编码复用，不会越积越多 |

## 7. 未覆盖 / 已知限制

- **并发停用**：回归防线是走真实 endpoint 的 `concurrentDisableKeepsAtLeastOneManager`（恰好一个成功、另一个 4001、
  两者都在 10 秒内返回）；变异验证（把守卫改回 EXISTS）下它拿到 `[0, 5000]`（死锁），所以能防回归。
  双连接用例 `lastManagerGuardRejectsSecondAfterFirstCommits` 只锁定修复后的语义，不承担回归防线职责。
- **`@Validated` 缺失导致 @Min/@Max 不生效**是全局既有问题：`DishController` 的菜品列表 `pageSize=1000` 仍会被静默接受
  （登记在 `docs/diagrams/README.md` 5.4）。本轮账号列表用服务层 `assertPage` 校验，未波及。
- 前端没有单元测试框架，菜单判定与表单校验只由 CDP 实测覆盖。
- **重置密码不会让旧令牌失效**（JWT 无状态、12 小时）；角色被停用时持有中的令牌下一次请求返回 **4005（不是 401）**，属既有口径。
- 角色增删改、账号删除、跨店转移、登录失败锁定、自助改密、令牌版本号按范围都不做。

## 8. 改动清单（含复核修正）

后端新增：`controller/AccountController`、`service/AccountService`、`dto/AccountVO`、`dto/AccountCreateRequest`、
`dto/AccountUpdateRequest`、`dto/ResetPasswordRequest`、`src/test/java/com/catering/AccountManagementTest`。

后端改动：`security/PermissionCode`（新增 `ACCOUNT_MANAGE_CODE` 常量，未新增权限码）、
`service/OperationLogService`（新增 `OBJECT_USER` 常量）、
`service/UserService`（4005 四种原因统一文案 + 真实原因 log.warn）。

复核修正（本轮）：`service/AccountService`（守卫改 `SELECT … FOR UPDATE` 先锁后判，类注释同步）、
`dto/AccountCreateRequest`（删除从未被读取的 `storeId` 字段，注释改为「门店走 query 参数」）、
`AccountManagementTest`（+1 双连接用例；4005 用例扩到四种原因）。

前端新增：`src/views/admin/AccountList.vue`、`src/api/account.ts`、`src/constants/roles.ts`。
前端改动：`src/auth/perms.ts`（角色等级与最小角色辅助函数）、`src/stores/user.ts`（新增 `roleLevel` 与 `can()`）、
`src/router/menus.ts`（可见性改按等级判定 + 新增员工账号菜单）、`src/router/index.ts`（新增 `/admin/accounts`）。
复核修正（本轮）：`src/api/account.ts`（`storeId=0` 是合法值，判断改 `storeId !== undefined`）。

复核修正（第二轮）：`AccountManagementTest`（双连接用例改名 + javadoc 写明「不是回归防线」；
端到端并发用例的断言由「成功数 ≤ 1」改为「恰好一个 0、一个 4001，且 `future.get(10s)` 内返回」）、
README 7.17.4（补锁的实际范围）、`docs/diagrams/README.md` 5.5（登记死锁/锁等待的专门异常分支待后续轮次处理）。
未改动：`sql/schema.sql`、I-06/I-07/I-08/I-09 已冻结契约、`PUBLIC_ENDPOINTS`、`frontend-customer` 轮询。
