package io.github.mahfaas.aegismcp

import io.github.mahfaas.aegismcp.audit.AuditLogRepository
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.github.mahfaas.aegismcp.config.AegisProperties
import io.github.mahfaas.aegismcp.config.McpHttpTransportConfiguration
import io.github.mahfaas.aegismcp.security.BearerTokenFilter.Companion.fingerprintOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The HTTP transport is closed by default: every request needs the configured bearer
 * token, the health probe stays open, and a call that gets in is audited with the
 * transport and a fingerprint of the token instead of the token itself.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.datasource.url=jdbc:h2:mem:aegis-mcp;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=none",
        "aegis.security.token=e2e-token",
    ],
)
class McpHttpSecurityTest {

    companion object {
        private const val TOKEN = "e2e-token"
        private const val INITIALIZE = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",
            "capabilities":{},"clientInfo":{"name":"security-test","version":"1.0"}}}"""
    }

    @Autowired
    private lateinit var context: WebServerApplicationContext

    @Autowired
    private lateinit var auditLog: AuditLogRepository

    private lateinit var rest: RestClient

    @BeforeEach
    fun setUp() {
        auditLog.deleteAll()
        rest = RestClient.create("http://localhost:${requireNotNull(context.webServer).port}")
    }

    private fun mcp(token: String?, origin: String? = null) = rest.post()
        .uri("/mcp")
        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
        .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
        .apply { token?.let { header(HttpHeaders.AUTHORIZATION, "Bearer $it") } }
        .apply { origin?.let { header(HttpHeaders.ORIGIN, it) } }
        .body(INITIALIZE)
        .exchange { _, response -> response.statusCode.value() }

    @Test
    @DisplayName("a request without a token is refused before it reaches the MCP server")
    fun `refuses a request without a token`() {
        val status = rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body(INITIALIZE)
            .exchange { _, response ->
                assertEquals("Bearer realm=\"aegis-mcp\"", response.headers.getFirst(HttpHeaders.WWW_AUTHENTICATE))
                response.statusCode.value()
            }

        assertEquals(401, status)
    }

    @Test
    fun `refuses a wrong token`() {
        assertEquals(401, mcp(token = "not-the-token"))
    }

    @Test
    fun `accepts the configured token`() {
        assertEquals(200, mcp(token = TOKEN))
    }

    @Test
    fun `serves the health probe without a token and nothing else under actuator`() {
        val health = rest.get().uri("/actuator/health").exchange { _, response -> response.statusCode.value() }
        val prometheus = rest.get().uri("/actuator/prometheus").exchange { _, response -> response.statusCode.value() }

        assertEquals(200, health)
        assertEquals(401, prometheus)
    }

    @Test
    fun `refuses a call from an origin the server was not opened to`() {
        val status = mcp(token = TOKEN, origin = "https://evil.example")

        assertTrue(status in 400..499, "expected a client error, got $status")
    }

    @Test
    @DisplayName("a call that gets in is audited with the transport and a fingerprint of the token")
    fun `audits the transport and a fingerprint of the caller`() {
        val sessionId = rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $TOKEN")
            .body(INITIALIZE)
            .exchange { _, response -> response.headers["Mcp-Session-Id"]?.firstOrNull() ?: throw AssertionError("no session") }

        // A call with no id fails validation, which needs no Aegis and still writes an audit row.
        rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $TOKEN")
            .header("Mcp-Session-Id", sessionId)
            .body("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"explain_decision","arguments":{}}}""")
            .retrieve()
            .body(String::class.java)

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (auditLog.count() == 0L && System.nanoTime() < deadline) Thread.sleep(20)
        val row = auditLog.findAll().lastOrNull() ?: throw AssertionError("no audit row was written")
        assertEquals("explain_decision", row.toolName)
        assertEquals("http", row.transport)
        assertEquals(fingerprintOf(TOKEN), row.actorId)
        assertEquals(AuditOutcome.VALIDATION_FAILED, row.outcome)
    }

    @Test
    @DisplayName("the http profile does not start without a token")
    fun `does not start the http profile without a token`() {
        ApplicationContextRunner()
            .withPropertyValues("spring.profiles.active=http")
            .withBean(AegisProperties::class.java, java.util.function.Supplier { AegisProperties(security = AegisProperties.SecurityProperties(token = "  ")) })
            .withUserConfiguration(McpHttpTransportConfiguration::class.java)
            .run { applicationContext ->
                val failure = applicationContext.startupFailure
                    ?: throw AssertionError("the context must not start without a token")
                val root = generateSequence(failure) { it.cause }.last()
                assertTrue(root.message.orEmpty().contains("AEGIS_MCP_TOKEN"), root.message)
            }
    }
}
