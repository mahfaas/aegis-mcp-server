package io.github.mahfaas.aegismcp.config

import io.github.mahfaas.aegismcp.aegis.AegisCallObserver
import io.github.mahfaas.aegismcp.aegis.AegisClient
import io.github.mahfaas.aegismcp.aegis.ResiliencePolicy
import io.github.mahfaas.aegismcp.aegis.ResilientAegisClient
import io.github.mahfaas.aegismcp.aegis.RestAegisClient
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.RestClient

/**
 * Wires the Aegis client: an HTTP implementation wrapped in the resilience policy.
 *
 * The HTTP client is built on the application's `RestClient.Builder`, which Spring
 * Boot instruments, so every call to Aegis shows up in the traces of the server.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AegisProperties::class)
class AegisClientConfiguration {

    @Bean
    fun resiliencePolicy(properties: AegisProperties): ResiliencePolicy = ResiliencePolicy(properties.resilience)

    @Bean
    fun aegisClient(
        builder: RestClient.Builder,
        properties: AegisProperties,
        policy: ResiliencePolicy,
        observer: AegisCallObserver,
    ): AegisClient = ResilientAegisClient(RestAegisClient(builder, properties.http), policy, observer)
}
