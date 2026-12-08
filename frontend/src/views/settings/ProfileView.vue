<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  AlertTriangle,
  Check,
  Copy,
  KeyRound,
  Laptop,
  Monitor,
  Moon,
  Plus,
  RefreshCw,
  Shield,
  Sun,
  Trash2,
  User,
} from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { useThemeStore, type ThemeMode } from '@/stores/theme'
import { extractApiError } from '@/services/http'
import {
  changeUserPassword,
  createInviteCode,
  deleteCurrentAccount,
  fetchAdminSettings,
  fetchInviteCodes,
  fetchUserSessions,
  revokeUserSession,
  toggleInviteCode,
  updateAdminSettings,
  updateUserPreferences,
  updateUserProfile,
  type InviteCodeItem,
  type UserSessionItem,
} from '@/services/auth'

const router = useRouter()
const authStore = useAuthStore()
const appStore = useAppStore()
const themeStore = useThemeStore()

const activeTab = ref('profile')

// --- 个人资料 ---
const profileFormRef = ref<FormInstance>()
const savingProfile = ref(false)
const profileForm = reactive({
  nickname: '',
  email: '',
  avatarUrl: '',
  bio: '',
})

const profileRules: FormRules = {
  nickname: [
    { required: true, message: '昵称不能为空', trigger: 'blur' },
    { max: 64, message: '昵称长度不能超过 64 位', trigger: 'blur' },
  ],
  email: [{ type: 'email', message: '邮箱格式不正确', trigger: 'blur' }],
}

// --- 外观与偏好 ---
const savingPreferences = ref(false)
const prefForm = reactive({
  themePreference: 'system' as ThemeMode,
  emailNotification: true,
  taskCompletionNotice: true,
  profileVisibleToGroup: true,
})

const themeCards: { value: ThemeMode; title: string; desc: string }[] = [
  { value: 'system', title: '跟随系统', desc: '自动响应操作系统浅色/深色外观（无偏好时默认浅色）' },
  { value: 'light', title: '日间浅色', desc: '清爽高辨识度学习工作台，适合日间阅读与刷题' },
  { value: 'dark', title: '夜间深色', desc: '低蓝光深邃深海蓝表面，适合夜间专注学习' },
]

// --- 安全与设备会话 ---
const passwordFormRef = ref<FormInstance>()
const savingPassword = ref(false)
const passwordForm = reactive({
  currentPassword: '',
  newPassword: '',
  confirmPassword: '',
})

const passwordRules: FormRules = {
  currentPassword: [{ required: true, message: '请输入当前密码', trigger: 'blur' }],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 8, max: 72, message: '新密码长度须在 8 到 72 位之间', trigger: 'blur' },
  ],
  confirmPassword: [
    { required: true, message: '请确认新密码', trigger: 'blur' },
    {
      validator: (_rule, value, callback) => {
        if (value !== passwordForm.newPassword) {
          callback(new Error('两次输入的新密码不一致'))
        } else {
          callback()
        }
      },
      trigger: 'blur',
    },
  ],
}

const sessions = ref<UserSessionItem[]>([])
const loadingSessions = ref(false)
const revokingSessionId = ref<string | null>(null)

// --- 账号注销 ---
const deleteDialogVisible = ref(false)
const deletePassword = ref('')
const deletingAccount = ref(false)

// --- 管理员系统设置与邀请码 ---
const loadingAdmin = ref(false)
const savingAdminSettings = ref(false)
const adminSettingsForm = reactive({
  brandName: 'SMLOS 智学助手',
  registrationMode: 'OPEN' as 'OPEN' | 'INVITE_ONLY',
  largeDocPageThreshold: 50,
})

const inviteCodes = ref<InviteCodeItem[]>([])
const inviteDialogVisible = ref(false)
const creatingInvite = ref(false)
const newInviteForm = reactive({
  code: '',
  maxUses: 5,
  validDays: 30 as number | null,
})

const displayName = computed(() => authStore.user?.nickname || authStore.user?.username || '用户')
const avatarLetter = computed(() => displayName.value.slice(0, 1).toUpperCase())

