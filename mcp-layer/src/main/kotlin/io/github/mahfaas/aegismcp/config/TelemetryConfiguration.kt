package io.github.mahfaas.aegismcp.config

import io.github.mahfaas.aegismcp.observability.ToolCallTelemetry
import io.micrometer.core.instrument.MeterRegistry
import io.opentelemetry.api.OpenTelemetry
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Wires the meters and traces of tool calls.
 *
 * Spring Boot supplies the `MeterRegistry` and, through its OpenTelemetry starter, the
 * `OpenTelemetry` instance the spans go through; without the starter the spans are no-ops
 * and only the meters are left.
 */
@Configuration(proxyBeanMethods = false)
class TelemetryConfiguration {

    @Bean
    fun toolCallTelemetry(meters: MeterRegistry, openTelemetry: ObjectProvider<OpenTelemetry>): ToolCallTelemetry =
        ToolCallTelemetry(meters, openTelemetry.getIfAvailable { OpenTelemetry.noop() })
}
