package io.kelemetry.playground

import io.kelemetry.EventStatus
import io.kelemetry.EventType
import io.kelemetry.Kelemetry
import io.kelemetry.KelemetryConfig

/**
 * Starts Kelemetry's embedded DashboardServer (serving the Compose Web Wasm UI
 * when built) backed by an embedded SQLite DB with a 30-day rolling retention window.
 *
 * Pass `--smoke` to emit sample events, print summary stats, and exit cleanly.
 * Pass `--port=8790` (or `KELEMETRY_PORT`) to pick a port.
 */
fun main(args: Array<String>) {
    val smokeOnly = args.contains("--smoke")
    val portArg = args.firstOrNull { it.startsWith("--port=") }?.removePrefix("--port=")?.toIntOrNull()
    val port = portArg ?: if (smokeOnly) 0 else (System.getenv("KELEMETRY_PORT")?.toIntOrNull() ?: 8787)

    Kelemetry.init(
        KelemetryConfig(
            dbPath = "build/kelemetry/kelemetry.db",
            retentionDays = 30,
            jsonlPath = "build/kelemetry/events.jsonl",
            consoleLogging = true,
            dashboardPort = port,
        )
    )

    val url = Kelemetry.dashboardUrl.orEmpty()
    println("=== Kelemetry Playground ===")
    println("Dashboard : $url")
    println("Snapshot  : $url/api/events")
    println("SSE Stream: $url/api/stream")
    println("SQLite DB : build/kelemetry/kelemetry.db (retention: 30 days max)")
    println("JSONL Log : build/kelemetry/events.jsonl")
    println("----------------------------")

    emitSampleTraces()

    val stats = Kelemetry.snapshot().stats
    println(
        "\nSeeded ${stats.totalEvents} actions across ${stats.activeTraces} traces " +
            "(errors=${stats.errorCount}, tokens=${stats.totalPromptTokens + stats.totalCompletionTokens}, cost=$${stats.totalCostUsd})"
    )

    if (smokeOnly) {
        Kelemetry.shutdown()
        return
    }

    println("\nServer running. Press Ctrl+C to stop.")
    Runtime.getRuntime().addShutdownHook(Thread { Kelemetry.shutdown() })
    Thread.currentThread().join()
}

private fun emitSampleTraces() {
    val trace1 = Kelemetry.newTraceId()
    Kelemetry.withSpan(
        name = "agent.run:answer_okhttp_question",
        type = EventType.AGENT_STEP,
        traceId = trace1,
        attributes = mapOf("user" to "chetan"),
    ) { root ->
        Kelemetry.logAction(
            name = "POST /v1/chat/completions",
            type = EventType.HTTP_REQUEST,
            traceId = trace1,
            sessionId = "sess-demo-1",
            parentSpanId = root.spanId,
            durationMs = 184,
            attributes = mapOf("status" to "200", "contentType" to "text/event-stream"),
        )
        Kelemetry.recordLlmCall(
            traceId = trace1,
            parentSpanId = root.spanId,
            model = "gpt-4o-mini",
            promptTokens = 412,
            completionTokens = 168,
            durationMs = 940,
            costUsd = 0.0012,
        )
        Kelemetry.withSpan(
            name = "tool:search_docs",
            type = EventType.TOOL_CALL,
            traceId = trace1,
            parentSpanId = root.spanId,
            attributes = mapOf("query" to "OkHttp readTimeout SSE"),
        ) {
            Thread.sleep(20)
        }
    }

    val trace2 = Kelemetry.newTraceId()
    runCatching {
        Kelemetry.withSpan(
            name = "agent.run:rate_limit_case",
            type = EventType.AGENT_STEP,
            traceId = trace2,
        ) { root ->
            Kelemetry.recordLlmCall(
                traceId = trace2,
                parentSpanId = root.spanId,
                model = "gpt-4o-mini",
                promptTokens = 210,
                completionTokens = 0,
                durationMs = 112,
                status = EventStatus.ERROR,
                error = "HTTP 429: Retry-After=2s",
            )
            throw IllegalStateException("Upstream rate limit hit before first token")
        }
    }
}
