package io.kelemetry

import kotlinx.serialization.encodeToString
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger

private const val MS_PER_DAY = 86_400_000L

/**
 * Embedded SQLite sink that persists [TraceEvent]s across restarts and
 * automatically enforces a rolling retention window (default: 30 days max).
 */
class SqliteRetentionSink(
    val dbFile: File,
    val retentionDays: Int = 30,
    private val pruneEveryNWrites: Int = 100,
) : TraceSink, AutoCloseable {

    private val lock = Any()
    private val writeCounter = AtomicInteger(0)
    private val connection: Connection

    init {
        require(retentionDays > 0) { "retentionDays must be > 0" }
        dbFile.parentFile?.mkdirs()
        connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL;")
            st.execute("PRAGMA synchronous=NORMAL;")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS events (
                    id TEXT PRIMARY KEY,
                    trace_id TEXT NOT NULL,
                    span_id TEXT NOT NULL,
                    parent_span_id TEXT,
                    type TEXT NOT NULL,
                    name TEXT NOT NULL,
                    level TEXT NOT NULL,
                    status TEXT NOT NULL,
                    start_ms INTEGER NOT NULL,
                    duration_ms INTEGER NOT NULL,
                    attributes_json TEXT NOT NULL,
                    prompt_tokens INTEGER NOT NULL,
                    completion_tokens INTEGER NOT NULL,
                    cost_usd REAL NOT NULL,
                    error TEXT
                )
                """.trimIndent()
            )
            st.execute("CREATE INDEX IF NOT EXISTS idx_events_start_ms ON events(start_ms DESC);")
        }
        pruneExpired()
    }

    override fun emit(event: TraceEvent) {
        synchronized(lock) {
            val sql = """
                INSERT OR REPLACE INTO events (
                    id, trace_id, span_id, parent_span_id, type, name, level, status,
                    start_ms, duration_ms, attributes_json, prompt_tokens,
                    completion_tokens, cost_usd, error
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
            connection.prepareStatement(sql).use { ps ->
                ps.setString(1, event.id)
                ps.setString(2, event.traceId)
                ps.setString(3, event.spanId)
                ps.setString(4, event.parentSpanId)
                ps.setString(5, event.type.name)
                ps.setString(6, event.name)
                ps.setString(7, event.level.name)
                ps.setString(8, event.status.name)
                ps.setLong(9, event.startMs)
                ps.setLong(10, event.durationMs)
                ps.setString(11, KelemetryJson.encodeToString(event.attributes))
                ps.setInt(12, event.promptTokens)
                ps.setInt(13, event.completionTokens)
                ps.setDouble(14, event.costUsd)
                ps.setString(15, event.error)
                ps.executeUpdate()
            }
            if (writeCounter.incrementAndGet() % pruneEveryNWrites == 0) {
                pruneExpiredLocked(System.currentTimeMillis())
            }
        }
    }

    /** Deletes all rows older than [retentionDays] and returns count deleted. */
    fun pruneExpired(nowMs: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        pruneExpiredLocked(nowMs)
    }

    private fun pruneExpiredLocked(nowMs: Long): Int {
        val cutoffMs = nowMs - (retentionDays * MS_PER_DAY)
        connection.prepareStatement("DELETE FROM events WHERE start_ms < ?").use { ps ->
            ps.setLong(1, cutoffMs)
            return ps.executeUpdate()
        }
    }

    /** Loads newest [limit] events within the active [retentionDays] window. */
    fun loadRecent(limit: Int = 500, nowMs: Long = System.currentTimeMillis()): List<TraceEvent> = synchronized(lock) {
        val cutoffMs = nowMs - (retentionDays * MS_PER_DAY)
        val out = mutableListOf<TraceEvent>()
        val sql = """
            SELECT id, trace_id, span_id, parent_span_id, type, name, level, status,
                   start_ms, duration_ms, attributes_json, prompt_tokens,
                   completion_tokens, cost_usd, error
            FROM events
            WHERE start_ms >= ?
            ORDER BY start_ms DESC
            LIMIT ?
        """.trimIndent()
        connection.prepareStatement(sql).use { ps ->
            ps.setLong(1, cutoffMs)
            ps.setInt(2, limit)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val attrs = runCatching {
                        KelemetryJson.decodeFromString<Map<String, String>>(rs.getString(11))
                    }.getOrDefault(emptyMap())
                    out.add(
                        TraceEvent(
                            id = rs.getString(1),
                            traceId = rs.getString(2),
                            spanId = rs.getString(3),
                            parentSpanId = rs.getString(4),
                            type = EventType.valueOf(rs.getString(5)),
                            name = rs.getString(6),
                            level = LogLevel.valueOf(rs.getString(7)),
                            status = EventStatus.valueOf(rs.getString(8)),
                            startMs = rs.getLong(9),
                            durationMs = rs.getLong(10),
                            attributes = attrs,
                            promptTokens = rs.getInt(12),
                            completionTokens = rs.getInt(13),
                            costUsd = rs.getDouble(14),
                            error = rs.getString(15),
                        )
                    )
                }
            }
        }
        out
    }

    fun clear() = synchronized(lock) {
        connection.createStatement().use { it.execute("DELETE FROM events") }
    }

    override fun close() = synchronized(lock) {
        runCatching { connection.close() }
        Unit
    }
}
