import { BrowserWindow, desktopCapturer, ipcMain, screen } from 'electron'

export interface CapturedRegionPayload {
  dataUrl: string
  width: number
  height: number
}

let captureWindow: BrowserWindow | null = null
let activeResolve: ((result: CapturedRegionPayload | null) => void) | null = null

function finishCapture(result: CapturedRegionPayload | null): void {
  const resolver = activeResolve
  activeResolve = null
  if (captureWindow && !captureWindow.isDestroyed()) {
    captureWindow.close()
  }
  captureWindow = null
  resolver?.(result)
}

export function registerCaptureIpc(): void {
  ipcMain.removeAllListeners('smlos:capture-result')
  ipcMain.on('smlos:capture-result', (_evt, payload: CapturedRegionPayload | null) => {
    finishCapture(payload)
  })
}

/**
 * 跨应用区域截屏：
 * 1. 基于当前鼠标所在屏幕与真实缩放因子（scaleFactor）用 Electron desktopCapturer 抓取高分屏快照；
 * 2. 弹出全屏置顶无边框选区遮罩（拖拽框选 + 实时像素尺寸提示 + Esc 取消）；
 * 3. 松手后在遮罩离屏 Canvas 精确裁剪并返回 PNG dataUrl，零 C++ 原生依赖。
 */
export async function startInteractiveRegionCapture(): Promise<CapturedRegionPayload | null> {
  if (captureWindow && !captureWindow.isDestroyed()) {
    captureWindow.focus()
    return null
  }

  const cursorPoint = screen.getCursorScreenPoint()
  const display = screen.getDisplayNearestPoint(cursorPoint)
  const scaleFactor = display.scaleFactor || 1
  const physWidth = Math.max(1, Math.round(display.bounds.width * scaleFactor))
  const physHeight = Math.max(1, Math.round(display.bounds.height * scaleFactor))

  const sources = await desktopCapturer.getSources({
    types: ['screen'],
    thumbnailSize: { width: physWidth, height: physHeight },
  })
  const matched =
    sources.find((s) => String(s.display_id) === String(display.id)) || sources[0]
  if (!matched) {
    return null
  }

  const fullScreenDataUrl = matched.thumbnail.toDataURL()

  return new Promise<CapturedRegionPayload | null>((resolve) => {
    activeResolve = resolve

    captureWindow = new BrowserWindow({
      x: display.bounds.x,
      y: display.bounds.y,
      width: display.bounds.width,
      height: display.bounds.height,
      frame: false,
      transparent: false,
      fullscreen: true,
      alwaysOnTop: true,
      skipTaskbar: true,
      resizable: false,
      movable: false,
      enableLargerThanScreen: true,
      backgroundColor: '#000000',
      webPreferences: {
        contextIsolation: false,
        nodeIntegration: true,
      },
    })

    captureWindow.setAlwaysOnTop(true, 'screen-saver')
    captureWindow.on('closed', () => {
      if (activeResolve) {
        const res = activeResolve
        activeResolve = null
        res(null)
      }
      captureWindow = null
    })

    const html = buildOverlayHtml()
    void captureWindow.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`)
    captureWindow.webContents.once('did-finish-load', () => {
      captureWindow?.webContents.send('smlos:capture-bg', {
        dataUrl: fullScreenDataUrl,
        scaleFactor,
      })
      captureWindow?.focus()
    })
  })
}

function buildOverlayHtml(): string {
  return `<!doctype html>
<html>
<head>
<meta charset="utf-8" />
<style>
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%;
    overflow: hidden; user-select: none; cursor: crosshair; background: #000;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "Microsoft YaHei", sans-serif;
  }
  #bg { position: fixed; inset: 0; width: 100%; height: 100%; object-fit: cover; }
  #mask { position: fixed; inset: 0; background: rgba(11, 17, 32, 0.42); }
  #sel {
    position: fixed; display: none; border: 2px dashed #7664e8;
    box-shadow: 0 0 0 9999px rgba(11, 17, 32, 0.45);
    background: transparent; pointer-events: none;
  }
  #tip {
    position: fixed; top: 18px; left: 50%; transform: translateX(-50%);
    padding: 7px 14px; border-radius: 999px;
    background: rgba(17, 24, 39, 0.88); color: #f1f5f9;
    border: 1px solid rgba(148, 163, 184, 0.25); font-size: 12.5px;
    pointer-events: none;
  }
  #dim {
    position: fixed; display: none; padding: 3px 8px; border-radius: 6px;
    background: #7664e8; color: #fff; font-size: 11px; font-weight: 600;
    pointer-events: none;
  }
