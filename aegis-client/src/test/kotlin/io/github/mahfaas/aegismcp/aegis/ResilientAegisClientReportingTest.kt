package io.github.mahfaas.aegismcp.aegis

import io.github.resilience4j.circuitbreaker.CircuitBreaker
import org.junit.jupiter.api.Test
import java.net.ConnectException
import java.time.Duration
import kotlin.test.assertEquals

/** What the client reports to [AegisCallObserver]: one line per attempt, whatever came of it. */
class ResilientAegisClientReportingTest {

    private data class Attempt(val operation: AegisOperation, val outcome: String)

    private class RecordingObserver : AegisCallObserver {
        val attempts = mutableListOf<Attempt>()

        override fun observed(operation: AegisOperation, outcome: String, durationNanos: Long) {
            attempts += Attempt(operation, outcome)
        }
    }

    /** Answers every operation from one script, in the order the attempts come in. */
    private class ScriptedDelegate(vararg outcomes: Any) : AegisClient {
        // A throwable in the script is a failure the delegate throws; anything else is the value it returns.
        private val script = ArrayDeque(outcomes.map { if (it is Throwable) Result.failure(it) else Result.success(it) })

        @Suppress("UNCHECKED_CAST")
        private fun <T> next(): T = script.removeFirst().getOrThrow() as T

        override fun checkTransaction(request: TransactionCheckRequest): TransactionDecision = next()
        override fun getDecision(decisionId: Long): AuditEntry = next()
        override fun findDecisionByTransactionId(transactionId: String): AuditEntry? = next()
        override fun getAccountActivity(accountId: String, hours: Int): AccountActivity = next()
        override fun listRules(): List<RuleInfo> = next()
        override fun getRule(name: String): RuleInfo = next()
        override fun flagForReview(request: FlagDecisionRequest): FlagDecisionResult = next()
    }

    private fun scripted(vararg failures: Throwable, then: Any) = ScriptedDelegate(*failures, then)

    @Test
    fun `every attempt is reported with its outcome, retries included`() {
        val observer = RecordingObserver()
        val client = ResilientAegisClient(
            scripted(AegisClientException.UpstreamFailed(503), AegisClientException.Unavailable(ConnectException("refused")), then = Fixtures.rule()),
            ResiliencePolicy(ResilienceSettings(retryInitialDelay = Duration.ofMillis(1))),
            observer,
        )

        assertEquals(Fixtures.rule(), client.getRule("VELOCITY"))

        assertEquals(
            listOf(
                Attempt(AegisOperation.GET_RULE, "upstream_failed"),
                Attempt(AegisOperation.GET_RULE, "upstream_unavailable"),
                Attempt(AegisOperation.GET_RULE, "success"),
            ),
            observer.attempts,
        )
    }

    @Test
    fun `an attempt the breaker refused to send is reported as such`() {
        val observer = RecordingObserver()
        val refused = AegisClientException.Unavailable(ConnectException("refused"))
        val policy = ResiliencePolicy(
            ResilienceSettings(
                retryMaxAttempts = 1,
                retryInitialDelay = Duration.ofMillis(1),
                circuitBreakerSlidingWindow = 4,
                circuitBreakerMinimumCalls = 4,
                circuitBreakerOpenDuration = Duration.ofSeconds(5),
            ),
        )
        val client = ResilientAegisClient(scripted(refused, refused, refused, refused, then = emptyList<RuleInfo>()), policy, observer)
        repeat(4) { runCatching { client.listRules() } }
        assertEquals(CircuitBreaker.State.OPEN, policy.circuitBreaker.state)

        runCatching { client.listRules() }

        assertEquals(
            List(4) { Attempt(AegisOperation.LIST_RULES, "upstream_unavailable") } + Attempt(AegisOperation.LIST_RULES, "circuit_open"),
            observer.attempts,
        )
    }

    @Test
    fun `without an observer nothing is reported and nothing breaks`() {
        val client = ResilientAegisClient(scripted(then = Fixtures.rule()), ResiliencePolicy(ResilienceSettings()))

        assertEquals("VELOCITY", client.getRule("VELOCITY").name)
    }
}
