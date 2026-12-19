<script setup lang="ts">
import PageShell from '@/components/PageShell.vue'
import TableQrDialog from '@/components/TableQrDialog.vue'
import { Grid } from '@element-plus/icons-vue'

import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import type { FormInstance, FormRules } from 'element-plus'
import { storeApi, tableApi, type StoreVO, type TableSavePayload, type TableVO } from '@/api/store'
import { useUserStore } from '@/stores/user'
import { PERMISSIONS } from '@/auth/perms'
import { TABLE_STATUS_LIST, tableStatusMeta } from '@/constants/tableStatus'

const userStore = useUserStore()
const canSwitchStore = computed(() => userStore.isHq)
const canManageTable = computed(() => userStore.can(PERMISSIONS.TABLE_MANAGE))

const loading = ref(false)
const stores = ref<StoreVO[]>([])
const activeStoreId = ref<number | null>(null)
const tables = ref<TableVO[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(20)

const dialogVisible = ref(false)
const dialogTitle = ref('新增桌台')
const editingId = ref<number | null>(null)
const qrVisible = ref(false)
const qrTable = ref<TableVO | null>(null)
const qrStoreName = computed(
  () => stores.value.find((store) => store.id === qrTable.value?.storeId)?.storeName ?? ''
)
const formRef = ref<FormInstance>()
const form = reactive<TableSavePayload>({ tableNo: '', area: '大厅', seats: 4 })

const rules: FormRules = {
  tableNo: [
    { required: true, message: '请输入桌号', trigger: 'blur' },
    { pattern: /^[A-Za-z0-9-]{1,16}$/, message: '1-16 位字母、数字或中划线', trigger: 'blur' }
  ],
  seats: [{ required: true, message: '请输入容纳人数', trigger: 'blur' }]
}

async function loadStores() {
  const data = await storeApi.page(1, 200)
  stores.value = data.list
  if (!activeStoreId.value && data.list.length > 0) {
    activeStoreId.value = data.list[0].id
  }
}

async function loadTables() {
  loading.value = true
  try {
    const data = await tableApi.page({
      storeId: canSwitchStore.value ? activeStoreId.value ?? undefined : undefined,
      pageNum: pageNum.value,
      pageSize: pageSize.value
    })
    tables.value = data.list
    total.value = data.total
  } finally {
    loading.value = false
  }
}

function openCreate() {
  dialogTitle.value = '新增桌台'
  editingId.value = null
  Object.assign(form, { tableNo: '', area: '大厅', seats: 4 })
  dialogVisible.value = true
}

function openEdit(row: TableVO) {
  dialogTitle.value = '修改桌台'
  editingId.value = row.id
  Object.assign(form, { tableNo: row.tableNo, area: row.area, seats: row.seats })
  dialogVisible.value = true
}

function targetStoreId(): number {
  if (canSwitchStore.value) return activeStoreId.value as number
  return userStore.user?.storeId ?? 0
}

async function submit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  if (editingId.value === null) {
    const created = await tableApi.create(targetStoreId(), { ...form })
    ElMessage.success('桌台已新增，状态为空闲')
    dialogVisible.value = false
    await loadTables()
    // 新增成功后自动弹出二维码：新增接口已返回该桌台的 qrCode，无需再请求一次
    qrTable.value = created
    qrVisible.value = true
    return
  }
  await tableApi.update(editingId.value, { ...form })
  ElMessage.success('桌台已修改')
  dialogVisible.value = false
  await loadTables()
}

async function removeTable(row: TableVO) {
  try {
    await ElMessageBox.confirm(`确认删除桌台「${row.tableNo}」？`, '提示', { type: 'warning' })
  } catch {
    return
  }
  await tableApi.remove(row.id)
  ElMessage.success('已删除')
  await loadTables()
}

function showQrcode(row: TableVO) {
  // 列表里的 qrCode 由后端实时签名生成（不含时间戳，永久有效），由对话框渲染为二维码图片
  qrTable.value = row
  qrVisible.value = true
}

watch(activeStoreId, () => {
  pageNum.value = 1
  loadTables()
})

onMounted(async () => {
  await loadStores()
  await loadTables()
})
</script>

<template>
  <PageShell title="桌台管理" subtitle="桌台状态与桌码" :icon="Grid">
    <template #actions>
      <div class="actions">

        <el-select
        v-if="canSwitchStore"
        v-model="activeStoreId"
        placeholder="选择门店"
        class="store-switch"
        data-testid="store-switch"
        >
        <el-option v-for="s in stores" :key="s.id" :label="s.storeName" :value="s.id" />
        </el-select>
        <el-button v-if="canManageTable" type="primary" data-testid="create-table-btn" @click="openCreate">新增桌台</el-button>

      </div>
    </template>

    <el-table v-loading="loading" :data="tables" empty-text="暂无桌台">
      <el-table-column prop="tableNo" label="桌号" width="120" />
      <el-table-column prop="area" label="区域" width="140" />
      <el-table-column prop="seats" label="容纳人数" width="110" />
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag :type="tableStatusMeta(row.status).elType" size="small">
            {{ tableStatusMeta(row.status).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" data-testid="table-qr-btn" @click="showQrcode(row as TableVO)">二维码</el-button>
          <el-button v-if="canManageTable" link type="primary" @click="openEdit(row as TableVO)">修改</el-button>
          <el-button v-if="canManageTable" link type="danger" @click="removeTable(row as TableVO)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      v-model:current-page="pageNum"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50]"
      layout="total, sizes, prev, pager, next"
      class="pager"
      @current-change="loadTables"
      @size-change="loadTables"
    />

    <div class="legend">
      <span class="legend-title">状态图例：</span>
      <el-tag v-for="s in TABLE_STATUS_LIST" :key="s.value" :type="s.elType" size="small">{{ s.label }}</el-tag>
    </div>

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="440px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px">
        <el-form-item label="桌号" prop="tableNo">
          <el-input v-model="form.tableNo" placeholder="如 A03" />
        </el-form-item>
        <el-form-item label="区域">
          <el-input v-model="form.area" placeholder="如 大厅" />
        </el-form-item>
        <el-form-item label="容纳人数" prop="seats">
          <el-input-number v-model="form.seats" :min="1" :max="99" />
        </el-form-item>
      </el-form>
      <p class="form-hint">桌台状态由开台、下单、结账、清台写入，此处不可修改。</p>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" data-testid="table-submit-btn" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <TableQrDialog v-model="qrVisible" :table="qrTable" :store-name="qrStoreName" />
  </PageShell>
</template>

<style scoped>
.actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.store-switch {
  width: 200px;
}

.pager {
  margin-top: 16px;
  justify-content: flex-end;
}

.legend {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 16px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.form-hint {
  margin: 0;
  font-size: 12px;
  color: var(--el-text-color-placeholder);
}
</style>