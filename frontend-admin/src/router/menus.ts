import type { AuthUser } from '@/api/http'
import { PERMISSIONS, minRoleLevelOf, roleLevelOf } from '@/auth/perms'

export interface MenuNode {
  path: string
  title: string
  /** 任一满足即可显示；为空表示登录即显示 */
  permissions: string[]
}

/**
 * 菜单配置只绑定已存在的路由，按 /api/auth/me 返回的 permissions 过滤。
 * 权限码统一取自 @/auth/perms，不写死字符串；具体业务菜单项等 I-03 有页面后再追加。
 */
export const menuCatalog: MenuNode[] = [
  { path: '/admin', title: '管理后台', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.STORE_MANAGE, PERMISSIONS.REPORT_VIEW] },
  { path: '/admin/stores', title: '门店管理', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.STORE_MANAGE] },
  { path: '/admin/tables', title: '桌台管理', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.TABLE_MANAGE] },
  { path: '/admin/dish-categories', title: '分类管理', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.DISH_VIEW] },
  { path: '/admin/dishes', title: '菜品管理', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.DISH_VIEW] },
  { path: '/admin/orders', title: '订单管理', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.ORDER_VIEW] },
  { path: '/admin/accounts', title: '员工账号', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.ACCOUNT_MANAGE] },
  { path: '/admin/reports', title: '统计报表', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.REPORT_VIEW] },
  { path: '/pos', title: '收银台', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.TABLE_MANAGE, PERMISSIONS.TABLE_OPEN, PERMISSIONS.ORDER_CREATE] },
  { path: '/kds', title: '后厨看板', permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.KDS_VIEW] }
]

const exists = (granted: string, permission: string) =>
  granted === permission ||
  granted === '*' ||
  (granted.endsWith(':*') && permission.startsWith(granted.slice(0, -1)))

/**
 * 单个权限点的可见性，与后端判权同口径：
 *   1. permissions 串里显式包含（含 admin:* 通配）；
 *   2. 角色等级 ≥ 该权限点的最小角色。
 *
 * 第 2 条不能省：sys_role.permission 只用于 /me 展示，不是判权依据。
 * 店长 /me 里没有 account:manage，但最小角色就是 MANAGER，所以菜单必须可见。
 */
function visible(user: AuthUser, permission: string): boolean {
  const granted = user.permissions ?? []
  if (granted.some((g) => exists(g, permission))) return true
  return roleLevelOf(user.roleCode) >= minRoleLevelOf(permission)
}

/** 用户可访问的菜单：按权限点的等级口径过滤，总部（admin:*）全部可见。 */
export function menusFor(user: AuthUser | null): MenuNode[] {
  if (!user) return []
  return menuCatalog.filter(
    (node) => node.permissions.length === 0 || node.permissions.some((p) => visible(user, p))
  )
}