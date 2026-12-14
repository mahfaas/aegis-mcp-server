package io.github.mahfaas.aegismcp.resources

import io.github.mahfaas.aegismcp.tools.DecisionTools
import io.github.mahfaas.aegismcp.tools.RuleTools
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import io.modelcontextprotocol.spec.McpSchema.TextContent
import org.springframework.ai.mcp.annotation.McpResource
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component

/**
 * Read-only views on Aegis that an MCP client can attach to its context without
 * steering an agent through a tool call.
 *
 * Each resource is the answer of the tool that covers the same question, so a resource
 * and a tool can never disagree, and every resource read goes through the same pipeline
 * as a tool call: rate limit, audit, masking. A failed read answers with the error
 * object of the tool instead of an empty resource.
 */
@Component
class AegisResources(
    private val rules: RuleTools,
    private val decisions: DecisionTools,
) {

    @McpResource(
        name = "aegis-rules",
        uri = "aegis://rules",
        description = "The rules the Aegis engine applies right now, in execution order, with the parameters each one holds.",
        mimeType = "application/json",
    )
    fun ruleInventory(context: McpTransportContext): String = textOf(rules.listRules(context))

    @McpResource(
        name = "aegis-decision",
        uri = "aegis://decisions/{decisionId}",
        description = "One recorded decision of Aegis: the verdict, the rules that fired, and why.",
        mimeType = "application/json",
    )
    fun decision(
        context: McpTransportContext,
        @McpToolParam(description = "Id of the decision, as returned by check_transaction or get_account_activity.")
        decisionId: String,
    ): String {
        // URI variables arrive as strings; the tool works with the id as a number.
        val id = decisionId.trim().toLongOrNull()
            ?: return """{"error":{"code":"INVALID_ARGUMENTS","message":"The decision id in the URI must be a positive whole number."}}"""
        return textOf(decisions.explainDecision(context, decisionId = id, transactionId = null))
    }

    private fun textOf(result: CallToolResult): String =
        (result.content().firstOrNull() as? TextContent)?.text()
            ?: """{"error":{"code":"EMPTY_ANSWER","message":"The tool returned no text."}}"""
}
