package io.github.mahfaas.aegismcp.observability

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolCallTelemetryTest {

    private val registry = SimpleMeterRegistry()

    private fun calls(tool: String, outcome: String): Double =
        registry.get("aegis.mcp.tool.calls").tags("tool", tool, "outcome", outcome).counter().count()

    @Test
    fun `counts a call by tool and outcome and times it`() {
        val telemetry = ToolCallTelemetry(registry, OpenTelemetry.noop())
        val span = telemetry.start("check_transaction", mutating = false)

        telemetry.finish(span, "check_transaction", "SUCCESS", failed = false, elapsedNanos = 2_000_000)

        assertEquals(1.0, calls("check_transaction", "SUCCESS"))
        assertNull(registry.find("aegis.mcp.tool.calls").tags("tool", "check_transaction", "outcome", "FAILED").counter())
        assertEquals(1L, registry.get("aegis.mcp.tool.duration").tags("tool", "check_transaction", "outcome", "SUCCESS").timer().count())
    }

    @Test
    fun `keeps the outcomes apart`() {
        val telemetry = ToolCallTelemetry(registry, OpenTelemetry.noop())
        repeat(3) { telemetry.finish(telemetry.start("flag_for_review", true), "flag_for_review", "CONFIRMATION_REQUIRED", true, 1) }
        telemetry.finish(telemetry.start("flag_for_review", true), "flag_for_review", "EXECUTED", false, 1)

        assertEquals(3.0, calls("flag_for_review", "CONFIRMATION_REQUIRED"))
        assertEquals(1.0, calls("flag_for_review", "EXECUTED"))
    }

    @Test
    fun `carries no argument values in meter names or tags`() {
        val telemetry = ToolCallTelemetry(registry, OpenTelemetry.noop())
        telemetry.finish(telemetry.start("explain_decision", false), "explain_decision", "SUCCESS", false, 1)

        val meters = registry.meters.joinToString(" ") { it.id.name + it.id.tags }
        assertFalse(meters.contains("accountId"))
        assertFalse(meters.contains("arguments"))
    }

    @Test
    fun `reads the trace id of the current span and nothing outside a span`() {
        val telemetry = ToolCallTelemetry(registry, OpenTelemetrySdk.builder().build())
        var inside: String? = null

        val scope = telemetry.activate(telemetry.start("explain_decision", false))
        try {
            inside = TraceIds.current()
        } finally {
            scope.close()
        }

        assertTrue(inside != null && Regex("[0-9a-f]{32}").matches(inside), "trace id was $inside")
        assertNull(TraceIds.current())
    }
}
