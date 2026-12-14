package io.github.mahfaas.aegismcp.config

import io.github.mahfaas.aegismcp.aegis.AegisHttpSettings
import io.github.mahfaas.aegismcp.aegis.ResilienceSettings
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Everything the server needs to know about its environment, under the `aegis` prefix.
 *
 * @property http       how to reach Aegis
 * @property resilience retry and circuit breaker policy for the Aegis upstream
 * @property audit      switches the audit log on or off
 * @property rateLimit  how often each tool may be called
 */
@ConfigurationProperties("aegis")
data class AegisProperties(
    val http: AegisHttpSettings = AegisHttpSettings(),
    val resilience: ResilienceSettings = ResilienceSettings(),
    val audit: AuditProperties = AuditProperties(),
    val rateLimit: RateLimitProperties = RateLimitProperties(),
) {
    /**
     * Switching the audit log off also switches the mutating tool off: it refuses to
     * act when its attempt cannot be recorded.
     */
    data class AuditProperties(
        val enabled: Boolean = true,
    )

    /**
     * @property default limit applied to every tool without an entry in [tools]
     * @property tools   limits by tool name
     */
    data class RateLimitProperties(
        val default: ToolLimit = ToolLimit(),
        val tools: Map<String, ToolLimit> = emptyMap(),
    ) {
        init {
            require(default.calls > 0) { "aegis.rate-limit.default.calls must be positive" }
        }
    }

    /**
     * @property calls  number of calls allowed per [period]
     * @property period length of the period in milliseconds
     */
    data class ToolLimit(
        val calls: Int = 60,
        val period: Duration = Duration.ofMinutes(1),
    ) {
        init {
            require(calls > 0) { "calls must be positive" }
            require(period.toMillis() > 0) { "period must be positive" }
        }
    }
}
