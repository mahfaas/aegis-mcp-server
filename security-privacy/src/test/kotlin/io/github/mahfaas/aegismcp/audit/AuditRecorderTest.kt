package io.github.mahfaas.aegismcp.audit

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AuditRecorderTest {

    private fun entry(toolName: String = "check_transaction") = AuditLogEntry(
        occurredAt = Instant.EPOCH,
        transport = "http",
        actorId = "9f2c1a",
        toolName = toolName,
        outcome = AuditOutcome.SUCCESS,
        argsMasked = "{}",
        durationMs = 1,
    )

    /** Delegate that remembers every write and the thread it happened on. */
    private class RecordingDelegate : AuditRecorder {
        val threads = CopyOnWriteArrayList<Pair<String, String>>()
        val written = CopyOnWriteArrayList<AuditLogEntry>()

        /** When set, writes of the tool with this name block until [release] is counted down. */
        @Volatile
        var blockingTool: String? = null

        val release = CountDownLatch(1)
        val blocked = CountDownLatch(1)

        override fun recordNow(entry: AuditLogEntry): Boolean {
            if (entry.toolName == blockingTool) {
                blocked.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            threads += entry.toolName to Thread.currentThread().name
            written += entry
            return true
        }

        override fun record(entry: AuditLogEntry) {
            recordNow(entry)
        }
    }

    private fun await(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    @Nested
    @DisplayName("RepositoryAuditRecorder")
    inner class RepositoryRecorder {

        @Test
        fun `saves the entry through the repository`() {
            val repository: AuditLogRepository = mock()
            val entry = entry()

            assertTrue(RepositoryAuditRecorder(repository).recordNow(entry))

            verify(repository).save(entry)
        }

        @Test
        fun `reports a failed write instead of throwing into the tool call`() {
            val repository: AuditLogRepository = mock()
            whenever(repository.save(any<AuditLogEntry>())).thenThrow(IllegalStateException("connection refused"))

            assertFalse(RepositoryAuditRecorder(repository).recordNow(entry()))
        }
    }

    @Nested
    @DisplayName("AsyncAuditRecorder")
    inner class AsyncRecorder {

        @Test
        fun `record writes on the background writer and returns before the write`() {
            val delegate = RecordingDelegate()
            val recorder = AsyncAuditRecorder(delegate)
            try {
                recorder.record(entry())

                assertTrue(await { delegate.written.size == 1 })
                val (tool, thread) = delegate.threads.single()
                assertEquals("check_transaction", tool)
                assertEquals("audit-writer-1", thread)
                assertNotEquals(Thread.currentThread().name, thread)
            } finally {
                recorder.close()
            }
        }

        @Test
        fun `recordNow writes on the calling thread`() {
            val delegate = RecordingDelegate()
            val recorder = AsyncAuditRecorder(delegate)
            try {
                assertTrue(recorder.recordNow(entry()))

                assertEquals(Thread.currentThread().name, delegate.threads.single().second)
            } finally {
                recorder.close()
            }
        }

        @Test
        fun `record writes on the calling thread when the queue is full`() {
            val delegate = RecordingDelegate().apply { blockingTool = "first" }
            val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1))
            val recorder = AsyncAuditRecorder(delegate, executor)
            try {
                recorder.record(entry("first"))
                assertTrue(delegate.blocked.await(5, TimeUnit.SECONDS), "the writer never picked up the first entry")
                recorder.record(entry("second"))

                recorder.record(entry("third"))

                assertEquals("third", delegate.written.last().toolName)
                assertEquals(Thread.currentThread().name, delegate.threads.last { it.first == "third" }.second)
            } finally {
                delegate.release.countDown()
                recorder.close()
            }
            assertTrue(await { delegate.written.map { it.toolName }.containsAll(listOf("first", "second", "third")) })
        }

        @Test
        fun `recordNow reports what the delegate reports`() {
            val recorder = AsyncAuditRecorder(DisabledAuditRecorder)

            assertFalse(recorder.recordNow(entry()))
        }
    }

    @Nested
    @DisplayName("DisabledAuditRecorder")
    inner class DisabledRecorder {

        @Test
        fun `forgets entries and reports that nothing was written`() {
            val entry = entry()

            DisabledAuditRecorder.record(entry)

            assertFalse(DisabledAuditRecorder.recordNow(entry))
        }
    }
}
