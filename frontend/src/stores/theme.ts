import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

export type ThemeMode = 'system' | 'light' | 'dark'
export type ResolvedTheme = 'light' | 'dark'
export type ThemePresetId = 'lavender' | 'warm-paper' | 'classic' | 'midnight' | 'graphite'

export interface ThemePresetMeta {
  id: ThemePresetId
  label: string
  polarity: ResolvedTheme
  bgSwatch: string
  accentSwatch: string
  desc: string
}

export const THEME_PRESETS: ThemePresetMeta[] = [
  {
    id: 'lavender',
    label: '柔紫浅色',
    polarity: 'light',
    bgSwatch: '#f8f8fc',
    accentSwatch: '#7664e8',
    desc: '轻盈紫灰 · 默认浅色',
  },
  {
    id: 'warm-paper',
    label: '暖纸护眼',
    polarity: 'light',
    bgSwatch: '#f6f2ea',
    accentSwatch: '#5e56d6',
    desc: '柔和纸感 · 久读护眼',
  },
  {
    id: 'classic',
    label: '经典蓝白',
    polarity: 'light',
    bgSwatch: '#f5f7fc',
    accentSwatch: '#4169e1',
    desc: '清爽科技蓝',
  },
  {
    id: 'midnight',
    label: '深空夜蓝',
    polarity: 'dark',
    bgSwatch: '#0b1120',
    accentSwatch: '#7c7df5',
    desc: '沉静深海 · 默认深色',
  },
  {
    id: 'graphite',
    label: '极简石墨',
    polarity: 'dark',
    bgSwatch: '#121316',
    accentSwatch: '#9b8afb',
    desc: '中性无蓝调 · 专注暗黑',
  },
]

const STORAGE_KEY = 'smlos-theme-mode'
const PRESET_STORAGE_KEY = 'smlos-theme-preset'
const VALID_PRESETS = new Set<string>(THEME_PRESETS.map((p) => p.id))

export const useThemeStore = defineStore('theme', () => {
  const mode = ref<ThemeMode>('system')
  const preset = ref<ThemePresetId>('lavender')
  const systemPrefersDark = ref(false)
  let mediaQuery: MediaQueryList | null = null

  const resolvedTheme = computed<ResolvedTheme>(() => {
    if (mode.value === 'system') {
      return systemPrefersDark.value ? 'dark' : 'light'
    }
    return mode.value
  })

  const effectivePreset = computed<ThemePresetId>(() => {
    const chosen = THEME_PRESETS.find((p) => p.id === preset.value)
    if (mode.value === 'system') {
      if (chosen && chosen.polarity === resolvedTheme.value) {
        return chosen.id
      }
      return resolvedTheme.value === 'dark' ? 'midnight' : 'lavender'
    }
    if (chosen && chosen.polarity === resolvedTheme.value) {
      return chosen.id
    }
    return resolvedTheme.value === 'dark' ? 'midnight' : 'lavender'
  })

  const currentPresetMeta = computed<ThemePresetMeta>(
    () => THEME_PRESETS.find((p) => p.id === effectivePreset.value) || THEME_PRESETS[0],
  )

  function applyTheme(target: ResolvedTheme, presetId: ThemePresetId) {
    const root = document.documentElement
    root.dataset.theme = target
    root.dataset.themePreset = presetId
    root.classList.toggle('dark', target === 'dark')
  }

  function setMode(next: ThemeMode) {
    mode.value = next
    localStorage.setItem(STORAGE_KEY, next)
    applyTheme(resolvedTheme.value, effectivePreset.value)
  }

  function setPreset(nextPreset: ThemePresetId) {
    const meta = THEME_PRESETS.find((p) => p.id === nextPreset)
    if (!meta) return
    preset.value = nextPreset
    mode.value = meta.polarity
    localStorage.setItem(PRESET_STORAGE_KEY, nextPreset)
    localStorage.setItem(STORAGE_KEY, meta.polarity)
    applyTheme(meta.polarity, nextPreset)
  }

  function applyFromServer(pref: string) {
    if (pref === 'system' || pref === 'light' || pref === 'dark') {
      mode.value = pref
      localStorage.setItem(STORAGE_KEY, pref)
      applyTheme(resolvedTheme.value, effectivePreset.value)
    }
  }

  function init() {
    const savedMode = localStorage.getItem(STORAGE_KEY)
    if (savedMode === 'light' || savedMode === 'dark' || savedMode === 'system') {
      mode.value = savedMode
    }
    const savedPreset = localStorage.getItem(PRESET_STORAGE_KEY)
    if (savedPreset && VALID_PRESETS.has(savedPreset)) {
      preset.value = savedPreset as ThemePresetId
    }
    if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
      mediaQuery = window.matchMedia('(prefers-color-scheme: dark)')
      systemPrefersDark.value = mediaQuery.matches
      mediaQuery.addEventListener('change', (evt) => {
        systemPrefersDark.value = evt.matches
        if (mode.value === 'system') {
          applyTheme(resolvedTheme.value, effectivePreset.value)
        }
      })
    }
    applyTheme(resolvedTheme.value, effectivePreset.value)
  }

  return {
    mode,
    preset,
    effectivePreset,
    currentPresetMeta,
    resolvedTheme,
    setMode,
    setPreset,
    applyFromServer,
    init,
  }
})
