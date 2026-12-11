package io.github.mahfaas.aegismcp.aegis

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AegisRequestsTest {

    @Nested
    @DisplayName("TransactionCheckRequest")
    inner class CheckRequest {

        @Test
        fun `accepts a well-formed transaction`() {
            val request = Fixtures.checkRequest()

            assertEquals("tx-001", request.transactionId)
            assertEquals(BigDecimal("1500.00"), request.amount)
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(
            "blank transactionId, ' ', ACC-001, 411111, 1500, USD, US, transactionId must not be blank",
            "blank accountId, tx-001, ' ', 411111, 1500, USD, US, accountId must not be blank",
            "five-digit card BIN, tx-001, ACC-001, 41111, 1500, USD, US, cardBin must be exactly 6 digits",
            "non-numeric card BIN, tx-001, ACC-001, 41111A, 1500, USD, US, cardBin must be exactly 6 digits",
            "zero amount, tx-001, ACC-001, 411111, 0, USD, US, amount must be positive",
            "negative amount, tx-001, ACC-001, 411111, -1, USD, US, amount must be positive",
            "lowercase currency, tx-001, ACC-001, 411111, 1500, usd, US, currency must be a 3-letter ISO 4217 code",
            "four-letter currency, tx-001, ACC-001, 411111, 1500, USDX, US, currency must be a 3-letter ISO 4217 code",
            "three-letter country, tx-001, ACC-001, 411111, 1500, USD, USA, country must be a 2-letter ISO 3166-1 alpha-2 code",
        )
        fun `rejects an invalid transaction`(
            case: String,
            transactionId: String,
            accountId: String,
            cardBin: String,
            amount: String,
            currency: String,
            country: String,
            expectedMessage: String,
        ) {
            val error = assertThrows<IllegalArgumentException> {
                Fixtures.checkRequest(
                    transactionId = transactionId,
                    accountId = accountId,
                    cardBin = cardBin,
                    amount = BigDecimal(amount),
                    currency = currency,
                    country = country,
                )
            }

            assertEquals(expectedMessage, error.message, case)
        }
    }

    @Nested
    @DisplayName("FlagDecisionRequest")
    inner class FlagRequest {

        @Test
        fun `accepts a well-formed request`() {
            val request = Fixtures.flagRequest()

            assertEquals(42L, request.decisionId)
            assertEquals("analyst-1", request.flaggedBy)
        }

        @Test
        fun `rejects a blank reason`() {
            val error = assertThrows<IllegalArgumentException> { FlagDecisionRequest(42L, "   ") }

            assertEquals("reason must not be blank", error.message)
        }

        @Test
        fun `rejects a non-positive decision id`() {
            val error = assertThrows<IllegalArgumentException> { FlagDecisionRequest(0, "suspicious") }

            assertEquals("decisionId must be positive", error.message)
        }

        @Test
        fun `does not require a flagger`() {
            val request = FlagDecisionRequest(42L, "suspicious")

            assertNull(request.flaggedBy)
        }

        @Test
        fun `keeps the reason exactly as written`() {
            val request = FlagDecisionRequest(42L, "  looks like fraud  ")

            assertTrue(request.reason.startsWith("  "))
        }
    }
}
