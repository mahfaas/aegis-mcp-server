package io.github.mahfaas.aegismcp.privacy

import io.github.mahfaas.aegismcp.privacy.PiiMasker.FieldPolicy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PiiMaskerArgumentsTest {

    private val checkPolicy = mapOf(
        "transactionId" to FieldPolicy.PLAIN,
        "accountId" to FieldPolicy.ACCOUNT_ID,
        "cardBin" to FieldPolicy.CARD_BIN,
        "sourceIp" to FieldPolicy.IP_ADDRESS,
        "amount" to FieldPolicy.PLAIN,
    )

    @Nested
    @DisplayName("maskArguments")
    inner class MaskArguments {

        @Test
        fun `masks each argument according to its policy`() {
            val masked = PiiMasker.maskArguments(
                mapOf(
                    "transactionId" to "tx-001",
                    "accountId" to "ACC-998877",
                    "cardBin" to "411111",
                    "sourceIp" to "203.0.113.10",
                    "amount" to BigDecimal("1500.00"),
                ),
                checkPolicy,
            )

            assertEquals(
                mapOf(
                    "transactionId" to "tx-001",
                    "accountId" to "****8877",
                    "cardBin" to "41****",
                    "sourceIp" to "203.0.113.*",
                    "amount" to BigDecimal("1500.00"),
                ),
                masked,
            )
        }

        @Test
        fun `keeps the argument order and the non-string values`() {
            val arguments = linkedMapOf<String, Any?>(
                "accountId" to "ACC-998877",
                "amount" to BigDecimal.TEN,
                "confirm" to true,
                "hours" to 168,
                "note" to null,
            )

            val masked = PiiMasker.maskArguments(arguments, mapOf("accountId" to FieldPolicy.ACCOUNT_ID))

            assertEquals(listOf("accountId", "amount", "confirm", "hours", "note"), masked.keys.toList())
            assertEquals(BigDecimal.TEN, masked["amount"])
            assertEquals(true, masked["confirm"])
            assertEquals(168, masked["hours"])
            assertEquals(null, masked["note"])
        }

        @Test
        fun `treats an argument without a policy entry as free text`() {
            val masked = PiiMasker.maskArguments(
                mapOf("unknownArgument" to "contact john@example.com"),
                emptyMap(),
            )

            assertEquals(mapOf("unknownArgument" to "contact jo***@example.com"), masked)
        }

        @Test
        fun `hides inside free text the identifiers used elsewhere in the same call`() {
            val masked = PiiMasker.maskArguments(
                mapOf(
                    "decisionId" to "42",
                    "accountId" to "ACC-998877",
                    "sourceIp" to "203.0.113.10",
                    "reason" to "Card of ACC-998877 used from 203.0.113.10, customer denies it",
                ),
                mapOf(
                    "decisionId" to FieldPolicy.PLAIN,
                    "accountId" to FieldPolicy.ACCOUNT_ID,
                    "sourceIp" to FieldPolicy.IP_ADDRESS,
                    "reason" to FieldPolicy.FREE_TEXT,
                ),
            )

            assertEquals("Card of ****8877 used from 203.0.113.*, customer denies it", masked["reason"])
            assertFalse(masked.values.filterIsInstance<String>().any { it.contains("ACC-998877") })
        }

        @Test
        fun `masks a card BIN repeated inside free text like a BIN, not like a card number`() {
            val masked = PiiMasker.maskArguments(
                mapOf("cardBin" to "411111", "reason" to "BIN 411111 keeps showing up"),
                mapOf("cardBin" to FieldPolicy.CARD_BIN, "reason" to FieldPolicy.FREE_TEXT),
            )

            assertEquals("BIN 41**** keeps showing up", masked["reason"])
        }

        @Test
        fun `hides identifiers of the call that are not among the arguments`() {
            val masked = PiiMasker.maskArguments(
                mapOf("decisionId" to "42", "reason" to "Card of ACC-998877 was stolen"),
                mapOf("decisionId" to FieldPolicy.PLAIN, "reason" to FieldPolicy.FREE_TEXT),
                extraSecrets = listOf("ACC-998877"),
            )

            assertEquals("Card of ****8877 was stolen", masked["reason"])
        }

        @Test
        fun `does not treat a plain argument as a secret for free text`() {
            val masked = PiiMasker.maskArguments(
                mapOf("ruleName" to "VELOCITY", "reason" to "VELOCITY fired twice"),
                mapOf("ruleName" to FieldPolicy.PLAIN, "reason" to FieldPolicy.FREE_TEXT),
            )

            assertEquals("VELOCITY fired twice", masked["reason"])
        }
    }
}
