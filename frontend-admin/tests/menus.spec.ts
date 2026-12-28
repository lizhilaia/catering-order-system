import { describe, expect, it } from 'vitest'
import type { AuthUser } from '@/api/http'
import { PERMISSIONS, ROLE_CODES } from '@/auth/perms'
import { menusFor } from '@/router/menus'

/**
 * 侧栏菜单可见性契约（I-22）。
 *
 * 只构造 AuthUser 的最小字段（roleCode + permissions），用类型断言给到 menusFor；
 * 不 mock 接口。判权口径与线上一致：权限串显式命中（含 admin:* 通配）或角色等级 ≥ 权限点最小角色。
 */
const userOf = (roleCode: string, permissions: string[] = []): AuthUser =>
  ({ roleCode, permissions }) as AuthUser

const titles = (user: AuthUser): string[] => menusFor(user).map((menu) => menu.title)

describe('router/menus 角色可见性', () => {
  it('CASHIER 只有 收银台 + 订单管理（分类管理/菜品管理已收口）', () => {
    const visible = titles(userOf(ROLE_CODES.CASHIER))
    expect(visible).toEqual(['订单管理', '收银台'])
    for (const hidden of ['门店管理', '桌台管理', '分类管理', '菜品管理', '员工账号', '会员管理', '统计报表', '评价管理', '后厨看板', '管理后台']) {
      expect(visible).not.toContain(hidden)
    }
  })

  it('MANAGER 可见门店后台菜单（含分类/菜品管理），但不可见门店管理', () => {
    const visible = titles(userOf(ROLE_CODES.MANAGER))
    expect(visible).toEqual([
      '管理后台',
      '桌台管理',
      '分类管理',
      '菜品管理',
      '订单管理',
      '员工账号',
      '会员管理',
      '统计报表',
      '评价管理',
      '收银台',
      '后厨看板'
    ])
    expect(visible).not.toContain('门店管理')
  })

  it('HQ_ADMIN 可见管理端（不含桌台/评价/收银台/后厨，隐藏项对总部不展示）', () => {
    const visible = titles(userOf(ROLE_CODES.HQ_ADMIN, [PERMISSIONS.ADMIN_ALL]))
    expect(visible).toEqual([
      '管理后台',
      '门店管理',
      '分类管理',
      '菜品管理',
      '订单管理',
      '员工账号',
      '会员管理',
      '统计报表'
    ])
    for (const hidden of ['桌台管理', '评价管理', '收银台', '后厨看板']) {
      expect(visible).not.toContain(hidden)
    }
  })
})