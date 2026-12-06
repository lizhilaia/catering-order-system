<template>
  <view class="page">
    <view class="hero">
      <view class="title">扫码点餐</view>
      <view class="subtitle">请扫描桌面二维码进入点餐</view>
    </view>

    <view v-if="errorMessage" class="error">{{ errorMessage }}</view>
    <view v-if="loading" class="loading">正在进入…</view>

    <button class="primary" :disabled="loading" @tap="scan">扫一扫</button>

    <view class="manual">
      <view class="manual-label">或粘贴桌码内容</view>
      <input
        v-model="manualInput"
        class="manual-input"
        placeholder="pages/menu?storeId=1&tableId=1&sig=..."
        :adjust-position="false"
      />
      <button class="ghost" :disabled="loading || !manualInput" @tap="submitManual">进入点餐页</button>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { exchangeToken, type ScanParams } from '../../api/request'
import { useTable } from '../../stores/table'

const loading = ref(false)
const errorMessage = ref('')
const manualInput = ref('')

const { setTable } = useTable()

onLoad((query) => {
  // 二维码内容为相对路径 pages/menu?storeId=&tableId=&sig=；被直接打开到首页时也接受同样参数
  if (query && query.storeId && query.tableId) {
    enter({ storeId: Number(query.storeId), tableId: Number(query.tableId), sig: String(query.sig || '') })
  }
})

function scan() {
  // #ifdef H5
  // H5 无相机扫码能力，直接引导到手动输入；真机与小程序走 uni.scanCode
  uni.showToast({ title: 'H5 请粘贴桌码内容', icon: 'none' })
  // #endif
  // #ifndef H5
  uni.scanCode({
    onlyFromCamera: false,
    success: (res) => {
      const params = parseQrContent(res.result)
      if (!params) {
        errorMessage.value = '未识别到桌码，请扫描桌面上的二维码'
        return
      }
      enter(params)
    },
    fail: () => {
      errorMessage.value = '扫码未完成，可重试或粘贴桌码内容'
    }
  })
  // #endif
}

function submitManual() {
  const params = parseQrContent(manualInput.value)
  if (!params) {
    errorMessage.value = '桌码内容不完整，应包含 storeId、tableId 与 sig'
    return
  }
  enter(params)
}

/**
 * 解析二维码内容。只取相对路径里的三个参数，域名/协议一概忽略；
 * sig 原样传回服务端做 HMAC 比对——前端不做校验，也拿不到密钥。
 */
function parseQrContent(content: string): ScanParams | null {
  if (!content) return null
  const queryIndex = content.indexOf('?')
  if (queryIndex < 0) return null
  const query = content.substring(queryIndex + 1).split('#')[0]
  const map: Record<string, string> = {}
  query.split('&').forEach((pair) => {
    const [key, value] = pair.split('=')
    if (key) map[key] = decodeURIComponent(value || '')
  })
  if (!map.storeId || !map.tableId || !map.sig) {
    return null
  }
  return { storeId: Number(map.storeId), tableId: Number(map.tableId), sig: map.sig }
}

/** 换令牌成功即进入点餐页；失败展示服务端原话（4001 / 4002 都是可直接读的提示）。 */
async function enter(params: ScanParams) {
  errorMessage.value = ''
  loading.value = true
  try {
    const context = await exchangeToken(params)
    setTable(context)
    uni.redirectTo({ url: '/pages/menu/menu' })
  } catch (e) {
    const error = e as { message?: string }
    errorMessage.value = error.message || '二维码无效或已失效'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  padding: 120rpx 48rpx 48rpx;
  box-sizing: border-box;
  background: linear-gradient(180deg, #fff6f0 0%, #f7f7f7 42%);
  display: flex;
  flex-direction: column;
  align-items: center;
}
.hero {
  text-align: center;
  margin-bottom: 72rpx;
}
.title {
  font-size: 46rpx;
  font-weight: 700;
  color: #1a1a1a;
}
.subtitle {
  margin-top: 16rpx;
  font-size: 26rpx;
  color: #888888;
}
.error {
  width: 100%;
  margin-bottom: 28rpx;
  padding: 20rpx 24rpx;
  border-radius: 12rpx;
  background: #fff2f0;
  color: #d4380d;
  font-size: 26rpx;
}
.loading {
  margin-bottom: 20rpx;
  color: #888888;
  font-size: 26rpx;
}
.primary {
  width: 100%;
  height: 92rpx;
  line-height: 92rpx;
  border-radius: 46rpx;
  font-size: 30rpx;
  background: #ff6b35;
  color: #ffffff;
  border: none;
}
.primary[disabled] {
  background: #f0b8a0;
}
.manual {
  width: 100%;
  margin-top: 48rpx;
  padding-top: 40rpx;
  border-top: 1rpx solid #ececec;
}
.manual-label {
  font-size: 24rpx;
  color: #999999;
  margin-bottom: 16rpx;
}
.manual-input {
  width: 100%;
  height: 84rpx;
  padding: 0 24rpx;
  box-sizing: border-box;
  background: #ffffff;
  border: 1rpx solid #e0e0e0;
  border-radius: 12rpx;
  font-size: 24rpx;
}
.ghost {
  width: 100%;
  height: 92rpx;
  line-height: 92rpx;
  margin-top: 24rpx;
  border-radius: 46rpx;
  font-size: 30rpx;
  background: #ffffff;
  color: #1a1a1a;
  border: 1rpx solid #e0e0e0;
}
</style>