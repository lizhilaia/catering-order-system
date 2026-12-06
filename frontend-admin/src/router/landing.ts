/**
 * 登录落地页：按角色显式配置默认路由，不用「第一个可访问菜单」的顺序推导。
 * 菜单排序或可见性一旦调整，推导式落地页会在不知不觉中改变跳转目标；显式配置可避免这一点。
 * 新增角色时在此追加一行即可。
 */
export const DEFAULT_ROUTE_BY_ROLE: Record<string, string> = {
  HQ_ADMIN: '/admin',
  MANAGER: '/admin',
  CASHIER: '/pos'
}

/** 未知角色的兜底落地页。 */
export const FALLBACK_ROUTE = '/login'

export function landingPathForRole(roleCode: string | undefined | null): string {
  if (!roleCode) return FALLBACK_ROUTE
  return DEFAULT_ROUTE_BY_ROLE[roleCode] ?? FALLBACK_ROUTE
}