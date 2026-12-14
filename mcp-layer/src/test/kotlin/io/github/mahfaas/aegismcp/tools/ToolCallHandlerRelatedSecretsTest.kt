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
import io.opentelemetry.api.OpenTelemetry
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How the call handler treats identifiers a tool resolves itself, beyond its arguments. */
class ToolCallHandlerRelatedSecretsTest {

    private data class FlagArgs(
        @field:Positive val decisionId: Long,
        @field:Size(min = 10) val reason: String,
    )

    private class CapturingRecorder : AuditRecorder {
        val entries = CopyOnWriteArrayList<AuditLogEntry>()

        override fun recordNow(entry: AuditLogEntry): Boolean {
            entries += entry
            return true
        }

        override fun record(entry: AuditLogEntry) {
            entries += entry
        }
    }

    private val audit = CapturingRecorder()
    private lateinit var handler: ToolCallHandler
    private val resolved = AtomicInteger()

    @BeforeEach
    fun setUp() {
        audit.entries.clear()
        handler = ToolCallHandler(
            validator = ArgumentValidator.withEnglishMessages(),
            telemetry = ToolCallTelemetry(SimpleMeterRegistry(), OpenTelemetry.noop()),
            audit = audit,
            rateLimiter = ToolRateLimiter(
                AegisProperties(
                    rateLimit = AegisProperties.RateLimitProperties(
                        default = AegisProperties.ToolLimit(calls = 10_000, period = Duration.ofHours(1)),
                    ),
                ),
            ),
        )
    }

    private fun tool(resolve: (FlagArgs) -> List<String>) = ToolDescriptor<FlagArgs>(
        name = "flag_for_review",
        maskingPolicy = mapOf("decisionId" to FieldPolicy.PLAIN, "reason" to FieldPolicy.FREE_TEXT),
        mutating = true,
        relatedSecrets = resolve,
    )

    @Test
    fun `masks the identifiers the tool resolves, in the attempt record as well`() {
        val result = handler.handle(
            tool = tool { resolved.incrementAndGet(); listOf("ACC-998877") },
            context = McpTransportContext.EMPTY,
            args = FlagArgs(42L, "Card of ACC-998877 was stolen"),
        ) { ToolAnswer.Ok(mapOf("created" to true), decisionId = 42L) }

        assertTrue(result.isError() != true)
        assertEquals(1, resolved.get())
        assertEquals(listOf(AuditOutcome.ATTEMPTED, AuditOutcome.EXECUTED), audit.entries.map { it.outcome })
        audit.entries.forEach { entry ->
            assertFalse(entry.argsMasked.contains("ACC-998877"), entry.argsMasked)
            assertEquals("""{"decisionId":42,"reason":"Card of ****8877 was stolen"}""", entry.argsMasked)
        }
    }

    @Test
    fun `ends the call without recording an attempt when the identifiers cannot be resolved`() {
        val acted = AtomicInteger()

        val result = handler.handle(
            tool = tool { throw AegisClientException.NotFound("decision 99") },
            context = McpTransportContext.EMPTY,
            args = FlagArgs(99L, "Customer disputes it"),
        ) {
            acted.incrementAndGet()
            ToolAnswer.Ok(mapOf("created" to true))
        }

        assertTrue(result.isError() == true)
        assertEquals(0, acted.get())
        assertEquals(listOf(AuditOutcome.NOT_FOUND), audit.entries.map { it.outcome })
    }

    @Test
    fun `does not resolve identifiers for a call that fails validation`() {
        val result = handler.handle(
            tool = tool { resolved.incrementAndGet(); emptyList() },
            context = McpTransportContext.EMPTY,
            args = FlagArgs(0L, "Customer disputes it"),
        ) { ToolAnswer.Ok(mapOf("created" to true)) }

        assertTrue(result.isError() == true)
        assertEquals(0, resolved.get())
        assertEquals(listOf(AuditOutcome.VALIDATION_FAILED), audit.entries.map { it.outcome })
    }
}
