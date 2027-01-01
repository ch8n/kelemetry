package io.kelemetry

import kotlinx.coroutines.flow.SharedFlow
import java.io.File

/**
 * Single config object for [Kelemetry.init].
 * Every sink and the embedded dashboard server are optional.
 */
data class KelemetryConfig(
    val dbPath: String? = "kelemetry.db",
    val retentionDays: Int = 30,
    val jsonlPath: String? = null,
    val consoleLogging: Boolean = true,
    val extraSinks: List<TraceSink> = emptyList(),
    val dashboardPort: Int? = null,
    val dashboardHost: String = "127.0.0.1",
    val ringBufferCapacity: Int = 500,
)

/**
 * Simple global facade for consumers:
 *
 * ```kotlin
 * Kelemetry.init(KelemetryConfig(dbPath = "kelemetry.db", dashboardPort = 8790))
 * val traceId = Kelemetry.newTraceId()
 * Kelemetry.logAction("tool:search", EventType.TOOL_CALL, traceId = traceId, durationMs = 42)
 * ```
 *
 * If used before [init], falls back safely to a default in-memory client.
 */
object Kelemetry {
    @Volatile
    private var currentClient: KelemetryClient = KelemetryClient()

    @Volatile
    private var currentServer: DashboardServer? = null

    @Volatile
    private var currentSqlite: SqliteRetentionSink? = null

    val client: KelemetryClient get() = currentClient
    val dashboardUrl: String? get() = currentServer?.url
    val events: SharedFlow<TraceEvent> get() = currentClient.events

    @Synchronized
    fun init(config: KelemetryConfig = KelemetryConfig()): Kelemetry {
        shutdown()

        val sinks = buildList {
            if (config.consoleLogging) add(ConsoleSink())
            config.jsonlPath?.takeIf { it.isNotBlank() }?.let { add(JsonlFileSink(File(it))) }
            addAll(config.extraSinks)
        }
        val sqlite = config.dbPath?.takeIf { it.isNotBlank() }?.let {
            SqliteRetentionSink(dbFile = File(it), retentionDays = config.retentionDays)
        }
        val newClient = KelemetryClient(
            bufferSink = InMemoryRingBufferSink(capacity = config.ringBufferCapacity),
            sinks = sinks,
            sqliteSink = sqlite,
        )

        currentSqlite = sqlite
        currentClient = newClient
        currentServer = config.dashboardPort?.let { port ->
            DashboardServer(newClient, port = port, host = config.dashboardHost).start()
        }
        return this
    }

    fun newTraceId(): String = currentClient.newTraceId()

    // --- Timber-style flat logging (no wrapper required) ---

    fun d(name: String, attrs: Map<String, String> = emptyMap(), traceId: String = newTraceId(), sessionId: String? = null): TraceEvent =
        logAction(name, EventType.CUSTOM, traceId, sessionId, level = LogLevel.DEBUG, attributes = attrs)

    fun i(name: String, attrs: Map<String, String> = emptyMap(), traceId: String = newTraceId(), sessionId: String? = null): TraceEvent =
        logAction(name, EventType.CUSTOM, traceId, sessionId, level = LogLevel.INFO, attributes = attrs)

    fun w(name: String, attrs: Map<String, String> = emptyMap(), traceId: String = newTraceId(), sessionId: String? = null): TraceEvent =
        logAction(name, EventType.CUSTOM, traceId, sessionId, level = LogLevel.WARN, attributes = attrs)

    fun e(
        name: String,
        error: Throwable? = null,
        message: String? = null,
        attrs: Map<String, String> = emptyMap(),
        traceId: String = newTraceId(),
        sessionId: String? = null,
    ): TraceEvent = logAction(
        name = name,
        type = EventType.ERROR,
        traceId = traceId,
        sessionId = sessionId,
        level = LogLevel.ERROR,
        status = EventStatus.ERROR,
        attributes = attrs,
        error = message ?: error?.let { "${it::class.simpleName}: ${it.message}" },
    )

    fun http(
        name: String,
        durationMs: Long = 0,
        statusCode: Int = 200,
        attrs: Map<String, String> = emptyMap(),
        traceId: String = newTraceId(),
        sessionId: String? = null,
    ): TraceEvent = logAction(
        name = name,
        type = EventType.HTTP_REQUEST,
        traceId = traceId,
        sessionId = sessionId,
        level = if (statusCode >= 400) LogLevel.ERROR else LogLevel.INFO,
        status = if (statusCode >= 400) EventStatus.ERROR else EventStatus.OK,
        durationMs = durationMs,
        attributes = mapOf("status" to statusCode.toString()) + attrs,
    )

