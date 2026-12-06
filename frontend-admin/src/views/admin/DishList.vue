<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import type { FormInstance, FormRules, UploadRequestOptions } from 'element-plus'
import { storeApi, type StoreVO } from '@/api/store'
import {
  CATEGORY_PAGE_SIZE,
  DISH_SORTS,
  dishApi,
  dishCategoryApi,
  imageSrc,
  uploadApi,
  type DishCategoryVO,
  type DishSavePayload,
  type DishSkuPayload,
  type DishSort,
  type DishVO
} from '@/api/dish'
import { useUserStore } from '@/stores/user'
import { PERMISSIONS } from '@/auth/perms'

const userStore = useUserStore()
const canSwitchStore = computed(() => userStore.isHq)
const canManage = computed(() => userStore.hasPermission(PERMISSIONS.DISH_MANAGE))

const loading = ref(false)
const stores = ref<StoreVO[]>([])
const activeStoreId = ref<number | null>(null)
const categories = ref<DishCategoryVO[]>([])

const dishes = ref<DishVO[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(20)
const filterCategoryId = ref<number | undefined>(undefined)
const filterSort = ref<DishSort>('sort_asc')

const drawerVisible = ref(false)
const drawerTitle = ref('新增菜品')
const editingId = ref<number | null>(null)
const saving = ref(false)
const uploading = ref(false)
const formRef = ref<FormInstance>()

interface EditableSku {
  /** 既有规格带 id，新增为空 */
  id?: number
  skuName: string
  priceExtra: number
  stock: number
}

const form = reactive({
  categoryId: undefined as number | undefined,
  dishName: '',
  imageUrl: '',
  price: 0,
  unit: '份',
  description: '',
  sortNo: 1,
  skus: [] as EditableSku[]
})

const rules: FormRules = {
  dishName: [
    { required: true, message: '请输入菜品名称', trigger: 'blur' },
    { max: 64, message: '不能超过 64 个字符', trigger: 'blur' }
  ],
  categoryId: [{ required: true, message: '请选择分类', trigger: 'change' }],
  price: [{ required: true, message: '请输入基础价格', trigger: 'blur' }]
}

function targetStoreId(): number | undefined {
  return canSwitchStore.value ? activeStoreId.value ?? undefined : undefined
}

async function loadStores() {
  const data = await storeApi.page(1, 200)
  stores.value = data.list
  if (!activeStoreId.value && data.list.length > 0) {
    activeStoreId.value = data.list[0].id
  }
}

/** 分类下拉直接复用分类列表接口（上限 100 条），不另建 /options。 */
async function loadCategories() {
  const data = await dishCategoryApi.page({ storeId: targetStoreId(), pageSize: CATEGORY_PAGE_SIZE })
  categories.value = data.list
}

async function loadDishes() {
  loading.value = true
  try {
    const data = await dishApi.page({
      storeId: targetStoreId(),
      categoryId: filterCategoryId.value,
      sort: filterSort.value,
      pageNum: pageNum.value,
      pageSize: pageSize.value
    })
    dishes.value = data.list
    total.value = data.total
  } finally {
    loading.value = false
  }
}

function resetForm() {
  Object.assign(form, {
    categoryId: categories.value[0]?.id,
    dishName: '',
    imageUrl: '',
    price: 0,
    unit: '份',
    description: '',
    sortNo: 1,
    skus: [{ skuName: '标准', priceExtra: 0, stock: 0 }]
  })
}

function openCreate() {
  drawerTitle.value = '新增菜品'
  editingId.value = null
  resetForm()
  drawerVisible.value = true
}

async function openEdit(row: DishVO) {
  drawerTitle.value = '编辑菜品'
  editingId.value = row.id
  const detail = await dishApi.detail(row.id)
  Object.assign(form, {
    categoryId: detail.categoryId,
    dishName: detail.dishName,
    imageUrl: detail.imageUrl,
    price: detail.price,
    unit: detail.unit || '份',
    description: detail.description,
    sortNo: detail.sortNo,
    skus: (detail.skus ?? []).map((s) => ({
      id: s.id,
      skuName: s.skuName,
      priceExtra: s.priceExtra,
      stock: s.stock
    }))
  })
  drawerVisible.value = true
}

function addSkuRow() {
  form.skus.push({ skuName: '', priceExtra: 0, stock: 0 })
}

async function removeSkuRow(index: number) {
  if (form.skus.length <= 1) {
    ElMessage.warning('每个菜品至少保留一条规格')
    return
  }
  form.skus.splice(index, 1)
}

/** 图片上传：交给服务端校验魔数与大小，前端只做体积预检以省一次往返。 */
async function handleUpload(options: UploadRequestOptions) {
  const file = options.file
  if (file.size > 2 * 1024 * 1024) {
    ElMessage.error('图片不能超过 2MB')
    return
  }
  uploading.value = true
  try {
    form.imageUrl = await uploadApi.image(targetStoreId(), file)
    ElMessage.success('图片已上传')
  } finally {
    uploading.value = false
  }
}

function validateSkus(): boolean {
  if (form.skus.length === 0) {
    ElMessage.error('每个菜品至少保留一条规格')
    return false
  }
  const names = new Set<string>()
  for (const sku of form.skus) {
    const name = sku.skuName.trim()
    if (!name) {
      ElMessage.error('规格名称不能为空')
      return false
    }
    if (names.has(name)) {
      ElMessage.error(`规格名重复：${name}`)
      return false
    }
    names.add(name)
    if (sku.priceExtra < 0) {
      ElMessage.error('规格加价不能小于 0')
      return false
    }
    if (sku.stock < 0) {
      ElMessage.error('库存不能小于 0')
      return false
    }
  }
  return true
}

async function submit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid || !validateSkus()) return

  const payload: DishSavePayload = {
    categoryId: form.categoryId as number,
    dishName: form.dishName.trim(),
    imageUrl: form.imageUrl,
    price: form.price,
    unit: form.unit || '份',
    description: form.description,
    sortNo: form.sortNo,
    skus: form.skus.map<DishSkuPayload>((sku, index) => ({
      id: sku.id,
      skuName: sku.skuName.trim(),
      priceExtra: sku.priceExtra,
      stock: sku.stock,
      sortNo: index + 1
    }))
  }

  saving.value = true
  try {
    if (editingId.value === null) {
      await dishApi.create(targetStoreId() as number, payload)
      ElMessage.success('菜品已新增')
    } else {
      await dishApi.update(editingId.value, payload)
      ElMessage.success('菜品已修改')
    }
    drawerVisible.value = false
    await Promise.all([loadDishes(), loadCategories()])
  } finally {
    saving.value = false
  }
}

