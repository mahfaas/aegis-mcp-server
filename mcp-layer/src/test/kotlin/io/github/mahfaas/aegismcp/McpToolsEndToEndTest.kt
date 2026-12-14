package io.github.mahfaas.aegismcp

import io.github.mahfaas.aegismcp.audit.AuditLogRepository
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Drives the real MCP transport end to end: JSON-RPC over Streamable HTTP, the argument
 * binding and schema generation of Spring AI, the call pipeline, the HTTP client and the
 * audit log. Aegis itself is replaced by a local HTTP server that answers like its REST API.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.datasource.url=jdbc:h2:mem:aegis-mcp;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=none",
        "aegis.security.token=test-token",
        "aegis.http.resilience.retry-max-attempts=1",
    ],
)
class McpToolsEndToEndTest {

    companion object {
        private const val ACCEPT = "application/json, text/event-stream"

        private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()

        /** Stands in for the Aegis REST API for the whole test class. */
        private lateinit var aegis: MockWebServer

        @JvmStatic
        @DynamicPropertySource
        fun aegisStub(registry: DynamicPropertyRegistry) {
            aegis = MockWebServer().apply { start() }
            registry.add("aegis.http.base-url") { aegis.url("/").toString() }
        }

        @JvmStatic
        @AfterAll
        fun stopAegis() {
            aegis.close()
        }

        private const val DECISION = """{"decisionId":42,"transactionId":"tx-generated","accountId":"ACC-998877",
            "amount":1500.5,"currency":"USD","verdict":"DECLINED","riskScore":100,
            "reasons":["[BLACKLIST] Card BIN 411111 is blacklisted"],
            "processedAt":"2026-12-08T18:55:00Z"}"""

        private const val AUDIT_ENTRY = """{"id":42,"transactionId":"tx-42","accountId":"ACC-998877","amount":1500.00,
            "verdict":"APPROVED","reasons":[],"processedAt":"2026-12-08T18:55:00Z"}"""

        private const val FLAG_RESULT = """{"caseId":9,"transactionId":"tx-42","status":"OPEN","priority":"MEDIUM",
            "slaDueAt":"2026-12-09T10:55:00Z","created":true}"""

        private const val EMPTY_ACTIVITY = """{"accountId":"ACC-998877","windowStart":"2026-12-07T12:00:00Z",
            "windowEnd":"2026-12-08T12:00:00Z","totalCount":0,"approvedCount":0,"declinedCount":0,"manualReviewCount":0,
            "declineRate":0.0,"totalAmount":0,"averageAmount":null,"maxAmount":null,"firstSeenAt":null,"lastSeenAt":null,
            "topTriggeredRules":[],"recentDecisions":[]}"""
    }

    @Autowired
    private lateinit var context: WebServerApplicationContext

    @Autowired
    private lateinit var auditLog: AuditLogRepository

    private lateinit var rest: RestClient
    private lateinit var sessionId: String

