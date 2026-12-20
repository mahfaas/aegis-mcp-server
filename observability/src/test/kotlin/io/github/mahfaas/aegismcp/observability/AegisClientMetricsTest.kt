package io.github.mahfaas.aegismcp.observability

import io.github.mahfaas.aegismcp.aegis.AegisOperation
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class AegisClientMetricsTest {

    private val registry = SimpleMeterRegistry()
    private val metrics = AegisClientMetrics(registry)

    @Test
    fun `every attempt becomes a count and a duration, by operation and outcome`() {
        metrics.observed(AegisOperation.CHECK_TRANSACTION, "success", 2_000_000)
        metrics.observed(AegisOperation.CHECK_TRANSACTION, "success", 4_000_000)
        metrics.observed(AegisOperation.GET_RULE, "not_found", 1_000_000)
        metrics.observed(AegisOperation.GET_RULE, "circuit_open", 50)

        assertEquals(2.0, registry.get("aegis.client.calls").tags("operation", "check_transaction", "outcome", "success").counter().count())
        assertEquals(1.0, registry.get("aegis.client.calls").tags("operation", "get_rule", "outcome", "not_found").counter().count())
        assertEquals(1.0, registry.get("aegis.client.calls").tags("operation", "get_rule", "outcome", "circuit_open").counter().count())
        val timer = registry.get("aegis.client.duration").tags("operation", "check_transaction", "outcome", "success").timer()
        assertEquals(2L, timer.count())
        assertEquals(0.006, timer.totalTime(java.util.concurrent.TimeUnit.SECONDS), 1e-9)
    }

    @Test
    fun `carries nothing but the operation and the outcome as tags`() {
        metrics.observed(AegisOperation.FLAG_FOR_REVIEW, "success", 1)

        val meters = registry.meters.joinToString(" ") { it.id.name + it.id.tags }

        assertEquals(true, meters.contains("operation=flag_for_review"))
        assertEquals(false, meters.contains("accountId"))
        assertEquals(false, meters.contains("reason"))
    }
}
