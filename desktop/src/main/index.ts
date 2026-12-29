import fs from 'node:fs'
import path from 'node:path'
import { app, BrowserWindow, ipcMain, Menu, nativeImage, shell, Tray } from 'electron'
import { loadDesktopConfig, saveDesktopConfig, type DesktopServerConfig } from './configStore'
import { startLocalProxyServer, type LocalProxyHandle } from './localProxy'

let mainWindow: BrowserWindow | null = null
let tray: Tray | null = null
let proxyHandle: LocalProxyHandle | null = null
let isQuitting = false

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

function resolveTrayIcon(): Electron.NativeImage {
  const candidates = [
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
    width: 1280,
    height: 820,
    minWidth: 980,
    minHeight: 660,
    frame: false,
    titleBarStyle: 'hidden',
    backgroundColor: '#f8f8fc',
    show: false,
    webPreferences: {
      preload: path.join(__dirname, '../preload/index.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      spellcheck: false,
    },
  })

  win.once('ready-to-show', () => {
    win.show()
  })

  // 外部链接统一用系统浏览器打开，不劫持桌面端主窗口
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (url.startsWith('http://') || url.startsWith('https://')) {
      void shell.openExternal(url)
    }
    return { action: 'deny' }
  })

  win.on('close', (evt) => {
    if (!isQuitting) {
      evt.preventDefault()
      win.hide()
    }
  })

  void win.loadURL(entryUrl)
  return win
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

function registerIpcHandlers(): void {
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
    return saved
  })

  ipcMain.handle('smlos:window-control', (_evt, action: 'minimize' | 'maximize' | 'close') => {
    if (!mainWindow) return
    if (action === 'minimize') {
      mainWindow.minimize()
    } else if (action === 'maximize') {
      if (mainWindow.isMaximized()) mainWindow.unmaximize()
      else mainWindow.maximize()
    } else if (action === 'close') {
      mainWindow.hide()
    }
  })

  ipcMain.handle('smlos:focus-main', (_evt, routePath?: string) => {
    showMainWindow(routePath)
  })

  // TASK-032 预留：Spotlight 与区域截屏 IPC 将在下一任务挂载真实窗口
  ipcMain.handle('smlos:open-spotlight', () => {
    showMainWindow('/assistant')
  })
  ipcMain.handle('smlos:hide-spotlight', () => {
    // noop until TASK-032 spotlight window
  })
  ipcMain.handle('smlos:start-region-capture', () => null)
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
  } else {
    proxyHandle = await startLocalProxyServer(resolveFrontendDistDir(), config.serverBaseUrl)
    entryUrl = `${proxyHandle.origin}/assistant`
  }

  registerIpcHandlers()
  mainWindow = createMainWindow(entryUrl)
  setupTray()
})

app.on('before-quit', async () => {
  isQuitting = true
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
