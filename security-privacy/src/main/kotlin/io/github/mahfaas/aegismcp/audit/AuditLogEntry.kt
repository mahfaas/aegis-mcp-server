package io.github.mahfaas.aegismcp.audit

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/**
 * One row of the append-only audit log: the record of a single MCP tool call.
 *
 * Arguments and results are stored in masked form only (see
 * `io.github.mahfaas.aegismcp.privacy.PiiMasker`), the caller is identified by a hash
 * of its token rather than the token itself, and the trace id links the record to the
 * distributed trace of the call. Rows are never updated or deleted through the
 * application.
 *
 * Table: `mcp_audit_log`.
 */
@Entity
@Table(name = "mcp_audit_log")
class AuditLogEntry(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    /** UTC instant the call completed. */
    @Column(name = "occurred_at", nullable = false)
    val occurredAt: Instant,

    /** Transport the call arrived on: `stdio` or `http`. */
    @Column(name = "transport", nullable = false, length = 16)
    val transport: String,

    /** Hash of the caller's bearer token, or a fixed marker for the stdio transport. */
    @Column(name = "actor_id", nullable = false, length = 64)
    val actorId: String,

    /** Name of the MCP tool that was called. */
    @Column(name = "tool_name", nullable = false, length = 64)
    val toolName: String,

    @Column(nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    val outcome: AuditOutcome,

    /** Audit entry id in Aegis when the call is about one decision. */
    @Column(name = "decision_id")
    val decisionId: Long? = null,

    /** Idempotency key of the transaction when the call is about one transaction. */
    @Column(name = "transaction_id", length = 36)
    val transactionId: String? = null,

    /** Masked arguments of the call, as JSON. */
    @Column(name = "args_masked", nullable = false, columnDefinition = "text")
    val argsMasked: String,

    /** Masked result or error message of the call, as JSON. */
    @Column(name = "result_masked", columnDefinition = "text")
    val resultMasked: String? = null,

    /** Stable code of the failure, when there was one. */
    @Column(name = "error_code", length = 32)
    val errorCode: String? = null,

    /** Wall-clock duration of the call in milliseconds. */
    @Column(name = "duration_ms", nullable = false)
    val durationMs: Int,

    /** Trace id of the call, for jumping from this record to the distributed trace. */
    @Column(name = "trace_id", length = 32)
    val traceId: String? = null,
)
