<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Monitor, Moon, Sparkles, Sun } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { useThemeStore, type ThemeMode } from '@/stores/theme'
import { extractApiError } from '@/services/http'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const appStore = useAppStore()
const themeStore = useThemeStore()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const form = reactive({
  account: '',
  password: '',
})

const rules: FormRules = {
  account: [{ required: true, message: '请输入用户名或邮箱', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
}

const themeCycle: ThemeMode[] = ['system', 'light', 'dark']

function cycleTheme() {
  const nextIdx = (themeCycle.indexOf(themeStore.mode) + 1) % themeCycle.length
  themeStore.setMode(themeCycle[nextIdx] ?? 'system')
}

async function handleSubmit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    await authStore.login({
      account: form.account.trim(),
      password: form.password,
    })
    ElMessage.success('登录成功')
    const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/')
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
  <div class="auth-page">
    <button type="button" class="auth-theme-btn" title="切换外观主题" @click="cycleTheme">
      <Sun v-if="themeStore.mode === 'light'" :size="16" />
      <Moon v-else-if="themeStore.mode === 'dark'" :size="16" />
      <Monitor v-else :size="16" />
      <span>
        {{
          themeStore.mode === 'system'
            ? '跟随系统'
            : themeStore.mode === 'dark'
              ? '夜间深色'
              : '日间浅色'
        }}
      </span>
    </button>

    <div class="auth-card">
      <div class="auth-brand">
        <span class="brand-badge">
          <Sparkles :size="20" />
        </span>
        <div>
          <h1 class="brand-title">{{ appStore.brandName }}</h1>
          <p class="brand-subtitle">智能课程知识管理与 AI 辅助学习平台</p>
        </div>
      </div>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        size="large"
        @submit.prevent="handleSubmit"
      >
        <el-form-item label="用户名或邮箱" prop="account">
          <el-input
            v-model="form.account"
            placeholder="请输入用户名或绑定邮箱"
            autocomplete="username"
          />
        </el-form-item>

        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="请输入登录密码"
            autocomplete="current-password"
            @keyup.enter="handleSubmit"
          />
        </el-form-item>

        <el-button
          type="primary"
          class="submit-btn"
          :loading="submitting"
          native-type="submit"
        >
          立即登录
        </el-button>
      </el-form>

      <div class="auth-footer">
        <span>还没有账号？</span>
        <router-link to="/register" class="auth-link">前往注册</router-link>
      </div>
    </div>
  </div>
</template>

<style scoped>
.auth-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  position: relative;
  background: radial-gradient(
      circle at top right,
      var(--color-primary-soft),
      transparent 45%
    ),
    radial-gradient(circle at bottom left, var(--color-accent-soft), transparent 45%),
    var(--color-app-bg);
}

.auth-theme-btn {
  position: fixed;
  top: 20px;
  right: 24px;
  height: 36px;
  padding: 0 14px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  cursor: pointer;
  transition: border-color var(--transition-fast), background-color var(--transition-fast);
}

.auth-theme-btn:hover {
  border-color: var(--color-primary);
  background-color: var(--color-hover);
}

.auth-card {
  width: 100%;
  max-width: 420px;
  padding: 36px 32px 28px;
  border-radius: var(--radius-lg);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-popover);
}

.auth-brand {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 28px;
}

.brand-badge {
  width: 42px;
  height: 42px;
  border-radius: 12px;
  background: linear-gradient(135deg, var(--color-primary), var(--color-accent));
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.brand-title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--color-text);
}

.brand-subtitle {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.submit-btn {
  width: 100%;
  margin-top: 8px;
  height: 42px;
  font-weight: 600;
}

.auth-footer {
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
</style>
