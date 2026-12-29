<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Globe, Minus, RefreshCw, Server, X } from 'lucide-vue-next'
import SmlosLogo from '@/components/common/SmlosLogo.vue'
import { getDesktopBridge, isElectronDesktop } from '@/utils/desktop'

withDefaults(
  defineProps<{
    title?: string
    subtitle?: string
    cardWidth?: string
  }>(),
  {
    title: '',
    subtitle: '智能课程知识管理与 AI 辅助学习平台',
    cardWidth: '400px',
  },
)

const desktopMode = isElectronDesktop()

// 隐藏的开发者服务地址配置弹窗（按 Ctrl + Shift + S 唤出，默认对普通用户完全不可见；云端预设不暴露具体 IP）
const serverDialogOpen = ref(false)
const serverPreset = ref<'cloud' | 'local' | 'custom'>('cloud')
const customUrl = ref('')
const pingStatus = ref<'idle' | 'checking' | 'ok' | 'err'>('idle')
const pingText = ref('未检测')

async function loadServerConfig() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  try {
    const meta = await bridge.getMeta()
    serverPreset.value = meta.serverConfig.preset
    customUrl.value = meta.serverConfig.preset === 'custom' ? meta.serverConfig.serverBaseUrl : ''
  } catch {
    // ignore
  }
}

async function runPing(url?: string) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  pingStatus.value = 'checking'
  pingText.value = '正在测试连通性...'
  try {
    const targetUrl =
      url || (serverPreset.value === 'local' ? 'http://127.0.0.1:8080' : serverPreset.value === 'custom' ? customUrl.value : undefined)
    const res = await bridge.pingServer(targetUrl)
    pingStatus.value = res.ok ? 'ok' : 'err'
    pingText.value = res.ok ? `连接正常 (${res.latencyMs}ms)` : '连接失败，请检查服务是否启动'
  } catch {
    pingStatus.value = 'err'
    pingText.value = '连接检测失败'
  }
}

function pickPreset(preset: 'cloud' | 'local' | 'custom') {
  serverPreset.value = preset
  if (preset !== 'custom') customUrl.value = ''
}

async function saveServerConfig() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  const patch: Partial<{ preset: 'cloud' | 'local' | 'custom'; serverBaseUrl: string }> = {
    preset: serverPreset.value,
  }
  if (serverPreset.value === 'local') {
    patch.serverBaseUrl = 'http://127.0.0.1:8080'
  } else if (serverPreset.value === 'custom') {
    const clean = customUrl.value.trim()
    if (!clean) return
    patch.serverBaseUrl = clean
  }
  const saved = await bridge.setServerConfig(patch)
  await runPing(saved.serverBaseUrl)
  if (pingStatus.value === 'ok') {
    ElMessage.success('服务连接配置已更新')
    serverDialogOpen.value = false
  }
}

function handleWinControl(action: 'minimize' | 'close') {
  void getDesktopBridge()?.windowControl(action)
}

function handleGlobalShortcut(e: KeyboardEvent) {
  if ((e.ctrlKey || e.metaKey) && e.shiftKey && e.key.toLowerCase() === 's') {
    if (!desktopMode) return
    e.preventDefault()
    serverDialogOpen.value = !serverDialogOpen.value
    if (serverDialogOpen.value) {
      void loadServerConfig().then(() => runPing())
    }
  }
}

onMounted(async () => {
  window.addEventListener('keydown', handleGlobalShortcut)
  const bridge = getDesktopBridge()
  if (bridge) {
    await bridge.setWindowMode('auth')
    void loadServerConfig()
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalShortcut)
})
</script>

