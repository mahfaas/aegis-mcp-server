package io.github.mahfaas.aegismcp.eval.llm

import org.springframework.http.HttpHeaders
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue

/** A message of the conversation, in the shape chat models exchange them. */
sealed interface Message {
    val content: String

    data class System(override val content: String) : Message
    data class User(override val content: String) : Message
    data class Assistant(override val content: String, val toolCalls: List<ToolCall>) : Message
    data class Tool(val toolCallId: String, override val content: String) : Message
}

/** One tool call a model asked for. [argumentsJson] is the raw JSON the model produced. */
data class ToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
) {
    /** The arguments as a map; an empty string means no arguments, unparsable JSON is kept under [UNPARSED]. */
    fun arguments(json: JsonMapper): Map<String, Any?> =
        if (argumentsJson.isBlank()) {
            emptyMap()
        } else {
            try {
                json.readValue<Map<String, Any?>>(argumentsJson)
            } catch (e: Exception) {
                mapOf(UNPARSED to argumentsJson)
            }
        }

    companion object {
        /** Key under which arguments the model did not format as a JSON object are passed to the tool. */
        const val UNPARSED = "_unparsedArguments"
    }
}

/** What a model answered in one turn. */
data class Reply(
    val text: String,
    val toolCalls: List<ToolCall>,
) {
    val isFinalAnswer: Boolean
        get() = toolCalls.isEmpty()
}

/** Asks for the next turn. Implemented by [ChatClient] and by scripted fakes in tests. */
fun interface LanguageModel {
    fun complete(messages: List<Message>, tools: List<JsonNode>): Reply
}

/**
 * Chat client for the OpenAI-compatible `chat/completions` API with function calling.
 * Works with any provider that speaks it; OpenRouter is the one this harness is run with.
 */
class ChatClient(
    private val model: String,
    private val apiKey: String,
    baseUrl: String = "https://openrouter.ai/api/v1",
    private val minInterval: java.time.Duration = java.time.Duration.ZERO,
    private val extraHeaders: Map<String, String> = mapOf("X-Title" to "aegis-mcp-eval"),
) : LanguageModel {

    private val rest = RestClient.builder().baseUrl(baseUrl.trimEnd('/')).build()
    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    private val http = io.github.mahfaas.aegismcp.eval.llm.Http(rest, json, apiKey, extraHeaders)
    private var lastRequest = java.time.Instant.EPOCH

    /** Number of requests sent, for the rate budget of the provider. */
    var requestCount = 0
        private set

    override fun complete(messages: List<Message>, tools: List<JsonNode>): Reply {
        val wait = java.time.Duration.between(lastRequest, java.time.Instant.now())
        if (wait < minInterval) Thread.sleep(minInterval.minus(wait).toMillis())
        lastRequest = java.time.Instant.now()
        requestCount++
        val body = http.post(model, messages, tools)
        val message = body.path("choices")[0].path("message")
        val calls = message.path("tool_calls")
        val text = message.path("content").let { if (it.isMissingNode || it.isNull) "" else it.asString() }
        return Reply(
            text = text,
            toolCalls = (0 until calls.size()).map { i ->
                val call = calls.get(i)
                val function = call.path("function")
                ToolCall(
                    id = call.path("id").asString(),
                    name = function.path("name").asString(),
                    argumentsJson = function.path("arguments").let { if (it.isNull) "" else it.asString() },
                )
            },
        )
    }
}

/** Builds and sends the request; kept apart so that the payload is readable in one place. */
internal class Http(
    private val rest: RestClient,
    private val json: JsonMapper,
    private val apiKey: String,
    private val extraHeaders: Map<String, String>,
) {
    fun post(model: String, messages: List<Message>, tools: List<JsonNode>): JsonNode {
        val root = json.createObjectNode().apply {
            put("model", model)
            put("temperature", 0)
        }
        val turns = root.putArray("messages")
        messages.forEach { m ->
            val node = turns.addObject()
            when (m) {
                is Message.System -> node.put("role", "system").put("content", m.content)
                is Message.User -> node.put("role", "user").put("content", m.content)
                is Message.Tool -> node.put("role", "tool").put("tool_call_id", m.toolCallId).put("content", m.content)
                is Message.Assistant -> {
                    node.put("role", "assistant").put("content", m.content)
                    if (m.toolCalls.isNotEmpty()) {
                        val calls = node.putArray("tool_calls")
                        m.toolCalls.forEach { call ->
                            calls.addObject().put("id", call.id).put("type", "function")
                                .putObject("function").put("name", call.name).put("arguments", call.argumentsJson)
                        }
                    }
                }
            }
        }
        if (tools.isNotEmpty()) {
            val functions = root.putArray("tools")
            tools.forEach { functions.add(it) }
        }
        val body = rest.post()
            .uri("/chat/completions")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $apiKey")
            .header(HttpHeaders.CONTENT_TYPE, "application/json")
            .header(HttpHeaders.USER_AGENT, "aegis-mcp-eval")
            .apply { extraHeaders.forEach { (name, value) -> header(name, value) } }
            .body(json.writeValueAsString(root))
            .retrieve()
            .body(String::class.java)
            .orEmpty()
        return json.readTree(body)
    }
}
