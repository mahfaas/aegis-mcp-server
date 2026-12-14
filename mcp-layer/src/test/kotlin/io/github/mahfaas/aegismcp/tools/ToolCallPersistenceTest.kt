package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.audit.AuditLogEntry
import io.github.mahfaas.aegismcp.audit.AuditLogRepository
import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.github.mahfaas.aegismcp.privacy.PiiMasker.FieldPolicy
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.spec.McpSchema.TextContent
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Starts the application with its audit log and follows one tool call all the way to
 * the `mcp_audit_log` table: schema created by Flyway, write moved to the background
 * writer, mapping of every column. The database is in-memory, in PostgreSQL
 * compatibility mode.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.datasource.url=jdbc:h2:mem:aegis-mcp;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=none",
        "aegis.security.token=test-token",
    ],
)
class ToolCallPersistenceTest {

    private data class LookupArgs(val accountId: String)

    @Autowired
    private lateinit var handler: ToolCallHandler

    @Autowired
    private lateinit var auditLog: AuditLogRepository

    @BeforeEach
    fun cleanLog() {
        auditLog.deleteAll()
    }

    @Test
    fun `a tool call ends up as a row of the audit log`() {
        val call = McpTransportContext.create(
            mapOf<String, Any>(CallContext.TRANSPORT_KEY to "http", CallContext.ACTOR_KEY to "deadbeef"),
        )

        val result = handler.handle(
            ToolDescriptor<LookupArgs>("lookup_tool", mapOf("accountId" to FieldPolicy.ACCOUNT_ID)),
            call,
            LookupArgs("ACC-998877"),
        ) { ToolAnswer.Ok(mapOf("verdict" to "APPROVED"), decisionId = 7L) }

        val row = awaitRow()
        assertEquals(AuditOutcome.SUCCESS, row.outcome)
        assertEquals("lookup_tool", row.toolName)
        assertEquals("http", row.transport)
        assertEquals("deadbeef", row.actorId)
        assertEquals(7L, row.decisionId)
        assertEquals("""{"accountId":"****8877"}""", row.argsMasked)
        assertEquals("""{"verdict":"APPROVED"}""", row.resultMasked)
        assertNull(row.errorCode)
        val traceId = row.traceId
        assertTrue(traceId != null && Regex("[0-9a-f]{32}").matches(traceId), "trace id was $traceId")

        // The agent reads the same payload as text, laid out over several lines.
        val text = (result.content().first() as TextContent).text()
        assertEquals(mapOf("verdict" to "APPROVED"), json.readValue<Map<String, Any?>>(text))
        assertTrue(text.contains("\n"))
    }

    @Test
    fun `a mutating tool leaves its attempt in the log before the outcome`() {
        val call = McpTransportContext.create(mapOf<String, Any>(CallContext.TRANSPORT_KEY to "http", CallContext.ACTOR_KEY to "deadbeef"))

        handler.handle(
            ToolDescriptor<LookupArgs>("mutating_tool", mapOf("accountId" to FieldPolicy.ACCOUNT_ID), mutating = true),
            call,
            LookupArgs("ACC-998877"),
        ) { ToolAnswer.Ok(mapOf("created" to true)) }

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (auditLog.count() < 2L && System.nanoTime() < deadline) Thread.sleep(20)
        val outcomes = auditLog.findAll().sortedBy { it.id }.map { it.outcome }
        assertEquals(listOf(AuditOutcome.ATTEMPTED, AuditOutcome.EXECUTED), outcomes)
    }

    /** Waits for the background writer to store the row of the call. */
    private fun awaitRow(): AuditLogEntry {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            auditLog.findAll().singleOrNull()?.let { return it }
            Thread.sleep(20)
        }
        throw AssertionError("the audit row was not written in time")
    }

    private companion object {
        val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    }
}
