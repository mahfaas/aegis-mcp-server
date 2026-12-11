package io.github.mahfaas.aegismcp.aegis

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.net.ConnectException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AegisClientExceptionTest {

    @ParameterizedTest(name = "{0}: transient={1}, upstream failure={2}")
    @CsvSource(
        "VALIDATION_REJECTED, false, false",
        "NOT_FOUND, false, false",
        "DUPLICATE, false, false",
        "RATE_LIMITED, true, false",
        "UPSTREAM_REJECTED, false, false",
        "UPSTREAM_FAILED, true, true",
        "UPSTREAM_UNAVAILABLE, true, true",
        "PROTOCOL_ERROR, false, false",
    )
    fun `classifies every failure`(
        code: AegisErrorCode,
        transient: Boolean,
        upstreamFailure: Boolean,
    ) {
        val error = errorOf(code)

        assertEquals(code, error.code)
        assertEquals(transient, error.isTransient)
        assertEquals(upstreamFailure, error.isUpstreamFailure)
    }

    @Test
    fun `a rejected request lists every violation`() {
        val error = AegisClientException.ValidationRejected(listOf("amount must be positive", "currency is required"))

        assertEquals(
            "Aegis rejected the request: amount must be positive; currency is required",
            error.message,
        )
        assertEquals(listOf("amount must be positive", "currency is required"), error.violations)
    }

    @Test
    fun `a rate limit reports the waiting time when Aegis sends one`() {
        assertEquals("Aegis rate limit reached, retry after 7s", AegisClientException.RateLimited(Duration.ofSeconds(7)).message)
        assertEquals("Aegis rate limit reached", AegisClientException.RateLimited(null).message)
        assertNull(AegisClientException.RateLimited(null).retryAfter)
    }

    @Test
    fun `an unreachable upstream keeps its cause`() {
        val cause = ConnectException("Connection refused")
        val error = AegisClientException.Unavailable(cause)

        assertSame(cause, error.cause)
        assertEquals("Aegis did not answer (ConnectException: Connection refused)", error.message)
    }

    @Test
    fun `a 5xx is transient but a client-side rejection is not`() {
        assertTrue(AegisClientException.UpstreamFailed(503).isTransient)
        assertFalse(AegisClientException.UpstreamRejected(418, "teapot").isTransient)
        assertEquals("Aegis rejected the request with HTTP 418: teapot", AegisClientException.UpstreamRejected(418, "teapot").message)
    }

    private fun errorOf(code: AegisErrorCode): AegisClientException = when (code) {
        AegisErrorCode.VALIDATION_REJECTED -> AegisClientException.ValidationRejected(listOf("violation"))
        AegisErrorCode.NOT_FOUND -> AegisClientException.NotFound("decision 99")
        AegisErrorCode.DUPLICATE -> AegisClientException.DuplicateTransaction("tx-001")
        AegisErrorCode.RATE_LIMITED -> AegisClientException.RateLimited(null)
        AegisErrorCode.UPSTREAM_REJECTED -> AegisClientException.UpstreamRejected(400, "bad")
        AegisErrorCode.UPSTREAM_FAILED -> AegisClientException.UpstreamFailed(500)
        AegisErrorCode.UPSTREAM_UNAVAILABLE -> AegisClientException.Unavailable(ConnectException())
        AegisErrorCode.PROTOCOL_ERROR -> AegisClientException.ProtocolError("empty body")
    }
}
