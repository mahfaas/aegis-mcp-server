package io.github.mahfaas.aegismcp.ratelimit

import io.github.mahfaas.aegismcp.config.AegisProperties
import io.github.mahfaas.aegismcp.tools.ToolDescriptors
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToolRateLimiterTest {

    private val properties = AegisProperties(
        rateLimit = AegisProperties.RateLimitProperties(
            default = AegisProperties.ToolLimit(calls = 3, period = Duration.ofHours(1)),
            tools = mapOf("check_transaction" to AegisProperties.ToolLimit(calls = 1, period = Duration.ofHours(1))),
        ),
    )

    @Test
    fun `a tool is refused once its budget for the period is used up`() {
        val limiter = ToolRateLimiter(properties)

        assertTrue(limiter.tryAcquire("check_transaction"))
        assertEquals(false, limiter.tryAcquire("check_transaction"), "the second check must be refused")
    }

    @Test
    fun `a tool without a limit of its own gets the default budget`() {
        val limiter = ToolRateLimiter(properties)

        repeat(3) { assertTrue(limiter.tryAcquire("explain_decision"), "call ${it + 1}") }

        assertEquals(false, limiter.tryAcquire("explain_decision"))
    }

    @Test
    fun `every tool has a budget of its own`() {
        val limiter = ToolRateLimiter(properties)

        assertTrue(limiter.tryAcquire("check_transaction"))

        assertTrue(limiter.tryAcquire("flag_for_review"))
        assertTrue(limiter.tryAcquire("get_rule"))
    }

    @Test
    fun `a tool with its own limit keeps it, published or not`() {
        val limiter = ToolRateLimiter(
            AegisProperties(
                rateLimit = AegisProperties.RateLimitProperties(
                    tools = mapOf("sample_tool" to AegisProperties.ToolLimit(calls = 2, period = Duration.ofHours(1))),
                ),
            ),
        )

        repeat(2) { assertTrue(limiter.tryAcquire("sample_tool"), "call ${it + 1}") }

        assertEquals(false, limiter.tryAcquire("sample_tool"))
    }

    @Test
    fun `holds an entry for every tool the server publishes, for the meters`() {
        val limiters = ToolRateLimiter(properties).rateLimiters

        assertEquals(ToolDescriptors.names, limiters.allRateLimiters.map { it.name }.toSet())
    }
}
