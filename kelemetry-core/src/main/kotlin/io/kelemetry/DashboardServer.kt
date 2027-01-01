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
        val pairs = ex.requestURI.rawQuery.orEmpty()
            .split("&")
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else {
                    val k = pair.substring(0, idx).lowercase()
                    val v = java.net.URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
                    k to v
                }
            }
        val params = pairs.toMap()

        val rangeMs = parseRangeMs(params["range"] ?: "30d")
        val nowMs = System.currentTimeMillis()
        val sinceMs = params["sincems"]?.toLongOrNull() ?: (nowMs - rangeMs)
        val untilMs = params["untilms"]?.toLongOrNull() ?: Long.MAX_VALUE

        val types = params["type"]?.split(",")?.map { it.trim().uppercase() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        val statuses = params["status"]?.split(",")?.map { it.trim().uppercase() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        val traceFilter = params["traceid"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val sessionFilter = params["sessionid"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val minDurMs = params["mindurms"]?.toLongOrNull() ?: 0L
        val q = params["q"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val attrFilters = pairs
            .filter { it.first == "attr" }
            .mapNotNull { (_, v) ->
                val eq = v.indexOf('=')
                if (eq <= 0) null
                else v.substring(0, eq).trim().lowercase() to v.substring(eq + 1).trim().lowercase()
            }

        val sourceEvents = client.allRecentEvents(limit = 2000)
        val filtered = sourceEvents.filter { ev ->
            val okTime = ev.startMs in sinceMs..untilMs
            val okType = types.isEmpty() || ev.type.name in types
            val okStatus = statuses.isEmpty() || ev.status.name in statuses
            val okDur = ev.durationMs >= minDurMs
            val okTrace = traceFilter == null || ev.traceId.lowercase().contains(traceFilter)
            val okSession = sessionFilter == null ||
                ev.sessionId?.lowercase()?.contains(sessionFilter) == true ||
                ev.attributes["sessionId"]?.lowercase()?.contains(sessionFilter) == true ||
                ev.attributes["session_id"]?.lowercase()?.contains(sessionFilter) == true
            val okAttr = attrFilters.all { (k, v) ->
                ev.attributes.any { (ak, av) -> ak.lowercase() == k && av.lowercase().contains(v) }
            }
            val okQ = q == null ||
                ev.name.lowercase().contains(q) ||
                ev.type.name.lowercase().contains(q) ||
                ev.traceId.lowercase().contains(q) ||
                ev.sessionId?.lowercase()?.contains(q) == true ||
                ev.error?.lowercase()?.contains(q) == true ||
                ev.attributes.any { (ak, av) -> ak.lowercase().contains(q) || av.lowercase().contains(q) }
            okTime && okType && okStatus && okDur && okTrace && okSession && okAttr && okQ
        }

        sendText(ex, 200, "application/json; charset=utf-8", KelemetryJson.encodeToString(client.snapshot(filtered)))
    }

    private fun parseRangeMs(range: String): Long = when (range.lowercase()) {
        "15m" -> 15L * 60_000L
        "1h" -> 60L * 60_000L
        "6h" -> 6L * 3_600_000L
        "24h", "1d" -> 24L * 3_600_000L
        "7d" -> 7L * 86_400_000L
        "30d", "all" -> 30L * 86_400_000L
        else -> 30L * 86_400_000L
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