function syncFormsFromUser() {
  const user = authStore.user
  if (!user) return
  profileForm.nickname = user.nickname || ''
  profileForm.email = user.email || ''
  profileForm.avatarUrl = user.avatarUrl || ''
  profileForm.bio = user.bio || ''

  prefForm.themePreference = user.themePreference || themeStore.mode
  prefForm.emailNotification = user.preferences?.emailNotification ?? true
  prefForm.taskCompletionNotice = user.preferences?.taskCompletionNotice ?? true
  prefForm.profileVisibleToGroup = user.preferences?.profileVisibleToGroup ?? true
}

function formatDateTime(raw: string | null): string {
  if (!raw) return '永久有效'
  return raw.replace('T', ' ').slice(0, 19)
}

async function handleSaveProfile() {
  const valid = await profileFormRef.value?.validate().catch(() => false)
  if (!valid) return

  savingProfile.value = true
  try {
    const updated = await updateUserProfile({
      nickname: profileForm.nickname.trim(),
      email: profileForm.email.trim() || undefined,
      avatarUrl: profileForm.avatarUrl.trim() || undefined,
      bio: profileForm.bio.trim() || undefined,
    })
    authStore.setUser(updated)
    ElMessage.success('个人资料已更新')
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存个人资料失败'))
  } finally {
    savingProfile.value = false
  }
}

async function handleSelectTheme(mode: ThemeMode) {
  prefForm.themePreference = mode
  themeStore.setMode(mode)
  await handleSavePreferences(true)
}

