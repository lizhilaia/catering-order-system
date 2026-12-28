import type { Component } from 'vue'
import {
  Avatar,
  Bowl,
  ChatDotRound,
  CollectionTag,
  DataAnalysis,
  Dish,
  Grid,
  HomeFilled,
  Money,
  Shop,
  Tickets,
  User
} from '@element-plus/icons-vue'
import type { AuthUser } from '@/api/http'
import { PERMISSIONS, ROLE_CODES, minRoleLevelOf, roleLevelOf } from '@/auth/perms'

export type MenuGroup = 'admin' | 'pos' | 'kds'

export interface MenuNode {
  path: string
  title: string
  /** 任一满足即可显示；为空表示登录即显示 */
  permissions: string[]
  /** 侧栏分组：管理 / 收银 / 后厨 */
  group: MenuGroup
  /** 侧栏图标（@element-plus/icons-vue 组件） */
  icon: Component
  /** 对这些角色隐藏：权限满足也不展示，路由守卫与快捷入口同口径 */
  hiddenForRoles?: string[]
}

/** 分组标题与顺序：侧栏按这个顺序渲染 */
export const MENU_GROUPS: { key: MenuGroup; title: string }[] = [
  { key: 'admin', title: '管理' },
  { key: 'pos', title: '收银' },
  { key: 'kds', title: '后厨' }
]

/**
 * 菜单配置只绑定已存在的路由，按 /api/auth/me 返回的 permissions 过滤。
 * 权限码统一取自 @/auth/perms，不写死字符串。
 */
export const menuCatalog: MenuNode[] = [
  {
    path: '/admin',
    title: '管理后台',
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.STORE_MANAGE, PERMISSIONS.REPORT_VIEW],
    group: 'admin',
    icon: HomeFilled
  },
  {
    path: '/admin/stores',
    title: '门店管理',
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.STORE_MANAGE],
    group: 'admin',
    icon: Shop
  },
  {
    path: '/admin/tables',
    title: '桌台管理',
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.TABLE_MANAGE],
    // 桌台管理交给各门店店长（门店账号）；总部管理员后台不展示
    hiddenForRoles: [ROLE_CODES.HQ_ADMIN],
    group: 'admin',
    icon: Grid
  },
  {
    path: '/admin/dish-categories',
    title: '分类管理',
    // 菜单可见性改用 dish:manage（最小角色 MANAGER）：收银员侧栏不再出现分类/菜品管理；
    // 后端 dish:view 仍对 CASHIER 开放（POS 开单读菜品需要），收口只发生在菜单层。
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.DISH_MANAGE],
    group: 'admin',
    icon: CollectionTag
  },
  {
    path: '/admin/dishes',
    title: '菜品管理',
    // 同分类管理：收银员不可见；店长/总部仍可见。
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.DISH_MANAGE],
    group: 'admin',
    icon: Dish
  },
  {
    path: '/admin/orders',
    title: '订单管理',
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.ORDER_VIEW],
    group: 'admin',
    icon: Tickets
  },
  {
    path: '/admin/accounts',
    title: '员工账号',
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.ACCOUNT_MANAGE],
    group: 'admin',
    icon: User
  },
  {
    path: '/admin/members',
    title: '会员管理',
    // 会员管理按门店隔离，最小角色 MANAGER（member:view）；收银员不可见（与 I-22 收银菜单收口一致）
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.MEMBER_VIEW],
    group: 'admin',
    icon: Avatar
  },
  {
    path: '/admin/reports',
    title: '统计报表',
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.REPORT_VIEW],
    group: 'admin',
    icon: DataAnalysis
  },
  {
    path: '/admin/reviews',
    title: '评价管理',
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.REVIEW_VIEW],
    // 评价管理交给各门店店长（review:view 最小角色 MANAGER）；总部管理员后台不展示
    hiddenForRoles: [ROLE_CODES.HQ_ADMIN],
    group: 'admin',
    icon: ChatDotRound
  },
  {
    path: '/pos',
    title: '收银台',
    permissions: [
      PERMISSIONS.ADMIN_ALL,
      PERMISSIONS.TABLE_MANAGE,
      PERMISSIONS.TABLE_OPEN,
      PERMISSIONS.ORDER_CREATE
    ],
    // 收银台是门店一线操作屏，总部管理员只看管理端
    hiddenForRoles: [ROLE_CODES.HQ_ADMIN],
    group: 'pos',
    icon: Money
  },
  {
    path: '/kds',
    title: '后厨看板',
    permissions: [PERMISSIONS.ADMIN_ALL, PERMISSIONS.KDS_VIEW],
    // 后厨看板是门店一线操作屏，总部管理员只看管理端
    hiddenForRoles: [ROLE_CODES.HQ_ADMIN],
    group: 'kds',
    icon: Bowl
  }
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

/**
 * 用户可访问的菜单：按权限点的等级口径过滤。
 * 总部管理员额外排除 hiddenForRoles 标注的项（收银台、后厨看板只给门店一线角色；
 * 桌台管理、评价管理交给各门店店长负责，总部后台不展示入口）。
 */
export function menusFor(user: AuthUser | null): MenuNode[] {
  if (!user) return []
  return menuCatalog.filter((node) => {
    if (node.hiddenForRoles?.includes(user.roleCode)) return false
    return node.permissions.length === 0 || node.permissions.some((p) => visible(user, p))
  })
}

/**
 * 按 MENU_GROUPS 顺序分组，空分组不返回（收银员看不到「管理」组时不留空标题）。
 */
export function groupedMenus(nodes: MenuNode[]): { key: MenuGroup; title: string; items: MenuNode[] }[] {
  return MENU_GROUPS.map((group) => ({
    key: group.key,
    title: group.title,
    items: nodes.filter((node) => node.group === group.key)
  })).filter((group) => group.items.length > 0)
}
