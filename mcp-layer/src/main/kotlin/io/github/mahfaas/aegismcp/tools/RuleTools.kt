package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.RuleInfo
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component

/** Arguments of `get_rule`. */
data class RuleArgs(
    @field:NotBlank(message = "is required")
    @field:Size(max = 64, message = "must be at most 64 characters")
    @field:Pattern(regexp = "[A-Za-z0-9_]+", message = "must be a rule name such as VELOCITY")
    val name: String,
)

/** One rule of the engine inventory. */
data class RuleSummary(
    /** Name of the rule, as it appears in decisions. The name is case-insensitive when passed to `get_rule`. */
    val name: String,
    /** Position in the evaluation order; rules with a lower number run first. */
    val order: Int,
    val description: String,
    /** Parameters the rule currently holds, such as thresholds and windows, as the engine reports them. */
    val parameters: Map<String, Any?>,
)

/** Answer of `list_rules`. */
data class RuleInventory(
    val rules: List<RuleSummary>,
    val count: Int,
)

/**
 * Tools that read the configuration of the engine.
 *
 * @property aegis    client of the Aegis API
 * @property handler  pipeline every tool call goes through (rate limit, validation, audit)
 */
@Component
class RuleTools(
    private val aegis: AegisClient,
    private val handler: ToolCallHandler,
) {

    @McpTool(
        name = "list_rules",
        description = "List every rule the Aegis engine currently applies, in the order it applies them, with a " +
            "short description and the parameters each rule holds right now. Read-only.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun listRules(context: McpTransportContext): CallToolResult =
        handler.handle(ToolDescriptors.LIST_RULES, context, Unit) {
            val rules = aegis.listRules().map { summary(it) }
            ToolAnswer.Ok(RuleInventory(rules = rules, count = rules.size))
        }

    @McpTool(
        name = "get_rule",
        description = "Describe one rule of the Aegis engine by name: what it does to a transaction and the " +
            "parameters it holds right now. Names are case-insensitive. Read-only.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
    )
    fun getRule(
        context: McpTransportContext,
        @McpToolParam(description = "Name of the rule, for example VELOCITY.")
        name: String,
    ): CallToolResult = handler.handle(ToolDescriptors.GET_RULE, context, RuleArgs(name.trim()), ::rule)

    private fun rule(args: RuleArgs): ToolAnswer = ToolAnswer.Ok(summary(aegis.getRule(args.name)))

    private fun summary(rule: RuleInfo) =
        RuleSummary(name = rule.name, order = rule.order, description = rule.description, parameters = rule.parameters)
}
