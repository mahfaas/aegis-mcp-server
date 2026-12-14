package io.github.mahfaas.aegismcp.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.filter.OncePerRequestFilter
import java.security.MessageDigest
import java.nio.charset.StandardCharsets

/**
 * Guards every HTTP request to the server with a static bearer token.
 *
 * The MCP HTTP transport is open by default, and anything that reaches `/mcp` can call
 * the tools, so the token is checked before a request gets anywhere near the server.
 * Only the health endpoint is open, so that an orchestrator can probe the process.
 *
 * A request that passes gets the fingerprint of its token as a request attribute: the
 * audit log records who called a tool without storing the token itself.
 */
class BearerTokenFilter(private val token: String) : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        if (isPublic(request.servletPath)) {
            chain.doFilter(request, response)
            return
        }

        val presented = bearerTokenOf(request)
        if (presented == null || !matches(presented, token)) {
            reject(response)
            return
        }

        request.setAttribute(ACTOR_ATTRIBUTE, fingerprintOf(token))
        chain.doFilter(request, response)
    }

    private fun reject(response: HttpServletResponse) {
        response.status = HttpServletResponse.SC_UNAUTHORIZED
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"aegis-mcp\"")
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.use { writer ->
            writer.write(
                """{"error":"unauthorized","message":"A bearer token is required. """ +
                    """Pass the token configured for this server as Authorization: Bearer <token>."}""",
            )
        }
    }

    companion object {
        /** Request attribute under which the fingerprint of the accepted token is published. */
        const val ACTOR_ATTRIBUTE = "aegis.actorId"

        private const val BEARER_PREFIX = "Bearer "

        /** Only the health probe is reachable without a token. */
        fun isPublic(path: String): Boolean = path == "/actuator/health" || path.startsWith("/actuator/health/")

        /** The token of an `Authorization: Bearer ...` header, or `null` when there is none. */
        fun bearerTokenOf(request: HttpServletRequest): String? =
            request.getHeader(HttpHeaders.AUTHORIZATION)
                ?.takeIf { it.regionMatches(0, BEARER_PREFIX, 0, BEARER_PREFIX.length, ignoreCase = true) }
                ?.substring(BEARER_PREFIX.length)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        /** Compares two tokens in constant time, so that the duration of the check gives nothing away. */
        fun matches(presented: String, expected: String): Boolean =
            MessageDigest.isEqual(presented.toByteArray(StandardCharsets.UTF_8), expected.toByteArray(StandardCharsets.UTF_8))

        /** Identifies a token without storing it: the SHA-256 of the token, in hex. */
        fun fingerprintOf(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
