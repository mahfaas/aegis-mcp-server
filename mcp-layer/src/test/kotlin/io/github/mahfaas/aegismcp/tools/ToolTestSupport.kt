package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.audit.AuditLogEntry
import io.github.mahfaas.aegismcp.audit.AuditRecorder
import io.github.mahfaas.aegismcp.config.AegisProperties
import io.github.mahfaas.aegismcp.observability.ToolCallTelemetry
import io.github.mahfaas.aegismcp.privacy.ArgumentValidator
import io.github.mahfaas.aegismcp.ratelimit.ToolRateLimiter
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import io.modelcontextprotocol.spec.McpSchema.TextContent
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.opentelemetry.api.OpenTelemetry
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** Pieces shared by the tool tests: a real call handler and helpers to read an answer. */
class ToolTestSupport {

    /** Remembers every audit write of the test. */
    class CapturingRecorder : AuditRecorder {
        val entries = CopyOnWriteArrayList<AuditLogEntry>()

        override fun recordNow(entry: AuditLogEntry): Boolean {
            entries += entry
            return true
        }

        override fun record(entry: AuditLogEntry) {
            entries += entry
        }
    }

    val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    val audit = CapturingRecorder()

    /** A handler with generous limits, so that tests exercise the tools and not the limiter. */
    val handler = ToolCallHandler(
        validator = ArgumentValidator.withEnglishMessages(),
        telemetry = ToolCallTelemetry(SimpleMeterRegistry(), OpenTelemetry.noop()),
        audit = audit,
        rateLimiter = ToolRateLimiter(
            AegisProperties(rateLimit = AegisProperties.RateLimitProperties(
                default = AegisProperties.ToolLimit(calls = 10_000, period = Duration.ofHours(1)),
                tools = mapOf(
                    "check_transaction" to AegisProperties.ToolLimit(calls = 10_000, period = Duration.ofHours(1)),
                    "flag_for_review" to AegisProperties.ToolLimit(calls = 10_000, period = Duration.ofHours(1)),
                ),
            )),
        ),
    )

    /** The payload of an answer as a map. */
    fun payloadOf(result: CallToolResult): Map<String, Any?> =
        json.readValue((result.content().first() as TextContent).text())

    /** The error object of a failed answer. */
    @Suppress("UNCHECKED_CAST")
    fun errorOf(result: CallToolResult): Map<String, Any?> = payloadOf(result)["error"] as Map<String, Any?>

    /** The whole answer as text, to search it for leaks. */
    fun textOf(result: CallToolResult): String = (result.content().first() as TextContent).text()
}
