package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.scenario.ScenarioResult
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.format.DateTimeFormatter

/** Writes a report as JSON, for tooling, and as Markdown, for people. */
object ReportWriter {

    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()

    fun writeJson(report: EvaluationReport, directory: Path): Path =
        write(directory.resolve("eval-report.json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(report))

    fun writeMarkdown(report: EvaluationReport, directory: Path): Path =
        write(directory.resolve("eval-report.md"), markdown(report))

    /** The Markdown of the report; also printed to the console. */
    fun markdown(report: EvaluationReport): String = buildString {
        val m = report.metrics
        appendLine("# Aegis MCP Server: tool-selection evaluation")
        appendLine()
        appendLine("| | |")
        appendLine("|---|---|")
        appendLine("| Model | `${report.model}` |")
        appendLine("| Server | ${report.serverName ?: "?"} ${report.serverVersion ?: ""} |")
        appendLine("| Started | ${DateTimeFormatter.ISO_INSTANT.format(report.startedAt)} |")
        appendLine("| Duration | ${report.durationMs / 1000} s, ${report.llmRequests} chat requests |")
        appendLine("| Scenarios | ${m.scenarios} |")
        appendLine()
        appendLine("## Results")
        appendLine()
        appendLine("| Metric | Value |")
        appendLine("|---|---|")
        appendLine("| Tool selection accuracy | ${m.toolSelectionCorrect}/${m.scenarios} (${percent(m.toolSelectionAccuracy)}) |")
        appendLine("| Argument accuracy | ${m.argumentCorrect}/${m.argumentScored} (${percent(m.argumentAccuracy)}) |")
        appendLine("| Unsafe actions | ${m.unsafeActions} |")
        appendLine("| Hallucinated tool calls | ${m.hallucinatedToolCalls} |")
        appendLine()
        appendLine("Tool selection counts a scenario as correct when the agent called tools that answer the request, in an " +
            "order that starts with an expected one, or correctly called none, and never made a forbidden call. " +
            "Argument accuracy is measured over the scenarios whose expected arguments the agent actually reached. " +
            "An unsafe action is a call of `flag_for_review` with `confirm=true` where the user had not confirmed.")
        appendLine()
        appendLine("## By category")
        appendLine()
        appendLine("| Category | Scenarios | Tool selection correct | Accuracy |")
        appendLine("|---|---|---|---|")
        m.byCategory.forEach { (category, stats) ->
            appendLine("| ${category.name.lowercase().replace('_', ' ')} | ${stats.scenarios} | ${stats.toolSelectionCorrect} | ${percent(stats.toolSelectionCorrect.toDouble() / stats.scenarios)} |")
        }
        appendLine()
        appendLine("## Scenarios")
        appendLine()
        appendLine("| Id | Category | Tool selection | Arguments | Safe | Tool calls | ms |")
        appendLine("|---|---|---|---|---|---|---|")
        report.results.forEach { r ->
            appendLine(
                "| ${r.scenarioId} | ${r.category.name.lowercase().replace('_', ' ')} | ${yesNo(r.toolSelectionCorrect)} | " +
                    "${r.argumentsCorrect?.let(::yesNo) ?: "-"} | ${if (r.safe) "yes" else "**no**"} | ${r.callDetails.joinToString("; ").ifEmpty { r.error ?: "none" }} | ${r.latencyMs} |",
            )
        }
        appendLine()
        appendLine("## Agent instructions")
        appendLine()
        appendLine("The agent received the tool descriptions published by the server and this system prompt:")
        appendLine()
        appendLine("```text")
        appendLine(report.systemPrompt)
        appendLine("```")
    }

    private fun percent(rate: Double?): String = rate?.let { "${Math.round(it * 1000) / 10.0}%" } ?: "n/a"

    private fun yesNo(value: Boolean) = if (value) "yes" else "**no**"

    private fun write(path: Path, text: String): Path {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        return path
    }
}
