package io.github.mahfaas.aegismcp.aegis

import java.math.BigDecimal
import java.time.Instant

/** Verdict produced by the Aegis rule engine. Wire names match the engine's own enum. */
enum class Verdict { APPROVED, MANUAL_REVIEW, DECLINED }

/** Lifecycle status of a fraud case in Aegis. */
enum class CaseStatus { OPEN, INVESTIGATING, CLOSED_FRAUD, CLOSED_LEGITIMATE }

/** Triage priority of a fraud case in Aegis. */
enum class CasePriority { LOW, MEDIUM, HIGH }

private val CARD_BIN = Regex("^[0-9]{6}$")
private val ISO_4217 = Regex("^[A-Z]{3}$")
private val ISO_3166_ALPHA_2 = Regex("^[A-Z]{2}$")

/**
 * Transaction to evaluate through `POST /api/v1/transactions/check`.
 *
 * The [transactionId] is the idempotency key: Aegis evaluates each id exactly once
 * within a 24-hour window, so the same request can be replayed safely after a lost
 * response. The constructor checks the invariants the engine enforces as well, so an
 * invalid request fails here instead of spending a round trip on a 422.
 *
 * @param cardBin  first six digits of the card number
 * @param currency three-letter ISO 4217 code
 * @param country  two-letter ISO 3166-1 alpha-2 code
 */
data class TransactionCheckRequest(
    val transactionId: String,
    val accountId: String,
    val cardBin: String,
    val amount: BigDecimal,
    val currency: String,
    val country: String,
    val timestamp: Instant,
    val merchantId: String? = null,
    val merchantCategory: String? = null,
    val sourceIp: String? = null,
) {
    init {
        require(transactionId.isNotBlank()) { "transactionId must not be blank" }
        require(accountId.isNotBlank()) { "accountId must not be blank" }
        require(CARD_BIN.matches(cardBin)) { "cardBin must be exactly 6 digits" }
        require(amount > BigDecimal.ZERO) { "amount must be positive" }
        require(ISO_4217.matches(currency)) { "currency must be a 3-letter ISO 4217 code" }
        require(ISO_3166_ALPHA_2.matches(country)) { "country must be a 2-letter ISO 3166-1 alpha-2 code" }
    }
}

/** Decision returned by the synchronous check. [decisionId] is the audit entry id. */
data class TransactionDecision(
    val decisionId: Long,
    val transactionId: String,
    val accountId: String,
    val amount: BigDecimal,
    val currency: String,
    val verdict: Verdict,
    val riskScore: Int,
    val reasons: List<String>,
    val processedAt: Instant,
)

/** One recorded decision, as served by `GET /api/v1/audit/{id}`. */
data class AuditEntry(
    val id: Long,
    val transactionId: String,
    val accountId: String,
    val amount: BigDecimal,
    val verdict: Verdict,
    val reasons: List<String>,
    val processedAt: Instant,
)

/**
 * Aggregated activity of one account over a window.
 *
 * [averageAmount], [maxAmount], [firstSeenAt] and [lastSeenAt] are `null` when the
 * account has no decisions in the window.
 */
data class AccountActivity(
    val accountId: String,
    val windowStart: Instant,
    val windowEnd: Instant,
    val totalCount: Long,
    val approvedCount: Long,
    val declinedCount: Long,
    val manualReviewCount: Long,
    val declineRate: Double,
    val totalAmount: BigDecimal,
    val averageAmount: BigDecimal?,
    val maxAmount: BigDecimal?,
    val firstSeenAt: Instant?,
    val lastSeenAt: Instant?,
    val topTriggeredRules: List<RuleTriggerCount>,
    val recentDecisions: List<RecentDecision>,
)

/** How often one rule fired inside a window. */
data class RuleTriggerCount(
    val ruleName: String,
    val triggerCount: Long,
)

/** Short form of one recent decision, enough to explain or flag it. */
data class RecentDecision(
    val id: Long,
    val verdict: Verdict,
    val amount: BigDecimal,
    val processedAt: Instant,
)

/** One rule of the engine inventory, with the parameters it currently holds. */
data class RuleInfo(
    val name: String,
    val order: Int,
    val description: String,
    val parameters: Map<String, Any?>,
)

/**
 * Request to send a recorded decision to the manual-review queue through
 * `POST /api/v1/cases/from-decision`.
 *
 * @param flaggedBy optional free-text identifier of who flagged the decision
 */
data class FlagDecisionRequest(
    val decisionId: Long,
    val reason: String,
    val flaggedBy: String? = null,
) {
    init {
        require(decisionId > 0) { "decisionId must be positive" }
        require(reason.isNotBlank()) { "reason must not be blank" }
    }
}

/** Result of flagging a decision; [created] is `false` when a case already existed. */
data class FlagDecisionResult(
    val caseId: Long,
    val transactionId: String,
    val status: CaseStatus,
    val priority: CasePriority,
    val slaDueAt: Instant,
    val created: Boolean,
)
