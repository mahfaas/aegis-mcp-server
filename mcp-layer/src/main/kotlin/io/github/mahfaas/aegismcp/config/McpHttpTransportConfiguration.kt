package io.github.mahfaas.aegismcp.config

import io.github.mahfaas.aegismcp.security.BearerTokenFilter
import io.github.mahfaas.aegismcp.tools.CallContext
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import tools.jackson.databind.json.JsonMapper

/**
 * Hardens the HTTP transport. Active only in the `http` profile: the stdio transport has
 * no network endpoint to protect.
 *
 * The Streamable HTTP transport that Spring AI configures by default accepts every
 * request: nothing checks a token, an `Origin` or a `Host` header. This configuration
 * replaces that transport provider with one that
 *
 * - is reachable only with the configured bearer token ([BearerTokenFilter]);
 * - validates `Origin` and `Host` headers against DNS rebinding
 *   ([DefaultServerTransportSecurityValidator]);
 * - publishes the transport and the fingerprint of the caller's token in the MCP
 *   transport context, so that every tool call can be audited with them.
 *
 * The server refuses to start in the `http` profile without a token rather than
 * run open.
 */
@Configuration(proxyBeanMethods = false)
@Profile("http")
class McpHttpTransportConfiguration {

    @Bean
    fun bearerTokenFilter(properties: AegisProperties): BearerTokenFilter {
        val token = properties.security.token
        check(token.isNotBlank()) {
            "The HTTP transport needs a bearer token. Set aegis.security.token (environment variable AEGIS_MCP_TOKEN) " +
                "before starting the http profile; the server does not run open."
        }
        return BearerTokenFilter(token)
    }

    @Bean
    fun bearerTokenFilterRegistration(filter: BearerTokenFilter): FilterRegistrationBean<BearerTokenFilter> =
        FilterRegistrationBean(filter).apply { addUrlPatterns("/*") }

    /** Replaces the transport provider of Spring AI, which backs off when this bean exists. */
    @Bean
    fun webMvcStreamableServerTransportProvider(
        jsonMapper: JsonMapper,
        streamableHttp: McpServerStreamableHttpProperties,
        properties: AegisProperties,
    ): WebMvcStreamableServerTransportProvider =
        WebMvcStreamableServerTransportProvider.builder()
            .jsonMapper(JacksonMcpJsonMapper(jsonMapper))
            .mcpEndpoint(streamableHttp.mcpEndpoint)
            .keepAliveInterval(streamableHttp.keepAliveInterval)
            .disallowDelete(streamableHttp.isDisallowDelete)
            .securityValidator(
                DefaultServerTransportSecurityValidator.builder()
                    .allowedOrigins(properties.security.allowedOrigins)
                    .allowedHosts(properties.security.allowedHosts)
                    .build(),
            )
            .contextExtractor { request ->
                val actor = request.servletRequest().getAttribute(BearerTokenFilter.ACTOR_ATTRIBUTE) as? String
                CallContext.transportContext(transport = "http", actorId = actor ?: "unknown")
            }
            .build()
}
