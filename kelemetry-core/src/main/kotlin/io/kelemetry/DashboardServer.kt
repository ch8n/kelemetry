package io.kelemetry

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Embedded HTTP + SSE server for Kelemetry.
 *
 * Serves the built Compose Multiplatform Web (Wasm) dashboard from [staticDir]
 * when present (`dashboard-web/build/dist/wasmJs/productionExecutable`), or a
 * lightweight fallback HTML page if the Wasm bundle has not been compiled yet.
 *
 * API endpoints:
 *  - `GET  /api/events`  JSON snapshot (`stats` + `events`)
 *  - `GET  /api/stream`  Live Server-Sent Events stream of incoming [TraceEvent]s
 *  - `POST /api/events`  Ingest a [TraceEvent] JSON payload from any process
 *  - `POST /api/clear`   Clear the in-memory ring buffer
 */
class DashboardServer(
    private val client: KelemetryClient,
    val port: Int = 8787,
    private val host: String = "127.0.0.1",
    private val staticDir: File? = defaultWasmDistDir(),
) : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress(host, port), 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sseClients = CopyOnWriteArrayList<OutputStream>()

    val actualPort: Int get() = server.address.port
    val url: String get() = "http://$host:$actualPort"

    init {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/api/events") { ex ->
            when (ex.requestMethod.uppercase()) {
                "GET" -> handleGetEvents(ex)
                "POST" -> handlePostEvent(ex)
                "OPTIONS" -> sendCorsPreflight(ex)
                else -> sendText(ex, 405, "text/plain", "Method Not Allowed")
            }
        }
        server.createContext("/api/stream") { ex -> handleSseStream(ex) }
        server.createContext("/api/clear") { ex ->
            when (ex.requestMethod.uppercase()) {
                "POST" -> {
                    client.clear()
                    sendText(ex, 200, "application/json", """{"ok":true}""")
                }
                "OPTIONS" -> sendCorsPreflight(ex)
                else -> sendText(ex, 405, "text/plain", "Method Not Allowed")
            }
        }
        server.createContext("/") { ex -> handleStatic(ex) }
    }

    fun start(): DashboardServer {
        server.start()
        scope.launch {
            client.events.collect { event ->
                val payload = "data: ${KelemetryJson.encodeToString(event)}\n\n"
                    .toByteArray(StandardCharsets.UTF_8)
                sseClients.forEach { out ->
                    try {
                        synchronized(out) {
                            out.write(payload)
                            out.flush()
                        }
                    } catch (_: Exception) {
                        sseClients.remove(out)
                    }
                }
            }
        }
        return this
    }

    override fun close() {
        sseClients.forEach { runCatching { it.close() } }
        sseClients.clear()
        scope.cancel()
        server.stop(0)
    }

    private fun handleGetEvents(ex: HttpExchange) {
        val params = ex.requestURI.rawQuery.orEmpty()
            .split("&")
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else pair.substring(0, idx).lowercase() to java.net.URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
            }
            .toMap()
        val traceFilter = params["traceid"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val sessionFilter = params["sessionid"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val snap = client.snapshot()
        val result = if (traceFilter == null && sessionFilter == null) {
            snap
        } else {
            val filtered = snap.events.filter { ev ->
                val okTrace = traceFilter == null || ev.traceId.lowercase().contains(traceFilter)
                val okSession = sessionFilter == null ||
                    ev.sessionId?.lowercase()?.contains(sessionFilter) == true ||
                    ev.attributes["sessionId"]?.lowercase()?.contains(sessionFilter) == true ||
                    ev.attributes["session_id"]?.lowercase()?.contains(sessionFilter) == true
                okTrace && okSession
            }
            snap.copy(events = filtered)
        }
        sendText(ex, 200, "application/json; charset=utf-8", KelemetryJson.encodeToString(result))
    }

    private fun handlePostEvent(ex: HttpExchange) {
        val body = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
        try {
            val event = KelemetryJson.decodeFromString<TraceEvent>(body)
            client.log(event)
            sendText(ex, 202, "application/json", """{"accepted":true,"id":"${event.id}"}""")
        } catch (e: Exception) {
            sendText(ex, 400, "application/json", """{"error":"${e.message?.replace("\"", "'")}"}""")
        }
    }

    private fun handleSseStream(ex: HttpExchange) {
        val headers = ex.responseHeaders
        headers.set("Content-Type", "text/event-stream; charset=utf-8")
        headers.set("Cache-Control", "no-cache")
        headers.set("Connection", "keep-alive")
        headers.set("Access-Control-Allow-Origin", "*")
        ex.sendResponseHeaders(200, 0)

        val out = ex.responseBody
        try {
            synchronized(out) {
                out.write(": connected\n\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
            sseClients.add(out)
        } catch (_: Exception) {
            runCatching { out.close() }
        }
    }

    private fun handleStatic(ex: HttpExchange) {
        val reqPath = ex.requestURI.path.removePrefix("/").ifBlank { "index.html" }
        val dir = staticDir
        if (dir != null && dir.isDirectory) {
            val target = File(dir, reqPath).canonicalFile
            if (target.path.startsWith(dir.canonicalPath) && target.isFile) {
                val bytes = target.readBytes()
                ex.responseHeaders.set("Content-Type", mimeTypeFor(target.name))
                ex.responseHeaders.set("Access-Control-Allow-Origin", "*")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
                return
            }
        }
        if (reqPath == "index.html") {
            sendText(ex, 200, "text/html; charset=utf-8", FALLBACK_HTML)
        } else {
            sendText(ex, 404, "text/plain", "Not Found")
        }
    }

    private fun sendCorsPreflight(ex: HttpExchange) {
        ex.responseHeaders.set("Access-Control-Allow-Origin", "*")
        ex.responseHeaders.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        ex.responseHeaders.set("Access-Control-Allow-Headers", "Content-Type")
        ex.sendResponseHeaders(204, -1)
    }

    private fun sendText(ex: HttpExchange, code: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.set("Content-Type", contentType)
        ex.responseHeaders.set("Access-Control-Allow-Origin", "*")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun mimeTypeFor(name: String): String = when {
        name.endsWith(".html") -> "text/html; charset=utf-8"
        name.endsWith(".js") || name.endsWith(".mjs") -> "application/javascript; charset=utf-8"
        name.endsWith(".wasm") -> "application/wasm"
        name.endsWith(".css") -> "text/css; charset=utf-8"
        name.endsWith(".json") || name.endsWith(".map") -> "application/json; charset=utf-8"
        name.endsWith(".svg") -> "image/svg+xml"
        name.endsWith(".png") -> "image/png"
        else -> "application/octet-stream"
    }

    companion object {
        fun defaultWasmDistDir(): File? {
            val candidates = listOf(
                File("dashboard-web/build/dist/wasmJs/productionExecutable"),
                File("../dashboard-web/build/dist/wasmJs/productionExecutable"),
            )
            return candidates.firstOrNull { it.isDirectory && File(it, "index.html").isFile }
        }
    }
}

private val FALLBACK_HTML = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<title>Kelemetry Dashboard</title>
<style>
  body { background:#0E0E0D; color:#F2EFE9; font-family:ui-monospace,Menlo,monospace; padding:32px; line-height:1.6; }
  code { color:#7BA4D9; }
</style>
</head>
<body>
  <h2>Kelemetry Server is Live</h2>
  <p>The Compose Web (Wasm) dashboard bundle has not been built yet.</p>
  <p>Build it with: <code>gradle :dashboard-web:wasmJsBrowserDistribution</code></p>
  <p>API endpoints: <code>GET /api/events</code> · <code>GET /api/stream</code> · <code>POST /api/events</code></p>
</body>
</html>
""".trimIndent()
