/**
 * SMLOS Electron 桌面端安全 Preload Bridge 类型与运行时适配工具（TASK-031 / ADR-023）。
 * Web 浏览器环境下安全降级为无桌面宿主态，零副作用。
 */

export interface DesktopServerConfig {
  serverBaseUrl: string
  preset: 'cloud' | 'local' | 'custom'
  spotlightShortcut: string
  captureShortcut: string
  autoLaunch?: boolean
}

export interface PreviewCacheStats {
  fileCount: number
  totalBytes: number
  cacheDir: string
}

export interface UpdateCheckResult {
  currentVersion: string
  latestVersion: string
  hasUpdate: boolean
  releaseName: string
  releaseNotes: string
  publishedAt: string | null
  htmlUrl: string
  downloadUrl: string | null
  assetName: string | null
  assetSizeBytes: number
  source: 'release' | 'tag' | 'fallback'
  error?: string
}

export interface UpdateDownloadProgress {
  status: 'downloading' | 'done' | 'error'
  receivedBytes: number
  totalBytes: number
  percent: number
  savedPath?: string
  error?: string
}

export interface DesktopMetaInfo {
  platform: string
  appVersion: string
  electronVersion: string
  isDev: boolean
  serverConfig: DesktopServerConfig
}

export interface LocalSkillManifest {
  id: string
  name: string
  command: string
  description: string
  instructions: string
  allowedTools: string[]
  tags: string[]
  mode: 'agent' | 'rag'
  source: 'local'
  filePath: string
  enabled: boolean
}

export interface LocalSkillsSnapshot {
  skillsDir: string
  skills: LocalSkillManifest[]
  disabledSkillIds: string[]
}

export interface McpServerConfig {
  id: string
  name: string
  command: string
  args: string[]
  env?: Record<string, string>
  enabled: boolean
  autoConnect?: boolean
  requireApproval?: boolean
  builtinKind?: 'local-study'
}

export interface McpDiscoveredTool {
  qualifiedName: string
  rawName: string
  serverId: string
  serverName: string
  description: string
  parameters: Record<string, unknown>
  tier: 'TIER_CLIENT' | 'TIER2_WRITE'
  target: 'MCP'
  requiresApproval: boolean
}

export interface McpServerRuntimeInfo {
  config: McpServerConfig
  status: 'disconnected' | 'connecting' | 'connected' | 'error'
  lastError: string | null
  toolCount: number
  tools: McpDiscoveredTool[]
}

export interface McpHostStateSnapshot {
  servers: McpServerRuntimeInfo[]
  allowedDirs: string[]
  activeTools: McpDiscoveredTool[]
}

export interface McpToolExecutionResult {
  ok: boolean
  output?: unknown
  error?: string
  latencyMs: number
}

export interface FolderWatchBinding {
  id: string
  kbId: string
  kbName: string
  localDir: string
  enabled: boolean
  autoStage2: boolean
  createdAt: string
}

export interface FolderSyncLogEntry {
  id: string
  bindingId: string
  kbName: string
  filename: string
  sha256Short: string
  status: 'uploaded' | 'skipped_dup' | 'error' | 'waiting_auth'
  message: string
  timestamp: string
}

export interface FolderWatchRuntimeInfo {
  binding: FolderWatchBinding
  active: boolean
  syncedFileCount: number
  lastSyncAt: string | null
  lastError: string | null
}

export interface FolderWatchStateSnapshot {
  hasAuthToken: boolean
  bindings: FolderWatchRuntimeInfo[]
  recentLogs: FolderSyncLogEntry[]
}

