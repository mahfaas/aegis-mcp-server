package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.AccountActivity
import io.github.mahfaas.aegismcp.aegis.AuditEntry
import io.github.mahfaas.aegismcp.aegis.Verdict
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.github.mahfaas.aegismcp.privacy.PiiMasker
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Instant
import kotlin.math.roundToInt

/** Arguments of `explain_decision`: a decision id, or a transaction id to look the decision up. */
data class ExplainDecisionArgs(
    @field:Positive(message = "must be a positive id")
    val decisionId: Long? = null,

    @field:Size(max = 36, message = "must be at most 36 characters")
    val transactionId: String? = null,
)

/** Arguments of `get_account_activity`. */
data class ActivityArgs(
    @field:NotBlank(message = "is required")
    @field:Size(max = 50, message = "must be at most 50 characters")
    val accountId: String,

    @field:Pattern(regexp = "1h|24h|7d|30d", message = "must be one of 1h, 24h, 7d, 30d")
    val window: String = "24h",
)

/** Answer of `explain_decision`. Personal data is masked. */
data class DecisionExplanation(
    val decisionId: Long,
    val transactionId: String,
    /** Account the decision is about, masked. */
    val accountId: String,
    val amount: BigDecimal,
    val verdict: Verdict,
    val triggeredRules: List<TriggeredRule>,
    /** The decision in a few plain sentences. */
    val summary: String,
    val evaluatedAt: Instant,
    /** What the agent can offer to do next. */
    val guidance: String,
)

/** One recent decision of an account, short enough to list and to follow up with `explain_decision`. */
data class RecentDecisionSummary(
    val decisionId: Long,
    val verdict: Verdict,
    val amount: BigDecimal,
    val evaluatedAt: Instant,
)

/** Answer of `get_account_activity`. Personal data is masked. */
data class AccountActivityReport(
    /** Account the report is about, masked. */
    val accountId: String,
    val window: String,
    val windowStart: Instant,
    val windowEnd: Instant,
    val totalCount: Long,
    val approvedCount: Long,
    val declinedCount: Long,
    val manualReviewCount: Long,
    /** Declined decisions divided by all decisions in the window. */
    val declineRate: Double,
    /** Sum of the amounts in the window. Aegis stores no currency per decision, so this adds up different currencies. */
    val totalAmount: BigDecimal,
    val averageAmount: BigDecimal?,
    val maxAmount: BigDecimal?,
    val firstSeenAt: Instant?,
    val lastSeenAt: Instant?,
    val topTriggeredRules: List<TriggeredRule>,
    val recentDecisions: List<RecentDecisionSummary>,
    /** The activity in a few plain sentences, with anything that stands out. */
    val assessment: String,
)

/**
 * Tools that read what the engine recorded.
 *
 * @property aegis    client of the Aegis API
 * @property handler  pipeline every tool call goes through (rate limit, validation, audit)
 */
