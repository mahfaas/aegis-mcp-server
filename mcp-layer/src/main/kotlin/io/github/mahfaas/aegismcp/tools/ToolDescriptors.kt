package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.privacy.PiiMasker.FieldPolicy

/** Static description and masking policy of every tool. */
object ToolDescriptors {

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
}
