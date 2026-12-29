/**
 * 本地课程目录监听与 SHA-256 去重增量同步引擎（TASK-035 / REQ-016 / ADR-023）。
 * - 基于 chokidar 监听用户绑定的本机课程目录（PDF / DOCX / PPTX / XLSX / MD / TXT / CSV）；
 * - 异步流式计算 SHA-256 哈希并持久化已同步指纹表，内容未变或重名/重拷贝零重复上传；
 * - 通过本地 127.0.0.1 零缓冲代理 + 内存态 JWT 鉴权增量直传目标知识库；
 * - 同步完成/异常发送系统托盘通知并向主窗口推送实时同步流水。
 */
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'
import chokidar, { type FSWatcher } from 'chokidar'
import { app, BrowserWindow, dialog, Notification } from 'electron'
import { loadDesktopConfig, saveDesktopConfig, type FolderWatchBinding } from './configStore'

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

const SUPPORTED_EXTS = new Set(['.pdf', '.docx', '.pptx', '.xlsx', '.md', '.txt', '.csv'])
const MAX_WATCH_FILE_BYTES = 80 * 1024 * 1024 // 80MB safety ceiling

const watchers = new Map<string, FSWatcher>()
const inFlightKeys = new Set<string>()
const lastSyncTimeMap = new Map<string, string>()
const lastErrorMap = new Map<string, string | null>()
const recentLogs: FolderSyncLogEntry[] = []

let runtimeAccessToken: string | null = null
let runtimeApiOrigin = ''
let onEventBroadcast: ((snap: FolderWatchStateSnapshot) => void) | null = null

interface SyncedHashStore {
  /** key = `${kbId}::${sha256}` -> { filename, syncedAt } */
  entries: Record<string, { filename: string; syncedAt: string }>
}

function getHashStorePath(): string {
  return path.join(app.getPath('userData'), 'smlos-folder-sync-hashes.json')
}

function loadHashStore(): SyncedHashStore {
  try {
    const file = getHashStorePath()
    if (!fs.existsSync(file)) return { entries: {} }
    const parsed = JSON.parse(fs.readFileSync(file, 'utf-8')) as Partial<SyncedHashStore>
    return { entries: parsed.entries && typeof parsed.entries === 'object' ? parsed.entries : {} }
  } catch {
    return { entries: {} }
  }
}

function saveHashStore(store: SyncedHashStore): void {
  try {
    const file = getHashStorePath()
    fs.mkdirSync(path.dirname(file), { recursive: true })
    fs.writeFileSync(file, JSON.stringify(store, null, 2), 'utf-8')
  } catch {
    // ignore disk errors
  }
}

