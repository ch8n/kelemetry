package io.kelemetry

import kotlinx.serialization.encodeToString
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

fun interface TraceSink {
    fun emit(event: TraceEvent)
}

/** Thread-safe bounded ring buffer powering the live dashboard snapshot API. */
class InMemoryRingBufferSink(
    private val capacity: Int = 500,
) : TraceSink {
    private val lock = ReentrantReadWriteLock()
    private val buffer = ArrayDeque<TraceEvent>(capacity)

    override fun emit(event: TraceEvent) = lock.write {
        if (buffer.size >= capacity) {
            buffer.removeFirst()
        }
        buffer.addLast(event)
    }

    fun snapshot(): List<TraceEvent> = lock.read {
        buffer.toList().asReversed()
    }

    fun clear() = lock.write {
        buffer.clear()
    }
}

/** Append-only JSONL sink for durable local audit trails and replay. */
class JsonlFileSink(
    private val file: File,
) : TraceSink {
    private val lock = Any()

    init {
        file.parentFile?.mkdirs()
    }

    override fun emit(event: TraceEvent) {
        val line = KelemetryJson.encodeToString(event)
        synchronized(lock) {
            file.appendText(line + "\n")
        }
    }
}

/** Compact structured stdout sink for terminal debugging. */
class ConsoleSink(
    private val printer: (String) -> Unit = { println(it) },
) : TraceSink {
    override fun emit(event: TraceEvent) {
        val tokens = if (event.promptTokens + event.completionTokens > 0) {
            " tok=${event.promptTokens}+${event.completionTokens}"
        } else {
            ""
        }
        val err = event.error?.let { " err=$it" }.orEmpty()
        printer(
            "[kelemetry] ${event.level} ${event.type} ${event.name} " +
                "status=${event.status} dur=${event.durationMs}ms trace=${event.traceId.take(8)}$tokens$err"
        )
    }
}
