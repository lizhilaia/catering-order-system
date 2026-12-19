<script setup lang="ts">
import PageShell from '@/components/PageShell.vue'
import { User } from '@element-plus/icons-vue'

import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import type { FormInstance, FormRules } from 'element-plus'
import { storeApi, type StoreVO } from '@/api/store'
import {
  ACCOUNT_PAGE_SIZE,
  ACCOUNT_RULES,
  accountApi,
  formatAccountTime,
  type AccountCreatePayload,
  type AccountUpdatePayload,
  type AccountVO
} from '@/api/account'
import { ALL_ROLES, ASSIGNABLE_ROLES, ACCOUNT_STATUS, ROLES, roleLabelOf } from '@/constants/roles'
import { PERMISSIONS } from '@/auth/perms'
import { useUserStore } from '@/stores/user'

/**
 * 员工账号管理（M-02，任务书 3.4 A-06）。
 *
 * 严格分层：总部管理员只管理店长账号（可查看所选门店全部账号，收银员等员工行只读）；
 * 店长只查看和管理本店收银员等员工账号（列表不出现店长/总部账号），不可越级或跨店。
 * 门店口径：总部必须选门店（下拉额外给「总部账号」= storeId 0 只读），店长隐藏选择器、由令牌决定。
 *
 * 操作列按 `canOperate(row)` 显示：不可管理的行不展示编辑/重置/停用按钮，只标只读原因。
 */
const userStore = useUserStore()
const canSwitchStore = computed(() => userStore.isHq)
const canManage = computed(() => userStore.can(PERMISSIONS.ACCOUNT_MANAGE))
/** 严格分层：总部只能分配店长，店长只能分配本店收银员等员工账号。 */
const roleOptions = computed(() =>
  userStore.isHq
    ? ASSIGNABLE_ROLES.filter((role) => role.value === ROLES.MANAGER)
    : ASSIGNABLE_ROLES.filter((role) => role.value === ROLES.CASHIER)
)
/** 角色筛选：店长只能筛本店员工角色（CASHIER）；总部可看全部角色。 */
const filterRoleOptions = computed(() =>
  userStore.isHq ? ALL_ROLES : ALL_ROLES.filter((role) => role.value === ROLES.CASHIER)
)
const createLabel = computed(() => (userStore.isHq ? '新增店长' : '新增收银员'))

const loading = ref(false)
const stores = ref<StoreVO[]>([])
const activeStoreId = ref<number | null>(null)
const keyword = ref('')
const roleFilter = ref<string | undefined>(undefined)
const statusFilter = ref<number | undefined>(undefined)
const rows = ref<AccountVO[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(ACCOUNT_PAGE_SIZE)
/** 总部选中「总部账号」(storeId=0) 时只读查看，不可新增；门店选择后才能新增店长。 */
const canCreate = computed(
  () => canManage.value && !(canSwitchStore.value && activeStoreId.value === 0)
)

const drawerVisible = ref(false)
const drawerTitle = ref('新增员工账号')
const editingId = ref<number | null>(null)
const saving = ref(false)
const formRef = ref<FormInstance>()
const form = reactive({
  username: '',
  password: '',
  realName: '',
  phone: '',
  roleCode: ROLES.CASHIER as string
})

const resetVisible = ref(false)
const resetting = ref<AccountVO | null>(null)
const newPassword = ref('')
const resettingBusy = ref(false)

const isCreating = computed(() => editingId.value === null)
const isSelf = (row: AccountVO) => row.id === userStore.user?.id
/** 严格分层：总部只操作店长行；店长只操作本店收银员等员工行；本人行与总部账号只读。 */
const canOperate = (row: AccountVO) => {
  if (!canManage.value || isSelf(row)) return false
  if (userStore.isHq) return row.roleCode === ROLES.MANAGER
  return row.roleCode === ROLES.CASHIER && row.storeId === userStore.user?.storeId
}
const readonlyHint = (row: AccountVO) => {
  if (isSelf(row)) return '本人账号只读'
  if (row.roleCode === ROLES.HQ_ADMIN) return '总部账号只读'
  if (userStore.isHq) return '由门店店长管理'
  return '只读'
}

const formRules = computed<FormRules>(() => ({
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { pattern: ACCOUNT_RULES.usernamePattern, message: '用户名须为 4~32 位字母、数字或下划线', trigger: 'blur' }
  ],
  password: isCreating.value
    ? [
        { required: true, message: '请输入密码', trigger: 'blur' },
        { pattern: ACCOUNT_RULES.passwordPattern, message: '密码须为 8~32 位且同时含字母与数字', trigger: 'blur' }
      ]
    : [],
  realName: [{ required: true, message: '请输入姓名', trigger: 'blur' }],
  roleCode: [{ required: true, message: '请选择角色', trigger: 'change' }]
}))

