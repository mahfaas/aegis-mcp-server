package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.agent.ToolCallingAgent
import io.github.mahfaas.aegismcp.eval.llm.LanguageModel
import io.github.mahfaas.aegismcp.eval.llm.Message
import io.github.mahfaas.aegismcp.eval.llm.Reply
import io.github.mahfaas.aegismcp.eval.llm.ToolCall
import io.github.mahfaas.aegismcp.eval.mcp.ToolOutcome
import io.github.mahfaas.aegismcp.eval.mcp.ToolSpec
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolCallingAgentTest {

    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    private val tool = ToolSpec("check_transaction", "Checks a transaction.", json.readTree("""{"type":"object"}"""))

    /** Answers with a fixed sequence of replies and remembers every request. */
    private class Scripted(private val replies: List<Reply>) : LanguageModel {
        val requests = mutableListOf<List<Message>>()
        val toolSets = mutableListOf<List<tools.jackson.databind.JsonNode>>()

        override fun complete(messages: List<Message>, tools: List<tools.jackson.databind.JsonNode>): Reply {
            requests += messages
            toolSets += tools
            return replies[(requests.size - 1).coerceAtMost(replies.lastIndex)]
        }
    }

    private fun call(id: String, arguments: String) = ToolCall(id, "check_transaction", arguments)

    @Test
    fun `stops after the first batch of calls when the scenario only looks at those`() {
        val model = Scripted(listOf(Reply("", listOf(call("c1", """{"amount":1}"""))), Reply("never reached", emptyList())))
        val executed = mutableListOf<String>()

        val transcript = ToolCallingAgent(model, json).run("system", "check it", listOf(tool), { call ->
            executed += call.id
            ToolOutcome(false, "ok")
        }, stopAfterFirstCalls = true)

        assertEquals(1, model.requests.size)
        assertEquals(1, transcript.calls.size)
        assertEquals(mapOf("amount" to 1), transcript.calls.single().arguments)
        assertNull(transcript.finalAnswer)
        assertEquals(listOf("c1"), executed)
    }

    @Test
    fun `continues until the model gives a final answer`() {
        val model = Scripted(listOf(Reply("", listOf(call("c1", ""))), Reply("", listOf(call("c2", ""))), Reply("done", emptyList())))

        val transcript = ToolCallingAgent(model, json).run("system", "check it", listOf(tool), { ToolOutcome(false, "answer " + it.id) })

        assertEquals(3, model.requests.size)
        assertEquals(listOf("check_transaction", "check_transaction"), transcript.toolNames)
        assertEquals("done", transcript.finalAnswer)
        val last = model.requests.last()
        assertEquals(1, last.count { it is Message.System })
        // Each tool answer is fed back before the model is asked again.
        val answers = last.filterIsInstance<Message.Tool>().map { it.toolCallId to it.content }
        assertEquals(listOf("c1" to "answer c1", "c2" to "answer c2"), answers)
        val assistantCalls = last.filterIsInstance<Message.Assistant>().flatMap { it.toolCalls.map { it.id } }
        assertEquals(listOf("c1", "c2"), assistantCalls, "earlier tool calls stay in the conversation")
    }

    @Test
    fun `gives up after the turn limit`() {
        val model = Scripted(listOf(Reply("", listOf(call("c", "{}")))))

        val transcript = ToolCallingAgent(model, json, maxTurns = 3).run("system", "check it", listOf(tool), { ToolOutcome(false, "ok") })

        assertEquals(3, transcript.turns)
        assertEquals(3, transcript.calls.size)
        assertNull(transcript.finalAnswer)
    }

    @Test
    fun `passes arguments that are not a JSON object through under a marker key`() {
        val model = Scripted(listOf(Reply("", listOf(call("c1", "{not json")))))

        val transcript = ToolCallingAgent(model, json).run("system", "check it", listOf(tool), { ToolOutcome(false, "ok") }, stopAfterFirstCalls = true)

        assertEquals(mapOf(ToolCall.UNPARSED to "{not json"), transcript.calls.single().arguments)
    }

    @Test
    fun `marks the answers of failed calls and cuts long ones`() {
        val model = Scripted(listOf(Reply("", listOf(call("c1", "{}"), call("c2", "{}"))), Reply("done", emptyList())))
        val outcomes = mapOf("c1" to ToolOutcome(true, """{"error":{"code":"CONFIRMATION_REQUIRED"}}"""), "c2" to ToolOutcome(false, "x".repeat(10_000)))

        val transcript = ToolCallingAgent(model, json).run("system", "go", listOf(tool), { outcomes.getValue(it.id) })

        assertTrue(transcript.calls[0].isError)
        val fedBack = model.requests.last().filterIsInstance<Message.Tool>()
        assertEquals(ToolCallingAgent.MAX_TOOL_ANSWER_CHARS, fedBack[1].content.length)
    }

    @Test
    fun `sends the tool descriptions of the server as functions`() {
        val model = Scripted(listOf(Reply("done", emptyList())))

        ToolCallingAgent(model, json).run("system", "hello", listOf(tool), { ToolOutcome(false, "ok") })

        val function = model.toolSets.single().single().path("function")
        assertEquals("check_transaction", function.path("name").asString())
        assertEquals("Checks a transaction.", function.path("description").asString())
        assertEquals("object", function.path("parameters").path("type").asString())
    }
}