async function toggleStatus(row: DishVO) {
  const next = row.status === 1 ? 0 : 1
  await dishApi.updateStatus(row.id, next)
  ElMessage.success(next === 1 ? '已上架' : '已下架')
  await loadDishes()
}

async function removeDish(row: DishVO) {
  try {
    await ElMessageBox.confirm(`确认删除菜品「${row.dishName}」？删除为逻辑删除。`, '提示', { type: 'warning' })
  } catch {
    return
  }
  await dishApi.remove(row.id)
  ElMessage.success('已删除')
  await loadDishes()
}

function money(value: number): string {
  return `¥${Number(value ?? 0).toFixed(2)}`
}

watch(activeStoreId, async () => {
  pageNum.value = 1
  await loadCategories()
  await loadDishes()
})

watch([filterCategoryId, filterSort], () => {
  pageNum.value = 1
  loadDishes()
})

onMounted(async () => {
  await loadStores()
  await Promise.all([loadCategories(), loadDishes()])
})
</script>

<template>
  <el-card shadow="never">
    <template #header>
      <div class="page-header">
        <span>菜品管理</span>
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
          <el-button v-if="canManage" type="primary" @click="openCreate">新增菜品</el-button>
        </div>
      </div>
    </template>

    <div class="filters">
      <el-select v-model="filterCategoryId" placeholder="全部分类" clearable class="filter-item">
        <el-option v-for="c in categories" :key="c.id" :label="c.categoryName" :value="c.id" />
      </el-select>
      <el-select v-model="filterSort" class="filter-item">
        <el-option v-for="s in DISH_SORTS" :key="s.value" :label="s.label" :value="s.value" />
      </el-select>
    </div>

    <el-table v-loading="loading" :data="dishes" empty-text="暂无菜品">
      <el-table-column label="图片" width="90">
        <template #default="{ row }">
          <el-image
            v-if="row.imageUrl"
            :src="imageSrc(row.imageUrl)"
            :preview-src-list="[imageSrc(row.imageUrl)]"
            fit="cover"
            class="thumb"
            preview-teleported
          />
          <span v-else class="muted">无图</span>
        </template>
      </el-table-column>
      <el-table-column prop="dishName" label="菜品名称" min-width="160" />
      <el-table-column prop="categoryName" label="分类" width="120" />
      <el-table-column label="价格" width="140">
        <template #default="{ row }">
          <span>{{ money(row.minPrice) }}</span>
          <el-tag v-if="row.priceFrom" size="small" type="warning" class="tag-gap">起</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="unit" label="单位" width="80" />
      <el-table-column label="状态" width="150">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
            {{ row.statusLabel }}
          </el-tag>
          <el-tag v-if="row.soldOut" type="danger" size="small" class="tag-gap">售罄</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="sortNo" label="排序号" width="90" />
      <el-table-column v-if="canManage" label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row as DishVO)">编辑</el-button>
          <el-button link type="primary" @click="toggleStatus(row as DishVO)">
            {{ row.status === 1 ? '下架' : '上架' }}
          </el-button>
          <el-button link type="danger" @click="removeDish(row as DishVO)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      v-model:current-page="pageNum"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      class="pager"
      @current-change="loadDishes"
      @size-change="loadDishes"
    />

    <!-- 规格在菜品编辑抽屉内维护，不单独成页 -->
    <el-drawer v-model="drawerVisible" :title="drawerTitle" size="640px" :close-on-click-modal="false">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="92px">
        <el-form-item label="菜品名称" prop="dishName">
          <el-input v-model="form.dishName" placeholder="如 宫保鸡丁" maxlength="64" show-word-limit />
        </el-form-item>
        <el-form-item label="分类" prop="categoryId">
          <el-select v-model="form.categoryId" placeholder="选择分类" class="full">
            <el-option v-for="c in categories" :key="c.id" :label="c.categoryName" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="基础价格" prop="price">
          <el-input-number v-model="form.price" :min="0" :precision="2" :step="1" />
          <span class="field-hint">售价 = 基础价 + 规格加价</span>
        </el-form-item>
        <el-form-item label="单位">
          <el-input v-model="form.unit" placeholder="份 / 例 / 杯" maxlength="16" class="unit-input" />
        </el-form-item>
        <el-form-item label="排序号">
          <el-input-number v-model="form.sortNo" :min="0" :max="9999" />
        </el-form-item>
        <el-form-item label="菜品简介">
          <el-input v-model="form.description" type="textarea" :rows="2" maxlength="255" show-word-limit />
        </el-form-item>
        <el-form-item label="图片">
          <div class="image-field">
            <el-image v-if="form.imageUrl" :src="imageSrc(form.imageUrl)" fit="cover" class="preview" />
            <el-upload
              :show-file-list="false"
              :http-request="handleUpload"
              accept="image/jpeg,image/png"
              :disabled="uploading"
            >
              <el-button :loading="uploading">{{ form.imageUrl ? '重新上传' : '上传图片' }}</el-button>
            </el-upload>
            <span class="field-hint">仅 jpg / png，不超过 2MB；按文件内容校验真实类型</span>
          </div>
        </el-form-item>
      </el-form>

      <el-divider content-position="left">规格（至少一条）</el-divider>

      <el-table :data="form.skus" size="small" empty-text="至少添加一条规格">
        <el-table-column label="规格名称" min-width="140">
          <template #default="{ row }">
            <el-input v-model="row.skuName" placeholder="如 标准 / 大份" maxlength="64" />
          </template>
        </el-table-column>
        <el-table-column label="加价" width="130">
          <template #default="{ row }">
            <el-input-number v-model="row.priceExtra" :min="0" :precision="2" :step="1" size="small" controls-position="right" />
          </template>
        </el-table-column>
        <el-table-column label="库存" width="120">
          <template #default="{ row }">
            <el-input-number v-model="row.stock" :min="0" :max="999999" size="small" controls-position="right" />
          </template>
        </el-table-column>
        <el-table-column label="售价" width="90">
          <template #default="{ row }">
            {{ money(Number(form.price) + Number(row.priceExtra)) }}
          </template>
        </el-table-column>
        <el-table-column label="" width="70">
          <template #default="{ $index }">
            <el-button link type="danger" @click="removeSkuRow($index)">移除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-button class="add-sku" @click="addSkuRow">添加规格</el-button>

      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-drawer>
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

.filters {
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
}

.filter-item {
  width: 200px;
}

.thumb {
  width: 56px;
  height: 56px;
  border-radius: 4px;
}

.preview {
  width: 96px;
  height: 96px;
  border-radius: 4px;
}

.muted {
  color: var(--el-text-color-placeholder);
  font-size: 12px;
}

.tag-gap {
  margin-left: 6px;
}

.pager {
  margin-top: 16px;
  justify-content: flex-end;
}

.full {
  width: 100%;
}

.unit-input {
  width: 160px;
}

.field-hint {
  margin-left: 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.image-field {
  display: flex;
  align-items: center;
  gap: 12px;
}

.add-sku {
  margin-top: 12px;
}
</style>