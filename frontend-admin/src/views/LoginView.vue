<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index'
import type { FormInstance, FormRules } from 'element-plus'
import { Bowl, CircleCheck, Lock, User } from '@element-plus/icons-vue'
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

const BRAND_POINTS = [
  '扫码点餐 · 后厨看板 · 收银结算一体化',
  '订单实时推送，断线自动补齐',
  '总部 / 门店两级权限隔离'
]

/** 演示账号：点击后直接填入用户名与密码，便于演示时快速切换角色。 */
const DEMO_ACCOUNTS = [
  { role: '总部管理员', username: 'admin', password: 'Admin@123' },
  { role: '店长', username: 'manager01', password: 'Store@123' },
  { role: '收银员', username: 'cashier01', password: 'Cashier@123' },
  // 二号店店长仅存在于开发库演示数据（demo_data.sql / reset_dev.sql）；init_data.sql 与测试库没有
  { role: '二号店店长', username: 'manager02', password: 'Store@123' }
]

function fillDemo(account: (typeof DEMO_ACCOUNTS)[number]) {
  form.username = account.username
  form.password = account.password
  formRef.value?.clearValidate()
  ElMessage.success(`已填入${account.role}演示账号：${account.username}`)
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
          <li v-for="point in BRAND_POINTS" :key="point" class="brand-point">
            <el-icon class="brand-point-icon"><CircleCheck /></el-icon>
            <span>{{ point }}</span>
          </li>
        </ul>
      </section>

      <section class="login-form">
        <h2 class="form-title">登录</h2>
        <p class="form-subtitle">欢迎回来，请使用门店账号登录</p>
        <span class="form-accent" aria-hidden="true"></span>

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

        <div class="demo-box" data-testid="demo-accounts">
          <div class="demo-head">
            <el-icon class="demo-icon"><CircleCheck /></el-icon>
            <span class="demo-title">演示账号</span>
          </div>
          <p class="demo-desc">点击角色自动填入账号与密码，再点「登录」</p>
          <div class="demo-chips">
            <button
              v-for="account in DEMO_ACCOUNTS"
              :key="account.username"
              type="button"
              class="demo-chip"
              :data-testid="`demo-chip-${account.username}`"
              @click="fillDemo(account)"
            >
              <span class="demo-chip-role">{{ account.role }}</span>
              <span class="demo-chip-user">{{ account.username }}</span>
            </button>
          </div>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  position: relative;
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: var(--space-6);
  overflow: hidden;
  background:
    radial-gradient(900px 520px at 10% 15%, var(--brand-100) 0%, transparent 62%),
    radial-gradient(720px 440px at 90% 85%, var(--brand-50) 0%, transparent 60%),
    var(--bg-page);
}

/* 极淡点阵纹理，仅作背景层次，不干扰表单阅读 */
.login-page::before {
  content: '';
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image: radial-gradient(rgba(232, 89, 12, 0.1) 1px, transparent 1px);
  background-size: 24px 24px;
  -webkit-mask-image: radial-gradient(ellipse at center, rgba(0, 0, 0, 0.7), transparent 70%);
  mask-image: radial-gradient(ellipse at center, rgba(0, 0, 0, 0.7), transparent 70%);
}

.login-panel {
  position: relative;
  z-index: 1;
  display: grid;
  grid-template-columns: 1.05fr 1fr;
  width: 100%;
  max-width: 960px;
  border: 1px solid var(--brand-100);
  border-radius: 20px;
  background: var(--bg-surface);
  box-shadow:
    0 24px 60px rgba(16, 24, 40, 0.12),
    0 4px 12px rgba(16, 24, 40, 0.06);
  overflow: hidden;
  animation: login-rise 0.35s ease-out both;
}

@keyframes login-rise {
  from {
    opacity: 0;
    transform: translateY(14px);
  }

  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.login-brand {
  position: relative;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 44px 40px;
  color: #fff;
  overflow: hidden;
  background: linear-gradient(150deg, var(--brand-500) 0%, var(--brand-700) 100%);
}

/* 右上柔光 + 左下双层圆环，纯装饰 */
.login-brand::before {
  content: '';
  position: absolute;
  top: -110px;
  right: -110px;
  width: 320px;
  height: 320px;
  border-radius: 50%;
  background: radial-gradient(circle at 30% 30%, rgba(255, 255, 255, 0.28), rgba(255, 255, 255, 0) 70%);
  pointer-events: none;
}

.login-brand::after {
  content: '';
  position: absolute;
  bottom: -140px;
  left: -100px;
  width: 280px;
  height: 280px;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.2);
  box-shadow:
    0 0 0 42px rgba(255, 255, 255, 0.05),
    0 0 0 84px rgba(255, 255, 255, 0.04);
  pointer-events: none;
}

.login-brand > * {
  position: relative;
  z-index: 1;
}

.brand-logo {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 56px;
  height: 56px;
  margin-bottom: var(--space-5);
  border: 1px solid rgba(255, 255, 255, 0.4);
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.18);
  box-shadow:
    inset 0 1px 0 rgba(255, 255, 255, 0.35),
    0 8px 20px rgba(120, 40, 0, 0.22);
  backdrop-filter: blur(6px);
  font-size: 26px;
}

.brand-title {
  margin: 0 0 10px;
  font-size: 30px;
  font-weight: 700;
  line-height: 1.25;
  letter-spacing: 0.5px;
}