    fun llm(
        model: String,
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        durationMs: Long = 0,
        costUsd: Double = 0.0,
        error: Throwable? = null,
        attrs: Map<String, String> = emptyMap(),
        traceId: String = newTraceId(),
        sessionId: String? = null,
    ): TraceEvent = logAction(
        name = "llm:$model",
        type = EventType.LLM_CALL,
        traceId = traceId,
        sessionId = sessionId,
        level = if (error != null) LogLevel.ERROR else LogLevel.INFO,
        status = if (error != null) EventStatus.ERROR else EventStatus.OK,
        durationMs = durationMs,
        attributes = mapOf("model" to model) + attrs,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        costUsd = costUsd,
        error = error?.let { "${it::class.simpleName}: ${it.message}" },
    )

    fun tool(
        name: String,
        durationMs: Long = 0,
        error: Throwable? = null,
        attrs: Map<String, String> = emptyMap(),
        traceId: String = newTraceId(),
        sessionId: String? = null,
    ): TraceEvent = logAction(
        name = "tool:$name",
        type = EventType.TOOL_CALL,
        traceId = traceId,
        sessionId = sessionId,
        level = if (error != null) LogLevel.ERROR else LogLevel.INFO,
        status = if (error != null) EventStatus.ERROR else EventStatus.OK,
        durationMs = durationMs,
        attributes = attrs,
        error = error?.let { "${it::class.simpleName}: ${it.message}" },
    )

    /** Returns a lightweight Timber-style tagged logger pinned to [traceId] / [sessionId]. */
    fun tag(traceId: String = newTraceId(), sessionId: String? = null): TaggedLogger =
        TaggedLogger(traceId = traceId, sessionId = sessionId)

    fun log(event: TraceEvent) = currentClient.log(event)

    fun logAction(
        name: String,
        type: EventType = EventType.CUSTOM,
        traceId: String = newTraceId(),
        sessionId: String? = null,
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
            sessionId = sessionId,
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
        currentClient.log(event)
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
    ): T = client.withSpan(
        name = name,
        type = type,
        traceId = traceId,
        parentSpanId = parentSpanId,
        attributes = attributes,
        onMeta = onMeta,
        block = block,
    )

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
    ): TraceEvent = currentClient.recordLlmCall(
        traceId = traceId,
        model = model,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        durationMs = durationMs,
        parentSpanId = parentSpanId,
        costUsd = costUsd,
        status = status,
        error = error,
        extra = extra,
    )

    fun snapshot(): EventsSnapshot = currentClient.snapshot()

    fun clear() = currentClient.clear()

    @Synchronized
    fun shutdown() {
        runCatching { currentServer?.close() }
        currentServer = null
        runCatching { currentSqlite?.close() }
        currentSqlite = null
    }
}

/**
 * Timber-style logger bound to a single [traceId] and optional [sessionId],
 * so every call stays flat with no `withSpan { ... }` wrapper.
 */
class TaggedLogger(
    val traceId: String,
    val sessionId: String? = null,
) {
    fun d(name: String, attrs: Map<String, String> = emptyMap()) =
        Kelemetry.d(name, attrs, traceId, sessionId)

    fun i(name: String, attrs: Map<String, String> = emptyMap()) =
        Kelemetry.i(name, attrs, traceId, sessionId)

    fun w(name: String, attrs: Map<String, String> = emptyMap()) =
        Kelemetry.w(name, attrs, traceId, sessionId)

    fun e(name: String, error: Throwable? = null, message: String? = null, attrs: Map<String, String> = emptyMap()) =
        Kelemetry.e(name, error, message, attrs, traceId, sessionId)

    fun http(name: String, durationMs: Long = 0, statusCode: Int = 200, attrs: Map<String, String> = emptyMap()) =
        Kelemetry.http(name, durationMs, statusCode, attrs, traceId, sessionId)

    fun llm(
        model: String,
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        durationMs: Long = 0,
        costUsd: Double = 0.0,
        error: Throwable? = null,
        attrs: Map<String, String> = emptyMap(),
    ) = Kelemetry.llm(model, promptTokens, completionTokens, durationMs, costUsd, error, attrs, traceId, sessionId)

    fun tool(name: String, durationMs: Long = 0, error: Throwable? = null, attrs: Map<String, String> = emptyMap()) =
        Kelemetry.tool(name, durationMs, error, attrs, traceId, sessionId)
}
