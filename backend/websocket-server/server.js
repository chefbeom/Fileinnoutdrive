import http from 'node:http'
import https from 'node:https'

const HOST = process.env.HOST || '0.0.0.0'
const PORT = Number.parseInt(process.env.PORT || '1234', 10)
const BACKEND_PROTOCOL = String(process.env.BACKEND_PROTOCOL || 'http')
  .trim()
  .toLowerCase()
  .startsWith('https')
  ? 'https:'
  : 'http:'

const findKubernetesServiceEnv = (suffix) =>
  Object.entries(process.env).find(
    ([name, value]) => name.endsWith(suffix) && String(value || '').trim(),
  )?.[1]

const resolveBackendHost = () =>
  String(
    process.env.BACKEND_HOST ||
    findKubernetesServiceEnv('_BACKEND_SERVICE_HOST') ||
    'backend-app',
  ).trim()

const resolveBackendPort = () => {
  const explicitPort = Number.parseInt(String(process.env.BACKEND_PORT || '').trim(), 10)
  if (Number.isFinite(explicitPort) && explicitPort > 0) {
    return explicitPort
  }

  const servicePort = Number.parseInt(
    String(findKubernetesServiceEnv('_BACKEND_SERVICE_PORT') || '').trim(),
    10,
  )
  if (Number.isFinite(servicePort) && servicePort > 0) {
    return servicePort
  }

  return 8080
}

const BACKEND_HOST = resolveBackendHost()
const BACKEND_PORT = resolveBackendPort()
const BACKEND_UPSTREAM = `${BACKEND_HOST}:${BACKEND_PORT}`
const BACKEND_CLIENT = BACKEND_PROTOCOL === 'https:' ? https : http

const isRealtimeProxyPath = (pathname) =>
  pathname.startsWith('/api/sse') || pathname.startsWith('/api/ws-stomp')

// Backend app is mounted under the /api context path, so keep the original path intact
// when proxying realtime HTTP and websocket upgrade traffic.
const rewriteProxyPath = (pathname, search = '') => `${pathname}${search}`

const HOP_BY_HOP_HEADERS = new Set([
  'connection',
  'keep-alive',
  'proxy-authenticate',
  'proxy-authorization',
  'te',
  'trailers',
  'transfer-encoding',
  'upgrade',
])

const sanitizeHeaders = (headers) =>
  Object.fromEntries(
    Object.entries(headers || {}).filter(([name]) => !HOP_BY_HOP_HEADERS.has(name.toLowerCase())),
  )

const buildUpgradeResponseHeaders = (headers, req) => {
  const responseHeaders = sanitizeHeaders(headers)
  // WebSocket handshakes still need Upgrade/Connection on the 101 response,
  // even though we strip hop-by-hop headers for normal HTTP proxying.
  responseHeaders.connection = headers?.connection || 'Upgrade'
  responseHeaders.upgrade = headers?.upgrade || req?.headers?.upgrade || 'websocket'
  return responseHeaders
}

const appendForwardedFor = (existingValue, remoteAddress) => {
  if (!remoteAddress) {
    return existingValue
  }

  if (!existingValue) {
    return remoteAddress
  }

  return `${existingValue}, ${remoteAddress}`
}

const buildProxyHeaders = (req, { upgrade = false } = {}) => {
  const headers = { ...req.headers }
  headers.host = BACKEND_UPSTREAM
  headers['x-forwarded-host'] = req.headers.host || BACKEND_UPSTREAM
  headers['x-forwarded-proto'] = req.headers['x-forwarded-proto'] || 'http'
  headers['x-forwarded-for'] = appendForwardedFor(
    req.headers['x-forwarded-for'],
    req.socket?.remoteAddress,
  )

  if (upgrade) {
    headers.connection = 'Upgrade'
  } else {
    delete headers.connection
    delete headers.upgrade
  }

  return headers
}

