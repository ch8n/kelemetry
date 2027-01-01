package io.kelemetry.playground

import io.kelemetry.ConsoleSink
import io.kelemetry.DashboardServer
import io.kelemetry.EventStatus
import io.kelemetry.EventType
import io.kelemetry.JsonlFileSink
import io.kelemetry.KelemetryClient
import io.kelemetry.SqliteRetentionSink
import java.io.File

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
    val dbFile = File("build/kelemetry/kelemetry.db")
    val logFile = File("build/kelemetry/events.jsonl")

    val sqliteSink = SqliteRetentionSink(dbFile = dbFile, retentionDays = 30)
    val client = KelemetryClient(
        sinks = listOf(ConsoleSink(), JsonlFileSink(logFile)),
        sqliteSink = sqliteSink,
    )

    val server = DashboardServer(client, port = port).start()
    println("=== Kelemetry Playground ===")
    println("Dashboard : ${server.url}")
    println("Snapshot  : ${server.url}/api/events")
    println("SSE Stream: ${server.url}/api/stream")
    println("SQLite DB : ${dbFile.path} (retention: 30 days max)")
    println("JSONL Log : ${logFile.path}")
    println("----------------------------")

    emitSampleTraces(client)

    val stats = client.snapshot().stats
    println(
        "\nSeeded ${stats.totalEvents} actions across ${stats.activeTraces} traces " +
            "(errors=${stats.errorCount}, tokens=${stats.totalPromptTokens + stats.totalCompletionTokens}, cost=$${stats.totalCostUsd})"
    )

    if (smokeOnly) {
        server.close()
        sqliteSink.close()
        return
    }

    println("\nServer running. Press Ctrl+C to stop.")
    Runtime.getRuntime().addShutdownHook(Thread {
        server.close()
        sqliteSink.close()
    })
    Thread.currentThread().join()
}

private fun emitSampleTraces(client: KelemetryClient) {
    val trace1 = client.newTraceId()
    client.withSpan(
        name = "agent.run:answer_okhttp_question",
        type = EventType.AGENT_STEP,
        traceId = trace1,
        attributes = mapOf("user" to "chetan"),
    ) { root ->
        client.logAction(
            name = "POST /v1/chat/completions",
            type = EventType.HTTP_REQUEST,
            traceId = trace1,
            parentSpanId = root.spanId,
            durationMs = 184,
            attributes = mapOf("status" to "200", "contentType" to "text/event-stream"),
        )
        client.recordLlmCall(
            traceId = trace1,
            parentSpanId = root.spanId,
            model = "gpt-4o-mini",
            promptTokens = 412,
            completionTokens = 168,
            durationMs = 940,
            costUsd = 0.0012,
        )
        client.withSpan(
            name = "tool:search_docs",
            type = EventType.TOOL_CALL,
            traceId = trace1,
            parentSpanId = root.spanId,
            attributes = mapOf("query" to "OkHttp readTimeout SSE"),
        ) {
            Thread.sleep(20)
        }
    }

    val trace2 = client.newTraceId()
    runCatching {
        client.withSpan(
            name = "agent.run:rate_limit_case",
            type = EventType.AGENT_STEP,
            traceId = trace2,
        ) { root ->
            client.recordLlmCall(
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
