package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.AegisClientException
import io.github.mahfaas.aegismcp.aegis.RuleInfo
import io.modelcontextprotocol.common.McpTransportContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RuleToolsTest {

    private val support = ToolTestSupport()
    private val aegis: AegisClient = mock()
    private lateinit var tools: RuleTools

    @BeforeEach
    fun setUp() {
        tools = RuleTools(aegis, support.handler)
    }

    @Test
    fun `lists the rules in the order of the engine`() {
        whenever(aegis.listRules()).thenReturn(
            listOf(
                RuleInfo("BLACKLIST", 10, "Declines blacklisted IPs and card BINs.", mapOf("blacklistedIps" to 2)),
                RuleInfo("VELOCITY", 30, "Declines too many transactions.", mapOf("maxTransactions" to 5, "windowSeconds" to 60)),
            ),
        )

        val payload = support.payloadOf(tools.listRules(McpTransportContext.EMPTY))
        val rules = payload["rules"] as List<*>

        assertEquals(2, (payload["count"] as Number).toInt())
        assertEquals(listOf("BLACKLIST", "VELOCITY"), rules.map { (it as Map<*, *>)["name"] })
        assertEquals(5, ((rules[1] as Map<*, *>)["parameters"] as Map<*, *>)["maxTransactions"])
        assertEquals(10, (rules[0] as Map<*, *>)["order"])
        assertEquals("list_rules", support.audit.entries.single().toolName)
    }

    @Test
    fun `describes one rule`() {
        whenever(aegis.getRule("velocity")).thenReturn(
            RuleInfo("VELOCITY", 30, "Declines too many transactions.", mapOf("maxTransactions" to 5)),
        )

        val text = support.textOf(tools.getRule(McpTransportContext.EMPTY, name = " velocity "))
        val payload = support.payloadOf(tools.getRule(McpTransportContext.EMPTY, name = " velocity "))

        assertEquals("VELOCITY", payload["name"], text) // the engine answers with the canonical name
        assertEquals("Declines too many transactions.", payload["description"], text)
    }

    @Test
    fun `reports a rule that is not registered`() {
        whenever(aegis.getRule("NOPE")).thenThrow(AegisClientException.NotFound("rule 'NOPE'"))

        val result = tools.getRule(McpTransportContext.EMPTY, name = "NOPE")

        assertTrue(result.isError() == true)
        assertEquals("NOT_FOUND", support.errorOf(result)["code"])
    }

    @Test
    fun `rejects a name that cannot be a rule name`() {
        val result = tools.getRule(McpTransportContext.EMPTY, name = "VELOCITY; drop")

        assertTrue(result.isError() == true)
        assertEquals("INVALID_ARGUMENTS", support.errorOf(result)["code"])
        verify(aegis, never()).getRule(any())
    }
}