/** 门店口径：总部必选，店长不传（后端取令牌门店）。 */
function targetStoreId(): number | undefined {
  return canSwitchStore.value ? activeStoreId.value ?? undefined : undefined
}

async function loadStores() {
  const data = await storeApi.page(1, 200)
  stores.value = data.list
  if (activeStoreId.value === null && data.list.length > 0) {
    activeStoreId.value = data.list[0].id
  }
}

async function load() {
  if (canSwitchStore.value && activeStoreId.value === null) {
    ElMessage.warning('请先选择门店')
    return
  }
  loading.value = true
  try {
    const data = await accountApi.page({
      storeId: targetStoreId(),
      keyword: keyword.value.trim() || undefined,
      roleCode: roleFilter.value,
      status: statusFilter.value,
      pageNum: pageNum.value,
      pageSize: pageSize.value
    })
    rows.value = data.list
    total.value = data.total
  } finally {
    loading.value = false
  }
}

function search() {
  pageNum.value = 1
  load()
}

function resetFilter() {
  keyword.value = ''
  roleFilter.value = undefined
  statusFilter.value = undefined
  pageNum.value = 1
  load()
}

function openCreate() {
  editingId.value = null
  drawerTitle.value = createLabel.value
  form.username = ''
  form.password = ''
  form.realName = ''
  form.phone = ''
  form.roleCode = roleOptions.value[0]?.value ?? ROLES.CASHIER
  drawerVisible.value = true
}

function openEdit(row: AccountVO) {
  editingId.value = row.id
  drawerTitle.value = `编辑${roleLabelOf(row.roleCode)} ${row.username}`
  form.username = row.username
  form.password = ''
  form.realName = row.realName
  form.phone = row.phone ?? ''
  form.roleCode = row.roleCode
  drawerVisible.value = true
}

async function submit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    if (isCreating.value) {
      const payload: AccountCreatePayload = {
        username: form.username.trim(),
        password: form.password,
        realName: form.realName.trim(),
        phone: form.phone.trim(),
        roleCode: form.roleCode
      }
      await accountApi.create(targetStoreId(), payload)
      ElMessage.success('账号已创建')
    } else if (editingId.value !== null) {
      const current = rows.value.find((row) => row.id === editingId.value)
      const payload: AccountUpdatePayload = {
        realName: form.realName.trim(),
        phone: form.phone.trim(),
        roleCode: form.roleCode,
        status: current?.status ?? ACCOUNT_STATUS.ENABLED
      }
      await accountApi.update(editingId.value, payload)
      ElMessage.success('账号已更新')
    }
    drawerVisible.value = false
    await load()
  } finally {
    saving.value = false
  }
}

