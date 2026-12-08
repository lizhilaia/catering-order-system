<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Bowl, Expand, Fold } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import { MENU_GROUPS, groupedMenus, menusFor, type MenuNode } from '@/router/menus'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const isPlainPage = computed(() => route.meta.public === true)
const activePath = computed(() => route.path)
const menus = computed(() => menusFor(userStore.user))
const groups = computed(() => groupedMenus(menus.value))

/**
 * 当前所在菜单项：子路由（/pos/order/5、/admin/dishes）也算在父菜单下，
 * 取路径最长的那一项，面包屑与高亮才不会跳。
 */
const activeNode = computed<MenuNode | undefined>(() =>
  menus.value
    .filter((node) => route.path === node.path || route.path.startsWith(`${node.path}/`))
    .sort((a, b) => b.path.length - a.path.length)[0]
)

const activeGroupTitle = computed(
  () => MENU_GROUPS.find((group) => group.key === activeNode.value?.group)?.title ?? ''
)

const pageTitle = computed(() => (route.meta.title as string | undefined) ?? '')
const collapsed = ref(false)
const avatarText = computed(() => (userStore.displayName || '?').slice(0, 1).toUpperCase())

async function logout() {
  await userStore.logout()
  await router.replace('/login')
}
</script>

<template>
  <router-view v-if="isPlainPage" />

  <div v-else class="shell">
    <aside class="shell-aside" :class="{ collapsed }">
      <div class="brand">
        <div class="brand-logo">
          <el-icon><Bowl /></el-icon>
        </div>
        <div v-if="!collapsed" class="brand-text">
          <span class="brand-name">连锁餐饮</span>
          <span class="brand-sub">智能点餐系统</span>
        </div>
      </div>

      <el-menu
        :default-active="activePath"
        :collapse="collapsed"
        :collapse-transition="false"
        router
        class="shell-menu"
      >
        <template v-for="group in groups" :key="group.key">
          <div v-if="!collapsed" class="menu-group">{{ group.title }}</div>
          <el-menu-item
            v-for="item in group.items"
            :key="item.path"
            :index="item.path"
            :title="item.title"
          >
            <el-icon><component :is="item.icon" /></el-icon>
            <span>{{ item.title }}</span>
          </el-menu-item>
        </template>
      </el-menu>

      <button
        class="collapse-btn"
        type="button"
        :title="collapsed ? '展开侧栏' : '收起侧栏'"
        @click="collapsed = !collapsed"
      >
        <el-icon>
          <Expand v-if="collapsed" />
          <Fold v-else />
        </el-icon>
      </button>
    </aside>

    <div class="shell-main">
      <header class="shell-header">
        <nav class="crumbs">
          <span v-if="activeGroupTitle">{{ activeGroupTitle }}</span>
          <span v-if="activeGroupTitle" class="crumb-sep">/</span>
          <span class="crumb-current">{{ pageTitle }}</span>
        </nav>

        <div class="header-right">
          <span class="scope">{{ userStore.storeLabel }} · {{ userStore.user?.roleName }}</span>
          <span class="avatar">{{ avatarText }}</span>
          <span class="name">{{ userStore.displayName }}</span>
          <el-button link type="primary" @click="logout">退出</el-button>
        </div>
      </header>

      <el-main class="shell-content">
        <router-view />
      </el-main>
    </div>
  </div>
</template>

<style scoped>
.shell {
  display: flex;
  min-height: 100vh;
}

/* 侧栏：深色底 + 主色高亮，与白色内容区拉开层次 */
.shell-aside {
  --aside-bg: #1f2329;
  --aside-text: #c9cdd4;
  --aside-text-dim: #7b818a;
  --aside-hover: #2a2f37;

  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  width: 220px;
  background: var(--aside-bg);
  transition: width 0.2s ease;
}

.shell-aside.collapsed {
  width: 64px;
}

.brand {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  height: 60px;
  padding: 0 var(--space-4);
  flex-shrink: 0;
}

.brand-logo {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 34px;
  height: 34px;
  border-radius: var(--radius-md);
  background: var(--el-color-primary);
  color: #fff;
  font-size: var(--text-lg);
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
  overflow: hidden;
}

.brand-name {
  font-size: 15px;
  font-weight: 600;
  color: #fff;
  white-space: nowrap;
}

.brand-sub {
  font-size: 11px;
  color: var(--aside-text-dim);
  white-space: nowrap;
}

.shell-menu {
  flex: 1;
  overflow-y: auto;
  border-right: none;
  --el-menu-bg-color: var(--aside-bg);
  --el-menu-text-color: var(--aside-text);
  --el-menu-active-color: #fff;
  --el-menu-hover-bg-color: var(--aside-hover);
  --el-menu-hover-text-color: #fff;
  --el-menu-item-height: 44px;
  --el-menu-border-color: transparent;
}

.menu-group {
  padding: var(--space-4) var(--space-5) var(--space-2);
  font-size: 11px;
  letter-spacing: 1px;
  color: var(--aside-text-dim);
}

.shell-menu :deep(.el-menu-item) {
  margin: 2px var(--space-2);
  border-radius: var(--radius-sm);
}

.shell-menu :deep(.el-menu-item.is-active) {
  background: var(--el-color-primary);
  color: #fff;
}

.collapse-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  height: 44px;
  border: none;
  border-top: 1px solid var(--aside-hover);
  background: transparent;
  color: var(--aside-text-dim);
  font-size: var(--text-md);
  cursor: pointer;
}

.collapse-btn:hover {
  color: #fff;
  background: var(--aside-hover);
}

.shell-main {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-width: 0;
}

.shell-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  height: 60px;
  padding: 0 var(--space-5);
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border-subtle);
  flex-shrink: 0;
}

.crumbs {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  font-size: var(--text-sm);
  color: var(--el-text-color-secondary);
  white-space: nowrap;
  overflow: hidden;
}

.crumb-sep {
  color: var(--el-text-color-placeholder);
}

.crumb-current {
  color: var(--el-text-color-primary);
}

.header-right {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-shrink: 0;
}

.scope {
  font-size: var(--text-sm);
  color: var(--el-text-color-secondary);
}

.avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-size: var(--text-sm);
  font-weight: 600;
}

.name {
  font-size: var(--text-base);
  color: var(--el-text-color-primary);
}

.shell-content {
  padding: var(--space-5);
}
</style>
