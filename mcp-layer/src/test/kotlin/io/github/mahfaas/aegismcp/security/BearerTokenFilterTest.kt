package io.github.mahfaas.aegismcp.security

import io.github.mahfaas.aegismcp.security.BearerTokenFilter.Companion.ACTOR_ATTRIBUTE
import io.github.mahfaas.aegismcp.security.BearerTokenFilter.Companion.fingerprintOf
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class BearerTokenFilterTest {

    private val token = "s3cret-token"

    private val filter = BearerTokenFilter(token)

    private data class Outcome(val response: MockHttpServletResponse, val continued: Boolean)

    private fun run(path: String, authorization: String? = null): Outcome {
        val request = MockHttpServletRequest("POST", path).apply {
            servletPath = path
            authorization?.let { addHeader(HttpHeaders.AUTHORIZATION, it) }
        }
        val response = MockHttpServletResponse()
        var continued = false
        filter.doFilter(request, response) { _, _ -> continued = true }
        return Outcome(response, continued)
    }

    @Test
    @DisplayName("lets a request with the right token through and fingerprints the caller")
    fun `lets a request with the right token through`() {
        val request = MockHttpServletRequest("POST", "/mcp").apply {
            servletPath = "/mcp"
            addHeader(HttpHeaders.AUTHORIZATION, "Bearer $token")
        }
        var continued = false

        filter.doFilter(request, MockHttpServletResponse()) { _, _ -> continued = true }

        val fingerprint = request.getAttribute(ACTOR_ATTRIBUTE) as String
        assertTrue(continued)
        assertEquals(64, fingerprint.length)
        assertEquals(fingerprintOf(token), fingerprint)
        assertFalse(fingerprint.contains(token))
    }

    @Test
    fun `rejects a request without a token`() {
        val outcome = run("/mcp")

        kotlin.test.assertFalse(outcome.continued)
        kotlin.test.assertEquals(401, outcome.response.status)
        kotlin.test.assertEquals("Bearer realm=\"aegis-mcp\"", outcome.response.getHeader(HttpHeaders.WWW_AUTHENTICATE))
        kotlin.test.assertEquals("application/json", outcome.response.contentType)
        kotlin.test.assertTrue(outcome.response.contentAsString.contains("bearer token is required"))
    }

    @Test
    fun `rejects a wrong token`() {
        val outcome = run("/mcp", authorization = "Bearer wrong-token")

        kotlin.test.assertFalse(outcome.continued)
        kotlin.test.assertEquals(401, outcome.response.status)
    }

    @Test
    fun `never echoes a presented token in the rejection`() {
        val outcome = run("/mcp", authorization = "Bearer hunter2")

        kotlin.test.assertFalse(outcome.response.contentAsString.contains("hunter2"))
    }

    @Test
    fun `is case-sensitive about the token and lenient about the scheme`() {
        kotlin.test.assertEquals(401, run("/mcp", authorization = "Bearer S3CRET-TOKEN").response.status)
        kotlin.test.assertTrue(run("/mcp", authorization = "bearer $token").continued)
    }

    @Test
    fun `leaves the health probe open`() {
        val outcome = run("/actuator/health")

        kotlin.test.assertTrue(outcome.continued)
        kotlin.test.assertTrue(run("/actuator/health/liveness").continued)
        kotlin.test.assertEquals(401, run("/actuator/prometheus").response.status)
    }

    @Test
    fun `rejects an empty bearer header`() {
        val outcome = run("/mcp", authorization = "Bearer   ")

        kotlin.test.assertEquals(401, outcome.response.status)
    }

    @Test
    fun `fingerprints are stable and differ between tokens`() {
        assertEquals(fingerprintOf("a"), fingerprintOf("a"))
        assertNotEquals(fingerprintOf("a"), fingerprintOf("b"))
    }
}
