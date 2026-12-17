package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.mcp.McpHttp
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Speaks to a local server that answers like the MCP Streamable HTTP transport. */
class McpHttpTest {

    private lateinit var server: MockWebServer

    @BeforeEach
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    private fun reply(status: Int, body: String, vararg headers: Pair<String, String>) {
        val response = MockResponse.Builder().code(status).addHeader("Content-Type", "application/json")
        headers.forEach { (name, value) -> response.addHeader(name, value) }
        server.enqueue(response.body(body).build())
    }

    private fun take() = server.takeRequest(2, TimeUnit.SECONDS) ?: throw AssertionError("no request")

    @Test
    fun `opens a session and sends the token and the session id with every request`() {
        reply(200, """{"jsonrpc":"2.0","id":1,"result":{"serverInfo":{"name":"aegis-mcp-server","version":"0.1.0"}}}""", "Mcp-Session-Id" to "session-1")
        reply(202, "")
        reply(200, """{"jsonrpc":"2.0","id":11,"result":{"tools":[{"name":"ping","description":"pong","inputSchema":{"type":"object"}}]}}""")

        val client = McpHttp(server.url("/mcp").toString(), token = "secret").initialize()
        val tools = client.listTools()

        assertEquals("aegis-mcp-server", client.serverInfo?.path("name")?.asString())
        assertEquals("0.1.0", client.serverInfo?.path("version")?.asString())
        assertEquals(listOf("ping"), tools.map { it.name })
        // initialize, the acknowledgement and tools/list: three requests, all authenticated and on the same endpoint.
        val initialize = take()
        val acknowledgement = take()
        val list = take()
        listOf(initialize, acknowledgement, list).forEach { request ->
            assertEquals("Bearer secret", request.headers["Authorization"])
            assertEquals("/mcp", request.target)
        }
        assertNull(initialize.headers["Mcp-Session-Id"], "the first request carries no session yet")
        assertEquals("session-1", acknowledgement.headers["Mcp-Session-Id"])
        assertEquals("session-1", list.headers["Mcp-Session-Id"])
    }

    @Test
    fun `reads an answer framed as SSE`() {
        reply(200, """{"jsonrpc":"2.0","id":1,"result":{}}""", "Mcp-Session-Id" to "session-2")
        reply(202, "")
        reply(200, "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":11,\"result\":{\"tools\":[]}}\n\n")

        val client = McpHttp(server.url("/mcp").toString()).initialize()

        assertTrue(client.listTools().isEmpty())
    }

    @Test
    fun `a tool answer carries its text, its structured content and its error flag`() {
        reply(200, """{"jsonrpc":"2.0","id":1,"result":{}}""", "Mcp-Session-Id" to "session-3")
        reply(202, "")
        reply(
            200,
            """{"jsonrpc":"2.0","id":11,"result":{"isError":true,"content":[{"type":"text","text":"needs confirmation"}],
               "structuredContent":{"error":{"code":"CONFIRMATION_REQUIRED"}}}}""",
        )

        val outcome = McpHttp(server.url("/mcp").toString()).initialize().callTool("flag_for_review", mapOf("decisionId" to 42))

        assertTrue(outcome.isError)
        assertTrue(outcome.text.startsWith("needs confirmation"))
        assertTrue(outcome.text.contains("CONFIRMATION_REQUIRED"))
        take()
        take()
        val sent = take()
        assertTrue(sent.body!!.utf8().contains("\"decisionId\":42"))
    }

    @Test
    fun `refuses to continue when the server rejects a request`() {
        reply(401, """{"error":"unauthorized"}""")

        val error = runCatching { McpHttp(server.url("/mcp").toString()).initialize() }.exceptionOrNull()

        assertTrue(error is IllegalStateException, "got $error")
        assertFalse(error?.message.orEmpty().isBlank())
    }
}
