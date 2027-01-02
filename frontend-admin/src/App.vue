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
          <span class="scope">{{ userStore.storeLabel }}</span>
          <span class="sep" aria-hidden="true"></span>
          <span class="avatar">{{ avatarText }}</span>
          <span class="name">{{ userStore.displayName }}<template v-if="userStore.user?.roleName">（{{ userStore.user?.roleName }}）</template></span>
          <span class="sep" aria-hidden="true"></span>
          <el-button link class="logout" @click="logout">退出登录</el-button>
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

/* 侧栏：深色平面（I-26：208px，选中态深灰底 + 左侧 3px 橙竖条，不再整片橙填充） */
.shell-aside {
  --aside-bg: #1f2329;
  --aside-text: #b8bdc5;
  --aside-text-dim: #8a919b;
  --aside-hover: #2a2f37;
  --aside-active: #2b2f37;

  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  width: 208px;
  background: var(--aside-bg);
  transition: width 0.2s ease;
}

.shell-aside.collapsed {
  width: 64px;
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  height: 56px;
  padding: 0 18px;
  border-bottom: 1px solid #2d323a;
  flex-shrink: 0;
}

/* 品牌图标去底色：无底单色 Bowl，颜色用品牌暖橙 */
.brand-logo {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 28px;
  height: 28px;
  color: #e8590c;
  font-size: 24px;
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
  --el-menu-item-height: 40px;
  --el-menu-border-color: transparent;
}

.menu-group {
  padding: 12px 18px 4px;
  font-size: 11px;
  letter-spacing: 0.5px;
  color: var(--aside-text-dim);
}

/* 菜单项贴边铺满（margin 0 / 高 40px / 无圆角），对齐门店工具的平面导航 */
.shell-menu :deep(.el-menu-item) {
  margin: 0;
  height: 40px;
  line-height: 40px;
  border-radius: 0;
}

/* 选中态：深灰底 + 左侧 3px 橙竖条 + 白字（折叠态下竖条同样完整） */
.shell-menu :deep(.el-menu-item.is-active) {
  background: var(--aside-active);
  color: #fff;
  font-weight: 500;
  box-shadow: inset 3px 0 0 #e8590c;
}

.collapse-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  height: 44px;
  border: none;
  border-top: 1px solid #2b3038;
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
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  height: 48px;
  padding: 0 20px;
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border-subtle);
  flex-shrink: 0;
}

.crumbs {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #8a9099;
  white-space: nowrap;
  overflow: hidden;
}

.crumb-sep {
  color: var(--el-text-color-placeholder);
}

.crumb-current {
  color: #1f2329;
  font-weight: 500;
}

.header-right {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-shrink: 0;
}

.scope {
  font-size: 12px;
  color: #646a73;
}

.avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 4px;
  background: #eef0f3;
  color: #4e5560;
  font-size: 12px;
  font-weight: 600;
}

.name {
  font-size: 13px;
  font-weight: 500;
  color: #1f2329;
}

/* 顶栏右侧分隔线（门店 ｜ 姓名（角色） ｜ 退出登录） */
.sep {
  width: 1px;
  height: 12px;
  background: var(--border-subtle);
}

/* 退出改深灰常规文字，hover 才用主色（不再是橙色按钮感文字） */
.logout.el-button {
  color: #646a73;
  font-size: 13px;
  font-weight: 400;
}

.logout.el-button:hover {
  color: var(--el-color-primary);
}

.shell-content {
  padding: 16px 20px 20px;
}
</style>
