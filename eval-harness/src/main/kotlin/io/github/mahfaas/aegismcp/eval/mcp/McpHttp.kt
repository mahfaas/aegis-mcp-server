package io.github.mahfaas.aegismcp.eval.mcp

import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.atomic.AtomicInteger

/** A tool as the server publishes it. */
data class ToolSpec(
    val name: String,
    val description: String,
    val inputSchema: JsonNode,
) {
    /** The function description sent to a chat model. */
    fun asOpenAiTool(json: JsonMapper): JsonNode = json.createObjectNode().apply {
        put("type", "function")
        putObject("function").apply {
            put("name", this@ToolSpec.name)
            put("description", this@ToolSpec.description)
            set("parameters", inputSchema)
        }
    }
}

/** The answer of a tool call as an agent reads it: the text, and whether the tool reported an error. */
data class ToolOutcome(
    val isError: Boolean,
    val text: String,
)

/**
 * Minimal MCP client for the Streamable HTTP transport: enough of JSON-RPC to list tools
 * and call them inside one session. The harness speaks to the server as a black box, over
 * the wire, exactly as an MCP host would.
 */
class McpHttp(
    private val endpoint: String,
    private val token: String? = null,
) {
    private val rest = org.springframework.web.client.RestClient.builder().baseUrl(endpoint).build()
    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    private val ids = AtomicInteger(10)
    private var sessionId: String? = null

    /** Server information published on `initialize`. */
    var serverInfo: JsonNode? = null
        private set

    fun initialize(): McpHttp {
        val (body, header) = exchange(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",
               "capabilities":{},"clientInfo":{"name":"aegis-mcp-eval","version":"0.1.0"}}}""",
        )
        sessionId = header
        serverInfo = body.path("result").path("serverInfo")
        // The protocol requires the acknowledgement before any other request.
        exchange("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        return this
    }

    fun listTools(): List<ToolSpec> {
        val tools = call("tools/list").path("result").path("tools")
        return (0 until tools.size()).map { i ->
            val tool = tools.get(i)
            ToolSpec(tool.path("name").asString(), tool.path("description").asString(), tool.path("inputSchema"))
        }
    }

    /** Calls a tool; the arguments are passed exactly as the agent produced them. */
    fun callTool(name: String, arguments: Map<String, Any?>): ToolOutcome {
        val request = json.createObjectNode().apply {
            put("name", name)
            set("arguments", json.valueToTree(arguments))
        }
        val result = call("tools/call", request).path("result")
        val isError = result.path("isError").asBoolean()
        val contents = result.path("content")
        val text = (0 until contents.size())
            .filter { contents.get(it).path("type").asString() == "text" }
            .joinToString("\n") { contents.get(it).path("text").asString() }
        val structured = result.path("structuredContent").takeUnless { it.isMissingNode }
        val full = if (structured == null || structured !is ObjectNode) text else "$text\n${json.writeValueAsString(structured)}"
        return ToolOutcome(isError, full)
    }

    private fun call(method: String, params: JsonNode? = null): JsonNode =
        exchange(
            json.createObjectNode().apply {
                put("jsonrpc", "2.0")
                put("id", ids.incrementAndGet())
                put("method", method)
                params?.let { set("params", it) }
            }.let { json.writeValueAsString(it) },
        ).first

    /** Sends one message; the answer comes framed as SSE or as plain JSON. */
    private fun exchange(message: String): Pair<JsonNode, String?> {
        val (status, body, header) = rest.post()
            .uri("")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .apply { token?.let { header("Authorization", "Bearer $it") } }
            .apply { sessionId?.let { header("Mcp-Session-Id", it) } }
            .body(message)
            .exchange { _, response ->
                Triple(
                    response.statusCode.value(),
                    response.body.readAllBytes().decodeToString(),
                    response.headers["Mcp-Session-Id"]?.firstOrNull(),
                )
            }
        check(status == 200 || status == 202) { "MCP $endpoint answered HTTP $status: ${body.take(300)}" }
        val start = body.indexOf('{')
        return if (start < 0) json.createObjectNode() to header else json.readTree(body.substring(start)) to header
    }
}