<template>
  <div class="desktop-auth-root" :class="{ 'is-electron': desktopMode }">
    <!-- 极简透明无边框拖拽区：仅右上角保留最小化与关闭，无重复 Logo 或主题色点 -->
    <header v-if="desktopMode" class="auth-titlebar">
      <div class="auth-win-btns">
        <button type="button" class="aw-btn" title="最小化" @click="handleWinControl('minimize')">
          <Minus :size="14" />
        </button>
        <button type="button" class="aw-btn is-close" title="关闭" @click="handleWinControl('close')">
          <X :size="14" />
        </button>
      </div>
    </header>

    <!-- 居中纯净登录区 -->
    <main class="auth-body smlos-thin-scroll">
      <section class="auth-card-minimal" :style="!desktopMode ? { maxWidth: cardWidth } : undefined">
        <div class="auth-hero">
          <div class="hero-logo-box" aria-hidden="true">
            <SmlosLogo :size="48" variant="badge" />
          </div>
          <h1 class="hero-title">{{ title || '欢迎回到智学工作台' }}</h1>
          <p class="hero-sub">{{ subtitle }}</p>
        </div>

        <slot />
      </section>
    </main>

    <!-- 隐藏开发者服务地址弹窗（Ctrl + Shift + S 唤出） -->
    <el-dialog
      v-model="serverDialogOpen"
      title="开发与服务地址配置"
      width="370px"
      append-to-body
    >
      <div class="dev-server-body">
        <div class="dev-seg">
          <button
            type="button"
            class="dev-seg-btn"
            :class="{ 'is-active': serverPreset === 'cloud' }"
            @click="pickPreset('cloud')"
          >
            <Globe :size="12" />
            <span>云端</span>
          </button>
          <button
            type="button"
            class="dev-seg-btn"
            :class="{ 'is-active': serverPreset === 'local' }"
            @click="pickPreset('local')"
          >
            <Server :size="12" />
            <span>本地</span>
          </button>
          <button
            type="button"
            class="dev-seg-btn"
            :class="{ 'is-active': serverPreset === 'custom' }"
            @click="pickPreset('custom')"
          >
            <span>自定义</span>
          </button>
        </div>

        <el-input
          v-if="serverPreset === 'custom'"
          v-model="customUrl"
          placeholder="请输入私有部署服务器地址（如 https://smlos.example.com）"
        />
        <p v-else style="margin: 0; font-size: 12px; color: var(--color-text-secondary)">
          {{ serverPreset === 'cloud' ? '已选择官方云端服务，开箱即用。' : '已选择本地 Docker 后端 (127.0.0.1:8080)。' }}
        </p>

        <div class="dev-ping-row">
          <span class="dev-ping-dot" :class="`is-${pingStatus}`" />
          <span class="dev-ping-text">{{ pingText }}</span>
          <button type="button" class="dev-ping-btn" @click="runPing()">
            <RefreshCw :size="12" />
            <span>测速</span>
          </button>
        </div>
      </div>

      <template #footer>
        <el-button @click="serverDialogOpen = false">取消</el-button>
        <el-button type="primary" @click="saveServerConfig">保存连接</el-button>
      </template>
    </el-dialog>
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
  height: 36px;
  min-height: 36px;
  padding: 0 8px;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  background: transparent;
  -webkit-app-region: drag;
  user-select: none;
}

.auth-win-btns {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  -webkit-app-region: no-drag;
}

.aw-btn {
  width: 30px;
  height: 26px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: background-color 0.14s ease, color 0.14s ease;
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
  padding: 6px 32px 26px;
}

.auth-card-minimal {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 22px;
}

.desktop-auth-root:not(.is-electron) .auth-card-minimal {
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: 18px;
  padding: 32px 32px 28px;
  box-shadow: var(--shadow-card);
}

.auth-hero {
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 7px;
}

/* 中央唯一柔和渐变四角星品牌标识 */
.hero-emblem {
  width: 48px;
  height: 48px;
  border-radius: 14px;
  background: linear-gradient(135deg, var(--color-primary) 0%, var(--color-accent) 100%);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4px;
  box-shadow: 0 8px 20px color-mix(in srgb, var(--color-primary) 28%, transparent);
}

.hero-title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--color-text);
  letter-spacing: -0.015em;
}

.hero-sub {
  margin: 0;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.dev-server-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.dev-seg {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
  padding: 3px;
  border-radius: 10px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
}

.dev-seg-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: 28px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  cursor: pointer;
}

.dev-seg-btn.is-active {
  background: var(--color-surface);
  color: var(--color-primary);
  font-weight: 600;
}

.dev-ping-row {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.dev-ping-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: var(--color-text-muted);
}

.dev-ping-dot.is-ok { background: var(--color-success); }
.dev-ping-dot.is-err { background: var(--color-danger); }
.dev-ping-dot.is-checking { background: var(--color-warning); }

.dev-ping-text {
  flex: 1;
}

.dev-ping-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: transparent;
  color: var(--color-primary);
  font-size: 12px;
  cursor: pointer;
}
</style>
