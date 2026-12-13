package io.github.mahfaas.aegismcp.audit

import org.springframework.data.jpa.repository.JpaRepository

/** Persistence of the audit log. Only reads are declared here: the log is append-only. */
interface AuditLogRepository : JpaRepository<AuditLogEntry, Long> {

    /** Returns the most recent entries, newest first. */
    fun findTop50ByOrderByOccurredAtDesc(): List<AuditLogEntry>
}
