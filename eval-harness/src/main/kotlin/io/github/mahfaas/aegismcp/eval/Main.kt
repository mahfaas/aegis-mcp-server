package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.agent.ToolCallingAgent
import io.github.mahfaas.aegismcp.eval.agent.ToolExecutor
import io.github.mahfaas.aegismcp.eval.llm.ChatClient
import io.github.mahfaas.aegismcp.eval.mcp.McpHttp
import io.github.mahfaas.aegismcp.eval.scenario.ScenarioResult
import io.github.mahfaas.aegismcp.eval.scenario.Scenarios
import io.github.mahfaas.aegismcp.eval.stub.StubAegis
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/**
 * Command line entry point of the evaluation harness.
 *
 * It evaluates a running Aegis MCP server as a black box: it connects over MCP, takes the
 * tool descriptions the server publishes, lets an LLM agent (driven through an
 * OpenAI-compatible chat API) answer the 25 scenarios, and scores what the agent did.
 *
 * Environment:
 * - `AEGIS_MCP_TOKEN`: bearer token of the server under test;
 * - `OPENROUTER_API_KEY`: key of the chat provider.
 */
fun main(args: Array<String>) {
    val options = Options.parse(args)
    val json = JsonMapper.builder().findAndAddModules().build()

    val stub = options.stubAegisPort?.let { port ->
        StubAegis.start(port).also {
            println("Stub Aegis listening on ${it.baseUrl}; the server under test must point at it (AEGIS_BASE_URL)")
        }
    }
    try {
        val server = McpHttp(options.server, options.token).initialize()
        val tools = server.listTools()
        val serverName = server.serverInfo?.path("name")?.asString()
        val serverVersion = server.serverInfo?.path("version")?.asString()
        println("Server $serverName $serverVersion: ${tools.size} tools")

        val chat = ChatClient(options.models, options.apiKey, options.llmBaseUrl, Duration.ofMillis(options.pacingMs))
        val agent = ToolCallingAgent(chat, json)
        val executor = ToolExecutor { call -> server.callTool(call.name, call.arguments(json)) }
        val selected = Scenarios.all.filter { options.only.isEmpty() || it.id in options.only }
        val out = Path.of(options.out)
        val previous = if (options.resume) Resume.previous(out) else null
        val pending = Resume.pending(previous, selected)
        if (previous != null) {
            println("Resuming: ${selected.size - pending.size} of ${selected.size} scenario results are kept, ${pending.size} run again")
        }

        val run = Evaluator(agent, tools, executor)
            .evaluate(pending, options.model, serverName, serverVersion, { chat.requestCount }) { soFar ->
                // The report on disk follows the run scenario by scenario.
                val latest = soFar.last()
                val verdict = latest.error?.let { "not run" } ?: if (latest.toolSelectionCorrect) "ok" else "wrong"
                println("  ${latest.scenarioId}: $verdict (${soFar.size} of ${pending.size})")
                ReportWriter.writeJson(Resume.inProgress(previous, provisional(options, serverName, serverVersion, chat.requestCount, soFar), soFar), out)
            }
        // The report names the model that actually answered, not the one that was asked for first.
        val answeredWith = chat.answeredBy.entries.joinToString(", ") { "${it.key} (${it.value} turns)" }
            .ifEmpty { "none: no request was answered" }
        val report = Resume.merge(previous, run.copy(model = answeredWith))

        ReportWriter.writeJson(report, out)
        ReportWriter.writeMarkdown(report, out)
        println(ReportWriter.markdown(report))
        println("Reports written to ${out.toAbsolutePath()}")
    } finally {
        stub?.stop()
    }
}

/** The report of a run that is still going. */
private fun provisional(
    options: Options,
    serverName: String?,
    serverVersion: String?,
    llmRequests: Int,
    results: List<ScenarioResult>,
): EvaluationReport = EvaluationReport(
    model = options.model,
    serverName = serverName,
    serverVersion = serverVersion,
    startedAt = Instant.now(),
    durationMs = 0L,
    llmRequests = llmRequests,
    systemPrompt = ToolCallingAgent.SYSTEM_PROMPT,
    metrics = Metrics.of(results),
    results = results,
)

/** Command line options, with their defaults. */
class Options(
    val server: String,
    /** Models separated by commas, in order of preference. */
    val model: String,
    val llmBaseUrl: String,
    val out: String,
    val stubAegisPort: Int?,
    val only: Set<String>,
    val pacingMs: Long,
    val resume: Boolean,
) {
    /** Bearer token of the server under test. */
    val token: String? get() = System.getenv("AEGIS_MCP_TOKEN")

    /** Key of the chat provider; read from the environment so that it never appears on a command line. */
    val apiKey: String
        get() = System.getenv("OPENROUTER_API_KEY")
            ?: error("OPENROUTER_API_KEY is not set; it holds the key of the chat provider.")

    /** The models of [model] as a list. */
    val models: List<String>
        get() = model.split(',').map(String::trim).filter(String::isNotEmpty)

    companion object {
        /** Free models with tool calling, in order of preference; the first one that answers is used. */
        const val DEFAULT_MODEL = "google/gemma-4-31b-it:free,google/gemma-4-26b-a4b-it:free"
        const val DEFAULT_SERVER = "http://localhost:8081/mcp"

        fun parse(args: Array<String>): Options {
            require(args.none { it == "--help" || it == "-h" }) { USAGE }
            val map = mutableMapOf<String, String>()
            var i = 0
            while (i < args.size) {
                val arg = args[i].removePrefix("--")
                val value = if (arg.contains('=')) arg.substringAfter('=') else args.getOrNull(i + 1)?.takeUnless { it.startsWith("--") }
                map[arg.substringBefore('=')] = value.orEmpty()
                i += if (arg.contains('=') || value == null) 1 else 2
            }
            return Options(
                server = map["server"] ?: DEFAULT_SERVER,
                model = map["model"] ?: DEFAULT_MODEL,
                llmBaseUrl = map["llm-base-url"] ?: "https://openrouter.ai/api/v1",
                out = map["out"] ?: "eval-harness/reports",
                stubAegisPort = map["stub-aegis"]?.takeIf { it.isNotEmpty() }?.toIntOrNull(),
                only = map["only"].orEmpty().split(',').filter { it.isNotBlank() }.toSet(),
                pacingMs = map["pacing"]?.toLongOrNull() ?: 3_500L,
                resume = map["resume"] != null,
            )
        }

        private val USAGE = """
            Usage: eval-harness [options]
              --server <url>        MCP endpoint of the server under test (default $DEFAULT_SERVER)
              --model <id[,id]>     chat model(s) at the provider, in order of preference (default $DEFAULT_MODEL)
              --llm-base-url <url>  OpenAI-compatible API (default https://openrouter.ai/api/v1)
              --out <dir>           where the reports go (default eval-harness/reports)
              --stub-aegis <port>   start a stand-in for Aegis on that port before evaluating
              --only A1,B2          run a subset of the scenarios
              --pacing <ms>         minimum pause between chat requests (default 3500)
              --resume              keep the results of the report in --out and run only what is missing
            Environment: AEGIS_MCP_TOKEN is the bearer token of the server;
                         OPENROUTER_API_KEY is the key of the chat provider.
            """.trimIndent()
    }
}
