package io.github.mahfaas.aegismcp.config

import io.github.mahfaas.aegismcp.audit.AsyncAuditRecorder
import io.github.mahfaas.aegismcp.audit.AuditLogRepository
import io.github.mahfaas.aegismcp.audit.AuditRecorder
import io.github.mahfaas.aegismcp.audit.DisabledAuditRecorder
import io.github.mahfaas.aegismcp.audit.RepositoryAuditRecorder
import io.github.mahfaas.aegismcp.privacy.ArgumentValidator
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Wires the audit log and the argument validator.
 *
 * With the audit log switched off (`aegis.audit.enabled=false`) the application
 * expects no database, and the mutating tool refuses to act.
 */
@Configuration(proxyBeanMethods = false)
class AuditConfiguration {

    @Bean
    @ConditionalOnProperty(name = ["aegis.audit.enabled"], havingValue = "true", matchIfMissing = true)
    fun auditRecorder(repository: AuditLogRepository): AuditRecorder =
        AsyncAuditRecorder(RepositoryAuditRecorder(repository))

    @Bean
    @ConditionalOnProperty(name = ["aegis.audit.enabled"], havingValue = "false")
    fun disabledAuditRecorder(): AuditRecorder = DisabledAuditRecorder

    @Bean
    fun argumentValidator(): ArgumentValidator = ArgumentValidator.withEnglishMessages()
}
