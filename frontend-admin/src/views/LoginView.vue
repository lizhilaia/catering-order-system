<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index'
import type { FormInstance, FormRules } from 'element-plus'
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
    <el-card class="login-card" shadow="always">
      <div class="login-title">连锁餐饮 · 管理端</div>
      <div class="login-subtitle">总部 / 店长 / 收银员统一入口</div>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @keyup.enter="submit">
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" placeholder="请输入用户名" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="请输入密码"
            autocomplete="current-password"
          />
        </el-form-item>
        <el-button type="primary" class="login-btn" :loading="submitting" @click="submit">登录</el-button>
      </el-form>

      <div class="login-hint">演示账号：admin / manager01 / cashier01（口令见交付说明）</div>
    </el-card>
  </div>
</template>

<style scoped>
.login-page {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  background: linear-gradient(135deg, #f5f7fa 0%, #e4ecf7 100%);
}

.login-card {
  width: 380px;
  padding: 8px 12px;
}

.login-title {
  font-size: 20px;
  font-weight: 600;
  text-align: center;
}

.login-subtitle {
  margin: 6px 0 24px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  text-align: center;
}

.login-btn {
  width: 100%;
}

.login-hint {
  margin-top: 16px;
  font-size: 12px;
  color: var(--el-text-color-placeholder);
  text-align: center;
}
</style>