package io.github.mahfaas.aegismcp.aegis

import io.github.resilience4j.circuitbreaker.CircuitBreaker
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.net.ConnectException
import java.time.Duration
import java.util.stream.Stream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * Drives [ResilientAegisClient] with a scripted delegate, so that each behaviour of
 * the policy is checked by counting the attempts that actually reached Aegis.
 */
class ResilientAegisClientTest {

    /** Delegate that answers every call to [listRules] from a script of outcomes, one per call. */
    private class ScriptedClient : AegisClient {
        val outcomes = ArrayDeque<() -> List<RuleInfo>>()
        var calls = 0

        fun thenFail(error: AegisClientException) {
            outcomes.add { throw error }
        }

        fun thenSucceed() {
            outcomes.add { listOf(Fixtures.rule()) }
        }

        override fun listRules(): List<RuleInfo> {
            calls++
            return outcomes.removeFirst()()
        }

        override fun checkTransaction(request: TransactionCheckRequest): TransactionDecision = unsupported()
        override fun getDecision(decisionId: Long): AuditEntry = unsupported()
        override fun findDecisionByTransactionId(transactionId: String): AuditEntry? = unsupported()
        override fun getAccountActivity(accountId: String, hours: Int): AccountActivity = unsupported()
        override fun getRule(name: String): RuleInfo = unsupported()
        override fun flagForReview(request: FlagDecisionRequest): FlagDecisionResult = unsupported()

        private fun unsupported(): Nothing = throw UnsupportedOperationException("not scripted")
    }

    private class Harness(settings: ResilienceSettings) {
        val delegate = ScriptedClient()
        val policy = ResiliencePolicy(settings)
        val client: AegisClient = ResilientAegisClient(delegate, policy)
    }

    private fun settings(
        maxAttempts: Int = 3,
        window: Int = 20,
        minimumCalls: Int = 10,
        openDuration: Duration = Duration.ofSeconds(5),
    ) = ResilienceSettings(
        retryMaxAttempts = maxAttempts,
        retryInitialDelay = Duration.ofMillis(1),
        retryMaxDelay = Duration.ofMillis(4),
        circuitBreakerSlidingWindow = window,
        circuitBreakerMinimumCalls = minimumCalls,
        circuitBreakerOpenDuration = openDuration,
        circuitBreakerHalfOpenCalls = 1,
    )

