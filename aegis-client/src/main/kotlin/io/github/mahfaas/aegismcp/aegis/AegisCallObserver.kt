package io.github.mahfaas.aegismcp.aegis

/** The operations of the Aegis API this client uses; the unit every upstream meter is tagged with. */
enum class AegisOperation {
    CHECK_TRANSACTION,
    GET_DECISION,
    FIND_DECISION,
    GET_ACCOUNT_ACTIVITY,
    LIST_RULES,
    GET_RULE,
    FLAG_FOR_REVIEW,
}

/**
 * Sees every attempt against Aegis, one per try: retries included.
 *
 * The client itself only reports; the application decides what the attempts become, for
 * instance meters by operation and outcome. The default observer forgets everything.
 */
fun interface AegisCallObserver {

    /**
     * @param outcome     `success`, the code of the failure, or `circuit_open` when the
     *                    circuit breaker refused to send the attempt
     * @param durationNanos wall-clock time of the attempt
     */
    fun observed(operation: AegisOperation, outcome: String, durationNanos: Long)

    companion object {
        val NONE = AegisCallObserver { _, _, _ -> }
    }
}
