package io.kelemetry.web

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.CanvasBasedWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.js.JsAny

// Warm Obsidian Monograph palette
private val Obsidian950 = Color(0xFF0E0E0D)
private val Obsidian900 = Color(0xFF161614)
private val Graphite850 = Color(0xFF1E2228)
private val Bone100 = Color(0xFFF2EFE9)
private val Bone300 = Color(0xFFB8B3AA)
private val Bone500 = Color(0xFF8F8A81)
private val Rule800 = Color(0xFF2B2A26)
private val Rule700 = Color(0xFF3E3C36)
private val Steel400 = Color(0xFF7BA4D9)
private val Sage400 = Color(0xFF7FB38A)
private val Amber400 = Color(0xFFD4A359)
private val Coral400 = Color(0xFFD47A6A)

private val json = Json { ignoreUnknownKeys = true }

@Serializable
data class WebTraceEvent(
    val id: String = "",
    val traceId: String = "",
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
)

@Serializable
data class WebEventsSnapshot(
    val stats: WebStatsSummary = WebStatsSummary(),
    val events: List<WebTraceEvent> = emptyList(),
)

private fun fetchText(url: String, method: String = "GET", onResult: (String?) -> Unit): Unit = js(
    """
    fetch(url, { method: method })
      .then(r => r.ok ? r.text() : null)
      .then(t => onResult(t))
      .catch(() => onResult(null))
    """
)

private fun formatUsd(v: Double): String {
    val scaled = (v * 10000).toInt()
    val whole = scaled / 10000
    val frac = (scaled % 10000).toString().padStart(4, '0')
    return "$$whole.$frac"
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
    var snapshot by remember { mutableStateOf(WebEventsSnapshot()) }
    var connected by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf("ALL") }
    var expandedId by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        fetchText("/api/events") { body ->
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

    LaunchedEffect(Unit) {
        while (true) {
            refresh()
            delay(1500)
        }
    }

    val filtered = remember(snapshot.events, query, statusFilter) {
        val q = query.trim().lowercase()
        snapshot.events.filter { ev ->
            val okStatus = statusFilter == "ALL" || ev.status == statusFilter
            val okQuery = q.isEmpty() ||
                ev.name.lowercase().contains(q) ||
                ev.type.lowercase().contains(q) ||
                ev.traceId.lowercase().contains(q) ||
                (ev.error?.lowercase()?.contains(q) == true)
            okStatus && okQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Obsidian950)
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text(
                    "IO.KELEMETRY · COMPOSE WEB WASM",
                    color = Steel400,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Kelemetry Telemetry Dashboard",
                    color = Bone100,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Row(
                modifier = Modifier
                    .background(Obsidian900)
                    .border(1.dp, Rule700)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (connected) Sage400 else Amber400)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (connected) "live" else "connecting",
                    color = if (connected) Sage400 else Amber400,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = Rule800)
        Spacer(Modifier.height(18.dp))

        // KPI Row
        val s = snapshot.stats
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            KpiCard("TOTAL ACTIONS", s.totalEvents.toString(), "${s.activeTraces} traces", Modifier.weight(1f))
            KpiCard("ERROR RATE", "${s.errorRatePct}%", "${s.errorCount} errors", Modifier.weight(1f))
            KpiCard("AVG LATENCY", "${s.avgDurationMs}ms", "p95 ${s.p95DurationMs}ms", Modifier.weight(1f))
            KpiCard(
                "TOTAL TOKENS",
                (s.totalPromptTokens + s.totalCompletionTokens).toString(),
                "${s.totalPromptTokens} in / ${s.totalCompletionTokens} out",
                Modifier.weight(1f),
            )
            KpiCard("EST. COST", formatUsd(s.totalCostUsd), "USD tracked", Modifier.weight(1f))
        }

        Spacer(Modifier.height(16.dp))

        // Filter bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Filter by action, type, traceId, or error…", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            listOf("ALL", "OK", "ERROR", "CANCELLED").forEach { st ->
                val active = statusFilter == st
                Text(
                    st,
                    color = if (active) Obsidian950 else Bone300,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .background(if (active) Steel400 else Obsidian900)
                        .border(1.dp, if (active) Steel400 else Rule700)
                        .clickable { statusFilter = st }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
            Button(
                onClick = { refresh() },
                colors = ButtonDefaults.buttonColors(containerColor = Obsidian900, contentColor = Bone100),
            ) {
                Text("Refresh", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            Button(
                onClick = {
                    scope.launch {
                        fetchText("/api/clear", method = "POST") { refresh() }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Obsidian900, contentColor = Coral400),
            ) {
                Text("Clear", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }

        Spacer(Modifier.height(14.dp))

        // Event Table Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Obsidian900)
                .border(1.dp, Rule800)
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            TableHeader("TYPE", Modifier.width(130.dp))
            TableHeader("ACTION / SPAN", Modifier.weight(1f))
            TableHeader("STATUS", Modifier.width(96.dp))
            TableHeader("DURATION", Modifier.width(90.dp))
            TableHeader("TOKENS", Modifier.width(90.dp))
            TableHeader("TRACE", Modifier.width(96.dp))
        }

        // Scrollable event list
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Obsidian900)
                .border(1.dp, Rule800),
        ) {
            if (filtered.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("Waiting for telemetry events…", color = Bone500, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            items(filtered, key = { it.id }) { ev ->
                val expanded = expandedId == ev.id
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (expanded) Graphite850 else Obsidian900)
                        .clickable { expandedId = if (expanded) null else ev.id },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(ev.type, color = Steel400, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(130.dp))
                        Text(
                            ev.name + (ev.error?.let { " — $it" } ?: ""),
                            color = if (ev.error != null) Coral400 else Bone100,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        val stColor = when (ev.status) {
                            "ERROR" -> Coral400
                            "CANCELLED" -> Amber400
                            else -> Sage400
                        }
                        Text(ev.status, color = stColor, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(96.dp))
                        Text("${ev.durationMs}ms", color = Bone300, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(90.dp))
                        val tok = ev.promptTokens + ev.completionTokens
                        Text(if (tok > 0) tok.toString() else "-", color = Bone300, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(90.dp))
                        Text(ev.traceId.take(8), color = Bone500, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(96.dp))
                    }
                    if (expanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Obsidian950)
                                .padding(12.dp),
                        ) {
                            Text(
                                "spanId=${ev.spanId}  parent=${ev.parentSpanId ?: "root"}  level=${ev.level}  cost=${formatUsd(ev.costUsd)}",
                                color = Bone300,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                            if (ev.attributes.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "attributes=${ev.attributes}",
                                    color = Bone500,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = Rule800)
                }
            }
        }
    }
}

@Composable
private fun KpiCard(label: String, value: String, sub: String, modifier: Modifier) {
    Column(
        modifier = modifier
            .background(Obsidian900)
            .border(1.dp, Rule800)
            .padding(14.dp),
    ) {
        Text(label, color = Bone500, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(4.dp))
        Text(value, color = Bone100, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(2.dp))
        Text(sub, color = Bone500, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun TableHeader(text: String, modifier: Modifier) {
    Text(text, color = Bone500, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = modifier)
}
