package io.github.mahfaas.aegismcp.ratelimit

import io.github.mahfaas.aegismcp.config.AegisProperties
import io.github.resilience4j.ratelimiter.RateLimiter
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-tool rate limiter: each tool may be called a configured number of times per period.
 *
 * The limit is enforced before anything else happens in a tool call, so a client that
 * loops cannot spend the quota of the Aegis upstream, fill the audit log or exhaust the
 * retry budget. Tools without a limit of their own fall back to the default limit.
 */
@Component
class ToolRateLimiter(properties: AegisProperties) {

    private val defaults = properties.rateLimit
    private val limiters = ConcurrentHashMap<String, RateLimiter>()

    init {
        defaults.tools.forEach { (tool, limit) ->
            limiters[tool] = RateLimiter.of(tool, config(limit))
        }
    }

    /**
     * Tries to take one call from the budget of [tool] without waiting.
     *
     * @return `false` when the budget for the current period is used up
     */
    fun tryAcquire(tool: String): Boolean =
        limiters.computeIfAbsent(tool) { RateLimiter.of(it, config(defaults.default)) }.acquirePermission(1)

    private fun config(limit: AegisProperties.ToolLimit): RateLimiterConfig =
        RateLimiterConfig.custom()
            .limitForPeriod(limit.calls)
            .limitRefreshPeriod(limit.period)
            .timeoutDuration(Duration.ZERO)
            .build()
}