function pushLog(entry: Omit<FolderSyncLogEntry, 'id' | 'timestamp'>): void {
  recentLogs.unshift({
    ...entry,
    id: `flog-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    timestamp: new Date().toISOString(),
  })
  if (recentLogs.length > 30) {
    recentLogs.length = 30
  }
  onEventBroadcast?.(getFolderWatchStateSnapshot())
}

function notifyDesktop(title: string, body: string): void {
  try {
    if (Notification.isSupported()) {
      new Notification({ title, body }).show()
    }
  } catch {
    // ignore notification errors on headless envs
  }
}

export function initFolderWatcherRuntime(
  apiOrigin: string,
  broadcaster?: (snap: FolderWatchStateSnapshot) => void,
): void {
  runtimeApiOrigin = apiOrigin.replace(/\/+$/, '')
  onEventBroadcast = broadcaster ?? null
}

export function setFolderWatcherAuthToken(token: string | null): void {
  const clean = (token || '').trim()
  runtimeAccessToken = clean || null
}

function isSupportedCourseFile(filePath: string): boolean {
  const base = path.basename(filePath)
  if (!base || base.startsWith('.') || base.startsWith('~$') || base.endsWith('.tmp') || base.endsWith('.crdownload') || base.endsWith('.part')) {
    return false
  }
  const ext = path.extname(base).toLowerCase()
  return SUPPORTED_EXTS.has(ext)
}

export function computeFileSha256(filePath: string): Promise<string> {
  return new Promise((resolve, reject) => {
    const hash = crypto.createHash('sha256')
    const stream = fs.createReadStream(filePath)
    stream.on('data', (chunk) => hash.update(chunk))
    stream.on('error', reject)
    stream.on('end', () => resolve(hash.digest('hex')))
  })
}

async function processDetectedFile(binding: FolderWatchBinding, filePath: string): Promise<void> {
  if (!isSupportedCourseFile(filePath)) return
  const filename = path.basename(filePath)

  let st: fs.Stats
  try {
    st = fs.statSync(filePath)
    if (!st.isFile() || st.size === 0) return
    if (st.size > MAX_WATCH_FILE_BYTES) {
      pushLog({
        bindingId: binding.id,
        kbName: binding.kbName,
        filename,
        sha256Short: '-',
        status: 'error',
        message: '文件超过 80MB 自动同步上限，请手动前往知识库上传',
      })
      return
    }
  } catch {
    return
  }

  let sha256: string
  try {
    sha256 = await computeFileSha256(filePath)
  } catch {
    return
  }
  const shaShort = sha256.slice(0, 10)
  const dedupKey = `${binding.kbId}::${sha256}`

  const store = loadHashStore()
  if (store.entries[dedupKey]) {
    return // SHA-256 命中已同步指纹，静默去重跳过
  }

  if (inFlightKeys.has(dedupKey)) return

  if (!runtimeAccessToken) {
    pushLog({
      bindingId: binding.id,
      kbName: binding.kbName,
      filename,
      sha256Short: shaShort,
      status: 'waiting_auth',
      message: '请先在桌面端登录账号后再自动同步',
    })
    return
  }

  if (!runtimeApiOrigin) {
    return
  }

  inFlightKeys.add(dedupKey)
  try {
    const buffer = fs.readFileSync(filePath)
    const formData = new FormData()
    formData.append('files', new Blob([buffer]), filename)
    formData.append('autoStage2', String(binding.autoStage2 !== false))

    const url = `${runtimeApiOrigin}/api/v1/knowledge-bases/${encodeURIComponent(binding.kbId)}/files`
    const resp = await fetch(url, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${runtimeAccessToken}`,
      },
      body: formData,
    })

    if (!resp.ok) {
      const errText = (await resp.text()).slice(0, 180)
      lastErrorMap.set(binding.id, `HTTP ${resp.status}: ${errText || '上传失败'}`)
      pushLog({
        bindingId: binding.id,
        kbName: binding.kbName,
        filename,
        sha256Short: shaShort,
        status: 'error',
        message: resp.status === 401 ? '登录凭证已过期，请刷新桌面端会话' : `上传失败 (HTTP ${resp.status})`,
      })
      return
    }

    let dupCount = 0
    try {
      const json = (await resp.json()) as { data?: { duplicateCount?: number; duplicatedCount?: number } }
      dupCount = Number(json?.data?.duplicateCount ?? json?.data?.duplicatedCount ?? 0)
    } catch {
      // ignore parse errors
    }

    const syncedAt = new Date().toISOString()
    const freshStore = loadHashStore()
    freshStore.entries[dedupKey] = { filename, syncedAt }
    saveHashStore(freshStore)
    lastSyncTimeMap.set(binding.id, syncedAt)
    lastErrorMap.set(binding.id, null)

    if (dupCount > 0) {
      pushLog({
        bindingId: binding.id,
        kbName: binding.kbName,
        filename,
        sha256Short: shaShort,
        status: 'skipped_dup',
        message: '云端已存在同指纹原件，已自动去重跳过',
      })
    } else {
      pushLog({
        bindingId: binding.id,
        kbName: binding.kbName,
        filename,
        sha256Short: shaShort,
        status: 'uploaded',
        message: `已增量同步至《${binding.kbName}》并触发解析索引`,
      })
      notifyDesktop('SMLOS 课程目录同步完成', `「${filename}」已自动同步至《${binding.kbName}》`)
    }
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err)
    lastErrorMap.set(binding.id, msg)
    pushLog({
      bindingId: binding.id,
      kbName: binding.kbName,
      filename,
      sha256Short: shaShort,
      status: 'error',
      message: `同步异常：${msg}`,
    })
  } finally {
    inFlightKeys.delete(dedupKey)
  }
}

export async function stopWatcher(bindingId: string): Promise<void> {
  const existing = watchers.get(bindingId)
  watchers.delete(bindingId)
  if (existing) {
    try {
      await existing.close()
    } catch {
      // ignore close errors
    }
  }
}

export async function startWatcherForBinding(binding: FolderWatchBinding): Promise<void> {
  await stopWatcher(binding.id)
  if (!binding.enabled) return
  if (!binding.localDir || !fs.existsSync(binding.localDir)) {
    lastErrorMap.set(binding.id, '监听目录不存在或已被移动')
    return
  }

  const watcher = chokidar.watch(binding.localDir, {
    ignored: /(^|[\\/])\..|node_modules|~\$/,
    persistent: true,
    ignoreInitial: true,
    depth: 3,
    awaitWriteFinish: {
      stabilityThreshold: 1200,
      pollInterval: 200,
    },
  })

  watcher.on('add', (filePath) => {
    void processDetectedFile(binding, filePath)
  })
  watcher.on('change', (filePath) => {
    void processDetectedFile(binding, filePath)
  })
  watcher.on('error', (err) => {
    lastErrorMap.set(binding.id, err instanceof Error ? err.message : String(err))
  })

  watchers.set(binding.id, watcher)
  lastErrorMap.set(binding.id, null)
}

