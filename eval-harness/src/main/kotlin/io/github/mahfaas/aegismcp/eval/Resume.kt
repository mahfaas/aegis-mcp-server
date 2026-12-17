package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.scenario.ScenarioResult
import io.github.mahfaas.aegismcp.eval.scenario.Scenarios
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import tools.jackson.module.kotlin.treeToValue
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * Carries a run over several attempts.
 *
 * A provider that answers `429` for a while, or a daily budget that runs out halfway,
 * must not cost the results that were already earned: a resumed run evaluates only the
 * scenarios the previous report has no result for and keeps everything else.
 */
object Resume {

    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()

    /**
     * The report in [directory], or `null` when there is none yet.
     *
     * A report written by an earlier version of the harness may summarise differently.
     * Its per-scenario results are what a resumed run needs, so they are read on their own
     * when the whole report does not deserialise.
     */
    fun previous(directory: Path): EvaluationReport? {
        val file = directory.resolve("eval-report.json")
        if (!Files.isRegularFile(file)) return null
        val notReadable: (Throwable) -> Nothing = { e -> error("${file.toAbsolutePath()} is not a report this harness wrote: ${e.message}") }
        val tree = runCatching { json.readTree(Files.readString(file)) }.getOrElse(notReadable)
        val whole = runCatching { json.treeToValue(tree, EvaluationReport::class.java) }.getOrNull()
        if (whole != null) return whole
        val results = runCatching { json.treeToValue<List<ScenarioResult>>(tree.path("results")) }.getOrElse(notReadable)
        return EvaluationReport(
            model = tree.path("model").asString(""),
            serverName = tree.path("serverName").asString(""),
            serverVersion = tree.path("serverVersion").asString(""),
            startedAt = Instant.EPOCH,
            durationMs = 0,
            llmRequests = 0,
            systemPrompt = "",
            metrics = Metrics.of(results),
            results = results,
        )
    }

    /** The scenarios that have to run: all of them, or those the previous report left incomplete. */
    fun pending(previous: EvaluationReport?, selected: List<io.github.mahfaas.aegismcp.eval.scenario.Scenario>): List<io.github.mahfaas.aegismcp.eval.scenario.Scenario> {
        if (previous == null) return selected
        val incomplete = previous.results.filter { it.error != null }.map { it.scenarioId }.toSet()
        return selected.filter { it.id in incomplete }
    }

    /** Fills the gaps of [previous] with the results of the new run. */
    fun merge(previous: EvaluationReport, run: EvaluationReport): EvaluationReport {
        val results = previous.results.associateBy { it.scenarioId } + run.results.associateBy { it.scenarioId }
        val order = Scenarios.all.map { it.id }.withIndex().associate { it.value to it.index }
        return previous.copy(
            model = run.model,
            durationMs = previous.durationMs + run.durationMs,
            llmRequests = previous.llmRequests + run.llmRequests,
            results = results.values.sortedBy { order[it.scenarioId] ?: it.scenarioId.toIntOrNull() ?: 999 },
            metrics = Metrics.of(results.values.toList()),
        )
    }
}