    @BeforeEach
    fun openSession() {
        auditLog.deleteAll()
        // The stub is shared by the tests of the class: start every test with an empty queue.
        while (aegis.takeRequest(1, TimeUnit.MILLISECONDS) != null) Unit
        rest = RestClient.create("http://localhost:${requireNotNull(context.webServer).port}")
        sessionId = rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT, ACCEPT)
            .header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
            .body(
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",
                   "capabilities":{},"clientInfo":{"name":"end-to-end-test","version":"1.0"}}}""",
            )
            .exchange { _, response ->
                assertEquals(200, response.statusCode.value())
                response.headers["Mcp-Session-Id"]?.firstOrNull() ?: throw AssertionError("no session id")
            }
        rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT, ACCEPT)
            .header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
            .header("Mcp-Session-Id", sessionId)
            .body("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
            .exchange { _, response -> response.statusCode.value() }
    }

    /** Sends one request inside the session and parses the answer, framed as SSE or as plain JSON. */
    private fun rpc(id: Int, method: String, params: String? = null): JsonNode {
        val message = buildString {
            append("""{"jsonrpc":"2.0","id":$id,"method":"$method"""")
            if (params != null) append(""","params":$params""")
            append("}")
        }
        val body = rest.post()
            .uri("/mcp")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.ACCEPT, ACCEPT)
            .header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
            .header("Mcp-Session-Id", sessionId)
            .body(message)
            .retrieve()
            .body(String::class.java)
            .orEmpty()
        return json.readTree(body.substring(body.indexOf('{')))
    }

    private fun callTool(name: String, arguments: String, id: Int): JsonNode =
        rpc(id, "tools/call", """{"name":"$name","arguments":$arguments}""").path("result")

    /** Every element of a JSON array of strings. */
    private fun strings(array: JsonNode): List<String> = (0 until array.size()).map { array.get(it).asString() }

    private fun stub(status: Int, body: String) {
        aegis.enqueue(MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build())
    }

    private fun takeAegisRequest(): RecordedRequest =
        aegis.takeRequest(5, TimeUnit.SECONDS) ?: throw AssertionError("the server did not call Aegis")

    @Test
    @DisplayName("tools/list publishes the tools with their arguments and annotations")
    fun `publishes the tools with their arguments and annotations`() {
        val listed = rpc(10, "tools/list").path("result").path("tools")
        val tools: Map<String, JsonNode> =
            (0 until listed.size()).associate { listed.get(it).path("name").asString() to listed.get(it) }

        assertEquals(
            setOf(
                "ping", "check_transaction", "explain_decision", "get_account_activity",
                "list_rules", "get_rule", "flag_for_review",
            ),
            tools.keys,
        )
        val checkTool = tools.getValue("check_transaction")
        assertEquals(
            listOf("accountId", "cardBin", "amount", "currency", "country"),
            strings(checkTool.path("inputSchema").path("required")),
        )
        assertEquals("number", checkTool.path("inputSchema").path("properties").path("amount").path("type").asString())
        assertEquals(false, checkTool.path("annotations").path("readOnlyHint").asBoolean())
        assertEquals(true, tools.getValue("explain_decision").path("annotations").path("readOnlyHint").asBoolean())
        val flag = tools.getValue("flag_for_review")
        assertFalse(strings(flag.path("inputSchema").path("required")).contains("confirm"))
        assertEquals(false, flag.path("annotations").path("readOnlyHint").asBoolean())
    }

    @Test
    @DisplayName("check_transaction binds the arguments, calls Aegis and answers with a masked decision")
    fun `check_transaction goes through the transport`() {
        stub(200, DECISION)

        val result = callTool(
            "check_transaction",
            """{"accountId":"ACC-998877","cardBin":"411111","amount":1500.5,"currency":"USD","country":"US",
                "sourceIp":"203.0.113.10","timestamp":"2026-12-08T18:54:59Z"}""",
            id = 20,
        )

        assertFalse(result.path("isError").asBoolean(), result.toString())
        val structured = result.path("structuredContent")
        assertEquals("****8877", structured.path("accountId").asString())
        assertEquals("DECLINED", structured.path("verdict").asString())
        assertEquals(100, structured.path("riskScore").asInt())
        assertEquals("Card BIN 41**** is blacklisted", structured.path("triggeredRules")[0].path("explanation").asString())
        assertFalse(result.toString().contains("411111"), result.toString())
        assertFalse(result.toString().contains("203.0.113.10"), result.toString())

        val request = takeAegisRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/transactions/check", request.target)
        val sent = json.readTree(request.body!!.utf8())
        assertEquals(1500.5, sent.path("amount").asDouble())
        assertEquals("USD", sent.path("currency").asString())
        assertEquals("203.0.113.10", sent.path("sourceIp").asString())
        assertEquals(36, sent.path("transactionId").asString().length)
    }

    @Test
    @DisplayName("invalid arguments come back as an error without reaching Aegis")
    fun `invalid arguments come back as an error`() {
        val requestsBefore = aegis.requestCount
        val result = callTool(
            "check_transaction",
            """{"accountId":"ACC-998877","cardBin":"41111","amount":10,"currency":"USD","country":"US"}""",
            id = 30,
        )

        assertTrue(result.path("isError").asBoolean(), result.toString())
        val error = result.path("structuredContent").path("error")
        assertEquals("INVALID_ARGUMENTS", error.path("code").asString())
        assertEquals("Invalid arguments: cardBin: must be the first 6 digits of the card.", error.path("message").asString())
        assertEquals(requestsBefore, aegis.requestCount)
    }

    @Test
    @DisplayName("flag_for_review does nothing without confirmation and flags with it")
    fun `flag_for_review is gated by confirmation`() {
        stub(200, AUDIT_ENTRY)

        val refused = callTool("flag_for_review", """{"decisionId":42,"reason":"Customer disputes the transaction"}""", id = 40)

        assertTrue(refused.path("isError").asBoolean(), refused.toString())
        assertEquals("CONFIRMATION_REQUIRED", refused.path("structuredContent").path("error").path("code").asString())
        assertEquals("GET", takeAegisRequest().method)

        stub(200, AUDIT_ENTRY)
        stub(201, FLAG_RESULT)

        val executed = callTool(
            "flag_for_review",
            """{"decisionId":42,"reason":"Customer disputes the transaction","confirm":true}""",
            id = 41,
        )

        assertFalse(executed.path("isError").asBoolean(), executed.toString())
        assertEquals(true, executed.path("structuredContent").path("created").asBoolean())
        assertEquals(9, executed.path("structuredContent").path("caseId").asLong())
        assertEquals("GET", takeAegisRequest().method)
        val flagged = takeAegisRequest()
        assertEquals("POST", flagged.method)
        assertEquals("/api/v1/cases/from-decision", flagged.target)
        assertEquals("aegis-mcp-server", json.readTree(flagged.body!!.utf8()).path("flaggedBy").asString())
    }

    @Test
    @DisplayName("every call leaves a row in the audit log")
    fun `every call leaves a row in the audit log`() {
        stub(200, EMPTY_ACTIVITY)

        val result = callTool("get_account_activity", """{"accountId":"ACC-998877","window":"7d"}""", id = 50)

        assertFalse(result.path("isError").asBoolean(), result.toString())
        assertEquals("Aegis recorded no decisions for this account in the last 7d.",
            result.path("structuredContent").path("assessment").asString())

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (auditLog.count() == 0L && System.nanoTime() < deadline) Thread.sleep(20)
        val row = auditLog.findAll().lastOrNull() ?: throw AssertionError("no audit row was written")
        assertEquals("get_account_activity", row.toolName)
        assertEquals("http", row.transport)
        assertEquals("""{"accountId":"****8877","window":"7d"}""", row.argsMasked)
        assertEquals("/api/v1/audit/stats/account/ACC-998877?hours=168", takeAegisRequest().target)
    }
    @Test
    @DisplayName("resources expose the rule inventory and a single decision")
    fun `resources expose rules and a decision`() {
        stub(200, AUDIT_ENTRY)
        stub(200, "[]")
        stub(200, "[]")

        val listed = rpc(60, "resources/list").path("result")
        val resources = (0 until listed.path("resources").size()).map { listed.path("resources").get(it).path("uri").asString() }
        val templatesResult = rpc(64, "resources/templates/list").path("result")
        val templates = (0 until templatesResult.path("resourceTemplates").size()).map { templatesResult.path("resourceTemplates").get(it).path("uriTemplate").asString() }
        // Static resources and URI templates are listed separately by the protocol.
        assertEquals(listOf("aegis://rules"), resources)
        assertEquals(listOf("aegis://decisions/{decisionId}"), templates)

        val decision = rpc(61, "resources/read", """{"uri":"aegis://decisions/42"}""")
            .path("result").path("contents")[0].path("text").asString()
        assertEquals("****8877", json.readTree(decision).path("accountId").asString())
        assertFalse(decision.contains("ACC-998877"), decision)

        val rules = rpc(62, "resources/read", """{"uri":"aegis://rules"}""")
            .path("result").path("contents")[0].path("text").asString()
        assertEquals(0, json.readTree(rules).path("count").asInt())
    }

    @Test
    @DisplayName("prompts/get renders the investigation workflow")
    fun `prompts get renders the investigation workflow`() {
        val messages = rpc(63, "prompts/get", """{"name":"investigate_account","arguments":{"accountId":"ACC-998877","decisionId":"42"}}""")
            .path("result").path("messages")

        assertEquals("user", messages[0].path("role").asString())
        val text = messages[0].path("content").path("text").asString()
        assertTrue(text.contains("`ACC-998877`") && text.contains("for decision 42"), text)
    }
}
