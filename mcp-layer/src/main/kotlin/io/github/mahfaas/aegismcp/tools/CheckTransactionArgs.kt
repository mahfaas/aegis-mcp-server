package io.github.mahfaas.aegismcp.tools

import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.math.BigDecimal

/** Arguments of `check_transaction`, exactly as the agent passes them. */
data class CheckTransactionArgs(
    @field:Size(max = 36, message = "must be at most 36 characters")
    val transactionId: String? = null,

    @field:NotBlank(message = "is required")
    @field:Size(max = 50, message = "must be at most 50 characters")
    val accountId: String,

    @field:NotBlank(message = "is required")
    @field:Pattern(regexp = "[0-9]{6}", message = "must be the first 6 digits of the card")
    val cardBin: String,

    @field:NotNull(message = "is required")
    @field:DecimalMin(value = "0.01", message = "must be a positive amount")
    val amount: BigDecimal,

    @field:NotBlank(message = "is required")
    @field:Pattern(regexp = "[A-Z]{3}", message = "must be a 3-letter ISO 4217 code, for example USD")
    val currency: String,

    @field:NotBlank(message = "is required")
    @field:Pattern(regexp = "[A-Z]{2}", message = "must be a 2-letter ISO 3166-1 code, for example US")
    val country: String,

    @field:Pattern(
        regexp = """\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:?\d{2})""",
        message = "must be an ISO-8601 instant with a time zone, for example 2026-12-08T18:54:59Z",
    )
    val timestamp: String? = null,

    @field:Size(max = 100, message = "must be at most 100 characters")
    val merchantId: String? = null,

    @field:Size(max = 100, message = "must be at most 100 characters")
    val merchantCategory: String? = null,

    @field:Size(max = 45, message = "must be at most 45 characters")
    val sourceIp: String? = null,
)
