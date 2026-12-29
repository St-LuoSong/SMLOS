<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  Check,
  Cpu,
  FilePlus2,
  FolderOpen,
  FolderSync,
  Globe,
  Keyboard,
  Monitor,
  Palette,
  Play,
  Plug,
  Plus,
  RefreshCw,
  Server,
  ShieldCheck,
  Sparkles,
  Square,
  Trash2,
  UserCog,
} from 'lucide-vue-next'
import { THEME_PRESETS, useThemeStore, type ThemePresetId } from '@/stores/theme'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import {
  loadAllSkills,
  setSkillEnabledState,
  type SkillDefinition,
} from '@/services/skills'
import {
  getDesktopBridge,
  isElectronDesktop,
  type DesktopMetaInfo,
  type FolderWatchStateSnapshot,
  type McpHostStateSnapshot,
} from '@/utils/desktop'

const props = defineProps<{
  modelValue: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [val: boolean]
  serverUpdated: [serverUrl: string]
}>()

const router = useRouter()
const themeStore = useThemeStore()
const desktopEnv = isElectronDesktop()
const activeTab = ref<'server' | 'theme' | 'shortcuts' | 'ai' | 'skills' | 'mcp' | 'sync'>('server')

const meta = ref<DesktopMetaInfo | null>(null)
const serverPreset = ref<'cloud' | 'local' | 'custom'>('cloud')
const customUrl = ref('http://120.26.141.112')
const spotlightShortcut = ref('Alt+Space')
const captureShortcut = ref('Alt+Shift+A')
const saving = ref(false)

// SKILL.md 技能适配器管理状态
const skillsList = ref<SkillDefinition[]>([])
const skillsDirPath = ref('~/.smlos/skills')
const loadingSkills = ref(false)

// Electron 标准 MCP Host 管理状态（TASK-034）
const mcpState = ref<McpHostStateSnapshot>({ servers: [], allowedDirs: [], activeTools: [] })
const mcpBusyId = ref<string | null>(null)
const showAddMcpForm = ref(false)
const mcpForm = ref({
  name: '',
  command: 'npx',
  argsText: '-y @modelcontextprotocol/server-filesystem',
  requireApproval: true,
})

function notifyMcpUpdated() {
  window.dispatchEvent(new CustomEvent('smlos:mcp-updated'))
}

async function refreshMcpState() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  try {
    mcpState.value = await bridge.mcpGetState()
  } catch {
    // ignore
  }
}

async function handleAddBuiltinStudyMcp() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  mcpBusyId.value = '__builtin__'
  try {
    mcpState.value = await bridge.mcpAddBuiltinStudy()
    notifyMcpUpdated()
    ElMessage.success('已启动内置本地课件 MCP（已自动发现 2 个沙箱只读工具）')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '启动内置 MCP 失败')
  } finally {
    mcpBusyId.value = null
  }
}

async function handleSaveCustomMcp() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  const name = mcpForm.value.name.trim()
  const command = mcpForm.value.command.trim()
  if (!name || !command) {
    ElMessage.warning('请填写 MCP 服务名称与启动命令')
    return
  }
  const args = mcpForm.value.argsText
    .trim()
    .split(/\s+/)
    .filter(Boolean)
  mcpBusyId.value = '__save__'
  try {
    mcpState.value = await bridge.mcpSaveServer({
      name,
      command,
      args,
      enabled: true,
      autoConnect: true,
      requireApproval: mcpForm.value.requireApproval,
    })
    const created = mcpState.value.servers[mcpState.value.servers.length - 1]
    showAddMcpForm.value = false
    mcpForm.value = { name: '', command: 'npx', argsText: '', requireApproval: true }
    if (created) {
      mcpState.value = await bridge.mcpConnect(created.config.id)
    }
    notifyMcpUpdated()
    ElMessage.success('MCP Server 已保存并尝试建立连接')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '保存 MCP 配置失败')
  } finally {
    mcpBusyId.value = null
  }
}

async function handleToggleMcpConnection(serverId: string, connected: boolean) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  mcpBusyId.value = serverId
  try {
    mcpState.value = connected
      ? await bridge.mcpDisconnect(serverId)
      : await bridge.mcpConnect(serverId)
    notifyMcpUpdated()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : 'MCP 连接操作失败')
  } finally {
    mcpBusyId.value = null
  }
}

