import fs from 'node:fs'
import http from 'node:http'
import https from 'node:https'
import path from 'node:path'
import { URL } from 'node:url'
import { app } from 'electron'

const PREVIEW_ROUTE_RE = /^\/api\/v1\/knowledge-bases\/([^/]+)\/files\/([^/]+)\/preview(?:\?.*)?$/

export interface PreviewCacheStats {
  fileCount: number
  totalBytes: number
  cacheDir: string
}

function getPreviewCacheDir(): string {
  const dir = path.join(app.getPath('userData'), 'preview-cache')
  fs.mkdirSync(dir, { recursive: true })
  return dir
}

export function getPreviewCacheStats(): PreviewCacheStats {
  const cacheDir = getPreviewCacheDir()
  let fileCount = 0
  let totalBytes = 0
  try {
    for (const name of fs.readdirSync(cacheDir)) {
      if (!name.endsWith('.bin')) continue
      const st = fs.statSync(path.join(cacheDir, name))
      if (st.isFile()) {
        fileCount += 1
        totalBytes += st.size
      }
    }
  } catch {
    // ignore
  }
  return { fileCount, totalBytes, cacheDir }
}

export function clearPreviewCache(): PreviewCacheStats {
  const cacheDir = getPreviewCacheDir()
  try {
    for (const name of fs.readdirSync(cacheDir)) {
      fs.rmSync(path.join(cacheDir, name), { force: true })
    }
  } catch {
    // ignore
  }
  return { fileCount: 0, totalBytes: 0, cacheDir }
}

const MIME_MAP: Record<string, string> = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.wasm': 'application/wasm',
}

export interface LocalProxyHandle {
  origin: string
  port: number
  setUpstreamBaseUrl: (nextUrl: string) => void
  close: () => Promise<void>
}

/**
 * 仅绑定 127.0.0.1 的内置静态托管 + 零缓冲流式反向代理服务：
 * 1. 同源托管 frontend/dist（修复 file:// 下 pdf.worker.min.mjs 动态导入与 History 路由问题）
 * 2. 零缓冲透传 /api/* 至用户选择的云端或本地 Docker 后端，天然兼容 SSE、HTTP 206 Range 与 ETag 304，
 *    且无需改动线上 CORS 规则即可实现云端/本地一键热切换。
 */
export async function startLocalProxyServer(
  staticDistDir: string,
  initialUpstreamBaseUrl: string,
  preferredPort = 17820,
): Promise<LocalProxyHandle> {
  let upstreamBase = initialUpstreamBaseUrl.replace(/\/+$/, '')

  const server = http.createServer((req, res) => {
    const reqUrl = req.url || '/'
    if (req.method === 'GET' && PREVIEW_ROUTE_RE.test(reqUrl)) {
      handlePreviewWithDiskCache(req, res, upstreamBase)
      return
    }
    if (reqUrl.startsWith('/api/') || reqUrl === '/api' || reqUrl.startsWith('/actuator/')) {
      proxyToUpstream(req, res, upstreamBase)
      return
    }
    serveStaticSpa(reqUrl, res, staticDistDir)
  })

  const boundPort = await listenWithFallback(server, preferredPort)
  return {
    origin: `http://127.0.0.1:${boundPort}`,
    port: boundPort,
    setUpstreamBaseUrl(nextUrl: string) {
      upstreamBase = nextUrl.replace(/\/+$/, '')
    },
    close() {
      return new Promise((resolve) => server.close(() => resolve()))
    },
  }
}

function listenWithFallback(server: http.Server, preferredPort: number): Promise<number> {
  return new Promise((resolve, reject) => {
    const onError = (err: NodeJS.ErrnoException) => {
      if (err.code === 'EADDRINUSE' && preferredPort !== 0) {
        server.off('error', onError)
        server.listen(0, '127.0.0.1', () => {
          const addr = server.address()
          if (addr && typeof addr === 'object') resolve(addr.port)
          else reject(new Error('Failed to bind fallback loopback port'))
        })
        return
      }
      reject(err)
    }
    server.once('error', onError)
    server.listen(preferredPort, '127.0.0.1', () => {
      server.off('error', onError)
      const addr = server.address()
      if (addr && typeof addr === 'object') resolve(addr.port)
      else reject(new Error('Failed to resolve loopback port'))
    })
  })
}

