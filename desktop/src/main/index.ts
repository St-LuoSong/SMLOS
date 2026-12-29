import fs from 'node:fs'
import http from 'node:http'
import https from 'node:https'
import path from 'node:path'
import { URL } from 'node:url'
import { app, BrowserWindow, globalShortcut, ipcMain, Menu, nativeImage, screen, shell, Tray } from 'electron'
import { loadDesktopConfig, normalizeServerUrl, saveDesktopConfig, type DesktopServerConfig, type McpServerConfig } from './configStore'
import { registerCaptureIpc, startInteractiveRegionCapture } from './capture'
import {
  addFolderWatchBinding,
  broadcastFolderSyncSnapshot,
  getFolderWatchStateSnapshot,
  initFolderWatcherRuntime,
  pickLocalFolderPath,
  removeFolderWatchBinding,
  setFolderWatcherAuthToken,
  shutdownAllFolderWatchers,
  startAllEnabledFolderWatchers,
  syncFolderWatchNow,
  toggleFolderWatchBinding,
} from './folderWatcher'
import { clearPreviewCache, getPreviewCacheStats, startLocalProxyServer, type LocalProxyHandle } from './localProxy'
import {
  checkGithubUpdate,
  downloadGithubUpdate,
  openDownloadedUpdate,
} from './updater'
import {
  addAndConnectBuiltinStudyServer,
  autoConnectEnabledMcpServers,
  callMcpTool,
  connectMcpServer,
  deleteMcpServerConfig,
  disconnectMcpServer,
  getMcpStateSnapshot,
  pickAllowedDirectory,
  removeAllowedDirectory,
  saveMcpServerConfig,
  shutdownAllMcpServers,
} from './mcpHost'
import {
  createSampleSkill,
  listLocalSkillsSnapshot,
  openSkillsDirectory,
  toggleSkillEnabled,
} from './skillLoader'
import {
  destroySpotlightWindow,
  hideSpotlightWindow,
  initSpotlightOrigin,
  resizeSpotlightWindow,
  showSpotlightWindow,
  toggleSpotlightWindow,
} from './spotlight'

let mainWindow: BrowserWindow | null = null
let tray: Tray | null = null
let proxyHandle: LocalProxyHandle | null = null
let isQuitting = false
let currentWindowMode: 'auth' | 'workspace' = 'auth'

const singleInstanceLock = app.requestSingleInstanceLock()
if (!singleInstanceLock) {
  app.quit()
}

function resolveFrontendDistDir(): string {
  if (app.isPackaged) {
    return path.join(process.resourcesPath, 'frontend-dist')
  }
  return path.resolve(__dirname, '../../../frontend/dist')
}

function resolveAppIcon(): Electron.NativeImage | undefined {
  const candidates = app.isPackaged
    ? [
        path.join(process.resourcesPath, 'resources', 'icon.png'),
        path.join(process.resourcesPath, 'icon.png'),
      ]
    : [path.resolve(__dirname, '../../resources/icon.png')]
  for (const p of candidates) {
    if (fs.existsSync(p)) {
      return nativeImage.createFromPath(p)
    }
  }
  return undefined
}

function resolveTrayIcon(): Electron.NativeImage {
  const candidates = app.isPackaged
    ? [
        path.join(process.resourcesPath, 'resources', 'icon.png'),
        path.join(process.resourcesPath, 'icon.png'),
      ]
    : [
        path.resolve(__dirname, '../../resources/icon.png'),
        path.resolve(__dirname, '../../../frontend/src/assets/doc-icons/mindmap.png'),
      ]
  for (const p of candidates) {
    if (fs.existsSync(p)) {
      return nativeImage.createFromPath(p).resize({ width: 18, height: 18 })
    }
  }
  return nativeImage.createEmpty()
}

