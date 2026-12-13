package io.github.mahfaas.aegismcp.audit

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AuditPayloadsTest {

    @Test
    fun `serialises a value to JSON`() {
        val text = AuditPayloads.of(mapOf("accountId" to "****8877", "amount" to 1500, "verdict" to "DECLINED"))

        assertEquals("""{"accountId":"****8877","amount":1500,"verdict":"DECLINED"}""", text)
    }

    @Test
    fun `serialises an absent value`() {
        assertEquals("null", AuditPayloads.of(null))
    }

    @Test
    fun `cuts a payload that is longer than the cap and marks it as incomplete`() {
        val text = "x".repeat(AuditPayloads.MAX_LENGTH + 500)

        val stored = AuditPayloads.truncate(text)

        assertEquals(AuditPayloads.MAX_LENGTH, stored.length)
        assertTrue(stored.endsWith("...[truncated]"))
        assertTrue(text.startsWith(stored.removeSuffix("...[truncated]")))
    }

    @Test
    fun `keeps a payload that fits the cap unchanged`() {
        val text = "y".repeat(AuditPayloads.MAX_LENGTH)

        assertEquals(text, AuditPayloads.truncate(text))
    }

    @Test
    fun `applies a custom cap`() {
        val stored = AuditPayloads.truncate("abcdefghijklmnopqrstuvwxyz", maxLength = 20)

        assertEquals(20, stored.length)
        assertEquals("abcdef...[truncated]", stored)
    }
}
