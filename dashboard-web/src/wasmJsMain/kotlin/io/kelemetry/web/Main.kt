package io.kelemetry.web

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.CanvasBasedWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.random.Random

// Warm Obsidian Monograph + Bento Design Tokens (WCAG >= 4.5:1)
private val Obsidian950 = Color(0xFF0B0B0A)
private val Obsidian900 = Color(0xFF141413)
private val Obsidian850 = Color(0xFF1A1B1F)
private val Graphite800 = Color(0xFF22252C)
private val Bone100 = Color(0xFFF4F1EB)
private val Bone300 = Color(0xFFC2BDB3)
private val Bone500 = Color(0xFF948F86)
private val Rule800 = Color(0xFF282723)
private val Rule700 = Color(0xFF3A3832)
private val Steel400 = Color(0xFF7BA4D9)
private val SteelSoft = Color(0xFF1C2736)
private val Sage400 = Color(0xFF7FB38A)
private val SageSoft = Color(0xFF18281C)
private val Amber400 = Color(0xFFD4A359)
private val AmberSoft = Color(0xFF2B2214)
private val Coral400 = Color(0xFFE07A6A)
private val CoralSoft = Color(0xFF2D1816)

private val BentoShape = RoundedCornerShape(10.dp)
private val PillShape = RoundedCornerShape(6.dp)
private val Mono = FontFamily.Monospace

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private enum class NavTab(val label: String) {
    OVERVIEW("Overview"),
    TRACES("Traces"),
    SETTINGS("Settings & Playground"),
}

private val ALL_TYPES = listOf(
    "AGENT_STEP", "LLM_CALL", "HTTP_REQUEST", "TOOL_CALL", "STREAM_CHUNK", "ERROR", "CUSTOM",
)
private val ALL_STATUSES = listOf("OK", "ERROR", "CANCELLED")
private val TIME_RANGES = listOf("15m", "1h", "6h", "24h", "7d", "30d")

/**
 * Parses a Grafana-style space-separated query string supporting:
 *   key=value   (matches attributes[key] or top-level fields)
 *   trace=abc   (matches traceId/spanId)
 *   session=xyz (matches sessionId/attributes.sessionId)
 *   dur>=200    (minimum duration ms; also supports dur>200)
 *   status=ERR  / type=LLM_CALL
 *   plain text  (matches name, error, traceId, sessionId, attributes)
 */
private fun matchesGrafanaQuery(ev: WebTraceEvent, rawQuery: String): Boolean {
    val tokens = rawQuery.trim().split(" ").filter { it.isNotBlank() }
    if (tokens.isEmpty()) return true
    return tokens.all { tok ->
        val t = tok.lowercase()
        when {
            t.startsWith("dur>=") -> {
                val min = t.removePrefix("dur>=").toLongOrNull() ?: return@all true
                ev.durationMs >= min
            }
            t.startsWith("dur>") -> {
                val min = t.removePrefix("dur>").toLongOrNull() ?: return@all true
                ev.durationMs > min
            }
            t.contains("=") -> {
                val idx = t.indexOf('=')
                val k = t.substring(0, idx).trim()
                val v = t.substring(idx + 1).trim()
                when (k) {
                    "trace", "traceid", "trace-id" -> ev.traceId.lowercase().contains(v) || ev.spanId.lowercase().contains(v)
                    "session", "sessionid", "session-id" ->
                        ev.sessionId?.lowercase()?.contains(v) == true ||
                            ev.attributes["sessionId"]?.lowercase()?.contains(v) == true ||
                            ev.attributes["session_id"]?.lowercase()?.contains(v) == true
                    "type" -> ev.type.lowercase().contains(v)
                    "status" -> ev.status.lowercase().contains(v)
                    "level" -> ev.level.lowercase().contains(v)
                    "name" -> ev.name.lowercase().contains(v)
                    "error" -> ev.error?.lowercase()?.contains(v) == true
                    else -> ev.attributes.any { (ak, av) -> ak.lowercase() == k && av.lowercase().contains(v) }
                }
            }
            else -> ev.name.lowercase().contains(t) ||
                ev.type.lowercase().contains(t) ||
                ev.status.lowercase().contains(t) ||
                ev.traceId.lowercase().contains(t) ||
                ev.sessionId?.lowercase()?.contains(t) == true ||
                ev.error?.lowercase()?.contains(t) == true ||
                ev.attributes.any { (ak, av) -> ak.lowercase().contains(t) || av.lowercase().contains(t) }
        }
    }
}