/** 停用 / 启用都走同一个 PUT：只改 status，其余字段保持原值。 */
async function toggle(row: AccountVO) {
  const next = row.status === ACCOUNT_STATUS.ENABLED ? ACCOUNT_STATUS.DISABLED : ACCOUNT_STATUS.ENABLED
  const action = next === ACCOUNT_STATUS.DISABLED ? '停用' : '启用'
  try {
    await ElMessageBox.confirm(
      `确认${action}账号「${row.username}」？${next === ACCOUNT_STATUS.DISABLED ? '停用后该账号已登录的会话下一次请求即失效。' : ''}`,
      `${action}确认`,
      { type: 'warning', confirmButtonText: `确认${action}`, cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  await accountApi.update(row.id, {
    realName: row.realName,
    phone: row.phone ?? '',
    roleCode: row.roleCode,
    status: next
  })
  ElMessage.success(`已${action}`)
  // 服务端可能因「最后一名店长」等规则拒绝，失败时整表重拉，绝不做乐观更新
  await load()
}

function openReset(row: AccountVO) {
  resetting.value = row
  newPassword.value = ''
  resetVisible.value = true
}

async function confirmReset() {
  if (!resetting.value) return
  if (!ACCOUNT_RULES.passwordPattern.test(newPassword.value)) {
    ElMessage.warning('密码须为 8~32 位且同时含字母与数字')
    return
  }
  resettingBusy.value = true
  try {
    await accountApi.resetPassword(resetting.value.id, newPassword.value)
    ElMessage.success('密码已重置，请通知本人使用新密码登录')
    resetVisible.value = false
  } finally {
    resettingBusy.value = false
  }
}

onMounted(async () => {
  await loadStores()
  await load()
})
</script>

<template>
  <PageShell title="员工账号" subtitle="总部管理店长，店长管理本店收银员等员工账号（不可越级或跨店）" :icon="User">
    <template #actions>
      <el-button v-if="canCreate" type="primary" data-testid="create-btn" @click="openCreate">
        {{ createLabel }}
      </el-button>
    </template>

    <div class="filters">
      <el-select
        v-if="canSwitchStore"
        v-model="activeStoreId"
        class="filter-store"
        placeholder="选择门店"
        data-testid="store-switch"
        @change="search"
      >
        <el-option label="总部账号" :value="0" />
        <el-option v-for="store in stores" :key="store.id" :label="store.storeName" :value="store.id" />
      </el-select>
      <el-input
        v-model="keyword"
        class="filter-keyword"
        placeholder="用户名或姓名"
        clearable
        data-testid="keyword-input"
        @keyup.enter="search"
      />
      <el-select
        v-model="roleFilter"
        class="filter-role"
        placeholder="全部角色"
        clearable
        data-testid="role-filter"
        @change="search"
      >
        <el-option v-for="role in filterRoleOptions" :key="role.value" :label="role.label" :value="role.value" />
      </el-select>
      <el-select
        v-model="statusFilter"
        class="filter-status"
        placeholder="全部状态"
        clearable
        data-testid="status-filter"
        @change="search"
      >
        <el-option label="启用" :value="1" />
        <el-option label="停用" :value="0" />
      </el-select>
      <el-button type="primary" data-testid="search-btn" @click="search">查询</el-button>
      <el-button data-testid="reset-btn" @click="resetFilter">重置</el-button>
      <span class="total-hint">共 {{ total }} 个账号</span>
    </div>

    <div data-testid="account-table">
      <el-table v-loading="loading" :data="rows" border stripe row-key="id">
        <el-table-column prop="username" label="用户名" min-width="150" />
        <el-table-column prop="realName" label="姓名" min-width="110" />
        <el-table-column prop="phone" label="手机号" min-width="130">
          <template #default="{ row }">{{ row.phone || '—' }}</template>
        </el-table-column>
        <el-table-column prop="roleName" label="角色" min-width="110" />
        <el-table-column prop="storeName" label="门店" min-width="110" />
        <el-table-column label="状态" min-width="90">
          <template #default="{ row }">
            <el-tag :type="row.status === ACCOUNT_STATUS.ENABLED ? 'success' : 'info'">
              {{ row.statusLabel }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" min-width="170">
          <template #default="{ row }">{{ formatAccountTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column v-if="canManage" label="操作" min-width="230" fixed="right">
          <template #default="{ row }">
            <template v-if="canOperate(row as AccountVO)">
              <el-button
                link
                type="primary"
                :data-testid="`edit-${row.username}`"
                @click="openEdit(row as AccountVO)"
              >
                编辑
              </el-button>
              <el-button
                link
                type="warning"
                :data-testid="`reset-${row.username}`"
                @click="openReset(row as AccountVO)"
              >
                重置密码
              </el-button>
              <el-button
                link
                :type="row.status === ACCOUNT_STATUS.ENABLED ? 'danger' : 'success'"
                :data-testid="`toggle-${row.username}`"
                @click="toggle(row as AccountVO)"
              >
                {{ row.status === ACCOUNT_STATUS.ENABLED ? '停用' : '启用' }}
              </el-button>
            </template>
            <span v-else class="readonly-hint" :data-testid="`readonly-${row.username}`">
              {{ readonlyHint(row as AccountVO) }}
            </span>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-pagination
      v-model:current-page="pageNum"
      v-model:page-size="pageSize"
      class="pager"
      background
      layout="total, prev, pager, next"
      :total="total"
      @current-change="load"
    />

    <el-drawer v-model="drawerVisible" :title="drawerTitle" size="420px" data-testid="account-drawer">
      <el-form ref="formRef" :model="form" :rules="formRules" label-width="90px">
        <el-form-item label="用户名" prop="username">
          <el-input
            v-model="form.username"
            :disabled="!isCreating"
            placeholder="4~32 位字母、数字或下划线"
            data-testid="form-username"
          />
        </el-form-item>
        <el-form-item v-if="isCreating" label="初始密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="8~32 位，含字母与数字"
            data-testid="form-password"
          />
        </el-form-item>
        <el-form-item label="姓名" prop="realName">
          <el-input v-model="form.realName" placeholder="员工姓名" data-testid="form-realname" />
        </el-form-item>
        <el-form-item label="手机号" prop="phone">
          <el-input v-model="form.phone" placeholder="选填" data-testid="form-phone" />
        </el-form-item>
        <el-form-item label="角色" prop="roleCode">
          <el-select v-model="form.roleCode" :disabled="!isCreating" data-testid="form-role">
            <el-option v-for="role in roleOptions" :key="role.value" :label="role.label" :value="role.value" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" data-testid="form-submit" @click="submit">保存</el-button>
          <el-button @click="drawerVisible = false">取消</el-button>
        </el-form-item>
      </el-form>
    </el-drawer>

    <el-dialog v-model="resetVisible" title="重置密码" width="420px" data-testid="reset-dialog">
      <p class="reset-target">账号：{{ resetting?.username }}（{{ resetting?.realName }}）</p>
      <el-input
        v-model="newPassword"
        type="password"
        show-password
        placeholder="8~32 位，含字母与数字"
        data-testid="reset-password"
      />
      <p class="reset-hint">重置后该账号已登录的会话不会立即失效（令牌无状态，12 小时）。</p>
      <template #footer>
        <el-button @click="resetVisible = false">取消</el-button>
        <el-button type="primary" :loading="resettingBusy" data-testid="reset-submit" @click="confirmReset">
          确认重置
        </el-button>
      </template>
    </el-dialog>
  </PageShell>
</template>

<style scoped>
.filters {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin-bottom: 12px;
}

.filter-store,
.filter-role,
.filter-status {
  width: 160px;
}

.filter-keyword {
  width: 220px;
}

.total-hint {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.pager {
  margin-top: 14px;
  justify-content: flex-end;
}

.readonly-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.reset-target {
  margin: 0 0 10px;
  color: var(--el-text-color-primary);
}

.reset-hint {
  margin: 10px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>