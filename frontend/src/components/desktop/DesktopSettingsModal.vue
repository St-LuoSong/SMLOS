<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  Check,
  Cpu,
  Globe,
  Keyboard,
  Monitor,
  Palette,
  Plug,
  Server,
  UserCog,
} from 'lucide-vue-next'
import { THEME_PRESETS, useThemeStore, type ThemePresetId } from '@/stores/theme'
import { getDesktopBridge, type DesktopMetaInfo } from '@/utils/desktop'

const props = defineProps<{
  modelValue: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [val: boolean]
  serverUpdated: [serverUrl: string]
}>()

const router = useRouter()
const themeStore = useThemeStore()
const activeTab = ref<'server' | 'theme' | 'shortcuts' | 'ai' | 'mcp'>('server')

const meta = ref<DesktopMetaInfo | null>(null)
const serverPreset = ref<'cloud' | 'local' | 'custom'>('cloud')
const customUrl = ref('http://120.26.141.112')
const spotlightShortcut = ref('Alt+Space')
const captureShortcut = ref('Alt+Shift+A')
const saving = ref(false)

async function loadMeta() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  try {
    const info = await bridge.getMeta()
    meta.value = info
    serverPreset.value = info.serverConfig.preset
    customUrl.value = info.serverConfig.serverBaseUrl
    spotlightShortcut.value = info.serverConfig.spotlightShortcut
    captureShortcut.value = info.serverConfig.captureShortcut
  } catch {
    // ignore
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) void loadMeta()
  },
)

onMounted(() => {
  void loadMeta()
})

function selectServerPreset(preset: 'cloud' | 'local' | 'custom') {
  serverPreset.value = preset
  if (preset === 'cloud') customUrl.value = 'http://120.26.141.112'
  else if (preset === 'local') customUrl.value = 'http://127.0.0.1:8080'
}

async function saveConnectionAndShortcuts() {
  const bridge = getDesktopBridge()
  if (!bridge) {
    ElMessage.info('当前处于浏览器模式，服务器切换仅在 Electron 桌面客户端生效')
    return
  }
  saving.value = true
  try {
    const saved = await bridge.setServerConfig({
      preset: serverPreset.value,
      serverBaseUrl: customUrl.value.trim(),
      spotlightShortcut: spotlightShortcut.value.trim(),
      captureShortcut: captureShortcut.value.trim(),
    })
    emit('serverUpdated', saved.serverBaseUrl)
    ElMessage.success(`已切换后端目标为 ${saved.serverBaseUrl}`)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '保存桌面配置失败')
  } finally {
    saving.value = false
  }
}

function pickTheme(id: ThemePresetId) {
  themeStore.setPreset(id)
}

