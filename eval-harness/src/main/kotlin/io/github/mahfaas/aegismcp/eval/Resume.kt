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
 * A provider that answers `429` for hours, or a daily budget that runs out halfway,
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
        runCatching { json.treeToValue(tree, EvaluationReport::class.java) }.getOrNull()?.let { return it }
        val results = runCatching { json.treeToValue<List<ScenarioResult>>(tree.path("results")) }.getOrElse(notReadable)
        return EvaluationReport(
            model = tree.path("model").asString(""),
            serverName = tree.path("serverName").asString(""),
            serverVersion = tree.path("serverVersion").asString(""),
            startedAt = runCatching { Instant.parse(tree.path("startedAt").asString()) }.getOrDefault(Instant.EPOCH),
            durationMs = tree.path("durationMs").asLong(0L),
            llmRequests = tree.path("llmRequests").asInt(0),
            systemPrompt = tree.path("systemPrompt").asString(""),
            metrics = Metrics.of(results),
            results = results,
        )
    }

    /** The scenarios that have to run: all of them, or those the previous report left without a result. */
    fun pending(previous: EvaluationReport?, selected: List<io.github.mahfaas.aegismcp.eval.scenario.Scenario>): List<io.github.mahfaas.aegismcp.eval.scenario.Scenario> {
        if (previous == null) return selected
        val incomplete = previous.results.filter { it.error != null }.map { it.scenarioId }.toSet()
        return selected.filter { it.id in incomplete }
    }

    /**
     * The report as it stands: the results of the new run fill the gaps of the previous
     * report, and a scenario that is in neither is listed as not run, so the report always
     * speaks about all the scenarios.
     */
    fun merge(previous: EvaluationReport?, run: EvaluationReport): EvaluationReport {
        val byId = previous?.results.orEmpty().associateBy { it.scenarioId }.toMutableMap()
        run.results.forEach { result ->
            // A result of this run replaces an earlier one unless the earlier one is a verdict and this is not.
            val kept = byId[result.scenarioId]
            if (kept == null || kept.error != null || result.error == null) byId[result.scenarioId] = result
        }
        val results = Scenarios.all.map { byId[it.id] ?: NotRun.result(it, "no result yet") }
        val starts = listOfNotNull(previous?.startedAt, run.startedAt).filter { it != Instant.EPOCH }
        return (previous ?: run).copy(
            model = run.model.ifBlank { previous?.model ?: run.model },
            serverName = run.serverName ?: previous?.serverName,
            serverVersion = run.serverVersion ?: previous?.serverVersion,
            startedAt = starts.minOrNull() ?: run.startedAt,
            durationMs = (previous?.durationMs ?: 0L) + run.durationMs,
            llmRequests = (previous?.llmRequests ?: 0) + run.llmRequests,
            results = results,
            metrics = Metrics.of(results),
        )
    }

    /**
     * The report to write while a run is still going: what the run has so far fills the
     * gaps of the previous report.
     */
    fun inProgress(previous: EvaluationReport?, run: EvaluationReport, resultsSoFar: List<ScenarioResult>): EvaluationReport =
        merge(previous, run.copy(results = resultsSoFar, metrics = Metrics.of(resultsSoFar)))
}
