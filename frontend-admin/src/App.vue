<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import { computed } from 'vue'
import { useUserStore } from '@/stores/user'
import { menusFor } from '@/router/menus'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const isPlainPage = computed(() => route.meta.public === true)
const activePath = computed(() => route.path)
const menus = computed(() => menusFor(userStore.user))

async function logout() {
  await userStore.logout()
  await router.replace('/login')
}
</script>

<template>
  <router-view v-if="isPlainPage" />

  <el-container v-else class="shell">
    <el-aside width="220px" class="shell-aside">
      <div class="brand">连锁餐饮</div>
      <el-menu :default-active="activePath" router class="shell-menu">
        <el-menu-item v-for="item in menus" :key="item.path" :index="item.path">
          {{ item.title }}
        </el-menu-item>
      </el-menu>
    </el-aside>

    <el-container>
      <el-header class="shell-header">
        <span class="scope">{{ userStore.storeLabel }} · {{ userStore.user?.roleName }}</span>
        <div class="account">
          <span class="name">{{ userStore.displayName }}</span>
          <el-button link type="primary" @click="logout">退出</el-button>
        </div>
      </el-header>
      <el-main>
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.shell {
  min-height: 100vh;
}

.shell-aside {
  border-right: 1px solid var(--el-border-color-light);
  background: #fff;
}

.brand {
  height: 56px;
  line-height: 56px;
  padding: 0 20px;
  font-weight: 600;
  letter-spacing: 1px;
}

.shell-menu {
  border-right: none;
}

.shell-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--el-border-color-light);
  background: #fff;
  font-size: 14px;
  color: var(--el-text-color-secondary);
}

.account {
  display: flex;
  align-items: center;
  gap: 12px;
}

.name {
  color: var(--el-text-color-primary);
}
</style>