function createMainWindow(entryUrl: string): BrowserWindow {
  const win = new BrowserWindow({
    width: 420,
    height: 540,
    minWidth: 400,
    minHeight: 500,
    icon: resolveAppIcon(),
    frame: false,
    titleBarStyle: 'hidden',
    backgroundColor: '#f8f8fc',
    resizable: false,
    center: true,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, '../preload/index.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      spellcheck: false,
    },
  })

  // 等待前端确定 auth/workspace 窗口尺寸后再呈现，兜底 1.2s 内必显示防黑屏
  let shown = false
  const revealOnce = () => {
    if (shown || win.isDestroyed()) return
    shown = true
    win.show()
  }
  win.once('ready-to-show', () => {
    setTimeout(revealOnce, 180)
  })
  setTimeout(revealOnce, 1400)

  // 外部链接统一用系统浏览器打开，不劫持桌面端主窗口
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (url.startsWith('http://') || url.startsWith('https://')) {
      void shell.openExternal(url)
    }
    return { action: 'deny' }
  })

  win.on('close', (evt) => {
    // 登录页点关闭直接真正退出应用，不留未登录幽灵托盘进程；工作台模式最小化到托盘
    if (!isQuitting && currentWindowMode === 'workspace') {
      evt.preventDefault()
      win.hide()
    } else {
      isQuitting = true
    }
  })

  // 记忆上次工作台窗口尺寸与屏幕坐标（防抖写入）
  let boundsTimer: ReturnType<typeof setTimeout> | null = null
  const persistBoundsSoon = () => {
    if (currentWindowMode !== 'workspace' || win.isDestroyed() || win.isMinimized()) return
    if (boundsTimer) clearTimeout(boundsTimer)
    boundsTimer = setTimeout(() => {
      if (currentWindowMode !== 'workspace' || win.isDestroyed()) return
      const maximized = win.isMaximized()
      const b = maximized ? win.getNormalBounds() : win.getBounds()
      if (b.width >= 960 && b.height >= 640) {
        saveDesktopConfig({
          windowBounds: { width: b.width, height: b.height, x: b.x, y: b.y, maximized },
        })
      }
    }, 350)
  }
  win.on('resize', persistBoundsSoon)
  win.on('move', persistBoundsSoon)
  win.on('maximize', persistBoundsSoon)
  win.on('unmaximize', persistBoundsSoon)

  void win.loadURL(entryUrl)
  return win
}

function applyWindowMode(mode: 'auth' | 'workspace'): void {
  if (!mainWindow || mainWindow.isDestroyed()) return
  currentWindowMode = mode
  if (mode === 'auth') {
    if (mainWindow.isMaximized()) mainWindow.unmaximize()
    mainWindow.setResizable(true)
    mainWindow.setMinimumSize(400, 500)
    mainWindow.setSize(420, 540, true)
    mainWindow.center()
    mainWindow.setResizable(false)
  } else {
    mainWindow.setResizable(true)
    mainWindow.setMinimumSize(980, 660)
    const saved = loadDesktopConfig().windowBounds
    if (saved && saved.width >= 980 && saved.height >= 660) {
      const targetRect = {
        x: typeof saved.x === 'number' ? saved.x : 100,
        y: typeof saved.y === 'number' ? saved.y : 80,
        width: saved.width,
        height: saved.height,
      }
      const display = screen.getDisplayMatching(targetRect)
      const area = display.workArea
      const safeW = Math.min(saved.width, area.width)
      const safeH = Math.min(saved.height, area.height)
      if (typeof saved.x === 'number' && typeof saved.y === 'number') {
        const safeX = Math.max(area.x, Math.min(saved.x, area.x + area.width - safeW))
        const safeY = Math.max(area.y, Math.min(saved.y, area.y + area.height - safeH))
        mainWindow.setBounds({ x: safeX, y: safeY, width: safeW, height: safeH }, true)
      } else {
        mainWindow.setSize(safeW, safeH, true)
        mainWindow.center()
      }
      if (saved.maximized) {
        mainWindow.maximize()
      }
    } else {
      const [curW, curH] = mainWindow.getSize()
      if (curW < 980 || curH < 660) {
        mainWindow.setSize(1280, 820, true)
        mainWindow.center()
      }
    }
  }
  if (!mainWindow.isVisible()) {
    mainWindow.show()
  }
}

