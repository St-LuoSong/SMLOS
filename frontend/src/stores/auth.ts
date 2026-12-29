import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import {
  ACCESS_TOKEN_KEY,
  REFRESH_TOKEN_KEY,
} from '@/services/http'
import {
  fetchCurrentUser,
  loginAccount,
  logoutAccount,
  registerAccount,
  type AuthTokenPayload,
  type LoginPayload,
  type RegisterPayload,
  type UserProfile,
} from '@/services/auth'
import { clearAuthorizedImageCache } from '@/services/knowledge'
import { useThemeStore } from '@/stores/theme'
import { getDesktopBridge } from '@/utils/desktop'

export const useAuthStore = defineStore('auth', () => {
  const accessToken = ref<string | null>(localStorage.getItem(ACCESS_TOKEN_KEY))
  const refreshToken = ref<string | null>(localStorage.getItem(REFRESH_TOKEN_KEY))
  const user = ref<UserProfile | null>(null)
  const initialized = ref(false)
  let hydratePromise: Promise<void> | null = null

  const isAuthenticated = computed(() => Boolean(accessToken.value && user.value))
  const isAdmin = computed(() => user.value?.role === 'ADMIN')

  function applyAuthPayload(payload: AuthTokenPayload) {
    accessToken.value = payload.accessToken
    refreshToken.value = payload.refreshToken
    user.value = payload.user
    initialized.value = true
    localStorage.setItem(ACCESS_TOKEN_KEY, payload.accessToken)
    localStorage.setItem(REFRESH_TOKEN_KEY, payload.refreshToken)
    void getDesktopBridge()?.syncAuthToken(payload.accessToken)

    if (payload.user.themePreference) {
      useThemeStore().applyFromServer(payload.user.themePreference)
    }
  }

  function clearSession() {
    accessToken.value = null
    refreshToken.value = null
    user.value = null
    initialized.value = true
    localStorage.removeItem(ACCESS_TOKEN_KEY)
    localStorage.removeItem(REFRESH_TOKEN_KEY)
    void getDesktopBridge()?.syncAuthToken(null)
    clearAuthorizedImageCache()
  }

  function setUser(next: UserProfile) {
    user.value = next
    if (next.themePreference) {
      useThemeStore().applyFromServer(next.themePreference)
    }
  }

  async function hydrate() {
    if (initialized.value) {
      return
    }
    if (hydratePromise) {
      return hydratePromise
    }
    hydratePromise = (async () => {
      const storedAccess = localStorage.getItem(ACCESS_TOKEN_KEY)
      const storedRefresh = localStorage.getItem(REFRESH_TOKEN_KEY)
      accessToken.value = storedAccess
      refreshToken.value = storedRefresh
      if (!storedAccess && !storedRefresh) {
        initialized.value = true
        return
      }
      try {
        const profile = await fetchCurrentUser()
        // 若拦截器完成了无感刷新，重新同步本地最新 token
        accessToken.value = localStorage.getItem(ACCESS_TOKEN_KEY)
        refreshToken.value = localStorage.getItem(REFRESH_TOKEN_KEY)
        void getDesktopBridge()?.syncAuthToken(accessToken.value)
        setUser(profile)
      } catch {
        clearSession()
      } finally {
        initialized.value = true
        hydratePromise = null
      }
    })()
    return hydratePromise
  }

  async function refreshUser() {
    const profile = await fetchCurrentUser()
    setUser(profile)
    return profile
  }

  async function login(payload: LoginPayload) {
    const result = await loginAccount(payload)
    applyAuthPayload(result)
    return result
  }

  async function register(payload: RegisterPayload) {
    const result = await registerAccount(payload)
    applyAuthPayload(result)
    return result
  }

  async function logout() {
    try {
      if (accessToken.value) {
        await logoutAccount()
      }
    } catch {
      // 即使后端已过期也确保本地彻底清理登录态
    } finally {
      clearSession()
    }
  }

  return {
    accessToken,
    refreshToken,
    user,
    initialized,
    isAuthenticated,
    isAdmin,
    hydrate,
    refreshUser,
    setUser,
    login,
    register,
    logout,
    clearSession,
  }
})
