<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Globe, Minus, RefreshCw, Server, Sparkles, X } from 'lucide-vue-next'
import { useAppStore } from '@/stores/app'
import { THEME_PRESETS, useThemeStore, type ThemePresetId } from '@/stores/theme'
import { getDesktopBridge, isElectronDesktop } from '@/utils/desktop'

withDefaults(
  defineProps<{
    title?: string
    subtitle?: string
    cardWidth?: string
  }>(),
  {
    title: '',
    subtitle: '端云协同 · 个人课程学习 AI Agent 工作台',
    cardWidth: '420px',
  },
)

const appStore = useAppStore()
const themeStore = useThemeStore()
const desktopMode = isElectronDesktop()

const serverPreset = ref<'cloud' | 'local' | 'custom'>('cloud')
const customUrl = ref('http://120.26.141.112')
const pingStatus = ref<'idle' | 'checking' | 'ok' | 'err'>('idle')
const pingText = ref('检测连接...')

async function runPing(url?: string) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  pingStatus.value = 'checking'
  pingText.value = '检测中...'
  try {
    const res = await bridge.pingServer(url || customUrl.value)
    pingStatus.value = res.ok ? 'ok' : 'err'
    pingText.value = res.message
  } catch {
    pingStatus.value = 'err'
    pingText.value = '连接探测失败'
  }
}

async function switchServer(preset: 'cloud' | 'local' | 'custom') {
  serverPreset.value = preset
  if (preset === 'cloud') customUrl.value = 'http://120.26.141.112'
  else if (preset === 'local') customUrl.value = 'http://127.0.0.1:8080'
  if (preset !== 'custom') {
    await applyServerUrl()
  }
}

async function applyServerUrl() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  const clean = customUrl.value.trim()
  if (!clean) return
  const saved = await bridge.setServerConfig({
    preset: serverPreset.value,
    serverBaseUrl: clean,
  })
  customUrl.value = saved.serverBaseUrl
  await runPing(saved.serverBaseUrl)
  if (pingStatus.value === 'ok') {
    ElMessage.success(`已连接 ${saved.serverBaseUrl}`)
  }
}

function handleWinControl(action: 'minimize' | 'close') {
  void getDesktopBridge()?.windowControl(action)
}

function selectTheme(id: ThemePresetId) {
  themeStore.setPreset(id)
}

onMounted(async () => {
  const bridge = getDesktopBridge()
  if (bridge) {
    await bridge.setWindowMode('auth')
    try {
      const meta = await bridge.getMeta()
      serverPreset.value = meta.serverConfig.preset
      customUrl.value = meta.serverConfig.serverBaseUrl
      void runPing(meta.serverConfig.serverBaseUrl)
    } catch {
      // ignore
    }
  }
})
</script>

<template>
  <div class="desktop-auth-root" :class="{ 'is-electron': desktopMode }">
    <!-- 原生无边框拖拽顶栏（解决登录窗无拖动、无最小化/关闭按钮问题） -->
    <header class="auth-titlebar">
      <div class="auth-tb-brand">
        <span class="tb-star"><Sparkles :size="13" /></span>
        <span>{{ appStore.brandName }}</span>
        <span v-if="desktopMode" class="tb-tag">Desktop</span>
      </div>

      <div class="auth-tb-right">
        <div class="theme-dots" title="快速切换主题">
          <button
            v-for="t in THEME_PRESETS"
            :key="t.id"
            type="button"
            class="theme-dot-btn"
            :class="{ 'is-active': themeStore.effectivePreset === t.id }"
            :style="{ background: t.bgSwatch, borderColor: t.accentSwatch }"
            :title="t.label"
            @click="selectTheme(t.id)"
          >
            <span class="theme-dot-core" :style="{ background: t.accentSwatch }" />
          </button>
        </div>

        <div v-if="desktopMode" class="auth-win-btns">
          <button type="button" class="aw-btn" title="最小化" @click="handleWinControl('minimize')">
            <Minus :size="14" />
          </button>
          <button type="button" class="aw-btn is-close" title="关闭并退出" @click="handleWinControl('close')">
            <X :size="14" />
          </button>
        </div>
      </div>
    </header>

    <!-- 居中极简单栏登录区 -->
    <main class="auth-body smlos-thin-scroll">
      <section class="auth-card-minimal" :style="!desktopMode ? { maxWidth: cardWidth } : undefined">
        <div class="auth-hero">
          <div class="hero-emblem">
            <Sparkles :size="22" />
          </div>
          <h1 class="hero-title">{{ title || '欢迎回到智学工作台' }}</h1>
          <p class="hero-sub">{{ subtitle }}</p>
        </div>

        <!-- Electron 专属：登录前一键切换云端 / 本地服务器 + 实时连通状态 -->
        <div v-if="desktopMode" class="server-picker-box">
          <div class="server-seg">
            <button
              type="button"
              class="seg-btn"
              :class="{ 'is-active': serverPreset === 'cloud' }"
              @click="switchServer('cloud')"
            >
              <Globe :size="12" />
              <span>云端服务器</span>
            </button>
            <button
              type="button"
              class="seg-btn"
              :class="{ 'is-active': serverPreset === 'local' }"
              @click="switchServer('local')"
            >
              <Server :size="12" />
              <span>本地后端</span>
            </button>
            <button
              type="button"
              class="seg-btn"
              :class="{ 'is-active': serverPreset === 'custom' }"
              @click="switchServer('custom')"
            >
              <span>自定义</span>
            </button>
          </div>

          <div v-if="serverPreset === 'custom'" class="custom-url-row">
            <input
              v-model="customUrl"
              type="text"
              placeholder="http://127.0.0.1:8080"
              @keydown.enter.prevent="applyServerUrl"
            />
            <button type="button" class="apply-url-btn" @click="applyServerUrl">连接</button>
          </div>

          <div class="ping-row">
            <span class="ping-dot" :class="`is-${pingStatus}`" />
            <span class="ping-addr">{{ customUrl }}</span>
            <span class="ping-msg">{{ pingText }}</span>
            <button type="button" class="ping-refresh" title="重新检测" @click="runPing()">
              <RefreshCw :size="11" />
            </button>
          </div>
        </div>

        <slot />
      </section>
    </main>
  </div>
