/**
 * 权限点清单（前端），与后端 PermissionCode 枚举一一对应。
 * 任何菜单、按钮、守卫都只引用这里的常量，不得写死权限码字符串。
 *
 * 字段含义：
 *   - admin  后台管理端
 *   - pos    收银端
 *   - kds    后厨端
 *   - customer 顾客端（顾客不走账号登录，保留以备将来）
 *
 * 角色等级递增：CASHIER(1) < MANAGER(2) < HQ_ADMIN(3)。前端只做展示控制，
 * 服务端按权限点的最小角色独立判定，二者取值必须一致。
 */
export type PermissionEnd = 'admin' | 'pos' | 'kds' | 'customer'
export type MinRole = 'CASHIER' | 'MANAGER' | 'HQ_ADMIN'

export interface PermissionMeta {
  code: string
  label: string
  end: PermissionEnd
  minRole: MinRole
}

export const PERMISSIONS = {
  ADMIN_ALL: 'admin:*',
  STORE_VIEW: 'store:view',
  STORE_MANAGE: 'store:manage',
  TABLE_MANAGE: 'table:manage',
  DISH_VIEW: 'dish:view',
  DISH_MANAGE: 'dish:manage',
  DISH_TEMPLATE: 'dish:template',
  REVIEW_VIEW: 'review:view',
  MEMBER_VIEW: 'member:view',
  MEMBER_MANAGE: 'member:manage',
  ACCOUNT_MANAGE: 'account:manage',
  REPORT_VIEW: 'report:view',
  ORDER_VIEW: 'order:view',
  TABLE_OPEN: 'table:open',
  ORDER_CREATE: 'order:create',
  ORDER_SETTLE: 'order:settle',
  REFUND_APPLY: 'refund:apply',
  REFUND_AUDIT: 'refund:audit',
  KDS_VIEW: 'kds:view'
} as const

export type PermissionKey = keyof typeof PERMISSIONS
export type PermissionCode = (typeof PERMISSIONS)[PermissionKey]

/** 权限点元信息清单，与后端枚举保持一致，供按钮/表格展示与校验使用。 */
export const PERMISSION_LIST: PermissionMeta[] = [
  { code: PERMISSIONS.ADMIN_ALL, label: '全部权限', end: 'admin', minRole: 'HQ_ADMIN' },
  { code: PERMISSIONS.STORE_VIEW, label: '门店查看', end: 'admin', minRole: 'MANAGER' },
  { code: PERMISSIONS.STORE_MANAGE, label: '门店维护', end: 'admin', minRole: 'HQ_ADMIN' },
  { code: PERMISSIONS.TABLE_MANAGE, label: '桌台维护', end: 'admin', minRole: 'MANAGER' },
  { code: PERMISSIONS.DISH_VIEW, label: '菜品查看', end: 'admin', minRole: 'CASHIER' },
  { code: PERMISSIONS.DISH_MANAGE, label: '菜品与规格维护', end: 'admin', minRole: 'MANAGER' },
  { code: PERMISSIONS.DISH_TEMPLATE, label: '总部菜库模板', end: 'admin', minRole: 'HQ_ADMIN' },
  { code: PERMISSIONS.REVIEW_VIEW, label: '评价管理', end: 'admin', minRole: 'MANAGER' },
  { code: PERMISSIONS.MEMBER_VIEW, label: '会员查看', end: 'admin', minRole: 'MANAGER' },
  { code: PERMISSIONS.MEMBER_MANAGE, label: '会员维护', end: 'admin', minRole: 'MANAGER' },
  { code: PERMISSIONS.ACCOUNT_MANAGE, label: '员工账号维护', end: 'admin', minRole: 'MANAGER' },
  { code: PERMISSIONS.REPORT_VIEW, label: '统计报表', end: 'admin', minRole: 'MANAGER' },
  { code: PERMISSIONS.ORDER_VIEW, label: '订单查询', end: 'admin', minRole: 'CASHIER' },
  { code: PERMISSIONS.TABLE_OPEN, label: '开台清台', end: 'pos', minRole: 'CASHIER' },
  { code: PERMISSIONS.ORDER_CREATE, label: '前台开单', end: 'pos', minRole: 'CASHIER' },
  { code: PERMISSIONS.ORDER_SETTLE, label: '结算收款', end: 'pos', minRole: 'CASHIER' },
  { code: PERMISSIONS.REFUND_APPLY, label: '发起退款', end: 'pos', minRole: 'CASHIER' },
  { code: PERMISSIONS.REFUND_AUDIT, label: '退款审核', end: 'pos', minRole: 'MANAGER' },
  { code: PERMISSIONS.KDS_VIEW, label: '后厨看板', end: 'kds', minRole: 'MANAGER' }
]

/** 角色编码常量，与后端 LoginUser.ROLE_* 一致；页面判断角色时用这里，不写死字符串。 */
export const ROLE_CODES = {
  CASHIER: 'CASHIER',
  MANAGER: 'MANAGER',
  HQ_ADMIN: 'HQ_ADMIN'
} as const

/** 角色等级，与后端 PermissionCode.Role.level() 一致：CASHIER(1) < MANAGER(2) < HQ_ADMIN(3)。 */
export const ROLE_LEVEL: Record<MinRole, number> = {
  CASHIER: 1,
  MANAGER: 2,
  HQ_ADMIN: 3
}

/** 角色编码 → 等级。未知编码按 0 处理（什么都看不到），不抛错。 */
export function roleLevelOf(roleCode: string | null | undefined): number {
  if (!roleCode) return 0
  return ROLE_LEVEL[roleCode as MinRole] ?? 0
}

/** 权限码 → 最小角色等级。清单外的码返回 Infinity，确保不会被「等级足够」误放行。 */
export function minRoleLevelOf(permission: string): number {
  const meta = PERMISSION_LIST.find((item) => item.code === permission)
  return meta ? ROLE_LEVEL[meta.minRole] : Number.POSITIVE_INFINITY
}