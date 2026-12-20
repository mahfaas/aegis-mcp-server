package io.github.mahfaas.aegismcp.aegis

import io.github.resilience4j.circuitbreaker.CallNotPermittedException

/**
 * Wraps an [AegisClient] with the [ResiliencePolicy] of the upstream.
 *
 * Each call is first retried and then guarded by the circuit breaker, so that every
 * attempt counts on its own in the breaker's window. While the breaker is open a call
 * is not retried: it fails at once with [AegisClientException.CircuitOpen], which saves
 * the caller from waiting through retries that are bound to be refused.
 *
 * @param observer sees every attempt; the client only reports, the application decides
 *   what the attempts become
 */
class ResilientAegisClient(
    private val delegate: AegisClient,
    val policy: ResiliencePolicy,
    private val observer: AegisCallObserver = AegisCallObserver.NONE,
) : AegisClient {

    private val retry = policy.retry
    private val circuitBreaker = policy.circuitBreaker

    override fun checkTransaction(request: TransactionCheckRequest): TransactionDecision =
        guarded(AegisOperation.CHECK_TRANSACTION) { delegate.checkTransaction(request) }

    override fun getDecision(decisionId: Long): AuditEntry =
        guarded(AegisOperation.GET_DECISION) { delegate.getDecision(decisionId) }

    override fun findDecisionByTransactionId(transactionId: String): AuditEntry? =
        guarded(AegisOperation.FIND_DECISION) { delegate.findDecisionByTransactionId(transactionId) }

    override fun getAccountActivity(accountId: String, hours: Int): AccountActivity =
        guarded(AegisOperation.GET_ACCOUNT_ACTIVITY) { delegate.getAccountActivity(accountId, hours) }

    override fun listRules(): List<RuleInfo> = guarded(AegisOperation.LIST_RULES) { delegate.listRules() }

    override fun getRule(name: String): RuleInfo = guarded(AegisOperation.GET_RULE) { delegate.getRule(name) }

    override fun flagForReview(request: FlagDecisionRequest): FlagDecisionResult =
        guarded(AegisOperation.FLAG_FOR_REVIEW) { delegate.flagForReview(request) }

    private fun <T> guarded(operation: AegisOperation, call: () -> T): T {
        val started = System.nanoTime()
        return try {
            retry.executeSupplier {
                circuitBreaker.executeSupplier { attempt(operation, call) }
            }
        } catch (e: CallNotPermittedException) {
            // The breaker refused to send the attempt; that is a reportable outcome too.
            observer.observed(operation, CIRCUIT_OPEN, System.nanoTime() - started)
            throw AegisClientException.CircuitOpen(policy.openDuration)
        }
    }

    /** One attempt, timed and reported whether it succeeds or not. */
    private fun <T> attempt(operation: AegisOperation, call: () -> T): T {
        val started = System.nanoTime()
        try {
            return call().also { observer.observed(operation, SUCCESS, System.nanoTime() - started) }
        } catch (e: AegisClientException) {
            observer.observed(operation, e.code.name.lowercase(), System.nanoTime() - started)
            throw e
        }
    }

    private companion object {
        const val SUCCESS = "success"
        const val CIRCUIT_OPEN = "circuit_open"
    }
}