@Serializable
data class WebTraceEvent(
    val id: String = "",
    val traceId: String = "",
    val sessionId: String? = null,
    val spanId: String = "",
    val parentSpanId: String? = null,
    val type: String = "CUSTOM",
    val name: String = "",
    val level: String = "INFO",
    val status: String = "OK",
    val startMs: Long = 0,
    val durationMs: Long = 0,
    val attributes: Map<String, String> = emptyMap(),
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val costUsd: Double = 0.0,
    val error: String? = null,
)

@Serializable
data class WebStatsSummary(
    val totalEvents: Int = 0,
    val errorCount: Int = 0,
    val errorRatePct: Double = 0.0,
    val avgDurationMs: Double = 0.0,
    val p95DurationMs: Long = 0,
    val totalPromptTokens: Int = 0,
    val totalCompletionTokens: Int = 0,
    val totalCostUsd: Double = 0.0,
    val activeTraces: Int = 0,
    val byType: Map<String, Int> = emptyMap(),
)

@Serializable
data class WebEventsSnapshot(
    val stats: WebStatsSummary = WebStatsSummary(),
    val events: List<WebTraceEvent> = emptyList(),
)

private fun fetchText(url: String, method: String = "GET", onResult: (String?) -> Unit): Unit = js(
    """
    {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 4000);
      fetch(url, { method: method, signal: ctrl.signal })
        .then(r => r.ok ? r.text() : null)
        .then(t => { clearTimeout(timer); onResult(t); })
        .catch(() => { clearTimeout(timer); onResult(null); });
    }
    """
)

private fun postJson(url: String, body: String, onResult: (Int) -> Unit): Unit = js(
    """
    {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 4000);
      fetch(url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: body,
        signal: ctrl.signal
      })
        .then(r => { clearTimeout(timer); onResult(r.status); })
        .catch(() => { clearTimeout(timer); onResult(0); });
    }
    """
)

private fun nowMsDouble(): Double = js("Date.now()")
private fun nowMs(): Long = nowMsDouble().toLong()

private fun randomHex(len: Int): String = buildString {
    val chars = "0123456789abcdef"
    repeat(len) { append(chars[Random.nextInt(chars.length)]) }
}

private fun formatUsd(v: Double): String {
    val scaled = (v * 10000).toInt()
    val whole = scaled / 10000
    val frac = (scaled % 10000).toString().padStart(4, '0')
    return "$$whole.$frac"
}

private fun statusColor(status: String): Color = when (status) {
    "ERROR" -> Coral400
    "CANCELLED" -> Amber400
    else -> Sage400
}

private fun statusBg(status: String): Color = when (status) {
    "ERROR" -> CoralSoft
    "CANCELLED" -> AmberSoft
    else -> SageSoft
}

private fun typeColor(type: String): Color = when (type) {
    "LLM_CALL" -> Steel400
    "HTTP_REQUEST" -> Sage400
    "TOOL_CALL" -> Amber400
    "ERROR" -> Coral400
    "AGENT_STEP" -> Bone100
    else -> Bone300
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    CanvasBasedWindow(title = "Kelemetry", canvasElementId = "ComposeTarget") {
        MaterialTheme(
            colorScheme = darkColorScheme(
                background = Obsidian950,
                surface = Obsidian900,
                primary = Steel400,
                onBackground = Bone100,
                onSurface = Bone100,
            )
        ) {
            KelemetryDashboardApp()
        }
    }
}

