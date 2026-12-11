package io.github.mahfaas.aegismcp.aegis

/**
 * Typed gateway to the Aegis Fraud-Shield REST API.
 *
 * Every operation is idempotent by construction, which is what makes the retry policy
 * in front of this interface safe:
 *
 * - the read operations have no side effects;
 * - [checkTransaction] is keyed by [TransactionCheckRequest.transactionId]: Aegis
 *   evaluates an id exactly once, so a replay of a request whose response was lost
 *   resolves to the original decision;
 * - [flagForReview] creates at most one case per transaction, so a replay returns the
 *   case created by the first attempt.
 *
 * Failures are reported as [AegisClientException] subtypes rather than generic
 * HTTP exceptions, so callers can react to the cause instead of parsing status codes.
 */
interface AegisClient {

    /** Evaluates a transaction synchronously and returns the decision. */
    fun checkTransaction(request: TransactionCheckRequest): TransactionDecision

    /** Returns one recorded decision by its audit entry id. */
    fun getDecision(decisionId: Long): AuditEntry

    /** Returns the newest recorded decision of a transaction, or `null` if it was never evaluated. */
    fun findDecisionByTransactionId(transactionId: String): AuditEntry?

    /**
     * Returns the aggregated activity of one account over the last [hours] hours.
     *
     * @param hours lookback window; Aegis clamps it to 1 hour .. 90 days
     */
    fun getAccountActivity(accountId: String, hours: Int): AccountActivity

    /** Returns every rule registered in the engine, in execution order. */
    fun listRules(): List<RuleInfo>

    /** Returns one rule by name, matching case-insensitively. */
    fun getRule(name: String): RuleInfo

    /** Sends a recorded decision to the manual-review queue. */
    fun flagForReview(request: FlagDecisionRequest): FlagDecisionResult
}
