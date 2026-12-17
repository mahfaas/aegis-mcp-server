package io.github.mahfaas.aegismcp.eval

import io.github.mahfaas.aegismcp.eval.stub.StubAegis
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StubAegisTest {

    private val stub = StubAegis.start(0)

    @Test
    fun `answers every endpoint the tools call`() {
        assertEquals(StubAegis.DECISION, post("/api/v1/transactions/check"))
        assertEquals(StubAegis.AUDIT_ENTRY, get("/api/v1/audit/42"))
        assertEquals(StubAegis.ACTIVITY, get("/api/v1/audit/stats/account/ACC-0042?hours=168"))
        assertTrue(get("/api/v1/rules").contains("\"VELOCITY\""))
        assertTrue(get("/api/v1/rules/VELOCITY").contains("\"maxTransactions\":5"))
        assertEquals(StubAegis.CASE, post("/api/v1/cases/from-decision"))
        assertEquals(404, statusOf("GET", "/api/v1/nothing"))
        assertEquals(1, stub.hits["/api/v1/transactions/check"]?.get())
    }

    @Test
    fun `the lookup by transaction id answers only for the transaction of the scenarios`() {
        assertTrue(get("/api/v1/audit/search?transactionId=tx-2026-0042").contains("\"id\":42"))
        assertTrue(get("/api/v1/audit/search?transactionId=other").contains("\"content\":[]"))
    }

    private fun get(path: String) = send("GET", path).second

    private fun post(path: String) = send("POST", path).second

    private fun statusOf(method: String, path: String) = send(method, path).first

    private fun send(method: String, path: String): Pair<Int, String> {
        val connection = URI(stub.baseUrl + path).toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        if (method == "POST") {
            connection.doOutput = true
            connection.outputStream.use { it.write("{}".toByteArray()) }
        }
        val status = connection.responseCode
        val stream = if (status >= 400) connection.errorStream else connection.inputStream
        return status to stream?.bufferedReader()?.readText().orEmpty()
    }

    @AfterEach
    fun stop() = stub.stop()
}