@Composable
fun KelemetryDashboardApp() {
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf(NavTab.OVERVIEW) }
    var snapshot by remember { mutableStateOf(WebEventsSnapshot()) }
    var connected by remember { mutableStateOf(false) }
    var refreshMs by remember { mutableIntStateOf(1500) }
    var timeRange by remember { mutableStateOf("30d") }
    var query by remember { mutableStateOf("") }
    var idQuery by remember { mutableStateOf("") }
    var selectedTypes by remember { mutableStateOf(setOf<String>()) }
    var selectedStatuses by remember { mutableStateOf(setOf<String>()) }
    var selectedProps by remember { mutableStateOf(setOf<String>()) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var feedbackBanner by remember { mutableStateOf<String?>(null) }
    var refreshInFlight by remember { mutableStateOf(false) }
    var isEmitting by remember { mutableStateOf(false) }

    fun refresh(rangeOverride: String = timeRange) {
        if (refreshInFlight) return
        refreshInFlight = true
        fetchText("/api/events?range=$rangeOverride") { body ->
            refreshInFlight = false
            if (body != null) {
                runCatching { json.decodeFromString<WebEventsSnapshot>(body) }
                    .onSuccess {
                        snapshot = it
                        connected = true
                    }
            } else {
                connected = false
            }
        }
    }

    fun emitBatch(eventsToSend: List<WebTraceEvent>, label: String) {
        if (isEmitting || eventsToSend.isEmpty()) return
        isEmitting = true
        feedbackBanner = "Sending ${eventsToSend.size} event(s)…"

        fun sendNext(index: Int, okCount: Int, lastCode: Int) {
            if (index >= eventsToSend.size) {
                isEmitting = false
                feedbackBanner = if (okCount == eventsToSend.size) {
                    "Emitted $okCount × '$label' (HTTP $lastCode)"
                } else {
                    "Emitted $okCount/${eventsToSend.size} for '$label' (last HTTP $lastCode)"
                }
                refresh()
                return
            }
            val body = json.encodeToString(eventsToSend[index])
            postJson("/api/events", body) { code ->
                val nextOk = if (code in 200..299) okCount + 1 else okCount
                sendNext(index + 1, nextOk, code)
            }
        }
        sendNext(0, 0, 0)
    }

    fun emitEvent(event: WebTraceEvent, label: String = event.name) {
        emitBatch(listOf(event), label)
    }

    fun clearAll() {
        fetchText("/api/clear", method = "POST") { res ->
            feedbackBanner = if (res != null) "Buffer cleared (HTTP 200)" else "Clear failed"
            expandedId = null
            refresh()
        }
    }

    LaunchedEffect(refreshMs, timeRange) {
        refresh(timeRange)
        if (refreshMs > 0) {
            while (true) {
                delay(refreshMs.toLong())
                refresh(timeRange)
            }
        }
    }

    val availableProps = remember(snapshot.events) {
        snapshot.events
            .flatMap { ev -> ev.attributes.entries.map { (k, v) -> "$k=$v" } }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(12)
            .map { it.key to it.value }
    }

    val filtered = remember(snapshot.events, query, idQuery, selectedTypes, selectedStatuses, selectedProps) {
        val iq = idQuery.trim().lowercase()
        snapshot.events.filter { ev ->
            val okType = selectedTypes.isEmpty() || ev.type in selectedTypes
            val okStatus = selectedStatuses.isEmpty() || ev.status in selectedStatuses
            val okId = iq.isEmpty() ||
                ev.traceId.lowercase().contains(iq) ||
                ev.spanId.lowercase().contains(iq) ||
                ev.sessionId?.lowercase()?.contains(iq) == true ||
                ev.attributes["sessionId"]?.lowercase()?.contains(iq) == true ||
                ev.attributes["session_id"]?.lowercase()?.contains(iq) == true
            val okProps = selectedProps.all { prop ->
                val idx = prop.indexOf('=')
                if (idx <= 0) true
                else {
                    val k = prop.substring(0, idx)
                    val v = prop.substring(idx + 1)
                    ev.attributes[k] == v
                }
            }
            val okQuery = matchesGrafanaQuery(ev, query)
            okType && okStatus && okId && okProps && okQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Obsidian950)
            .padding(horizontal = 24.dp, vertical = 18.dp),
    ) {
        // Top Navigation Bar
        TopBar(
            activeTab = activeTab,
            onTab = { activeTab = it },
            connected = connected,
            refreshMs = refreshMs,
            timeRange = timeRange,
            onTimeRange = { timeRange = it },
            onRefresh = { refresh() },
            onClear = { clearAll() },
        )

        if (feedbackBanner != null) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SteelSoft, PillShape)
                    .border(1.dp, Steel400.copy(alpha = 0.45f), PillShape)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(feedbackBanner ?: "", color = Bone100, fontSize = 11.5.sp, fontFamily = Mono)
                Text(
                    "DISMISS",
                    color = Steel400,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = Mono,
                    modifier = Modifier.clickable { feedbackBanner = null },
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        when (activeTab) {
            NavTab.OVERVIEW -> OverviewBento(
                snapshot = snapshot,
                expandedId = expandedId,
                onToggleExpand = { id -> expandedId = if (expandedId == id) null else id },
                onSelectType = { t ->
                    selectedTypes = setOf(t)
                    activeTab = NavTab.TRACES
                },
                onOpenPlayground = { activeTab = NavTab.SETTINGS },
            )
            NavTab.TRACES -> TracesExplorer(
                events = filtered,
                timeRange = timeRange,
                query = query,
                onQuery = { query = it },
                idQuery = idQuery,
                onIdQuery = { idQuery = it },
                selectedTypes = selectedTypes,
                onToggleType = { t ->
                    selectedTypes = if (t in selectedTypes) selectedTypes - t else selectedTypes + t
                },
                selectedStatuses = selectedStatuses,
                onToggleStatus = { st ->
                    selectedStatuses = if (st in selectedStatuses) selectedStatuses - st else selectedStatuses + st
                },
                availableProps = availableProps,
                selectedProps = selectedProps,
                onToggleProp = { prop ->
                    selectedProps = if (prop in selectedProps) selectedProps - prop else selectedProps + prop
                },
                onClearAll = {
                    query = ""
                    idQuery = ""
                    selectedTypes = emptySet()
                    selectedStatuses = emptySet()
                    selectedProps = emptySet()
                },
                expandedId = expandedId,
                onToggleExpand = { id -> expandedId = if (expandedId == id) null else id },
            )
            NavTab.SETTINGS -> SettingsAndPlayground(
                refreshMs = refreshMs,
                onRefreshMs = { refreshMs = it },
                connected = connected,
                totalEvents = snapshot.stats.totalEvents,
                onEmitEvent = { ev, lbl -> emitEvent(ev, lbl) },
                onSimulateAgentTrace = {
                    val tid = randomHex(16)
                    val rootId = randomHex(10)
                    emitBatch(
                        listOf(
                            WebTraceEvent(
                                id = randomHex(12), traceId = tid, spanId = rootId,
                                sessionId = "sess-playground",
                                type = "AGENT_STEP", name = "agent.run:playground_query",
                                status = "OK", startMs = nowMs(), durationMs = 1180,
                                attributes = mapOf("source" to "playground"),
                            ),
                            WebTraceEvent(
                                id = randomHex(12), traceId = tid, spanId = randomHex(10), parentSpanId = rootId,
                                sessionId = "sess-playground",
                                type = "HTTP_REQUEST", name = "POST /v1/chat/completions",
                                status = "OK", startMs = nowMs(), durationMs = 195,
                                attributes = mapOf("status" to "200", "stream" to "sse"),
                            ),
                            WebTraceEvent(
                                id = randomHex(12), traceId = tid, spanId = randomHex(10), parentSpanId = rootId,
                                sessionId = "sess-playground",
                                type = "LLM_CALL", name = "llm:gpt-4o-mini",
                                status = "OK", startMs = nowMs(), durationMs = 890,
                                promptTokens = 310, completionTokens = 148, costUsd = 0.0009,
                                attributes = mapOf("model" to "gpt-4o-mini", "source" to "playground"),
                            ),
                            WebTraceEvent(
                                id = randomHex(12), traceId = tid, spanId = randomHex(10), parentSpanId = rootId,
                                sessionId = "sess-playground",
                                type = "TOOL_CALL", name = "tool:search_index",
                                status = "OK", startMs = nowMs(), durationMs = 42,
                                attributes = mapOf("hits" to "5"),
                            ),
                        ),
                        "agent trace",
                    )
                },
                onSimulateRateLimit = {
                    val tid = randomHex(16)
                    emitEvent(
                        WebTraceEvent(
                            id = randomHex(12), traceId = tid, spanId = randomHex(10),
                            sessionId = "sess-playground",
                            type = "LLM_CALL", name = "llm:gpt-4o-mini",
                            level = "ERROR", status = "ERROR", startMs = nowMs(), durationMs = 118,
                            promptTokens = 240, completionTokens = 0,
                            error = "HTTP 429: Retry-After=2s",
                            attributes = mapOf("source" to "playground"),
                        ),
                        "429 error",
                    )
                },
                onBurst = {
                    val tid = randomHex(16)
                    val batch = (0 until 10).map { idx ->
                        val isErr = idx == 4 || idx == 8
                        val typ = ALL_TYPES[idx % 5]
                        WebTraceEvent(
                            id = randomHex(12), traceId = tid, spanId = randomHex(10),
                            sessionId = "sess-burst",
                            type = typ, name = "burst:$typ #$idx",
                            level = if (isErr) "ERROR" else "INFO",
                            status = if (isErr) "ERROR" else "OK",
                            startMs = nowMs(),
                            durationMs = Random.nextLong(25, 950),
                            promptTokens = if (typ == "LLM_CALL") Random.nextInt(80, 420) else 0,
                            completionTokens = if (typ == "LLM_CALL") Random.nextInt(40, 260) else 0,
                            costUsd = if (typ == "LLM_CALL") Random.nextDouble(0.0002, 0.0025) else 0.0,
                            error = if (isErr) "Simulated timeout on burst #$idx" else null,
                            attributes = mapOf("batch" to "burst-10"),
                        )
                    }
                    emitBatch(batch, "burst-10")
                },
                onClear = { clearAll() },
            )
        }
    }
}

