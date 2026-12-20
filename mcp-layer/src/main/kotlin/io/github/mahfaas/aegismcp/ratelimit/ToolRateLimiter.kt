package io.github.mahfaas.aegismcp.ratelimit

import io.github.mahfaas.aegismcp.config.AegisProperties
import io.github.mahfaas.aegismcp.tools.ToolDescriptors
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Per-tool rate limiter: each tool may be called a configured number of times per period.
 *
 * The limit is enforced before anything else happens in a tool call, so a client that
 * loops cannot spend the quota of the Aegis upstream, fill the audit log or exhaust the
 * retry budget. Tools without a limit of their own fall back to the default limit.
 *
 * The limiters live in one registry that holds an entry for every tool the server
 * publishes, which is what lets the application expose the permits left as meters.
 */
@Component
class ToolRateLimiter(properties: AegisProperties) {

    private val defaults = properties.rateLimit

    /** Registry of the limiters; one entry per tool, created up front. */
    val rateLimiters: RateLimiterRegistry = RateLimiterRegistry.of(config(defaults.default))

    init {
        // Every tool that has a limit of its own, then every tool the server publishes
        // that has none; the latter gets the default limit.
        defaults.tools.forEach { (tool, limit) -> rateLimiters.rateLimiter(tool, config(limit)) }
        ToolDescriptors.names.filter { it !in defaults.tools }.forEach { tool ->
            rateLimiters.rateLimiter(tool, config(defaults.default))
        }
    }

    /**
     * Tries to take one call from the budget of [tool] without waiting.
     *
     * @return `false` when the budget for the current period is used up
     */
    fun tryAcquire(tool: String): Boolean = rateLimiters.rateLimiter(tool).acquirePermission(1)

    private fun config(limit: AegisProperties.ToolLimit): RateLimiterConfig =
        RateLimiterConfig.custom()
            .limitForPeriod(limit.calls)
            .limitRefreshPeriod(limit.period)
            .timeoutDuration(Duration.ZERO)
            .build()
}