    @Nested
    @DisplayName("retry")
    inner class Retry {

        @Test
        fun `repeats a call that failed on the upstream side and returns the next answer`() {
            val h = Harness(settings()).apply {
                delegate.thenFail(AegisClientException.UpstreamFailed(503))
                delegate.thenSucceed()
            }

            val rules = h.client.listRules()

            assertEquals(listOf("VELOCITY"), rules.map { it.name })
            assertEquals(2, h.delegate.calls)
        }

        @Test
        fun `repeats a call that was throttled`() {
            val h = Harness(settings()).apply {
                delegate.thenFail(AegisClientException.RateLimited(null))
                delegate.thenSucceed()
            }

            h.client.listRules()

            assertEquals(2, h.delegate.calls)
        }

        @Test
        fun `repeats a call that hit an unreachable upstream`() {
            val h = Harness(settings()).apply {
                delegate.thenFail(AegisClientException.Unavailable(ConnectException("refused")))
                delegate.thenSucceed()
            }

            h.client.listRules()

            assertEquals(2, h.delegate.calls)
        }

        @Test
        fun `gives up after the configured number of attempts and reports the last failure`() {
            val error = AegisClientException.Unavailable(ConnectException("refused"))
            val h = Harness(settings()).apply {
                repeat(3) { delegate.thenFail(error) }
                delegate.thenSucceed()
            }

            val thrown = assertFailsWith<AegisClientException.Unavailable> { h.client.listRules() }

            assertSame(error, thrown)
            assertEquals(3, h.delegate.calls)
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.github.mahfaas.aegismcp.aegis.ResilientAegisClientTest#rejectedRequests")
        fun `never repeats a request that was rejected`(case: String, error: AegisClientException) {
            val h = Harness(settings()).apply {
                delegate.thenFail(error)
                delegate.thenSucceed()
            }

            val thrown = assertFailsWith<AegisClientException> { h.client.listRules() }

            assertSame(error, thrown, case)
            assertEquals(1, h.delegate.calls, case)
        }
    }

    @Nested
    @DisplayName("circuit breaker")
    inner class CircuitBreakerBehaviour {

        private fun smallWindow(maxAttempts: Int = 1, openDuration: Duration = Duration.ofSeconds(5)) =
            settings(maxAttempts = maxAttempts, window = 4, minimumCalls = 4, openDuration = openDuration)

        @Test
        fun `opens after enough upstream failures and then fails fast without calling Aegis`() {
            val h = Harness(smallWindow())
            repeat(4) {
                h.delegate.thenFail(AegisClientException.Unavailable(ConnectException("refused")))
                assertFailsWith<AegisClientException.Unavailable> { h.client.listRules() }
            }

            assertEquals(CircuitBreaker.State.OPEN, h.policy.circuitBreaker.state)

            h.delegate.thenSucceed()
            val thrown = assertFailsWith<AegisClientException.CircuitOpen> { h.client.listRules() }

            assertEquals(AegisErrorCode.UPSTREAM_UNAVAILABLE, thrown.code)
            assertEquals(4, h.delegate.calls, "an open breaker must not send the call")
        }

        @Test
        fun `does not count rejected requests against the upstream`() {
            val h = Harness(smallWindow())
            repeat(4) {
                h.delegate.thenFail(AegisClientException.NotFound("rule 'NOPE'"))
                assertFailsWith<AegisClientException.NotFound> { h.client.listRules() }
            }

            assertEquals(CircuitBreaker.State.CLOSED, h.policy.circuitBreaker.state)

            h.delegate.thenSucceed()
            assertEquals(1, h.client.listRules().size)
        }

        @Test
        fun `lets a trial call through once the open duration has passed`() {
            val h = Harness(smallWindow(openDuration = Duration.ofMillis(200)))
            repeat(4) {
                h.delegate.thenFail(AegisClientException.UpstreamFailed(503))
                assertFailsWith<AegisClientException.UpstreamFailed> { h.client.listRules() }
            }
            assertEquals(CircuitBreaker.State.OPEN, h.policy.circuitBreaker.state)

            Thread.sleep(500)
            h.delegate.thenSucceed()

            assertEquals(listOf("VELOCITY"), h.client.listRules().map { it.name })
            assertEquals(CircuitBreaker.State.CLOSED, h.policy.circuitBreaker.state)
        }

        @Test
        fun `does not retry while the breaker is open`() {
            val h = Harness(smallWindow(maxAttempts = 3))
            while (h.policy.circuitBreaker.state != CircuitBreaker.State.OPEN) {
                repeat(3) { h.delegate.thenFail(AegisClientException.UpstreamFailed(503)) }
                assertFailsWith<AegisClientException> { h.client.listRules() }
                if (h.delegate.calls > 12) throw AssertionError("the breaker never opened")
            }
            val callsSoFar = h.delegate.calls

            assertFailsWith<AegisClientException.CircuitOpen> { h.client.listRules() }

            assertEquals(callsSoFar, h.delegate.calls, "an open breaker must not start retries")
        }
    }

    companion object {
        @JvmStatic
        fun rejectedRequests(): Stream<Arguments> = Stream.of(
            Arguments.of("validation rejected", AegisClientException.ValidationRejected(listOf("amount must be positive"))),
            Arguments.of("not found", AegisClientException.NotFound("decision 99")),
            Arguments.of("duplicate transaction", AegisClientException.DuplicateTransaction("tx-001")),
            Arguments.of("rejected for another client-side reason", AegisClientException.UpstreamRejected(400, "bad")),
            Arguments.of("protocol error", AegisClientException.ProtocolError("empty body")),
        )
    }
}
