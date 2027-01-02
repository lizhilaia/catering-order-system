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
            <span>{{ point }}</span>
          </li>
        </ul>
      </section>

      <section class="login-form">
        <h2 class="form-title">登录</h2>
        <p class="form-subtitle">使用总部或门店账号登录</p>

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
/*
 * I-26 去模板化：平面色块 + 1px 细边框 + 4px 小圆角。
 * 去掉渐变、光斑、点阵、玻璃拟态与投影；品牌暖橙只用于主按钮等动作强调。
 */
.login-page {
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: var(--space-6);
  overflow-x: hidden;
  background: #f4f5f7;
}

.login-panel {
  display: grid;
  grid-template-columns: 1.05fr 1fr;
  width: 100%;
  max-width: 960px;
  border: 1px solid #e3e5e8;
  border-radius: 4px;
  background: #fff;
  overflow: hidden;
}

/* 左栏：深炭灰纯色平面，无渐变无装饰圆 */
.login-brand {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 36px 40px;
  color: #fff;
  background: #1f2329;
}

.brand-logo {
  display: flex;
  align-items: center;
  margin-bottom: 16px;
  font-size: 32px;
  color: #e8590c;
}

.brand-title {
  margin: 0 0 8px;
  font-size: 26px;
  font-weight: 600;
  line-height: 1.3;
  letter-spacing: 0.5px;
  color: #fff;
}

.brand-sub {
  margin: 0 0 24px;
  font-size: 13px;
  letter-spacing: 0.3px;
  color: #b8bdc5;
}

.brand-points {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
}

/* 卖点改平铺列表行：1px 细线分隔，无玻璃胶囊与图标 */
.brand-point {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 0;
  border-top: 1px solid #2d323a;
  font-size: 13px;
  line-height: 1.5;
  color: #d5d9df;
}

.brand-point:last-child {
  border-bottom: 1px solid #2d323a;
}

.brand-point::before {
  content: '';
  flex: none;
  width: 4px;
  height: 4px;
  background: #e8590c;
}

.login-form {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 32px 40px;
  background: #fff;
}

.form-title {
  margin: 0;
  font-size: 24px;
  font-weight: 600;
  line-height: 1.3;
  color: #1f2329;
}

.form-subtitle {
  margin: 6px 0 20px;
  font-size: 13px;
  color: #646a73;
}

.login-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.login-form :deep(.el-form-item__label) {
  margin-bottom: 4px;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.4;
  color: #4e5560;
}

.login-form :deep(.el-input__wrapper) {
  padding: 2px 10px;
  border-radius: 4px;
  background: #fff;
  box-shadow: 0 0 0 1px #dcdfe5 inset;
  transition: box-shadow 0.15s ease;
}

.login-form :deep(.el-input__wrapper:hover) {
  box-shadow: 0 0 0 1px #f4ac86 inset;
}

.login-form :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px #e8590c inset;
}

.login-form :deep(.el-input__inner) {
  height: 36px;
  font-size: 14px;
}

.login-btn.el-button {
  width: 100%;
  height: 44px;
  margin-top: 2px;
  border: none;
  border-radius: 4px;
  background: #e8590c;
  box-shadow: none;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 1px;
}

.login-btn.el-button:hover,
.login-btn.el-button:focus {
  background: #d04a06;
}

.login-btn.el-button:active {
  background: #ba470a;
}

.login-btn.el-button:focus-visible {
  outline: 2px solid rgba(232, 89, 12, 0.4);
  outline-offset: 1px;
}

/* 演示账号：白底 1px 边框平面区块（去掉浅橙底盒中盒） */
.demo-box {
  margin-top: 16px;
  padding: 12px 14px 14px;
  border: 1px solid #e3e5e8;
  border-radius: 4px;
  background: #fff;
}

.demo-head {
  display: flex;
  align-items: center;
  gap: 6px;
}

.demo-title {
  font-size: 13px;
  font-weight: 600;
  color: #1f2329;
}

.demo-desc {
  margin: 4px 0 10px;
  font-size: 12px;
  line-height: 1.5;
  color: #646a73;
}

.demo-chips {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.demo-chip {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: 8px 10px;
  border: 1px solid #dcdfe5;
  border-radius: 3px;
  background: #fff;
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.demo-chip:hover {
  border-color: #e8590c;
  background: #fff7f2;
}

.demo-chip:focus-visible {
  outline: 2px solid rgba(232, 89, 12, 0.35);
  outline-offset: 1px;
}

.demo-chip-role {
  font-size: 13px;
  font-weight: 600;
  color: #1f2329;
}

.demo-chip-user {
  font-size: 12px;
  color: #646a73;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

/* 窄屏：上下堆叠（收起卖点列表），保证 375×812 下输入框与登录按钮都在可视区 */
@media (max-width: 860px) {
  .login-page {
    align-items: flex-start;
    padding: 12px;
  }

  .login-panel {
    grid-template-columns: 1fr;
    max-width: 520px;
  }

  .login-brand {
    padding: 18px 24px;
  }

  .brand-logo {
    margin-bottom: 6px;
    font-size: 26px;
  }

  .brand-title {
    margin-bottom: 4px;
    font-size: 20px;
  }

  .brand-sub {
    margin-bottom: 0;
    font-size: 12px;
  }

  .brand-points {
    display: none;
  }

  .login-form {
    padding: 18px 24px 22px;
  }

  .form-title {
    font-size: 20px;
  }

  .form-subtitle {
    margin: 4px 0 14px;
  }

  .demo-box {
    margin-top: 14px;
  }
}

@media (max-width: 520px) {
  .demo-chips {
    grid-template-columns: 1fr;
  }
}
</style>
