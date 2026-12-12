package io.github.mahfaas.aegismcp.aegis

import java.time.Duration

/**
 * Failure of a call to Aegis, classified by cause.
 *
 * The hierarchy is sealed so that callers can branch exhaustively over [code], and
 * every subtype carries a message that is safe to show to a user or to an LLM: what
 * went wrong and what to do next, without stack traces or internal URLs.
 */
sealed class AegisClientException(
    /** Stable classification of the failure, for metrics, audit records and branching. */
    val code: AegisErrorCode,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {

    /** Aegis rejected the request as invalid (HTTP 422) and lists what is wrong. */
    class ValidationRejected(val violations: List<String>) :
        AegisClientException(
            AegisErrorCode.VALIDATION_REJECTED,
            "Aegis rejected the request: ${violations.joinToString("; ")}",
        )

    /** Aegis has no record of the requested decision or rule (HTTP 404). */
    class NotFound(val subject: String) :
        AegisClientException(AegisErrorCode.NOT_FOUND, "Aegis has no $subject")

    /** The transaction id was already evaluated inside the idempotency window (HTTP 409). */
    class DuplicateTransaction(val transactionId: String) :
        AegisClientException(AegisErrorCode.DUPLICATE, "Transaction '$transactionId' was already evaluated")

    /** Aegis throttled the request (HTTP 429). */
    class RateLimited(val retryAfter: Duration?) :
        AegisClientException(
            AegisErrorCode.RATE_LIMITED,
            "Aegis rate limit reached" + (retryAfter?.let { ", retry after ${it.toSeconds()}s" } ?: ""),
        )

    /** Aegis refused the request for another client-side reason (other 4xx). */
    class UpstreamRejected(val status: Int, val detail: String) :
        AegisClientException(AegisErrorCode.UPSTREAM_REJECTED, "Aegis rejected the request with HTTP $status: $detail")

    /** Aegis failed on its side (HTTP 5xx). */
    class UpstreamFailed(val status: Int) :
        AegisClientException(AegisErrorCode.UPSTREAM_FAILED, "Aegis failed with HTTP $status")

    /** Aegis did not answer in time or the connection failed. */
    class Unavailable(cause: Throwable) :
        AegisClientException(
            AegisErrorCode.UPSTREAM_UNAVAILABLE,
            "Aegis did not answer (${cause.javaClass.simpleName}: ${cause.message})",
            cause,
        )

    /**
     * The circuit breaker is open: enough recent calls failed that this one was not
     * sent at all. Failing fast keeps a struggling upstream from being buried under
     * calls that are bound to time out.
     *
     * @param retryAfter time until the breaker lets a trial call through again
     */
    class CircuitOpen(val retryAfter: Duration) :
        AegisClientException(
            AegisErrorCode.UPSTREAM_UNAVAILABLE,
            "Aegis is temporarily unavailable (circuit open), retry in ${retryAfter.toSeconds()}s",
        )

    /** Aegis answered, but not with a payload this client understands. */
    class ProtocolError(detail: String, cause: Throwable? = null) :
        AegisClientException(AegisErrorCode.PROTOCOL_ERROR, "Unexpected response from Aegis: $detail", cause)

    /**
     * Whether repeating the same call later may succeed. True for throttling and for
     * upstream failures; a request that was rejected stays rejected.
     */
    val isTransient: Boolean
        get() = code == AegisErrorCode.RATE_LIMITED ||
            code == AegisErrorCode.UPSTREAM_FAILED ||
            code == AegisErrorCode.UPSTREAM_UNAVAILABLE

    /**
     * Whether the upstream is to blame. Feeds the circuit breaker, so that client
     * mistakes (an unknown id, an invalid request) never count against Aegis.
     */
    val isUpstreamFailure: Boolean
        get() = code == AegisErrorCode.UPSTREAM_FAILED || code == AegisErrorCode.UPSTREAM_UNAVAILABLE
}

/** Stable classification of an [AegisClientException]. */
enum class AegisErrorCode {
    VALIDATION_REJECTED,
    NOT_FOUND,
    DUPLICATE,
    RATE_LIMITED,
    UPSTREAM_REJECTED,
    UPSTREAM_FAILED,
    UPSTREAM_UNAVAILABLE,
    PROTOCOL_ERROR,
}