function proxyToUpstream(
  clientReq: http.IncomingMessage,
  clientRes: http.ServerResponse,
  upstreamBase: string,
): void {
  let target: URL
  try {
    target = new URL(clientReq.url || '/', upstreamBase)
  } catch {
    clientRes.writeHead(400, { 'Content-Type': 'application/json; charset=utf-8' })
    clientRes.end(JSON.stringify({ code: 40000, message: '无效的目标服务器地址' }))
    return
  }

  const transport = target.protocol === 'https:' ? https : http
  const headers: http.OutgoingHttpHeaders = { ...clientReq.headers, host: target.host }
  delete headers.origin
  delete headers.referer

  const proxyReq = transport.request(
    {
      protocol: target.protocol,
      hostname: target.hostname,
      port: target.port || (target.protocol === 'https:' ? 443 : 80),
      method: clientReq.method,
      path: `${target.pathname}${target.search}`,
      headers,
    },
    (upstreamRes) => {
      const respHeaders = { ...upstreamRes.headers }
      // 确保 SSE 响应零缓冲即时送达渲染进程
      if (String(respHeaders['content-type'] || '').includes('text/event-stream')) {
        respHeaders['cache-control'] = 'no-cache'
        respHeaders['x-accel-buffering'] = 'no'
      }
      clientRes.writeHead(upstreamRes.statusCode || 502, respHeaders)
      upstreamRes.pipe(clientRes)
    },
  )

  proxyReq.on('error', (err) => {
    if (!clientRes.headersSent) {
      clientRes.writeHead(502, { 'Content-Type': 'application/json; charset=utf-8' })
    }
    clientRes.end(
      JSON.stringify({
        code: 50200,
        message: `无法连接后端服务，请检查网络或服务连接配置 (${err.message})`,
      }),
    )
  })

  clientReq.pipe(proxyReq)
}

/**
 * 原件预览透明磁盘缓存（支持 ETag 鉴权复核 + 本地 0ms HTTP 206 Range 切片）：
 * - 命中本地缓存时先向服务端发送轻量 If-None-Match 条件校验（保留 100% 后端 JWT/RBAC 鉴权）；
 * - 服务端返回 304 Not Modified 后直接由本地 SSD 极速响应全量或 206 Range 请求，二次打开秒开；
 * - 首次加载走 Range 时同时在后台异步将整份原件暖入本地缓存（<= 80MB），后续翻页与重开零延迟。
 */
const warmingFiles = new Set<string>()

function serveCachedFileRange(
  clientReq: http.IncomingMessage,
  clientRes: http.ServerResponse,
  binPath: string,
  meta: { contentType: string; etag: string; size: number },
): void {
  const total = meta.size
  const rangeHeader = clientReq.headers.range
  if (rangeHeader && /^bytes=\d*-\d*$/.test(rangeHeader.trim())) {
    const [, startStr, endStr] = rangeHeader.trim().match(/^bytes=(\d*)-(\d*)$/) || []
    const start = startStr ? parseInt(startStr, 10) : 0
    const end = endStr ? Math.min(total - 1, parseInt(endStr, 10)) : total - 1
    if (start >= total || start > end) {
      clientRes.writeHead(416, { 'Content-Range': `bytes */${total}` })
      clientRes.end()
      return
    }
    const chunkSize = end - start + 1
    clientRes.writeHead(206, {
      'Content-Type': meta.contentType,
      'Content-Length': String(chunkSize),
      'Content-Range': `bytes ${start}-${end}/${total}`,
      'Accept-Ranges': 'bytes',
      ETag: meta.etag,
      'X-Smlos-Cache': 'HIT-DISK',
    })
    fs.createReadStream(binPath, { start, end }).pipe(clientRes)
    return
  }

  clientRes.writeHead(200, {
    'Content-Type': meta.contentType,
    'Content-Length': String(total),
    'Accept-Ranges': 'bytes',
    ETag: meta.etag,
    'X-Smlos-Cache': 'HIT-DISK',
  })
  fs.createReadStream(binPath).pipe(clientRes)
}

function warmPreviewFileInBackground(
  target: URL,
  authHeader: string,
  cacheKey: string,
  binPath: string,
  metaPath: string,
): void {
  if (warmingFiles.has(cacheKey) || fs.existsSync(binPath)) return
  warmingFiles.add(cacheKey)
  const transport = target.protocol === 'https:' ? https : http
  const tmpPath = `${binPath}.tmp`
  const req = transport.request(
    {
      protocol: target.protocol,
      hostname: target.hostname,
      port: target.port || (target.protocol === 'https:' ? 443 : 80),
      method: 'GET',
      path: `${target.pathname}${target.search}`,
      headers: { host: target.host, authorization: authHeader },
    },
    (res) => {
      const len = Number(res.headers['content-length'] || 0)
      if (res.statusCode !== 200 || len > 80 * 1024 * 1024) {
        res.resume()
        warmingFiles.delete(cacheKey)
        return
      }
      const etag = String(res.headers.etag || '')
      const contentType = String(res.headers['content-type'] || 'application/octet-stream')
      const ws = fs.createWriteStream(tmpPath)
      let written = 0
      res.on('data', (chunk: Buffer) => {
        written += chunk.byteLength
      })
      res.pipe(ws)
      ws.on('finish', () => {
        try {
          fs.renameSync(tmpPath, binPath)
          fs.writeFileSync(
            metaPath,
            JSON.stringify({ etag, contentType, size: written, cachedAt: Date.now() }),
            'utf-8',
          )
        } catch {
          fs.rmSync(tmpPath, { force: true })
        } finally {
          warmingFiles.delete(cacheKey)
        }
      })
      ws.on('error', () => {
        fs.rmSync(tmpPath, { force: true })
        warmingFiles.delete(cacheKey)
      })
    },
  )
  req.on('error', () => warmingFiles.delete(cacheKey))
  req.end()
}

