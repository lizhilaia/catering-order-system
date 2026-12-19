<script setup lang="ts">
/**
 * 桌台二维码弹窗：把后端返回的桌码内容渲染成真正的二维码图片（下载 PNG / 复制链接）。
 *
 * 二维码内容用 `tableQrH5Url()` 拼成顾客端 H5 完整链接，手机相机或微信扫一扫可直接打开点餐页；
 * 签名不含时间戳，二维码永久有效（删除桌台或更换 QR_SIGN_SECRET 才会失效）。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import * as QRCode from 'qrcode'
import type { TableVO } from '@/api/store'
import { tableQrH5Url } from '@/utils/tableQr'

const props = defineProps<{
  modelValue: boolean
  table: TableVO | null
  storeName?: string
}>()

const emit = defineEmits<{ (event: 'update:modelValue', value: boolean): void }>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value)
})

const qrDataUrl = ref('')
const generating = ref(false)
const qrUrl = computed(() => tableQrH5Url(props.table?.qrCode))

async function generate() {
  const url = qrUrl.value
  qrDataUrl.value = ''
  if (!url) return
  generating.value = true
  try {
    qrDataUrl.value = await QRCode.toDataURL(url, {
      width: 480,
      margin: 2,
      errorCorrectionLevel: 'M'
    })
  } catch {
    ElMessage.error('二维码生成失败，请重试')
  } finally {
    generating.value = false
  }
}

watch(
  () => [props.modelValue, props.table?.qrCode] as const,
  ([open]) => {
    if (open) {
      void generate()
    }
  },
  { immediate: true }
)

function download() {
  if (!qrDataUrl.value || !props.table) return
  const link = document.createElement('a')
  link.href = qrDataUrl.value
  link.download = `桌台${props.table.tableNo}-二维码.png`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
}

async function copyUrl() {
  if (!qrUrl.value) return
  try {
    await navigator.clipboard.writeText(qrUrl.value)
    ElMessage.success('已复制扫码链接')
  } catch {
    ElMessage.error('复制失败，请手动选中链接复制')
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="table ? `桌台 ${table.tableNo} · 二维码` : '桌台二维码'"
    width="460px"
    data-testid="table-qr-dialog"
  >
    <div v-if="table" class="qr-card">
      <div class="qr-store">{{ storeName || `门店 #${table.storeId}` }}</div>
      <div class="qr-meta">
        <span class="qr-table">{{ table.tableNo }}</span>
        <span v-if="table.area" class="qr-area">{{ table.area }}</span>
      </div>
      <div class="qr-box">
        <img
          v-if="qrDataUrl"
          :src="qrDataUrl"
          :alt="`桌台 ${table.tableNo} 扫码点餐二维码`"
          class="qr-img"
          data-testid="table-qr-img"
        />
        <div v-else-if="generating || qrUrl" class="qr-placeholder">正在生成二维码…</div>
        <div v-else class="qr-placeholder qr-error">二维码内容异常，无法生成二维码</div>
      </div>
      <p class="qr-hint">扫码点餐 · 手机相机或微信扫一扫</p>
      <div v-if="qrUrl" class="qr-link-row">
        <span class="qr-link-label">扫码链接</span>
        <code class="qr-link" data-testid="table-qr-url" @click="copyUrl">{{ qrUrl }}</code>
      </div>
      <p class="qr-note">
        二维码永久有效（签名不含时效）；删除桌台后旧码失效，更换 QR_SIGN_SECRET 会使全部旧码失效。
      </p>
    </div>
    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button v-if="qrUrl" data-testid="table-qr-copy" @click="copyUrl">复制链接</el-button>
      <el-button type="primary" :disabled="!qrDataUrl" data-testid="table-qr-download" @click="download">
        下载 PNG
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.qr-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-3);
}

.qr-store {
  font-size: var(--text-md);
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.qr-meta {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.qr-table {
  padding: 2px 10px;
  border-radius: var(--radius-pill);
  background: var(--brand-50);
  color: var(--brand-600);
  font-size: var(--text-sm);
  font-weight: 600;
}

.qr-area {
  font-size: var(--text-sm);
  color: var(--el-text-color-secondary);
}

.qr-box {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 260px;
  height: 260px;
  padding: var(--space-3);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: #fff;
  box-shadow: var(--shadow-sm);
}

.qr-img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.qr-placeholder {
  font-size: var(--text-sm);
  color: var(--el-text-color-secondary);
  text-align: center;
}

.qr-error {
  color: var(--status-danger-fg);
}

.qr-hint {
  margin: 0;
  font-size: var(--text-base);
  color: var(--el-text-color-regular);
}

.qr-link-row {
  display: flex;
  align-items: flex-start;
  gap: var(--space-2);
  width: 100%;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
}

.qr-link-label {
  flex: none;
  font-size: var(--text-xs);
  color: var(--el-text-color-secondary);
  line-height: 18px;
}

.qr-link {
  flex: 1;
  font-size: var(--text-xs);
  line-height: 18px;
  color: var(--el-text-color-regular);
  word-break: break-all;
  cursor: pointer;
}

.qr-note {
  margin: 0;
  font-size: var(--text-xs);
  line-height: 1.6;
  color: var(--el-text-color-placeholder);
}
</style>