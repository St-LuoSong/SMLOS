<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  Check,
  Cpu,
  Download,
  ExternalLink,
  FilePlus2,
  FolderOpen,
  FolderSync,
  Globe,
  HardDrive,
  Info,
  KeyRound,
  Keyboard,
  LogOut,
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
  Star,
  Trash2,
  UserCog,
  Zap,
} from 'lucide-vue-next'
import SmlosLogo from '@/components/common/SmlosLogo.vue'
import {
  changeUserPassword,
  fetchUserSessions,
  revokeUserSession,
  updateUserProfile,
  type UserSessionItem,
} from '@/services/auth'
import { extractApiError } from '@/services/http'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import {
  createProvider,
  deleteProvider,
  fetchProviders,
  setDefaultProvider,
  testProviderConnection,
  toggleProvider,
  type ModelCapability,
  type ProviderItem,
  type ProviderType,
} from '@/services/providers'
import {
  loadAllSkills,
  setSkillEnabledState,
  type SkillDefinition,
} from '@/services/skills'
import { useAuthStore } from '@/stores/auth'
import { THEME_PRESETS, useThemeStore, type ThemePresetId } from '@/stores/theme'
import {
  getDesktopBridge,
  isElectronDesktop,
  type DesktopMetaInfo,
  type FolderWatchStateSnapshot,
  type McpHostStateSnapshot,
  type PreviewCacheStats,
  type UpdateCheckResult,
  type UpdateDownloadProgress,
} from '@/utils/desktop'

export type SettingsTabKey =
  | 'server'
  | 'account'
  | 'models'
  | 'theme'
  | 'shortcuts'
  | 'skills'
  | 'mcp'
  | 'sync'
  | 'about'

const props = defineProps<{
  modelValue: boolean
  initialTab?: SettingsTabKey
}>()

const emit = defineEmits<{
  'update:modelValue': [val: boolean]
  serverUpdated: [serverUrl: string]
}>()

const router = useRouter()
const themeStore = useThemeStore()
const authStore = useAuthStore()
const desktopEnv = isElectronDesktop()

const activeTab = ref<SettingsTabKey>('server')

// ==================== 1. 常规、连接、开机自启与本地 PDF 缓存（绝不暴露云端 IP） ====================
const meta = ref<DesktopMetaInfo | null>(null)
const serverPreset = ref<'cloud' | 'local' | 'custom'>('cloud')
const customUrl = ref('')
const spotlightShortcut = ref('Alt+Space')
const captureShortcut = ref('Alt+Shift+A')
const autoLaunch = ref(false)
const cacheStats = ref<PreviewCacheStats>({ fileCount: 0, totalBytes: 0, cacheDir: '' })
const clearingCache = ref(false)
const saving = ref(false)

function formatBytes(bytes: number): string {
  if (!bytes || bytes <= 0) return '0 B'
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

async function loadMetaAndCache() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  try {
    const [info, stats] = await Promise.all([bridge.getMeta(), bridge.getCacheStats()])
    meta.value = info
    serverPreset.value = info.serverConfig.preset
    customUrl.value = info.serverConfig.preset === 'custom' ? info.serverConfig.serverBaseUrl : ''
    spotlightShortcut.value = info.serverConfig.spotlightShortcut
    captureShortcut.value = info.serverConfig.captureShortcut
    autoLaunch.value = Boolean(info.serverConfig.autoLaunch)
    cacheStats.value = stats
  } catch {
    // ignore
  }
}

function selectServerPreset(preset: 'cloud' | 'local' | 'custom') {
  serverPreset.value = preset
  if (preset !== 'custom') {
    customUrl.value = ''
  }
}

async function saveConnectionAndShortcuts() {
  const bridge = getDesktopBridge()
  if (!bridge) {
    ElMessage.info('当前处于浏览器模式，桌面连接配置仅在客户端生效')
    return
  }
  if (serverPreset.value === 'custom' && !customUrl.value.trim()) {
    ElMessage.warning('请输入私有部署服务器地址')
    return
  }
  saving.value = true
  try {
    const patch: Record<string, unknown> = {
      preset: serverPreset.value,
      spotlightShortcut: spotlightShortcut.value.trim(),
      captureShortcut: captureShortcut.value.trim(),
    }
    if (serverPreset.value === 'custom') {
      patch.serverBaseUrl = customUrl.value.trim()
    } else if (serverPreset.value === 'local') {
      patch.serverBaseUrl = 'http://127.0.0.1:8080'
    } else {
      patch.serverBaseUrl = ''
    }
    const saved = await bridge.setServerConfig(patch)
    emit('serverUpdated', saved.serverBaseUrl)
    ElMessage.success(
      saved.preset === 'cloud'
        ? '已切换至官方云端服务'
        : saved.preset === 'local'
          ? '已切换至本地 Docker 后端'
          : '自定义服务器配置已生效',
    )
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '保存桌面配置失败')
  } finally {
    saving.value = false
  }
}

async function handleToggleAutoLaunch(val: boolean) {
  const bridge = getDesktopBridge()
  if (!bridge) return
  autoLaunch.value = await bridge.setAutoLaunch(val)
  ElMessage.success(autoLaunch.value ? '已开启开机自动启动' : '已关闭开机自动启动')
}

async function handleClearPreviewCache() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  clearingCache.value = true
  try {
    cacheStats.value = await bridge.clearPreviewCache()
    ElMessage.success('已清空本地 PDF 预览缓存')
  } finally {
    clearingCache.value = false
  }
}

// ==================== 2. 原生内嵌「账号与安全」 ====================
const profileForm = ref({ nickname: '', bio: '' })
const savingProfile = ref(false)
const pwdForm = ref({ currentPassword: '', newPassword: '', confirmPassword: '' })
const savingPwd = ref(false)
const sessionsList = ref<UserSessionItem[]>([])
const loadingSessions = ref(false)

const userAvatarLetter = computed(() =>
  (authStore.user?.nickname || authStore.user?.username || 'S').slice(0, 1).toUpperCase(),
)

async function loadAccountData() {
  if (!authStore.user) return
  profileForm.value = {
    nickname: authStore.user.nickname || authStore.user.username || '',
    bio: authStore.user.bio || '',
  }
  loadingSessions.value = true
  try {
    sessionsList.value = await fetchUserSessions()
  } catch {
    sessionsList.value = []
  } finally {
    loadingSessions.value = false
  }
}

