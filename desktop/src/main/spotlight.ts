import path from 'node:path'
import { BrowserWindow, screen } from 'electron'
import type { CapturedRegionPayload } from './capture'

let spotlightWindow: BrowserWindow | null = null
let spotlightBaseOrigin = ''

export function initSpotlightOrigin(origin: string): void {
  spotlightBaseOrigin = origin.replace(/\/+$/, '')
}

function ensureSpotlightWindow(): BrowserWindow {
  if (spotlightWindow && !spotlightWindow.isDestroyed()) {
    return spotlightWindow
  }

  const win = new BrowserWindow({
    width: 650,
    height: 168,
    minWidth: 560,
    maxWidth: 720,
    frame: false,
    transparent: true,
    alwaysOnTop: true,
    skipTaskbar: true,
    resizable: false,
    show: false,
    hasShadow: true,
    webPreferences: {
      preload: path.join(__dirname, '../preload/index.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      spellcheck: false,
    },
  })

  win.setAlwaysOnTop(true, 'floating')
  win.on('closed', () => {
    spotlightWindow = null
  })

  void win.loadURL(`${spotlightBaseOrigin}/spotlight`)
  spotlightWindow = win
  return win
}

export function showSpotlightWindow(captured?: CapturedRegionPayload | null): void {
  const win = ensureSpotlightWindow()
  const cursor = screen.getCursorScreenPoint()
  const display = screen.getDisplayNearestPoint(cursor)
  const [w] = win.getSize()
  const x = Math.round(display.workArea.x + (display.workArea.width - w) / 2)
  const y = Math.round(display.workArea.y + Math.min(130, display.workArea.height * 0.16))
  win.setPosition(x, y, false)
  win.show()
  win.focus()

  if (captured) {
    const send = () => {
      if (!win.isDestroyed()) {
        win.webContents.send('smlos:captured-image', captured)
      }
    }
    if (win.webContents.isLoading()) {
      win.webContents.once('did-finish-load', send)
    } else {
      send()
    }
  }
}

export function toggleSpotlightWindow(): void {
  if (spotlightWindow && !spotlightWindow.isDestroyed() && spotlightWindow.isVisible()) {
    spotlightWindow.hide()
    return
  }
  showSpotlightWindow()
}

export function hideSpotlightWindow(): void {
  if (spotlightWindow && !spotlightWindow.isDestroyed()) {
    spotlightWindow.hide()
  }
}

export function resizeSpotlightWindow(height: number): void {
  if (!spotlightWindow || spotlightWindow.isDestroyed()) return
  const clamped = Math.max(136, Math.min(580, Math.round(height)))
  const [w] = spotlightWindow.getSize()
  spotlightWindow.setSize(w, clamped, true)
}

export function destroySpotlightWindow(): void {
  if (spotlightWindow && !spotlightWindow.isDestroyed()) {
    spotlightWindow.destroy()
  }
  spotlightWindow = null
}