@Component
class DecisionTools(
    private val aegis: AegisClient,
    private val handler: ToolCallHandler,
) {

    @McpTool(
        name = "explain_decision",
        description = "Explain one recorded decision of Aegis: the verdict, the rules that fired and why, in plain " +
            "words. Pass the decisionId returned by check_transaction or get_account_activity, or a transactionId " +
            "to look the decision up. Read-only.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun explainDecision(
        context: McpTransportContext,
        @McpToolParam(description = "Id of the decision, as returned by check_transaction.", required = false)
        decisionId: Long? = null,
        @McpToolParam(description = "Transaction id, used to find the decision when its id is unknown.", required = false)
        transactionId: String? = null,
    ): CallToolResult = handler.handle(
        ToolDescriptors.EXPLAIN_DECISION,
        context,
        ExplainDecisionArgs(decisionId = decisionId, transactionId = transactionId),
        ::explain,
    )

    @McpTool(
        name = "get_account_activity",
        description = "Summarise what Aegis recorded for one account over a recent window: number of decisions, " +
            "how many were declined or sent to manual review, decline rate, amounts, the rules that fired most and " +
            "the latest decision ids. Read-only.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun getAccountActivity(
        context: McpTransportContext,
        @McpToolParam(description = "Account to look at, for example ACC-998877.")
        accountId: String,
        @McpToolParam(description = "Lookback window: 1h, 24h, 7d or 30d. Defaults to 24h.", required = false)
        window: String = "24h",
    ): CallToolResult = handler.handle(
        ToolDescriptors.GET_ACCOUNT_ACTIVITY,
        context,
        ActivityArgs(accountId = accountId, window = window),
        ::activity,
    )

    private fun explain(args: ExplainDecisionArgs): ToolAnswer {
        val transactionId = args.transactionId?.trim()?.takeIf { it.isNotEmpty() }
        val entry: AuditEntry = when {
            args.decisionId != null -> aegis.getDecision(args.decisionId)

            transactionId != null ->
                aegis.findDecisionByTransactionId(transactionId)
                    ?: return ToolAnswer.Refused(
                        AuditOutcome.NOT_FOUND, "NOT_FOUND", "Aegis never evaluated a transaction with this id.",
                        "Check the transaction id, or call check_transaction to have it evaluated.",
                        transactionId = transactionId,
                    )

            else -> return ToolAnswer.Refused(
                AuditOutcome.VALIDATION_FAILED, "INVALID_ARGUMENTS", "Either decisionId or transactionId is required.",
                "Pass a decision id, or a transaction id when no decision id is known.",
            )
        }

        return ToolAnswer.Ok(
            payload = DecisionExplanation(
                decisionId = entry.id,
                transactionId = entry.transactionId,
                accountId = PiiMasker.maskAccountId(entry.accountId),
                amount = entry.amount,
                verdict = entry.verdict,
                triggeredRules = Reasons.parseAll(entry.reasons, listOf(entry.accountId))
                    .map { it.copy(description = ruleDescriptions()[it.rule]) },
                summary = summarise(entry),
                evaluatedAt = entry.processedAt,
                guidance = guidanceFor(entry.verdict),
            ),
            decisionId = entry.id,
            transactionId = entry.transactionId,
        )
    }

    private fun activity(args: ActivityArgs): ToolAnswer {
        val window = args.window.trim()
        val activity: AccountActivity = aegis.getAccountActivity(args.accountId, HOURS_PER_WINDOW.getValue(window))

        return ToolAnswer.Ok(
            payload = AccountActivityReport(
                accountId = PiiMasker.maskAccountId(activity.accountId),
                window = window,
                windowStart = activity.windowStart,
                windowEnd = activity.windowEnd,
                totalCount = activity.totalCount,
                approvedCount = activity.approvedCount,
                declinedCount = activity.declinedCount,
                manualReviewCount = activity.manualReviewCount,
                declineRate = activity.declineRate,
                totalAmount = activity.totalAmount,
                averageAmount = activity.averageAmount,
                maxAmount = activity.maxAmount,
                firstSeenAt = activity.firstSeenAt,
                lastSeenAt = activity.lastSeenAt,
                topTriggeredRules = activity.topTriggeredRules.map {
                    TriggeredRule(
                        rule = it.ruleName,
                        explanation = "fired ${it.triggerCount} time(s) in this window",
                        description = ruleDescriptions()[it.ruleName],
                    )
                },
                recentDecisions = activity.recentDecisions.map {
                    RecentDecisionSummary(it.id, it.verdict, it.amount, it.processedAt)
                },
                assessment = assess(window, activity),
            ),
        )
    }

    /**
     * What each rule does in general. The inventory is not essential for an explanation,
     * so a failure to read it leaves the descriptions out instead of failing the call.
     */
    private fun ruleDescriptions(): Map<String, String> =
        runCatching { aegis.listRules().associate { it.name to it.description } }.getOrDefault(emptyMap())

    private fun summarise(entry: AuditEntry): String {
        val rules = Reasons.parseAll(entry.reasons)
        val outcome = when (entry.verdict) {
            Verdict.APPROVED -> "approved the transaction"
            Verdict.MANUAL_REVIEW -> "sent the transaction to manual review, where an analyst decides"
            Verdict.DECLINED -> "declined the transaction"
        }
        val cause = if (rules.isEmpty() || rules.all { it.rule.isEmpty() }) {
            if (rules.isEmpty()) "No rule fired." else rules.joinToString(" ") { it.explanation }
        } else {
            "The rules that fired were ${rules.joinToString { it.rule }}. " +
                rules.joinToString(" ") { "${it.rule}: ${it.explanation.trimEnd('.')}." }
        }
        return "Aegis $outcome (decision ${entry.id}, ${entry.amount} ${entry.processedAt}). $cause"
    }

    private fun assess(window: String, activity: AccountActivity): String {
        if (activity.totalCount == 0L) {
            return "Aegis recorded no decisions for this account in the last $window."
        }
        val percent = (activity.declineRate * 100).roundToInt()
        val notes = mutableListOf<String>()
        if (activity.declinedCount >= 3 || activity.declineRate >= 0.5) notes += "The decline rate is high."
        if (activity.manualReviewCount > 0) notes += "At least one decision is waiting for an analyst."
        if (activity.recentDecisions.isNotEmpty()) notes += "The latest decision ids can be passed to explain_decision."
        return "Aegis recorded ${activity.totalCount} decision(s) in the last $window: ${activity.approvedCount} approved, " +
            "${activity.declinedCount} declined, ${activity.manualReviewCount} sent to manual review; decline rate $percent%. " +
            "Amounts are summed across currencies." +
            if (notes.isEmpty()) "" else " " + notes.joinToString(" ")
    }

    private fun guidanceFor(verdict: Verdict): String = when (verdict) {
        Verdict.APPROVED -> "Nothing is pending. Offer flag_for_review only if the user has a reason to doubt the approval."
        Verdict.MANUAL_REVIEW ->
            "The decision is already in the review queue; an analyst will look at it. " +
                "Use flag_for_review only to add a reason of the user."
        Verdict.DECLINED -> "The engine blocked the transaction automatically. No further action is needed unless the user disputes it."
    }

    private companion object {
        val HOURS_PER_WINDOW = mapOf("1h" to 1, "24h" to 24, "7d" to 168, "30d" to 720)
    }
}
