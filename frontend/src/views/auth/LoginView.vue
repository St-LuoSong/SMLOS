<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Lock, User } from 'lucide-vue-next'
import AuthLayout from '@/layouts/AuthLayout.vue'
import { useAuthStore } from '@/stores/auth'
import { extractApiError } from '@/services/http'

const REMEMBER_ACCOUNT_KEY = 'smlos-remembered-account'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const rememberMe = ref(false)

const form = reactive({
  account: '',
  password: '',
})

const rules: FormRules = {
  account: [{ required: true, message: '请输入用户名或邮箱', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
}

onMounted(() => {
  const savedAccount = localStorage.getItem(REMEMBER_ACCOUNT_KEY)
  if (savedAccount) {
    form.account = savedAccount
    rememberMe.value = true
  }
})

async function handleSubmit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    const trimmedAccount = form.account.trim()
    await authStore.login({
      account: trimmedAccount,
      password: form.password,
    })

    if (rememberMe.value) {
      localStorage.setItem(REMEMBER_ACCOUNT_KEY, trimmedAccount)
    } else {
      localStorage.removeItem(REMEMBER_ACCOUNT_KEY)
    }

    ElMessage.success('登录成功')
    const redirect =
      typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/')
        ? route.query.redirect
        : '/'
    await router.replace(redirect)
  } catch (error) {
    ElMessage.error(extractApiError(error, '登录失败，请检查账号或密码'))
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <AuthLayout subtitle="智能课程知识管理与 AI 辅助学习平台" card-width="428px">
    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      label-position="top"
      size="large"
      class="login-form"
      @submit.prevent="handleSubmit"
    >
      <el-form-item label="用户名或邮箱" prop="account">
        <el-input
          v-model="form.account"
          placeholder="请输入用户名或绑定邮箱"
          autocomplete="username"
        >
          <template #prefix>
            <User :size="16" class="input-icon" />
          </template>
        </el-input>
      </el-form-item>

      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          type="password"
          show-password
          placeholder="请输入登录密码"
          autocomplete="current-password"
          @keyup.enter="handleSubmit"
        >
          <template #prefix>
            <Lock :size="16" class="input-icon" />
          </template>
        </el-input>
      </el-form-item>

      <div class="form-options-row">
        <el-checkbox v-model="rememberMe">记住我</el-checkbox>
      </div>

      <el-button
        type="primary"
        class="gradient-submit-btn"
        :loading="submitting"
        native-type="submit"
      >
        立即登录
      </el-button>
    </el-form>

    <div class="auth-switch-row">
      <span>还没有账号？</span>
      <router-link to="/register" class="auth-link">前往注册</router-link>
    </div>
  </AuthLayout>
</template>

<style scoped>
.login-form :deep(.el-form-item__label) {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
  padding-bottom: 6px;
}

.login-form :deep(.el-input__wrapper) {
  border-radius: 10px;
}

.input-icon {
  color: var(--color-text-muted);
}

.form-options-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: -4px 0 18px;
}

.gradient-submit-btn {
  width: 100%;
  height: 44px;
  border: none;
  border-radius: 10px;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.04em;
  background: linear-gradient(90deg, #5d52f2 0%, #3b6ff5 100%);
  box-shadow: 0 10px 22px rgba(74, 98, 242, 0.3);
  transition: transform var(--transition-fast), box-shadow var(--transition-fast),
    filter var(--transition-fast);
}

.gradient-submit-btn:hover {
  filter: brightness(1.06);
  transform: translateY(-1px);
  box-shadow: 0 12px 26px rgba(74, 98, 242, 0.38);
}

.gradient-submit-btn:active {
  transform: translateY(0);
}

.auth-switch-row {
  margin-top: 20px;
  text-align: center;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.auth-link {
  color: var(--color-primary);
  font-weight: 600;
  margin-left: 6px;
}

.auth-link:hover {
  text-decoration: underline;
}
</style>
