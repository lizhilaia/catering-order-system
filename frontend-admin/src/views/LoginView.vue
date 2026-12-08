<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index'
import type { FormInstance, FormRules } from 'element-plus'
import { Bowl, Lock, User } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import { landingPathForRole } from '@/router/landing'
import { ApiError } from '@/api/http'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const form = reactive({ username: '', password: '' })

const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

/** 只放账号名，不放口令：仓库是公开的，明文口令留在交付说明里 */
const DEMO_ACCOUNTS = ['admin', 'manager01', 'cashier01']

const BRAND_POINTS = [
  '扫码点餐 · 后厨看板 · 收银结算一体化',
  '订单实时推送，断线自动补齐',
  '总部 / 门店两级权限隔离'
]

function fillUsername(username: string) {
  form.username = username
}

async function submit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    const user = await userStore.login(form.username.trim(), form.password)
    ElMessage.success('登录成功')
    // 优先回到原目标页；无目标时按角色取显式配置的默认路由
    const redirect = (route.query.redirect as string) || landingPathForRole(user.roleCode)
    await router.replace(redirect)
  } catch (error) {
    // 拦截器已按 HTTP 状态提示 400/401/403；这里只补充未覆盖的兜底
    if (!(error instanceof ApiError)) {
      ElMessage.error('登录失败，请稍后重试')
    }
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-panel">
      <section class="login-brand">
        <div class="brand-logo">
          <el-icon><Bowl /></el-icon>
        </div>
        <h1 class="brand-title">连锁餐饮 · 智能点餐系统</h1>
        <p class="brand-sub">总部 / 店长 / 收银员统一入口</p>
        <ul class="brand-points">
          <li v-for="point in BRAND_POINTS" :key="point">{{ point }}</li>
        </ul>
      </section>

      <section class="login-form">
        <h2 class="form-title">登录</h2>

        <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @keyup.enter="submit">
          <el-form-item label="用户名" prop="username">
            <el-input
              v-model="form.username"
              placeholder="请输入用户名"
              autocomplete="username"
              :prefix-icon="User"
            />
          </el-form-item>
          <el-form-item label="密码" prop="password">
            <el-input
              v-model="form.password"
              type="password"
              show-password
              placeholder="请输入密码"
              autocomplete="current-password"
              :prefix-icon="Lock"
            />
          </el-form-item>
          <el-button type="primary" class="login-btn" :loading="submitting" @click="submit">登录</el-button>
        </el-form>

        <div class="demo">
          <span class="demo-label">演示账号（口令见交付说明）</span>
          <div class="demo-chips">
            <button
              v-for="account in DEMO_ACCOUNTS"
              :key="account"
              class="demo-chip"
              type="button"
              @click="fillUsername(account)"
            >
              {{ account }}
            </button>
          </div>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: var(--space-6);
  background:
    radial-gradient(900px 500px at 12% 18%, var(--brand-100) 0%, transparent 60%),
    radial-gradient(700px 420px at 88% 82%, var(--brand-50) 0%, transparent 60%),
    var(--bg-page);
}

.login-panel {
  display: grid;
  grid-template-columns: 1.05fr 1fr;
  width: 100%;
  max-width: 920px;
  background: var(--bg-surface);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-lg);
  overflow: hidden;
}

.login-brand {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: var(--space-8);
  color: #fff;
  background: linear-gradient(145deg, var(--brand-500) 0%, var(--brand-700) 100%);
}

.brand-logo {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 48px;
  height: 48px;
  margin-bottom: var(--space-5);
  border-radius: var(--radius-md);
  background: rgba(255, 255, 255, 0.18);
  font-size: var(--text-xl);
}

.brand-title {
  margin: 0 0 var(--space-2);
  font-size: var(--text-2xl);
  font-weight: 700;
  line-height: 1.3;
}

.brand-sub {
  margin: 0 0 var(--space-6);
  font-size: var(--text-base);
  color: rgba(255, 255, 255, 0.82);
}

.brand-points {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  font-size: var(--text-sm);
  color: rgba(255, 255, 255, 0.9);
}

.brand-points li {
  position: relative;
  padding-left: var(--space-4);
}

.brand-points li::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0.55em;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.7);
}

.login-form {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: var(--space-8);
}

.form-title {
  margin: 0 0 var(--space-5);
  font-size: var(--text-xl);
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.login-btn {
  width: 100%;
  height: 40px;
  margin-top: var(--space-2);
}

.demo {
  margin-top: var(--space-6);
  padding-top: var(--space-4);
  border-top: 1px dashed var(--border-subtle);
}

.demo-label {
  display: block;
  margin-bottom: var(--space-2);
  font-size: var(--text-xs);
  color: var(--el-text-color-secondary);
}

.demo-chips {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.demo-chip {
  padding: 4px 12px;
  font-size: var(--text-xs);
  color: var(--brand-600);
  background: var(--brand-50);
  border: 1px solid var(--brand-200);
  border-radius: var(--radius-pill);
  cursor: pointer;
  transition: background var(--el-transition-duration-fast, 0.2s) ease;
}

.demo-chip:hover {
  background: var(--brand-100);
}

@media (max-width: 860px) {
  .login-panel {
    grid-template-columns: 1fr;
  }

  .login-brand {
    padding: var(--space-6);
  }

  .brand-points {
    display: none;
  }
}
</style>