async function handleSaveProfile() {
  const nickname = profileForm.value.nickname.trim()
  if (!nickname) {
    ElMessage.warning('显示昵称不能为空')
    return
  }
  savingProfile.value = true
  try {
    const updated = await updateUserProfile({
      nickname,
      bio: profileForm.value.bio.trim(),
    })
    authStore.setUser(updated)
    ElMessage.success('个人资料已更新')
  } catch (err) {
    ElMessage.error(extractApiError(err, '更新个人资料失败'))
  } finally {
    savingProfile.value = false
  }
}

async function handleChangePassword() {
  if (!pwdForm.value.currentPassword || !pwdForm.value.newPassword) {
    ElMessage.warning('请填写当前密码与新密码')
    return
  }
  if (pwdForm.value.newPassword.length < 8) {
    ElMessage.warning('新密码长度至少 8 位')
    return
  }
  if (pwdForm.value.newPassword !== pwdForm.value.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  savingPwd.value = true
  try {
    await changeUserPassword({
      currentPassword: pwdForm.value.currentPassword,
      newPassword: pwdForm.value.newPassword,
    })
    pwdForm.value = { currentPassword: '', newPassword: '', confirmPassword: '' }
    ElMessage.success('密码已修改，其他设备会话已自动注销')
    void loadAccountData()
  } catch (err) {
    ElMessage.error(extractApiError(err, '修改密码失败'))
  } finally {
    savingPwd.value = false
  }
}

async function handleRevokeSession(sessionId: string) {
  try {
    await revokeUserSession(sessionId)
    sessionsList.value = sessionsList.value.filter((s) => s.id !== sessionId)
    ElMessage.success('已下线该设备会话')
  } catch (err) {
    ElMessage.error(extractApiError(err, '注销设备失败'))
  }
}

async function handleLogoutAccount() {
  emit('update:modelValue', false)
  await authStore.logout()
  void router.replace('/login')
}

// ==================== 3. 原生内嵌「AI 模型配置」 ====================
const providersList = ref<ProviderItem[]>([])
const loadingProviders = ref(false)
const testingProviderId = ref<string | null>(null)
const showAddProviderForm = ref(false)
const creatingProvider = ref(false)
const providerForm = ref({
  name: '',
  providerType: 'deepseek' as ProviderType,
  baseUrl: 'https://api.deepseek.com/v1',
  apiKey: '',
  modelName: 'deepseek-chat',
  modelCapability: 'CHAT' as ModelCapability,
  supportsReasoningEffort: false,
  isDefault: false,
})

const PROVIDER_TYPE_DEFAULTS: Record<ProviderType, { baseUrl: string; model: string }> = {
  deepseek: { baseUrl: 'https://api.deepseek.com/v1', model: 'deepseek-chat' },
  openai: { baseUrl: 'https://api.openai.com/v1', model: 'gpt-4o-mini' },
  openai_compatible: { baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', model: 'qwen-plus' },
  gemini: { baseUrl: 'https://generativelanguage.googleapis.com/v1beta/openai/', model: 'gemini-2.5-flash' },
  anthropic: { baseUrl: 'https://api.anthropic.com/v1', model: 'claude-3-5-sonnet-latest' },
  ollama: { baseUrl: 'http://127.0.0.1:11434/v1', model: 'qwen2.5:7b' },
  cohere: { baseUrl: 'https://api.cohere.ai/v1', model: 'rerank-v3.5' },
  jina_ai: { baseUrl: 'https://api.jina.ai/v1', model: 'jina-reranker-v2-base-multilingual' },
}

function handleProviderTypeChange(t: ProviderType) {
  const preset = PROVIDER_TYPE_DEFAULTS[t]
  if (preset) {
    providerForm.value.baseUrl = preset.baseUrl
    providerForm.value.modelName = preset.model
  }
}

async function loadProvidersList() {
  loadingProviders.value = true
  try {
    providersList.value = await fetchProviders()
  } catch {
    providersList.value = []
  } finally {
    loadingProviders.value = false
  }
}

async function handleCreateProvider() {
  if (!providerForm.value.name.trim() || !providerForm.value.modelName.trim()) {
    ElMessage.warning('请填写模型显示名称与模型标识（Model Name）')
    return
  }
  creatingProvider.value = true
  try {
    await createProvider({
      scope: authStore.isAdmin ? 'SYSTEM' : 'USER',
      name: providerForm.value.name.trim(),
      providerType: providerForm.value.providerType,
      baseUrl: providerForm.value.baseUrl.trim(),
      apiKey: providerForm.value.apiKey.trim() || undefined,
      modelName: providerForm.value.modelName.trim(),
      modelCapability: providerForm.value.modelCapability,
      supportsReasoningEffort: providerForm.value.supportsReasoningEffort,
      isDefault: providerForm.value.isDefault,
      enabled: true,
    })
    showAddProviderForm.value = false
    providerForm.value.name = ''
    providerForm.value.apiKey = ''
    ElMessage.success('模型配置已添加')
    await loadProvidersList()
  } catch (err) {
    ElMessage.error(extractApiError(err, '添加模型配置失败'))
  } finally {
    creatingProvider.value = false
  }
}

async function handleTestProvider(p: ProviderItem) {
  testingProviderId.value = p.id
  try {
    const res = await testProviderConnection(p.id)
    if (res.success) {
      ElMessage.success(`「${p.modelName}」连通正常 (${res.latencyMs}ms)`)
    } else {
      ElMessage.error(res.errorMessage || '模型连通测试失败')
    }
    await loadProvidersList()
  } catch (err) {
    ElMessage.error(extractApiError(err, '测试连通失败'))
  } finally {
    testingProviderId.value = null
  }
}

async function handleSetDefaultProvider(p: ProviderItem) {
  try {
    await setDefaultProvider(p.id)
    ElMessage.success(`已将「${p.modelName}」设为默认模型`)
    await loadProvidersList()
  } catch (err) {
    ElMessage.error(extractApiError(err, '设置默认模型失败'))
  }
}

async function handleToggleProviderEnabled(p: ProviderItem) {
  try {
    await toggleProvider(p.id)
    await loadProvidersList()
  } catch (err) {
    ElMessage.error(extractApiError(err, '切换状态失败'))
  }
}

async function handleDeleteProvider(p: ProviderItem) {
  try {
    await deleteProvider(p.id)
    ElMessage.success(`已移除模型「${p.modelName}」`)
    await loadProvidersList()
  } catch (err) {
    ElMessage.error(extractApiError(err, '删除模型失败'))
  }
}

// ==================== 4. SKILL.md 技能适配器管理 ====================
const skillsList = ref<SkillDefinition[]>([])
const skillsDirPath = ref('~/.smlos/skills')
const loadingSkills = ref(false)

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
    ElMessage.info('本地 SKILL.md 目录加载仅在桌面客户端可用')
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

// ==================== 5. Electron 标准 MCP Host 管理 ====================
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
    ElMessage.success('已启动内置本地课件 MCP（已发现 2 个沙箱只读工具）')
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
  const args = mcpForm.value.argsText.trim().split(/\s+/).filter(Boolean)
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
    ElMessage.success('MCP Server 已保存并尝试连接')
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

// ==================== 6. 本地课程目录自动同步 ====================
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

// ==================== 7. 「关于软件」与 GitHub Release 检查更新 ====================
const checkingUpdate = ref(false)
const updateInfo = ref<UpdateCheckResult | null>(null)
const downloadState = ref<UpdateDownloadProgress | null>(null)
let unsubUpdateProgress: (() => void) | null = null

const RELEASE_HIGHLIGHTS = [
  { version: 'v3.0.0', date: '2026-12-29', notes: '端云协同桌面 AI Agent 正式版：自研多步状态机、3 档人工审批、工作成果中心、SKILL.md 协议、标准 Stdio MCP Host、课程目录 SHA-256 增量同步与本地 PDF 极速磁盘缓存。' },
  { version: 'v2.0.0', date: '2026-12-18', notes: '知识库双轨预览（PDF/DOCX/PPTX/XLSX）、5 形态原生文档引擎、模板化智能组卷与英语遗忘曲线学习中心。' },
]

async function handleCheckGithubUpdate() {
  const bridge = getDesktopBridge()
  if (!bridge) {
    ElMessage.info('客户端自动检查更新仅在桌面端可用')
    return
  }
  checkingUpdate.value = true
  try {
    const res = await bridge.checkUpdate()
    updateInfo.value = res
    if (res.error) {
      ElMessage.warning(`检查更新未完成：${res.error}`)
    } else if (res.hasUpdate) {
      ElMessage.success(`发现新版本 v${res.latestVersion}！`)
    } else {
      ElMessage.success(`当前已是最新版本 v${res.currentVersion}`)
    }
  } finally {
    checkingUpdate.value = false
  }
}

async function handleDownloadUpdate() {
  const bridge = getDesktopBridge()
  if (!bridge || !updateInfo.value?.downloadUrl) return
  downloadState.value = { status: 'downloading', receivedBytes: 0, totalBytes: updateInfo.value.assetSizeBytes, percent: 1 }
  const finalRes = await bridge.downloadUpdate(updateInfo.value.downloadUrl, updateInfo.value.assetName)
  downloadState.value = finalRes
  if (finalRes.status === 'done') {
    ElMessage.success('新版安装包已下载至「下载」文件夹')
  } else if (finalRes.error) {
    ElMessage.error(finalRes.error)
  }
}

async function handleOpenDownloaded(launchDirectly: boolean) {
  const bridge = getDesktopBridge()
  const p = downloadState.value?.savedPath
  if (!bridge || !p) return
  await bridge.openDownloadedUpdate(p, launchDirectly)
}

function handleOpenExternal(url: string) {
  const bridge = getDesktopBridge()
  if (bridge) {
    void bridge.openExternal(url)
  } else {
    window.open(url, '_blank', 'noopener')
  }
}

function pickTheme(id: ThemePresetId) {
  themeStore.setPreset(id)
}

function jumpAndClose(path: string) {
  emit('update:modelValue', false)
  void router.push(path)
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      if (props.initialTab) {
        activeTab.value = props.initialTab
      }
      void loadMetaAndCache()
      void loadAccountData()
      void loadProvidersList()
      void refreshSkills(false)
      void refreshMcpState()
      void refreshWatchState()
    }
  },
)

