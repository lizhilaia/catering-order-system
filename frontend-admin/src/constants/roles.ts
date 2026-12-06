/**
 * 角色编码与中文名（M-02）。
 *
 * 取值与后端 {@code LoginUser.ROLE_*}、{@code sys_role.role_code}、{@code sys_role.role_name} 一致，
 * 页面与下拉只引用这里的常量，不出现裸字符串。
 *
 * 账号管理只允许创建/调整 MANAGER 与 CASHIER：HQ_ADMIN 账号不能通过接口产生或变更
 * （后端 AccountService 会 403），所以 {@link ASSIGNABLE_ROLES} 只有两项。
 */
export const ROLES = {
  HQ_ADMIN: 'HQ_ADMIN',
  MANAGER: 'MANAGER',
  CASHIER: 'CASHIER'
} as const

export type RoleCode = (typeof ROLES)[keyof typeof ROLES]

export interface RoleOption {
  value: RoleCode
  label: string
  /** 是否允许在「新增 / 修改」里被选中。 */
  assignable: boolean
}

/** 可被分配的角色：后端 assertRoleAssignable 的白名单，两处必须一致。 */
export const ASSIGNABLE_ROLES: RoleOption[] = [
  { value: ROLES.MANAGER, label: '店长', assignable: true },
  { value: ROLES.CASHIER, label: '收银员', assignable: true }
]

/** 全部角色（含总部管理员），仅用于展示与筛选。 */
export const ALL_ROLES: RoleOption[] = [
  { value: ROLES.HQ_ADMIN, label: '总部管理员', assignable: false },
  ...ASSIGNABLE_ROLES
]

/** 角色编码 → 中文名；未知编码原样返回，不吞掉信息。 */
export function roleLabelOf(code: string): string {
  return ALL_ROLES.find((role) => role.value === code)?.label ?? code
}

/** 账号状态：1 启用 0 停用（与 sys_user.status 列注释一致）。 */
export const ACCOUNT_STATUS = {
  ENABLED: 1,
  DISABLED: 0
} as const