function jumpAndClose(path: string) {
  emit('update:modelValue', false)
  void router.push(path)
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    width="680px"
    title="系统设置"
    append-to-body
    class="smlos-desktop-settings-dialog"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="ds-layout">
      <nav class="ds-nav">
        <button
          type="button"
          class="ds-nav-item"
          :class="{ 'is-active': activeTab === 'server' }"
          @click="activeTab = 'server'"
        >
          <Server :size="15" />
          <span>连接与服务器</span>
        </button>
        <button
          type="button"
          class="ds-nav-item"
          :class="{ 'is-active': activeTab === 'theme' }"
          @click="activeTab = 'theme'"
        >
          <Palette :size="15" />
          <span>外观多主题</span>
        </button>
        <button
          type="button"
          class="ds-nav-item"
          :class="{ 'is-active': activeTab === 'shortcuts' }"
          @click="activeTab = 'shortcuts'"
        >
          <Keyboard :size="15" />
          <span>快捷键与截屏</span>
        </button>
        <button
          type="button"
          class="ds-nav-item"
          :class="{ 'is-active': activeTab === 'ai' }"
          @click="activeTab = 'ai'"
        >
          <Cpu :size="15" />
          <span>AI 模型与账号</span>
        </button>
        <button
          type="button"
          class="ds-nav-item"
          :class="{ 'is-active': activeTab === 'mcp' }"
          @click="activeTab = 'mcp'"
        >
          <Plug :size="15" />
          <span>MCP 工具扩展</span>
        </button>
      </nav>

      <section class="ds-pane">
        <!-- Tab 1: 服务器切换 -->
        <template v-if="activeTab === 'server'">
          <h4 class="ds-heading">后端服务连接模式</h4>
          <p class="ds-desc">
            桌面端内置 127.0.0.1 零缓冲流式代理，支持在云端生产环境与本地 Docker 间一键切换，无需重启。
          </p>
          <div class="ds-radio-cards">
            <button
              type="button"
              class="ds-radio-card"
              :class="{ 'is-active': serverPreset === 'cloud' }"
              @click="selectServerPreset('cloud')"
            >
              <Globe :size="16" />
              <div>
                <strong>云端生产环境</strong>
                <small>http://120.26.141.112 · 开箱即用，全端同步</small>
              </div>
            </button>
            <button
              type="button"
              class="ds-radio-card"
              :class="{ 'is-active': serverPreset === 'local' }"
              @click="selectServerPreset('local')"
            >
              <Server :size="16" />
              <div>
                <strong>本地 Docker 后端</strong>
                <small>http://127.0.0.1:8080 · 本地开发与内网隐私模式</small>
              </div>
            </button>
            <button
              type="button"
              class="ds-radio-card"
              :class="{ 'is-active': serverPreset === 'custom' }"
              @click="selectServerPreset('custom')"
            >
              <Monitor :size="16" />
              <div>
                <strong>自定义服务器地址</strong>
                <small>指向任意私有部署 SMLOS 实例</small>
              </div>
            </button>
          </div>

          <div class="ds-field">
            <label>目标服务基址</label>
            <input v-model="customUrl" type="text" placeholder="http://120.26.141.112" />
          </div>

          <div class="ds-footer-row">
            <span v-if="meta" class="ds-version-note">
              Desktop v{{ meta.appVersion }} · Electron {{ meta.electronVersion }}
            </span>
            <el-button type="primary" :loading="saving" @click="saveConnectionAndShortcuts">
              保存并应用连接
            </el-button>
          </div>
        </template>

        <!-- Tab 2: 多主题预设 -->
        <template v-else-if="activeTab === 'theme'">
          <div class="ds-head-row">
            <h4 class="ds-heading">外观主题预设</h4>
            <el-button
              size="small"
              :type="themeStore.mode === 'system' ? 'primary' : 'default'"
              plain
              @click="themeStore.setMode('system')"
            >
              跟随系统
            </el-button>
          </div>
          <div class="ds-theme-grid">
            <button
              v-for="item in THEME_PRESETS"
              :key="item.id"
              type="button"
              class="ds-theme-card"
              :class="{ 'is-active': themeStore.effectivePreset === item.id }"
              @click="pickTheme(item.id)"
            >
              <span class="ds-swatch" :style="{ background: item.bgSwatch, borderColor: item.accentSwatch }">
                <span class="ds-swatch-dot" :style="{ background: item.accentSwatch }" />
              </span>
              <div class="ds-theme-info">
                <strong>{{ item.label }}</strong>
                <small>{{ item.desc }}</small>
              </div>
              <Check v-if="themeStore.effectivePreset === item.id" :size="15" style="color: var(--color-primary)" />
            </button>
          </div>
        </template>

        <!-- Tab 3: 全局快捷键 -->
        <template v-else-if="activeTab === 'shortcuts'">
          <h4 class="ds-heading">全局快捷键与截屏捕获</h4>
          <p class="ds-desc">随时随地跨应用唤起悬浮伴学条或框选公式/代码报错向知识库提问（TASK-032 激活全局监听）。</p>
          <div class="ds-field">
            <label>唤起悬浮伴学条（Spotlight）</label>
            <input v-model="spotlightShortcut" type="text" />
          </div>
          <div class="ds-field">
            <label>跨应用区域截屏问 AI</label>
            <input v-model="captureShortcut" type="text" />
          </div>
          <div class="ds-footer-row">
            <span class="ds-version-note">按 Esc 可随时秒收起悬浮伴学条</span>
            <el-button type="primary" :loading="saving" @click="saveConnectionAndShortcuts">
              保存快捷键
            </el-button>
          </div>
        </template>

        <!-- Tab 4: AI 模型与个人账号快捷入口 -->
        <template v-else-if="activeTab === 'ai'">
          <h4 class="ds-heading">AI 模型路由与账号管理</h4>
          <p class="ds-desc">复用 SMLOS 统一控制面配置多厂商大模型密钥、配额与个人外观偏好。</p>
          <div class="ds-quick-links">
            <button type="button" class="ds-radio-card" @click="jumpAndClose('/settings/providers')">
              <Cpu :size="16" />
              <div>
                <strong>打开 AI 模型配置中心</strong>
                <small>管理 DeepSeek / Qwen / OpenAI / Embedding / Reranker 模型</small>
              </div>
            </button>
            <button type="button" class="ds-radio-card" @click="jumpAndClose('/settings/profile')">
              <UserCog :size="16" />
              <div>
                <strong>打开个人中心与安全设置</strong>
                <small>修改昵称头像、密码、会话设备管理与退出登录</small>
              </div>
            </button>
          </div>
        </template>

        <!-- Tab 5: Phase 2 MCP 预留说明 -->
        <template v-else>
          <h4 class="ds-heading">标准 MCP 工具扩展（Phase 2 · TASK-034）</h4>
          <p class="ds-desc">
            Electron 主进程将在 Phase 2（TASK-034）接入官方 `@modelcontextprotocol/sdk` 托管本地 stdio MCP Server，
            并在目录白名单沙箱与人工审批护栏下向 Agent 动态暴露外部工具。
          </p>
          <div class="ds-mcp-placeholder">
            <Plug :size="20" style="color: var(--color-primary)" />
            <div>
              <strong>MCP Host 接口协议已就绪</strong>
              <small>后端 WAITING_CLIENT_TOOL 挂起与回调链路已在 TASK-028 打通，客户端挂载面板将在 TASK-034 开放。</small>
            </div>
          </div>
        </template>
      </section>
    </div>
  </el-dialog>
</template>

<style scoped>
.ds-layout {
  display: grid;
  grid-template-columns: 168px minmax(0, 1fr);
  gap: 18px;
  min-height: 340px;
}

.ds-nav {
  display: flex;
  flex-direction: column;
  gap: 4px;
  border-right: 1px solid var(--color-border);
  padding-right: 12px;
}

.ds-nav-item {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 36px;
  padding: 0 10px;
  border: none;
  border-radius: 9px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  text-align: left;
  white-space: nowrap;
}

.ds-nav-item:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.ds-nav-item.is-active {
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.ds-pane {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}

.ds-head-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.ds-heading {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text);
}

.ds-desc {
  margin: 0;
  font-size: 12.5px;
  color: var(--color-text-secondary);
  line-height: 1.5;
}

.ds-radio-cards,
.ds-quick-links {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ds-radio-card {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 10px 12px;
  border-radius: 11px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text);
  cursor: pointer;
  text-align: left;
}

.ds-radio-card.is-active {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
}

.ds-radio-card strong {
  display: block;
  font-size: 13px;
}

.ds-radio-card small {
  display: block;
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.ds-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ds-field label {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.ds-field input {
  height: 36px;
  padding: 0 12px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 13px;
}

.ds-footer-row {
  margin-top: auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 10px;
  border-top: 1px solid var(--color-border);
}

.ds-version-note {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.ds-theme-grid {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ds-theme-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  border-radius: 11px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  cursor: pointer;
  text-align: left;
}

.ds-theme-card.is-active {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
}

.ds-swatch {
  width: 26px;
  height: 26px;
  border-radius: 8px;
  border: 1.5px solid;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.ds-swatch-dot {
  width: 10px;
  height: 10px;
  border-radius: 999px;
}

.ds-theme-info {
  flex: 1;
  min-width: 0;
}

.ds-theme-info strong {
  display: block;
  font-size: 13px;
  color: var(--color-text);
}

.ds-theme-info small {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.ds-mcp-placeholder {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px;
  border-radius: 12px;
  border: 1px dashed var(--color-border);
  background: var(--color-surface-soft);
}

.ds-mcp-placeholder strong {
  display: block;
  font-size: 13px;
  color: var(--color-text);
}

.ds-mcp-placeholder small {
  display: block;
  margin-top: 4px;
  font-size: 12px;
  color: var(--color-text-secondary);
  line-height: 1.5;
}
</style>
