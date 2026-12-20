package io.github.mahfaas.aegismcp.config

import io.github.mahfaas.aegismcp.aegis.AegisCallObserver
import io.github.mahfaas.aegismcp.aegis.ResiliencePolicy
import io.github.mahfaas.aegismcp.observability.AegisClientMetrics
import io.github.mahfaas.aegismcp.observability.ToolCallTelemetry
import io.github.mahfaas.aegismcp.ratelimit.ToolRateLimiter
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics
import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics
import io.micrometer.core.instrument.binder.MeterBinder
import io.micrometer.core.instrument.MeterRegistry
import io.opentelemetry.api.OpenTelemetry
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Wires the meters and traces of the server.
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

    /** Every attempt against Aegis becomes a count and a duration, by operation and outcome. */
    @Bean
    fun aegisCallMetrics(meters: MeterRegistry): AegisCallObserver = AegisClientMetrics(meters)

    /**
     * The state of the resilience layer in front of Aegis: calls, failure rate and state
     * of the circuit breaker, calls and retries of the retry, and the permits left of the
     * per-tool rate limits.
     */
    @Bean
    fun resilienceMeters(policy: ResiliencePolicy, rateLimiter: ToolRateLimiter): MeterBinder =
        MeterBinder { registry ->
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(policy.circuitBreakers).bindTo(registry)
            TaggedRetryMetrics.ofRetryRegistry(policy.retries).bindTo(registry)
            TaggedRateLimiterMetrics.ofRateLimiterRegistry(rateLimiter.rateLimiters).bindTo(registry)
        }
}
