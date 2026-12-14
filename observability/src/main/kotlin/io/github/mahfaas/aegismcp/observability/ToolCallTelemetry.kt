package io.github.mahfaas.aegismcp.observability

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.context.Scope
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import java.time.Duration

/** The trace id of the span that is current on this thread, or `null` when there is none. */
object TraceIds {
    private val TRACE_ID = Regex("[0-9a-f]{32}")
    private const val NO_TRACE = "00000000000000000000000000000000"

    fun current(): String? {
        // Outside a span the API hands out the invalid context, whose trace id is all zeros.
        val traceId = runCatching { Span.current().spanContext.traceId }.getOrNull() ?: return null
        return traceId.takeIf { TRACE_ID.matches(it) && it != NO_TRACE }
    }
}

/**
 * Metrics and traces of tool calls.
 *
 * Every call gets one span named `mcp.tool <tool>` that is made current while the call
 * runs, so that the logs and the HTTP calls to Aegis made during the call join its trace.
 * The span is closed with the outcome of the call, and two meters are updated:
 *
 * - `aegis.mcp.tool.calls`, a counter by tool and outcome;
 * - `aegis.mcp.tool.duration`, a timer by tool and outcome.
 *
 * The meters carry only the tool name and the outcome, never anything from the
 * arguments: metric tag values with high cardinality or personal data are impossible here.
 */
class ToolCallTelemetry(private val registry: MeterRegistry, openTelemetry: OpenTelemetry) {

    private val tracer: Tracer = openTelemetry.getTracer("aegis-mcp-server")

    /** Opens the span of a tool call. */
    fun start(tool: String, mutating: Boolean): Span =
        tracer.spanBuilder("mcp.tool $tool")
            .setAttribute("mcp.tool.name", tool)
            .setAttribute("mcp.tool.mutating", mutating)
            .startSpan()

    /** Makes the span of the call current on this thread. */
    fun activate(span: Span): Scope = span.makeCurrent()

    /**
     * Closes the span and records the meters.
     *
     * @param outcome audit outcome of the call, or `UNEXPECTED` when the call did not get that far
     */
    fun finish(span: Span, tool: String, outcome: String, failed: Boolean, elapsedNanos: Long) {
        try {
            span.setAttribute("mcp.tool.outcome", outcome)
            span.setStatus(if (failed) StatusCode.ERROR else StatusCode.OK)
        } finally {
            span.end()
        }
        // Meters are created on first use per tool and outcome; Micrometer returns the existing one afterwards.
        Counter.builder("aegis.mcp.tool.calls")
            .description("Tool calls by tool and audit outcome")
            .tags("tool", tool, "outcome", outcome)
            .register(registry)
            .increment()
        Timer.builder("aegis.mcp.tool.duration")
            .description("Wall-clock duration of a tool call")
            .tags("tool", tool, "outcome", outcome)
            .register(registry)
            .record(elapsedNanos, java.util.concurrent.TimeUnit.NANOSECONDS)
    }
}
