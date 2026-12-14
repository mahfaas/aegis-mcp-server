package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.aegis.AegisClientException
import io.github.mahfaas.aegismcp.audit.AuditLogEntry
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.github.mahfaas.aegismcp.audit.AuditRecorder
import io.github.mahfaas.aegismcp.config.AegisProperties
import io.github.mahfaas.aegismcp.observability.ToolCallTelemetry
import io.github.mahfaas.aegismcp.privacy.ArgumentValidator
import io.github.mahfaas.aegismcp.privacy.PiiMasker.FieldPolicy
import io.github.mahfaas.aegismcp.ratelimit.ToolRateLimiter
import io.modelcontextprotocol.common.McpTransportContext
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import io.modelcontextprotocol.spec.McpSchema.TextContent
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.net.ConnectException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolCallHandlerTest {

    private data class SampleArgs(
        @field:NotBlank val accountId: String,
        @field:Positive val amount: Int,
    )

    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()

    /** Remembers every audit write, whether it was synchronous, and appends each to the shared event log. */
    private class CapturingRecorder(private val events: MutableList<String>) : AuditRecorder {
        val writes = CopyOnWriteArrayList<Pair<AuditLogEntry, Boolean>>()

        @Volatile
        var failWrites = false

        override fun recordNow(entry: AuditLogEntry): Boolean {
            if (failWrites) return false
            writes += entry to true
            events += "audit:${entry.outcome}"
            return true
        }

        override fun record(entry: AuditLogEntry) {
            writes += entry to false
            events += "audit:${entry.outcome}"
        }
    }

    private val registry = SimpleMeterRegistry()
    private val events = CopyOnWriteArrayList<String>()
    private lateinit var recorder: CapturingRecorder
    private lateinit var handler: ToolCallHandler

    private val sample = ToolDescriptor<SampleArgs>(
        name = "sample_tool",
        maskingPolicy = mapOf("accountId" to FieldPolicy.ACCOUNT_ID, "amount" to FieldPolicy.PLAIN),
        validationHint = "Ask the user for the missing account id.",
    )

    private val mutating = ToolDescriptor<SampleArgs>(
        name = "mutating_tool",
        maskingPolicy = mapOf("accountId" to FieldPolicy.ACCOUNT_ID),
        mutating = true,
    )

    private val httpCall: McpTransportContext =
        McpTransportContext.create(mapOf<String, Any>(CallContext.TRANSPORT_KEY to "http", CallContext.ACTOR_KEY to "abc123"))

    private val validArgs = SampleArgs("ACC-998877", 1500)

    @BeforeEach
    fun setUp() {
        // JUnit shares the enclosing instance between the tests of a nested class.
        events.clear()
        recorder = CapturingRecorder(events)
        handler = ToolCallHandler(
            validator = ArgumentValidator.withEnglishMessages(),
            telemetry = ToolCallTelemetry(registry, OpenTelemetrySdk.builder().build()),
            audit = recorder,
            rateLimiter = ToolRateLimiter(
                AegisProperties(
                    rateLimit = AegisProperties.RateLimitProperties(
                        default = AegisProperties.ToolLimit(calls = 100, period = Duration.ofHours(1)),
                        tools = mapOf("sample_tool" to AegisProperties.ToolLimit(calls = 2, period = Duration.ofHours(1))),
                    ),
                ),
            ),
        )
    }

    private fun payloadOf(result: CallToolResult): Map<String, Any?> =
        json.readValue((result.content().first() as TextContent).text())

    private fun errorOf(result: CallToolResult): Map<String, Any?> =
        @Suppress("UNCHECKED_CAST")
        (payloadOf(result)["error"] as Map<String, Any?>)

    private fun ok(): ToolAnswer = ToolAnswer.Ok(mapOf("created" to true), decisionId = 42L)

    @Nested
    @DisplayName("successful calls")
    inner class Success {

        @Test
        fun `answers with the payload as text and as structured content`() {
            val result = handler.handle(sample, httpCall, validArgs) {
                ToolAnswer.Ok(mapOf("verdict" to "DECLINED", "riskScore" to 100), decisionId = 42L)
            }

            assertTrue(result.isError() != true)
            assertEquals(mapOf("verdict" to "DECLINED", "riskScore" to 100), result.structuredContent())
            assertEquals(mapOf("verdict" to "DECLINED", "riskScore" to 100), payloadOf(result))
        }

        @Test
        fun `records who called the tool and what it was about, with masked arguments`() {
            handler.handle(sample, httpCall, validArgs) {
                ToolAnswer.Ok(mapOf("verdict" to "DECLINED"), decisionId = 42L, transactionId = "tx-001")
            }

            val entry = recorder.writes.single().first
            assertEquals(AuditOutcome.SUCCESS, entry.outcome)
            assertEquals("sample_tool", entry.toolName)
            assertEquals("http", entry.transport)
            assertEquals("abc123", entry.actorId)
            assertEquals(42L, entry.decisionId)
            assertEquals("tx-001", entry.transactionId)
            assertEquals("""{"accountId":"****8877","amount":1500}""", entry.argsMasked)
            assertFalse(entry.argsMasked.contains("ACC-998877"))
            assertNull(entry.errorCode)
        }

        @Test
        fun `treats a call without transport context as a local stdio call`() {
            handler.handle(sample, McpTransportContext.EMPTY, validArgs) { ok() }

            val entry = recorder.writes.single().first
            assertEquals("stdio", entry.transport)
            assertEquals("stdio", entry.actorId)
        }
    }

    @Nested
    @DisplayName("refusals before the tool acts")
    inner class Refusals {

        @Test
        fun `rejects invalid arguments before the tool acts`() {
            val calls = AtomicInteger()

            val result = handler.handle(sample, httpCall, SampleArgs(" ", 1500)) {
                calls.incrementAndGet()
                ok()
            }

            assertTrue(result.isError() == true)
            assertEquals("INVALID_ARGUMENTS", errorOf(result)["code"])
            assertEquals("Invalid arguments: accountId: must not be blank.", errorOf(result)["message"])
            assertEquals("Ask the user for the missing account id.", errorOf(result)["hint"])
            assertEquals(0, calls.get())
            val entry = recorder.writes.single().first
            assertEquals(AuditOutcome.VALIDATION_FAILED, entry.outcome)
            assertEquals("INVALID_ARGUMENTS", entry.errorCode)
        }

        @Test
        fun `refuses a call that is over the rate limit of its tool`() {
            val calls = AtomicInteger()
            repeat(3) {
                handler.handle(sample, httpCall, validArgs) {
                    calls.incrementAndGet()
                    ok()
                }
            }

            val third = recorder.writes.last().first
            assertEquals(2, calls.get(), "the third call must not reach the tool")
            assertEquals(AuditOutcome.RATE_LIMITED, third.outcome)
            assertEquals("RATE_LIMITED", third.errorCode)
        }

        @Test
        fun `does not record an attempt of a mutating tool that fails validation`() {
            handler.handle(mutating, httpCall, SampleArgs("", 1)) { ok() }

            assertEquals(listOf(AuditOutcome.VALIDATION_FAILED), recorder.writes.map { it.first.outcome })
        }
    }

    @Nested
    @DisplayName("failures from Aegis")
    inner class UpstreamFailures {

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.github.mahfaas.aegismcp.tools.ToolCallHandlerTest#failures")
        fun `translates every failure into an outcome, a code and guidance`(
            case: String,
            exception: AegisClientException,
            outcome: AuditOutcome,
            code: String,
        ) {
            val result = handler.handle(sample, httpCall, validArgs) { throw exception }

            assertTrue(result.isError() == true, case)
            assertEquals(code, errorOf(result)["code"], case)
            assertFalse(errorOf(result)["message"].toString().isBlank(), case)
            val entry = recorder.writes.single().first
            assertEquals(outcome, entry.outcome, case)
            assertEquals(code, entry.errorCode, case)
        }

        @Test
        fun `passes a refusal of the tool on as an error`() {
            val result = handler.handle(sample, httpCall, validArgs) {
                ToolAnswer.Refused(
                    AuditOutcome.CONFIRMATION_REQUIRED,
                    "CONFIRMATION_REQUIRED",
                    "Explicit confirmation is required.",
                    "Ask the user to confirm.",
                )
            }

            assertTrue(result.isError() == true)
            assertEquals("CONFIRMATION_REQUIRED", errorOf(result)["code"])
            assertEquals("Ask the user to confirm.", errorOf(result)["hint"])
            assertEquals(AuditOutcome.CONFIRMATION_REQUIRED, recorder.writes.single().first.outcome)
        }

        @Test
        fun `hides the details of an unexpected failure from the agent`() {
            val result = handler.handle(sample, httpCall, validArgs) {
                throw IllegalStateException("jdbc:postgresql://secret-host/db")
            }

            assertTrue(result.isError() == true)
            assertEquals("INTERNAL_ERROR", errorOf(result)["code"])
            assertFalse((result.content().first() as TextContent).text().contains("secret-host"))
            val entry = recorder.writes.single().first
            assertEquals(AuditOutcome.FAILED, entry.outcome)
            assertEquals("INTERNAL_ERROR", entry.errorCode)
        }
    }

    @Nested
    @DisplayName("mutating tools")
    inner class MutatingTools {

        @Test
        fun `records the attempt before acting and the outcome afterwards`() {
            handler.handle(mutating, httpCall, validArgs) {
                events += "act"
                ok()
            }

            assertEquals(listOf("audit:ATTEMPTED", "act", "audit:EXECUTED"), ArrayList(events))
            val writes = recorder.writes
            assertTrue(writes[0].second, "the attempt must be written before the tool acts")
            assertEquals(42L, writes[1].first.decisionId)
        }

        @Test
        fun `refuses to act when the attempt cannot be recorded`() {
            recorder.failWrites = true
            val calls = AtomicInteger()

            val result = handler.handle(mutating, httpCall, validArgs) {
                calls.incrementAndGet()
                ok()
            }

            assertTrue(result.isError() == true)
            assertEquals("AUDIT_UNAVAILABLE", errorOf(result)["code"])
            assertEquals(0, calls.get())
        }
    }

    @Nested
    @DisplayName("meters and traces")
    inner class Telemetry {

        @Test
        fun `counts every call in the meters by tool and outcome`() {
            handler.handle(sample, httpCall, validArgs) { ok() }
            handler.handle(sample, httpCall, SampleArgs(" ", 1)) { ok() }

            assertEquals(1.0, registry.get("aegis.mcp.tool.calls").tags("tool", "sample_tool", "outcome", "SUCCESS").counter().count())
            assertEquals(1.0, registry.get("aegis.mcp.tool.calls").tags("tool", "sample_tool", "outcome", "VALIDATION_FAILED").counter().count())
            assertEquals(1L, registry.get("aegis.mcp.tool.duration").tags("tool", "sample_tool", "outcome", "SUCCESS").timer().count())
        }

        @Test
        fun `stores the trace id of the call in the audit record`() {
            handler.handle(sample, httpCall, validArgs) { ok() }

            val traceId = recorder.writes.single().first.traceId
            assertTrue(traceId != null && Regex("[0-9a-f]{32}").matches(traceId), "trace id was $traceId")
        }
    }

    companion object {
        @JvmStatic
        fun failures(): Stream<Arguments> = Stream.of(
            Arguments.of("not found", AegisClientException.NotFound("decision 99"), AuditOutcome.NOT_FOUND, "NOT_FOUND"),
            Arguments.of("unreachable", AegisClientException.Unavailable(ConnectException("refused")), AuditOutcome.UNAVAILABLE, "AEGIS_UNAVAILABLE"),
            Arguments.of("circuit open", AegisClientException.CircuitOpen(Duration.ofSeconds(5)), AuditOutcome.UNAVAILABLE, "CIRCUIT_OPEN"),
            Arguments.of("throttled", AegisClientException.RateLimited(Duration.ofSeconds(7)), AuditOutcome.UNAVAILABLE, "AEGIS_RATE_LIMITED"),
            Arguments.of("invalid", AegisClientException.ValidationRejected(listOf("amount must be positive")), AuditOutcome.REJECTED, "REJECTED_BY_AEGIS"),
            Arguments.of("rejected", AegisClientException.UpstreamRejected(400, "bad"), AuditOutcome.REJECTED, "REJECTED_BY_AEGIS"),
            Arguments.of("duplicate", AegisClientException.DuplicateTransaction("tx-001"), AuditOutcome.REJECTED, "ALREADY_EVALUATED"),
            Arguments.of("failed", AegisClientException.UpstreamFailed(503), AuditOutcome.FAILED, "AEGIS_FAILED"),
            Arguments.of("unreadable", AegisClientException.ProtocolError("empty body"), AuditOutcome.FAILED, "AEGIS_UNEXPECTED_RESPONSE"),
        )
    }
}