@Composable
private fun TopBar(
    activeTab: NavTab,
    onTab: (NavTab) -> Unit,
    connected: Boolean,
    refreshMs: Int,
    timeRange: String,
    onTimeRange: (String) -> Unit,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Text("KELEMETRY", color = Bone100, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
                Text("AI TELEMETRY · COMPOSE WASM", color = Steel400, fontSize = 9.5.sp, fontFamily = Mono)
            }
            Row(
                modifier = Modifier
                    .background(Obsidian900, PillShape)
                    .border(1.dp, Rule800, PillShape)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                NavTab.entries.forEach { tab ->
                    val selected = tab == activeTab
                    Text(
                        tab.label,
                        color = if (selected) Obsidian950 else Bone300,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        fontFamily = Mono,
                        modifier = Modifier
                            .background(if (selected) Steel400 else Color.Transparent, RoundedCornerShape(4.dp))
                            .clickable { onTab(tab) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .background(Obsidian900, PillShape)
                    .border(1.dp, Rule800, PillShape)
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TIME_RANGES.forEach { rng ->
                    val active = rng == timeRange
                    Text(
                        rng,
                        color = if (active) Obsidian950 else Bone300,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        fontFamily = Mono,
                        modifier = Modifier
                            .background(if (active) Amber400 else Color.Transparent, RoundedCornerShape(4.dp))
                            .clickable { onTimeRange(rng) }
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }
            }
            SmallActionBtn("Refresh", Bone300, onRefresh)
            SmallActionBtn("Clear", Coral400, onClear)
            Row(
                modifier = Modifier
                    .background(if (connected) SageSoft else AmberSoft, PillShape)
                    .border(1.dp, if (connected) Sage400.copy(alpha = 0.5f) else Amber400.copy(alpha = 0.5f), PillShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (connected) Sage400 else Amber400))
                Spacer(Modifier.width(7.dp))
                val label = when {
                    !connected -> "OFFLINE"
                    refreshMs == 0 -> "PAUSED"
                    else -> "LIVE ${refreshMs}ms"
                }
                Text(label, color = if (connected) Sage400 else Amber400, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
            }
        }
    }
}

@Composable
private fun OverviewBento(
    snapshot: WebEventsSnapshot,
    expandedId: String?,
    onToggleExpand: (String) -> Unit,
    onSelectType: (String) -> Unit,
    onOpenPlayground: () -> Unit,
) {
    val s = snapshot.stats
    val okCount = snapshot.events.count { it.status == "OK" }
    val cancelCount = snapshot.events.count { it.status == "CANCELLED" }
    val errCount = s.errorCount
    val total = s.totalEvents.coerceAtLeast(1)

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Bento Row 1: Hero Health (2x) | Latency + Sparkline (1x) | Tokens & Cost (1x)
        Row(modifier = Modifier.fillMaxWidth().height(158.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            // Hero Card: Total Actions + Health Ratio Bar
            BentoCard(modifier = Modifier.weight(2f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    Column {
                        Text("SYSTEM TELEMETRY", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(s.totalEvents.toString(), color = Bone100, fontSize = 36.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
                            Text("actions across ${s.activeTraces} traces", color = Bone500, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.padding(bottom = 6.dp))
                        }
                    }
                    SmallActionBtn("Open Playground ->", Steel400, onOpenPlayground)
                }
                Spacer(Modifier.weight(1f))
                // Proportional stacked health bar
                Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(Obsidian950)) {
                    if (okCount > 0) Box(Modifier.weight(okCount.toFloat()).fillMaxHeight().background(Sage400))
                    if (cancelCount > 0) Box(Modifier.weight(cancelCount.toFloat()).fillMaxHeight().background(Amber400))
                    if (errCount > 0) Box(Modifier.weight(errCount.toFloat()).fillMaxHeight().background(Coral400))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    LegendDot("OK $okCount", Sage400)
                    LegendDot("ERR $errCount (${s.errorRatePct}%)", Coral400)
                    LegendDot("CANCEL $cancelCount", Amber400)
                }
            }

            // Latency Card + Bar Sparkline
            BentoCard(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("LATENCY", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                    Text("p95 ${s.p95DurationMs}ms", color = Amber400, fontSize = 10.sp, fontFamily = Mono)
                }
                Spacer(Modifier.height(6.dp))
                Text("${s.avgDurationMs}ms", color = Bone100, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
                Spacer(Modifier.weight(1f))
                // Mini latency sparkline bars (last 18 events)
                val recent = snapshot.events.take(18).reversed()
                val maxDur = (recent.maxOfOrNull { it.durationMs } ?: 1L).coerceAtLeast(1L)
                Row(
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    recent.forEach { ev ->
                        val frac = (ev.durationMs.toFloat() / maxDur.toFloat()).coerceIn(0.12f, 1f)
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(frac)
                                .background(statusColor(ev.status), RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                        )
                    }
                }
            }

            // Tokens & Cost Card
            BentoCard(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Text("TOKENS & COST", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                Spacer(Modifier.height(6.dp))
                Text(formatUsd(s.totalCostUsd), color = Bone100, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
                Spacer(Modifier.weight(1f))
                val totalTok = (s.totalPromptTokens + s.totalCompletionTokens).coerceAtLeast(1)
                Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Obsidian950)) {
                    if (s.totalPromptTokens > 0) Box(Modifier.weight(s.totalPromptTokens.toFloat()).fillMaxHeight().background(Steel400))
                    if (s.totalCompletionTokens > 0) Box(Modifier.weight(s.totalCompletionTokens.toFloat()).fillMaxHeight().background(Sage400))
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "${s.totalPromptTokens + s.totalCompletionTokens} tok  (${s.totalPromptTokens} in / ${s.totalCompletionTokens} out)",
                    color = Bone500,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                )
            }
        }

        // Bento Row 2: Type Breakdown (1x) | Live Event Stream (2x)
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BentoCard(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Text("BY EVENT TYPE", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                Text("Click any type to filter traces", color = Bone500.copy(alpha = 0.7f), fontSize = 10.sp, fontFamily = Mono)
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    val entries = s.byType.entries.sortedByDescending { it.value }
                    if (entries.isEmpty()) {
                        Text("No events yet", color = Bone500, fontSize = 11.5.sp, fontFamily = Mono)
                    }
                    entries.forEach { (typ, count) ->
                        val frac = (count.toFloat() / total.toFloat()).coerceIn(0.05f, 1f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectType(typ) }
                                .padding(vertical = 2.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(typ, color = typeColor(typ), fontSize = 11.sp, fontFamily = Mono)
                                Text(count.toString(), color = Bone300, fontSize = 11.sp, fontFamily = Mono)
                            }
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.fillMaxWidth().height(6.dp).background(Obsidian950, RoundedCornerShape(3.dp))) {
                                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(typeColor(typ), RoundedCornerShape(3.dp)))
                            }
                        }
                    }
                }
            }

            BentoCard(modifier = Modifier.weight(2f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("RECENT ACTIONS & SPANS", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                    Text("${snapshot.events.size} buffered", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                }
                Spacer(Modifier.height(10.dp))
                EventList(snapshot.events.take(40), expandedId, onToggleExpand)
            }
        }
    }
}

@Composable
private fun TracesExplorer(
    events: List<WebTraceEvent>,
    timeRange: String,
    query: String,
    onQuery: (String) -> Unit,
    idQuery: String,
    onIdQuery: (String) -> Unit,
    selectedTypes: Set<String>,
    onToggleType: (String) -> Unit,
    selectedStatuses: Set<String>,
    onToggleStatus: (String) -> Unit,
    availableProps: List<Pair<String, Int>>,
    selectedProps: Set<String>,
    onToggleProp: (String) -> Unit,
    onClearAll: () -> Unit,
    expandedId: String?,
    onToggleExpand: (String) -> Unit,
) {
    val hasFilters = query.isNotBlank() || idQuery.isNotBlank() ||
        selectedTypes.isNotEmpty() || selectedStatuses.isNotEmpty() || selectedProps.isNotEmpty()

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BentoCard(modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQuery,
                    placeholder = { Text("Query: e.g. model=gpt-4o-mini dur>=200 status=ERROR", color = Bone500, fontFamily = Mono, fontSize = 11.5.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Steel400,
                        unfocusedBorderColor = Rule700,
                        focusedTextColor = Bone100,
                        unfocusedTextColor = Bone100,
                    ),
                    modifier = Modifier.weight(1.45f),
                )
                OutlinedTextField(
                    value = idQuery,
                    onValueChange = onIdQuery,
                    placeholder = { Text("trace-id / session-id…", color = Bone500, fontFamily = Mono, fontSize = 11.5.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Amber400,
                        unfocusedBorderColor = Rule700,
                        focusedTextColor = Bone100,
                        unfocusedTextColor = Bone100,
                    ),
                    modifier = Modifier.weight(0.95f),
                )
                if (hasFilters) {
                    SmallActionBtn("Clear Filters", Coral400, onClearAll)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("STATUS:", color = Bone500, fontSize = 9.5.sp, fontFamily = Mono)
                ALL_STATUSES.forEach { st ->
                    FilterChip(st, st in selectedStatuses, statusColor(st)) { onToggleStatus(st) }
                }
                Spacer(Modifier.width(10.dp))
                Text("TYPE:", color = Bone500, fontSize = 9.5.sp, fontFamily = Mono)
                ALL_TYPES.forEach { typ ->
                    FilterChip(typ, typ in selectedTypes, typeColor(typ)) { onToggleType(typ) }
                }
            }
            if (availableProps.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("PROPS:", color = Bone500, fontSize = 9.5.sp, fontFamily = Mono)
                    availableProps.forEach { (prop, cnt) ->
                        FilterChip("$prop ($cnt)", prop in selectedProps, Steel400) { onToggleProp(prop) }
                    }
                }
            }
        }

        BentoCard(modifier = Modifier.fillMaxWidth().weight(1f)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("MATCHING EVENTS (${events.size}) · WINDOW $timeRange", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                Text("Multi-filter AND · combine type, status, props & dur>=ms", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
            }
            Spacer(Modifier.height(10.dp))
            EventList(events, expandedId, onToggleExpand)
        }
    }
}

@Composable
private fun SettingsAndPlayground(
    refreshMs: Int,
    onRefreshMs: (Int) -> Unit,
    connected: Boolean,
    totalEvents: Int,
    onEmitEvent: (WebTraceEvent, String) -> Unit,
    onSimulateAgentTrace: () -> Unit,
    onSimulateRateLimit: () -> Unit,
    onBurst: () -> Unit,
    onClear: () -> Unit,
) {
    var name by remember { mutableStateOf("llm:gpt-4o-mini") }
    var traceId by remember { mutableStateOf(randomHex(16)) }
    var sessionId by remember { mutableStateOf("sess-${randomHex(6)}") }
    var type by remember { mutableStateOf("LLM_CALL") }
    var status by remember { mutableStateOf("OK") }
    var durationStr by remember { mutableStateOf("320") }
    var promptTokStr by remember { mutableStateOf("180") }
    var compTokStr by remember { mutableStateOf("92") }
    var errorText by remember { mutableStateOf("") }

    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // Left: Interactive Event Playground
        BentoCard(modifier = Modifier.weight(1.45f).fillMaxHeight()) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("EVENT PLAYGROUND", color = Steel400, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
                Text("Emit real telemetry events directly to POST /api/events to test the live dashboard.", color = Bone500, fontSize = 11.sp, fontFamily = Mono)

                // Quick scenarios
                Text("ONE-CLICK SCENARIOS", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallActionBtn("Simulate Agent Trace (4 spans)", Sage400, onSimulateAgentTrace)
                    SmallActionBtn("Simulate 429 Rate Limit", Coral400, onSimulateRateLimit)
                    SmallActionBtn("Burst 10 Events", Amber400, onBurst)
                }

                HorizontalDivider(color = Rule800)
                Text("CUSTOM EVENT BUILDER", color = Bone500, fontSize = 10.sp, fontFamily = Mono)

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FieldBox("Action Name", name, { name = it }, Modifier.weight(1.2f))
                    FieldBox("Trace ID", traceId, { traceId = it }, Modifier.weight(1f))
                    FieldBox("Session ID", sessionId, { sessionId = it }, Modifier.weight(1f))
                }

                Text("Event Type", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ALL_TYPES.forEach { t -> FilterChip(t, type == t, typeColor(t)) { type = t } }
                }

                Text("Status", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ALL_STATUSES.forEach { st -> FilterChip(st, status == st, statusColor(st)) { status = st } }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FieldBox("Duration (ms)", durationStr, { durationStr = it }, Modifier.weight(1f))
                    FieldBox("Prompt Tokens", promptTokStr, { promptTokStr = it }, Modifier.weight(1f))
                    FieldBox("Completion Tokens", compTokStr, { compTokStr = it }, Modifier.weight(1f))
                }

                FieldBox("Error message (optional)", errorText, { errorText = it }, Modifier.fillMaxWidth())

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                    Box(
                        modifier = Modifier
                            .background(Steel400, PillShape)
                            .clickable {
                                val pTok = promptTokStr.toIntOrNull() ?: 0
                                val cTok = compTokStr.toIntOrNull() ?: 0
                                val ev = WebTraceEvent(
                                    id = randomHex(12),
                                    traceId = traceId.ifBlank { randomHex(16) },
                                    sessionId = sessionId.ifBlank { null },
                                    spanId = randomHex(10),
                                    type = type,
                                    name = name.ifBlank { "custom:event" },
                                    level = if (status == "ERROR") "ERROR" else "INFO",
                                    status = status,
                                    startMs = nowMs(),
                                    durationMs = durationStr.toLongOrNull() ?: 0L,
                                    promptTokens = pTok,
                                    completionTokens = cTok,
                                    costUsd = (pTok + cTok) * 0.000002,
                                    error = errorText.ifBlank { null },
                                    attributes = mapOf("source" to "settings-playground"),
                                )
                                onEmitEvent(ev, ev.name)
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text("Emit Event ->", color = Obsidian950, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
                    }
                    SmallActionBtn("New Trace ID", Bone300) { traceId = randomHex(16) }
                }
            }
        }

        // Right: Dashboard Settings
        BentoCard(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("DASHBOARD SETTINGS", color = Steel400, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("AUTO-REFRESH INTERVAL", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(500 to "500ms", 1500 to "1.5s", 3000 to "3s", 0 to "Paused").forEach { (ms, lbl) ->
                            FilterChip(lbl, refreshMs == ms, Steel400) { onRefreshMs(ms) }
                        }
                    }
                }

                HorizontalDivider(color = Rule800)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("CONNECTION & BUFFER", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                    Text("Endpoint: /api/events (proxied to Kelemetry JVM)", color = Bone300, fontSize = 11.sp, fontFamily = Mono)
                    Text("Status: ${if (connected) "Connected" else "Offline"}", color = if (connected) Sage400 else Coral400, fontSize = 11.sp, fontFamily = Mono)
                    Text("Buffered events: $totalEvents / 500", color = Bone300, fontSize = 11.sp, fontFamily = Mono)
                }

                HorizontalDivider(color = Rule800)

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("MAINTENANCE", color = Bone500, fontSize = 10.sp, fontFamily = Mono)
                    SmallActionBtn("Clear In-Memory Ring Buffer", Coral400, onClear)
                }
            }
        }
    }
}