.brand-sub {
  margin: 0 0 28px;
  font-size: 15px;
  letter-spacing: 0.3px;
  color: rgba(255, 255, 255, 0.86);
}

.brand-points {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.brand-point {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 14px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.12);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.14);
  backdrop-filter: blur(4px);
  font-size: 13px;
  line-height: 1.5;
  color: #fff;
  transition: transform 0.15s ease, background-color 0.15s ease;
}

.brand-point:hover {
  background: rgba(255, 255, 255, 0.17);
  transform: translateX(2px);
}

.brand-point-icon {
  flex: none;
  font-size: 16px;
  color: rgba(255, 255, 255, 0.92);
}

.login-form {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 40px 44px;
}

.form-title {
  margin: 0;
  font-size: 26px;
  font-weight: 700;
  line-height: 1.3;
  color: var(--el-text-color-primary);
}

.form-subtitle {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.form-accent {
  display: block;
  width: 36px;
  height: 3px;
  margin: 14px 0 22px;
  border-radius: 2px;
  background: linear-gradient(90deg, var(--brand-500), var(--brand-300));
}

.login-form :deep(.el-form-item) {
  margin-bottom: 18px;
}

.login-form :deep(.el-form-item__label) {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.4;
  color: var(--el-text-color-regular);
}

.login-form :deep(.el-input__wrapper) {
  padding: 4px 12px;
  border-radius: 10px;
  background: var(--bg-subtle);
  box-shadow: 0 0 0 1px var(--border-subtle) inset;
  transition: background-color 0.15s ease, box-shadow 0.15s ease;
}

.login-form :deep(.el-input__wrapper:hover) {
  background: #fff;
  box-shadow: 0 0 0 1px var(--brand-300) inset;
}

.login-form :deep(.el-input__wrapper.is-focus) {
  background: #fff;
  box-shadow:
    0 0 0 1px var(--brand-500) inset,
    0 0 0 3px rgba(232, 89, 12, 0.12);
}

.login-form :deep(.el-input__inner) {
  height: 36px;
  font-size: 14px;
}

.login-btn.el-button {
  width: 100%;
  height: 44px;
  margin-top: 6px;
  border: none;
  border-radius: 10px;
  background: linear-gradient(135deg, var(--brand-500) 0%, var(--brand-600) 100%);
  box-shadow: 0 6px 16px rgba(232, 89, 12, 0.28);
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 1px;
  transition: transform 0.15s ease, box-shadow 0.15s ease, filter 0.15s ease;
}

.login-btn.el-button:hover {
  background: linear-gradient(135deg, var(--brand-500) 0%, var(--brand-600) 100%);
  box-shadow: 0 8px 20px rgba(232, 89, 12, 0.34);
  filter: brightness(1.05);
  transform: translateY(-1px);
}

.login-btn.el-button:active {
  box-shadow: 0 4px 10px rgba(232, 89, 12, 0.26);
  transform: translateY(0);
}

.login-btn.el-button:focus-visible {
  outline: 3px solid rgba(232, 89, 12, 0.32);
  outline-offset: 2px;
}

.demo-box {
  margin-top: var(--space-5);
  padding: 14px 16px 16px;
  border: 1px solid var(--brand-100);
  border-radius: var(--radius-md);
  background: linear-gradient(180deg, #fffaf6 0%, var(--brand-50) 100%);
}

.demo-head {
  display: flex;
  align-items: center;
  gap: 6px;
}

.demo-icon {
  font-size: 15px;
  color: var(--brand-500);
}

.demo-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--brand-700);
}

.demo-desc {
  margin: 4px 0 12px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--el-text-color-secondary);
}

.demo-chips {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.demo-chip {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
  padding: 10px 12px;
  border: 1px solid var(--brand-200);
  border-radius: 10px;
  background: #fff;
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: transform 0.15s ease, border-color 0.15s ease, box-shadow 0.15s ease, background-color 0.15s ease;
}

.demo-chip:hover {
  border-color: var(--brand-400);
  background: #fffdfb;
  box-shadow: 0 6px 14px rgba(232, 89, 12, 0.14);
  transform: translateY(-2px);
}

.demo-chip:active {
  transform: translateY(0);
}

.demo-chip:focus-visible {
  outline: 3px solid rgba(232, 89, 12, 0.3);
  outline-offset: 2px;
}

.demo-chip-role {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.demo-chip-user {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

@media (max-width: 860px) {
  .login-page {
    padding: var(--space-4);
  }

  .login-panel {
    grid-template-columns: 1fr;
    max-width: 520px;
    border-radius: 16px;
  }

  .login-brand {
    padding: 26px 28px;
  }

  .brand-logo {
    width: 46px;
    height: 46px;
    margin-bottom: 12px;
    border-radius: 13px;
    font-size: 21px;
  }

  .brand-title {
    font-size: 23px;
  }

  .brand-sub {
    margin-bottom: 0;
    font-size: 13px;
  }

  .brand-points {
    display: none;
  }

  .login-form {
    padding: 26px 28px 30px;
  }
}

@media (max-width: 520px) {
  .demo-chips {
    grid-template-columns: 1fr;
  }
}

@media (prefers-reduced-motion: reduce) {
  .login-panel {
    animation: none;
  }

  .brand-point,
  .login-btn.el-button,
  .demo-chip {
    transition: none;
  }
}
</style>