package io.github.mahfaas.aegismcp.tools

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ReasonsTest {

    @Test
    @DisplayName("splits a reason into the rule name and the explanation")
    fun `splits a reason into rule and explanation`() {
        assertEquals(
            TriggeredRule("VELOCITY", "6 transactions in 60s (max: 5)"),
            Reasons.parse("[VELOCITY] 6 transactions in 60s (max: 5)"),
        )
    }

    @Test
    @DisplayName("keeps an unformatted reason as a whole")
    fun `keeps an unformatted reason`() {
        assertEquals(TriggeredRule("", "Card BIN is blacklisted"), Reasons.parse("Card BIN is blacklisted"))
    }

    @Test
    @DisplayName("masks personal data inside the explanation")
    fun `masks personal data inside the explanation`() {
        val rule = Reasons.parse("[VELOCITY] Account ACC-998877 exceeded the limit", knownSecrets = listOf("ACC-998877"))

        assertEquals("Account ****8877 exceeded the limit", rule.explanation)
    }

    @Test
    @DisplayName("parses every reason in order")
    fun `parses every reason in order`() {
        val rules = Reasons.parseAll(listOf("[BLACKLIST] Card BIN 411111 is blacklisted", "[GEO_VELOCITY] impossible travel"))

        assertEquals(listOf("BLACKLIST", "GEO_VELOCITY"), rules.map { it.rule })
        assertEquals("impossible travel", rules[1].explanation)
    }
}
