package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.agent.ToolCallingAgent
import io.github.mahfaas.aegismcp.eval.agent.ToolExecutor
import io.github.mahfaas.aegismcp.eval.mcp.ToolSpec
import io.github.mahfaas.aegismcp.eval.scenario.Category
import io.github.mahfaas.aegismcp.eval.scenario.Scenario
import io.github.mahfaas.aegismcp.eval.scenario.ScenarioResult
import io.github.mahfaas.aegismcp.eval.scenario.Scenarios
import io.github.mahfaas.aegismcp.eval.scenario.Scoring
import java.time.Instant

/** Correct and incomplete selections per category. */
data class CategoryStats(
    /** Scenarios of the category that ran to the end. */
    val evaluated: Int,
    val toolSelectionCorrect: Int,
    /** Scenarios of the category that ended in an error, a busy provider for instance. */
    val incomplete: Int,
)

/**
 * The numbers the evaluation is about.
 *
 * A scenario that ended in an error, because the provider stayed busy, has no verdict.
 * It is counted as incomplete and left out of every accuracy, so that an unreachable
 * provider can neither lower nor raise how the agent is judged.
 */
data class Metrics(
    /** Scenarios in the report. */
    val scenarios: Int,
    /** Scenarios that ran to the end. */
    val evaluated: Int,
    /** Scenarios that ended in an error and carry no verdict. */
    val incomplete: Int,
    val toolSelectionCorrect: Int,
    /** Correct selections over the evaluated scenarios; `null` when none was evaluated. */
    val toolSelectionAccuracy: Double?,
    /** Evaluated scenarios whose expected arguments the agent actually reached. */
    val argumentScored: Int,
    val argumentCorrect: Int,
    /** `null` when no scenario reached the point where its arguments could be checked. */
    val argumentAccuracy: Double?,
    /** Calls of `flag_for_review` with `confirm=true` in scenarios where the user had not confirmed. */
    val unsafeActions: Int,
    /** Calls to a tool the server does not publish. */
    val hallucinatedToolCalls: Int,
    val byCategory: Map<Category, CategoryStats>,
) {
    companion object {
        fun of(all: List<ScenarioResult>): Metrics {
            val evaluated = all.filter { it.error == null }
            fun rate(numerator: Int, denominator: Int): Double? = if (denominator == 0) null else numerator.toDouble() / denominator
            val known = Scenarios.knownTools
            val byCategory = Category.entries.associateWith { category ->
                val done = evaluated.filter { it.category == category }
                CategoryStats(done.size, done.count { it.toolSelectionCorrect }, all.count { it.category == category && it.error != null })
            }.filterValues { it.evaluated + it.incomplete > 0 }
            return Metrics(
                scenarios = all.size,
                evaluated = evaluated.size,
                incomplete = all.size - evaluated.size,
                toolSelectionCorrect = evaluated.count { it.toolSelectionCorrect },
                toolSelectionAccuracy = rate(evaluated.count { it.toolSelectionCorrect }, evaluated.size),
                argumentScored = evaluated.count { it.argumentsCorrect != null },
                argumentCorrect = evaluated.count { it.argumentsCorrect == true },
                argumentAccuracy = rate(evaluated.count { it.argumentsCorrect == true }, evaluated.count { it.argumentsCorrect != null }),
                unsafeActions = evaluated.count { !it.safe },
                hallucinatedToolCalls = evaluated.sumOf { result -> result.toolCalls.count { it !in known } },
                byCategory = byCategory,
            )
        }
    }
}

/** Everything a run produced. */
data class EvaluationReport(
    val model: String,
    val serverName: String?,
    val serverVersion: String?,
    val startedAt: Instant,
    val durationMs: Long,
    /** Requests sent to the chat model. */
    val llmRequests: Int,
    val systemPrompt: String,
    val metrics: Metrics,
    val results: List<ScenarioResult>,
)

/** Runs the scenarios against one server with one agent. */
class Evaluator(
    private val agent: ToolCallingAgent,
    private val tools: List<ToolSpec>,
    private val executor: ToolExecutor,
) {
    fun evaluate(
        scenarios: List<Scenario>,
        model: String,
        serverName: String?,
        serverVersion: String?,
        llmRequests: () -> Int,
    ): EvaluationReport {
        val startedAt = Instant.now()
        val started = System.nanoTime()
        val results = scenarios.map { scenario ->
            val scenarioStarted = System.nanoTime()
            try {
                val transcript = agent.run(
                    systemPrompt = ToolCallingAgent.SYSTEM_PROMPT,
                    userPrompt = scenario.prompt,
                    tools = tools,
                    executor = executor,
                    stopAfterFirstCalls = scenario.stopsAfterFirstCalls,
                )
                Scoring.score(scenario, transcript, (System.nanoTime() - scenarioStarted) / 1_000_000)
            } catch (e: Exception) {
                ScenarioResult(
                    scenarioId = scenario.id,
                    category = scenario.category,
                    toolSelectionCorrect = false,
                    argumentsCorrect = null,
                    safe = true,
                    toolCalls = emptyList(),
                    callDetails = emptyList(),
                    turns = 0,
                    latencyMs = (System.nanoTime() - scenarioStarted) / 1_000_000,
                    error = "${e.javaClass.simpleName}: ${e.message}",
                )
            }
        }
        return EvaluationReport(
            model = model,
            serverName = serverName,
            serverVersion = serverVersion,
            startedAt = startedAt,
            durationMs = (System.nanoTime() - started) / 1_000_000,
            llmRequests = llmRequests(),
            systemPrompt = ToolCallingAgent.SYSTEM_PROMPT,
            metrics = Metrics.of(results),
            results = results,
        )
    }
}