watch(
  () => props.initialTab,
  (tab) => {
    if (tab && props.modelValue) {
      activeTab.value = tab
    }
  },
)

onMounted(() => {
  void loadMetaAndCache()
  const bridge = getDesktopBridge()
  if (bridge) {
    unsubFolderSync = bridge.onFolderSyncEvent((snap) => {
      watchState.value = snap
    })
    unsubUpdateProgress = bridge.onUpdateProgress((prog) => {
      downloadState.value = prog
    })
  }
})

onBeforeUnmount(() => {
  unsubFolderSync?.()
  unsubUpdateProgress?.()
})
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    width="840px"
    title="系统设置"
    align-center
    append-to-body
    class="smlos-desktop-settings-dialog"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="ds-layout">
      <nav class="ds-nav smlos-thin-scroll">
        <div class="ds-nav-group-label">通用与账号</div>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'server' }" @click="activeTab = 'server'">
          <Server :size="15" /><span>常规与连接</span>
        </button>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'account' }" @click="activeTab = 'account'">
          <UserCog :size="15" /><span>账号与安全</span>
        </button>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'models' }" @click="activeTab = 'models'">
          <Cpu :size="15" /><span>AI 模型配置</span>
        </button>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'theme' }" @click="activeTab = 'theme'">
          <Palette :size="15" /><span>外观多主题</span>
        </button>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'shortcuts' }" @click="activeTab = 'shortcuts'">
          <Keyboard :size="15" /><span>快捷键与截屏</span>
        </button>

        <div class="ds-nav-group-label">Agent 能力扩展</div>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'skills' }" @click="activeTab = 'skills'">
          <Sparkles :size="15" /><span>SKILL 技能管理</span>
        </button>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'mcp' }" @click="activeTab = 'mcp'">
          <Plug :size="15" /><span>MCP 工具扩展</span>
        </button>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'sync' }" @click="activeTab = 'sync'">
          <FolderSync :size="15" /><span>课程目录同步</span>
        </button>

        <div class="ds-nav-group-label">应用信息</div>
        <button type="button" class="ds-nav-item" :class="{ 'is-active': activeTab === 'about' }" @click="activeTab = 'about'">
          <Info :size="15" /><span>关于软件与更新</span>
        </button>
      </nav>

      <!-- 固定高度独立滚动内容区，切换任意 Tab 窗口尺寸绝对稳定不跳动 -->
      <section class="ds-pane smlos-thin-scroll">
        <!-- Tab 1: 常规与连接（彻底隐藏云端 IP） -->
        <template v-if="activeTab === 'server'">
          <h4 class="ds-heading">后端服务连接</h4>
          <p class="ds-desc">
            桌面端内置本地零缓冲流式代理，支持在官方云端与本地私有环境之间平滑切换，无需重启。
          </p>
          <div class="ds-radio-cards">
            <button type="button" class="ds-radio-card" :class="{ 'is-active': serverPreset === 'cloud' }" @click="selectServerPreset('cloud')">
              <Globe :size="16" />
              <div>
                <strong>官方云端服务（推荐）</strong>
                <small>开箱即用，知识库、对话、成果与学习记录全端自动同步</small>
              </div>
              <Check v-if="serverPreset === 'cloud'" :size="15" class="ds-check-ico" />
            </button>
            <button type="button" class="ds-radio-card" :class="{ 'is-active': serverPreset === 'local' }" @click="selectServerPreset('local')">
              <Server :size="16" />
              <div>
                <strong>本地 Docker 后端</strong>
                <small>连接本机 127.0.0.1:8080 实例，适合离线开发与隐私部署</small>
              </div>
              <Check v-if="serverPreset === 'local'" :size="15" class="ds-check-ico" />
            </button>
            <button type="button" class="ds-radio-card" :class="{ 'is-active': serverPreset === 'custom' }" @click="selectServerPreset('custom')">
              <Monitor :size="16" />
              <div>
                <strong>自定义私有部署</strong>
                <small>指向您自建或学校内网的 SMLOS 服务端地址</small>
              </div>
              <Check v-if="serverPreset === 'custom'" :size="15" class="ds-check-ico" />
            </button>
          </div>

          <div v-if="serverPreset === 'custom'" class="ds-field">
            <label>自定义服务地址</label>
            <input v-model="customUrl" type="text" placeholder="例如 https://smlos.yourdomain.com" />
          </div>

          <div class="ds-inline-actions">
            <el-button type="primary" size="small" :loading="saving" @click="saveConnectionAndShortcuts">
              保存连接模式
            </el-button>
          </div>

          <div class="ds-divider" />

          <h4 class="ds-heading">桌面端偏好与本地预览缓存</h4>
          <div v-if="desktopEnv" class="ds-setting-rows">
            <div class="ds-setting-row">
              <div>
                <strong>开机自动启动 SMLOS</strong>
                <small>开机后自动在后台就绪，随时用快捷键唤起悬浮伴学条与目录同步</small>
              </div>
              <el-switch :model-value="autoLaunch" @change="(v: string | number | boolean) => handleToggleAutoLaunch(Boolean(v))" />
            </div>
            <div class="ds-setting-row">
              <div>
                <strong><HardDrive :size="13" style="vertical-align: -2px; margin-right: 4px" />本地 PDF / 原件预览缓存</strong>
                <small>
                  当前已缓存 {{ cacheStats.fileCount }} 份文档（占用 {{ formatBytes(cacheStats.totalBytes) }}），命中 ETag 校验后二次打开 0ms 秒开
                </small>
              </div>
              <el-button size="small" :loading="clearingCache" :disabled="cacheStats.fileCount === 0" @click="handleClearPreviewCache">
                清空缓存
              </el-button>
            </div>
          </div>
        </template>

        <!-- Tab 2: 原生内嵌「账号与安全」（替代旧 Web 个人中心） -->
        <template v-else-if="activeTab === 'account'">
          <div class="ds-account-hero">
            <span class="ds-account-avatar">{{ userAvatarLetter }}</span>
            <div class="ds-account-meta">
              <div class="ds-account-name-row">
                <strong>{{ authStore.user?.nickname || authStore.user?.username || '用户' }}</strong>
                <span class="ds-skill-src">{{ authStore.isAdmin ? '系统管理员' : '学习者' }}</span>
              </div>
              <small>@{{ authStore.user?.username }} · {{ authStore.user?.email || '未绑定邮箱' }}</small>
            </div>
            <el-button size="small" type="danger" plain @click="handleLogoutAccount">
              <LogOut :size="12" style="margin-right: 4px" /> 退出登录
            </el-button>
          </div>

          <div class="ds-card-section">
            <h5 class="ds-sub-heading">基本资料</h5>
            <div class="ds-two-col">
              <div class="ds-field">
                <label>显示昵称</label>
                <input v-model="profileForm.nickname" type="text" placeholder="请输入昵称" />
              </div>
              <div class="ds-field">
                <label>个人简介</label>
                <input v-model="profileForm.bio" type="text" placeholder="例如：计算机系 · 冲刺考研中" />
              </div>
            </div>
            <div class="ds-inline-actions">
              <el-button size="small" type="primary" :loading="savingProfile" @click="handleSaveProfile">
                保存资料
              </el-button>
              <el-button v-if="authStore.isAdmin" size="small" plain @click="jumpAndClose('/settings/profile')">
                高级系统管理 ↗
              </el-button>
            </div>
          </div>

          <div class="ds-card-section">
            <h5 class="ds-sub-heading"><KeyRound :size="13" /> 修改登录密码</h5>
            <div class="ds-three-col">
              <div class="ds-field">
                <label>当前密码</label>
                <input v-model="pwdForm.currentPassword" type="password" placeholder="当前密码" />
              </div>
              <div class="ds-field">
                <label>新密码（≥8位）</label>
                <input v-model="pwdForm.newPassword" type="password" placeholder="输入新密码" />
              </div>
              <div class="ds-field">
                <label>确认新密码</label>
                <input v-model="pwdForm.confirmPassword" type="password" placeholder="再次输入新密码" />
              </div>
            </div>
            <div class="ds-inline-actions">
              <el-button size="small" :loading="savingPwd" @click="handleChangePassword">更新密码</el-button>
            </div>
          </div>

          <div class="ds-card-section">
            <div class="ds-head-row">
              <h5 class="ds-sub-heading">在线登录设备 ({{ sessionsList.length }})</h5>
              <button type="button" class="ds-mini-link" @click="loadAccountData">刷新</button>
            </div>
            <div v-if="loadingSessions" class="ds-mcp-empty-inline">正在加载会话记录…</div>
            <div v-else class="ds-dir-list">
              <div v-for="s in sessionsList.slice(0, 6)" :key="s.id" class="ds-dir-row">
                <span class="ds-dir-path">
                  <strong>{{ s.current ? '当前设备' : '已登录设备' }}</strong> · {{ s.deviceInfo?.slice(0, 44) || 'Desktop' }}
                </span>
                <button v-if="!s.current" type="button" class="ds-mini-link" style="color: var(--color-danger)" @click="handleRevokeSession(s.id)">
                  下线
                </button>
              </div>
            </div>
          </div>
        </template>

        <!-- Tab 3: 原生内嵌「AI 模型配置」 -->
        <template v-else-if="activeTab === 'models'">
          <div class="ds-head-row">
            <h4 class="ds-heading">AI 模型路由配置</h4>
            <div class="ds-skill-actions">
              <el-button size="small" :loading="loadingProviders" @click="loadProvidersList">
                <RefreshCw :size="12" style="margin-right: 4px" /> 刷新
              </el-button>
              <el-button size="small" type="primary" plain @click="showAddProviderForm = !showAddProviderForm">
                <Plus :size="12" style="margin-right: 3px" /> 新增模型
              </el-button>
            </div>
          </div>
          <p class="ds-desc">所有 API Key 均在服务端采用 AES-256-GCM 加密托管，桌面端与云端自动同步。</p>

          <div v-if="showAddProviderForm" class="ds-mcp-form">
            <div class="ds-two-col">
              <div class="ds-field">
                <label>显示名称</label>
                <input v-model="providerForm.name" type="text" placeholder="如：DeepSeek V3 / Qwen Plus" />
              </div>
              <div class="ds-field">
                <label>厂商类型</label>
                <select v-model="providerForm.providerType" class="ds-native-select" @change="handleProviderTypeChange(providerForm.providerType)">
                  <option value="deepseek">DeepSeek</option>
                  <option value="openai">OpenAI</option>
                  <option value="openai_compatible">OpenAI 兼容（通义/硅基流动等）</option>
                  <option value="gemini">Google Gemini</option>
                  <option value="anthropic">Anthropic Claude</option>
                  <option value="ollama">Ollama 本地模型</option>
                </select>
              </div>
            </div>
            <div class="ds-two-col">
              <div class="ds-field">
                <label>模型标识 (Model Name)</label>
                <input v-model="providerForm.modelName" type="text" placeholder="deepseek-chat" />
              </div>
              <div class="ds-field">
                <label>能力分类</label>
                <select v-model="providerForm.modelCapability" class="ds-native-select">
                  <option value="CHAT">对话 / Agent (CHAT)</option>
                  <option value="REASONING">深度推理 (REASONING)</option>
                  <option value="VISION">视觉识图 (VISION)</option>
                  <option value="EMBEDDING">向量化 (EMBEDDING)</option>
                  <option value="RERANKER">精排 (RERANKER)</option>
                </select>
              </div>
            </div>
            <div class="ds-two-col">
              <div class="ds-field">
                <label>API Base URL</label>
                <input v-model="providerForm.baseUrl" type="text" placeholder="https://api.deepseek.com/v1" />
              </div>
              <div class="ds-field">
                <label>API Key</label>
                <input v-model="providerForm.apiKey" type="password" placeholder="sk-..." />
              </div>
            </div>
            <div class="ds-mcp-form-foot">
              <label class="ds-check-inline">
                <input v-model="providerForm.isDefault" type="checkbox" />
                <span>设为该能力默认模型</span>
              </label>
              <div class="ds-skill-actions">
                <el-button size="small" @click="showAddProviderForm = false">取消</el-button>
                <el-button size="small" type="primary" :loading="creatingProvider" @click="handleCreateProvider">
                  保存模型
                </el-button>
              </div>
            </div>
          </div>

          <div class="ds-list-stack">
            <div v-for="p in providersList" :key="p.id" class="ds-skill-card">
              <div class="ds-skill-main">
                <div class="ds-skill-top">
                  <strong>{{ p.modelName }}</strong>
                  <span class="ds-skill-cmd">{{ p.modelCapability }}</span>
                  <span v-if="p.isDefault" class="ds-skill-src is-local">默认</span>
                  <span v-if="p.lastTestStatus === 'SUCCESS'" class="ds-skill-src is-local">已连通</span>
                  <span v-else-if="p.lastTestStatus === 'FAILED'" class="ds-skill-src is-err">连通异常</span>
                </div>
                <p class="ds-skill-desc">{{ p.name }} · {{ p.providerType }} · {{ p.apiKeyMasked || '本地免密' }}</p>
              </div>
              <div class="ds-mcp-ops">
                <button type="button" class="ds-mcp-op-btn" :disabled="testingProviderId === p.id" title="测试连通" @click="handleTestProvider(p)">
                  <Zap :size="12" />
                </button>
                <button v-if="p.editable && !p.isDefault" type="button" class="ds-mcp-op-btn" title="设为默认" @click="handleSetDefaultProvider(p)">
                  <Star :size="12" />
                </button>
                <el-switch v-if="p.editable" :model-value="p.enabled" size="small" @change="handleToggleProviderEnabled(p)" />
                <button v-if="p.editable" type="button" class="ds-mcp-op-btn is-del" title="删除" @click="handleDeleteProvider(p)">
                  <Trash2 :size="12" />
                </button>
              </div>
            </div>
          </div>
        </template>

        <!-- Tab 4: 多主题预设 -->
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
          <p class="ds-desc">全站工作台、知识库、工作成果中心与学习空间均统一响应所选主题配色。</p>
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
              <Check v-if="themeStore.effectivePreset === item.id" :size="15" class="ds-check-ico" />
            </button>
          </div>
        </template>

        <!-- Tab 5: 全局快捷键 -->
        <template v-else-if="activeTab === 'shortcuts'">
          <h4 class="ds-heading">全局快捷键与截屏捕获</h4>
          <p class="ds-desc">随时随地跨应用唤起悬浮伴学条或框选公式/代码报错向知识库提问。</p>
          <div class="ds-field">
            <label>唤起悬浮伴学条（Spotlight）</label>
            <input v-model="spotlightShortcut" type="text" />
          </div>
          <div class="ds-field">
            <label>跨应用区域截屏问 AI</label>
            <input v-model="captureShortcut" type="text" />
          </div>
          <div class="ds-inline-actions">
            <el-button type="primary" size="small" :loading="saving" @click="saveConnectionAndShortcuts">
              保存快捷键
            </el-button>
            <span class="ds-version-note">按 Ctrl+K 可随时打开全能命令面板，Esc 秒收起悬浮窗</span>
          </div>
        </template>

        <!-- Tab 6: SKILL.md 技能适配器管理 -->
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
            兼容标准 <code>SKILL.md</code>（YAML Frontmatter + 指令正文 + 工具白名单）。启用后在输入框输入 <code>/</code> 即可调用。
            <span v-if="desktopEnv">本地目录：<code>{{ skillsDirPath }}</code></span>
          </p>

          <div class="ds-list-stack">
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
                  <span v-for="tool in sk.allowedTools.slice(0, 4)" :key="tool" class="ds-tool-pill">{{ tool }}</span>
                  <span v-if="sk.allowedTools.length > 4" class="ds-tool-pill">+{{ sk.allowedTools.length - 4 }}</span>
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

        <!-- Tab 7: Electron 标准 MCP Host 管理 -->
        <template v-else-if="activeTab === 'mcp'">
          <div class="ds-head-row">
            <h4 class="ds-heading">标准 MCP 工具扩展（Stdio Host）</h4>
            <div v-if="desktopEnv" class="ds-skill-actions">
              <el-button size="small" :loading="mcpBusyId === '__builtin__'" @click="handleAddBuiltinStudyMcp">
                <Sparkles :size="12" style="margin-right: 4px" /> 一键启用内置课件 MCP
              </el-button>
              <el-button size="small" type="primary" plain @click="showAddMcpForm = !showAddMcpForm">
                <Plus :size="12" style="margin-right: 3px" /> 添加自定义
              </el-button>
            </div>
          </div>
          <p v-if="!desktopEnv" class="ds-desc">标准本地 stdio MCP Host 与目录白名单沙箱仅在 Electron 桌面端可用。</p>
          <template v-else>
            <div class="ds-mcp-box">
              <div class="ds-mcp-box-head">
                <span class="ds-mcp-box-title"><ShieldCheck :size="13" /><span>本地目录白名单沙箱</span></span>
                <button type="button" class="ds-mini-link" @click="handlePickMcpDir">+ 授权目录</button>
              </div>
              <div v-if="mcpState.allowedDirs.length === 0" class="ds-mcp-empty-inline">
                暂未授权目录；涉及本地路径的 MCP 工具调用将被沙箱自动拦截。
              </div>
              <div v-else class="ds-dir-list">
                <div v-for="dir in mcpState.allowedDirs" :key="dir" class="ds-dir-row">
                  <code class="ds-dir-path" :title="dir">{{ dir }}</code>
                  <button type="button" class="ds-dir-del" title="移除授权" @click="handleRemoveMcpDir(dir)"><Trash2 :size="12" /></button>
                </div>
              </div>
            </div>

            <div v-if="showAddMcpForm" class="ds-mcp-form">
              <div class="ds-field">
                <label>服务名称</label>
                <input v-model="mcpForm.name" type="text" placeholder="例如：本地文件系统 / Git / SQLite" />
              </div>
              <div class="ds-mcp-form-grid">
                <div class="ds-field">
                  <label>启动命令</label>
                  <input v-model="mcpForm.command" type="text" placeholder="npx / uvx / node" />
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
                  <el-button size="small" type="primary" :loading="mcpBusyId === '__save__'" @click="handleSaveCustomMcp">保存并连接</el-button>
                </div>
              </div>
            </div>

            <div class="ds-list-stack">
              <div v-if="mcpState.servers.length === 0" class="ds-mcp-placeholder">
                <Plug :size="18" style="color: var(--color-primary)" />
                <div>
                  <strong>尚未接入本地 MCP Server</strong>
                  <small>点击右上角「一键启用内置课件 MCP」即可零配置体验官方 JSON-RPC Stdio 工具发现与白名单检索。</small>
                </div>
              </div>
              <div v-for="srv in mcpState.servers" :key="srv.config.id" class="ds-skill-card">
                <div class="ds-skill-main">
                  <div class="ds-skill-top">
                    <span class="ds-mcp-dot" :class="`is-${srv.status}`" />
                    <strong>{{ srv.config.name }}</strong>
                    <span class="ds-skill-src" :class="{ 'is-local': srv.status === 'connected' }">
                      {{ srv.status === 'connected' ? `已连接 · ${srv.toolCount} 工具` : srv.status === 'error' ? '连接失败' : '未连接' }}
                    </span>
                  </div>
                  <p class="ds-skill-desc"><code>{{ srv.config.command }} {{ (srv.config.args || []).join(' ') }}</code></p>
                  <p v-if="srv.lastError" class="ds-mcp-err">{{ srv.lastError }}</p>
                  <div v-if="srv.tools.length > 0" class="ds-skill-tools">
                    <span v-for="t in srv.tools" :key="t.qualifiedName" class="ds-tool-pill" :title="t.description">
                      {{ t.rawName }} · {{ t.requiresApproval ? '需审批' : '只读' }}
                    </span>
                  </div>
                </div>
                <div class="ds-mcp-ops">
                  <button type="button" class="ds-mcp-op-btn" :disabled="mcpBusyId === srv.config.id" @click="handleToggleMcpConnection(srv.config.id, srv.status === 'connected')">
                    <Square v-if="srv.status === 'connected'" :size="12" /><Play v-else :size="12" />
                  </button>
                  <button type="button" class="ds-mcp-op-btn is-del" :disabled="mcpBusyId === srv.config.id" @click="handleDeleteMcp(srv.config.id)">
                    <Trash2 :size="12" />
                  </button>
                </div>
              </div>
            </div>
          </template>
        </template>

        <!-- Tab 8: 本地课程目录自动同步 -->
        <template v-else-if="activeTab === 'sync'">
          <div class="ds-head-row">
            <h4 class="ds-heading">本地课程目录自动同步</h4>
            <span v-if="desktopEnv" class="ds-skill-src" :class="{ 'is-local': watchState.hasAuthToken }">
              {{ watchState.hasAuthToken ? '同步凭证就绪' : '待登录后同步' }}
            </span>
          </div>
          <p class="ds-desc">
            基于 <code>chokidar</code> 监听本机课程文件夹，新增或修改文档自动计算 SHA-256 指纹去重并增量上传至目标知识库，同时弹出系统托盘通知。
          </p>
          <p v-if="!desktopEnv" class="ds-desc">本机文件系统目录监听仅在 Electron 桌面客户端下可用。</p>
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
                  <el-button size="small" @click="handlePickWatchDir"><FolderOpen :size="12" style="margin-right: 4px" /> 选择目录</el-button>
                </div>
              </div>
              <div class="ds-mcp-form-foot">
                <span class="ds-version-note">内容相同文件自动按 SHA-256 跳过</span>
                <el-button size="small" type="primary" :loading="watchBusyId === '__add__'" :disabled="!selectedWatchKbId || !pickedWatchDir" @click="handleAddFolderWatch">
                  <Plus :size="12" style="margin-right: 3px" /> 绑定并开启监听
                </el-button>
              </div>
            </div>

            <div class="ds-list-stack">
              <div v-if="watchState.bindings.length === 0" class="ds-mcp-placeholder">
                <FolderSync :size="18" style="color: var(--color-primary)" />
                <div>
                  <strong>尚未绑定自动同步目录</strong>
                  <small>绑定本机课件文件夹后，放入新 PDF/PPT 即可自动增量同步并解析索引。</small>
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
                  <el-switch :model-value="item.binding.enabled" size="small" @change="(v: string | number | boolean) => handleToggleFolderWatch(item.binding.id, Boolean(v))" />
                  <button type="button" class="ds-mcp-op-btn" :disabled="watchBusyId === item.binding.id" title="立即扫描同步" @click="handleSyncFolderNow(item.binding.id)"><RefreshCw :size="12" /></button>
                  <button type="button" class="ds-mcp-op-btn is-del" title="移除绑定" @click="handleRemoveFolderWatch(item.binding.id)"><Trash2 :size="12" /></button>
                </div>
              </div>
            </div>

            <div v-if="watchState.recentLogs.length > 0" class="ds-mcp-box">
              <div class="ds-mcp-box-head"><span class="ds-mcp-box-title">最近同步流水</span></div>
              <div class="ds-dir-list">
                <div v-for="lg in watchState.recentLogs.slice(0, 5)" :key="lg.id" class="ds-dir-row">
                  <span class="ds-dir-path"><strong>{{ lg.filename }}</strong> · {{ lg.message }}</span>
                  <code style="font-size: 10.5px; color: var(--color-text-muted)">{{ lg.sha256Short }}</code>
                </div>
              </div>
            </div>
          </template>
        </template>

        <!-- Tab 9: 「关于软件与 GitHub 自动检查更新」 -->
        <template v-else>
          <div class="ds-about-hero">
            <SmlosLogo :size="52" variant="badge" />
            <div class="ds-about-info">
              <div class="ds-account-name-row">
                <h3>SMLOS 智学助手</h3>
                <span class="ds-skill-cmd">v{{ meta?.appVersion || '3.0.0' }}</span>
              </div>
              <p>端云协同桌面 AI Agent 学习与知识操作系统</p>
              <small v-if="meta">Electron {{ meta.electronVersion }} · {{ meta.platform }} · Prism S-Folio</small>
            </div>
          </div>

          <!-- GitHub Release 更新检测与直下区 -->
          <div class="ds-card-section">
            <div class="ds-head-row">
              <h5 class="ds-sub-heading">软件版本更新（GitHub Release）</h5>
              <div class="ds-skill-actions">
                <el-button size="small" plain @click="handleOpenExternal('https://github.com/St-LuoSong/SMLOS/releases')">
                  <ExternalLink :size="12" style="margin-right: 4px" /> GitHub Releases
                </el-button>
                <el-button size="small" type="primary" :loading="checkingUpdate" @click="handleCheckGithubUpdate">
                  <RefreshCw :size="12" style="margin-right: 4px" /> 检查更新
                </el-button>
              </div>
            </div>

            <div v-if="updateInfo" class="ds-update-result">
              <div class="ds-update-status-row">
                <span class="ds-skill-src" :class="updateInfo.hasUpdate ? 'is-local' : ''">
                  {{ updateInfo.hasUpdate ? `发现新版 v${updateInfo.latestVersion}` : `当前已是最新 v${updateInfo.currentVersion}` }}
                </span>
                <small v-if="updateInfo.publishedAt">{{ updateInfo.publishedAt.slice(0, 10) }}</small>
              </div>
              <p v-if="updateInfo.releaseNotes" class="ds-update-notes">{{ updateInfo.releaseNotes }}</p>
              <p v-if="updateInfo.error" class="ds-mcp-err">{{ updateInfo.error }}</p>

              <div v-if="updateInfo.hasUpdate" class="ds-inline-actions">
                <el-button
                  v-if="updateInfo.downloadUrl"
                  size="small"
                  type="primary"
                  :loading="downloadState?.status === 'downloading'"
                  @click="handleDownloadUpdate"
                >
                  <Download :size="12" style="margin-right: 4px" />
                  立即下载 {{ updateInfo.assetName || '新版便携包' }}
                </el-button>
                <el-button size="small" plain @click="handleOpenExternal(updateInfo.htmlUrl)">
                  前往 GitHub 查看
                </el-button>
              </div>

              <div v-if="downloadState" class="ds-download-box">
                <el-progress
                  :percentage="downloadState.percent"
                  :status="downloadState.status === 'done' ? 'success' : downloadState.status === 'error' ? 'exception' : undefined"
                />
                <div class="ds-download-foot">
                  <small v-if="downloadState.status === 'downloading'">
                    正在下载 {{ formatBytes(downloadState.receivedBytes) }} / {{ formatBytes(downloadState.totalBytes) }}
                  </small>
                  <small v-else-if="downloadState.status === 'done'">
                    已保存至：{{ downloadState.savedPath }}
                  </small>
                  <small v-else class="ds-mcp-err">{{ downloadState.error }}</small>

                  <div v-if="downloadState.status === 'done'" class="ds-skill-actions">
                    <el-button size="small" plain @click="handleOpenDownloaded(false)">打开目录</el-button>
                    <el-button size="small" type="primary" @click="handleOpenDownloaded(true)">启动新版本</el-button>
                  </div>
                </div>
              </div>
            </div>
            <p v-else class="ds-mcp-empty-inline">
              点击「检查更新」自动拉取 GitHub 仓库 <code>St-LuoSong/SMLOS</code> 的最新 Release 与更新日志。
            </p>
          </div>

          <div class="ds-card-section">
            <h5 class="ds-sub-heading">近期版本更新记录</h5>
            <div class="ds-changelog-list">
              <div v-for="item in RELEASE_HIGHLIGHTS" :key="item.version" class="ds-changelog-row">
                <div class="ds-changelog-head">
                  <strong>{{ item.version }}</strong>
                  <small>{{ item.date }}</small>
                </div>
                <p>{{ item.notes }}</p>
              </div>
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
  grid-template-columns: 186px minmax(0, 1fr);
  gap: 20px;
  height: 520px;
  overflow: hidden;
}

