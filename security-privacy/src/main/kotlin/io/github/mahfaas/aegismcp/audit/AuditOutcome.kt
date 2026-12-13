package io.github.mahfaas.aegismcp.audit

/** Why a tool call ended the way it did. Stored by name, so the log stays readable in SQL. */
enum class AuditOutcome {
    /** The tool answered with data. */
    SUCCESS,
    /** The arguments did not pass validation; nothing was sent to Aegis. */
    VALIDATION_FAILED,
    /** A mutating tool was called without the explicit confirmation it requires. */
    CONFIRMATION_REQUIRED,
    /** The tool was called more often than its limit allows; nothing was sent to Aegis. */
    RATE_LIMITED,
    /** Aegis has no such decision or rule. */
    NOT_FOUND,
    /** Aegis refused the request (invalid, duplicate or otherwise unacceptable). */
    REJECTED,
    /** Aegis could not be reached, answered too late or had its circuit open. */
    UNAVAILABLE,
    /** Aegis failed, or answered with something this server could not read. */
    FAILED,
    /** A mutating tool is about to call Aegis. Written before the call, so the log shows the attempt even if the process dies mid-call. */
    ATTEMPTED,
    /** A mutating tool changed something in Aegis. */
    EXECUTED,
}
