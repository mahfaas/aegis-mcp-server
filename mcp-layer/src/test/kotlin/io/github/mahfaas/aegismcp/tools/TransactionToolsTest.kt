package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.AegisClientException
import io.github.mahfaas.aegismcp.aegis.AuditEntry
import io.github.mahfaas.aegismcp.aegis.TransactionCheckRequest
import io.github.mahfaas.aegismcp.aegis.TransactionDecision
import io.github.mahfaas.aegismcp.aegis.Verdict
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.Mockito.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransactionToolsTest {

    private val support = ToolTestSupport()
    private val aegis: AegisClient = mock()
    private lateinit var tools: TransactionTools

    private val evaluatedAt = Instant.parse("2026-12-08T18:55:00Z")

    @BeforeEach
    fun setUp() {
        tools = TransactionTools(aegis, support.handler)
    }

    private fun decision(vararg reasons: String) = TransactionDecision(
        decisionId = 42L,
        transactionId = "tx-001",
        accountId = "ACC-998877",
        amount = BigDecimal("1500.00"),
        currency = "USD",
        verdict = Verdict.DECLINED,
        riskScore = 100,
        reasons = reasons.toList(),
        processedAt = evaluatedAt,
    )

    private fun check(
        transactionId: String? = "tx-001",
        accountId: String = "ACC-998877",
        cardBin: String = "411111",
        amount: BigDecimal = BigDecimal("1500.00"),
        currency: String = "USD",
        country: String = "US",
        timestamp: String? = "2026-12-08T18:54:59Z",
        sourceIp: String? = "203.0.113.10",
    ): CallToolResult = tools.checkTransaction(
        McpTransportContext.EMPTY, transactionId, accountId, cardBin, amount, currency, country, timestamp,
        merchantId = "MCH-001", merchantCategory = "electronics", sourceIp = sourceIp,
    )

    @Nested
    @DisplayName("a new transaction")
    inner class NewTransaction {

        @Test
        fun `submits the transaction to Aegis and answers with the decision`() {
            whenever(aegis.checkTransaction(any())).thenReturn(
                decision("[BLACKLIST] Card BIN 411111 is blacklisted", "[VELOCITY] Account ACC-998877 exceeded the limit"),
            )

            val result = check()
            val payload = support.payloadOf(result)

            assertTrue(result.isError() != true)
            assertEquals(false, payload["alreadyEvaluated"])
            assertEquals(42, (payload["decisionId"] as Number).toLong())
            assertEquals("tx-001", payload["transactionId"])
            assertEquals("****8877", payload["accountId"])
            assertEquals(1500.0, (payload["amount"] as Number).toDouble())
            assertEquals("DECLINED", payload["verdict"])
            assertEquals(100, (payload["riskScore"] as Number).toInt())
            assertEquals("2026-12-08T18:55:00Z", payload["evaluatedAt"])
            assertFalse((payload["guidance"] as String).isBlank())
        }

        @Test
        fun `passes every argument to Aegis`() {
            whenever(aegis.checkTransaction(any())).thenReturn(decision())

            check()

            verify(aegis).checkTransaction(
                TransactionCheckRequest(
                    transactionId = "tx-001",
                    accountId = "ACC-998877",
                    cardBin = "411111",
                    amount = BigDecimal("1500.00"),
                    currency = "USD",
                    country = "US",
                    timestamp = Instant.parse("2026-12-08T18:54:59Z"),
                    merchantId = "MCH-001",
                    merchantCategory = "electronics",
                    sourceIp = "203.0.113.10",
                ),
            )
        }

        @Test
        fun `never lets personal data into the answer`() {
            whenever(aegis.checkTransaction(any())).thenReturn(
                decision("[BLACKLIST] Card BIN 411111 is blacklisted", "[VELOCITY] Account ACC-998877 exceeded the limit"),
            )

            val text = support.textOf(check())

            assertFalse(text.contains("ACC-998877"), text)
            assertFalse(text.contains("411111"), text)
            assertFalse(text.contains("203.0.113.10"), text)
            assertTrue(text.contains("Card BIN 41**** is blacklisted"), text)
            assertTrue(text.contains("Account ****8877 exceeded the limit"), text)
        }

        @Test
        fun `lists the rules that fired in the order of the engine`() {
            whenever(aegis.checkTransaction(any())).thenReturn(
                decision("[BLACKLIST] Card BIN 411111 is blacklisted", "[GEO_VELOCITY] impossible travel"),
            )

            val rules = support.payloadOf(check())["triggeredRules"] as List<*>

            assertEquals(listOf("BLACKLIST", "GEO_VELOCITY"), rules.map { (it as Map<*, *>)["rule"] })
            assertEquals("impossible travel", (rules[1] as Map<*, *>)["explanation"])
        }

        @Test
        fun `generates an idempotency key when the agent gives none`() {
            whenever(aegis.checkTransaction(any())).thenReturn(decision())

            check(transactionId = null)

            val request = org.mockito.kotlin.argumentCaptor<TransactionCheckRequest> {}
            verify(aegis).checkTransaction(request.capture())
            val generated = request.firstValue.transactionId
            assertEquals(36, generated.length)
            assertEquals(true, try { java.util.UUID.fromString(generated); true } catch (_: Exception) { false })
        }

        @Test
        fun `records the decision and the transaction in the audit log`() {
            whenever(aegis.checkTransaction(any())).thenReturn(decision())

            check()

            val entry = support.audit.entries.single()
            assertEquals("check_transaction", entry.toolName)
            assertEquals(AuditOutcome.SUCCESS, entry.outcome)
            assertEquals(42L, entry.decisionId)
            assertEquals("tx-001", entry.transactionId)
            assertFalse(entry.argsMasked.contains("ACC-998877"))
        }
    }

    @Nested
    @DisplayName("invalid arguments")
    inner class InvalidArguments {

        @Test
        fun `rejects a wrong card BIN before calling Aegis`() {
            val result = check(cardBin = "41111")

            assertTrue(result.isError() == true)
            assertEquals("INVALID_ARGUMENTS", support.errorOf(result)["code"])
            assertEquals(
                "Invalid arguments: cardBin: must be the first 6 digits of the card.",
                support.errorOf(result)["message"],
            )
            verify(aegis, never()).checkTransaction(any())
            assertEquals(AuditOutcome.VALIDATION_FAILED, support.audit.entries.single().outcome)
        }

        @Test
        fun `rejects a timestamp without a time zone`() {
            val result = check(timestamp = "2026-12-08T18:54:59")

            assertTrue(result.isError() == true)
            assertTrue((support.errorOf(result)["message"] as String).contains("timestamp: must be an ISO-8601 instant"))
        }

        @Test
        fun `rejects a non-positive amount`() {
            val result = check(amount = BigDecimal.ZERO)

            assertEquals("Invalid arguments: amount: must be a positive amount.", support.errorOf(result)["message"])
        }
    }

    @Nested
    @DisplayName("a transaction that was evaluated before")
    inner class AlreadyEvaluated {

        @Test
        fun `returns the earlier decision instead of failing`() {
            whenever(aegis.checkTransaction(any())).thenThrow(AegisClientException.DuplicateTransaction("tx-001"))
            whenever(aegis.findDecisionByTransactionId("tx-001")).thenReturn(
                AuditEntry(7L, "tx-001", "ACC-998877", BigDecimal("1500.00"), Verdict.APPROVED, emptyList(), evaluatedAt),
            )

            val result = check()
            val payload = support.payloadOf(result)

            assertTrue(result.isError() != true)
            assertEquals(true, payload["alreadyEvaluated"])
            assertEquals(7, (payload["decisionId"] as Number).toLong())
            assertEquals("APPROVED", payload["verdict"])
            assertNull(payload["riskScore"])
            assertEquals("****8877", payload["accountId"])
            assertEquals(7L, support.audit.entries.single().decisionId)
        }

        @Test
        fun `reports a decision that can no longer be found`() {
            whenever(aegis.checkTransaction(any())).thenThrow(AegisClientException.DuplicateTransaction("tx-001"))
            whenever(aegis.findDecisionByTransactionId("tx-001")).thenReturn(null)

            val result = check()

            assertTrue(result.isError() == true)
            assertEquals("ALREADY_EVALUATED", support.errorOf(result)["code"])
        }
    }

    @Nested
    @DisplayName("failures of Aegis")
    inner class UpstreamFailures {

        @Test
        fun `reports a failure of the engine without inventing a verdict`() {
            whenever(aegis.checkTransaction(any())).thenThrow(AegisClientException.UpstreamFailed(503))

            val result = check()

            assertTrue(result.isError() == true)
            assertEquals("AEGIS_FAILED", support.errorOf(result)["code"])
            assertFalse(support.textOf(result).contains("DECLINED"))
            assertEquals(AuditOutcome.FAILED, support.audit.entries.single().outcome)
        }

        @Test
        fun `tells the agent that repeating a timed-out call is safe`() {
            whenever(aegis.checkTransaction(any())).thenThrow(AegisClientException.Unavailable(java.net.SocketTimeoutException("timed out")))

            val result = check()

            assertEquals("AEGIS_UNAVAILABLE", support.errorOf(result)["code"])
            assertTrue((support.errorOf(result)["hint"] as String).contains("safe to repeat"))
        }
    }
}
