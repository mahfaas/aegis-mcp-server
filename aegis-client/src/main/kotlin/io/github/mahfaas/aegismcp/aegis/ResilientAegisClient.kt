package io.github.mahfaas.aegismcp.aegis

import io.github.resilience4j.circuitbreaker.CallNotPermittedException

/**
 * Wraps an [AegisClient] with the [ResiliencePolicy] of the upstream.
 *
 * Each call is first retried and then guarded by the circuit breaker, so that every
 * attempt counts on its own in the breaker's window. While the breaker is open a call
 * is not retried: it fails at once with [AegisClientException.CircuitOpen], which saves
 * the caller from waiting through retries that are bound to be refused.
 */
class ResilientAegisClient(
    private val delegate: AegisClient,
    private val policy: ResiliencePolicy,
) : AegisClient {

    private val retry = policy.retry
    private val circuitBreaker = policy.circuitBreaker

    override fun checkTransaction(request: TransactionCheckRequest): TransactionDecision =
        guarded { delegate.checkTransaction(request) }

    override fun getDecision(decisionId: Long): AuditEntry = guarded { delegate.getDecision(decisionId) }

    override fun findDecisionByTransactionId(transactionId: String): AuditEntry? =
        guarded { delegate.findDecisionByTransactionId(transactionId) }

    override fun getAccountActivity(accountId: String, hours: Int): AccountActivity =
        guarded { delegate.getAccountActivity(accountId, hours) }

    override fun listRules(): List<RuleInfo> = guarded { delegate.listRules() }

    override fun getRule(name: String): RuleInfo = guarded { delegate.getRule(name) }

    override fun flagForReview(request: FlagDecisionRequest): FlagDecisionResult =
        guarded { delegate.flagForReview(request) }

    private fun <T> guarded(call: () -> T): T =
        try {
            retry.executeSupplier { circuitBreaker.executeSupplier { call() } }
        } catch (e: CallNotPermittedException) {
            throw AegisClientException.CircuitOpen(policy.openDuration)
        }
}
