package io.github.mahfaas.aegismcp.aegis

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Drives [RestAegisClient] against a local HTTP server that answers like the Aegis
 * REST API, and checks both directions of the contract: what goes on the wire and
 * how each HTTP status comes back as a typed exception.
 */
class RestAegisClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: AegisClient

    @BeforeEach
    fun setUp() {
        server = MockWebServer().apply { start() }
        client = RestAegisClient(RestClient.builder(), settings())
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    private fun settings(readTimeout: Duration = Duration.ofSeconds(2), baseUrl: String = server.url("/").toString()) =
        AegisHttpSettings(
            baseUrl = baseUrl,
            connectTimeout = Duration.ofSeconds(1),
            readTimeout = readTimeout,
        )

    private fun enqueue(status: Int, body: String, vararg headers: Pair<String, String>) {
        val response = MockResponse.Builder()
            .code(status)
            .addHeader("Content-Type", "application/json")
            .apply { headers.forEach { (name, value) -> addHeader(name, value) } }
            .body(body)
            .build()
        server.enqueue(response)
    }

    private fun takeRequest(): RecordedRequest = server.takeRequest(2, TimeUnit.SECONDS)
        ?: throw AssertionError("the client did not send a request")

    @Nested
    @DisplayName("happy paths")
    inner class HappyPaths {

        @Test
        fun `check posts the transaction to the check endpoint and reads the decision`() {
            enqueue(200, DECISION_JSON)

            val decision = client.checkTransaction(Fixtures.checkRequest())

            assertEquals(Fixtures.decision(), decision)
            val request = takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/transactions/check", request.target)
            assertTrue(request.headers["Content-Type"].orEmpty().startsWith("application/json"))
            val body = request.body?.utf8().orEmpty()
            assertContains(body, "\"transactionId\":\"tx-001\"")
            assertContains(body, "\"sourceIp\":\"203.0.113.10\"")
            assertContains(body, "\"timestamp\":\"2026-12-08T18:54:59Z\"")
        }

        @Test
        fun `requests ask for JSON`() {
            enqueue(200, "[]")

            client.listRules()

            assertEquals("application/json", takeRequest().headers["Accept"])
        }

        @Test
        fun `getDecision reads one audit entry`() {
            enqueue(200, ENTRY_JSON)

            val entry = client.getDecision(42L)

            assertEquals(Fixtures.auditEntry(7L, Verdict.MANUAL_REVIEW), entry)
            assertEquals("/api/v1/audit/42", takeRequest().target)
        }

        @Test
        fun `findDecisionByTransactionId returns the newest matching entry`() {
            enqueue(200, """{"content":[$ENTRY_JSON],"page":0,"size":1,"totalElements":1,"totalPages":1}""")

            val entry = client.findDecisionByTransactionId("tx-001")

            assertEquals(7L, entry?.id)
            val request = takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/v1/audit/search?transactionId=tx-001&size=1", request.target)
        }

        @Test
        fun `findDecisionByTransactionId returns null for a transaction that was never evaluated`() {
            enqueue(200, """{"content":[],"page":0,"size":1,"totalElements":0,"totalPages":0}""")

            assertNull(client.findDecisionByTransactionId("tx-404"))
        }

        @Test
        fun `getAccountActivity passes the window in hours`() {
            enqueue(200, ACTIVITY_JSON)

            val activity = client.getAccountActivity("ACC-001", hours = 168)

            assertEquals("ACC-001", activity.accountId)
            assertEquals("/api/v1/audit/stats/account/ACC-001?hours=168", takeRequest().target)
        }

        @Test
        fun `listRules reads the inventory in order`() {
            enqueue(200, "[$VELOCITY_RULE_JSON,$BLACKLIST_RULE_JSON]")

            val rules = client.listRules()

            assertEquals(listOf("VELOCITY", "BLACKLIST"), rules.map { it.name })
            assertEquals("/api/v1/rules", takeRequest().target)
        }

        @Test
        fun `getRule reads one rule`() {
            enqueue(200, VELOCITY_RULE_JSON)

            val rule = client.getRule("VELOCITY")

            assertEquals(Fixtures.rule(), rule)
            assertEquals("/api/v1/rules/VELOCITY", takeRequest().target)
        }

        @Test
        fun `flagForReview posts the flag request and reads the case`() {
            enqueue(201, FLAG_RESULT_JSON)

            val result = client.flagForReview(Fixtures.flagRequest())

            assertEquals(9L, result.caseId)
            assertTrue(result.created)
            val request = takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/cases/from-decision", request.target)
            val body = request.body?.utf8().orEmpty()
            assertContains(body, "\"decisionId\":42")
            assertContains(body, "\"flaggedBy\":\"analyst-1\"")
        }
    }

    @Nested
    @DisplayName("HTTP errors become typed exceptions")
    inner class ErrorMapping {

        @Test
        fun `409 on a check means the transaction was already evaluated`() {
            enqueue(409, ERROR_JSON)

            val error = assertFailsWith<AegisClientException.DuplicateTransaction> {
                client.checkTransaction(Fixtures.checkRequest(transactionId = "tx-001"))
            }

            assertEquals("tx-001", error.transactionId)
        }

        @Test
        fun `422 carries the violations`() {
            enqueue(422, ERROR_JSON.replace("\"violations\":[]", "\"violations\":[\"amount must be positive\"]"))

            val error = assertFailsWith<AegisClientException.ValidationRejected> { client.checkTransaction(Fixtures.checkRequest()) }

            assertEquals(listOf("amount must be positive"), error.violations)
        }

        @Test
        fun `404 names what is missing`() {
            enqueue(404, ERROR_JSON)

            val error = assertFailsWith<AegisClientException.NotFound> { client.getDecision(99L) }

            assertEquals("Aegis has no decision 99", error.message)
        }

        @Test
        fun `429 reports the waiting time when Aegis sends one`() {
            enqueue(429, ERROR_JSON, "Retry-After" to "7")

            val error = assertFailsWith<AegisClientException.RateLimited> { client.listRules() }

            assertEquals(Duration.ofSeconds(7), error.retryAfter)
        }

        @Test
        fun `429 without Retry-After stays silent about the delay`() {
            enqueue(429, ERROR_JSON)

            val error = assertFailsWith<AegisClientException.RateLimited> { client.listRules() }

            assertNull(error.retryAfter)
        }

        @Test
        fun `a 5xx is an upstream failure`() {
            enqueue(503, "<html>Service Unavailable</html>")

            val error = assertFailsWith<AegisClientException.UpstreamFailed> { client.listRules() }

            assertEquals(503, error.status)
        }

        @Test
        fun `another 4xx keeps the message of the server`() {
            enqueue(418, ERROR_JSON.replace("boom", "Teapot"))

            val error = assertFailsWith<AegisClientException.UpstreamRejected> { client.getRule("NOPE") }

            assertEquals(418, error.status)
            assertEquals("Teapot", error.detail)
        }

        @Test
        fun `a response that does not arrive in time means Aegis is unreachable`() {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .headersDelay(3, TimeUnit.SECONDS)
                    .body("[]")
                    .build(),
            )
            val impatient = RestAegisClient(RestClient.builder(), settings(readTimeout = Duration.ofMillis(300)))

            val error = assertFailsWith<AegisClientException.Unavailable> { impatient.listRules() }

            assertTrue(error.cause is java.net.SocketTimeoutException, "cause was ${error.cause}")
        }

        @Test
        fun `a refused connection means Aegis is unreachable`() {
            val port = server.port
            server.close()
            val clientAgainstClosedPort = RestAegisClient(
                RestClient.builder(),
                AegisHttpSettings("http://localhost:$port", Duration.ofSeconds(1), Duration.ofSeconds(1)),
            )

            val error = assertFailsWith<AegisClientException.Unavailable> { clientAgainstClosedPort.listRules() }

            assertTrue(error.cause is java.net.ConnectException, "cause was ${error.cause}")
        }

        @Test
        fun `a payload that is not JSON is a protocol error`() {
            enqueue(200, "not json at all")

            val error = assertFailsWith<AegisClientException.ProtocolError> { client.listRules() }

            assertTrue(error.isTransient.not())
        }
    }

    private companion object {
        const val DECISION_JSON = """{"decisionId":42,"transactionId":"tx-001","accountId":"ACC-001","amount":1500.00,
            "currency":"USD","verdict":"DECLINED","riskScore":100,
            "reasons":["[BLACKLIST] Card BIN 411111 is blacklisted"],
            "processedAt":"2026-12-08T18:55:00Z"}"""

        const val ENTRY_JSON = """{"id":7,"transactionId":"tx-001","accountId":"ACC-001","amount":1500.00,
            "verdict":"MANUAL_REVIEW","reasons":["[BLACKLIST] Card BIN 411111 is blacklisted"],
            "processedAt":"2026-12-08T18:55:00Z"}"""

        const val ACTIVITY_JSON = """{"accountId":"ACC-001","windowStart":"2026-12-07T12:00:00Z",
            "windowEnd":"2026-12-08T12:00:00Z","totalCount":6,"approvedCount":3,"declinedCount":2,
            "manualReviewCount":1,"declineRate":0.3333333333333333,"totalAmount":9000.00,"averageAmount":1500.00,
            "maxAmount":4000.00,"firstSeenAt":"2026-12-07T15:00:00Z","lastSeenAt":"2026-12-08T11:30:00Z",
            "topTriggeredRules":[{"ruleName":"VELOCITY","triggerCount":3}],"recentDecisions":[]}"""

        const val VELOCITY_RULE_JSON = """{"name":"VELOCITY","order":30,
            "description":"Declines an account that sends more than maxTransactions within windowSeconds.",
            "parameters":{"maxTransactions":5,"windowSeconds":60}}"""

        const val BLACKLIST_RULE_JSON = """{"name":"BLACKLIST","order":10,
            "description":"Declines transactions whose source IP address or card BIN is on the blacklist.",
            "parameters":{"blacklistedIps":2,"blacklistedBins":1}}"""

        const val FLAG_RESULT_JSON = """{"caseId":9,"transactionId":"tx-42","status":"OPEN","priority":"MEDIUM",
            "slaDueAt":"2026-12-09T10:55:00Z","created":true}"""

        const val ERROR_JSON = """{"status":500,"error":"Internal Server Error","message":"boom",
            "violations":[],"timestamp":"2026-12-08T18:55:00Z"}"""
    }
}
