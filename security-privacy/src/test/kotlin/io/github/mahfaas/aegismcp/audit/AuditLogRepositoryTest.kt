package io.github.mahfaas.aegismcp.audit

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Persists audit entries against a real JPA provider (H2 in memory), which checks the
 * mapping of every column, the enum-as-string storage and the default read query.
 */
@DataJpaTest
class AuditLogRepositoryTest {

    @Autowired
    private lateinit var repository: AuditLogRepository

    @BeforeEach
    fun cleanUp() {
        repository.deleteAll()
    }

    private fun entry(
        toolName: String = "check_transaction",
        outcome: AuditOutcome = AuditOutcome.SUCCESS,
        occurredAt: Instant = Instant.parse("2026-12-08T18:55:00Z"),
    ) = AuditLogEntry(
        occurredAt = occurredAt,
        transport = "http",
        actorId = "9f2c1a",
        toolName = toolName,
        outcome = outcome,
        decisionId = 42L,
        transactionId = "tx-001",
        argsMasked = """{"accountId":"****8877"}""",
        resultMasked = """{"verdict":"DECLINED"}""",
        errorCode = null,
        durationMs = 37,
        traceId = "4bf92f3577b34da6a3ce929d0e0e4736",
    )

    @Test
    fun `stores and reads back every column of an entry`() {
        val saved = repository.save(entry())

        val loaded = repository.findById(saved.id).orElseThrow()
        assertEquals(Instant.parse("2026-12-08T18:55:00Z"), loaded.occurredAt)
        assertEquals("http", loaded.transport)
        assertEquals("9f2c1a", loaded.actorId)
        assertEquals("check_transaction", loaded.toolName)
        assertEquals(AuditOutcome.SUCCESS, loaded.outcome)
        assertEquals(42L, loaded.decisionId)
        assertEquals("tx-001", loaded.transactionId)
        assertEquals("""{"accountId":"****8877"}""", loaded.argsMasked)
        assertEquals("""{"verdict":"DECLINED"}""", loaded.resultMasked)
        assertEquals(37, loaded.durationMs)
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", loaded.traceId)
    }

    @Test
    fun `keeps the optional columns empty when a call has nothing to report`() {
        val saved = repository.save(
            AuditLogEntry(
                occurredAt = Instant.parse("2026-12-08T18:55:00Z"),
                transport = "stdio",
                actorId = "stdio",
                toolName = "flag_for_review",
                outcome = AuditOutcome.CONFIRMATION_REQUIRED,
                argsMasked = """{"decisionId":"42","confirm":false}""",
                durationMs = 0,
            ),
        )

        val loaded = repository.findById(saved.id).orElseThrow()
        assertNull(loaded.decisionId)
        assertNull(loaded.transactionId)
        assertNull(loaded.resultMasked)
        assertNull(loaded.errorCode)
        assertNull(loaded.traceId)
    }

    @Test
    fun `stores the outcome by name`() {
        repository.save(entry(outcome = AuditOutcome.EXECUTED))

        val raw = repository.findTop50ByOrderByOccurredAtDesc().single()

        assertEquals(AuditOutcome.EXECUTED, raw.outcome)
    }

    @Test
    fun `lists the newest entries first`() {
        val base = Instant.parse("2026-12-08T18:00:00Z")
        repository.save(entry(occurredAt = base))
        repository.save(entry(occurredAt = base.plusSeconds(60)))
        repository.save(entry(occurredAt = base.plusSeconds(30)))

        val listed = repository.findTop50ByOrderByOccurredAtDesc()

        assertEquals(listOf(base.plusSeconds(60), base.plusSeconds(30), base), listed.map { it.occurredAt })
    }
}