</style>
</head>
<body>
  <img id="bg" />
  <div id="mask"></div>
  <div id="sel"></div>
  <div id="dim"></div>
  <div id="tip">拖拽框选需要解析的公式、代码报错或课件区域 · 按 Esc 取消</div>
  <script>
    const { ipcRenderer } = require('electron');
    const bg = document.getElementById('bg');
    const mask = document.getElementById('mask');
    const sel = document.getElementById('sel');
    const dim = document.getElementById('dim');
    let bgDataUrl = '';
    let dragging = false, sx = 0, sy = 0, ex = 0, ey = 0;

    ipcRenderer.on('smlos:capture-bg', (_e, payload) => {
      bgDataUrl = payload.dataUrl;
      bg.src = bgDataUrl;
    });

    window.addEventListener('keydown', (e) => {
      if (e.key === 'Escape') {
        ipcRenderer.send('smlos:capture-result', null);
      }
    });

    window.addEventListener('mousedown', (e) => {
      if (e.button !== 0) {
        ipcRenderer.send('smlos:capture-result', null);
        return;
      }
      dragging = true;
      sx = e.clientX; sy = e.clientY; ex = sx; ey = sy;
      mask.style.display = 'none';
      sel.style.display = 'block';
      dim.style.display = 'block';
      updateBox();
    });

    window.addEventListener('mousemove', (e) => {
      if (!dragging) return;
      ex = e.clientX; ey = e.clientY;
      updateBox();
    });

    window.addEventListener('mouseup', () => {
      if (!dragging) return;
      dragging = false;
      const x = Math.min(sx, ex), y = Math.min(sy, ey);
      const w = Math.abs(ex - sx), h = Math.abs(ey - sy);
      if (w < 12 || h < 12 || !bgDataUrl) {
        ipcRenderer.send('smlos:capture-result', null);
        return;
      }
      const img = new Image();
      img.onload = () => {
        const rx = img.naturalWidth / window.innerWidth;
        const ry = img.naturalHeight / window.innerHeight;
        const cw = Math.max(1, Math.round(w * rx));
        const ch = Math.max(1, Math.round(h * ry));
        const canvas = document.createElement('canvas');
        canvas.width = cw;
        canvas.height = ch;
        const ctx = canvas.getContext('2d');
        ctx.drawImage(img, Math.round(x * rx), Math.round(y * ry), cw, ch, 0, 0, cw, ch);
        ipcRenderer.send('smlos:capture-result', {
          dataUrl: canvas.toDataURL('image/png'),
          width: cw,
          height: ch,
        });
      };
      img.src = bgDataUrl;
    });

    function updateBox() {
      const x = Math.min(sx, ex), y = Math.min(sy, ey);
      const w = Math.abs(ex - sx), h = Math.abs(ey - sy);
      sel.style.left = x + 'px';
      sel.style.top = y + 'px';
      sel.style.width = w + 'px';
      sel.style.height = h + 'px';
      dim.style.left = x + 'px';
      dim.style.top = Math.max(8, y - 24) + 'px';
      dim.textContent = Math.round(w) + ' × ' + Math.round(h);
    }
  </script>
</body>
</html>`
}
