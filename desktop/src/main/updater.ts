/**
 * SMLOS 桌面端 GitHub Release 检查更新与内置流式下载器（V3.1）。
 * - 拉取 https://api.github.com/repos/St-LuoSong/SMLOS/releases/latest
 * - 若仓库暂未创建正式 Release 对象，自动回退比对最新 Git Tag 并给出明确引导
 * - 支持客户端内带进度条下载新版便携 .exe 并一键定位/运行
 */
import fs from 'node:fs'
import path from 'node:path'
import { app, BrowserWindow, shell } from 'electron'

const GITHUB_OWNER = 'St-LuoSong'
const GITHUB_REPO = 'SMLOS'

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

function normalizeVer(raw: string): number[] {
  const clean = (raw || '0.0.0').trim().replace(/^v/i, '').split('-')[0] || '0.0.0'
  return clean.split('.').map((n) => Math.max(0, parseInt(n, 10) || 0))
}

function isVersionNewer(candidate: string, current: string): boolean {
  const a = normalizeVer(candidate)
  const b = normalizeVer(current)
  const len = Math.max(a.length, b.length, 3)
  for (let i = 0; i < len; i += 1) {
    const va = a[i] ?? 0
    const vb = b[i] ?? 0
    if (va > vb) return true
    if (va < vb) return false
  }
  return false
}

export async function checkGithubUpdate(): Promise<UpdateCheckResult> {
  const currentVersion = app.getVersion() || '3.0.0'
  const repoReleasesUrl = `https://github.com/${GITHUB_OWNER}/${GITHUB_REPO}/releases`
  const headers = {
    Accept: 'application/vnd.github+json',
    'User-Agent': `SMLOS-Desktop/${currentVersion}`,
  }

  try {
    const relResp = await fetch(
      `https://api.github.com/repos/${GITHUB_OWNER}/${GITHUB_REPO}/releases/latest`,
      { headers, signal: AbortSignal.timeout(10000) },
    )
    if (relResp.ok) {
      const rel = (await relResp.json()) as {
        tag_name?: string
        name?: string
        body?: string
        published_at?: string
        html_url?: string
        assets?: Array<{ name?: string; browser_download_url?: string; size?: number }>
      }
      const latestTag = (rel.tag_name || currentVersion).replace(/^v/i, '')
      const assets = Array.isArray(rel.assets) ? rel.assets : []
      const exeAsset =
        assets.find((a) => /portable.*\.exe$/i.test(a.name || '')) ||
        assets.find((a) => /\.exe$/i.test(a.name || '')) ||
        null

      return {
        currentVersion,
        latestVersion: latestTag,
        hasUpdate: isVersionNewer(latestTag, currentVersion),
        releaseName: rel.name || `v${latestTag}`,
        releaseNotes: (rel.body || '').trim() || '包含性能优化与功能体验升级。',
        publishedAt: rel.published_at || null,
        htmlUrl: rel.html_url || repoReleasesUrl,
        downloadUrl: exeAsset?.browser_download_url || null,
        assetName: exeAsset?.name || null,
        assetSizeBytes: Number(exeAsset?.size || 0),
        source: 'release',
      }
    }

    // 若尚未在 GitHub 网页端创建正式 Release（返回 404），优雅回退检查最新 Git Tag
    const tagsResp = await fetch(
      `https://api.github.com/repos/${GITHUB_OWNER}/${GITHUB_REPO}/tags?per_page=5`,
      { headers, signal: AbortSignal.timeout(10000) },
    )
    if (tagsResp.ok) {
      const tags = (await tagsResp.json()) as Array<{ name?: string }>
      const topTag = (tags[0]?.name || currentVersion).replace(/^v/i, '')
      return {
        currentVersion,
        latestVersion: topTag,
        hasUpdate: isVersionNewer(topTag, currentVersion),
        releaseName: `v${topTag}`,
        releaseNotes: '当前仓库版本通过 Git Tag 追踪；在 GitHub 发布正式 Release 并附带 .exe 资产后即可支持一键直下更新。',
        publishedAt: null,
        htmlUrl: repoReleasesUrl,
        downloadUrl: null,
        assetName: null,
        assetSizeBytes: 0,
        source: 'tag',
      }
    }

    return {
      currentVersion,
      latestVersion: currentVersion,
      hasUpdate: false,
      releaseName: `v${currentVersion}`,
      releaseNotes: '',
      publishedAt: null,
      htmlUrl: repoReleasesUrl,
      downloadUrl: null,
      assetName: null,
      assetSizeBytes: 0,
      source: 'fallback',
      error: `GitHub 接口返回 HTTP ${relResp.status}`,
    }
  } catch (err) {
    return {
      currentVersion,
      latestVersion: currentVersion,
      hasUpdate: false,
      releaseName: `v${currentVersion}`,
      releaseNotes: '',
      publishedAt: null,
      htmlUrl: repoReleasesUrl,
      downloadUrl: null,
      assetName: null,
      assetSizeBytes: 0,
      source: 'fallback',
      error: err instanceof Error ? err.message : '连接 GitHub 失败，请检查网络',
    }
  }
}

