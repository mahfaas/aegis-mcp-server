package io.github.mahfaas.aegismcp.privacy

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArgumentValidatorTest {

    /** An argument set with one constraint per kind of failure. */
    private data class Sample(
        @field:NotBlank val accountId: String,
        @field:Positive val amount: BigDecimal,
        @field:Pattern(regexp = "[A-Z]{3}") val currency: String,
    )

    private lateinit var validator: ArgumentValidator

    @BeforeEach
    fun setUp() {
        validator = ArgumentValidator.withEnglishMessages()
    }

    @Test
    fun `reports english messages whatever the default locale of the JVM is`() {
        val original = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("ru"))
        try {
            val result = validator.validate(Sample("", BigDecimal.ZERO, "x"))

            assertEquals(listOf("must not be blank", "must be greater than 0", "must match \"[A-Z]{3}\""),
                result.violations.map { it.message })
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `accepts arguments that satisfy every constraint`() {
        val result = validator.validate(Sample("ACC-001", BigDecimal.TEN, "USD"))

        assertTrue(result.isValid)
        assertEquals(ValidationResult.VALID, result)
        assertEquals("", result.summary())
    }

    @Test
    fun `reports every rejected argument`() {
        val result = validator.validate(Sample("", BigDecimal("-1"), "usd"))

        assertFalse(result.isValid)
        assertEquals(
            listOf(
                Violation("accountId", "must not be blank"),
                Violation("amount", "must be greater than 0"),
                Violation("currency", "must match \"[A-Z]{3}\""),
            ),
            result.violations,
        )
    }

    @Test
    fun `summarises the violations in one line for the caller`() {
        val result = validator.validate(Sample(" ", BigDecimal.TEN, "euro"))

        assertEquals("accountId: must not be blank; currency: must match \"[A-Z]{3}\"", result.summary())
    }

    @Test
    fun `orders the violations by argument regardless of the declaration order`() {
        val result = validator.validate(Sample("", BigDecimal.ZERO, "x"))

        assertEquals(listOf("accountId", "amount", "currency"), result.violations.map { it.field })
    }
}
