# 鉴权闸门改造证据（默认拒绝 + 白名单）

日期：2026-12-03　构建：`catering-backend-0.1.0-SNAPSHOT.jar`

## 改造前：PROTECTED_PATHS 逐个登记

```
无令牌 GET /api/unknown/probe  => HTTP 404  code=404    ← 未登记路径被直接放行，鉴权根本没跑
无令牌 GET /api/health         => HTTP 200  code=0      ← 返回体含 service 等系统信息
无令牌 GET /api/auth/me        => HTTP 401  code=401
无令牌 GET /api/not-exist      => HTTP 404  code=404
```

问题：`HandlerInterceptor` 只在请求匹配到控制器后才执行，未登记的路径由 MVC 直接抛 404，
完全跳过鉴权——「漏登记」等于「默认放行」。

## 改造后：默认拒绝 + 白名单（AuthenticationFilter）

```
R1 无令牌 GET /api/unknown/probe        => HTTP 401  code=401  body={"code":401,"message":"未登录或登录已过期","data":null,...}
R2 无令牌 GET /api/health               => HTTP 200  code=0    body={"code":0,"message":"操作成功","data":{"status":"up"},...}
R3 无令牌 GET /api/auth/me              => HTTP 401  code=401
R4 无令牌 GET /api/admin/stores/1       => HTTP 401  code=401
R5 无令牌 GET /api/customer/dish/list   => HTTP 401  code=401
R6 无令牌 POST /api/customer/guest-token=> HTTP 404  code=404  ← 已在白名单，但端点 I-05 才实现
R7 登录 POST /api/auth/login            => HTTP 200
R8 带令牌 GET /api/not-exist            => HTTP 404  code=404  ← 通过闸门后仍是 404，不冲突
```

## 第 3 条要求的三项结论

| 场景 | 改造前 | 改造后 |
| --- | --- | --- |
| 未带令牌访问从未登记的 `/api/unknown/probe` | HTTP 404 | **HTTP 401 + code 401** |
| 无令牌访问 `/api/health` | HTTP 200（含 service） | **HTTP 200 + code 0，body 仅 `{"status":"up"}`** |
| 带令牌访问不存在路径 | HTTP 404 | HTTP 404（保持不变） |

## 登录与越权回归（新构建实测）

```
manager01 登录          => 200
GET /api/auth/me        => 200  role=MANAGER，含 expiresAt
GET /api/admin/stores/1 => 200  一号店（演示店）
GET /api/admin/stores/3 => 403  code=403（跨店）
manager_off 登录        => 400  code=4005（停用账号，口令正确也一样）
```

后端测试：`CateringApplicationTests` 1 + `ErrorContractTest` 9 = **10/10 通过**。
前端 `npm run type-check` 通过。