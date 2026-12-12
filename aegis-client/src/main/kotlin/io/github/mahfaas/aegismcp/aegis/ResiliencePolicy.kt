package io.github.mahfaas.aegismcp.aegis

import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.core.IntervalFunction
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import java.time.Duration

/**
 * The resilience policy for the Aegis upstream: one [Retry] and one [CircuitBreaker],
 * built from [ResilienceSettings] and shared by every operation.
 *
 * Both are driven by the failure classification of [AegisClientException]:
 *
 * - the retry repeats a call only while the failure is transient (throttling, 5xx,
 *   unreachable upstream); a request that was rejected stays rejected, so repeating
 *   it would only add load;
 * - the circuit breaker counts only failures the upstream is to blame for; an unknown
 *   id or an invalid request says nothing about the health of Aegis and never brings
 *   the breaker closer to opening.
 */
class ResiliencePolicy(settings: ResilienceSettings) {

    /** Retries transient failures with exponential back-off, capped by [ResilienceSettings.retryMaxDelay]. */
    val retry: Retry = Retry.of("aegis", retryConfig(settings))

    /** Opens after enough upstream failures and lets trial calls through after the open duration. */
    val circuitBreaker: CircuitBreaker = CircuitBreaker.of("aegis", circuitBreakerConfig(settings))

    /** How long the breaker stays open before it lets trial calls through. */
    val openDuration: Duration = settings.circuitBreakerOpenDuration

    private companion object {

        fun retryConfig(settings: ResilienceSettings): RetryConfig =
            RetryConfig.custom<Any>()
                .maxAttempts(settings.retryMaxAttempts)
                .intervalFunction(
                    IntervalFunction.ofExponentialBackoff(
                        settings.retryInitialDelay,
                        settings.retryMultiplier,
                        settings.retryMaxDelay,
                    ),
                )
                .retryOnException { it is AegisClientException && it.isTransient }
                .build()

        fun circuitBreakerConfig(settings: ResilienceSettings): CircuitBreakerConfig =
            CircuitBreakerConfig.custom()
                .slidingWindowSize(settings.circuitBreakerSlidingWindow)
                .minimumNumberOfCalls(settings.circuitBreakerMinimumCalls)
                .failureRateThreshold(settings.circuitBreakerFailureRatePercent.toFloat())
                .waitDurationInOpenState(settings.circuitBreakerOpenDuration)
                .permittedNumberOfCallsInHalfOpenState(settings.circuitBreakerHalfOpenCalls)
                // Only exceptions that blame the upstream count as failures; everything
                // else (an unknown id, an invalid request) is ignored by the breaker.
                .recordExceptions(
                    AegisClientException.UpstreamFailed::class.java,
                    AegisClientException.Unavailable::class.java,
                )
                .build()
    }
}
