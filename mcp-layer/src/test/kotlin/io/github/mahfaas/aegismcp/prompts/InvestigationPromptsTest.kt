package io.github.mahfaas.aegismcp.prompts

import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class InvestigationPromptsTest {

    private val prompts = InvestigationPrompts()

    @Test
    fun `names the account and the decision under investigation`() {
        val prompt = prompts.render(accountId = "ACC-998877", decisionId = " 42 ")

        assertContains(prompt, "`ACC-998877`")
        assertContains(prompt, "for decision 42")
    }

    @Test
    fun `without a decision id points at the most recent declined decision`() {
        val prompt = prompts.render(accountId = "ACC-998877", decisionId = null)

        assertContains(prompt, "for the most recent DECLINED decision")
        assertFalse(prompt.contains("for decision"))
    }

    @Test
    fun `walks the tools in order and gates the only mutating one`() {
        val prompt = prompts.render(accountId = "ACC-998877", decisionId = "42")

        val steps = listOf("get_account_activity", "explain_decision", "list_rules", "flag_for_review")
        assertEqualsInOrder(steps, prompt)
        assertContains(prompt, "confirm=true")
        assertContains(prompt, "explicit confirmation")
        assertContains(prompt, "Do not assume a decision that the tools did not return")
    }

    private fun assertEqualsInOrder(expected: List<String>, text: String) {
        val positions = expected.map { text.indexOf(it) }
        assertFalse(positions.contains(-1), "every tool must be named: $expected in text")
        assertEquals(positions, positions.sorted(), "tools must appear in the order of the workflow")
    }
}
