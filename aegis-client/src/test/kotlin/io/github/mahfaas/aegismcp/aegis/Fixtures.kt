package io.github.mahfaas.aegismcp.aegis

import java.math.BigDecimal
import java.time.Instant

/** Shared fixtures for the client tests. */
internal object Fixtures {

    val TIMESTAMP: Instant = Instant.parse("2026-12-08T18:54:59Z")
    val PROCESSED_AT: Instant = Instant.parse("2026-12-08T18:55:00Z")

    fun checkRequest(
        transactionId: String = "tx-001",
        accountId: String = "ACC-001",
        cardBin: String = "411111",
        amount: BigDecimal = BigDecimal("1500.00"),
        currency: String = "USD",
        country: String = "US",
        timestamp: Instant = TIMESTAMP,
    ) = TransactionCheckRequest(
        transactionId = transactionId,
        accountId = accountId,
        cardBin = cardBin,
        amount = amount,
        currency = currency,
        country = country,
        timestamp = timestamp,
        merchantId = "MCH-001",
        merchantCategory = "electronics",
        sourceIp = "203.0.113.10",
    )

    fun decision(
        verdict: Verdict = Verdict.DECLINED,
        riskScore: Int = 100,
    ) = TransactionDecision(
        decisionId = 42L,
        transactionId = "tx-001",
        accountId = "ACC-001",
        amount = BigDecimal("1500.00"),
        currency = "USD",
        verdict = verdict,
        riskScore = riskScore,
        reasons = listOf("[BLACKLIST] Card BIN 411111 is blacklisted"),
        processedAt = PROCESSED_AT,
    )

    fun auditEntry(id: Long = 42L, verdict: Verdict = Verdict.DECLINED) = AuditEntry(
        id = id,
        transactionId = "tx-001",
        accountId = "ACC-001",
        amount = BigDecimal("1500.00"),
        verdict = verdict,
        reasons = listOf("[BLACKLIST] Card BIN 411111 is blacklisted"),
        processedAt = PROCESSED_AT,
    )

    fun rule(name: String = "VELOCITY") = RuleInfo(
        name = name,
        order = 30,
        description = "Declines an account that sends more than maxTransactions within windowSeconds.",
        parameters = mapOf("maxTransactions" to 5, "windowSeconds" to 60L),
    )

    fun flagRequest(decisionId: Long = 42L) = FlagDecisionRequest(
        decisionId = decisionId,
        reason = "Customer disputes the transaction",
        flaggedBy = "analyst-1",
    )
}
