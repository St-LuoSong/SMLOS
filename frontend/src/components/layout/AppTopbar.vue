<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { LogOut, Monitor, Moon, Shield, Sun, UserCog } from 'lucide-vue-next'
import { useThemeStore, type ThemeMode } from '@/stores/theme'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { updateUserPreferences } from '@/services/auth'

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const appStore = useAppStore()
const authStore = useAuthStore()

const pageTitle = computed(() => (route.meta.title as string) || '学习工作台')
const pageGroup = computed(() => (route.meta.group as string) || '工作台')

const displayName = computed(() => authStore.user?.nickname || authStore.user?.username || '用户')
const avatarLetter = computed(() => displayName.value.slice(0, 1).toUpperCase())

const themeOptions: { value: ThemeMode; label: string }[] = [
  { value: 'system', label: '跟随系统' },
  { value: 'light', label: '日间浅色' },
  { value: 'dark', label: '夜间深色' },
]

async function handleThemeSelect(command: string | number | object) {
  if (command === 'system' || command === 'light' || command === 'dark') {
    themeStore.setMode(command)
    if (authStore.isAuthenticated) {
      try {
        const updated = await updateUserPreferences({ themePreference: command })
        authStore.setUser(updated)
      } catch {
        // 本地主题已生效，后端同步失败不打断用户
      }
    }
  }
}

async function handleUserCommand(command: string | number | object) {
  if (command === 'profile') {
    await router.push('/settings/profile')
  } else if (command === 'logout') {
    await authStore.logout()
    ElMessage.success('已安全退出登录')
    await router.replace('/login')
  }
}
</script>

<template>
  <header class="topbar">
    <div class="topbar-left">
      <span class="crumb-group">{{ pageGroup }}</span>
      <span class="crumb-sep">/</span>
      <h1 class="crumb-title">{{ pageTitle }}</h1>
    </div>

    <div class="topbar-right">
      <span class="version-pill">{{ appStore.version }}</span>

      <el-dropdown trigger="click" @command="handleThemeSelect">
        <button type="button" class="theme-trigger" title="切换外观主题">
          <Sun v-if="themeStore.mode === 'light'" :size="16" />
          <Moon v-else-if="themeStore.mode === 'dark'" :size="16" />
          <Monitor v-else :size="16" />
          <span class="theme-text">
            {{
              themeStore.mode === 'system'
                ? `跟随系统(${themeStore.resolvedTheme === 'dark' ? '深色' : '浅色'})`
                : themeStore.mode === 'dark'
                  ? '夜间深色'
                  : '日间浅色'
            }}
          </span>
        </button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item
              v-for="opt in themeOptions"
              :key="opt.value"
              :command="opt.value"
              :class="{ 'is-selected-theme': themeStore.mode === opt.value }"
            >
              {{ opt.label }}
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>

      <el-dropdown v-if="authStore.user" trigger="click" @command="handleUserCommand">
        <button type="button" class="user-trigger">
          <img
            v-if="authStore.user.avatarUrl"
            :src="authStore.user.avatarUrl"
            :alt="displayName"
            class="user-avatar-img"
          />
          <span v-else class="user-avatar-fallback">{{ avatarLetter }}</span>
          <span class="user-name">{{ displayName }}</span>
          <span v-if="authStore.isAdmin" class="role-badge">
            <Shield :size="11" />
            管理员
          </span>
        </button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="profile">
              <span class="dropdown-row">
                <UserCog :size="14" />
                个人中心与外观偏好
              </span>
            </el-dropdown-item>
            <el-dropdown-item divided command="logout">
              <span class="dropdown-row danger-row">
                <LogOut :size="14" />
                退出登录
              </span>
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
  </header>
</template>

<style scoped>
.topbar {
  height: var(--topbar-height);
  padding: 0 24px;
  background-color: var(--color-topbar);
  border-bottom: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 8px;
}

.crumb-group,
.crumb-sep {
  font-size: 13px;
  color: var(--color-text-secondary);
}

.crumb-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--color-text);
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.version-pill {
  font-size: 12px;
  font-weight: 600;
  font-family: var(--font-mono);
  padding: 4px 12px;
  border-radius: 999px;
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.12), rgba(124, 77, 255, 0.14));
  color: var(--color-accent);
  border: 1px solid rgba(124, 77, 255, 0.18);
}

.theme-trigger,
.user-trigger {
  height: 36px;
  padding: 0 14px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.04);
  transition: border-color var(--transition-fast), background-color var(--transition-fast), box-shadow var(--transition-fast);
}

.theme-trigger:hover,
.user-trigger:hover {
  border-color: var(--color-primary);
  background-color: var(--color-hover);
}

.theme-text,
.user-name {
  font-size: 13px;
}

.user-avatar-img,
.user-avatar-fallback {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  flex-shrink: 0;
}

.user-avatar-img {
  object-fit: cover;
}

.user-avatar-fallback {
  background: linear-gradient(135deg, var(--color-primary), var(--color-accent));
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.role-badge {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 999px;
  background-color: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.dropdown-row {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.danger-row {
  color: var(--color-danger);
}
</style>
