package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClientException
import io.github.mahfaas.aegismcp.audit.AuditLogEntry
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.github.mahfaas.aegismcp.audit.AuditPayloads
import io.github.mahfaas.aegismcp.audit.AuditRecorder
import io.github.mahfaas.aegismcp.observability.ToolCallTelemetry
import io.github.mahfaas.aegismcp.observability.TraceIds
import io.github.mahfaas.aegismcp.privacy.ArgumentValidator
import io.github.mahfaas.aegismcp.privacy.PiiMasker
import io.github.mahfaas.aegismcp.ratelimit.ToolRateLimiter
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.convertValue
import java.time.Duration
import java.time.Instant

/**
 * Runs every tool call through the same steps, so that no tool can skip one of them:
 *
 * 1. **Rate limit** — a call over the budget of its tool is refused before anything else.
 * 2. **Validation** — arguments are checked before they are used anywhere.
 * 3. **Write-ahead record** (mutating tools) — the attempt is stored synchronously;
 *    if that fails the tool refuses to act. A tool's own precondition (for flag_for_review
 *    the confirmation of the user) is checked just before, so a refused call leaves no
 *    attempt behind.
 * 4. **The call itself** — failures from Aegis are translated into answers for the agent.
 * 5. **Audit** — every call ends with one audit record; arguments are stored masked.
 *
 * The answer is always a [CallToolResult] with the JSON payload as text, the same
 * payload as structured content, and `isError` set for every refusal or failure.
 *
 * The whole call runs inside one span, `mcp.tool <tool>`, which is closed with the
 * outcome; the trace id of that span is stored in the audit record, so a record can be
 * followed into the trace of its call.
 */
