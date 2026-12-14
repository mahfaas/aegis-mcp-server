package io.github.mahfaas.aegismcp.prompts

import io.modelcontextprotocol.spec.McpSchema.PromptMessage
import io.modelcontextprotocol.spec.McpSchema.Role
import io.modelcontextprotocol.spec.McpSchema.TextContent
import org.springframework.ai.mcp.annotation.McpArg
import org.springframework.ai.mcp.annotation.McpPrompt
import org.springframework.stereotype.Component

/** Prompt templates that hand an agent a worked-out way through the tools. */
@Component
class InvestigationPrompts {

    @McpPrompt(
        name = "investigate_account",
        description = "Walks an agent through the recorded activity of one account and the decision that raised " +
            "suspicion, and has it end with a recommendation instead of a guess.",
    )
    fun investigateAccount(
        @McpArg(name = "accountId", description = "Account to investigate, for example ACC-998877.")
        accountId: String,
        @McpArg(name = "decisionId", description = "Id of the decision that raised the suspicion, when it is known.", required = false)
        decisionId: String? = null,
    ): PromptMessage = PromptMessage(Role.USER, TextContent(render(accountId, decisionId)))

    /** The investigation workflow as the text an agent receives. */
    fun render(accountId: String, decisionId: String?): String {
        val subject = decisionId?.trim()?.takeIf { it.isNotEmpty() }?.let { "decision $it" } ?: "the most recent DECLINED decision"
        return """
            Investigate the Aegis account `$accountId` and report only what its records prove.

            1. Call `get_account_activity` for `$accountId` with window `24h`, then with window `7d`. Note the verdict counts, the decline rate and the ids of the latest decisions.
            2. Call `explain_decision` for $subject. Read which rules fired and why.
            3. Call `list_rules` and compare the parameters of the rules that fired with the values quoted in the explanation.
            4. Report the verdict, the rules that fired, what stands out in the activity, and what you could not determine from the records.
            5. If the evidence warrants a manual review, say so and ask the user to confirm. Call `flag_for_review` only after an explicit confirmation, with `confirm=true` and a reason of at least 10 characters that names the evidence.

            State plainly when the account has no recorded decisions. Do not assume a decision that the tools did not return.
            """.trimIndent()
    }
}
