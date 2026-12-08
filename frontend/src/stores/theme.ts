import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

export type ThemeMode = 'system' | 'light' | 'dark'
export type ResolvedTheme = 'light' | 'dark'

const STORAGE_KEY = 'smlos-theme-mode'

export const useThemeStore = defineStore('theme', () => {
  const mode = ref<ThemeMode>('system')
  const systemPrefersDark = ref(false)
  let mediaQuery: MediaQueryList | null = null

  const resolvedTheme = computed<ResolvedTheme>(() => {
    if (mode.value === 'system') {
      return systemPrefersDark.value ? 'dark' : 'light'
    }
    return mode.value
  })

  function applyTheme(target: ResolvedTheme) {
    const root = document.documentElement
    root.dataset.theme = target
    root.classList.toggle('dark', target === 'dark')
  }

  function setMode(next: ThemeMode) {
    mode.value = next
    localStorage.setItem(STORAGE_KEY, next)
    applyTheme(resolvedTheme.value)
  }

  function applyFromServer(pref: string) {
    if (pref === 'system' || pref === 'light' || pref === 'dark') {
      mode.value = pref
      localStorage.setItem(STORAGE_KEY, pref)
      applyTheme(resolvedTheme.value)
    }
  }

  function init() {
    const saved = localStorage.getItem(STORAGE_KEY)
    if (saved === 'light' || saved === 'dark' || saved === 'system') {
      mode.value = saved
    }
    if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
      mediaQuery = window.matchMedia('(prefers-color-scheme: dark)')
      systemPrefersDark.value = mediaQuery.matches
      mediaQuery.addEventListener('change', (evt) => {
        systemPrefersDark.value = evt.matches
        if (mode.value === 'system') {
          applyTheme(resolvedTheme.value)
        }
      })
    }
    applyTheme(resolvedTheme.value)
  }

  return { mode, resolvedTheme, setMode, applyFromServer, init }
})
