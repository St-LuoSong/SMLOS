<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { Monitor, Moon, Sun } from 'lucide-vue-next'
import { useThemeStore, type ThemeMode } from '@/stores/theme'
import { useAppStore } from '@/stores/app'

const route = useRoute()
const themeStore = useThemeStore()
const appStore = useAppStore()

const pageTitle = computed(() => (route.meta.title as string) || '学习工作台')
const pageGroup = computed(() => (route.meta.group as string) || '工作台')

const themeOptions: { value: ThemeMode; label: string }[] = [
  { value: 'system', label: '跟随系统' },
  { value: 'light', label: '日间浅色' },
  { value: 'dark', label: '夜间深色' },
]

function handleThemeSelect(command: string | number | object) {
  if (command === 'system' || command === 'light' || command === 'dark') {
    themeStore.setMode(command)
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
  font-family: var(--font-mono);
  padding: 3px 10px;
  border-radius: 999px;
  background-color: var(--color-accent-soft);
  color: var(--color-accent);
}

.theme-trigger {
  height: 34px;
  padding: 0 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  transition: border-color var(--transition-fast), background-color var(--transition-fast);
}

.theme-trigger:hover {
  border-color: var(--color-primary);
  background-color: var(--color-hover);
}

.theme-text {
  font-size: 13px;
}
</style>