function pingUpstreamHealth(targetUrl: string): Promise<{ ok: boolean; latencyMs: number; message: string }> {
  const started = Date.now()
  return new Promise((resolve) => {
    let parsed: URL
    try {
      parsed = new URL('/api/health', normalizeServerUrl(targetUrl))
    } catch {
      resolve({ ok: false, latencyMs: 0, message: '无效的服务器地址' })
      return
    }
    const transport = parsed.protocol === 'https:' ? https : http
    const req = transport.request(
      {
        protocol: parsed.protocol,
        hostname: parsed.hostname,
        port: parsed.port || (parsed.protocol === 'https:' ? 443 : 80),
        path: parsed.pathname,
        method: 'GET',
        timeout: 3500,
      },
      (res) => {
        res.resume()
        const latencyMs = Date.now() - started
        const ok = (res.statusCode || 500) >= 200 && (res.statusCode || 500) < 400
        resolve({
          ok,
          latencyMs,
          message: ok ? `连接正常 (${latencyMs}ms)` : `服务返回 HTTP ${res.statusCode}`,
        })
      },
    )
    req.on('timeout', () => {
      req.destroy()
      resolve({ ok: false, latencyMs: Date.now() - started, message: '连接超时' })
    })
    req.on('error', (err) => {
      resolve({ ok: false, latencyMs: Date.now() - started, message: `无法连接：${err.message}` })
    })
    req.end()
  })
}

function setupTray(): void {
  tray = new Tray(resolveTrayIcon())
  tray.setToolTip('SMLOS 智学助手')
  const contextMenu = Menu.buildFromTemplate([
    {
      label: '打开智学工作台',
      click: () => showMainWindow('/assistant'),
    },
    {
      label: '全局悬浮伴学条 (Alt+Space)',
      click: () => toggleSpotlightWindow(),
    },
    {
      label: '区域截屏问 AI (Alt+Shift+A)',
      click: () => {
        void triggerRegionCaptureIntoSpotlight()
      },
    },
    {
      label: '工作成果中心',
      click: () => showMainWindow('/artifacts'),
    },
    { type: 'separator' },
    {
      label: '退出 SMLOS',
      click: () => {
        isQuitting = true
        app.quit()
      },
    },
  ])
  tray.setContextMenu(contextMenu)
  tray.on('double-click', () => showMainWindow())
}

function showMainWindow(routePath?: string): void {
  if (!mainWindow) return
  if (mainWindow.isMinimized()) mainWindow.restore()
  mainWindow.show()
  mainWindow.focus()
  if (routePath) {
    mainWindow.webContents.send('smlos:navigate-main', routePath)
  }
}

async function triggerRegionCaptureIntoSpotlight(): Promise<void> {
  hideSpotlightWindow()
  const captured = await startInteractiveRegionCapture()
  if (captured) {
    showSpotlightWindow(captured)
  }
}

function registerGlobalShortcuts(config: DesktopServerConfig): void {
  globalShortcut.unregisterAll()
  try {
    if (config.spotlightShortcut) {
      globalShortcut.register(config.spotlightShortcut, () => {
        toggleSpotlightWindow()
      })
    }
  } catch {
    // 快捷键可能被系统其他程序占用，静默降级不崩溃
  }
  try {
    if (config.captureShortcut) {
      globalShortcut.register(config.captureShortcut, () => {
        void triggerRegionCaptureIntoSpotlight()
      })
    }
  } catch {
    // ignore
  }
}

