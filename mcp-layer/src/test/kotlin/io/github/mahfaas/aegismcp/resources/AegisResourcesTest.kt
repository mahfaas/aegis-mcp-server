package io.github.mahfaas.aegismcp.resources

import io.github.mahfaas.aegismcp.tools.DecisionTools
import io.github.mahfaas.aegismcp.tools.RuleTools
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AegisResourcesTest {

    private val rules: RuleTools = mock()
    private val decisions: DecisionTools = mock()
    private val resources = AegisResources(rules, decisions)

    private fun answer(text: String): CallToolResult =
        CallToolResult.builder().addTextContent(text).isError(false).build()

    @Test
    @DisplayName("aegis://rules is the answer of list_rules")
    fun `rules resource is the answer of list_rules`() {
        whenever(rules.listRules(McpTransportContext.EMPTY)).thenReturn(answer("""{"rules":[],"count":0}"""))

        assertEquals("""{"rules":[],"count":0}""", resources.ruleInventory(McpTransportContext.EMPTY))
    }

    @Test
    @DisplayName("aegis://decisions/{id} explains exactly that decision")
    fun `decision resource explains the decision of the uri`() {
        whenever(decisions.explainDecision(McpTransportContext.EMPTY, decisionId = 42L, transactionId = null))
            .thenReturn(answer("""{"decisionId":42,"accountId":"****8877"}"""))

        val text = resources.decision(McpTransportContext.EMPTY, decisionId = "42")

        assertEquals("""{"decisionId":42,"accountId":"****8877"}""", text)
        verify(decisions).explainDecision(McpTransportContext.EMPTY, decisionId = 42L, transactionId = null)
    }

    @Test
    @DisplayName("a failed read answers with the error of the tool")
    fun `a failed read keeps the error of the tool`() {
        whenever(decisions.explainDecision(McpTransportContext.EMPTY, decisionId = 99L, transactionId = null))
            .thenReturn(answer("""{"error":{"code":"NOT_FOUND"}}"""))

        val text = resources.decision(McpTransportContext.EMPTY, decisionId = "99")

        assertTrue(text.contains("NOT_FOUND"))
    }

    @Test
    fun `an answer without text becomes an explicit empty answer`() {
        val resource = AegisResources(rules, decisions)
        val result = CallToolResult.builder().structuredContent(mapOf("only" to "structured")).build()

        // Same conversion the resource applies, through a decision read that carries text only as structured content.
        whenever(decisions.explainDecision(McpTransportContext.EMPTY, decisionId = 1L, transactionId = null)).thenReturn(result)
        val text = resource.decision(McpTransportContext.EMPTY, decisionId = "1")

        assertTrue(text.contains("EMPTY_ANSWER"))
    }
    @Test
    @DisplayName("a decision id that is not a number is rejected before the tool runs")
    fun `a decision id that is not a number is rejected`() {
        val text = resources.decision(McpTransportContext.EMPTY, decisionId = "forty-two")

        assertTrue(text.contains("INVALID_ARGUMENTS"))
        verify(decisions, org.mockito.kotlin.never()).explainDecision(any(), decisionId = any(), transactionId = any())
    }
}
