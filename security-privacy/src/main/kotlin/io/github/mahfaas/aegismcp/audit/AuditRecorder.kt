package io.github.mahfaas.aegismcp.audit

import org.slf4j.LoggerFactory
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Writes entries of the audit log.
 *
 * A failing write never throws into the tool call. [recordNow] reports the outcome so
 * that a mutating tool can refuse to act when its attempt cannot be recorded, while
 * [record] stays fire-and-forget for read-only tools.
 */
interface AuditRecorder {

    /** Persists the entry before returning. */
    fun recordNow(entry: AuditLogEntry): Boolean

    /** Hands the entry to a background writer and returns at once. */
    fun record(entry: AuditLogEntry)
}

/** Writes straight to the repository on the calling thread. */
class RepositoryAuditRecorder(
    private val repository: AuditLogRepository,
) : AuditRecorder {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun record(entry: AuditLogEntry) {
        recordNow(entry)
    }

    override fun recordNow(entry: AuditLogEntry): Boolean =
        try {
            repository.save(entry)
            true
        } catch (e: RuntimeException) {
            // The entry carries only masked values, so the exception cannot leak personal data here.
            log.error("Audit entry for tool '{}' could not be written", entry.toolName, e)
            false
        }
}

/**
 * Moves audit writes off the calling thread.
 *
 * The queue is bounded on purpose. When it is full — the database is slow or down —
 * the entry is written on the calling thread instead of being dropped: a slower tool
 * call is acceptable, a missing audit record is not.
 */
class AsyncAuditRecorder(
    private val delegate: AuditRecorder,
    private val executor: ExecutorService = newExecutor(),
) : AuditRecorder, AutoCloseable {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun record(entry: AuditLogEntry) {
        try {
            executor.execute { delegate.recordNow(entry) }
        } catch (e: RejectedExecutionException) {
            log.warn("Audit queue is full, writing the entry for tool '{}' on the calling thread", entry.toolName)
            delegate.recordNow(entry)
        }
    }

    override fun recordNow(entry: AuditLogEntry): Boolean = delegate.recordNow(entry)

    /** Stops the background writer. Entries already queued are still written. */
    override fun close() {
        executor.shutdown()
    }

    companion object {
        /** How many entries may wait to be written before calls fall back to writing themselves. */
        const val QUEUE_CAPACITY = 256

        fun newExecutor(): ExecutorService {
            val counter = AtomicInteger()
            val threadFactory = ThreadFactory { runnable ->
                Thread(runnable, "audit-writer-${counter.incrementAndGet()}").apply { isDaemon = true }
            }
            return ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(QUEUE_CAPACITY),
                threadFactory,
            )
        }
    }
}

/** Used when the audit log is switched off; forgets every entry and says so to mutating tools. */
object DisabledAuditRecorder : AuditRecorder {
    override fun recordNow(entry: AuditLogEntry): Boolean = false
    override fun record(entry: AuditLogEntry) = Unit
}
