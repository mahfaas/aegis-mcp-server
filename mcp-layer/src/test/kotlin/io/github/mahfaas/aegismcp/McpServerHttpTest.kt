package io.github.mahfaas.aegismcp

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Boots the server in its default HTTP profile and drives it through the
 * Streamable HTTP transport exactly like a real MCP client would:
 * initialize, notifications/initialized, tools/list, tools/call.
 *
 * The audit log runs on an in-memory database in PostgreSQL compatibility mode;
 * Flyway still creates its schema, so the migration is exercised on every run.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.datasource.url=jdbc:h2:mem:aegis-mcp;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=none",
        "aegis.security.token=test-token",
    ],
)
class McpServerHttpTest {

    @Autowired
    lateinit var context: WebServerApplicationContext

    private val accept = "application/json, text/event-stream"

    @Test
    fun `serves the MCP protocol over Streamable HTTP`() {
        val rest = RestClient.create("http://localhost:${requireNotNull(context.webServer).port}")

        val sessionId = rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT, accept)
            .header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
            .body(
                """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{
                  "protocolVersion":"2025-06-18","capabilities":{},
                  "clientInfo":{"name":"http-test","version":"1.0"}}}
                """.trimIndent(),
            )
            .exchange { _, response ->
                assertEquals(200, response.statusCode.value())
                val body = response.body.readAllBytes().decodeToString()
                assertContains(body, "aegis-mcp-server")
                val header = response.headers["Mcp-Session-Id"]?.firstOrNull()
                assertTrue(!header.isNullOrBlank(), "Mcp-Session-Id header")
                checkNotNull(header)
            }

        val initializedStatus = rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT, accept)
            .header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
            .header("Mcp-Session-Id", sessionId)
            .body("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
            .exchange { _, response -> response.statusCode.value() }
        assertTrue(initializedStatus in setOf(200, 202), "unexpected status $initializedStatus")

        val tools = rpc(rest, sessionId, """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        assertContains(tools, "\"ping\"")

        val pong = rpc(
            rest, sessionId,
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"ping","arguments":{}}}""",
        )
        assertContains(pong, "pong")
        assertContains(pong, "aegis-mcp-server")
    }

    private fun rpc(rest: RestClient, sessionId: String, body: String): String = requireNotNull(
        rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT, accept)
            .header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
            .header("Mcp-Session-Id", sessionId)
            .body(body)
            .retrieve()
            .body(String::class.java),
    )
}