async function handleSavePreferences(silentSuccess = false) {
  savingPreferences.value = true
  try {
    const updated = await updateUserPreferences({
      themePreference: prefForm.themePreference,
      emailNotification: prefForm.emailNotification,
      taskCompletionNotice: prefForm.taskCompletionNotice,
      profileVisibleToGroup: prefForm.profileVisibleToGroup,
    })
    authStore.setUser(updated)
    if (!silentSuccess) {
      ElMessage.success('外观与偏好设置已保存')
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存偏好设置失败'))
  } finally {
    savingPreferences.value = false
  }
}

async function handleChangePassword() {
  const valid = await passwordFormRef.value?.validate().catch(() => false)
  if (!valid) return

  savingPassword.value = true
  try {
    const result = await changeUserPassword({
      currentPassword: passwordForm.currentPassword,
      newPassword: passwordForm.newPassword,
    })
    passwordForm.currentPassword = ''
    passwordForm.newPassword = ''
    passwordForm.confirmPassword = ''
    ElMessage.success(
      result.revokedOtherSessions > 0
        ? `密码修改成功，已自动下线其余 ${result.revokedOtherSessions} 台设备`
        : '密码修改成功',
    )
    await loadSessions()
  } catch (error) {
    ElMessage.error(extractApiError(error, '修改密码失败'))
  } finally {
    savingPassword.value = false
  }
}

async function loadSessions() {
  loadingSessions.value = true
  try {
    sessions.value = await fetchUserSessions()
  } catch (error) {
    ElMessage.error(extractApiError(error, '获取在线设备会话失败'))
  } finally {
    loadingSessions.value = false
  }
}

async function handleRevokeSession(item: UserSessionItem) {
  const confirmText = item.current
    ? '注销当前设备会话后将立即退出登录，是否继续？'
    : '确定要强制下线该设备会话吗？'
  try {
    await ElMessageBox.confirm(confirmText, '撤销设备会话', {
      type: 'warning',
      confirmButtonText: '确认下线',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }

  revokingSessionId.value = item.id
  try {
    await revokeUserSession(item.id)
    if (item.current) {
      authStore.clearSession()
      ElMessage.success('当前会话已退出')
      await router.replace('/login')
      return
    }
    ElMessage.success('设备会话已下线')
    await loadSessions()
  } catch (error) {
    ElMessage.error(extractApiError(error, '撤销会话失败'))
  } finally {
    revokingSessionId.value = null
  }
}

async function handleDeleteAccount() {
  if (!deletePassword.value.trim()) {
    ElMessage.warning('请输入当前密码以确认注销')
    return
  }
  deletingAccount.value = true
  try {
    await deleteCurrentAccount(deletePassword.value)
    deleteDialogVisible.value = false
    authStore.clearSession()
    ElMessage.success('账号已注销')
    await router.replace('/login')
  } catch (error) {
    ElMessage.error(extractApiError(error, '注销账号失败'))
  } finally {
    deletingAccount.value = false
  }
}

async function loadAdminData() {
  if (!authStore.isAdmin) return
  loadingAdmin.value = true
  try {
    const [settings, codes] = await Promise.all([fetchAdminSettings(), fetchInviteCodes()])
    adminSettingsForm.brandName = settings.brandName
    adminSettingsForm.registrationMode = settings.registrationMode
    adminSettingsForm.largeDocPageThreshold = settings.largeDocPageThreshold
    inviteCodes.value = codes
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载系统管理配置失败'))
  } finally {
    loadingAdmin.value = false
  }
}

async function handleSaveAdminSettings() {
  savingAdminSettings.value = true
  try {
    const saved = await updateAdminSettings({
      brandName: adminSettingsForm.brandName.trim(),
      registrationMode: adminSettingsForm.registrationMode,
      largeDocPageThreshold: adminSettingsForm.largeDocPageThreshold,
    })
    adminSettingsForm.brandName = saved.brandName
    adminSettingsForm.registrationMode = saved.registrationMode
    adminSettingsForm.largeDocPageThreshold = saved.largeDocPageThreshold
    await appStore.loadSystemMeta()
    ElMessage.success('系统全局设置已更新并实时生效')
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存系统设置失败'))
  } finally {
    savingAdminSettings.value = false
  }
}

async function handleCreateInviteCode() {
  creatingInvite.value = true
  try {
    await createInviteCode({
      code: newInviteForm.code.trim() || undefined,
      maxUses: newInviteForm.maxUses,
      validDays: newInviteForm.validDays || null,
    })
    inviteDialogVisible.value = false
    newInviteForm.code = ''
    newInviteForm.maxUses = 5
    newInviteForm.validDays = 30
    ElMessage.success('邀请码已创建')
    inviteCodes.value = await fetchInviteCodes()
  } catch (error) {
    ElMessage.error(extractApiError(error, '创建邀请码失败'))
  } finally {
    creatingInvite.value = false
  }
}

async function handleToggleInvite(item: InviteCodeItem) {
  try {
    const updated = await toggleInviteCode(item.id)
    const idx = inviteCodes.value.findIndex((c) => c.id === item.id)
    if (idx !== -1) {
      inviteCodes.value[idx] = updated
    }
    ElMessage.success(updated.enabled ? '已启用邀请码' : '已禁用邀请码')
  } catch (error) {
    ElMessage.error(extractApiError(error, '切换邀请码状态失败'))
  }
}

async function copyInviteCode(code: string) {
  try {
    await navigator.clipboard.writeText(code)
    ElMessage.success(`已复制邀请码：${code}`)
  } catch {
    ElMessage.info(`邀请码：${code}`)
  }
}

watch(activeTab, (tab) => {
  if (tab === 'security') {
    void loadSessions()
  } else if (tab === 'admin' && authStore.isAdmin) {
    void loadAdminData()
  }
})

onMounted(async () => {
  try {
    await authStore.refreshUser()
  } catch {
    // 使用已有缓存
  }
  syncFormsFromUser()
  if (authStore.isAdmin) {
    void loadAdminData()
  }
})
</script>

<template>
  <div class="profile-page">
    <!-- 顶部个人名片卡片 -->
    <section class="identity-card">
      <div class="identity-left">
        <img
          v-if="authStore.user?.avatarUrl"
          :src="authStore.user.avatarUrl"
          :alt="displayName"
          class="avatar-img"
        />
        <div v-else class="avatar-fallback">{{ avatarLetter }}</div>

        <div>
          <div class="identity-title-row">
            <h2 class="identity-name">{{ displayName }}</h2>
            <span class="role-pill" :class="{ 'is-admin': authStore.isAdmin }">
              <Shield v-if="authStore.isAdmin" :size="12" />
              <User v-else :size="12" />
              {{ authStore.isAdmin ? '系统管理员' : '普通用户' }}
            </span>
          </div>
          <p class="identity-meta">
            <span>@{{ authStore.user?.username }}</span>
            <span v-if="authStore.user?.email">· {{ authStore.user.email }}</span>
          </p>
          <p v-if="authStore.user?.bio" class="identity-bio">{{ authStore.user.bio }}</p>
        </div>
      </div>

      <div class="identity-stats">
        <div class="stat-box">
          <span class="stat-value">{{ authStore.user?.ownedKbCount ?? 0 }}</span>
          <span class="stat-label">名下知识库</span>
        </div>
        <div class="stat-box">
          <span class="stat-value">{{ authStore.user?.sharedKbCount ?? 0 }}</span>
          <span class="stat-label">共享工作组库</span>
        </div>
      </div>
    </section>

    <!-- 主内容选项卡 -->
    <section class="settings-panel">
      <el-tabs v-model="activeTab">
        <!-- Tab 1: 个人资料 -->
        <el-tab-pane label="个人资料" name="profile">
          <el-form
            ref="profileFormRef"
            :model="profileForm"
            :rules="profileRules"
            label-position="top"
            class="narrow-form"
          >
            <el-form-item label="登录用户名">
              <el-input :model-value="authStore.user?.username" disabled />
            </el-form-item>

            <div class="grid-2">
              <el-form-item label="显示昵称" prop="nickname">
                <el-input v-model="profileForm.nickname" placeholder="请输入昵称" />
              </el-form-item>
              <el-form-item label="绑定邮箱" prop="email">
                <el-input v-model="profileForm.email" placeholder="name@example.com" />
              </el-form-item>
            </div>

            <el-form-item label="头像地址（URL，留空使用首字母头像）" prop="avatarUrl">
              <el-input v-model="profileForm.avatarUrl" placeholder="https://..." />
            </el-form-item>

            <el-form-item label="个人简介" prop="bio">
              <el-input
                v-model="profileForm.bio"
                type="textarea"
                :rows="3"
                maxlength="500"
                show-word-limit
                placeholder="介绍一下你的专业方向或备考目标"
              />
            </el-form-item>

            <el-button type="primary" :loading="savingProfile" @click="handleSaveProfile">
              保存资料
            </el-button>
          </el-form>
        </el-tab-pane>

        <!-- Tab 2: 外观与偏好 -->
        <el-tab-pane label="外观与偏好" name="appearance">
          <div class="section-block">
            <h3 class="block-title">界面主题（实时同步至账号）</h3>
            <div class="theme-grid">
              <button
                v-for="card in themeCards"
                :key="card.value"
                type="button"
                class="theme-card"
                :class="{ 'is-selected': prefForm.themePreference === card.value }"
                @click="handleSelectTheme(card.value)"
              >
                <div class="theme-card-head">
                  <span class="theme-card-icon">
                    <Sun v-if="card.value === 'light'" :size="18" />
                    <Moon v-else-if="card.value === 'dark'" :size="18" />
                    <Monitor v-else :size="18" />
                  </span>
                  <span class="theme-card-title">{{ card.title }}</span>
                  <Check v-if="prefForm.themePreference === card.value" :size="16" class="check-icon" />
                </div>
                <p class="theme-card-desc">{{ card.desc }}</p>
              </button>
            </div>
          </div>

          <div class="section-block">
            <h3 class="block-title">通知与隐私偏好</h3>
            <div class="pref-list">
              <div class="pref-row">
                <div>
                  <div class="pref-name">异步解析与任务完成通知</div>
                  <div class="pref-desc">文档解析、索引或试卷生成完成时在工作台提醒</div>
                </div>
                <el-switch v-model="prefForm.taskCompletionNotice" />
              </div>

              <div class="pref-row">
                <div>
                  <div class="pref-name">邮件通知</div>
                  <div class="pref-desc">允许向绑定邮箱发送安全提醒与重要通知</div>
                </div>
                <el-switch v-model="prefForm.emailNotification" />
              </div>

              <div class="pref-row">
                <div>
                  <div class="pref-name">向工作组成员公开个人简介</div>
                  <div class="pref-desc">关闭后仅在协作空间展示昵称与头像</div>
                </div>
                <el-switch v-model="prefForm.profileVisibleToGroup" />
              </div>
            </div>

            <el-button
              type="primary"
              :loading="savingPreferences"
              style="margin-top: 16px"
              @click="handleSavePreferences(false)"
            >
              保存偏好设置
            </el-button>
          </div>
        </el-tab-pane>

        <!-- Tab 3: 安全与设备会话 -->
        <el-tab-pane label="安全与设备" name="security">
          <div class="section-block">
            <h3 class="block-title">
              <KeyRound :size="16" />
              修改登录密码
            </h3>
            <el-form
              ref="passwordFormRef"
              :model="passwordForm"
              :rules="passwordRules"
              label-position="top"
              class="narrow-form"
            >
              <el-form-item label="当前密码" prop="currentPassword">
                <el-input v-model="passwordForm.currentPassword" type="password" show-password />
              </el-form-item>
              <div class="grid-2">
                <el-form-item label="新密码（至少 8 位）" prop="newPassword">
                  <el-input v-model="passwordForm.newPassword" type="password" show-password />
                </el-form-item>
                <el-form-item label="确认新密码" prop="confirmPassword">
                  <el-input v-model="passwordForm.confirmPassword" type="password" show-password />
                </el-form-item>
              </div>
              <el-button type="primary" :loading="savingPassword" @click="handleChangePassword">
                更新密码并下线其他设备
              </el-button>
            </el-form>
          </div>

          <div class="section-block">
            <div class="block-header-row">
              <h3 class="block-title">
                <Laptop :size="16" />
                活跃设备会话
              </h3>
              <el-button size="small" :loading="loadingSessions" @click="loadSessions">
                <RefreshCw :size="13" style="margin-right: 4px" />
                刷新
              </el-button>
            </div>

            <el-table :data="sessions" v-loading="loadingSessions" style="width: 100%">
              <el-table-column label="设备 / 浏览器" min-width="220">
                <template #default="{ row }">
                  <div class="session-device">
                    <span class="device-text">{{ row.deviceInfo || 'Unknown Device' }}</span>
                    <el-tag v-if="row.current" size="small" type="success">当前设备</el-tag>
                  </div>
                </template>
              </el-table-column>
              <el-table-column prop="ipAddress" label="IP 地址" width="140" />
              <el-table-column label="最近活跃" width="175">
                <template #default="{ row }">{{ formatDateTime(row.lastActiveAt) }}</template>
              </el-table-column>
              <el-table-column label="操作" width="110" align="right">
                <template #default="{ row }">
                  <el-button
                    type="danger"
                    link
                    :loading="revokingSessionId === row.id"
                    @click="handleRevokeSession(row)"
                  >
                    {{ row.current ? '退出' : '下线' }}
                  </el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>

          <div class="danger-zone">
            <div class="danger-head">
              <AlertTriangle :size="18" />
              <div>
                <div class="danger-title">注销当前账号</div>
                <div class="danger-desc">
                  注销后账号将立即失效且不可恢复。若名下存在已共享给工作组的知识库，系统将强制拦截注销，请先转让知识库所有权或解散共享。
                </div>
              </div>
            </div>
            <el-button type="danger" plain @click="deleteDialogVisible = true">
              <Trash2 :size="14" style="margin-right: 6px" />
              申请注销账号
            </el-button>
          </div>
        </el-tab-pane>

        <!-- Tab 4: 系统管理（仅 ADMIN 可见） -->
        <el-tab-pane v-if="authStore.isAdmin" label="系统管理" name="admin">
          <div class="section-block" v-loading="loadingAdmin">
            <h3 class="block-title">品牌与注册准入设置</h3>
            <el-form :model="adminSettingsForm" label-position="top" class="narrow-form">
              <el-form-item label="系统展示品牌名称">
                <el-input v-model="adminSettingsForm.brandName" placeholder="SMLOS 智学助手" />
              </el-form-item>

              <div class="grid-2">
                <el-form-item label="用户注册准入模式">
                  <el-radio-group v-model="adminSettingsForm.registrationMode">
                    <el-radio-button value="OPEN">开放自主注册</el-radio-button>
                    <el-radio-button value="INVITE_ONLY">邀请码注册</el-radio-button>
                  </el-radio-group>
                </el-form-item>

                <el-form-item label="超大文档手动确认阈值（页数）">
                  <el-input-number
                    v-model="adminSettingsForm.largeDocPageThreshold"
                    :min="5"
                    :max="2000"
                    :step="10"
                  />
                </el-form-item>
              </div>

              <el-button
                type="primary"
                :loading="savingAdminSettings"
                @click="handleSaveAdminSettings"
              >
                保存全局配置
              </el-button>
            </el-form>
          </div>

          <div class="section-block">
            <div class="block-header-row">
              <h3 class="block-title">邀请码管理</h3>
              <el-button type="primary" size="small" @click="inviteDialogVisible = true">
                <Plus :size="14" style="margin-right: 4px" />
                生成邀请码
              </el-button>
            </div>

            <el-table :data="inviteCodes" style="width: 100%">
              <el-table-column label="邀请码" min-width="180">
                <template #default="{ row }">
                  <div class="code-cell">
                    <code class="invite-code-text">{{ row.code }}</code>
                    <el-button link size="small" @click="copyInviteCode(row.code)">
                      <Copy :size="13" />
                    </el-button>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="已用 / 上限" width="120">
                <template #default="{ row }">{{ row.usedCount }} / {{ row.maxUses }}</template>
              </el-table-column>
              <el-table-column label="有效期至" width="175">
                <template #default="{ row }">{{ formatDateTime(row.expiresAt) }}</template>
              </el-table-column>
              <el-table-column label="状态" width="110">
                <template #default="{ row }">
                  <el-tag v-if="row.expired" type="info" size="small">已过期</el-tag>
                  <el-tag v-else-if="row.usedCount >= row.maxUses" type="warning" size="small">
                    已用尽
                  </el-tag>
                  <el-tag v-else-if="row.enabled" type="success" size="small">有效</el-tag>
                  <el-tag v-else type="danger" size="small">已禁用</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="100" align="right">
                <template #default="{ row }">
                  <el-button link type="primary" @click="handleToggleInvite(row)">
                    {{ row.enabled ? '禁用' : '启用' }}
                  </el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </el-tab-pane>
      </el-tabs>
    </section>

    <!-- 注销确认弹窗 -->
    <el-dialog v-model="deleteDialogVisible" title="确认注销账号" width="440px">
      <p class="dialog-warn-text">
        此操作将立即终止所有登录设备并永久注销当前账号。若您名下存在已共享给工作组的知识库，注销请求将被系统拒绝。
      </p>
      <el-input
        v-model="deletePassword"
        type="password"
        show-password
        placeholder="请输入当前登录密码以确认"
      />
      <template #footer>
        <el-button @click="deleteDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="deletingAccount" @click="handleDeleteAccount">
          确认永久注销
        </el-button>
      </template>
    </el-dialog>

    <!-- 生成邀请码弹窗 -->
    <el-dialog v-model="inviteDialogVisible" title="创建注册邀请码" width="420px">
      <el-form :model="newInviteForm" label-position="top">
        <el-form-item label="自定义邀请码（留空自动随机生成）">
          <el-input v-model="newInviteForm.code" placeholder="如 FALL-2026" />
        </el-form-item>
        <div class="grid-2">
          <el-form-item label="最大可使用次数">
            <el-input-number v-model="newInviteForm.maxUses" :min="1" :max="10000" />
          </el-form-item>
          <el-form-item label="有效期（天，留空永久）">
            <el-input-number v-model="newInviteForm.validDays" :min="1" :max="365" />
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="inviteDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creatingInvite" @click="handleCreateInviteCode">
          创建
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.profile-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
  max-width: 1080px;
}

.identity-card {
  padding: 24px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
}

.identity-left {
  display: flex;
  align-items: center;
  gap: 18px;
}

.avatar-img,
.avatar-fallback {
  width: 64px;
  height: 64px;
  border-radius: 16px;
  flex-shrink: 0;
}

.avatar-img {
  object-fit: cover;
  border: 1px solid var(--color-border);
}

.avatar-fallback {
  background: linear-gradient(135deg, var(--color-primary), var(--color-accent));
  color: #ffffff;
  font-size: 26px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
}

.identity-title-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.identity-name {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--color-text);
}

.role-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  padding: 2px 10px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.role-pill.is-admin {
  background-color: var(--color-primary-soft);
  border-color: transparent;
  color: var(--color-primary);
  font-weight: 600;
}

.identity-meta {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--color-text-secondary);
  display: flex;
  gap: 6px;
}