</template>

<style scoped>
.desktop-auth-root {
  width: 100%;
  height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--color-app-bg);
  color: var(--color-text);
  overflow: hidden;
}

.desktop-auth-root.is-electron {
  background: var(--color-surface);
  border: 1px solid var(--color-border);
}

.auth-titlebar {
  height: 40px;
  min-height: 40px;
  padding: 0 10px 0 14px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--color-border);
  background: var(--color-surface);
  -webkit-app-region: drag;
  user-select: none;
}

.auth-tb-brand {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
}

.tb-star {
  width: 22px;
  height: 22px;
  border-radius: 7px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.tb-tag {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--color-primary);
  background: var(--color-primary-soft);
  padding: 1px 6px;
  border-radius: 6px;
}

.auth-tb-right {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  -webkit-app-region: no-drag;
}

.theme-dots {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.theme-dot-btn {
  width: 16px;
  height: 16px;
  border-radius: 999px;
  border: 1.5px solid;
  padding: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: transform 0.14s ease;
}

.theme-dot-btn:hover {
  transform: scale(1.12);
}

.theme-dot-btn.is-active {
  box-shadow: 0 0 0 2px var(--color-primary-soft);
  transform: scale(1.12);
}

.theme-dot-core {
  width: 6px;
  height: 6px;
  border-radius: 999px;
}

.auth-win-btns {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding-left: 8px;
  border-left: 1px solid var(--color-border);
}

.aw-btn {
  width: 28px;
  height: 26px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.aw-btn:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.aw-btn.is-close:hover {
  background: var(--color-danger);
  color: #ffffff;
}

.auth-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px 26px 24px;
}

.auth-card-minimal {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.desktop-auth-root:not(.is-electron) .auth-card-minimal {
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: 18px;
  padding: 28px 30px;
  box-shadow: var(--shadow-card);
}

.auth-hero {
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
}

.hero-emblem {
  width: 44px;
  height: 44px;
  border-radius: 13px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 2px;
}

.hero-title {
  margin: 0;
  font-size: 19px;
  font-weight: 700;
  color: var(--color-text);
  letter-spacing: -0.01em;
}

.hero-sub {
  margin: 0;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.server-picker-box {
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  border-radius: 12px;
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.server-seg {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 4px;
}

.seg-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: 28px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.seg-btn.is-active {
  background: var(--color-surface);
  border-color: var(--color-border);
  color: var(--color-primary);
  font-weight: 600;
}

.custom-url-row {
  display: flex;
  gap: 6px;
}

.custom-url-row input {
  flex: 1;
  min-width: 0;
  height: 30px;
  padding: 0 9px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 12px;
}

.apply-url-btn {
  height: 30px;
  padding: 0 11px;
  border-radius: 8px;
  border: none;
  background: var(--color-primary);
  color: #ffffff;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}

.ping-row {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--color-text-muted);
}

.ping-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  flex-shrink: 0;
  background: var(--color-text-muted);
}

.ping-dot.is-ok {
  background: var(--color-success);
}

.ping-dot.is-err {
  background: var(--color-danger);
}

.ping-dot.is-checking {
  background: var(--color-warning);
}

.ping-addr {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 170px;
}

.ping-msg {
  margin-left: auto;
  white-space: nowrap;
}

.ping-refresh {
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  cursor: pointer;
  display: inline-flex;
  padding: 2px;
}

.ping-refresh:hover {
  color: var(--color-primary);
}
</style>
