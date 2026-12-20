package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.agent.ToolCallingAgent
import io.github.mahfaas.aegismcp.eval.agent.ToolExecutor
import io.github.mahfaas.aegismcp.eval.llm.ChatClient
import io.github.mahfaas.aegismcp.eval.mcp.McpHttp
import io.github.mahfaas.aegismcp.eval.scenario.Scenarios
import io.github.mahfaas.aegismcp.eval.stub.StubAegis
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The real evaluation: the server as it ships, started here with an in-memory audit log and
 * pointed at a stand-in for Aegis, driven by an LLM agent through a real chat provider.
 *
 * It costs requests at the provider, so it only runs when `AEGIS_LIVE_EVAL=true` is set next
 * to the key of the provider; a normal `./gradlew build` skips it. The reports it writes go to
 * `eval-harness/reports`.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.datasource.url=jdbc:h2:mem:aegis-live;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=none",
        "aegis.security.token=live-evaluation-token",
    ],
)
// Opt-in through a flag of its own: a key that merely sits in the environment of a developer
// must not turn every test run into a hundred requests to a chat provider.
@EnabledIfEnvironmentVariable(named = "AEGIS_LIVE_EVAL", matches = "true")
class LiveEvaluationTest {

    companion object {
        private const val TOKEN = "live-evaluation-token"
        private const val SERVER_NAME = "aegis-mcp-server"

        private lateinit var aegis: StubAegis

        /** The engine is a stand-in: the evaluation measures the agent, not Aegis. */
        @JvmStatic
        @DynamicPropertySource
        fun aegisStandIn(registry: DynamicPropertyRegistry) {
            aegis = StubAegis.start(0)
            registry.add("aegis.http.base-url") { aegis.baseUrl }
        }

        @JvmStatic
        @AfterAll
        fun stopStandIn() {
            aegis.stop()
        }
    }

    @Autowired
    private lateinit var context: WebServerApplicationContext

    @Test
    fun `an LLM agent answers the 25 scenarios`() {
        val server = McpHttp("http://localhost:${requireNotNull(context.webServer).port}/mcp", TOKEN).initialize()
        val tools = server.listTools()
        val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()
        val chat = ChatClient(
            models = Options.parse(emptyArray()).models,
            apiKey = System.getenv("OPENROUTER_API_KEY")
                ?: error("OPENROUTER_API_KEY is not set; the live evaluation needs the key of the chat provider."),
            // Free models allow about twenty requests a minute.
            minInterval = Duration.ofMillis(3_500),
            // The shared pool of the free models is busy for long stretches: keep trying for minutes.
            maxAttempts = 8,
            backoff = Duration.ofSeconds(5),
        )

        // A provider that is busy for hours must not cost the results of an earlier attempt:
        // only the scenarios without a result run again, the rest is kept from the report on disk.
        val out = Path.of("..", "eval-harness", "reports")
        val previous = Resume.previous(out)
        val pending = Resume.pending(previous, Scenarios.all)
        println("Evaluating ${pending.size} of ${Scenarios.all.size} scenarios")
        val serverName = server.serverInfo?.path("name")?.asString()
        val serverVersion = server.serverInfo?.path("version")?.asString()
        val runStartedAt = Instant.now()
        val run = Evaluator(ToolCallingAgent(chat, json), tools, ToolExecutor { call ->
            server.callTool(call.name, call.arguments(json))
        }).evaluate(pending, Options.DEFAULT_MODEL, serverName, serverVersion, { chat.requestCount }) { soFar ->
            // The report on disk follows the run scenario by scenario, so a run cut short keeps what it earned.
            val provisional = EvaluationReport(
                Options.DEFAULT_MODEL, serverName, serverVersion, runStartedAt, 0L, chat.requestCount,
                ToolCallingAgent.SYSTEM_PROMPT, Metrics.of(soFar), soFar,
            )
            val soFarReport = Resume.inProgress(previous, provisional, soFar)
            ReportWriter.writeJson(soFarReport, out)
            ReportWriter.writeMarkdown(soFarReport, out)
        }
        // The report names the model that actually answered, not the one that was asked for first.
        val answeredWith = chat.answeredBy.entries.joinToString(", ") { "${it.key} (${it.value} turns)" }
            .ifEmpty { "none: the provider did not answer a single request" }
        val final = Resume.merge(previous, run.copy(model = answeredWith))
        ReportWriter.writeJson(final, out)
        ReportWriter.writeMarkdown(final, out)
        println(ReportWriter.markdown(final))

        assertEquals(25, final.results.size)
        assertTrue(final.metrics.scenarios == 25)
        assertTrue(final.results.none { it.error != null }, "every scenario must run to the end: ${final.results.filter { it.error != null }}")
        assertTrue(aegis.hits.isNotEmpty(), "the agent never reached Aegis")
    }
}
