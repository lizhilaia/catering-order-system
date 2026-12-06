import { describe, expect, it, vi } from 'vitest'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { ApiError } from '@/api/http'

// http.ts 会引入 axios 与 element-plus 的 message，纯逻辑测试不需要真实加载。
vi.mock('@/api/http', () => {
  class MockApiError extends Error {
    code: number
    constructor(code: number, message: string) {
      super(message)
      this.name = 'ApiError'
      this.code = code
    }
  }
  return { ApiError: MockApiError }
})

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

describe('useAsyncAction', () => {
  it('成功：返回结果、busy 复位、清空旧错误', async () => {
    const { busy, opError, run } = useAsyncAction()
    opError.value = '上一次的错误'

    const result = await run(async () => 42, '加载失败')

    expect(result).toBe(42)
    expect(busy.value).toBe(false)
    expect(opError.value).toBe('')
  })

  it('ApiError：错误文案取服务端 message，返回 null', async () => {
    const { opError, run } = useAsyncAction()

    const result = await run(async () => {
      throw new ApiError(4002, '桌台当前为「已下单」，不允许开台')
    }, '开台失败')

    expect(result).toBeNull()
    expect(opError.value).toBe('桌台当前为「已下单」，不允许开台')
  })

  it('普通异常：前缀 + 原始信息', async () => {
    const { opError, run } = useAsyncAction()

    await run(async () => {
      throw new Error('网络断了')
    }, '开台失败')

    expect(opError.value).toBe('开台失败：网络断了')
  })

  it('guard=true：并发只执行一次，第二次直接 null', async () => {
    const { run } = useAsyncAction()
    const action = vi.fn(async () => {
      await sleep(20)
      return 'ok'
    })

    const first = run(action, '提交失败', { guard: true })
    const second = await run(action, '提交失败', { guard: true })
    const firstResult = await first

    expect(second).toBeNull()
    expect(firstResult).toBe('ok')
    expect(action).toHaveBeenCalledTimes(1)
  })

  it('无 guard：并发两次都执行（shift / posRefund 的原语义）', async () => {
    const { run } = useAsyncAction()
    const action = vi.fn(async () => {
      await sleep(10)
      return 'ok'
    })

    await Promise.all([run(action, 'x'), run(action, 'x')])

    expect(action).toHaveBeenCalledTimes(2)
  })

  it('fail：只置错误提示，不改变 busy', async () => {
    const { busy, opError, fail } = useAsyncAction()
    busy.value = true

    fail('回滚失败', new Error('boom'))

    expect(opError.value).toBe('回滚失败：boom')
    expect(busy.value).toBe(true)
  })

  it('logPrefix：失败时写一次 console.warn 且带前缀', async () => {
    const spy = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const { run } = useAsyncAction()

    await run(async () => {
      throw new Error('boom')
    }, '加载失败', { logPrefix: '[pos]' })

    expect(spy).toHaveBeenCalledTimes(1)
    expect(String(spy.mock.calls[0][0])).toContain('[pos]')
    spy.mockRestore()
  })
})