async function handleDeleteMcp(serverId: string) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  mcpBusyId.value = serverId
  try {
    mcpState.value = await bridge.mcpDeleteServer(serverId)
    notifyMcpUpdated()
    ElMessage.success('已移除 MCP Server')
  } finally {
    mcpBusyId.value = null
  }
}

async function handlePickMcpDir() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  mcpState.value = await bridge.mcpPickDir()
  notifyMcpUpdated()
}

async function handleRemoveMcpDir(dirPath: string) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  mcpState.value = await bridge.mcpRemoveDir(dirPath)
  notifyMcpUpdated()
}

// 本地课程目录监听与 SHA-256 去重增量同步状态（TASK-035）
const watchState = ref<FolderWatchStateSnapshot>({
  hasAuthToken: false,
  bindings: [],
  recentLogs: [],
})
const watchKbs = ref<KnowledgeBaseItem[]>([])
const selectedWatchKbId = ref('')
const pickedWatchDir = ref('')
const watchBusyId = ref<string | null>(null)
let unsubFolderSync: (() => void) | null = null

async function refreshWatchState() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  try {
    const [snap, kbs] = await Promise.all([
      bridge.watchGetState(),
      fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' }).catch(() => []),
    ])
    watchState.value = snap
    watchKbs.value = kbs
    if (!selectedWatchKbId.value && kbs.length > 0) {
      selectedWatchKbId.value = kbs[0]!.id
    }
  } catch {
    // ignore
  }
}

async function handlePickWatchDir() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  const dir = await bridge.watchPickDir()
  if (dir) pickedWatchDir.value = dir
}

async function handleAddFolderWatch() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  if (!selectedWatchKbId.value || !pickedWatchDir.value) {
    ElMessage.warning('请先选择目标课程知识库与本机监听文件夹')
    return
  }
  const kb = watchKbs.value.find((k) => k.id === selectedWatchKbId.value)
  watchBusyId.value = '__add__'
  try {
    watchState.value = await bridge.watchAddBinding({
      kbId: selectedWatchKbId.value,
      kbName: kb?.name || '课程知识库',
      localDir: pickedWatchDir.value,
      autoStage2: true,
    })
    pickedWatchDir.value = ''
    ElMessage.success('已开启该课程文件夹实时监听与 SHA-256 去重增量同步')
  } finally {
    watchBusyId.value = null
  }
}

async function handleToggleFolderWatch(bindingId: string, enabled: boolean) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  watchState.value = await bridge.watchToggleBinding(bindingId, enabled)
}

async function handleRemoveFolderWatch(bindingId: string) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  watchState.value = await bridge.watchRemoveBinding(bindingId)
  ElMessage.success('已移除目录同步绑定')
}

async function handleSyncFolderNow(bindingId: string) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  watchBusyId.value = bindingId
  try {
    watchState.value = await bridge.watchSyncNow(bindingId)
    ElMessage.success('已完成一轮目录 SHA-256 去重扫描同步')
  } finally {
    watchBusyId.value = null
  }
}

async function refreshSkills(forceReload = false) {
  loadingSkills.value = true
  try {
    const state = await loadAllSkills(forceReload)
    skillsList.value = state.skills
    skillsDirPath.value = state.skillsDir
  } finally {
    loadingSkills.value = false
  }
}

async function handleToggleSkill(skill: SkillDefinition, nextEnabled: boolean) {
  const state = await setSkillEnabledState(skill.id, nextEnabled)
  skillsList.value = state.skills
  window.dispatchEvent(new CustomEvent('smlos:skills-updated'))
}

async function handleOpenSkillsDir() {
  const bridge = getDesktopBridge()
  if (!bridge) {
    ElMessage.info('本地 SKILL.md 目录加载仅在 Electron 桌面端可用')
    return
  }
  await bridge.openSkillsDir()
}

async function handleCreateSampleSkill() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  await bridge.createSampleSkill()
  await refreshSkills(true)
  window.dispatchEvent(new CustomEvent('smlos:skills-updated'))
  ElMessage.success('已生成示例 SKILL.md（/paper-read），输入 / 即可调用')
}

async function handleReloadSkills() {
  await refreshSkills(true)
  window.dispatchEvent(new CustomEvent('smlos:skills-updated'))
  ElMessage.success('已热重载本地 SKILL.md 目录')
}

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
    if (open) {
      void loadMeta()
      void refreshSkills(false)
      void refreshMcpState()
      void refreshWatchState()
    }
  },
)

