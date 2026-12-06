import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { authApi, tokenStorage, type AuthUser } from '@/api/http'
import { PERMISSIONS, minRoleLevelOf, roleLevelOf } from '@/auth/perms'

/** 总部管理员角色编码，与后端 LoginUser.ROLE_HQ_ADMIN 一致；不出现裸字符串。 */
const ROLE_HQ_ADMIN = 'HQ_ADMIN'

/**
 * 登录态 store。令牌持久化在 localStorage，页面刷新后通过 /me 恢复用户与权限。
 * 权限仅用于前端展示控制，服务端仍按角色编码独立判定。
 */
export const useUserStore = defineStore('user', () => {
  const token = ref(tokenStorage.get())
  const user = ref<AuthUser | null>(null)
  const loaded = ref(false)
  /** 令牌到期时间（服务端毫秒时间戳），用于到期前提示。 */
  const expiresAt = ref(0)

  const isLoggedIn = computed(() => Boolean(token.value))
  const permissions = computed(() => user.value?.permissions ?? [])
  const isHq = computed(() => user.value?.roleCode === ROLE_HQ_ADMIN)
  const displayName = computed(() => user.value?.realName || user.value?.username || '')
  const storeLabel = computed(() => user.value?.storeName || (user.value?.storeId === 0 ? '总部' : ''))
  /** 距离到期不足 30 分钟且已登录时为真，供界面提示续期。 */
  const expiringSoon = computed(
    () => expiresAt.value > 0 && expiresAt.value - Date.now() < 30 * 60 * 1000
  )

  /** 判断是否拥有某权限；支持 admin:* 这类通配。 */
  function hasPermission(permission: string): boolean {
    return permissions.value.some(
      (granted) =>
        granted === permission ||
        granted === PERMISSIONS.ADMIN_ALL ||
        (granted.endsWith(':*') && permission.startsWith(granted.slice(0, -1)))
    )
  }

  /** 当前角色等级，与后端 PermissionCode.Role.level() 同值。 */
  const roleLevel = computed(() => roleLevelOf(user.value?.roleCode))

  /**
   * 可见性判定，与后端判权同口径：权限串里显式有（含 admin:* 通配），或角色等级 ≥ 权限点最小角色。
   *
   * 不依赖 /me 的 permissions 串做唯一依据：那串只用于展示。典型场景是 MANAGER 的
   * sys_role.permission 里没有 account:manage，但该权限点最小角色就是 MANAGER，
   * 所以店长能看到员工账号菜单——预期行为，服务端同样放行。
   */
  function can(permission: string): boolean {
    return hasPermission(permission) || roleLevel.value >= minRoleLevelOf(permission)
  }

  async function login(username: string, password: string) {
    const payload = await authApi.login(username, password)
    token.value = payload.token
    tokenStorage.set(payload.token)
    user.value = payload.user
    expiresAt.value = payload.expiresAt
    loaded.value = true
    return payload.user
  }

  /** 刷新或首次进入时恢复登录态；令牌失效由拦截器统一跳登录页。 */
  async function ensureLoaded() {
    if (loaded.value) return user.value
    if (!token.value) {
      loaded.value = true
      return null
    }
    const me = await authApi.me()
    user.value = me
    expiresAt.value = me.expiresAt
    loaded.value = true
    return user.value
  }

  async function logout() {
    try {
      if (token.value) await authApi.logout()
    } catch {
      // 退出失败也要清理本地状态
    } finally {
      reset()
    }
  }

  function reset() {
    token.value = ''
    user.value = null
    expiresAt.value = 0
    loaded.value = false
    tokenStorage.clear()
  }

  return {
    token,
    user,
    loaded,
    expiresAt,
    isLoggedIn,
    permissions,
    isHq,
    roleLevel,
    displayName,
    storeLabel,
    expiringSoon,
    hasPermission,
    can,
    login,
    ensureLoaded,
    logout,
    reset
  }
})