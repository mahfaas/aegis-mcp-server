package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.AegisClientException
import io.github.mahfaas.aegismcp.aegis.AuditEntry
import io.github.mahfaas.aegismcp.aegis.CasePriority
import io.github.mahfaas.aegismcp.aegis.CaseStatus
import io.github.mahfaas.aegismcp.aegis.FlagDecisionRequest
import io.github.mahfaas.aegismcp.aegis.FlagDecisionResult
import io.github.mahfaas.aegismcp.aegis.Verdict
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.modelcontextprotocol.common.McpTransportContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReviewToolsTest {

    private val support = ToolTestSupport()
    private val aegis: AegisClient = mock()
    private lateinit var tools: ReviewTools

    private val created = FlagDecisionResult(
        caseId = 9L,
        transactionId = "tx-42",
        status = CaseStatus.OPEN,
        priority = CasePriority.MEDIUM,
        slaDueAt = Instant.parse("2026-12-09T10:55:00Z"),
        created = true,
    )

    private val decision = AuditEntry(
        id = 42L,
        transactionId = "tx-42",
        accountId = "ACC-998877",
        amount = BigDecimal.TEN,
        verdict = Verdict.APPROVED,
        reasons = emptyList(),
        processedAt = Instant.parse("2026-12-08T18:55:00Z"),
    )

    private val reason = "Customer disputes the transaction"

    @BeforeEach
    fun setUp() {
        // JUnit shares the enclosing instance between the tests of a nested class.
        support.audit.entries.clear()
        whenever(aegis.getDecision(any())).thenReturn(decision)
        tools = ReviewTools(aegis, support.handler)
    }

    @Nested
    @DisplayName("without confirmation")
    inner class Unconfirmed {

        @Test
        fun `does not touch Aegis and tells the agent how to proceed`() {
            val result = tools.flagForReview(McpTransportContext.EMPTY, decisionId = 42L, reason = reason, confirm = null)

            assertTrue(result.isError() == true)
            assertEquals("CONFIRMATION_REQUIRED", support.errorOf(result)["code"])
            assertEquals(
                "Action not executed: flagging a decision for review needs the explicit confirmation of the user.",
                support.errorOf(result)["message"],
            )
            assertTrue((support.errorOf(result)["hint"] as String).contains("confirm=true"))
            verify(aegis, never()).flagForReview(any())
            val entry = support.audit.entries.single()
            assertEquals(AuditOutcome.CONFIRMATION_REQUIRED, entry.outcome)
            assertEquals(42L, entry.decisionId)
        }

        @Test
        fun `treats confirm=false like no confirmation`() {
            val result = tools.flagForReview(McpTransportContext.EMPTY, decisionId = 42L, reason = reason, confirm = false)

            assertEquals("CONFIRMATION_REQUIRED", support.errorOf(result)["code"])
            verify(aegis, never()).flagForReview(any())
        }

        @Test
        fun `reports bad arguments first`() {
            val result = tools.flagForReview(McpTransportContext.EMPTY, decisionId = 42L, reason = "short", confirm = false)

            assertEquals("INVALID_ARGUMENTS", support.errorOf(result)["code"])
            assertEquals(
                "Invalid arguments: reason: must be 10 to 500 characters and say why the decision needs an analyst.",
                support.errorOf(result)["message"],
            )
            assertEquals("decisionId and a reason of 10 to 500 characters are required.", support.errorOf(result)["hint"])
        }
    }

    @Nested
    @DisplayName("with confirmation")
    inner class Confirmed {

        @Test
        fun `flags the decision and records the attempt before and the outcome afterwards`() {
            whenever(aegis.flagForReview(any())).thenReturn(created)

            val result = tools.flagForReview(
                McpTransportContext.EMPTY, decisionId = 42L, reason = "  $reason  ", confirm = true,
            )
            val payload = support.payloadOf(result)

            assertTrue(result.isError() != true)
            assertEquals(9, (payload["caseId"] as Number).toLong())
            assertEquals(true, payload["created"])
            assertEquals("MEDIUM", payload["priority"])
            assertEquals(
                "Aegis opened case 9 with priority MEDIUM. An analyst will review it by 2026-12-09T10:55:00Z.",
                payload["guidance"],
            )
            verify(aegis).flagForReview(FlagDecisionRequest(42L, reason, flaggedBy = "aegis-mcp-server"))
            assertEquals(
                listOf(AuditOutcome.ATTEMPTED, AuditOutcome.EXECUTED),
                support.audit.entries.map { it.outcome },
            )
        }

        @Test
        fun `reports a case that already existed`() {
            whenever(aegis.flagForReview(any())).thenReturn(created.copy(created = false))

            val payload = support.payloadOf(
                tools.flagForReview(McpTransportContext.EMPTY, decisionId = 42L, reason = reason, confirm = true),
            )

            assertEquals(false, payload["created"])
            assertTrue((payload["guidance"] as String).startsWith("Aegis already had case 9"))
        }

        @Test
        fun `keeps the reason out of the audit log in clear when it repeats personal data`() {
            whenever(aegis.flagForReview(any())).thenReturn(created)

            tools.flagForReview(
                McpTransportContext.EMPTY, decisionId = 42L, reason = "Card of ACC-998877 was stolen", confirm = true,
            )

            val attempt = support.audit.entries.first()
            assertFalse(attempt.argsMasked.contains("ACC-998877"), attempt.argsMasked)
            assertTrue(attempt.argsMasked.contains("****8877"))
        }

        @Test
        fun `does not act on a reason that is too short`() {
            val result = tools.flagForReview(McpTransportContext.EMPTY, decisionId = 42L, reason = "too short", confirm = true)

            assertTrue(result.isError() == true)
            verify(aegis, never()).flagForReview(any())
            assertEquals(listOf(AuditOutcome.VALIDATION_FAILED), support.audit.entries.map { it.outcome })
        }

        @Test
        fun `does not record an attempt for a decision Aegis does not have`() {
            whenever(aegis.getDecision(99L)).thenThrow(AegisClientException.NotFound("decision 99"))

            val result = tools.flagForReview(
                McpTransportContext.EMPTY, decisionId = 99L, reason = reason, confirm = true,
            )

            assertTrue(result.isError() == true)
            assertEquals("NOT_FOUND", support.errorOf(result)["code"])
            verify(aegis, never()).flagForReview(any())
            assertEquals(listOf(AuditOutcome.NOT_FOUND), support.audit.entries.map { it.outcome })
        }

        @Test
        fun `records a failed attempt as such`() {
            whenever(aegis.flagForReview(any())).thenThrow(AegisClientException.UpstreamFailed(503))

            val result = tools.flagForReview(
                McpTransportContext.EMPTY, decisionId = 42L, reason = reason, confirm = true,
            )

            assertTrue(result.isError() == true)
            assertEquals(listOf(AuditOutcome.ATTEMPTED, AuditOutcome.FAILED), support.audit.entries.map { it.outcome })
        }
    }
}