function registerIpcHandlers(): void {
  registerCaptureIpc()

  ipcMain.handle('smlos:get-meta', () => {
    return {
      platform: process.platform,
      appVersion: app.getVersion(),
      electronVersion: process.versions.electron,
      isDev: !app.isPackaged,
      serverConfig: loadDesktopConfig(),
    }
  })

  ipcMain.handle('smlos:set-server-config', (_evt, patch: Partial<DesktopServerConfig>) => {
    const saved = saveDesktopConfig(patch || {})
    if (proxyHandle) {
      proxyHandle.setUpstreamBaseUrl(saved.serverBaseUrl)
    }
    registerGlobalShortcuts(saved)
    return saved
  })

  ipcMain.handle('smlos:window-control', (_evt, action: 'minimize' | 'maximize' | 'close') => {
    if (!mainWindow) return
    if (action === 'minimize') {
      mainWindow.minimize()
    } else if (action === 'maximize') {
      if (!mainWindow.isResizable()) return
      if (mainWindow.isMaximized()) mainWindow.unmaximize()
      else mainWindow.maximize()
    } else if (action === 'close') {
      if (currentWindowMode === 'auth') {
        isQuitting = true
        app.quit()
      } else {
        mainWindow.hide()
      }
    }
  })

  ipcMain.handle('smlos:set-window-mode', (_evt, mode: 'auth' | 'workspace') => {
    applyWindowMode(mode === 'workspace' ? 'workspace' : 'auth')
    return currentWindowMode
  })

  ipcMain.handle('smlos:ping-server', (_evt, url?: string) => {
    const target = url && url.trim() ? url.trim() : loadDesktopConfig().serverBaseUrl
    return pingUpstreamHealth(target)
  })

  ipcMain.handle('smlos:focus-main', (_evt, routePath?: string) => {
    showMainWindow(routePath)
  })

  ipcMain.handle('smlos:open-spotlight', () => {
    showSpotlightWindow()
  })
  ipcMain.handle('smlos:hide-spotlight', () => {
    hideSpotlightWindow()
  })
  ipcMain.handle('smlos:resize-spotlight', (_evt, height: number) => {
    resizeSpotlightWindow(typeof height === 'number' ? height : 180)
  })
  ipcMain.handle('smlos:start-region-capture', async () => {
    hideSpotlightWindow()
    return startInteractiveRegionCapture()
  })

  // SKILL.md 本地技能适配器 IPC（ADR-026）
  ipcMain.handle('smlos:list-skills', () => listLocalSkillsSnapshot())
  ipcMain.handle('smlos:reload-skills', () => listLocalSkillsSnapshot())
  ipcMain.handle('smlos:toggle-skill', (_evt, skillId: string, enabled: boolean) =>
    toggleSkillEnabled(String(skillId || ''), Boolean(enabled)),
  )
  ipcMain.handle('smlos:open-skills-dir', () => openSkillsDirectory())
  ipcMain.handle('smlos:create-sample-skill', () => createSampleSkill())

  // Electron 标准 MCP Host IPC（TASK-034 / ADR-023）
  ipcMain.handle('smlos:mcp-get-state', () => getMcpStateSnapshot())
  ipcMain.handle(
    'smlos:mcp-save-server',
    (_evt, input: Partial<McpServerConfig> & { name: string; command: string }) =>
      saveMcpServerConfig(input),
  )
  ipcMain.handle('smlos:mcp-delete-server', (_evt, serverId: string) =>
    deleteMcpServerConfig(String(serverId || '')),
  )
  ipcMain.handle('smlos:mcp-add-builtin-study', () => addAndConnectBuiltinStudyServer())
  ipcMain.handle('smlos:mcp-connect', (_evt, serverId: string) =>
    connectMcpServer(String(serverId || '')),
  )
  ipcMain.handle('smlos:mcp-disconnect', (_evt, serverId: string) =>
    disconnectMcpServer(String(serverId || '')),
  )
  ipcMain.handle('smlos:mcp-pick-dir', () => pickAllowedDirectory())
  ipcMain.handle('smlos:mcp-remove-dir', (_evt, dirPath: string) =>
    removeAllowedDirectory(String(dirPath || '')),
  )
  ipcMain.handle(
    'smlos:mcp-call-tool',
    (_evt, payload: { toolName: string; args?: Record<string, unknown> }) =>
      callMcpTool(String(payload?.toolName || ''), payload?.args || {}),
  )

  // 本地课程目录监听与 SHA-256 去重增量同步 IPC（TASK-035）
  ipcMain.handle('smlos:sync-auth-token', (_evt, token: string | null) => {
    setFolderWatcherAuthToken(token)
    return true
  })
  ipcMain.handle('smlos:watch-get-state', () => getFolderWatchStateSnapshot())
  ipcMain.handle('smlos:watch-pick-dir', () => pickLocalFolderPath())
  ipcMain.handle(
    'smlos:watch-add',
    (_evt, input: { kbId: string; kbName: string; localDir: string; autoStage2?: boolean }) =>
      addFolderWatchBinding(input),
  )
  ipcMain.handle('smlos:watch-toggle', (_evt, bindingId: string, enabled: boolean) =>
    toggleFolderWatchBinding(String(bindingId || ''), Boolean(enabled)),
  )
  ipcMain.handle('smlos:watch-remove', (_evt, bindingId: string) =>
    removeFolderWatchBinding(String(bindingId || '')),
  )
  ipcMain.handle('smlos:watch-sync-now', (_evt, bindingId: string) =>
    syncFolderWatchNow(String(bindingId || '')),
  )

  // V3.1 本地预览缓存、开机自启与 GitHub Release 检查更新 IPC
  ipcMain.handle('smlos:get-cache-stats', () => getPreviewCacheStats())
  ipcMain.handle('smlos:clear-preview-cache', () => clearPreviewCache())
  ipcMain.handle('smlos:set-auto-launch', (_evt, enabled: boolean) => {
    const flag = Boolean(enabled)
    saveDesktopConfig({ autoLaunch: flag })
    try {
      app.setLoginItemSettings({ openAtLogin: flag })
    } catch {
      // ignore on unsupported env
    }
    return flag
  })
  ipcMain.handle('smlos:check-update', () => checkGithubUpdate())
  ipcMain.handle(
    'smlos:download-update',
    (_evt, payload: { downloadUrl: string; assetName?: string | null }) =>
      downloadGithubUpdate(String(payload?.downloadUrl || ''), payload?.assetName ?? null, mainWindow),
  )
  ipcMain.handle(
    'smlos:open-downloaded-update',
    (_evt, payload: { filePath: string; launchDirectly?: boolean }) =>
      openDownloadedUpdate(String(payload?.filePath || ''), Boolean(payload?.launchDirectly)),
  )
  ipcMain.handle('smlos:open-external', (_evt, url: string) => {
    const clean = String(url || '').trim()
    if (clean.startsWith('http://') || clean.startsWith('https://')) {
      return shell.openExternal(clean)
    }
    return Promise.resolve()
  })
}

