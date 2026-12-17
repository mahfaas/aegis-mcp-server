package io.github.mahfaas.aegismcp.eval.llm

import org.springframework.http.HttpHeaders
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.readValue
import tools.jackson.databind.json.JsonMapper
import java.time.Duration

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
                json.readValue(argumentsJson)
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

/** The provider could not answer a request. */
class ProviderBusy(message: String) : IllegalStateException(message)

/**
 * Chat client for the OpenAI-compatible `chat/completions` API with function calling.
 * Works with any provider that speaks it; OpenRouter is the one this harness is run with.
 *
 * Free models sit in a shared pool that answers `429` whenever that pool is busy. The
 * client therefore retries with exponential back-off, and it tries the models in order:
 * the first one that answers wins.
 *
 * @param models models to try, in order of preference
 * @param minInterval minimum pause between two requests, for the rate budget of the provider
 * @param maxAttempts attempts per request before the client gives up
 * @param backoff pause before the first retry; it doubles with every further attempt
 */
class ChatClient(
    private val models: List<String>,
    private val apiKey: String,
    baseUrl: String = "https://openrouter.ai/api/v1",
    private val minInterval: Duration = Duration.ZERO,
    private val maxAttempts: Int = 6,
    private val backoff: Duration = Duration.ofSeconds(4),
) : LanguageModel {

    constructor(model: String, apiKey: String) : this(listOf(model), apiKey)

    private val rest = RestClient.builder().baseUrl(baseUrl.trimEnd('/')).build()
    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    private val http = Transport(rest, apiKey)
    private var lastRequest: java.time.Instant = java.time.Instant.EPOCH

    /** Number of requests sent, retries included. */
    var requestCount = 0
        private set

    /** How many turns each model answered. */
    val answeredBy: Map<String, Int>
        get() = java.util.Map.copyOf(answered)

    private val answered = mutableMapOf<String, Int>()

    override fun complete(messages: List<Message>, tools: List<JsonNode>): Reply {
        var attempt = 0
        while (true) {
            pace()
            requestCount++
            attempt++
            val (status, body) = http.post(models, messages, tools)
            val payload = json.readTree(body)
            if (status == 200) {
                answered.merge(payload.path("model").asString(), 1, Int::plus)
                return reply(payload)
            }
            val detail = payload.path("error").path("message").asString().ifBlank { body.take(200) }
            if (status != 429 && status < 500) throw IllegalStateException("The provider answered HTTP $status: $detail")
            if (attempt >= maxAttempts) throw ProviderBusy("The provider stayed busy after $attempt attempts (HTTP $status): $detail")
            val pause = backoff.multipliedBy(1L shl (attempt - 1).coerceAtMost(4))
            println("  provider busy (HTTP $status), attempt $attempt of $maxAttempts, retrying in ${pause.seconds}s")
            Thread.sleep(pause.toMillis())
        }
    }

    private fun pace() {
        val since = Duration.between(lastRequest, java.time.Instant.now())
        if (since < minInterval) Thread.sleep(minInterval.minus(since).toMillis())
        lastRequest = java.time.Instant.now()
    }

    private fun reply(payload: JsonNode): Reply {
        val message = payload.path("choices")[0].path("message")
        val calls = message.path("tool_calls")
        val content = message.path("content")
        return Reply(
            text = if (content.isMissingNode || content.isNull) "" else content.asString(),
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
internal class Transport(
    private val rest: RestClient,
    private val apiKey: String,
) {
    /** Returns the status and the raw body; the caller decides what a failure means. */
    fun post(models: List<String>, messages: List<Message>, tools: List<JsonNode>): Pair<Int, String> {
        val json = JsonMapper.builder().findAndAddModules().build()
        val root = json.createObjectNode().apply {
            put("temperature", 0)
            if (models.size == 1) put("model", models[0]) else set("models", json.valueToTree(models))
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
        return rest.post()
            .uri("/chat/completions")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $apiKey")
            .header(HttpHeaders.CONTENT_TYPE, "application/json")
            .header(HttpHeaders.USER_AGENT, "aegis-mcp-eval")
            .header("X-Title", "aegis-mcp-eval")
            .body(json.writeValueAsString(root))
            .exchange { _, response ->
                response.statusCode.value() to response.body.readAllBytes().decodeToString()
            }
    }
}