onMounted(() => {
  void loadMeta()
  void refreshSkills(false)
  void refreshMcpState()
  void refreshWatchState()
  const bridge = getDesktopBridge()
  if (bridge) {
    unsubFolderSync = bridge.onFolderSyncEvent((snap) => {
      watchState.value = snap
    })
  }
})

onBeforeUnmount(() => {
  unsubFolderSync?.()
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
          :class="{ 'is-active': activeTab === 'skills' }"
          @click="activeTab = 'skills'"
        >
          <Sparkles :size="15" />
          <span>SKILL 技能管理</span>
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
        <button
          type="button"
          class="ds-nav-item"
          :class="{ 'is-active': activeTab === 'sync' }"
          @click="activeTab = 'sync'"
        >
          <FolderSync :size="15" />
          <span>课程目录同步</span>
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

        <!-- Tab 5: SKILL.md 技能适配器管理 -->
        <template v-else-if="activeTab === 'skills'">
          <div class="ds-head-row">
            <h4 class="ds-heading">SKILL.md 技能适配器</h4>
            <div class="ds-skill-actions">
              <el-button v-if="desktopEnv" size="small" :loading="loadingSkills" @click="handleReloadSkills">
                <RefreshCw :size="12" style="margin-right: 4px" /> 刷新
              </el-button>
              <el-button v-if="desktopEnv" size="small" @click="handleCreateSampleSkill">
                <FilePlus2 :size="12" style="margin-right: 4px" /> 生成示例
              </el-button>
              <el-button v-if="desktopEnv" size="small" type="primary" plain @click="handleOpenSkillsDir">
                <FolderOpen :size="12" style="margin-right: 4px" /> 打开目录
              </el-button>
            </div>
          </div>
          <p class="ds-desc">
            兼容标准 <code>SKILL.md</code>（YAML Frontmatter + 指令正文 + 工具白名单）。启用后在输入框输入 <code>/</code> 即可一键调用。
            <span v-if="desktopEnv">本地扫描目录：<code>{{ skillsDirPath }}</code></span>
          </p>

          <div class="ds-skill-list smlos-thin-scroll">
            <div v-for="sk in skillsList" :key="sk.id" class="ds-skill-card">
              <div class="ds-skill-main">
                <div class="ds-skill-top">
                  <strong>{{ sk.name }}</strong>
                  <code class="ds-skill-cmd">/{{ sk.command }}</code>
                  <span class="ds-skill-src" :class="{ 'is-local': sk.source === 'local' }">
                    {{ sk.source === 'local' ? '本地 SKILL.md' : '内置' }}
                  </span>
                </div>
                <p class="ds-skill-desc">{{ sk.description }}</p>
                <div v-if="sk.allowedTools.length > 0" class="ds-skill-tools">
                  <span v-for="tool in sk.allowedTools.slice(0, 4)" :key="tool" class="ds-tool-pill">
                    {{ tool }}
                  </span>
                  <span v-if="sk.allowedTools.length > 4" class="ds-tool-pill">
                    +{{ sk.allowedTools.length - 4 }}
                  </span>
                </div>
              </div>
              <el-switch
                :model-value="sk.enabled"
                size="small"
                @change="(v: string | number | boolean) => handleToggleSkill(sk, Boolean(v))"
              />
            </div>
          </div>
        </template>

        <!-- Tab 6: Electron 标准 MCP Host 管理面板（TASK-034） -->
        <template v-else-if="activeTab === 'mcp'">
          <div class="ds-head-row">
            <h4 class="ds-heading">标准 MCP 工具扩展（Stdio Host）</h4>
            <div v-if="desktopEnv" class="ds-skill-actions">
              <el-button
                size="small"
                :loading="mcpBusyId === '__builtin__'"
                @click="handleAddBuiltinStudyMcp"
              >
                <Sparkles :size="12" style="margin-right: 4px" /> 一键启用内置课件 MCP
              </el-button>
              <el-button
                size="small"
                type="primary"
                plain
                @click="showAddMcpForm = !showAddMcpForm"
              >
                <Plus :size="12" style="margin-right: 3px" /> 添加自定义
              </el-button>
            </div>
          </div>

          <p v-if="!desktopEnv" class="ds-desc">
            标准本地 stdio MCP Host 与目录白名单沙箱仅在 Electron 桌面客户端下可用。
          </p>

          <template v-else>
            <!-- 目录白名单沙箱 -->
            <div class="ds-mcp-box">
              <div class="ds-mcp-box-head">
                <span class="ds-mcp-box-title">
                  <ShieldCheck :size="13" />
                  <span>本地目录白名单沙箱（严防路径穿越）</span>
                </span>
                <button type="button" class="ds-mini-link" @click="handlePickMcpDir">
                  + 授权目录
                </button>
              </div>
              <div v-if="mcpState.allowedDirs.length === 0" class="ds-mcp-empty-inline">
                暂未授权目录；涉及本地路径的 MCP 工具调用将被沙箱自动拦截。
              </div>
              <div v-else class="ds-dir-list">
                <div v-for="dir in mcpState.allowedDirs" :key="dir" class="ds-dir-row">
                  <code class="ds-dir-path" :title="dir">{{ dir }}</code>
                  <button type="button" class="ds-dir-del" title="移除授权" @click="handleRemoveMcpDir(dir)">
                    <Trash2 :size="12" />
                  </button>
                </div>
              </div>
            </div>

            <!-- 新增自定义 Stdio MCP Server 表单 -->
            <div v-if="showAddMcpForm" class="ds-mcp-form">
              <div class="ds-field">
                <label>服务名称</label>
                <input v-model="mcpForm.name" type="text" placeholder="例如：本地文件系统 / Git / SQLite" />
              </div>
              <div class="ds-mcp-form-grid">
                <div class="ds-field">
                  <label>启动命令 (Command)</label>
                  <input v-model="mcpForm.command" type="text" placeholder="npx / uvx / node / python" />
                </div>
                <div class="ds-field">
                  <label>参数 (空格分隔)</label>
                  <input v-model="mcpForm.argsText" type="text" placeholder="-y @modelcontextprotocol/server-filesystem D:\Courses" />
                </div>
              </div>
              <div class="ds-mcp-form-foot">
                <label class="ds-check-inline">
                  <input v-model="mcpForm.requireApproval" type="checkbox" />
                  <span>每次调用均弹出人工审批（写操作强制审批）</span>
                </label>
                <div class="ds-skill-actions">
                  <el-button size="small" @click="showAddMcpForm = false">取消</el-button>
                  <el-button
                    size="small"
                    type="primary"
                    :loading="mcpBusyId === '__save__'"
                    @click="handleSaveCustomMcp"
                  >
                    保存并连接
                  </el-button>
                </div>
              </div>
            </div>

            <!-- 已配置 MCP Server 列表 -->
            <div class="ds-skill-list smlos-thin-scroll">
              <div v-if="mcpState.servers.length === 0" class="ds-mcp-placeholder">
                <Plug :size="18" style="color: var(--color-primary)" />
                <div>
                  <strong>尚未接入本地 MCP Server</strong>
                  <small>点击右上角「一键启用内置课件 MCP」即可零配置体验官方 JSON-RPC Stdio 工具发现与白名单只读检索，或添加任意第三方 MCP Server。</small>
                </div>
              </div>

              <div v-for="srv in mcpState.servers" :key="srv.config.id" class="ds-skill-card">
                <div class="ds-skill-main">
                  <div class="ds-skill-top">
                    <span class="ds-mcp-dot" :class="`is-${srv.status}`" />
                    <strong>{{ srv.config.name }}</strong>
                    <span class="ds-skill-src" :class="{ 'is-local': srv.status === 'connected' }">
                      {{
                        srv.status === 'connected'
                          ? `已连接 · ${srv.toolCount} 个工具`
                          : srv.status === 'connecting'
                            ? '连接中…'
                            : srv.status === 'error'
                              ? '连接失败'
                              : '未连接'
                      }}
                    </span>
                  </div>
                  <p class="ds-skill-desc">
                    <code>{{ srv.config.command }} {{ (srv.config.args || []).join(' ') }}</code>
                  </p>
                  <p v-if="srv.lastError" class="ds-mcp-err">{{ srv.lastError }}</p>
                  <div v-if="srv.tools.length > 0" class="ds-skill-tools">
                    <span
                      v-for="t in srv.tools"
                      :key="t.qualifiedName"
                      class="ds-tool-pill"
                      :title="t.description"
                    >
                      {{ t.rawName }} · {{ t.requiresApproval ? '需审批' : '只读' }}
                    </span>
                  </div>
                </div>
                <div class="ds-mcp-ops">
                  <button
                    type="button"
                    class="ds-mcp-op-btn"
                    :disabled="mcpBusyId === srv.config.id"
                    :title="srv.status === 'connected' ? '断开连接' : '启动连接'"
                    @click="handleToggleMcpConnection(srv.config.id, srv.status === 'connected')"
                  >
                    <Square v-if="srv.status === 'connected'" :size="12" />
                    <Play v-else :size="12" />
                  </button>
                  <button
                    type="button"
                    class="ds-mcp-op-btn is-del"
                    :disabled="mcpBusyId === srv.config.id"
                    title="删除服务"
                    @click="handleDeleteMcp(srv.config.id)"
                  >
                    <Trash2 :size="12" />
                  </button>
                </div>
              </div>
            </div>
          </template>
        </template>

        <!-- Tab 7: 本地课程目录监听与 SHA-256 去重增量同步（TASK-035） -->
        <template v-else>
          <div class="ds-head-row">
            <h4 class="ds-heading">本地课程目录自动同步</h4>
            <span v-if="desktopEnv" class="ds-skill-src" :class="{ 'is-local': watchState.hasAuthToken }">
              {{ watchState.hasAuthToken ? '同步凭证就绪' : '待登录后同步' }}
            </span>
          </div>
          <p class="ds-desc">
            基于 <code>chokidar</code> 监听本机课程文件夹（支持 PDF / DOCX / PPTX / XLSX / MD / TXT / CSV），新增或修改文件自动计算 SHA-256 指纹去重并增量上传至目标知识库，同时弹出系统托盘通知。
          </p>

          <p v-if="!desktopEnv" class="ds-desc">
            本机文件系统目录监听仅在 Electron 桌面客户端下可用。
          </p>

          <template v-else>
            <div class="ds-mcp-form">
              <div class="ds-field">
                <label>目标课程知识库</label>
                <el-select v-model="selectedWatchKbId" placeholder="选择同步目标知识库" size="small" style="width: 100%">
                  <el-option v-for="kb in watchKbs" :key="kb.id" :label="kb.name" :value="kb.id" />
                </el-select>
              </div>
              <div class="ds-field">
                <label>本机监听目录</label>
                <div class="ds-watch-dir-row">
                  <input v-model="pickedWatchDir" type="text" readonly placeholder="点击右侧按钮选择本机课程文件夹…" />
                  <el-button size="small" @click="handlePickWatchDir">
                    <FolderOpen :size="12" style="margin-right: 4px" /> 选择目录
                  </el-button>
                </div>
              </div>
              <div class="ds-footer-row" style="margin-top: 0">
                <span class="ds-version-note">内容相同文件自动按 SHA-256 跳过，零重复解析</span>
                <el-button
                  size="small"
                  type="primary"
                  :loading="watchBusyId === '__add__'"
                  :disabled="!selectedWatchKbId || !pickedWatchDir"
                  @click="handleAddFolderWatch"
                >
                  <Plus :size="12" style="margin-right: 3px" /> 绑定并开启监听
                </el-button>
              </div>
            </div>

            <div class="ds-skill-list smlos-thin-scroll">
              <div v-if="watchState.bindings.length === 0" class="ds-mcp-placeholder">
                <FolderSync :size="18" style="color: var(--color-primary)" />
                <div>
                  <strong>尚未绑定自动同步目录</strong>
                  <small>将本机「课件下载」或「课程资料」目录绑定至对应知识库后，今后放入新 PDF/PPT 即可自动解析入库。</small>
                </div>
              </div>

              <div v-for="item in watchState.bindings" :key="item.binding.id" class="ds-skill-card">
                <div class="ds-skill-main">
                  <div class="ds-skill-top">
                    <span class="ds-mcp-dot" :class="item.active ? 'is-connected' : 'is-disconnected'" />
                    <strong>{{ item.binding.kbName }}</strong>
                    <span class="ds-skill-src" :class="{ 'is-local': item.active }">
                      {{ item.active ? `监听中 · 已同步 ${item.syncedFileCount} 份` : '已暂停' }}
                    </span>
                  </div>
                  <p class="ds-skill-desc"><code>{{ item.binding.localDir }}</code></p>
                  <p v-if="item.lastError" class="ds-mcp-err">{{ item.lastError }}</p>
                </div>
                <div class="ds-mcp-ops">
                  <el-switch
                    :model-value="item.binding.enabled"
                    size="small"
                    @change="(v: string | number | boolean) => handleToggleFolderWatch(item.binding.id, Boolean(v))"
                  />
                  <button
                    type="button"
                    class="ds-mcp-op-btn"
                    :disabled="watchBusyId === item.binding.id"
                    title="立即全量扫描去重同步"
                    @click="handleSyncFolderNow(item.binding.id)"
                  >
                    <RefreshCw :size="12" />
                  </button>
                  <button
                    type="button"
                    class="ds-mcp-op-btn is-del"
                    title="移除绑定"
                    @click="handleRemoveFolderWatch(item.binding.id)"
                  >
                    <Trash2 :size="12" />
                  </button>
                </div>
              </div>
            </div>

            <div v-if="watchState.recentLogs.length > 0" class="ds-mcp-box">
              <div class="ds-mcp-box-head">
                <span class="ds-mcp-box-title">最近同步流水</span>
              </div>
              <div class="ds-dir-list">
                <div v-for="lg in watchState.recentLogs.slice(0, 5)" :key="lg.id" class="ds-dir-row">
                  <span class="ds-dir-path">
                    <strong>{{ lg.filename }}</strong> · {{ lg.message }}
                  </span>
                  <code style="font-size: 10.5px; color: var(--color-text-muted)">{{ lg.sha256Short }}</code>
                </div>
              </div>
            </div>
          </template>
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

.ds-skill-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.ds-skill-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 280px;
  overflow-y: auto;
  padding-right: 4px;
}

.ds-skill-card {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 11px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.ds-skill-main {
  min-width: 0;
  flex: 1;
}

.ds-skill-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.ds-skill-top strong {
  font-size: 13px;
  color: var(--color-text);
}

.ds-skill-cmd {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 6px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.ds-skill-src {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 6px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-muted);
}

.ds-skill-src.is-local {
  color: var(--color-success);
  border-color: color-mix(in srgb, var(--color-success) 35%, var(--color-border));
}

.ds-skill-desc {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--color-text-secondary);
  line-height: 1.45;
}

.ds-skill-tools {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 6px;
}

.ds-tool-pill {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 10.5px;
  padding: 1px 5px;
  border-radius: 5px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
}

.ds-mcp-box {
  padding: 9px 11px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ds-mcp-box-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.ds-mcp-box-title {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text);
}

.ds-mini-link {
  border: none;
  background: transparent;
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.ds-mcp-empty-inline {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.ds-dir-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ds-dir-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 4px 8px;
  border-radius: 7px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
}

.ds-dir-path {
  font-size: 11.5px;
  color: var(--color-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ds-dir-del {
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  cursor: pointer;
  display: inline-flex;
  padding: 2px;
}

.ds-dir-del:hover {
  color: var(--color-danger);
}

.ds-mcp-form {
  padding: 10px 12px;
  border-radius: 11px;
  border: 1px solid color-mix(in srgb, var(--color-primary) 35%, var(--color-border));
  background: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ds-mcp-form-grid {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr);
  gap: 8px;
}

.ds-mcp-form-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.ds-check-inline {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--color-text-secondary);
  cursor: pointer;
}

.ds-mcp-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: var(--color-text-muted);
  flex-shrink: 0;
}

.ds-mcp-dot.is-connected {
  background: var(--color-success);
}

.ds-mcp-dot.is-connecting {
  background: var(--color-warning);
}

.ds-mcp-dot.is-error {
  background: var(--color-danger);
}

.ds-mcp-err {
  margin: 4px 0 0;
  font-size: 11.5px;
  color: var(--color-danger);
  word-break: break-word;
}

.ds-mcp-ops {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.ds-mcp-op-btn {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.ds-mcp-op-btn:hover:not(:disabled) {
  color: var(--color-primary);
  border-color: var(--color-primary);
}

.ds-mcp-op-btn.is-del:hover:not(:disabled) {
  color: var(--color-danger);
  border-color: var(--color-danger);
}

.ds-watch-dir-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ds-watch-dir-row input {
  flex: 1;
  min-width: 0;
}
</style>