@Component
class ToolCallHandler(
    private val validator: ArgumentValidator,
    private val audit: AuditRecorder,
    private val rateLimiter: ToolRateLimiter,
    private val telemetry: ToolCallTelemetry,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()

    fun <A : Any> handle(
        tool: ToolDescriptor<A>,
        context: McpTransportContext,
        args: A,
        action: (A) -> ToolAnswer,
    ): CallToolResult {
        val started = System.nanoTime()
        val span = telemetry.start(tool.name, tool.mutating)
        val reported = Outcome()
        val scope = telemetry.activate(span)
        try {
            return execute(tool, context, args, action, started, reported)
        } finally {
            scope.close()
            val outcome = reported.value
            telemetry.finish(span, tool.name, outcome, outcome !in NON_FAILURES, System.nanoTime() - started)
        }
    }

    private fun <A : Any> execute(
        tool: ToolDescriptor<A>,
        context: McpTransportContext,
        args: A,
        action: (A) -> ToolAnswer,
        started: Long,
        reported: Outcome,
    ): CallToolResult {
        val callSite = CallContext.of(context)
        val arguments = json.convertValue<Map<String, Any?>>(args)

        // Until the identifiers of the call are resolved, only its arguments can be masked.
        val preflight = CurrentCall(tool, callSite, arguments, relatedSecrets = emptyList(), started, reported)

        if (!rateLimiter.tryAcquire(tool.name)) {
            return preflight.reply(AuditOutcome.RATE_LIMITED, CODE_RATE_LIMITED, error(CODE_RATE_LIMITED, tool.limitedMessage, null))
        }

        val validation = validator.validate(args)
        if (!validation.isValid) {
            return preflight.reply(
                AuditOutcome.VALIDATION_FAILED,
                CODE_INVALID_ARGUMENTS,
                error(CODE_INVALID_ARGUMENTS, "Invalid arguments: ${validation.summary()}.", tool.validationHint),
            )
        }

        // Identifiers the tool knows but the agent did not pass, resolved before anything is recorded or executed.
        val relatedSecrets = try {
            tool.relatedSecrets?.invoke(args).orEmpty()
        } catch (e: AegisClientException) {
            val failure = e.asFailure()
            return preflight.reply(failure.outcome, failure.code, error(failure.code, failure.message, failure.hint))
        } catch (e: RuntimeException) {
            log.error("Tool '{}' failed while resolving its identifiers", tool.name, e)
            return preflight.reply(AuditOutcome.FAILED, CODE_INTERNAL_ERROR, error(CODE_INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE, null))
        }

        val current = CurrentCall(tool, callSite, arguments, relatedSecrets, started, reported)

        tool.guard?.invoke(args)?.let { refusal ->
            return current.reply(
                refusal.outcome, refusal.code, error(refusal.code, refusal.message, refusal.hint),
                refusal.decisionId, refusal.transactionId,
            )
        }

        if (tool.mutating && !current.recordAttempt()) {
            return current.reply(
                AuditOutcome.FAILED,
                CODE_AUDIT_UNAVAILABLE,
                error(CODE_AUDIT_UNAVAILABLE, "The audit log is unavailable, so nothing was executed. Try again later.", null),
            )
        }

        return try {
            when (val answer = action(args)) {
                is ToolAnswer.Ok -> current.reply(
                    if (tool.mutating) AuditOutcome.EXECUTED else AuditOutcome.SUCCESS,
                    errorCode = null,
                    payload = current.payloadOf(answer.payload),
                    decisionId = answer.decisionId,
                    transactionId = answer.transactionId,
                )

                is ToolAnswer.Refused -> current.reply(
                    answer.outcome,
                    answer.code,
                    error(answer.code, answer.message, answer.hint),
                    answer.decisionId,
                    answer.transactionId,
                )
            }
        } catch (e: AegisClientException) {
            val failure = e.asFailure()
            current.reply(failure.outcome, failure.code, error(failure.code, failure.message, failure.hint))
        } catch (e: RuntimeException) {
            // Only the server log sees the exception: its message may name internal classes.
            log.error("Tool '{}' failed unexpectedly", tool.name, e)
            current.reply(AuditOutcome.FAILED, CODE_INTERNAL_ERROR, error(CODE_INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE, null))
        }
    }

    /** The outcome a call ended with, for the meters and the span; `UNEXPECTED` when the call never reported one. */
    private class Outcome {
        var value: String = "UNEXPECTED"
    }

    /** State of one tool call: what was asked, by whom, and how long it has been running. */
    private inner class CurrentCall(
        val tool: ToolDescriptor<*>,
        val callSite: CallContext,
        arguments: Map<String, Any?>,
        relatedSecrets: List<String>,
        private val started: Long,
        private val reported: Outcome,
    ) {
        private val maskedArguments = PiiMasker.maskArguments(arguments, tool.maskingPolicy, relatedSecrets)

        /** Stores the attempt of a mutating tool before it acts. */
        fun recordAttempt(): Boolean = audit.recordNow(entry(AuditOutcome.ATTEMPTED, null, null, null, null))

        fun payloadOf(value: Any): Map<String, Any?> = json.convertValue(value)

        /** Answers the agent and writes the audit record of the call. A non-null [errorCode] marks a failure. */
        fun reply(
            outcome: AuditOutcome,
            errorCode: String?,
            payload: Map<String, Any?>,
            decisionId: Long? = null,
            transactionId: String? = null,
        ): CallToolResult {
            reported.value = outcome.name
            audit.record(entry(outcome, AuditPayloads.of(payload), errorCode, decisionId, transactionId))
            val result = CallToolResult.builder()
                .addTextContent(json.writerWithDefaultPrettyPrinter().writeValueAsString(payload))
                .structuredContent(payload)
            // isError is an optional flag: it is set for failures and left out otherwise.
            if (errorCode != null) result.isError(true)
            return result.build()
        }

        private fun entry(
            outcome: AuditOutcome,
            resultMasked: String?,
            errorCode: String?,
            decisionId: Long?,
            transactionId: String?,
        ) = AuditLogEntry(
            occurredAt = Instant.now(),
            transport = callSite.transport,
            actorId = callSite.actorId,
            toolName = tool.name,
            outcome = outcome,
            decisionId = decisionId,
            transactionId = transactionId,
            argsMasked = AuditPayloads.of(maskedArguments),
            resultMasked = resultMasked,
            errorCode = errorCode,
            durationMs = Duration.ofNanos(System.nanoTime() - started).toMillis().toInt().coerceAtLeast(0),
            traceId = TraceIds.current(),
        )
    }

    /** A failure, phrased for the agent and classified for the audit log. */
    private class Failure(
        val outcome: AuditOutcome,
        val code: String,
        val message: String,
        val hint: String?,
    )

    private fun AegisClientException.asFailure(): Failure = when (this) {
        is AegisClientException.ValidationRejected -> Failure(
            AuditOutcome.REJECTED, "REJECTED_BY_AEGIS",
            "Aegis rejected the request: ${violations.joinToString("; ")}.",
            "Correct the listed arguments and call again.",
        )

        is AegisClientException.NotFound -> Failure(
            AuditOutcome.NOT_FOUND, "NOT_FOUND", "$message.",
            "Use get_account_activity to find an existing decision id.",
        )

        is AegisClientException.DuplicateTransaction -> Failure(
            AuditOutcome.REJECTED, "ALREADY_EVALUATED", "$message.",
            "The decision taken earlier still stands; call explain_decision with the transaction id to see it.",
        )

        is AegisClientException.RateLimited -> Failure(
            AuditOutcome.UNAVAILABLE, "AEGIS_RATE_LIMITED", "$message.",
            "Wait for the indicated time before calling again.",
        )

        is AegisClientException.UpstreamRejected -> Failure(
            AuditOutcome.REJECTED, "REJECTED_BY_AEGIS", "$message.", null,
        )

        is AegisClientException.UpstreamFailed -> Failure(
            AuditOutcome.FAILED, "AEGIS_FAILED", "$message.", "Try again later.",
        )

        is AegisClientException.Unavailable -> Failure(
            AuditOutcome.UNAVAILABLE, "AEGIS_UNAVAILABLE",
            "$message. The call may or may not have been processed.",
            "It is safe to repeat the call: every Aegis operation is idempotent.",
        )

        is AegisClientException.CircuitOpen -> Failure(
            AuditOutcome.UNAVAILABLE, "CIRCUIT_OPEN", "$message.", "Wait a few seconds before calling again.",
        )

        is AegisClientException.ProtocolError -> Failure(
            AuditOutcome.FAILED, "AEGIS_UNEXPECTED_RESPONSE",
            "Aegis answered in an unexpected way.", "Try again later.",
        )
    }

    private fun error(code: String, message: String, hint: String?): Map<String, Any?> =
        mapOf(
            "error" to buildMap<String, Any?> {
                put("code", code)
                put("message", message)
                hint?.let { put("hint", it) }
            },
        )

    private companion object {
        const val CODE_RATE_LIMITED = "RATE_LIMITED"
        const val CODE_INVALID_ARGUMENTS = "INVALID_ARGUMENTS"
        const val CODE_AUDIT_UNAVAILABLE = "AUDIT_UNAVAILABLE"
        const val CODE_INTERNAL_ERROR = "INTERNAL_ERROR"
        const val INTERNAL_ERROR_MESSAGE =
            "The tool failed unexpectedly. Nothing is known about the state in Aegis; try again or check the server logs."

        /** The only outcomes that are not a failure as far as the span and the meters are concerned. */
        val NON_FAILURES = setOf(AuditOutcome.SUCCESS.name, AuditOutcome.EXECUTED.name)
    }
}