.ds-nav {
  display: flex;
  flex-direction: column;
  gap: 3px;
  border-right: 1px solid var(--color-border);
  padding-right: 12px;
  overflow-y: auto;
}

.ds-nav-group-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--color-text-muted);
  padding: 10px 10px 4px;
}

.ds-nav-group-label:first-child {
  padding-top: 2px;
}

.ds-nav-item {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 36px;
  padding: 0 11px;
  border: none;
  border-radius: 10px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  text-align: left;
  white-space: nowrap;
  flex-shrink: 0;
  transition: background-color 0.14s ease, color 0.14s ease;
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
  height: 100%;
  overflow-y: auto;
  padding-right: 6px;
}

.ds-head-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.ds-heading {
  margin: 0;
  font-size: 15.5px;
  font-weight: 600;
  color: var(--color-text);
}

.ds-sub-heading {
  margin: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.ds-desc {
  margin: 0;
  font-size: 12.5px;
  color: var(--color-text-secondary);
  line-height: 1.55;
}

.ds-divider {
  height: 1px;
  background: var(--color-border);
  margin: 4px 0;
}

.ds-radio-cards {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ds-radio-card {
  display: flex;
  align-items: center;
  gap: 11px;
  width: 100%;
  padding: 11px 13px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text);
  cursor: pointer;
  text-align: left;
  transition: border-color 0.14s ease, background-color 0.14s ease;
}

.ds-radio-card > div {
  flex: 1;
  min-width: 0;
}

.ds-radio-card strong {
  display: block;
  font-size: 13px;
}

.ds-radio-card small {
  display: block;
  font-size: 11.5px;
  color: var(--color-text-secondary);
  margin-top: 2px;
}

.ds-radio-card.is-active {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
}

.ds-check-ico {
  color: var(--color-primary);
  flex-shrink: 0;
}

.ds-setting-rows {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ds-setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 13px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.ds-setting-row strong {
  display: block;
  font-size: 13px;
  color: var(--color-text);
}

.ds-setting-row small {
  display: block;
  font-size: 11.5px;
  color: var(--color-text-secondary);
  margin-top: 2px;
}

.ds-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.ds-field label {
  font-size: 12px;
  font-weight: 500;
  color: var(--color-text-secondary);
}

.ds-field input,
.ds-native-select {
  height: 34px;
  padding: 0 11px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 13px;
  outline: none;
}

.ds-field input:focus,
.ds-native-select:focus {
  border-color: var(--color-primary);
}

.ds-two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.ds-three-col {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.ds-inline-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.ds-version-note {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.ds-account-hero,
.ds-about-hero {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.ds-account-avatar {
  width: 44px;
  height: 44px;
  border-radius: 13px;
  background: var(--color-primary);
  color: #ffffff;
  font-size: 18px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.ds-account-meta,
.ds-about-info {
  flex: 1;
  min-width: 0;
}

.ds-account-name-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ds-account-name-row strong,
.ds-about-info h3 {
  margin: 0;
  font-size: 16px;
  color: var(--color-text);
}

.ds-account-meta small,
.ds-about-info small {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.ds-about-info p {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.ds-card-section {
  padding: 13px 15px;
  border-radius: 13px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.ds-theme-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.ds-theme-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 12px;
  border-radius: 12px;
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
  width: 30px;
  height: 30px;
  border-radius: 9px;
  border: 2px solid transparent;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.ds-swatch-dot {
  width: 11px;
  height: 11px;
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
  display: block;
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.ds-skill-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.ds-list-stack {
  display: flex;
  flex-direction: column;
  gap: 8px;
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

.ds-skill-src.is-err {
  color: var(--color-danger);
  border-color: color-mix(in srgb, var(--color-danger) 35%, var(--color-border));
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
  padding: 10px 12px;
  border-radius: 11px;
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
  margin: 0;
  font-size: 12px;
  color: var(--color-text-muted);
}

.ds-dir-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.ds-dir-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 5px 9px;
  border-radius: 8px;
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
  padding: 11px 13px;
  border-radius: 12px;
  border: 1px solid color-mix(in srgb, var(--color-primary) 35%, var(--color-border));
  background: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  gap: 9px;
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

.ds-mcp-placeholder {
  display: flex;
  align-items: flex-start;
  gap: 11px;
  padding: 13px;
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
  margin-top: 3px;
  font-size: 12px;
  color: var(--color-text-secondary);
  line-height: 1.5;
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

.ds-update-result {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ds-update-status-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.ds-update-notes {
  margin: 0;
  font-size: 12px;
  color: var(--color-text-secondary);
  white-space: pre-wrap;
  line-height: 1.55;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
}

.ds-download-box {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ds-download-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.ds-changelog-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ds-changelog-row {
  padding: 9px 11px;
  border-radius: 9px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
}

.ds-changelog-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 3px;
}

.ds-changelog-head strong {
  font-size: 12.5px;
  color: var(--color-primary);
}

.ds-changelog-head small {
  font-size: 11px;
  color: var(--color-text-muted);
}

.ds-changelog-row p {
  margin: 0;
  font-size: 12px;
  color: var(--color-text-secondary);
  line-height: 1.5;
}
</style>

<style>
/* 固定系统设置弹窗大圆角与统一外观（append-to-body 需要全局选择器命中） */
.el-dialog.smlos-desktop-settings-dialog {
  border-radius: 20px !important;
  overflow: hidden;
  border: 1px solid var(--color-border);
  background: var(--color-surface) !important;
  box-shadow: 0 24px 60px rgba(15, 23, 42, 0.22) !important;
}

.el-dialog.smlos-desktop-settings-dialog .el-dialog__header {
  padding: 16px 22px 12px !important;
  margin-right: 0 !important;
  border-bottom: 1px solid var(--color-border);
}

.el-dialog.smlos-desktop-settings-dialog .el-dialog__body {
  padding: 16px 20px 18px !important;
}
</style>
