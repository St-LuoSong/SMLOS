<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Monitor, Moon, Sparkles, Sun } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { useThemeStore, type ThemeMode } from '@/stores/theme'
import { extractApiError } from '@/services/http'

const router = useRouter()
const authStore = useAuthStore()
const appStore = useAppStore()
const themeStore = useThemeStore()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const form = reactive({
  username: '',
  nickname: '',
  email: '',
  password: '',
  confirmPassword: '',
  inviteCode: '',
})

const isInviteOnly = computed(() => appStore.registrationMode === 'INVITE_ONLY')

const rules = computed<FormRules>(() => ({
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 3, max: 32, message: '用户名长度须在 3 到 32 位之间', trigger: 'blur' },
    {
      pattern: /^[a-zA-Z0-9_.-]+$/,
      message: '仅允许字母、数字、下划线、点或连字符',
      trigger: 'blur',
    },
  ],
  email: [{ type: 'email', message: '邮箱格式不正确', trigger: 'blur' }],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 8, max: 72, message: '密码长度须在 8 到 72 位之间', trigger: 'blur' },
  ],
  confirmPassword: [
    { required: true, message: '请再次确认密码', trigger: 'blur' },
    {
      validator: (_rule, value, callback) => {
        if (value !== form.password) {
          callback(new Error('两次输入的密码不一致'))
        } else {
          callback()
        }
      },
      trigger: 'blur',
    },
  ],
  inviteCode: isInviteOnly.value
    ? [{ required: true, message: '当前为邀请码注册模式，请填写有效邀请码', trigger: 'blur' }]
    : [],
}))

const themeCycle: ThemeMode[] = ['system', 'light', 'dark']

function cycleTheme() {
  const nextIdx = (themeCycle.indexOf(themeStore.mode) + 1) % themeCycle.length
  themeStore.setMode(themeCycle[nextIdx] ?? 'system')
}

onMounted(() => {
  void appStore.loadSystemMeta()
})

async function handleSubmit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    await authStore.register({
      username: form.username.trim(),
      password: form.password,
      nickname: form.nickname.trim() || undefined,
      email: form.email.trim() || undefined,
      inviteCode: form.inviteCode.trim() || undefined,
    })
    ElMessage.success('注册成功，已自动登录')
    await router.replace('/')
  } catch (error) {
    ElMessage.error(extractApiError(error, '注册失败，请检查输入信息'))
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
          <h1 class="brand-title">创建 {{ appStore.brandName }} 账号</h1>
          <p class="brand-subtitle">
            {{ isInviteOnly ? '当前已开启邀请码准入模式' : '当前处于开放自主注册模式' }}
          </p>
        </div>
      </div>

      <el-alert
        v-if="isInviteOnly"
        title="管理员已开启邀请码注册，请联系管理员获取有效邀请码。"
        type="info"
        :closable="false"
        show-icon
        class="invite-banner"
      />

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        size="large"
        @submit.prevent="handleSubmit"
      >
        <el-form-item label="用户名" prop="username">
          <el-input
            v-model="form.username"
            placeholder="3-32位字母、数字或下划线"
            autocomplete="username"
          />
        </el-form-item>

        <div class="form-row">
          <el-form-item label="显示昵称（选填）" prop="nickname">
            <el-input v-model="form.nickname" placeholder="默认同用户名" />
          </el-form-item>
          <el-form-item label="邮箱（选填）" prop="email">
            <el-input v-model="form.email" placeholder="name@example.com" />
          </el-form-item>
        </div>

        <el-form-item v-if="isInviteOnly" label="邀请码" prop="inviteCode">
          <el-input v-model="form.inviteCode" placeholder="例如 SMLOS-XXXXXXXX" />
        </el-form-item>

        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="至少 8 位字符"
            autocomplete="new-password"
          />
        </el-form-item>

        <el-form-item label="确认密码" prop="confirmPassword">
          <el-input
            v-model="form.confirmPassword"
            type="password"
            show-password
            placeholder="再次输入密码"
            autocomplete="new-password"
            @keyup.enter="handleSubmit"
          />
        </el-form-item>

        <el-button
          type="primary"
          class="submit-btn"
          :loading="submitting"
          native-type="submit"
        >
          注册并登录
        </el-button>
      </el-form>

      <div class="auth-footer">
        <span>已有账号？</span>
        <router-link to="/login" class="auth-link">返回登录</router-link>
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
}

.auth-theme-btn:hover {
  border-color: var(--color-primary);
  background-color: var(--color-hover);
}

.auth-card {
  width: 100%;
  max-width: 480px;
  padding: 32px 32px 24px;
  border-radius: var(--radius-lg);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-popover);
}

.auth-brand {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 20px;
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
  font-size: 19px;
  font-weight: 700;
  color: var(--color-text);
}

.brand-subtitle {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.invite-banner {
  margin-bottom: 16px;
}

.form-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.submit-btn {
  width: 100%;
  margin-top: 8px;
  height: 42px;
  font-weight: 600;
}

.auth-footer {
  margin-top: 18px;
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
