package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.FlagDecisionRequest
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.github.mahfaas.aegismcp.privacy.PiiMasker.FieldPolicy
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component
import java.time.Instant

/** Arguments of `flag_for_review`. */
data class FlagForReviewArgs(
    @field:Positive(message = "must be a positive id")
    val decisionId: Long? = null,

    @field:Size(min = 10, max = 500, message = "must be 10 to 500 characters and say why the decision needs an analyst")
    val reason: String? = null,

    /** Explicit confirmation of the user. Only the boolean `true` counts. */
    val confirm: Boolean? = false,
)

/** Answer of `flag_for_review`. */
data class ReviewFlag(
    val caseId: Long,
    val transactionId: String,
    val status: String,
    val priority: String,
    val slaDueAt: Instant,
    /** `false` when Aegis already had a case for this decision; nothing was changed in that case. */
    val created: Boolean,
    /** What happens next. */
    val guidance: String,
)

/**
 * The only tool that changes state in Aegis.
 *
 * @property aegis    client of the Aegis API
 * @property handler  pipeline every tool call goes through (rate limit, validation, audit)
 */
@Component
class ReviewTools(
    private val aegis: AegisClient,
    private val handler: ToolCallHandler,
) {

    /**
     * The only descriptor of a mutating tool. Before anything is recorded, it looks up
     * the account of the decision, so that an account id repeated in the reason is masked
     * in the audit log as well. A decision Aegis does not have ends the call right there.
     */
    private val tool = ToolDescriptor<FlagForReviewArgs>(
        name = ToolDescriptors.FLAG_FOR_REVIEW,
        maskingPolicy = mapOf(
            "decisionId" to FieldPolicy.PLAIN,
            "reason" to FieldPolicy.FREE_TEXT,
            "confirm" to FieldPolicy.PLAIN,
        ),
        mutating = true,
        limitedMessage = "Too many requests to flag decisions in this period. Wait a minute before trying again.",
        validationHint = "decisionId and a reason of 10 to 500 characters are required.",
        relatedSecrets = { listOf(aegis.getDecision(requireNotNull(it.decisionId)).accountId) },
        // The confirmation of the user is the last check before the attempt is recorded:
        // an unconfirmed call with valid arguments is reported as a missing confirmation
        // and leaves no attempt behind.
        guard = { args ->
            if (args.confirm == true) {
                null
            } else {
                ToolAnswer.Refused(
                    AuditOutcome.CONFIRMATION_REQUIRED,
                    "CONFIRMATION_REQUIRED",
                    "Action not executed: flagging a decision for review needs the explicit confirmation of the user.",
                    "Explain that the decision will go to the manual-review queue, ask the user to confirm, " +
                        "then call again with the same arguments and confirm=true.",
                    decisionId = args.decisionId,
                )
            }
        },
    )

    @McpTool(
        name = "flag_for_review",
        description = "Send a recorded decision to the manual-review queue of Aegis, for example an approved " +
            "transaction the user has good reason to doubt. Nothing is executed unless confirm is true: call it " +
            "without confirm only to show the user what would happen, tell them, ask for their confirmation, and " +
            "call again with confirm=true. One case per transaction: if a case already exists it is returned " +
            "and nothing is changed. The reason is stored with the case, so it must not contain personal data " +
            "beyond what the investigation needs.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = false,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun flagForReview(
        context: McpTransportContext,
        @McpToolParam(description = "Id of the decision to flag, as returned by check_transaction or get_account_activity.")
        decisionId: Long? = null,
        @McpToolParam(description = "Why the decision needs an analyst, in 10 to 500 characters.")
        reason: String? = null,
        @McpToolParam(description = "Must be true to execute. Anything else leaves Aegis untouched.", required = false)
        confirm: Boolean? = false,
    ): CallToolResult = handler.handle(
        tool,
        context,
        FlagForReviewArgs(decisionId = decisionId, reason = reason, confirm = confirm),
        ::flag,
    )

    private fun flag(args: FlagForReviewArgs): ToolAnswer {
        val decisionId = requireNotNull(args.decisionId)
        val result = aegis.flagForReview(FlagDecisionRequest(decisionId, requireNotNull(args.reason).trim(), flaggedBy = FLAGGED_BY))
        return ToolAnswer.Ok(
            payload = ReviewFlag(
                caseId = result.caseId,
                transactionId = result.transactionId,
                status = result.status.name,
                priority = result.priority.name,
                slaDueAt = result.slaDueAt,
                created = result.created,
                guidance = if (result.created) {
                    "Aegis opened case ${result.caseId} with priority ${result.priority}. An analyst will review it by ${result.slaDueAt}."
                } else {
                    "Aegis already had case ${result.caseId} for this transaction, so nothing changed. " +
                        "It is ${result.status} with priority ${result.priority}."
                },
            ),
            decisionId = decisionId,
            transactionId = result.transactionId,
        )
    }

    private companion object {
        /** Recorded in Aegis as the author of the case note; the server has no user accounts of its own. */
        const val FLAGGED_BY = "aegis-mcp-server"
    }
}