export function getFolderWatchStateSnapshot(): FolderWatchStateSnapshot {
  const cfg = loadDesktopConfig()
  const list = cfg.folderWatches ?? []
  const hashStore = loadHashStore()
  const hashKeys = Object.keys(hashStore.entries)

  const bindings: FolderWatchRuntimeInfo[] = list.map((b) => {
    const prefix = `${b.kbId}::`
    const count = hashKeys.filter((k) => k.startsWith(prefix)).length
    return {
      binding: b,
      active: watchers.has(b.id),
      syncedFileCount: count,
      lastSyncAt: lastSyncTimeMap.get(b.id) ?? null,
      lastError: lastErrorMap.get(b.id) ?? null,
    }
  })

  return {
    hasAuthToken: Boolean(runtimeAccessToken),
    bindings,
    recentLogs: [...recentLogs],
  }
}

export async function pickLocalFolderPath(): Promise<string | null> {
  const res = await dialog.showOpenDialog({
    title: '选择要自动监听同步的本地课程文件夹',
    properties: ['openDirectory'],
  })
  if (res.canceled || res.filePaths.length === 0) return null
  return path.resolve(res.filePaths[0]!)
}

export async function addFolderWatchBinding(input: {
  kbId: string
  kbName: string
  localDir: string
  autoStage2?: boolean
}): Promise<FolderWatchStateSnapshot> {
  const cfg = loadDesktopConfig()
  const list = [...(cfg.folderWatches ?? [])]
  const resolvedDir = path.resolve(input.localDir)
  const existing = list.find(
    (b) => b.kbId === input.kbId && path.resolve(b.localDir).toLowerCase() === resolvedDir.toLowerCase(),
  )
  const binding: FolderWatchBinding = existing
    ? {
        ...existing,
        kbName: input.kbName,
        enabled: true,
        autoStage2: input.autoStage2 !== false,
      }
    : {
        id: `watch_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 5)}`,
        kbId: input.kbId,
        kbName: input.kbName,
        localDir: resolvedDir,
        enabled: true,
        autoStage2: input.autoStage2 !== false,
        createdAt: new Date().toISOString(),
      }
  if (!existing) list.push(binding)
  saveDesktopConfig({ folderWatches: list })
  await startWatcherForBinding(binding)
  return getFolderWatchStateSnapshot()
}

export async function toggleFolderWatchBinding(
  bindingId: string,
  enabled: boolean,
): Promise<FolderWatchStateSnapshot> {
  const cfg = loadDesktopConfig()
  const list = (cfg.folderWatches ?? []).map((b) =>
    b.id === bindingId ? { ...b, enabled } : b,
  )
  saveDesktopConfig({ folderWatches: list })
  const target = list.find((b) => b.id === bindingId)
  if (target) {
    if (enabled) await startWatcherForBinding(target)
    else await stopWatcher(bindingId)
  }
  return getFolderWatchStateSnapshot()
}

export async function removeFolderWatchBinding(bindingId: string): Promise<FolderWatchStateSnapshot> {
  await stopWatcher(bindingId)
  const cfg = loadDesktopConfig()
  const next = (cfg.folderWatches ?? []).filter((b) => b.id !== bindingId)
  saveDesktopConfig({ folderWatches: next })
  return getFolderWatchStateSnapshot()
}

function walkSupportedFiles(dir: string, depth: number, out: string[]): void {
  if (depth < 0 || !fs.existsSync(dir)) return
  let entries: fs.Dirent[]
  try {
    entries = fs.readdirSync(dir, { withFileTypes: true })
  } catch {
    return
  }
  for (const ent of entries) {
    if (ent.name.startsWith('.') || ent.name === 'node_modules') continue
    const full = path.join(dir, ent.name)
    if (ent.isDirectory()) {
      walkSupportedFiles(full, depth - 1, out)
    } else if (ent.isFile() && isSupportedCourseFile(full)) {
      out.push(full)
    }
  }
}

export async function syncFolderWatchNow(bindingId: string): Promise<FolderWatchStateSnapshot> {
  const cfg = loadDesktopConfig()
  const target = (cfg.folderWatches ?? []).find((b) => b.id === bindingId)
  if (!target) return getFolderWatchStateSnapshot()
  const files: string[] = []
  walkSupportedFiles(target.localDir, 3, files)
  for (const f of files.slice(0, 40)) {
    await processDetectedFile(target, f)
  }
  return getFolderWatchStateSnapshot()
}

export async function startAllEnabledFolderWatchers(): Promise<void> {
  const cfg = loadDesktopConfig()
  const list = (cfg.folderWatches ?? []).filter((b) => b.enabled)
  await Promise.allSettled(list.map((b) => startWatcherForBinding(b)))
}

export async function shutdownAllFolderWatchers(): Promise<void> {
  const ids = Array.from(watchers.keys())
  await Promise.allSettled(ids.map((id) => stopWatcher(id)))
}

export function broadcastFolderSyncSnapshot(win: BrowserWindow | null, snap: FolderWatchStateSnapshot): void {
  if (win && !win.isDestroyed()) {
    win.webContents.send('smlos:folder-sync-event', snap)
  }
}
