package io.github.mahfaas.aegismcp.aegis

import java.time.Duration

/**
 * Connection settings of the HTTP transport to Aegis.
 *
 * Timeouts are enforced by the HTTP client itself (connect and read), which bounds
 * every call on the calling thread without moving work to another executor.
 *
 * @param baseUrl        root of the Aegis API, without a trailing slash
 * @param connectTimeout budget for establishing the TCP connection
 * @param readTimeout    budget for receiving the response after the request was sent
 */
data class AegisHttpSettings(
    val baseUrl: String = "http://localhost:8080",
    val connectTimeout: Duration = Duration.ofMillis(500),
    val readTimeout: Duration = Duration.ofSeconds(2),
) {
    init {
        require(baseUrl.isNotBlank()) { "baseUrl must not be blank" }
        require(!connectTimeout.isNegative) { "connectTimeout must not be negative" }
        require(!readTimeout.isNegative) { "readTimeout must not be negative" }
    }
}
