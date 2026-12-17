package io.github.mahfaas.aegismcp.eval.llm

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Drives [ChatClient] against a local server that answers like the chat API, and like its rate limiter. */
class ChatClientTest {

    private lateinit var server: MockWebServer

    @BeforeEach
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    private fun reply(status: Int, body: String) {
        server.enqueue(MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build())
    }

    private fun client(vararg models: String, attempts: Int = 3) =
        ChatClient(models.toList(), "key", server.url("/api/v1").toString(), maxAttempts = attempts, backoff = Duration.ZERO)

    private fun take() = server.takeRequest(2, TimeUnit.SECONDS) ?: throw AssertionError("no request")

    @Test
    fun `sends the conversation and the tools, and reads the tool calls of the answer`() {
        reply(200, """{"model":"m","choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
            {"id":"c1","type":"function","function":{"name":"check_transaction","arguments":"{\"amount\":1}"}}]}}]}""")

        val replyModel = client("m").complete(
            listOf(
                Message.System("be brief"),
                Message.User("check it"),
                Message.Assistant("", listOf(ToolCall("c0", "ping", "{}"))),
                Message.Tool("c0", "pong"),
            ),
            listOf(emptyFunction()),
        )

        assertEquals("", replyModel.text)
        assertEquals(listOf("check_transaction"), replyModel.toolCalls.map { it.name })
        assertEquals(mapOf("amount" to 1), replyModel.toolCalls.single().arguments(JsonMapperHolder.json))
        val request = take()
        assertEquals("Bearer key", request.headers["Authorization"])
        assertEquals("/api/v1/chat/completions", request.target)
        val sent = JsonMapperHolder.json.readTree(request.body!!.utf8())
        assertEquals("m", sent.path("model").asString())
        assertEquals(listOf("system", "user", "assistant", "tool"), (0 until 4).map { sent.path("messages").get(it).path("role").asString() })
        assertEquals("ping", sent.path("messages").get(2).path("tool_calls")[0].path("function").path("name").asString())
        assertEquals("pong", sent.path("messages").get(3).path("content").asString())
        assertEquals("ping", sent.path("tools")[0].path("function").path("name").asString())
    }

    @Test
    fun `retries while the provider is busy and then returns the answer`() {
        reply(429, """{"error":{"message":"temporarily rate-limited upstream"}}""")
        reply(503, """{"error":{"message":"unavailable"}}""")
        reply(200, """{"model":"m","choices":[{"message":{"role":"assistant","content":"ok"}}]}""")

        val client = client("m")
        val replyModel = client.complete(listOf(Message.User("hello")), emptyList())

        assertEquals("ok", replyModel.text)
        assertEquals(3, client.requestCount)
        assertEquals(mapOf("m" to 1), client.answeredBy)
    }

    @Test
    fun `gives up when the provider stays busy`() {
        repeat(2) { reply(429, """{"error":{"message":"busy"}}""") }

        val error = assertThrows<ProviderBusy> { client("m", attempts = 2).complete(listOf(Message.User("hello")), emptyList()) }

        assertTrue(error.message.orEmpty().contains("HTTP 429"), error.message)
    }

    @Test
    fun `does not retry a request the provider rejects as invalid`() {
        reply(400, """{"error":{"message":"bad request"}}""")

        assertThrows<IllegalStateException> { client("m").complete(listOf(Message.User("hello")), emptyList()) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `asks for a list of models when several are acceptable`() {
        reply(200, """{"model":"second","choices":[{"message":{"role":"assistant","content":"ok"}}]}""")

        client("first", "second").complete(listOf(Message.User("hello")), emptyList())

        val sent = JsonMapperHolder.json.readTree(take().body!!.utf8())
        assertEquals(listOf("first", "second"), (0 until 2).map { sent.path("models").get(it).asString() })
    }

    private fun emptyFunction() = JsonMapperHolder.json.readTree("""{"type":"function","function":{"name":"ping","parameters":{"type":"object"}}}""")

    private object JsonMapperHolder {
        val json = tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build()
    }
}
