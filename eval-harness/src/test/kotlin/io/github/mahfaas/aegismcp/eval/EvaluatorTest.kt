package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.agent.ToolCallingAgent
import io.github.mahfaas.aegismcp.eval.llm.LanguageModel
import io.github.mahfaas.aegismcp.eval.llm.ProviderBusy
import io.github.mahfaas.aegismcp.eval.llm.Reply
import io.github.mahfaas.aegismcp.eval.mcp.ToolOutcome
import io.github.mahfaas.aegismcp.eval.mcp.ToolSpec
import io.github.mahfaas.aegismcp.eval.scenario.Scenarios
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Drives [Evaluator] with scripted models, so that the behaviour around failures is exact. */
class EvaluatorTest {

    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    private val tools = listOf(ToolSpec("ping", "pong", json.readTree("""{"type":"object"}""")))
    private val executor = io.github.mahfaas.aegismcp.eval.agent.ToolExecutor { ToolOutcome(false, "ok") }

    private val alwaysBusy = LanguageModel { _, _ -> throw ProviderBusy("busy") }

    private val alwaysDone = LanguageModel { _, _ -> Reply("done", emptyList()) }

    @Test
    fun `stops after three scenarios in a row that ended in an error and reports the rest as not run`() {
        val seen = mutableListOf<Int>()

        val report = Evaluator(ToolCallingAgent(alwaysBusy, json), tools, executor)
            .evaluate(Scenarios.all, "m", null, null, { 0 }) { soFar -> seen += soFar.size }

        assertEquals(25, report.results.size)
        assertEquals(3, report.results.count { it.error.orEmpty().startsWith("ProviderBusy") })
        assertEquals(22, report.results.count { it.error.orEmpty().startsWith(NotRun.because("")) })
        assertEquals(0, report.metrics.evaluated)
        assertEquals(listOf(1, 2, 3), seen)
    }

    @Test
    fun `a scenario that runs resets the count and the evaluation goes on`() {
        var calls = 0
        val alternating = LanguageModel { _, _ ->
            calls++
            if (calls % 2 == 1) throw ProviderBusy("busy") else Reply("done", emptyList())
        }

        val report = Evaluator(ToolCallingAgent(alternating, json), tools, executor)
            .evaluate(Scenarios.all.take(6), "m", null, null, { calls })

        assertEquals(6, report.results.size)
        assertEquals(3, report.metrics.evaluated)
        assertEquals(3, report.metrics.incomplete)
        assertEquals(6, calls)
    }

    @Test
    fun `hands over the results as they come, in the order of the scenarios`() {
        val seen = mutableListOf<List<String>>()

        val report = Evaluator(ToolCallingAgent(alwaysDone, json), tools, executor)
            .evaluate(Scenarios.all.take(4), "m", "aegis-mcp-server", "0.1.0", { 7 }) { soFar -> seen += soFar.map { it.scenarioId } }

        assertEquals(listOf(listOf("A1"), listOf("A1", "A2"), listOf("A1", "A2", "A3"), listOf("A1", "A2", "A3", "A4")), seen)
        assertEquals(4, report.metrics.evaluated)
        assertEquals(7, report.llmRequests)
        assertEquals("aegis-mcp-server", report.serverName)
        assertTrue(report.durationMs >= 0)
    }

    @Test
    fun `the limit can be switched off`() {
        val report = Evaluator(ToolCallingAgent(alwaysBusy, json), tools, executor, abortAfterConsecutiveErrors = 0)
            .evaluate(Scenarios.all.take(5), "m", null, null, { 0 })

        assertEquals(5, report.results.count { it.error.orEmpty().startsWith("ProviderBusy") })
    }
}