.identity-bio {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--color-text-muted);
}

.identity-stats {
  display: flex;
  gap: 14px;
}

.stat-box {
  min-width: 112px;
  padding: 12px 16px;
  border-radius: var(--radius-sm);
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
}

.stat-value {
  font-size: 20px;
  font-weight: 700;
  color: var(--color-text);
  font-family: var(--font-mono);
}

.stat-label {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.settings-panel {
  padding: 20px 24px 28px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}

.narrow-form {
  max-width: 640px;
  margin-top: 8px;
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.section-block {
  margin-bottom: 28px;
}

.block-header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.block-title {
  margin: 0 0 14px;
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.block-header-row .block-title {
  margin-bottom: 0;
}

.theme-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}

.theme-card {
  text-align: left;
  padding: 16px;
  border-radius: var(--radius-md);
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  cursor: pointer;
  transition: border-color var(--transition-fast), background-color var(--transition-fast);
}

.theme-card:hover {
  border-color: var(--color-primary);
  background-color: var(--color-hover);
}

.theme-card.is-selected {
  border-color: var(--color-primary);
  background-color: var(--color-primary-soft);
}

.theme-card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--color-text);
  font-weight: 600;
  font-size: 14px;
}

.theme-card-icon {
  display: inline-flex;
  color: var(--color-primary);
}

