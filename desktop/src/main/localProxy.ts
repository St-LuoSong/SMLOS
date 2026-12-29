import fs from 'node:fs'
import http from 'node:http'
import https from 'node:https'
import path from 'node:path'
import { URL } from 'node:url'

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
        message: `无法连接后端服务 (${upstreamBase})：${err.message}`,
      }),
    )
  })

  clientReq.pipe(proxyReq)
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
