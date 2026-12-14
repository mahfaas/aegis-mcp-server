package io.github.mahfaas.aegismcp.privacy

import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PiiMaskerTest {

    @Nested
    inner class StructuredValues {

        @ParameterizedTest
        @CsvSource(
            "ACC-998877, ****8877",
            "ACC-1, ****",
            "ACC-001, ****",
            "ACC-0042, ****0042",
            "1234567890, ****7890",
            "'  ACC-998877  ', ****8877",
        )
        fun `account id keeps only the last four characters`(input: String, expected: String) {
            assertEquals(expected, PiiMasker.maskAccountId(input))
        }

        @ParameterizedTest
        @CsvSource(
            "411111, 41****",
            "41111139, 41******",
            "41, **",
        )
        fun `card bin keeps the first two digits`(input: String, expected: String) {
            assertEquals(expected, PiiMasker.maskCardBin(input))
        }

        @ParameterizedTest
        @CsvSource(
            "203.0.113.10, 203.0.113.*",
            "10.0.0.1, 10.0.0.*",
            "256.1.1.1, *",
            "not-an-ip, *",
            "2001:db8:85a3::8a2e:370:7334, 2001:db8:85a3:*",
        )
        fun `ip keeps the network part`(input: String, expected: String) {
            assertEquals(expected, PiiMasker.maskIp(input))
        }

        @ParameterizedTest
        @CsvSource(
            "john.doe@example.com, jo***@example.com",
            "a@example.com, ***@example.com",
            "no-at-sign, ***",
        )
        fun `email keeps two characters of the local part`(input: String, expected: String) {
            assertEquals(expected, PiiMasker.maskEmail(input))
        }
    }

    @Nested
    inner class FreeText {

        @Test
        fun `masks a card number that passes the Luhn check`() {
            assertEquals(
                "card ************1111 declined",
                PiiMasker.maskText("card 4111111111111111 declined"),
            )
        }

        @ParameterizedTest
        @ValueSource(strings = ["4111 1111 1111 1111", "4111-1111-1111-1111"])
        fun `accepts spaces and hyphens between card number groups`(pan: String) {
            assertEquals(
                "card ************1111 declined",
                PiiMasker.maskText("card $pan declined"),
            )
        }

        @Test
        fun `leaves a long number that fails the Luhn check alone`() {
            val text = "ref 4111111111111112 ends"

            assertEquals(text, PiiMasker.maskText(text))
        }

        @Test
        fun `does not touch amounts, uuids, dates and short numbers`() {
            val text = "tx 8f14e45f-ceea-467f-a8e0-9a2d4d2b1d3a amount 1500.00 at 2026-12-08T18:54:59Z, 6 of 5"

            assertEquals(text, PiiMasker.maskText(text))
        }

        @Test
        fun `masks the account id mentioned in an engine reason`() {
            val reason = "Account ACC-998877 exceeded velocity limit: 6 transactions in 60s (max: 5)"

            val masked = PiiMasker.maskText(reason, knownSecrets = listOf("ACC-998877"))

            assertEquals("Account ****8877 exceeded velocity limit: 6 transactions in 60s (max: 5)", masked)
            assertFalse(masked.contains("ACC-998877"))
        }

        @Test
        fun `replaces every known secret regardless of case`() {
            val masked = PiiMasker.maskText("acc-998877 and ACC-998877", knownSecrets = listOf("ACC-998877"))

            assertEquals("****8877 and ****8877", masked)
        }

        @Test
        fun `a card bin passed as a known secret is masked like a bin`() {
            assertEquals("bin 41****", PiiMasker.maskText("bin 411111", knownSecrets = listOf("411111")))
        }

        @Test
        fun `an IP address passed as a known secret is masked like an address`() {
            assertEquals("from 203.0.113.*", PiiMasker.maskText("from 203.0.113.10", knownSecrets = listOf("203.0.113.10")))
        }

        @Test
        fun `masks a card BIN that the text names`() {
            assertEquals("Card BIN 41**** is blacklisted", PiiMasker.maskText("Card BIN 411111 is blacklisted"))
            assertEquals("bin: 42****", PiiMasker.maskText("bin: 427600"))
        }

        @Test
        fun `leaves a six-digit number alone when nothing names it a BIN`() {
            val text = "threshold 100000 exceeded by 150000"

            assertEquals(text, PiiMasker.maskText(text))
        }

        @Test
        fun `masks emails and IPv4 addresses in a sentence`() {
            assertEquals(
                "contact jo***@example.com from 203.0.113.*",
                PiiMasker.maskText("contact john@example.com from 203.0.113.10"),
            )
        }

        @Test
        fun `keeps masking an email that ends a sentence`() {
            assertEquals(
                "write to jo***@example.com.",
                PiiMasker.maskText("write to john@example.com."),
            )
        }
    }
}
