package io.github.mahfaas.aegismcp.aegis

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins the wire contract between this client and the Aegis REST API: field names,
 * enum spellings and timestamp formats are exactly what the engine sends and reads.
 */
class AegisModelsJsonTest {

    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()

    @Nested
    @DisplayName("responses from Aegis")
    inner class Responses {

        @Test
        fun `reads a decision from the check endpoint`() {
            val decision = json.readValue<TransactionDecision>(
                """{"decisionId":42,"transactionId":"tx-001","accountId":"ACC-001","amount":1500.00,"currency":"USD",
                   "verdict":"DECLINED","riskScore":100,
                   "reasons":["[BLACKLIST] Card BIN 411111 is blacklisted"],
                   "processedAt":"2026-12-08T18:55:00Z"}""",
            )

            assertEquals(Fixtures.decision(), decision)
        }

        @Test
        fun `reads an audit entry`() {
            val entry = json.readValue<AuditEntry>(
                """{"id":7,"transactionId":"tx-007","accountId":"ACC-001","amount":1500,"verdict":"MANUAL_REVIEW",
                   "reasons":["[GEO_VELOCITY] impossible travel"],
                   "processedAt":"2026-12-08T18:55:00Z"}""",
            )

            assertEquals(7L, entry.id)
            assertEquals(Verdict.MANUAL_REVIEW, entry.verdict)
        }

        @Test
        fun `reads account activity with a populated window`() {
            val activity = json.readValue<AccountActivity>(
                """{"accountId":"ACC-001","windowStart":"2026-12-07T12:00:00Z","windowEnd":"2026-12-08T12:00:00Z",
                   "totalCount":6,"approvedCount":3,"declinedCount":2,"manualReviewCount":1,"declineRate":0.3333333333333333,
                   "totalAmount":9000.00,"averageAmount":1500.00,"maxAmount":4000.00,
                   "firstSeenAt":"2026-12-07T15:00:00Z","lastSeenAt":"2026-12-08T11:30:00Z",
                   "topTriggeredRules":[{"ruleName":"VELOCITY","triggerCount":3}],
                   "recentDecisions":[{"id":42,"verdict":"DECLINED","amount":4000.00,"processedAt":"2026-12-08T11:30:00Z"}]}""",
            )

            assertEquals(6L, activity.totalCount)
            assertEquals(2.0 / 6, activity.declineRate, 1e-12)
            assertEquals(BigDecimal("1500.00"), activity.averageAmount)
            assertEquals(listOf(RuleTriggerCount("VELOCITY", 3L)), activity.topTriggeredRules)
            assertEquals(
                listOf(
                    RecentDecision(42L, Verdict.DECLINED, BigDecimal("4000.00"), java.time.Instant.parse("2026-12-08T11:30:00Z")),
                ),
                activity.recentDecisions,
            )
        }

        @Test
        fun `reads account activity of an account without decisions`() {
            val activity = json.readValue<AccountActivity>(
                """{"accountId":"ACC-404","windowStart":"2026-12-07T12:00:00Z","windowEnd":"2026-12-08T12:00:00Z",
                   "totalCount":0,"approvedCount":0,"declinedCount":0,"manualReviewCount":0,"declineRate":0.0,
                   "totalAmount":0,"averageAmount":null,"maxAmount":null,"firstSeenAt":null,"lastSeenAt":null,
                   "topTriggeredRules":[],"recentDecisions":[]}""",
            )

            assertEquals(0L, activity.totalCount)
            assertEquals(BigDecimal.ZERO.compareTo(activity.totalAmount), 0)
            assertNull(activity.averageAmount)
            assertNull(activity.firstSeenAt)
            assertTrue(activity.recentDecisions.isEmpty())
        }

        @Test
        fun `reads the rule inventory with nested parameter types`() {
            val rules = json.readValue<List<RuleInfo>>(
                """[{"name":"VELOCITY","order":30,"description":"Too many transactions.",
                   "parameters":{"maxTransactions":5,"windowSeconds":60,"enabled":true}},
                  {"name":"MERCHANT_CATEGORY","order":15,"description":"Risky categories.",
                   "parameters":{"declineCategories":["crypto","gambling"]}}]""",
            )

            assertEquals(listOf("VELOCITY", "MERCHANT_CATEGORY"), rules.map { it.name })
            assertEquals(5, rules[0].parameters["maxTransactions"])
            assertEquals(true, rules[0].parameters["enabled"])
            assertEquals(listOf("crypto", "gambling"), rules[1].parameters["declineCategories"])
        }

        @Test
        fun `reads the result of flagging a decision`() {
            val result = json.readValue<FlagDecisionResult>(
                """{"caseId":9,"transactionId":"tx-42","status":"OPEN","priority":"MEDIUM",
                   "slaDueAt":"2026-12-09T10:55:00Z","created":true}""",
            )

            assertEquals(9L, result.caseId)
            assertEquals(CaseStatus.OPEN, result.status)
            assertEquals(CasePriority.MEDIUM, result.priority)
            assertTrue(result.created)
        }
    }

    @Nested
    @DisplayName("requests to Aegis")
    inner class Requests {

        @Test
        fun `writes a transaction with the field names Aegis expects`() {
            val payload: Map<String, Any?> = json.readValue(json.writeValueAsString(Fixtures.checkRequest()))

            assertEquals(
                setOf(
                    "transactionId", "accountId", "cardBin", "amount", "currency", "country", "timestamp",
                    "merchantId", "merchantCategory", "sourceIp",
                ),
                payload.keys,
            )
            assertEquals("203.0.113.10", payload["sourceIp"])
            assertEquals("electronics", payload["merchantCategory"])
            assertEquals(1500.0, (payload["amount"] as Number).toDouble())
        }

        @Test
        fun `writes the timestamp in ISO-8601`() {
            val payload: Map<String, Any?> = json.readValue(json.writeValueAsString(Fixtures.checkRequest()))

            assertEquals("2026-12-08T18:54:59Z", payload["timestamp"])
        }

        @Test
        fun `writes a flag request with an optional flagger`() {
            val payload: Map<String, Any?> = json.readValue(
                json.writeValueAsString(FlagDecisionRequest(42L, "disputed", flaggedBy = null)),
            )

            assertEquals(42, (payload["decisionId"] as Number).toInt())
            assertEquals("disputed", payload["reason"])
            assertNull(payload["flaggedBy"])
        }
    }
}
