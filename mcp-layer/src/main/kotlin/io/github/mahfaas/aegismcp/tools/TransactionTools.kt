package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.AegisClientException
import io.github.mahfaas.aegismcp.aegis.TransactionCheckRequest
import io.github.mahfaas.aegismcp.aegis.Verdict
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.github.mahfaas.aegismcp.privacy.PiiMasker
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** Answer of `check_transaction`. Personal data is masked. */
data class CheckTransactionResult(
    /** `false` when this call evaluated the transaction, `true` when an earlier decision was returned. */
    val alreadyEvaluated: Boolean,
    /** Id of the decision in Aegis; accepted by `explain_decision` and `flag_for_review`. */
    val decisionId: Long,
    val transactionId: String,
    /** Account that sent the transaction, masked. */
    val accountId: String,
    val amount: BigDecimal,
    val currency: String?,
    val verdict: Verdict,
    /** Aggregated risk score from 0 to 100; absent when the decision was taken by an earlier call. */
    val riskScore: Int?,
    /** Rules that fired for this decision, with the explanation of the engine. */
    val triggeredRules: List<TriggeredRule>,
    val evaluatedAt: Instant,
    /** What the verdict means for the user. */
    val guidance: String,
)

/**
 * Tools that submit work to the fraud engine.
 *
 * @property aegis    client of the Aegis API
 * @property handler  pipeline every tool call goes through (rate limit, validation, audit)
 */
@Component
class TransactionTools(
    private val aegis: AegisClient,
    private val handler: ToolCallHandler,
) {

    @McpTool(
        name = "check_transaction",
        description = "Submit one transaction to the Aegis fraud engine and return its decision: APPROVED, " +
            "MANUAL_REVIEW or DECLINED, with the risk score and the rules that fired. This is a real " +
            "evaluation, not a dry run: the decision is recorded, it counts towards the velocity limit of " +
            "the account, and a MANUAL_REVIEW verdict opens a fraud case. Every transactionId is evaluated " +
            "exactly once: calling this again with the same transactionId returns the earlier decision " +
            "instead of evaluating again. Leave transactionId empty to have one generated.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = false,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun checkTransaction(
        context: McpTransportContext,
        @McpToolParam(description = "Idempotency key of the transaction. Reusing it returns the earlier decision.", required = false)
        transactionId: String? = null,
        @McpToolParam(description = "Account that sent the transaction, for example ACC-998877.")
        accountId: String,
        @McpToolParam(description = "First 6 digits of the card number.")
        cardBin: String,
        @McpToolParam(description = "Amount in major currency units, for example 1500.00.")
        amount: BigDecimal,
        @McpToolParam(description = "3-letter ISO 4217 currency code, for example USD.")
        currency: String,
        @McpToolParam(description = "2-letter ISO 3166-1 country code of the transaction, for example US.")
        country: String,
        @McpToolParam(description = "Time of the transaction as an ISO-8601 instant. Defaults to now.", required = false)
        timestamp: String? = null,
        @McpToolParam(description = "Merchant identifier.", required = false)
        merchantId: String? = null,
        @McpToolParam(description = "Category of the merchant, for example electronics.", required = false)
        merchantCategory: String? = null,
        @McpToolParam(description = "IP address the transaction came from.", required = false)
        sourceIp: String? = null,
    ): CallToolResult = handler.handle(
        ToolDescriptors.CHECK_TRANSACTION,
        context,
        CheckTransactionArgs(
            transactionId = transactionId,
            accountId = accountId,
            cardBin = cardBin,
            amount = amount,
            currency = currency,
            country = country,
            timestamp = timestamp,
            merchantId = merchantId,
            merchantCategory = merchantCategory,
            sourceIp = sourceIp,
        ),
        ::check,
    )

    private fun check(args: CheckTransactionArgs): ToolAnswer {
        val transactionId = args.transactionId?.trim()?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString()
        val request = TransactionCheckRequest(
            transactionId = transactionId,
            accountId = args.accountId,
            cardBin = args.cardBin,
            amount = args.amount,
            currency = args.currency,
            country = args.country,
            timestamp = args.timestamp?.let(Instant::parse) ?: Instant.now(),
            merchantId = args.merchantId,
            merchantCategory = args.merchantCategory,
            sourceIp = args.sourceIp,
        )
        val secrets = listOfNotNull(args.accountId, args.cardBin, args.sourceIp)

        return try {
            val decision = aegis.checkTransaction(request)
            ToolAnswer.Ok(
                payload = CheckTransactionResult(
                    alreadyEvaluated = false,
                    decisionId = decision.decisionId,
                    transactionId = decision.transactionId,
                    accountId = PiiMasker.maskAccountId(decision.accountId),
                    amount = decision.amount,
                    currency = decision.currency,
                    verdict = decision.verdict,
                    riskScore = decision.riskScore,
                    triggeredRules = Reasons.parseAll(decision.reasons, secrets),
                    evaluatedAt = decision.processedAt,
                    guidance = guidanceFor(decision.verdict),
                ),
                decisionId = decision.decisionId,
                transactionId = decision.transactionId,
            )
        } catch (e: AegisClientException.DuplicateTransaction) {
            // The engine evaluated this id before. That decision still stands; report it instead of failing.
            val earlier = aegis.findDecisionByTransactionId(e.transactionId)
                ?: return ToolAnswer.Refused(
                    AuditOutcome.NOT_FOUND, ALREADY_EVALUATED, ALREADY_EVALUATED_MESSAGE,
                    "Call explain_decision with the transaction id.", transactionId = e.transactionId,
                )
            ToolAnswer.Ok(
                payload = CheckTransactionResult(
                    alreadyEvaluated = true,
                    decisionId = earlier.id,
                    transactionId = earlier.transactionId,
                    accountId = PiiMasker.maskAccountId(earlier.accountId),
                    amount = earlier.amount,
                    currency = null,
                    verdict = earlier.verdict,
                    riskScore = null,
                    triggeredRules = Reasons.parseAll(earlier.reasons, secrets),
                    evaluatedAt = earlier.processedAt,
                    guidance = guidanceFor(earlier.verdict),
                ),
                decisionId = earlier.id,
                transactionId = earlier.transactionId,
            )
        }
    }

    private fun guidanceFor(verdict: Verdict): String = when (verdict) {
        Verdict.APPROVED -> "The engine found nothing suspicious. No further action is needed."
        Verdict.MANUAL_REVIEW ->
            "The engine parked the transaction for an analyst. Call explain_decision for the reasoning; " +
                "offer flag_for_review only if the user wants to add their own reason."
        Verdict.DECLINED ->
            "The engine declined the transaction. Call explain_decision if the user asks why."
    }

    private companion object {
        const val ALREADY_EVALUATED = "ALREADY_EVALUATED"
        const val ALREADY_EVALUATED_MESSAGE = "This transaction was evaluated earlier, but its decision is no longer available."
    }
}
