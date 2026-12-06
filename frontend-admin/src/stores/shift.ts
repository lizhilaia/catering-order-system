import { ref } from 'vue'
import { defineStore } from 'pinia'
import { shiftApi, type ShiftReport } from '@/api/shift'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { messageOf } from '@/utils/format'

/**
 * POS 交班 store（I-14）。
 *
 * 汇总、按支付方式分类与核对结果全部来自服务端；前端只渲染，不自行求和。
 * 交班后 matched=false 时页面展示差异，但不视为接口失败（服务端只 warn）。
 */
export const useShiftStore = defineStore('shift', () => {
  const report = ref<ShiftReport | null>(null)
  const { busy, opError, notice, run } = useAsyncAction()

  async function load(): Promise<void> {
    await run(async () => {
      report.value = await shiftApi.current()
    }, '加载班次失败')
  }

  async function open(): Promise<void> {
    const info = await run(() => shiftApi.open(), '开班失败')
    if (info) {
      notice.value = `已开班：${info.shiftNo}（${info.startTime}）`
      await load()
    }
  }

  async function close(): Promise<void> {
    const result = await run(() => shiftApi.close(), '交班失败')
    if (result) {
      report.value = result
      notice.value = result.check.matched
        ? `交班完成：${result.shift.shiftNo}，与支付记录核对一致`
        : `交班完成：${result.shift.shiftNo}，核对存在差异（见下方两组数值）`
    }
  }

  async function loadById(shiftId: number): Promise<void> {
    await run(async () => {
      report.value = await shiftApi.byId(shiftId)
    }, '加载报表失败')
  }

  async function printLog(result: string): Promise<void> {
    if (!report.value) {
      return
    }
    try {
      await shiftApi.printLog(report.value.shift.id, result)
    } catch (error) {
      console.warn('[shift] 打印日志上报失败', messageOf(error))
    }
  }


  return { report, busy, opError, notice, load, open, close, loadById, printLog }
})