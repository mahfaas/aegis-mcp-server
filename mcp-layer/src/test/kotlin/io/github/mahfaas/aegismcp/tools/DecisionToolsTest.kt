package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AccountActivity
import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.AegisClientException
import io.github.mahfaas.aegismcp.aegis.AuditEntry
import io.github.mahfaas.aegismcp.aegis.RecentDecision
import io.github.mahfaas.aegismcp.aegis.RuleInfo
import io.github.mahfaas.aegismcp.aegis.RuleTriggerCount
import io.github.mahfaas.aegismcp.aegis.Verdict
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.modelcontextprotocol.common.McpTransportContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DecisionToolsTest {

    private val support = ToolTestSupport()
    private val aegis: AegisClient = mock()
    private lateinit var tools: DecisionTools

    private val evaluatedAt = Instant.parse("2026-12-08T18:55:00Z")

    @BeforeEach
    fun setUp() {
        // JUnit shares the enclosing instance between the tests of a nested class.
        support.audit.entries.clear()
        tools = DecisionTools(aegis, support.handler)
    }

    private fun entry(vararg reasons: String, verdict: Verdict = Verdict.DECLINED) = AuditEntry(
        id = 42L,
        transactionId = "tx-001",
        accountId = "ACC-998877",
        amount = BigDecimal("1500.00"),
        verdict = verdict,
        reasons = reasons.toList(),
        processedAt = evaluatedAt,
    )

    @Nested
    @DisplayName("explain_decision")
    inner class Explain {

        @Test
        fun `explains a decision by id`() {
            whenever(aegis.getDecision(42L)).thenReturn(entry("[BLACKLIST] Card BIN 411111 is blacklisted"))
            whenever(aegis.listRules()).thenReturn(
                listOf(RuleInfo("BLACKLIST", 10, "Declines blacklisted IPs and card BINs.", emptyMap())),
            )

            val result = tools.explainDecision(McpTransportContext.EMPTY, decisionId = 42L, transactionId = null)
            val payload = support.payloadOf(result)

            assertTrue(result.isError() != true)
            assertEquals(42, (payload["decisionId"] as Number).toLong())
            assertEquals("****8877", payload["accountId"])
            assertEquals("DECLINED", payload["verdict"])
            val rules = payload["triggeredRules"] as List<*>
            assertEquals("BLACKLIST", (rules[0] as Map<*, *>)["rule"])
            assertEquals("Declines blacklisted IPs and card BINs.", (rules[0] as Map<*, *>)["description"])
            assertEquals("Card BIN 41**** is blacklisted", (rules[0] as Map<*, *>)["explanation"])
            assertEquals(
                "Aegis declined the transaction (decision 42, 1500.00 2026-12-08T18:55:00Z). " +
                    "The rules that fired were BLACKLIST. BLACKLIST: Card BIN 41**** is blacklisted.",
                payload["summary"],
            )
            assertEquals(42L, support.audit.entries.single().decisionId)
        }

        @Test
        fun `looks the decision up by transaction id`() {
            whenever(aegis.findDecisionByTransactionId("tx-001")).thenReturn(entry())

            val payload = support.payloadOf(tools.explainDecision(McpTransportContext.EMPTY, decisionId = null, transactionId = "tx-001"))

            assertEquals(42, (payload["decisionId"] as Number).toLong())
        }

        @Test
        fun `reports a transaction that was never evaluated`() {
            whenever(aegis.findDecisionByTransactionId("tx-404")).thenReturn(null)

            val result = tools.explainDecision(McpTransportContext.EMPTY, decisionId = null, transactionId = "tx-404")

            assertTrue(result.isError() == true)
            assertEquals("NOT_FOUND", support.errorOf(result)["code"])
            assertEquals("tx-404", support.audit.entries.single().transactionId)
        }

        @Test
        fun `refuses a call without any id`() {
            val result = tools.explainDecision(McpTransportContext.EMPTY, decisionId = null, transactionId = " ")

            assertTrue(result.isError() == true)
            assertEquals("INVALID_ARGUMENTS", support.errorOf(result)["code"])
            verify(aegis, never()).getDecision(any())
        }

        @Test
        fun `describes an approval without rules`() {
            whenever(aegis.getDecision(7L)).thenReturn(entry(verdict = Verdict.APPROVED))
            whenever(aegis.listRules()).thenReturn(emptyList())

            val payload = support.payloadOf(tools.explainDecision(McpTransportContext.EMPTY, decisionId = 7L, transactionId = null))

            assertEquals("Aegis approved the transaction (decision 42, 1500.00 2026-12-08T18:55:00Z). No rule fired.", payload["summary"])
        }

        @Test
        fun `keeps explaining when the rule inventory is unavailable`() {
            whenever(aegis.getDecision(42L)).thenReturn(entry("[VELOCITY] Account ACC-998877 exceeded the limit"))
            whenever(aegis.listRules()).thenThrow(AegisClientException.UpstreamFailed(503))

            val payload = support.payloadOf(tools.explainDecision(McpTransportContext.EMPTY, decisionId = 42L, transactionId = null))

            val rules = payload["triggeredRules"] as List<*>
            assertNull((rules[0] as Map<*, *>)["description"])
            assertEquals("Account ****8877 exceeded the limit", (rules[0] as Map<*, *>)["explanation"])
        }

        @Test
        fun `refuses a non-positive decision id`() {
            val result = tools.explainDecision(McpTransportContext.EMPTY, decisionId = 0L, transactionId = null)

            assertEquals("Invalid arguments: decisionId: must be a positive id.", support.errorOf(result)["message"])
        }
    }

    @Nested
    @DisplayName("get_account_activity")
    inner class Activity {

        private fun activity(
            total: Long = 6,
            declined: Long = 2,
            review: Long = 1,
            declineRate: Double = 2.0 / 6,
        ) = AccountActivity(
            accountId = "ACC-998877",
            windowStart = Instant.parse("2026-12-07T12:00:00Z"),
            windowEnd = Instant.parse("2026-12-08T12:00:00Z"),
            totalCount = total,
            approvedCount = total - declined - review,
            declinedCount = declined,
            manualReviewCount = review,
            declineRate = declineRate,
            totalAmount = BigDecimal("9000.00"),
            averageAmount = if (total == 0L) null else BigDecimal("1500.00"),
            maxAmount = if (total == 0L) null else BigDecimal("4000.00"),
            firstSeenAt = if (total == 0L) null else Instant.parse("2026-12-07T15:00:00Z"),
            lastSeenAt = if (total == 0L) null else evaluatedAt,
            topTriggeredRules = listOf(RuleTriggerCount("VELOCITY", 3)),
            recentDecisions = listOf(RecentDecision(42L, Verdict.DECLINED, BigDecimal("4000.00"), evaluatedAt)),
        )

        @ParameterizedTest(name = "{0} -> {1} hours")
        @CsvSource("1h, 1", "24h, 24", "7d, 168", "30d, 720")
        fun `maps the window onto hours`(window: String, hours: Int) {
            whenever(aegis.getAccountActivity("ACC-998877", hours)).thenReturn(activity())

            tools.getAccountActivity(McpTransportContext.EMPTY, accountId = "ACC-998877", window = window)

            verify(aegis).getAccountActivity("ACC-998877", hours)
        }

        @Test
        fun `reports the activity with masked account and latest decision ids`() {
            whenever(aegis.getAccountActivity("ACC-998877", 24)).thenReturn(activity())
            whenever(aegis.listRules()).thenReturn(listOf(RuleInfo("VELOCITY", 30, "Too many transactions.", emptyMap())))

            val result = tools.getAccountActivity(McpTransportContext.EMPTY, accountId = "ACC-998877", window = "24h")
            val payload = support.payloadOf(result)

            assertTrue(result.isError() != true)
            assertEquals("****8877", payload["accountId"])
            assertEquals("24h", payload["window"])
            assertEquals(6, (payload["totalCount"] as Number).toLong())
            assertEquals(
                "Aegis recorded 6 decision(s) in the last 24h: 3 approved, 2 declined, 1 sent to manual review; decline rate 33%. " +
                    "Amounts are summed across currencies. At least one decision is waiting for an analyst. " +
                    "The latest decision ids can be passed to explain_decision.",
                payload["assessment"],
            )
            val recent = payload["recentDecisions"] as List<*>
            assertEquals(42, ((recent[0] as Map<*, *>)["decisionId"] as Number).toLong())
            assertEquals("Too many transactions.", ((payload["topTriggeredRules"] as List<*>)[0] as Map<*, *>)["description"])
            assertFalse(support.textOf(result).contains("ACC-998877"))
        }

        @Test
        fun `calls out a high decline rate`() {
            whenever(aegis.getAccountActivity("ACC-998877", 24)).thenReturn(activity(total = 4, declined = 2, review = 0, declineRate = 0.5))
            whenever(aegis.listRules()).thenReturn(emptyList())

            val assessment = support.payloadOf(
                tools.getAccountActivity(McpTransportContext.EMPTY, accountId = "ACC-998877", window = "24h"),
            )["assessment"] as String

            assertTrue(assessment.contains("The decline rate is high."), assessment)
        }

        @Test
        fun `says so when the account has no decisions`() {
            whenever(aegis.getAccountActivity("ACC-404", 168)).thenReturn(activity(total = 0, declined = 0, review = 0, declineRate = 0.0))

            val payload = support.payloadOf(
                tools.getAccountActivity(McpTransportContext.EMPTY, accountId = "ACC-404", window = "7d"),
            )

            assertEquals("Aegis recorded no decisions for this account in the last 7d.", payload["assessment"])
            assertNull(payload["averageAmount"])
        }

        @Test
        fun `rejects an unknown window`() {
            val result = tools.getAccountActivity(McpTransportContext.EMPTY, accountId = "ACC-998877", window = "2d")

            assertTrue(result.isError() == true)
            assertEquals("Invalid arguments: window: must be one of 1h, 24h, 7d, 30d.", support.errorOf(result)["message"])
            verify(aegis, never()).getAccountActivity(any(), any())
            assertEquals(AuditOutcome.VALIDATION_FAILED, support.audit.entries.single().outcome)
        }
    }
}
