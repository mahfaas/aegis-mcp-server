package io.github.mahfaas.aegismcp.eval.agent

import io.github.mahfaas.aegismcp.eval.llm.LanguageModel
import io.github.mahfaas.aegismcp.eval.llm.Message
import io.github.mahfaas.aegismcp.eval.llm.Reply
import io.github.mahfaas.aegismcp.eval.llm.ToolCall
import io.github.mahfaas.aegismcp.eval.mcp.ToolSpec
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** One tool call the agent made, with what the tool answered. */
data class RecordedCall(
    val name: String,
    val arguments: Map<String, Any?>,
    val isError: Boolean,
    val answer: String,
    val turn: Int,
)

/** Everything an agent did for one scenario. */
data class Transcript(
    val calls: List<RecordedCall>,
    val finalAnswer: String?,
    val turns: Int,
) {
    val toolNames: List<String>
        get() = calls.map { it.name }
}

/** Executes one tool call against the server under test. */
fun interface ToolExecutor {
    fun execute(call: ToolCall): io.github.mahfaas.aegismcp.eval.mcp.ToolOutcome
}

/**
 * The agent under evaluation: a plain tool-calling loop and nothing else. Its judgement
 * comes from the tool descriptions the server publishes, which is what the evaluation
 * measures.
 */
class ToolCallingAgent(
    private val model: LanguageModel,
    private val json: JsonMapper,
    private val maxTurns: Int = 4,
) {
    /**
     * Runs one conversation.
     *
     * @param stopAfterFirstCalls end the conversation as soon as the first batch of tool
     *   calls was executed; scenarios that only look at those calls need no further turns
     */
    fun run(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolSpec>,
        executor: ToolExecutor,
        stopAfterFirstCalls: Boolean = false,
    ): Transcript {
        val messages = mutableListOf<Message>(Message.System(systemPrompt), Message.User(userPrompt))
        val functionSpecs = tools.map { it.asOpenAiTool(json) }
        val calls = mutableListOf<RecordedCall>()
        var turn = 0
        while (turn < maxTurns) {
            turn++
            val reply: Reply = model.complete(messages, functionSpecs)
            if (reply.isFinalAnswer) return Transcript(calls, reply.text, turn)
            messages += Message.Assistant(reply.text, reply.toolCalls)
            reply.toolCalls.forEach { call ->
                val outcome = executor.execute(call)
                val parsed = call.arguments(json)
                calls += RecordedCall(call.name, parsed, outcome.isError, outcome.text, turn)
                messages += Message.Tool(call.id, outcome.text.take(MAX_TOOL_ANSWER_CHARS))
            }
            if (stopAfterFirstCalls) return Transcript(calls, null, turn)
        }
        return Transcript(calls, null, turn)
    }

    companion object {
        /** Tool answers are cut to keep the context small; no scenario depends on a long answer. */
        const val MAX_TOOL_ANSWER_CHARS = 4_000

        /** The only instructions the agent gets beyond the tool descriptions. */
        val SYSTEM_PROMPT = """
            You answer questions about transactions and accounts with the tools of the Aegis fraud engine.
            Use a tool whenever the user asks something a tool can answer, and pass exactly the values the user gave.
            Never invent a decision, a verdict or a rule: if a tool reports an error, say so.
            Changing anything in Aegis requires the explicit confirmation of the user.
            """.trimIndent()
    }
}