.check-icon {
  margin-left: auto;
  color: var(--color-primary);
}

.theme-card-desc {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--color-text-secondary);
}

.pref-list {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  overflow: hidden;
}

.pref-row {
  padding: 14px 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  border-bottom: 1px solid var(--color-border);
}

.pref-row:last-child {
  border-bottom: none;
}

.pref-name {
  font-size: 14px;
  font-weight: 500;
  color: var(--color-text);
}

.pref-desc {
  margin-top: 2px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.session-device {
  display: flex;
  align-items: center;
  gap: 8px;
}

.device-text {
  font-size: 13px;
  color: var(--color-text);
  word-break: break-all;
}

.danger-zone {
  padding: 18px 20px;
  border-radius: var(--radius-md);
  border: 1px solid var(--color-danger);
  background-color: rgba(223, 90, 102, 0.06);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.danger-head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  color: var(--color-danger);
  max-width: 680px;
}

.danger-title {
  font-size: 14px;
  font-weight: 600;
}

.danger-desc {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--color-text-secondary);
}

.code-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.invite-code-text {
  font-family: var(--font-mono);
  font-size: 13px;
  padding: 2px 8px;
  border-radius: 6px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text);
}

.dialog-warn-text {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--color-text-secondary);
}

@media (max-width: 768px) {
  .theme-grid,
  .grid-2 {
    grid-template-columns: 1fr;
  }
}
</style>