app.on('second-instance', () => {
  showMainWindow()
})

app.whenReady().then(async () => {
  const config = loadDesktopConfig()
  const devUrl = process.env.SMLOS_DESKTOP_DEV_URL?.trim()
  let entryUrl: string
  if (devUrl) {
    entryUrl = devUrl
    initSpotlightOrigin(devUrl)
  } else {
    proxyHandle = await startLocalProxyServer(resolveFrontendDistDir(), config.serverBaseUrl)
    entryUrl = `${proxyHandle.origin}/assistant`
    initSpotlightOrigin(proxyHandle.origin)
  }

  registerIpcHandlers()
  mainWindow = createMainWindow(entryUrl)
  setupTray()
  registerGlobalShortcuts(config)
  const watchApiOrigin = proxyHandle ? proxyHandle.origin : config.serverBaseUrl
  initFolderWatcherRuntime(watchApiOrigin, (snap) => broadcastFolderSyncSnapshot(mainWindow, snap))
  void autoConnectEnabledMcpServers()
  void startAllEnabledFolderWatchers()
})

app.on('will-quit', () => {
  globalShortcut.unregisterAll()
  destroySpotlightWindow()
})

app.on('before-quit', async () => {
  isQuitting = true
  await shutdownAllFolderWatchers()
  await shutdownAllMcpServers()
  if (proxyHandle) {
    await proxyHandle.close()
    proxyHandle = null
  }
})

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin' && isQuitting) {
    app.quit()
  }
})
