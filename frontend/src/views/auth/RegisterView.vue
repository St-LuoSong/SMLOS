<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { KeyRound, Lock, Mail, Smile, User } from 'lucide-vue-next'
import AuthLayout from '@/layouts/AuthLayout.vue'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { extractApiError } from '@/services/http'

const router = useRouter()
const authStore = useAuthStore()
const appStore = useAppStore()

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
  <AuthLayout
    :title="`创建 ${appStore.brandName} 账号`"
    :subtitle="isInviteOnly ? '当前已开启邀请码准入模式' : '开放注册中，开启智能课程知识管理之旅'"
    card-width="464px"
  >
    <el-alert
      v-if="isInviteOnly"
      title="管理员已开启邀请码注册，请填写管理员发放的有效邀请码。"
      type="info"
      :closable="false"
      show-icon
      class="invite-banner"
    />

    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      :hide-required-asterisk="true"
      label-position="top"
      size="large"
      class="register-form"
      @submit.prevent="handleSubmit"
    >
      <el-form-item label="用户名" prop="username">
        <el-input
          v-model="form.username"
          placeholder="3-32位字母、数字或下划线"
          autocomplete="username"
        >
          <template #prefix>
            <User :size="16" class="input-icon" />
          </template>
        </el-input>
      </el-form-item>

      <div class="form-row">
        <el-form-item label="显示昵称（选填）" prop="nickname">
          <el-input v-model="form.nickname" placeholder="默认同用户名">
            <template #prefix>
              <Smile :size="16" class="input-icon" />
            </template>
          </el-input>
        </el-form-item>

        <el-form-item label="邮箱（选填）" prop="email">
          <el-input v-model="form.email" placeholder="name@example.com">
            <template #prefix>
              <Mail :size="16" class="input-icon" />
            </template>
          </el-input>
        </el-form-item>
      </div>

      <el-form-item v-if="isInviteOnly" label="邀请码" prop="inviteCode">
        <el-input v-model="form.inviteCode" placeholder="例如 SMLOS-XXXXXXXX">
          <template #prefix>
            <KeyRound :size="16" class="input-icon" />
          </template>
        </el-input>
      </el-form-item>

      <div class="form-row">
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="至少 8 位字符"
            autocomplete="new-password"
          >
            <template #prefix>
              <Lock :size="16" class="input-icon" />
            </template>
          </el-input>
        </el-form-item>

        <el-form-item label="确认密码" prop="confirmPassword">
          <el-input
            v-model="form.confirmPassword"
            type="password"
            show-password
            placeholder="再次输入密码"
            autocomplete="new-password"
            @keyup.enter="handleSubmit"
          >
            <template #prefix>
              <Lock :size="16" class="input-icon" />
            </template>
          </el-input>
        </el-form-item>
      </div>

      <el-button
        type="primary"
        class="gradient-submit-btn"
        :loading="submitting"
        native-type="submit"
      >
        注册并登录
      </el-button>
    </el-form>

    <div class="auth-switch-row">
      <span>已有账号？</span>
      <router-link to="/login" class="auth-link">返回登录</router-link>
    </div>
  </AuthLayout>
</template>

<style scoped>
.invite-banner {
  margin-bottom: 16px;
}

.register-form :deep(.el-form-item__label) {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
  padding-bottom: 5px;
}

.register-form :deep(.el-input__wrapper) {
  border-radius: 10px;
}

.input-icon {
  color: var(--color-text-muted);
}

.form-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.gradient-submit-btn {
  width: 100%;
  height: 44px;
  margin-top: 6px;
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

.auth-switch-row {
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

.auth-link:hover {
  text-decoration: underline;
}

@media (max-width: 560px) {
  .form-row {
    grid-template-columns: 1fr;
  }
}
</style>
