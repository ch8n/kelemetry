package io.kelemetry

import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class KelemetryClientTest {

    @Test
    fun `ring buffer evicts oldest events beyond capacity`() {
        val ring = InMemoryRingBufferSink(capacity = 3)
        val client = KelemetryClient(bufferSink = ring, sinks = emptyList())

        repeat(5) { i -> client.logAction(name = "step-$i") }

        assertEquals(listOf("step-4", "step-3", "step-2"), client.snapshot().events.map { it.name })
    }

    @Test
    fun `withSpan links parent and child spans and captures errors`() {
        val client = KelemetryClient(sinks = emptyList())
        val traceId = client.newTraceId()

        assertFailsWith<IllegalArgumentException> {
            client.withSpan("parent", traceId = traceId) { parent ->
                client.withSpan("child-ok", type = EventType.TOOL_CALL, traceId = traceId, parentSpanId = parent.spanId) {
                    "ok"
                }
                throw IllegalArgumentException("bad input")
            }
        }

        val events = client.snapshot().events
        val parent = events.first { it.name == "parent" }
        val child = events.first { it.name == "child-ok" }
        assertEquals(EventStatus.ERROR, parent.status)
        assertEquals(EventStatus.OK, child.status)
        assertEquals(parent.spanId, child.parentSpanId)
    }

    @Test
    fun `jsonl sink persists one valid JSON object per line`() {
        val tmp = Files.createTempFile("kelemetry-", ".jsonl").toFile()
        try {
            val client = KelemetryClient(sinks = listOf(JsonlFileSink(tmp)))
            client.logAction("one", EventType.CUSTOM)
            client.logAction("two", EventType.HTTP_REQUEST)

            val lines = tmp.readLines().filter { it.isNotBlank() }
            assertEquals(2, lines.size)
            assertTrue(lines[0].contains("\"name\":\"one\""))
            assertTrue(lines[1].contains("\"type\":\"HTTP_REQUEST\""))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `dashboard server serves events snapshot and accepts POST ingest`() {
        val client = KelemetryClient(sinks = emptyList())
        DashboardServer(client, port = 0, staticDir = null).start().use { server ->
            val conn = URL("${server.url}/api/events").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use {
                it.write("""{"traceId":"t1","type":"TOOL_CALL","name":"ping","durationMs":42}""".toByteArray())
            }
            assertEquals(202, conn.responseCode)

            val body = URL("${server.url}/api/events").readText()
            assertTrue(body.contains("\"name\":\"ping\""))
            assertTrue(body.contains("\"totalEvents\":1"))
        }
    }

    @Test
    fun `sqlite sink persists events and prunes records older than 30 days`() {
        val dbFile = Files.createTempFile("kelemetry-retention-", ".db").toFile()
        try {
            val now = System.currentTimeMillis()
            val thirtyOneDaysAgo = now - (31L * 86_400_000L)

            SqliteRetentionSink(dbFile, retentionDays = 30).use { sink ->
                val client = KelemetryClient(sinks = emptyList(), sqliteSink = sink)
                client.log(TraceEvent(traceId = "t-old", type = EventType.CUSTOM, name = "old-event", startMs = thirtyOneDaysAgo))
                client.log(TraceEvent(traceId = "t-new", type = EventType.LLM_CALL, name = "recent-event", startMs = now))
            }

            // Re-open fresh client against same SQLite DB: old event must be pruned automatically
            SqliteRetentionSink(dbFile, retentionDays = 30).use { sink ->
                val reloaded = KelemetryClient(sinks = emptyList(), sqliteSink = sink)
                val names = reloaded.snapshot().events.map { it.name }
                assertEquals(listOf("recent-event"), names)

                reloaded.clear()
                assertEquals(0, sink.loadRecent().size)
            }
        } finally {
            dbFile.delete()
            java.io.File("${dbFile.absolutePath}-wal").delete()
            java.io.File("${dbFile.absolutePath}-shm").delete()
        }
    }

    @Test
    fun `global Kelemetry facade supports init, newTraceId, logAction, and withSpan`() {
        try {
            Kelemetry.init(KelemetryConfig(dbPath = null, consoleLogging = false))
            val traceId = Kelemetry.newTraceId()
            Kelemetry.withSpan("root", traceId = traceId) { root ->
                Kelemetry.logAction(
                    name = "tool:ping",
                    type = EventType.TOOL_CALL,
                    traceId = traceId,
                    sessionId = "sess-1",
                    parentSpanId = root.spanId,
                    durationMs = 12,
                )
            }
            val events = Kelemetry.snapshot().events
            assertEquals(2, events.size)
            assertEquals("sess-1", events.first { it.name == "tool:ping" }.sessionId)
        } finally {
            Kelemetry.shutdown()
        }
    }

    @Test
    fun `timber-style flat logging and tag correlation work without wrappers`() {
        try {
            Kelemetry.init(KelemetryConfig(dbPath = null, consoleLogging = false))
            val t = Kelemetry.tag(traceId = "tr-flat", sessionId = "sess-flat")
            t.i("turn.start")
            t.http("POST /v1/chat/completions", durationMs = 100, statusCode = 200)
            t.llm("gpt-4o-mini", promptTokens = 50, completionTokens = 25, durationMs = 250)
            t.tool("search", durationMs = 30)
            t.e("boom", error = IllegalStateException("fail"))

            val events = Kelemetry.snapshot().events
            assertEquals(5, events.size)
            assertTrue(events.all { it.traceId == "tr-flat" && it.sessionId == "sess-flat" })
            assertEquals(EventStatus.ERROR, events.first { it.name == "boom" }.status)
        } finally {
            Kelemetry.shutdown()
        }
    }
}
