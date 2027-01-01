package io.kelemetry

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Core telemetry tracker for Kelemetry. Logs structured actions, LLM spans,
 * HTTP calls, tool executions, and errors with fault-isolated sink fan-out
 * and a live [SharedFlow] for real-time SSE dashboard streaming.
 */
class KelemetryClient(
    val bufferSink: InMemoryRingBufferSink = InMemoryRingBufferSink(),
    private val sinks: List<TraceSink> = listOf(ConsoleSink()),
    val sqliteSink: SqliteRetentionSink? = null,
) {
    private val _events = MutableSharedFlow<TraceEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<TraceEvent> = _events.asSharedFlow()

    init {
        // Warm in-memory ring buffer from embedded SQLite (already pruned to retentionDays).
        sqliteSink?.loadRecent()?.asReversed()?.forEach { bufferSink.emit(it) }
    }

    fun newTraceId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    fun log(event: TraceEvent) {
        bufferSink.emit(event)
        try {
            sqliteSink?.emit(event)
        } catch (_: Exception) {
            // Telemetry storage must never crash the host application.
        }
        sinks.forEach { sink ->
            try {
                sink.emit(event)
            } catch (_: Exception) {
                // Telemetry must never crash the host application.
            }
        }
        _events.tryEmit(event)
    }

    fun logAction(
        name: String,
        type: EventType = EventType.CUSTOM,
        traceId: String = newTraceId(),
        parentSpanId: String? = null,
        level: LogLevel = LogLevel.INFO,
        status: EventStatus = EventStatus.OK,
        durationMs: Long = 0,
        attributes: Map<String, String> = emptyMap(),
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        costUsd: Double = 0.0,
        error: String? = null,
    ): TraceEvent {
        val event = TraceEvent(
            traceId = traceId,
            parentSpanId = parentSpanId,
            type = type,
            name = name,
            level = level,
            status = status,
            durationMs = durationMs,
            attributes = attributes,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            costUsd = costUsd,
            error = error,
        )
        log(event)
        return event
    }

    inline fun <T> withSpan(
        name: String,
        type: EventType = EventType.AGENT_STEP,
        traceId: String = newTraceId(),
        parentSpanId: String? = null,
        attributes: Map<String, String> = emptyMap(),
        crossinline onMeta: (SpanMeta) -> Unit = {},
        block: (SpanContext) -> T,
    ): T {
        val spanId = UUID.randomUUID().toString().take(10)
        val ctx = SpanContext(traceId = traceId, spanId = spanId, parentSpanId = parentSpanId)
        val startMs = System.currentTimeMillis()
        var status = EventStatus.OK
        var level = LogLevel.INFO
        var errorMsg: String? = null
        try {
            return block(ctx)
        } catch (ce: CancellationException) {
            status = EventStatus.CANCELLED
            level = LogLevel.WARN
            errorMsg = ce.message ?: "Cancelled"
            throw ce
        } catch (t: Throwable) {
            status = EventStatus.ERROR
            level = LogLevel.ERROR
            errorMsg = "${t::class.simpleName}: ${t.message}"
            throw t
        } finally {
            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0)
            onMeta(ctx.meta)
            log(
                TraceEvent(
                    traceId = traceId,
                    spanId = spanId,
                    parentSpanId = parentSpanId,
                    type = type,
                    name = name,
                    level = level,
                    status = status,
                    startMs = startMs,
                    durationMs = durationMs,
                    attributes = attributes + ctx.meta.attributes,
                    promptTokens = ctx.meta.promptTokens,
                    completionTokens = ctx.meta.completionTokens,
                    costUsd = ctx.meta.costUsd,
                    error = errorMsg,
                )
            )
        }
    }

    fun recordLlmCall(
        traceId: String,
        model: String,
        promptTokens: Int,
        completionTokens: Int,
        durationMs: Long,
        parentSpanId: String? = null,
        costUsd: Double = 0.0,
        status: EventStatus = EventStatus.OK,
        error: String? = null,
        extra: Map<String, String> = emptyMap(),
    ): TraceEvent = logAction(
        name = "llm:$model",
        type = EventType.LLM_CALL,
        traceId = traceId,
        parentSpanId = parentSpanId,
        level = if (status == EventStatus.ERROR) LogLevel.ERROR else LogLevel.INFO,
        status = status,
        durationMs = durationMs,
        attributes = mapOf("model" to model) + extra,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        costUsd = costUsd,
        error = error,
    )

    fun snapshot(eventsOverride: List<TraceEvent>? = null): EventsSnapshot {
        val list = eventsOverride ?: bufferSink.snapshot()
        return EventsSnapshot(stats = computeStats(list), events = list)
    }

    /** Loads up to [limit] persisted events (from SQLite when enabled, else ring buffer). */
    fun allRecentEvents(limit: Int = 2000): List<TraceEvent> {
        return sqliteSink?.loadRecent(limit = limit) ?: bufferSink.snapshot()
    }

    fun clear() {
        bufferSink.clear()
        runCatching { sqliteSink?.clear() }
    }

    private fun computeStats(events: List<TraceEvent>): StatsSummary {
        if (events.isEmpty()) {
            return StatsSummary(0, 0, 0.0, 0.0, 0L, 0, 0, 0.0, 0, emptyMap())
        }
        val errors = events.count { it.status == EventStatus.ERROR }
        val durations = events.map { it.durationMs }.sorted()
        val p95Index = ((durations.size - 1) * 0.95).roundToInt().coerceIn(0, durations.lastIndex)
        val byType = events.groupingBy { it.type.name }.eachCount()

        return StatsSummary(
            totalEvents = events.size,
            errorCount = errors,
            errorRatePct = ((errors.toDouble() / events.size) * 1000.0).roundToInt() / 10.0,
            avgDurationMs = (durations.average() * 10.0).roundToInt() / 10.0,
            p95DurationMs = durations[p95Index],
            totalPromptTokens = events.sumOf { it.promptTokens },
            totalCompletionTokens = events.sumOf { it.completionTokens },
            totalCostUsd = (events.sumOf { it.costUsd } * 10000.0).roundToInt() / 10000.0,
            activeTraces = events.map { it.traceId }.distinct().size,
            byType = byType,
        )
    }
}

class SpanContext(
    val traceId: String,
    val spanId: String,
    val parentSpanId: String?,
    val meta: SpanMeta = SpanMeta(),
)

class SpanMeta(
    var promptTokens: Int = 0,
    var completionTokens: Int = 0,
    var costUsd: Double = 0.0,
    val attributes: MutableMap<String, String> = mutableMapOf(),
)