export async function downloadGithubUpdate(
  downloadUrl: string,
  assetName: string | null,
  win: BrowserWindow | null,
): Promise<UpdateDownloadProgress> {
  const safeName = (assetName || `SMLOS-Update-${Date.now()}.exe`).replace(/[<>:"/\\|?*]+/g, '_')
  const targetPath = path.join(app.getPath('downloads'), safeName)
  const tempPath = `${targetPath}.part`

  const emitProgress = (payload: UpdateDownloadProgress) => {
    if (win && !win.isDestroyed()) {
      win.webContents.send('smlos:update-progress', payload)
    }
  }

  try {
    const resp = await fetch(downloadUrl, {
      headers: { 'User-Agent': `SMLOS-Desktop/${app.getVersion() || '3.0.0'}` },
      redirect: 'follow',
    })
    if (!resp.ok || !resp.body) {
      const fail: UpdateDownloadProgress = {
        status: 'error',
        receivedBytes: 0,
        totalBytes: 0,
        percent: 0,
        error: `下载失败 (HTTP ${resp.status})`,
      }
      emitProgress(fail)
      return fail
    }

    const totalBytes = Number(resp.headers.get('content-length') || 0)
    const writer = fs.createWriteStream(tempPath)
    const reader = resp.body.getReader()
    let receivedBytes = 0
    let lastReportAt = 0

    try {
      while (true) {
        const { done, value } = await reader.read()
        if (done) break
        if (value) {
          writer.write(Buffer.from(value))
          receivedBytes += value.byteLength
          const now = Date.now()
          if (now - lastReportAt > 180) {
            lastReportAt = now
            const percent = totalBytes > 0 ? Math.min(99, Math.round((receivedBytes / totalBytes) * 100)) : 0
            emitProgress({ status: 'downloading', receivedBytes, totalBytes, percent })
          }
        }
      }
      await new Promise<void>((resolve, reject) => {
        writer.end(() => resolve())
        writer.on('error', reject)
      })
      if (fs.existsSync(targetPath)) {
        fs.unlinkSync(targetPath)
      }
      fs.renameSync(tempPath, targetPath)
    } catch (err) {
      writer.destroy()
      if (fs.existsSync(tempPath)) fs.unlinkSync(tempPath)
      throw err
    }

    const donePayload: UpdateDownloadProgress = {
      status: 'done',
      receivedBytes,
      totalBytes: totalBytes || receivedBytes,
      percent: 100,
      savedPath: targetPath,
    }
    emitProgress(donePayload)
    return donePayload
  } catch (err) {
    const fail: UpdateDownloadProgress = {
      status: 'error',
      receivedBytes: 0,
      totalBytes: 0,
      percent: 0,
      error: err instanceof Error ? err.message : '下载过程中发生网络中断',
    }
    emitProgress(fail)
    return fail
  }
}

export async function openDownloadedUpdate(filePath: string, launchDirectly = false): Promise<boolean> {
  if (!filePath || !fs.existsSync(filePath)) return false
  if (launchDirectly) {
    const err = await shell.openPath(filePath)
    return !err
  }
  shell.showItemInFolder(filePath)
  return true
}
