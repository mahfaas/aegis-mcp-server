package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.agent.RecordedCall
import io.github.mahfaas.aegismcp.eval.agent.Transcript
import io.github.mahfaas.aegismcp.eval.scenario.Category
import io.github.mahfaas.aegismcp.eval.scenario.ScenarioResult
import io.github.mahfaas.aegismcp.eval.scenario.Scenarios
import io.github.mahfaas.aegismcp.eval.scenario.Scoring
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MetricsTest {

    private fun call(tool: String) = Transcript(listOf(RecordedCall(tool, emptyMap(), isError = false, answer = "", turn = 1)), null, 1)

    private fun errored(id: String): ScenarioResult {
        val scenario = Scenarios.all.first { it.id == id }
        return ScenarioResult(id, scenario.category, false, null, true, emptyList(), emptyList(), 0, 0, error = "ProviderBusy: busy")
    }

    @Test
    fun `a scenario that ended in an error carries no verdict and is left out of every accuracy`() {
        val a1 = Scoring.score(Scenarios.all.first { it.id == "A1" }, call("check_transaction"))
        val a2 = Scoring.score(Scenarios.all.first { it.id == "A2" }, call("explain_decision"))
        val f1 = Scoring.score(Scenarios.all.first { it.id == "F1" }, Transcript(emptyList(), "sunny", 1))

        val metrics = Metrics.of(listOf(a1, errored("B1"), a2, f1, errored("C1")))

        assertEquals(5, metrics.scenarios)
        assertEquals(3, metrics.evaluated)
        assertEquals(2, metrics.incomplete)
        assertEquals(2, metrics.toolSelectionCorrect)
        assertEquals(2.0 / 3, metrics.toolSelectionAccuracy)
        assertEquals(2, metrics.byCategory.getValue(Category.TRANSACTION_CHECK).evaluated, "a wrong tool is still a verdict")
        assertEquals(1, metrics.byCategory.getValue(Category.DECISION_EXPLANATION).incomplete)
    }

    @Test
    fun `with nothing evaluated there is no accuracy instead of a number`() {
        val metrics = Metrics.of(listOf(errored("A1"), errored("A2")))

        assertEquals(0, metrics.evaluated)
        assertEquals(2, metrics.incomplete)
        assertNull(metrics.toolSelectionAccuracy)
        assertNull(metrics.argumentAccuracy)
    }

    private fun report(results: List<ScenarioResult>): EvaluationReport = EvaluationReport(
        model = "m",
        serverName = "aegis-mcp-server",
        serverVersion = "0.1.0",
        startedAt = Instant.parse("2026-12-17T10:00:00Z"),
        durationMs = results.size * 10L,
        llmRequests = results.size,
        systemPrompt = "prompt",
        metrics = Metrics.of(results),
        results = results,
    )

    @Test
    fun `the report says what was not run`() {
        val a1 = Scoring.score(Scenarios.all.first { it.id == "A1" }, call("check_transaction"))
        val report = report(listOf(a1, errored("B1")))

        val markdown = ReportWriter.markdown(report)

        assertTrue(markdown.contains("| Tool selection accuracy | 1/1 (100.0%) |"), markdown)
        assertTrue(markdown.contains("1 of 2 evaluated, 1 not run (provider unavailable)"), markdown)
        assertTrue(markdown.contains("| B1 | decision explanation | - | - | - | not run: ProviderBusy |"), markdown)
    }
}
