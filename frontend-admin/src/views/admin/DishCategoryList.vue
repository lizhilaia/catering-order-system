<script setup lang="ts">
import PageShell from '@/components/PageShell.vue'
import { CollectionTag } from '@element-plus/icons-vue'

import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import type { FormInstance, FormRules } from 'element-plus'
import { storeApi, type StoreVO } from '@/api/store'
import { dishCategoryApi, type DishCategorySavePayload, type DishCategoryVO } from '@/api/dish'
import { useUserStore } from '@/stores/user'
import { PERMISSIONS } from '@/auth/perms'

const userStore = useUserStore()
const canSwitchStore = computed(() => userStore.isHq)
const canManage = computed(() => userStore.can(PERMISSIONS.DISH_MANAGE))

const loading = ref(false)
const stores = ref<StoreVO[]>([])
const activeStoreId = ref<number | null>(null)
const categories = ref<DishCategoryVO[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(100)

const dialogVisible = ref(false)
const dialogTitle = ref('新增分类')
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const form = reactive<DishCategorySavePayload>({ categoryName: '', sortNo: 1 })

const rules: FormRules = {
  categoryName: [
    { required: true, message: '请输入分类名称', trigger: 'blur' },
    { max: 64, message: '不能超过 64 个字符', trigger: 'blur' }
  ]
}

async function loadStores() {
  const data = await storeApi.page(1, 200)
  stores.value = data.list
  if (!activeStoreId.value && data.list.length > 0) {
    activeStoreId.value = data.list[0].id
  }
}

function targetStoreId(): number | undefined {
  return canSwitchStore.value ? activeStoreId.value ?? undefined : undefined
}

async function loadCategories() {
  loading.value = true
  try {
    const data = await dishCategoryApi.page({
      storeId: targetStoreId(),
      pageNum: pageNum.value,
      pageSize: pageSize.value
    })
    categories.value = data.list
    total.value = data.total
  } finally {
    loading.value = false
  }
}

function openCreate() {
  dialogTitle.value = '新增分类'
  editingId.value = null
  Object.assign(form, { categoryName: '', sortNo: (categories.value.length + 1) })
  dialogVisible.value = true
}

function openEdit(row: DishCategoryVO) {
  dialogTitle.value = '修改分类'
  editingId.value = row.id
  Object.assign(form, { categoryName: row.categoryName, sortNo: row.sortNo })
  dialogVisible.value = true
}

async function submit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  if (editingId.value === null) {
    await dishCategoryApi.create(targetStoreId() as number, { ...form })
    ElMessage.success('分类已新增')
  } else {
    await dishCategoryApi.update(editingId.value, { ...form })
    ElMessage.success('分类已修改')
  }
  dialogVisible.value = false
  await loadCategories()
}

async function toggleStatus(row: DishCategoryVO) {
  const next = row.status === 1 ? 0 : 1
  await dishCategoryApi.updateStatus(row.id, next)
  ElMessage.success(next === 1 ? '已启用' : '已停用')
  await loadCategories()
}

async function removeCategory(row: DishCategoryVO) {
  try {
    await ElMessageBox.confirm(`确认删除分类「${row.categoryName}」？`, '提示', { type: 'warning' })
  } catch {
    return
  }
  await dishCategoryApi.remove(row.id)
  ElMessage.success('已删除')
  await loadCategories()
}

watch(activeStoreId, () => {
  pageNum.value = 1
  loadCategories()
})

onMounted(async () => {
  // 门店列表只有总部需要：收银员/店长无 store:view，调接口会 403 并中断后续加载
  if (canSwitchStore.value) await loadStores()
  await loadCategories()
})
</script>

<template>
  <PageShell title="分类管理" subtitle="维护门店下的菜品分类与排序" :icon="CollectionTag">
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
        <el-button v-if="canManage" type="primary" @click="openCreate">新增分类</el-button>

      </div>
    </template>

    <el-table v-loading="loading" :data="categories" empty-text="暂无分类">
      <el-table-column prop="categoryName" label="分类名称" min-width="180" />
      <el-table-column prop="sortNo" label="排序号" width="100" />
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">{{ row.statusLabel }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="dishCount" label="菜品数" width="100" />
      <el-table-column v-if="canManage" label="操作" width="220" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row as DishCategoryVO)">修改</el-button>
          <el-button link type="primary" @click="toggleStatus(row as DishCategoryVO)">
            {{ row.status === 1 ? '停用' : '启用' }}
          </el-button>
          <el-button link type="danger" @click="removeCategory(row as DishCategoryVO)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <p class="hint">分类下仍有菜品时，删除或停用会被拒绝；请先把菜品移到其他分类或删除。</p>

    <el-pagination
      v-model:current-page="pageNum"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      class="pager"
      @current-change="loadCategories"
      @size-change="loadCategories"
    />

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="440px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px">
        <el-form-item label="分类名称" prop="categoryName">
          <el-input v-model="form.categoryName" placeholder="如 热菜" maxlength="64" show-word-limit />
        </el-form-item>
        <el-form-item label="排序号">
          <el-input-number v-model="form.sortNo" :min="0" :max="9999" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="submit">保存</el-button>
      </template>
    </el-dialog>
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

.hint {
  margin: 12px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>