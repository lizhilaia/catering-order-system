<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import type { FormInstance, FormRules } from 'element-plus'
import { storeApi, type StoreSavePayload, type StoreVO } from '@/api/store'
import { useUserStore } from '@/stores/user'
import { PERMISSIONS } from '@/auth/perms'

const userStore = useUserStore()
/** 仅总部渲染门店切换器；店长端不渲染（不是置灰禁用，禁用态仍暗示存在切换能力）。 */
const canSwitchStore = computed(() => userStore.isHq)
/** 写操作由权限点 store:manage 表达，最小角色 HQ_ADMIN；前端只做展示控制，服务端独立判定。 */
const canManageStore = computed(() => userStore.hasPermission(PERMISSIONS.STORE_MANAGE))

const loading = ref(false)
const stores = ref<StoreVO[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(20)
const activeStoreId = ref<number | null>(null)

const dialogVisible = ref(false)
const dialogTitle = ref('新增门店')
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const form = reactive<StoreSavePayload>({ storeCode: '', storeName: '', address: '', phone: '' })

const rules: FormRules = {
  storeCode: [
    { required: true, message: '请输入门店编码', trigger: 'blur' },
    { pattern: /^[A-Za-z0-9_-]{1,16}$/, message: '1-16 位字母、数字、下划线或中划线', trigger: 'blur' }
  ],
  storeName: [{ required: true, message: '请输入门店名称', trigger: 'blur' }]
}

const activeStore = computed(() => stores.value.find((s) => s.id === activeStoreId.value) ?? null)

async function load() {
  loading.value = true
  try {
    const data = await storeApi.page(pageNum.value, pageSize.value)
    stores.value = data.list
    total.value = data.total
    // 总部切换器默认选中第一家；店长端列表只有本店一条
    if (!activeStoreId.value && data.list.length > 0) {
      activeStoreId.value = data.list[0].id
    }
  } finally {
    loading.value = false
  }
}

function openCreate() {
  dialogTitle.value = '新增门店'
  editingId.value = null
  Object.assign(form, { storeCode: '', storeName: '', address: '', phone: '' })
  dialogVisible.value = true
}

function openEdit(row: StoreVO) {
  dialogTitle.value = '修改门店'
  editingId.value = row.id
  Object.assign(form, {
    storeCode: row.storeCode,
    storeName: row.storeName,
    address: row.address,
    phone: row.phone
  })
  dialogVisible.value = true
}

async function submit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  if (editingId.value === null) {
    await storeApi.create({ ...form })
    ElMessage.success('门店已新增，可立即在切换器中选择')
  } else {
    await storeApi.update(editingId.value, { ...form })
    ElMessage.success('门店已修改')
  }
  dialogVisible.value = false
  await load()
}

async function toggleStatus(row: StoreVO) {
  const next = row.businessStatus === 1 ? 0 : 1
  const action = next === 1 ? '启用' : '停用'
  try {
    await ElMessageBox.confirm(`确认${action}门店「${row.storeName}」？`, '提示', { type: 'warning' })
  } catch {
    return
  }
  await storeApi.updateStatus(row.id, next)
  ElMessage.success(`已${action}`)
  await load()
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <template #header>
      <div class="page-header">
        <span>门店管理</span>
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
          <el-button v-if="canManageStore" type="primary" @click="openCreate">新增门店</el-button>
        </div>
      </div>
    </template>

    <el-table v-loading="loading" :data="stores" empty-text="暂无门店">
      <el-table-column prop="storeCode" label="门店编码" width="140" />
      <el-table-column prop="storeName" label="门店名称" min-width="180" />
      <el-table-column prop="address" label="地址" min-width="220" />
      <el-table-column prop="phone" label="联系电话" width="150" />
      <el-table-column label="营业状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.businessStatus === 1 ? 'success' : 'info'" size="small">
            {{ row.businessStatus === 1 ? '营业中' : '已停业' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="canManageStore" label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row as StoreVO)">修改</el-button>
          <el-button link :type="row.businessStatus === 1 ? 'danger' : 'success'" @click="toggleStatus(row as StoreVO)">
            {{ row.businessStatus === 1 ? '停用' : '启用' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      v-if="canSwitchStore"
      v-model:current-page="pageNum"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50]"
      layout="total, sizes, prev, pager, next"
      class="pager"
      @current-change="load"
      @size-change="load"
    />

    <p v-if="!canSwitchStore && activeStore" class="hint">
      当前门店：{{ activeStore.storeName }}（店长仅可查看本店，不可修改门店信息）
    </p>

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="480px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="88px">
        <el-form-item label="门店编码" prop="storeCode">
          <el-input v-model="form.storeCode" :disabled="editingId !== null" placeholder="如 S003" />
        </el-form-item>
        <el-form-item label="门店名称" prop="storeName">
          <el-input v-model="form.storeName" placeholder="请输入门店名称" />
        </el-form-item>
        <el-form-item label="地址">
          <el-input v-model="form.address" placeholder="请输入地址" />
        </el-form-item>
        <el-form-item label="联系电话">
          <el-input v-model="form.phone" placeholder="请输入联系电话" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-weight: 600;
}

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

.hint {
  margin: 12px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
</style>