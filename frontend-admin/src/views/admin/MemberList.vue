<script setup lang="ts">
import PageShell from '@/components/PageShell.vue'
import { Avatar } from '@element-plus/icons-vue'
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import type { FormInstance, FormRules } from 'element-plus'
import { storeApi, type StoreVO } from '@/api/store'
import {
  MEMBER_PAGE_SIZE,
  MEMBER_PHONE_PATTERN,
  MEMBER_STATUS,
  MEMBER_TX_TYPES,
  memberApi,
  type MemberTransactionVO,
  type MemberVO
} from '@/api/member'
import { PERMISSIONS } from '@/auth/perms'
import { useUserStore } from '@/stores/user'
import { money } from '@/utils/format'

/**
 * 会员管理（I-24，member:view / member:manage，最小角色 MANAGER）。
 *
 * 门店口径与员工账号/订单一致：总部必须选门店（下拉只列具体门店，会员按门店隔离，无「总部账号」）；
 * 店长隐藏选择器、由令牌决定。
 * 模拟充值只加余额与累计充值并写 RECHARGE 流水，不写 payment_record、不进交班、不进报表。
 * 不提供删除接口，只停用/启用。
 */
const userStore = useUserStore()
const canSwitchStore = computed(() => userStore.isHq)
const canManage = computed(() => userStore.can(PERMISSIONS.MEMBER_MANAGE))

