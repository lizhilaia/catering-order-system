<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, HomeFilled, Shop, User } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import { menusFor } from '@/router/menus'
import PageShell from '@/components/PageShell.vue'
import StatCard from '@/components/StatCard.vue'

/**
 * 管理后台首页：工作台（欢迎区 + 身份信息 + 快捷入口）。
 *
 * 刻意不调用任何业务接口：/admin 对 admin:* / store:manage / report:view 三类权限可见，
 * 店长能进这一页但未必有 report:view，调报表接口会 403 反而把首页打成错误页。
 * 这里只用 /api/auth/me 已带回的身份信息与菜单权限，纯前端渲染。
 */
const router = useRouter()
const userStore = useUserStore()

/** 快捷入口的一句话说明；未登记的菜单回落到标题本身 */
const DESCRIPTIONS: Record<string, string> = {
  '/admin/stores': '门店信息与营业状态',
  '/admin/tables': '桌台状态与桌码',
  '/admin/dish-categories': '菜品分类与排序',
  '/admin/dishes': '菜品、规格与库存',
  '/admin/orders': '订单查询与退款',
  '/admin/accounts': '员工账号与角色',
  '/admin/reports': '营业额与订单统计',
  '/admin/reviews': '顾客评价与评分',
  '/pos': '开单、改单与结算',
  '/kds': '接单与出餐'
}

const shortcuts = computed(() =>
  menusFor(userStore.user)
    .filter((node) => node.path !== '/admin')
    .map((node) => ({
      path: node.path,
      title: node.title,
      description: DESCRIPTIONS[node.path] ?? node.title,
      icon: node.icon
    }))
)

const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 6) return '凌晨好'
  if (hour < 12) return '早上好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})
</script>

<template>
  <PageShell title="管理后台" subtitle="门店、桌台、菜品、订单与账号的统一入口" :icon="HomeFilled">
    <section class="hero">
      <div class="hero-text">
        <h2 class="hero-title">{{ greeting }}，{{ userStore.displayName }}</h2>
        <p class="hero-sub">
          当前以「{{ userStore.user?.roleName }}」身份在
          <strong>{{ userStore.storeLabel }}</strong> 操作。可访问的功能见下方快捷入口。
        </p>
      </div>
    </section>

    <div class="identity">
      <StatCard label="所属门店" :value="userStore.storeLabel" :icon="Shop" tone="primary" />
      <StatCard label="角色" :value="userStore.user?.roleName ?? '-'" :icon="User" tone="info" />
      <StatCard label="可访问模块" :value="`${shortcuts.length} 个`" :icon="HomeFilled" tone="success" />
    </div>

    <section class="shortcuts">
      <h3 class="section-title">快捷入口</h3>
      <div class="shortcut-grid">
        <button
          v-for="item in shortcuts"
          :key="item.path"
          class="shortcut"
          type="button"
          @click="router.push(item.path)"
        >
          <span class="shortcut-icon">
            <el-icon><component :is="item.icon" /></el-icon>
          </span>
          <span class="shortcut-body">
            <span class="shortcut-title">{{ item.title }}</span>
            <span class="shortcut-desc">{{ item.description }}</span>
          </span>
          <el-icon class="shortcut-arrow"><ArrowRight /></el-icon>
        </button>
      </div>
    </section>
  </PageShell>
</template>

<style scoped>
.hero {
  padding: var(--space-5) var(--space-6);
  border-radius: var(--radius-lg);
  background: linear-gradient(135deg, var(--brand-50) 0%, var(--brand-100) 100%);
  border: 1px solid var(--brand-200);
}

.hero-title {
  margin: 0 0 var(--space-2);
  font-size: var(--text-xl);
  font-weight: 600;
  color: var(--brand-700);
}

.hero-sub {
  margin: 0;
  font-size: var(--text-base);
  color: var(--el-text-color-regular);
}

.identity {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: var(--space-4);
}

.section-title {
  margin: 0 0 var(--space-3);
  font-size: var(--text-md);
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.shortcut-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: var(--space-4);
}

.shortcut {
  display: flex;
  align-items: center;
  gap: var(--space-4);
  padding: var(--space-4) var(--space-5);
  text-align: left;
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-xs);
  cursor: pointer;
  transition:
    box-shadow var(--el-transition-duration-fast, 0.2s) ease,
    border-color var(--el-transition-duration-fast, 0.2s) ease,
    transform var(--el-transition-duration-fast, 0.2s) ease;
}

.shortcut:hover {
  border-color: var(--el-color-primary);
  box-shadow: var(--shadow-md);
  transform: translateY(-2px);
}

.shortcut-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 40px;
  height: 40px;
  border-radius: var(--radius-md);
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-size: var(--text-lg);
}

.shortcut-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1;
}

.shortcut-title {
  font-size: var(--text-base);
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.shortcut-desc {
  font-size: var(--text-xs);
  color: var(--el-text-color-secondary);
}

.shortcut-arrow {
  flex-shrink: 0;
  color: var(--el-text-color-placeholder);
  font-size: var(--text-sm);
}

.shortcut:hover .shortcut-arrow {
  color: var(--el-color-primary);
}
</style>
