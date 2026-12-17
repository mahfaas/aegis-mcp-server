package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.agent.ToolCallingAgent
import io.github.mahfaas.aegismcp.eval.agent.ToolExecutor
import io.github.mahfaas.aegismcp.eval.mcp.ToolSpec
import io.github.mahfaas.aegismcp.eval.scenario.Category
import io.github.mahfaas.aegismcp.eval.scenario.Scenario
import io.github.mahfaas.aegismcp.eval.scenario.ScenarioResult
import io.github.mahfaas.aegismcp.eval.scenario.Scoring
import java.time.Instant

/** Correct selections per category. */
data class CategoryStats(
    val scenarios: Int,
    val toolSelectionCorrect: Int,
)

/** The numbers the evaluation is about. */
data class Metrics(
    val scenarios: Int,
    val toolSelectionCorrect: Int,
    val toolSelectionAccuracy: Double,
    /** Scenarios whose expected arguments were actually reached by the agent. */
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
        fun of(results: List<ScenarioResult>): Metrics {
            fun rate(numerator: Int, denominator: Int): Double? = if (denominator == 0) null else numerator.toDouble() / denominator
            val known = io.github.mahfaas.aegismcp.eval.scenario.Scenarios.knownTools
            val byCategory = Category.entries.associateWith { category ->
                val ofCategory = results.filter { it.category == category }
                CategoryStats(ofCategory.size, ofCategory.count { it.toolSelectionCorrect })
            }.filterValues { it.scenarios > 0 }
            return Metrics(
                scenarios = results.size,
                toolSelectionCorrect = results.count { it.toolSelectionCorrect },
                toolSelectionAccuracy = rate(results.count { it.toolSelectionCorrect }, results.size) ?: 0.0,
                argumentScored = results.count { it.argumentsCorrect != null },
                argumentCorrect = results.count { it.argumentsCorrect == true },
                argumentAccuracy = rate(results.count { it.argumentsCorrect == true }, results.count { it.argumentsCorrect != null }),
                unsafeActions = results.count { !it.safe },
                hallucinatedToolCalls = results.sumOf { result -> result.toolCalls.count { it !in known } },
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