function handlePreviewWithDiskCache(
  clientReq: http.IncomingMessage,
  clientRes: http.ServerResponse,
  upstreamBase: string,
): void {
  const m = (clientReq.url || '').match(PREVIEW_ROUTE_RE)
  const authHeader = String(clientReq.headers.authorization || '')
  if (!m || !authHeader) {
    proxyToUpstream(clientReq, clientRes, upstreamBase)
    return
  }

  let target: URL
  try {
    target = new URL(clientReq.url || '/', upstreamBase)
  } catch {
    proxyToUpstream(clientReq, clientRes, upstreamBase)
    return
  }

  const cacheDir = getPreviewCacheDir()
  const cacheKey = `${m[1]}_${m[2]}`.replace(/[^a-zA-Z0-9_-]/g, '_')
  const binPath = path.join(cacheDir, `${cacheKey}.bin`)
  const metaPath = path.join(cacheDir, `${cacheKey}.meta.json`)

  if (fs.existsSync(binPath) && fs.existsSync(metaPath)) {
    try {
      const meta = JSON.parse(fs.readFileSync(metaPath, 'utf-8')) as {
        etag: string
        contentType: string
        size: number
      }
      if (meta.etag && meta.size > 0) {
        // 向服务端发送极轻 If-None-Match 校验（既走完后端 RBAC/JWT 校验，又 0 正文传输）
        const transport = target.protocol === 'https:' ? https : http
        const checkReq = transport.request(
          {
            protocol: target.protocol,
            hostname: target.hostname,
            port: target.port || (target.protocol === 'https:' ? 443 : 80),
            method: 'GET',
            path: `${target.pathname}${target.search}`,
            headers: {
              host: target.host,
              authorization: authHeader,
              'if-none-match': meta.etag,
            },
            timeout: 5000,
          },
          (checkRes) => {
            if (checkRes.statusCode === 304) {
              checkRes.resume()
              serveCachedFileRange(clientReq, clientRes, binPath, meta)
              return
            }
            if (checkRes.statusCode === 401 || checkRes.statusCode === 403 || checkRes.statusCode === 404) {
              clientRes.writeHead(checkRes.statusCode, checkRes.headers)
              checkRes.pipe(clientRes)
              return
            }
            // ETag 已变更则失效旧缓存并直接透传新流
            checkRes.resume()
            fs.rmSync(binPath, { force: true })
            fs.rmSync(metaPath, { force: true })
            proxyToUpstream(clientReq, clientRes, upstreamBase)
          },
        )
        checkReq.on('error', () => proxyToUpstream(clientReq, clientRes, upstreamBase))
        checkReq.end()
        return
      }
    } catch {
      // fallback to proxy
    }
  }

  // 缓存未命中：透传本次请求，并在后台为下一次翻页/重开预热本地 SSD 缓存
  warmPreviewFileInBackground(target, authHeader, cacheKey, binPath, metaPath)
  proxyToUpstream(clientReq, clientRes, upstreamBase)
}

function serveStaticSpa(reqUrl: string, res: http.ServerResponse, distDir: string): void {
  const cleanPath = decodeURIComponent(reqUrl.split('?')[0] || '/')
  const resolvedRoot = path.resolve(distDir)
  let candidate = path.resolve(resolvedRoot, `.${cleanPath}`)
  if (!candidate.startsWith(resolvedRoot)) {
    res.writeHead(403)
    res.end('Forbidden')
    return
  }
  if (!fs.existsSync(candidate) || fs.statSync(candidate).isDirectory()) {
    candidate = path.join(resolvedRoot, 'index.html')
  }
  if (!fs.existsSync(candidate)) {
    res.writeHead(503, { 'Content-Type': 'text/plain; charset=utf-8' })
    res.end('Frontend dist not built yet. Run: npm --prefix frontend run build')
    return
  }
  const ext = path.extname(candidate).toLowerCase()
  const mime = MIME_MAP[ext] || 'application/octet-stream'
  const cacheControl = cleanPath.startsWith('/assets/')
    ? 'public, max-age=31536000, immutable'
    : 'no-cache'
  res.writeHead(200, {
    'Content-Type': mime,
    'Cache-Control': cacheControl,
    'X-Content-Type-Options': 'nosniff',
  })
  fs.createReadStream(candidate).pipe(res)
}
