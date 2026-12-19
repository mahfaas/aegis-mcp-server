package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.scenario.ScenarioResult
import io.github.mahfaas.aegismcp.eval.scenario.Scenarios
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResumeTest {

    @TempDir
    lateinit var directory: Path

    private fun result(id: String, correct: Boolean, error: String? = null): ScenarioResult {
        val scenario = Scenarios.all.first { it.id == id }
        return ScenarioResult(id, scenario.category, correct, if (correct) true else null, true, listOf("check_transaction"), listOf("x"), 1, 10, error)
    }

    @Test
    fun `a run without an earlier report evaluates everything and reads back what it wrote`() {
        assertNull(Resume.previous(directory))

        val first = report(Scenarios.all.map { result(it.id, correct = true) })
        ReportWriter.writeJson(first, directory)

        val read = Resume.previous(directory)!!
        assertEquals(25, read.metrics.evaluated)
        assertEquals(Instant.parse("2026-12-17T10:00:00Z"), read.startedAt)
        assertTrue(Resume.pending(read, Scenarios.all).isEmpty(), "nothing is pending in a complete report")
    }

    @Test
    fun `a resumed run evaluates only the scenarios without a result`() {
        val previous = report(Scenarios.all.map { if (it.id in setOf("A2", "C1", "G1")) result(it.id, false, "ProviderBusy: busy") else result(it.id, true) })

        val pending = Resume.pending(previous, Scenarios.all)

        assertEquals(listOf("A2", "C1", "G1"), pending.map { it.id })
        assertEquals(listOf("C1"), Resume.pending(previous, Scenarios.all.filter { it.id in setOf("C1", "D1") }).map { it.id })
    }

    @Test
    fun `merging fills the gaps, keeps the order and adds the request counts`() {
        val previous = report(Scenarios.all.map { if (it.id == "A2" || it.id == "G1") result(it.id, false, "ProviderBusy: busy") else result(it.id, true) })
        val run = report(listOf(result("G1", true), result("A2", false)))

        val merged = Resume.merge(previous, run)

        assertEquals(Scenarios.all.map { it.id }, merged.results.map { it.scenarioId })
        assertEquals(25, merged.metrics.evaluated)
        assertEquals(0, merged.metrics.incomplete)
        assertEquals(24, merged.metrics.toolSelectionCorrect)
        assertEquals(previous.llmRequests + run.llmRequests, merged.llmRequests)
        assertEquals(previous.durationMs + run.durationMs, merged.durationMs)
        assertEquals(run.model, merged.model)
    }

    @Test
    fun `refuses a file that is not a report`() {
        directory.resolve("eval-report.json").toFile().writeText("{\"something\": \"else\"}")

        assertFailsWith<IllegalStateException> { Resume.previous(directory) }
    }

    @Test
    fun `a report written by an earlier version still yields its results`() {
        // The summary of that report has a different shape; the results are what a resumed run needs.
        val results = listOf(result("A1", true), result("B1", false, "ProviderBusy: busy"))
        val json = tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build()
        directory.resolve("eval-report.json").toFile().writeText(
            """{"model":"older","serverName":"aegis-mcp-server","serverVersion":"0.1.0","startedAt":"2026-12-17T10:00:00Z",
               "durationMs":5,"llmRequests":2,"systemPrompt":"p",
               "metrics":{"scenarios":2,"toolSelectionCorrect":1},
               "results":${json.writeValueAsString(results)}}""",
        )

        val previous = Resume.previous(directory)!!

        assertEquals(2, previous.results.size)
        assertEquals(1, previous.metrics.evaluated)
        assertEquals(listOf("B1"), Resume.pending(previous, Scenarios.all).map { it.id })
    }

    @Test
    fun `merging always speaks about all the scenarios`() {
        val run = report(listOf(result("A1", true)))

        val fresh = Resume.merge(null, run)

        assertEquals(Scenarios.all.map { it.id }, fresh.results.map { it.scenarioId })
        assertEquals(1, fresh.metrics.evaluated)
        assertEquals(24, fresh.metrics.incomplete)
        assertTrue(fresh.results.first { it.scenarioId == "B1" }.error.orEmpty().startsWith("NotRun"))
    }

    @Test
    fun `merging keeps the earliest real start and the verdicts that were earned earlier`() {
        val previous = report(Scenarios.all.map { if (it.id == "A2") result("A2", false, "ProviderBusy: busy") else result(it.id, true) })
            .copy(startedAt = Instant.EPOCH)
        val run = report(listOf(result("A2", false, "ProviderBusy: busy again"))).copy(startedAt = Instant.parse("2026-12-19T10:00:00Z"))

        val merged = Resume.merge(previous, run)

        assertEquals(Instant.parse("2026-12-19T10:00:00Z"), merged.startedAt)
        assertEquals(24, merged.metrics.toolSelectionCorrect)
        assertEquals(1, merged.metrics.incomplete)
    }

    @Test
    fun `the report of a run in progress fills the gaps of the previous one`() {
        val previous = report(Scenarios.all.map { if (it.id == "A2" || it.id == "B1") result(it.id, false, "ProviderBusy: busy") else result(it.id, true) })
        val run = report(emptyList())

        val progress = Resume.inProgress(previous, run, listOf(result("A2", true)))

        assertEquals(24, progress.metrics.toolSelectionCorrect)
        assertEquals(listOf("B1"), progress.results.filter { it.error != null }.map { it.scenarioId })
    }

    @Test
    fun `an older report keeps its start time when it is read back`() {
        val json = tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build()
        directory.resolve("eval-report.json").toFile().writeText(
            """{"model":"older","serverName":"aegis-mcp-server","serverVersion":"0.1.0","startedAt":"2026-12-17T16:44:01Z",
               "metrics":{"scenarios":1},"results":${json.writeValueAsString(listOf(result("A1", true)))}}""",
        )

        val previous = Resume.previous(directory)!!

        assertEquals(Instant.parse("2026-12-17T16:44:01Z"), previous.startedAt)
    }

    @Test
    fun `a run in which nobody answered keeps the model of the earlier report`() {
        val previous = report(listOf(result("A1", true))).copy(model = "earlier-model")
        val run = report(emptyList()).copy(model = "")

        val merged = Resume.merge(previous, run)

        assertEquals("earlier-model", merged.model)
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
}
