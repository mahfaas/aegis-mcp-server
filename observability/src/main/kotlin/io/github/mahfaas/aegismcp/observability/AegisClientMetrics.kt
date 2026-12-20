package io.github.mahfaas.aegismcp.observability

import io.github.mahfaas.aegismcp.aegis.AegisCallObserver
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import java.util.concurrent.TimeUnit

/**
 * Meters of the attempts against Aegis, one pair per operation and outcome:
 *
 * - `aegis.client.calls`, a counter;
 * - `aegis.client.duration`, a timer.
 *
 * Retries are included, so the counters next to the retry and circuit breaker meters
 * show how much work the upstream really got. Tags carry the operation and the outcome
 * only, never anything from a request.
 */
class AegisClientMetrics(private val registry: MeterRegistry) : AegisCallObserver {

    override fun observed(operation: io.github.mahfaas.aegismcp.aegis.AegisOperation, outcome: String, durationNanos: Long) {
        val tags = listOf("operation", operation.name.lowercase(), "outcome", outcome)
        Counter.builder("aegis.client.calls")
            .description("Attempts against the Aegis API by operation and outcome, retries included")
            .tags(*tags.toTypedArray())
            .register(registry)
            .increment()
        Timer.builder("aegis.client.duration")
            .description("Wall-clock duration of one attempt against the Aegis API")
            .tags(*tags.toTypedArray())
            .register(registry)
            .record(durationNanos, TimeUnit.NANOSECONDS)
    }
}