const proxyHttpRequest = (req, res, upstreamPath) => {
  let clientClosed = false

  const proxyReq = BACKEND_CLIENT.request(
    {
      hostname: BACKEND_HOST,
      port: BACKEND_PORT,
      method: req.method,
      path: upstreamPath,
      headers: buildProxyHeaders(req),
    },
    (proxyRes) => {
      res.writeHead(proxyRes.statusCode || 502, sanitizeHeaders(proxyRes.headers))
      proxyRes.pipe(res)
    },
  )

  const handleClientClose = () => {
    clientClosed = true
    proxyReq.destroy()
  }

  proxyReq.on('error', (error) => {
    if (
      clientClosed ||
      req.destroyed ||
      res.destroyed ||
      res.writableEnded ||
      (error?.code === 'ECONNRESET' && upstreamPath.startsWith('/api/sse'))
    ) {
      return
    }
    console.error('[REALTIME] HTTP proxy failed', error)
    if (!res.headersSent) {
      res.writeHead(502, { 'Content-Type': 'text/plain; charset=utf-8' })
    }
    res.end('Realtime proxy upstream unavailable')
  })

  req.on('aborted', handleClientClose)
  res.on('close', handleClientClose)

  req.pipe(proxyReq)
}

const proxyUpgradeRequest = (req, socket, head, upstreamPath) => {
  const proxyReq = BACKEND_CLIENT.request(
    {
      hostname: BACKEND_HOST,
      port: BACKEND_PORT,
      method: req.method,
      path: upstreamPath,
      headers: buildProxyHeaders(req, { upgrade: true }),
    },
  )

  proxyReq.on('upgrade', (proxyRes, proxySocket, proxyHead) => {
    const statusLine = `HTTP/1.1 ${proxyRes.statusCode || 101} ${proxyRes.statusMessage || 'Switching Protocols'}`
    const headerLines = Object.entries(buildUpgradeResponseHeaders(proxyRes.headers, req)).flatMap(
      ([name, value]) =>
        Array.isArray(value) ? value.map((item) => `${name}: ${item}`) : `${name}: ${value}`,
    )

    socket.write(`${statusLine}\r\n${headerLines.join('\r\n')}\r\n\r\n`)

    if (proxyHead && proxyHead.length > 0) {
      socket.write(proxyHead)
    }

    if (head && head.length > 0) {
      proxySocket.write(head)
    }

    proxySocket.pipe(socket).pipe(proxySocket)
  })

  proxyReq.on('response', (proxyRes) => {
    console.error('[REALTIME] expected websocket upgrade but received HTTP response', proxyRes.statusCode)
    socket.destroy()
  })

  proxyReq.on('error', (error) => {
    console.error('[REALTIME] websocket proxy failed', error)
    socket.destroy()
  })

  proxyReq.end()
}

const server = http.createServer((req, res) => {
  const requestUrl = new URL(req.url || '/', 'http://localhost')

  if (requestUrl.pathname === '/livez' || requestUrl.pathname.endsWith('/livez')) {
    res.writeHead(200, { 'Content-Type': 'text/plain' })
    res.end('ok')
    return
  }

  if (requestUrl.pathname === '/readyz' || requestUrl.pathname.endsWith('/readyz')) {
    res.writeHead(200, { 'Content-Type': 'text/plain' })
    res.end('ready')
    return
  }

  if (requestUrl.pathname === '/statusz' || requestUrl.pathname.endsWith('/statusz')) {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' })
    res.end(
      JSON.stringify({
        status: 'ok',
        mode: 'realtime-proxy',
        workspaceRealtimeRemoved: true,
      }),
    )
    return
  }

  if (isRealtimeProxyPath(requestUrl.pathname)) {
    proxyHttpRequest(req, res, rewriteProxyPath(requestUrl.pathname, requestUrl.search))
    return
  }

  res.writeHead(200, { 'Content-Type': 'text/plain' })
  res.end('WaffleBear realtime gateway')
})

server.on('upgrade', (request, socket, head) => {
  const requestUrl = new URL(request.url || '/', 'http://localhost')

  if (requestUrl.pathname.startsWith('/api/ws-stomp')) {
    proxyUpgradeRequest(request, socket, head, rewriteProxyPath(requestUrl.pathname, requestUrl.search))
    return
  }

  socket.write(
    'HTTP/1.1 410 Gone\r\nConnection: close\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nWorkspace realtime collaboration has been removed',
  )
  socket.destroy()
})

console.log(`[REALTIME] backend upstream ${BACKEND_UPSTREAM}`)
server.listen(PORT, HOST, () => {
  console.log(`WaffleBear realtime gateway listening on ${HOST}:${PORT}`)
})
