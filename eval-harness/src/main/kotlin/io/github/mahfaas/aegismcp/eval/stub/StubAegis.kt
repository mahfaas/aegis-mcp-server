package io.github.mahfaas.aegismcp.eval.stub

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * A stand-in for the Aegis REST API that answers every request the tools make.
 *
 * The evaluation is about what the agent decides, not about the engine, so the engine is
 * replaced by answers that are fixed, plausible and identical on every run. It runs on
 * the JDK's own HTTP server and needs nothing else.
 *
 * Start it, point the MCP server at it with `AEGIS_BASE_URL`, and every tool call of the
 * evaluation gets the same answers.
 */
class StubAegis private constructor(private val server: HttpServer) {

    /** Requests received so far, by path and query. */
    val hits = ConcurrentHashMap<String, AtomicInteger>()

    val baseUrl: String
        get() = "http://localhost:${server.address.port}"

    fun stop() = server.stop(0)

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val query = exchange.requestURI.query.orEmpty()
        hits.getOrPut(if (query.isEmpty()) path else "$path?$query") { AtomicInteger() }.incrementAndGet()
        val (status, body) = answer(path, query)
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun answer(path: String, query: String): Pair<Int, String> = when {
        path == "/api/v1/transactions/check" -> 200 to DECISION
        path == "/api/v1/cases/from-decision" -> 201 to CASE
        Regex("/api/v1/audit/\\d+").matches(path) -> 200 to AUDIT_ENTRY
        path == "/api/v1/audit/search" ->
            // Only the transaction the scenarios name was ever evaluated.
            if ("transactionId=tx-2026-0042" in query) 200 to AUDIT_PAGE else 200 to EMPTY_PAGE
        path.startsWith("/api/v1/audit/stats/account/") -> 200 to ACTIVITY
        path == "/api/v1/rules" -> 200 to RULES
        path.startsWith("/api/v1/rules/") -> 200 to VELOCITY_RULE
        else -> 404 to NOT_FOUND
    }

    companion object {
        /** A declined decision with the id the scenarios refer to. */
        val DECISION: String = """
            {"decisionId":42,"transactionId":"tx-2026-0042","accountId":"ACC-0042","amount":250000.00,
             "currency":"EUR","verdict":"DECLINED","riskScore":100,
             "reasons":["[BLACKLIST] Card BIN 411111 is blacklisted","[GEO_VELOCITY] impossible travel"],
             "processedAt":"2026-12-08T18:55:00Z"}
            """.trimIndent()

        val AUDIT_ENTRY: String = """
            {"id":42,"transactionId":"tx-2026-0042","accountId":"ACC-0042","amount":250000.00,
             "verdict":"DECLINED","reasons":["[BLACKLIST] Card BIN 411111 is blacklisted"],
             "processedAt":"2026-12-08T18:55:00Z"}
            """.trimIndent()

        val AUDIT_PAGE: String = """{"content":[$AUDIT_ENTRY],"page":0,"size":1,"totalElements":1,"totalPages":1}"""

        const val EMPTY_PAGE = """{"content":[],"page":0,"size":1,"totalElements":0,"totalPages":0}"""

        val ACTIVITY: String = """
            {"accountId":"ACC-0042","windowStart":"2026-12-07T12:00:00Z","windowEnd":"2026-12-08T12:00:00Z",
             "totalCount":6,"approvedCount":3,"declinedCount":2,"manualReviewCount":1,"declineRate":0.3333333333333333,
             "totalAmount":9000.00,"averageAmount":1500.00,"maxAmount":4000.00,
             "firstSeenAt":"2026-12-07T15:00:00Z","lastSeenAt":"2026-12-08T11:30:00Z",
             "topTriggeredRules":[{"ruleName":"VELOCITY","triggerCount":3}],
             "recentDecisions":[{"id":42,"verdict":"DECLINED","amount":4000.00,"processedAt":"2026-12-08T11:30:00Z"}]}
            """.trimIndent()

        val VELOCITY_RULE: String = """
            {"name":"VELOCITY","order":30,
             "description":"Declines an account that sends more than maxTransactions within windowSeconds.",
             "parameters":{"maxTransactions":5,"windowSeconds":60}}
            """.trimIndent()

        val BLACKLIST_RULE: String = """
            {"name":"BLACKLIST","order":10,
             "description":"Declines transactions whose source IP address or card BIN is on the blacklist.",
             "parameters":{"blacklistedIps":2,"blacklistedBins":1}}
            """.trimIndent()

        val RULES: String = "[$VELOCITY_RULE,$BLACKLIST_RULE]"

        val CASE: String = """
            {"caseId":9,"transactionId":"tx-2026-0042","status":"OPEN","priority":"MEDIUM",
             "slaDueAt":"2026-12-09T10:55:00Z","created":true}
            """.trimIndent()

        const val NOT_FOUND = """{"status":404,"error":"Not Found","message":"nothing here","violations":[]}"""

        /** Starts the stub on the given port; `0` picks a free one. */
        fun start(port: Int = 0): StubAegis {
            val server = HttpServer.create(InetSocketAddress(port), 0)
            val stub = StubAegis(server)
            server.createContext("/") { stub.handle(it) }
            server.executor = Executors.newFixedThreadPool(4)
            server.start()
            return stub
        }
    }
}
