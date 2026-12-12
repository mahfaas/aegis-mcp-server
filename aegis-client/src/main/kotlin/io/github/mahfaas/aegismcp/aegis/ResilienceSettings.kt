package io.github.mahfaas.aegismcp.aegis

import java.time.Duration

/**
 * Tunables of the resilience layer that sits between the server and Aegis.
 *
 * Retry and circuit breaker are safe to combine with every Aegis operation because
 * each one is idempotent by construction (see [AegisClient]).
 *
 * @param retryMaxAttempts               total attempts per call, including the first
 * @param retryInitialDelay              pause before the first retry
 * @param retryMultiplier                growth factor of the pause between retries
 * @param retryMaxDelay                  upper bound of the pause between retries
 * @param circuitBreakerSlidingWindow     number of recent calls the failure rate is computed over
 * @param circuitBreakerMinimumCalls      calls needed before the failure rate is evaluated
 * @param circuitBreakerFailureRatePercent failure rate that opens the breaker
 * @param circuitBreakerOpenDuration      time the breaker stays open before letting trials through
 * @param circuitBreakerHalfOpenCalls     trial calls allowed in the half-open state
 */
data class ResilienceSettings(
    val retryMaxAttempts: Int = 3,
    val retryInitialDelay: Duration = Duration.ofMillis(100),
    val retryMultiplier: Double = 2.0,
    val retryMaxDelay: Duration = Duration.ofSeconds(1),
    val circuitBreakerSlidingWindow: Int = 20,
    val circuitBreakerMinimumCalls: Int = 10,
    val circuitBreakerFailureRatePercent: Int = 50,
    val circuitBreakerOpenDuration: Duration = Duration.ofSeconds(5),
    val circuitBreakerHalfOpenCalls: Int = 3,
) {
    init {
        require(retryMaxAttempts >= 1) { "retryMaxAttempts must be at least 1" }
        require(!retryInitialDelay.isNegative) { "retryInitialDelay must not be negative" }
        require(retryMultiplier >= 1.0) { "retryMultiplier must be at least 1" }
        require(retryMaxDelay >= retryInitialDelay) { "retryMaxDelay must not be below retryInitialDelay" }
        require(circuitBreakerSlidingWindow >= 1) { "circuitBreakerSlidingWindow must be at least 1" }
        require(circuitBreakerMinimumCalls in 1..circuitBreakerSlidingWindow) {
            "circuitBreakerMinimumCalls must be between 1 and the sliding window size"
        }
        require(circuitBreakerFailureRatePercent in 1..100) { "circuitBreakerFailureRatePercent must be between 1 and 100" }
        require(!circuitBreakerOpenDuration.isNegative) { "circuitBreakerOpenDuration must not be negative" }
        require(circuitBreakerHalfOpenCalls >= 1) { "circuitBreakerHalfOpenCalls must be at least 1" }
    }
}
