package io.kelemetry

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

@OptIn(ExperimentalSerializationApi::class)
val KelemetryJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
enum class EventType {
    AGENT_STEP,
    LLM_CALL,
    HTTP_REQUEST,
    TOOL_CALL,
    STREAM_CHUNK,
    ERROR,
    CUSTOM,
}

@Serializable
enum class EventStatus {
    OK,
    ERROR,
    CANCELLED,
}

@Serializable
enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

@Serializable
data class TraceEvent(
    val id: String = UUID.randomUUID().toString().take(12),
    val traceId: String,
    val sessionId: String? = null,
    val spanId: String = UUID.randomUUID().toString().take(10),
    val parentSpanId: String? = null,
    val type: EventType,
    val name: String,
    val level: LogLevel = LogLevel.INFO,
    val status: EventStatus = EventStatus.OK,
    val startMs: Long = System.currentTimeMillis(),
    val durationMs: Long = 0,
    val attributes: Map<String, String> = emptyMap(),
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val costUsd: Double = 0.0,
    val error: String? = null,
)

@Serializable
data class StatsSummary(
    val totalEvents: Int,
    val errorCount: Int,
    val errorRatePct: Double,
    val avgDurationMs: Double,
    val p95DurationMs: Long,
    val totalPromptTokens: Int,
    val totalCompletionTokens: Int,
    val totalCostUsd: Double,
    val activeTraces: Int,
    val byType: Map<String, Int>,
)

@Serializable
data class EventsSnapshot(
    val stats: StatsSummary,
    val events: List<TraceEvent>,
)
