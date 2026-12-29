<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Eye, EyeOff, Lock, User } from 'lucide-vue-next'
import AuthLayout from '@/layouts/AuthLayout.vue'
import { useAuthStore } from '@/stores/auth'
import { extractApiError } from '@/services/http'
import { isElectronDesktop } from '@/utils/desktop'

const REMEMBER_ACCOUNT_KEY = 'smlos-remembered-account'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const desktopMode = isElectronDesktop()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const rememberMe = ref(false)
const showPassword = ref(false)
const inlineError = ref('')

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

function handleForgotPassword() {
  void ElMessageBox.alert(
    '当前版本暂未开通邮件自动找回密码。请联系系统管理员协助重置密码；若仍可登录，也可进入「个人中心 → 账号安全」修改密码。',
    '忘记密码',
    { confirmButtonText: '知道了' },
  )
}

async function handleSubmit() {
  inlineError.value = ''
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
    const rawMsg = extractApiError(error, '登录失败，请检查账号或密码')
    const isNetworkIssue =
      rawMsg.includes('无法连接') ||
      rawMsg.includes('超时') ||
      rawMsg.includes('ECONNREFUSED') ||
      rawMsg.includes('502')
    inlineError.value = isNetworkIssue
      ? desktopMode
        ? '连接服务失败，请检查网络或按 Ctrl+Shift+S 核对服务地址'
        : '连接服务失败，请检查网络或确认后端服务已启动'
      : rawMsg
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <AuthLayout subtitle="智能课程知识管理与 AI 辅助学习平台" card-width="400px">
    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      :hide-required-asterisk="true"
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
          @input="inlineError = ''"
        >
          <template #prefix>
            <User :size="15" class="input-icon" />
          </template>
        </el-input>
      </el-form-item>

      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          :type="showPassword ? 'text' : 'password'"
          placeholder="请输入登录密码"
          autocomplete="current-password"
          @input="inlineError = ''"
          @keyup.enter="handleSubmit"
        >
          <template #prefix>
            <Lock :size="15" class="input-icon" />
          </template>
          <template #suffix>
            <button
              type="button"
              class="pwd-eye-btn"
              :title="showPassword ? '隐藏密码' : '显示密码'"
              @click="showPassword = !showPassword"
            >
              <EyeOff v-if="showPassword" :size="15" />
              <Eye v-else :size="15" />
            </button>
          </template>
        </el-input>
      </el-form-item>

      <div class="form-options-row">
        <el-checkbox v-model="rememberMe">记住我</el-checkbox>
        <button type="button" class="forgot-link" @click="handleForgotPassword">
          忘记密码？
        </button>
      </div>

      <el-button
        type="primary"
        class="calm-submit-btn"
        :loading="submitting"
        native-type="submit"
      >
        立即登录
      </el-button>

      <p v-if="inlineError" class="login-error-tip" role="alert">
        {{ inlineError }}
      </p>
    </el-form>

    <div class="auth-switch-row">
      <span>还没有账号？</span>
      <router-link to="/register" class="auth-link">前往注册</router-link>
    </div>
  </AuthLayout>
</template>

<style scoped>
.login-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.login-form :deep(.el-form-item__label) {
  font-size: 13px;
  font-weight: 500;
  color: var(--color-text);
  padding-bottom: 6px;
  line-height: 1.3;
}

.login-form :deep(.el-input__wrapper) {
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  box-shadow: 0 0 0 1px var(--color-border) inset;
  transition: background-color 0.16s ease, box-shadow 0.16s ease;
}

.login-form :deep(.el-input__wrapper:hover) {
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--color-primary) 42%, var(--color-border)) inset;
}

.login-form :deep(.el-input__wrapper.is-focus) {
  background-color: var(--color-surface);
  box-shadow: 0 0 0 1.5px var(--color-primary) inset;
}

.input-icon {
  color: var(--color-text-muted);
}

.pwd-eye-btn {
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 2px;
  cursor: pointer;
}

.pwd-eye-btn:hover {
  color: var(--color-text);
}

.form-options-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: -2px 0 18px;
}

.forgot-link {
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 13px;
  cursor: pointer;
  padding: 0;
}

.forgot-link:hover {
  color: var(--color-primary);
}

.calm-submit-btn {
  width: 100%;
  height: 42px;
  border: none;
  border-radius: 10px;
  font-size: 14.5px;
  font-weight: 600;
  letter-spacing: 0.02em;
  background: var(--color-primary);
  transition: background-color 0.16s ease;
}

.calm-submit-btn:hover {
  background: var(--color-primary-hover);
}

.login-error-tip {
  margin: 10px 0 0;
  font-size: 12.5px;
  color: var(--color-danger);
  text-align: center;
  line-height: 1.45;
}

.auth-switch-row {
  margin-top: 2px;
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
