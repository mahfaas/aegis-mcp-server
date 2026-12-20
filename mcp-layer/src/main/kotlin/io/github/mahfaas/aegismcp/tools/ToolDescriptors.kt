package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.privacy.PiiMasker.FieldPolicy

/** Static description and masking policy of every tool. */
object ToolDescriptors {

    /** Name of the only mutating tool; its descriptor lives in ReviewTools because it resolves identifiers through the Aegis client. */
    const val FLAG_FOR_REVIEW = "flag_for_review"

    /** A check submits a real transaction to the engine, so it is neither a read nor destructive. */
    val CHECK_TRANSACTION = ToolDescriptor<CheckTransactionArgs>(
        name = "check_transaction",
        maskingPolicy = mapOf(
            "transactionId" to FieldPolicy.PLAIN,
            "accountId" to FieldPolicy.ACCOUNT_ID,
            "cardBin" to FieldPolicy.CARD_BIN,
            "sourceIp" to FieldPolicy.IP_ADDRESS,
            "amount" to FieldPolicy.PLAIN,
            "currency" to FieldPolicy.PLAIN,
            "country" to FieldPolicy.PLAIN,
            "timestamp" to FieldPolicy.PLAIN,
            "merchantId" to FieldPolicy.PLAIN,
            "merchantCategory" to FieldPolicy.PLAIN,
        ),
        limitedMessage = "The transaction check budget for this period is used up. Wait a minute before checking another transaction.",
        validationHint = "accountId, cardBin (6 digits), amount (> 0), currency (3 letters) and country (2 letters) are required.",
    )

    val EXPLAIN_DECISION = ToolDescriptor<ExplainDecisionArgs>(
        name = "explain_decision",
        maskingPolicy = mapOf("decisionId" to FieldPolicy.PLAIN, "transactionId" to FieldPolicy.PLAIN),
        validationHint = "Pass a decisionId, or a transactionId when no decision id is known.",
    )

    val GET_ACCOUNT_ACTIVITY = ToolDescriptor<ActivityArgs>(
        name = "get_account_activity",
        maskingPolicy = mapOf("accountId" to FieldPolicy.ACCOUNT_ID, "window" to FieldPolicy.PLAIN),
    )

    val LIST_RULES = ToolDescriptor<Unit>(
        name = "list_rules",
        maskingPolicy = emptyMap(),
    )

    val GET_RULE = ToolDescriptor<RuleArgs>(
        name = "get_rule",
        maskingPolicy = mapOf("name" to FieldPolicy.PLAIN),
    )

    /** Every tool the server publishes, used wherever each tool needs an entry of its own. */
    val names: Set<String> = setOf(
        "ping",
        CHECK_TRANSACTION.name,
        EXPLAIN_DECISION.name,
        GET_ACCOUNT_ACTIVITY.name,
        LIST_RULES.name,
        GET_RULE.name,
        FLAG_FOR_REVIEW,
    )
}