export interface SmlosDesktopBridge {
  getMeta: () => Promise<DesktopMetaInfo>
  setServerConfig: (patch: Partial<DesktopServerConfig>) => Promise<DesktopServerConfig>
  windowControl: (action: 'minimize' | 'maximize' | 'close') => Promise<void>
  setWindowMode: (mode: 'auth' | 'workspace') => Promise<'auth' | 'workspace'>
  pingServer: (url?: string) => Promise<{ ok: boolean; latencyMs: number; message: string }>
  openSpotlight: () => Promise<void>
  hideSpotlight: () => Promise<void>
  resizeSpotlight: (height: number) => Promise<void>
  focusMainWindow: (routePath?: string) => Promise<void>
  startRegionCapture: () => Promise<{ dataUrl: string; width: number; height: number } | null>
  listLocalSkills: () => Promise<LocalSkillsSnapshot>
  reloadLocalSkills: () => Promise<LocalSkillsSnapshot>
  toggleLocalSkill: (skillId: string, enabled: boolean) => Promise<LocalSkillsSnapshot>
  openSkillsDir: () => Promise<string>
  createSampleSkill: () => Promise<LocalSkillsSnapshot>
  mcpGetState: () => Promise<McpHostStateSnapshot>
  mcpSaveServer: (
    input: Partial<McpServerConfig> & { name: string; command: string },
  ) => Promise<McpHostStateSnapshot>
  mcpDeleteServer: (serverId: string) => Promise<McpHostStateSnapshot>
  mcpAddBuiltinStudy: () => Promise<McpHostStateSnapshot>
  mcpConnect: (serverId: string) => Promise<McpHostStateSnapshot>
  mcpDisconnect: (serverId: string) => Promise<McpHostStateSnapshot>
  mcpPickDir: () => Promise<McpHostStateSnapshot>
  mcpRemoveDir: (dirPath: string) => Promise<McpHostStateSnapshot>
  mcpCallTool: (
    toolName: string,
    args?: Record<string, unknown>,
  ) => Promise<McpToolExecutionResult>
  syncAuthToken: (token: string | null) => Promise<boolean>
  watchGetState: () => Promise<FolderWatchStateSnapshot>
  watchPickDir: () => Promise<string | null>
  watchAddBinding: (input: {
    kbId: string
    kbName: string
    localDir: string
    autoStage2?: boolean
  }) => Promise<FolderWatchStateSnapshot>
  watchToggleBinding: (bindingId: string, enabled: boolean) => Promise<FolderWatchStateSnapshot>
  watchRemoveBinding: (bindingId: string) => Promise<FolderWatchStateSnapshot>
  watchSyncNow: (bindingId: string) => Promise<FolderWatchStateSnapshot>
  onFolderSyncEvent: (cb: (snap: FolderWatchStateSnapshot) => void) => () => void
  getCacheStats: () => Promise<PreviewCacheStats>
  clearPreviewCache: () => Promise<PreviewCacheStats>
  setAutoLaunch: (enabled: boolean) => Promise<boolean>
  checkUpdate: () => Promise<UpdateCheckResult>
  downloadUpdate: (downloadUrl: string, assetName?: string | null) => Promise<UpdateDownloadProgress>
  openDownloadedUpdate: (filePath: string, launchDirectly?: boolean) => Promise<boolean>
  openExternal: (url: string) => Promise<void>
  onUpdateProgress: (cb: (payload: UpdateDownloadProgress) => void) => () => void
  onCapturedImage: (cb: (payload: { dataUrl: string; width: number; height: number }) => void) => () => void
  onNavigateMain: (cb: (routePath: string) => void) => () => void
}

declare global {
  interface Window {
    smlosDesktop?: SmlosDesktopBridge
  }
}

const CUSTOM_API_BASE_KEY = 'smlos-custom-api-base'

export function isElectronDesktop(): boolean {
  return typeof window !== 'undefined' && Boolean(window.smlosDesktop)
}

export function getDesktopBridge(): SmlosDesktopBridge | null {
  return typeof window !== 'undefined' && window.smlosDesktop ? window.smlosDesktop : null
}

/**
 * 解析当前生效的 API 基址：
 * - 在 Electron 內置 loopback 代理模式下默认使用同源相对路径 ''（零 CORS / 零 SSE 缓冲）
 * - 允许开发者或独立调试模式通过 localStorage 或 VITE_API_BASE_URL 指定显式基址
 */
export function getApiBaseUrl(): string {
  if (typeof window !== 'undefined') {
    const override = localStorage.getItem(CUSTOM_API_BASE_KEY)?.trim()
    if (override) {
      return override.replace(/\/+$/, '')
    }
  }
  const envBase = (import.meta.env.VITE_API_BASE_URL || '').trim()
  return envBase.replace(/\/+$/, '')
}

export function setCustomApiBaseUrl(url: string | null): void {
  if (typeof window === 'undefined') return
  const clean = (url || '').trim().replace(/\/+$/, '')
  if (!clean) {
    localStorage.removeItem(CUSTOM_API_BASE_KEY)
  } else {
    localStorage.setItem(CUSTOM_API_BASE_KEY, clean)
  }
}