@Composable
private fun EventList(
    events: List<WebTraceEvent>,
    expandedId: String?,
    onToggleExpand: (String) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        if (events.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text("No events match. Emit one from Settings & Playground.", color = Bone500, fontSize = 11.5.sp, fontFamily = Mono)
                }
            }
        }
        items(events, key = { it.id }) { ev ->
            val expanded = expandedId == ev.id
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (expanded) Graphite800 else Color.Transparent, RoundedCornerShape(6.dp))
                    .clickable { onToggleExpand(ev.id) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor(ev.status)))
                    Text(ev.type, color = typeColor(ev.type), fontSize = 10.5.sp, fontFamily = Mono, modifier = Modifier.width(106.dp))
                    Text(
                        ev.name + (ev.error?.let { " — $it" } ?: ""),
                        color = if (ev.error != null) Coral400 else Bone100,
                        fontSize = 11.5.sp,
                        fontFamily = Mono,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        ev.status,
                        color = statusColor(ev.status),
                        fontSize = 9.5.sp,
                        fontFamily = Mono,
                        modifier = Modifier
                            .background(statusBg(ev.status), RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Text("${ev.durationMs}ms", color = Bone300, fontSize = 11.sp, fontFamily = Mono, modifier = Modifier.width(64.dp))
                    Text(ev.traceId.take(8), color = Bone500, fontSize = 10.5.sp, fontFamily = Mono, modifier = Modifier.width(72.dp))
                }
                if (expanded) {
                    Spacer(Modifier.height(6.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Obsidian950, RoundedCornerShape(6.dp))
                            .border(1.dp, Rule800, RoundedCornerShape(6.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text("traceId=${ev.traceId}  sessionId=${ev.sessionId ?: "-"}", color = Amber400, fontSize = 10.5.sp, fontFamily = Mono)
                        Text("spanId=${ev.spanId}  parent=${ev.parentSpanId ?: "root"}  level=${ev.level}", color = Bone300, fontSize = 10.5.sp, fontFamily = Mono)
                        Text("tokens=${ev.promptTokens} in / ${ev.completionTokens} out  cost=${formatUsd(ev.costUsd)}", color = Bone300, fontSize = 10.5.sp, fontFamily = Mono)
                        if (ev.attributes.isNotEmpty()) {
                            Text("attributes=${ev.attributes}", color = Bone500, fontSize = 10.5.sp, fontFamily = Mono)
                        }
                    }
                }
            }
            HorizontalDivider(color = Rule800)
        }
    }
}

@Composable
private fun BentoCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .background(Obsidian900, BentoShape)
            .border(1.dp, Rule800, BentoShape)
            .padding(16.dp),
    ) {
        content()
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(label, color = Bone300, fontSize = 10.5.sp, fontFamily = Mono)
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, accent: Color, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Obsidian950 else Bone300,
        fontSize = 10.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        fontFamily = Mono,
        modifier = Modifier
            .background(if (selected) accent else Obsidian850, PillShape)
            .border(1.dp, if (selected) accent else Rule700, PillShape)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun SmallActionBtn(label: String, accent: Color, onClick: () -> Unit) {
    Text(
        label,
        color = accent,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = Mono,
        modifier = Modifier
            .background(Obsidian850, PillShape)
            .border(1.dp, Rule700, PillShape)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun FieldBox(label: String, value: String, onValue: (String) -> Unit, modifier: Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Bone500, fontSize = 10.sp, fontFamily = Mono)
        OutlinedTextField(
            value = value,
            onValueChange = onValue,
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Steel400,
                unfocusedBorderColor = Rule700,
                focusedTextColor = Bone100,
                unfocusedTextColor = Bone100,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