const loading = ref(false)
const stores = ref<StoreVO[]>([])
const activeStoreId = ref<number | null>(null)
const keyword = ref('')
const statusFilter = ref<number | undefined>(undefined)
const rows = ref<MemberVO[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(MEMBER_PAGE_SIZE)

function formatTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(
    date.getMinutes()
  )}:${pad(date.getSeconds())}`
}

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
    const data = await memberApi.page({
      storeId: targetStoreId(),
      keyword: keyword.value.trim() || undefined,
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
  statusFilter.value = undefined
  pageNum.value = 1
  load()
}

// ---------------------------------------------------------------- 开卡

const createVisible = ref(false)
const creating = ref(false)
const createFormRef = ref<FormInstance>()
const createForm = reactive({ phone: '', name: '' })
const createRules: FormRules = {
  phone: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    { pattern: MEMBER_PHONE_PATTERN, message: '手机号须为 11 位大陆手机号', trigger: 'blur' }
  ],
  name: [
    { required: true, message: '请输入姓名', trigger: 'blur' },
    { max: 32, message: '姓名最多 32 个字符', trigger: 'blur' }
  ]
}

function openCreate() {
  createForm.phone = ''
  createForm.name = ''
  createVisible.value = true
}

async function submitCreate() {
  if (!createFormRef.value) return
  const valid = await createFormRef.value.validate().catch(() => false)
  if (!valid) return
  creating.value = true
  try {
    await memberApi.create(targetStoreId(), {
      phone: createForm.phone.trim(),
      name: createForm.name.trim()
    })
    ElMessage.success('会员已开卡（初始余额 0.00，不自动充值）')
    createVisible.value = false
    await load()
  } finally {
    creating.value = false
  }
}

// ---------------------------------------------------------------- 模拟充值

const rechargeVisible = ref(false)
const rechargeTarget = ref<MemberVO | null>(null)
const rechargeAmount = ref<number>(100)
const recharging = ref(false)

function openRecharge(row: MemberVO) {
  rechargeTarget.value = row
  rechargeAmount.value = 100
  rechargeVisible.value = true
}

async function confirmRecharge() {
  if (!rechargeTarget.value) return
  const amount = Number(rechargeAmount.value)
  if (!Number.isFinite(amount) || amount < 0.01 || amount > 50000) {
    ElMessage.warning('充值金额须为 0.01–50000.00')
    return
  }
  recharging.value = true
  try {
    await memberApi.recharge(rechargeTarget.value.id, amount)
    ElMessage.success(`模拟充值 ¥${money(amount)} 成功（不接真实支付通道，不进交班与报表）`)
    rechargeVisible.value = false
    await load()
    if (detail.value?.id === rechargeTarget.value.id) {
      detail.value = rows.value.find((row) => row.id === rechargeTarget.value?.id) ?? detail.value
    }
  } finally {
    recharging.value = false
  }
}

// ---------------------------------------------------------------- 停用 / 启用

async function toggle(row: MemberVO) {
  const next = row.status === MEMBER_STATUS.ENABLED ? MEMBER_STATUS.DISABLED : MEMBER_STATUS.ENABLED
  const action = next === MEMBER_STATUS.DISABLED ? '停用' : '启用'
  try {
    await ElMessageBox.confirm(
      `确认${action}会员「${row.name}（${row.phone}）」？${next === MEMBER_STATUS.DISABLED ? '停用后不能充值也不能用余额支付，余额保留。' : ''}`,
      `${action}确认`,
      { type: 'warning', confirmButtonText: `确认${action}`, cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  await memberApi.updateStatus(row.id, next)
  ElMessage.success(`已${action}`)
  await load()
}

// ---------------------------------------------------------------- 详情与流水

const detailVisible = ref(false)
const detail = ref<MemberVO | null>(null)
const txLoading = ref(false)
const txType = ref<number | undefined>(undefined)
const txRows = ref<MemberTransactionVO[]>([])
const txTotal = ref(0)
const txPageNum = ref(1)
const txPageSize = ref(10)

async function loadTx() {
  if (!detail.value) return
  txLoading.value = true
  try {
    const data = await memberApi.transactions(detail.value.id, {
      type: txType.value,
      pageNum: txPageNum.value,
      pageSize: txPageSize.value
    })
    txRows.value = data.list
    txTotal.value = data.total
  } finally {
    txLoading.value = false
  }
}

function searchTx() {
  txPageNum.value = 1
  loadTx()
}

async function openDetail(row: MemberVO) {
  detail.value = row
  detailVisible.value = true
  txType.value = undefined
  txPageNum.value = 1
  await loadTx()
}

onMounted(async () => {
  await loadStores()
  await load()
})
</script>

<template>
  <PageShell
    title="会员管理"
    subtitle="会员按门店隔离；模拟充值仅用于演示，不接真实支付通道，不进交班与报表"
    :icon="Avatar"
  >
    <template #actions>
      <el-button v-if="canManage" type="primary" data-testid="create-btn" @click="openCreate">
        新增会员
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
        <el-option v-for="store in stores" :key="store.id" :label="store.storeName" :value="store.id" />
      </el-select>
      <el-input
        v-model="keyword"
        class="filter-keyword"
        placeholder="手机号或姓名"
        clearable
        data-testid="keyword-input"
        @keyup.enter="search"
      />
      <el-select
        v-model="statusFilter"
        class="filter-status"
        placeholder="全部状态"
        clearable
        data-testid="status-filter"
        @change="search"
      >
        <el-option label="正常" :value="1" />
        <el-option label="停用" :value="0" />
      </el-select>
      <el-button type="primary" data-testid="search-btn" @click="search">查询</el-button>
      <el-button data-testid="reset-btn" @click="resetFilter">重置</el-button>
      <span class="total-hint">共 {{ total }} 位会员</span>
    </div>

    <div data-testid="member-table">
      <el-table v-loading="loading" :data="rows" border stripe row-key="id">
        <el-table-column prop="phone" label="手机号" min-width="120" />
        <el-table-column prop="name" label="姓名" min-width="92" />
        <el-table-column prop="storeName" label="门店" min-width="96" />
        <el-table-column label="余额" min-width="90">
          <template #default="{ row }">¥{{ money(row.balance) }}</template>
        </el-table-column>
        <el-table-column label="累计充值" min-width="92">
          <template #default="{ row }">¥{{ money(row.totalRecharge) }}</template>
        </el-table-column>
        <el-table-column label="累计净消费" min-width="96">
          <template #default="{ row }">¥{{ money(row.totalPay) }}</template>
        </el-table-column>
        <el-table-column label="状态" min-width="74">
          <template #default="{ row }">
            <el-tag :type="row.status === MEMBER_STATUS.ENABLED ? 'success' : 'info'">
              {{ row.statusLabel }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="开卡时间" min-width="158">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" min-width="172" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :data-testid="`recharge-${row.phone}`"
              @click="openRecharge(row as MemberVO)"
            >
              充值
            </el-button>
            <el-button
              link
              type="primary"
              :data-testid="`transactions-${row.phone}`"
              @click="openDetail(row as MemberVO)"
            >
              流水
            </el-button>
            <el-button
              v-if="canManage"
              link
              :type="row.status === MEMBER_STATUS.ENABLED ? 'danger' : 'success'"
              :data-testid="`toggle-${row.phone}`"
              @click="toggle(row as MemberVO)"
            >
              {{ row.status === MEMBER_STATUS.ENABLED ? '停用' : '启用' }}
            </el-button>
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

    <el-dialog v-model="createVisible" title="新增会员（开卡）" width="420px" data-testid="create-dialog">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-width="80px">
        <el-form-item label="手机号" prop="phone">
          <el-input v-model="createForm.phone" placeholder="11 位大陆手机号" data-testid="form-phone" />
        </el-form-item>
        <el-form-item label="姓名" prop="name">
          <el-input v-model="createForm.name" placeholder="会员姓名" data-testid="form-name" />
        </el-form-item>
        <p class="hint">开卡余额固定 0.00，不自动充值；同门店手机号不可重复（含停用）。</p>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" data-testid="create-submit" @click="submitCreate">
          确认开卡
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="rechargeVisible" title="模拟充值" width="420px" data-testid="recharge-dialog">
      <p class="dialog-target" v-if="rechargeTarget">
        会员：{{ rechargeTarget.name }}（{{ rechargeTarget.phone }}） · 当前余额 ¥{{ money(rechargeTarget.balance) }}
      </p>
      <el-input-number
        v-model="rechargeAmount"
        :min="0.01"
        :max="50000"
        :step="10"
        :precision="2"
        size="large"
        data-testid="recharge-amount"
      />
      <p class="hint">
        金额范围 0.01–50000.00、最多两位小数；<b>模拟充值</b>只增加余额与累计充值并写 RECHARGE 流水，
        不写 payment_record、不进交班、不进报表，不接任何真实支付通道。
      </p>
      <template #footer>
        <el-button @click="rechargeVisible = false">取消</el-button>
        <el-button type="primary" :loading="recharging" data-testid="recharge-submit" @click="confirmRecharge">
          确认充值（模拟）
        </el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="detailVisible" title="会员详情与余额流水" size="860px" data-testid="detail-drawer">
      <div v-if="detail" class="detail-head" data-testid="detail-summary">
        <span><b>{{ detail.name }}</b>（{{ detail.phone }}）</span>
        <span>门店：{{ detail.storeName }}</span>
        <span>余额 ¥{{ money(detail.balance) }}</span>
        <span>累计充值 ¥{{ money(detail.totalRecharge) }}</span>
        <span>累计净消费 ¥{{ money(detail.totalPay) }}</span>
        <el-tag :type="detail.status === MEMBER_STATUS.ENABLED ? 'success' : 'info'">{{ detail.statusLabel }}</el-tag>
      </div>

      <div class="filters">
        <el-select
          v-model="txType"
          class="filter-status"
          placeholder="全部流水类型"
          clearable
          data-testid="tx-type-filter"
          @change="searchTx"
        >
          <el-option v-for="item in MEMBER_TX_TYPES" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
        <el-button type="primary" data-testid="tx-search-btn" @click="searchTx">查询流水</el-button>
        <span class="total-hint">共 {{ txTotal }} 条</span>
      </div>

      <div data-testid="tx-table">
        <el-table v-loading="txLoading" :data="txRows" border stripe row-key="id">
          <el-table-column prop="typeLabel" label="类型" min-width="76" />
          <el-table-column label="金额" min-width="90">
            <template #default="{ row }">¥{{ money(row.amount) }}</template>
          </el-table-column>
          <el-table-column label="变动后余额" min-width="100">
            <template #default="{ row }">¥{{ money(row.balanceAfter) }}</template>
          </el-table-column>
          <el-table-column prop="orderNo" label="订单号" min-width="150">
            <template #default="{ row }">{{ row.orderNo || '—' }}</template>
          </el-table-column>
          <el-table-column prop="refundNo" label="退款单号" min-width="160">
            <template #default="{ row }">{{ row.refundNo || '—' }}</template>
          </el-table-column>
          <el-table-column prop="operatorName" label="操作人" min-width="90" />
          <el-table-column label="时间" min-width="150">
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
        </el-table>
      </div>

      <el-pagination
        v-model:current-page="txPageNum"
        v-model:page-size="txPageSize"
        class="pager"
        background
        layout="total, prev, pager, next"
        :total="txTotal"
        @current-change="loadTx"
      />
    </el-drawer>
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

.hint {
  margin: 10px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

.dialog-target {
  margin: 0 0 10px;
  color: var(--el-text-color-primary);
}

.detail-head {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 16px;
  align-items: center;
  margin-bottom: 12px;
  padding: 10px 12px;
  background: var(--el-fill-color-light);
  border-radius: 8px;
  font-size: 14px;
}
</style>
