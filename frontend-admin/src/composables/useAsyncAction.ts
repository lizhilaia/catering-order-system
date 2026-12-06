import { ref } from 'vue'
import { ApiError } from '@/api/http'
import { messageOf } from '@/utils/format'

/** run() 的可选行为开关，默认值即「无守卫、不写控制台」。 */
export interface AsyncActionOptions {
  /**
   * 并发守卫：已有动作在执行时直接返回 null（不重复发请求）。
   * posOrder 的开单/结算需要该行为，其它 store 不需要。
   */
  guard?: boolean
  /** 失败时写 console.warn 的前缀（如 '[pos]'）；不传则不写。 */
  logPrefix?: string
}

/**
 * 异步动作的通用状态机：busy / opError / notice。
 *
 * <p>等价于各 store 原先各自实现的 withBusy + fail + messageOf 组合，
 * 统一后错误文案口径一致（ApiError 取 message，其余 `${前缀}：${原始信息}`），
 * 并且失败一定落到 opError，不会只留控制台痕迹。
 *
 * <p>注意 {@link fail} 用于「先置提示、再回滚」的场景（如 POS 桌台动作失败后整表重拉）：
 * run() 会在动作开始前清空 opError，而 fail() 不清，调用方自行决定何时清。
 */
export function useAsyncAction() {
  const busy = ref(false)
  const opError = ref('')
  const notice = ref('')

  /**
   * 执行一个异步动作。
   * @returns 动作结果；守卫命中或失败时返回 null（调用方据此判断是否需要刷新/回滚）。
   */
  async function run<T>(
    action: () => Promise<T>,
    prefix: string,
    options: AsyncActionOptions = {}
  ): Promise<T | null> {
    if (options.guard && busy.value) {
      return null
    }
    busy.value = true
    opError.value = ''
    try {
      return await action()
    } catch (error) {
      applyError(prefix, error, options.logPrefix)
      return null
    } finally {
      busy.value = false
    }
  }

  /** 动作失败时先置错误提示（不改变 busy），供调用方随后回滚数据。 */
  function fail(prefix: string, error: unknown, logPrefix?: string): void {
    applyError(prefix, error, logPrefix)
  }

  function applyError(prefix: string, error: unknown, logPrefix?: string): void {
    opError.value = error instanceof ApiError ? error.message : `${prefix}：${messageOf(error)}`
    if (logPrefix) {
      console.warn(`${logPrefix} ${prefix}`, messageOf(error))
    }
  }

  function clearError(): void {
    opError.value = ''
  }

  function clearNotice(): void {
    notice.value = ''
  }

  return { busy, opError, notice, run, fail, clearError, clearNotice }
}