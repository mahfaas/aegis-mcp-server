package io.github.mahfaas.aegismcp.aegis

import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import tools.jackson.databind.json.JsonMapper
import java.time.Duration

/** Error payload of the Aegis REST API, as produced by its exception handler. */
internal data class AegisErrorPayload(
    val status: Int? = null,
    val error: String? = null,
    val message: String? = null,
    val violations: List<String>? = null,
)

/** One page of a paginated Aegis response; only [content] is consumed here. */
internal data class PageResponse<T>(
    val content: List<T> = emptyList(),
    val totalElements: Long = 0,
)

/**
 * [AegisClient] over HTTP, built on Spring's [RestClient].
 *
 * Every call is bounded by the connect and read timeouts of [AegisHttpSettings] and
 * every HTTP error is translated into the matching [AegisClientException], so callers
 * never see Spring's HTTP exceptions and never receive a partial payload.
 *
 * The client takes a [RestClient.Builder] rather than creating one, so the host
 * application can supply an instrumented builder (for example Spring Boot's, which
 * turns each call into an observed HTTP client exchange).
 */
class RestAegisClient private constructor(private val rest: RestClient) : AegisClient {

    constructor(
        builder: RestClient.Builder,
        settings: AegisHttpSettings,
    ) : this(
        builder
            .baseUrl(settings.baseUrl.trimEnd('/'))
            .requestFactory(requestFactory(settings))
            .configureMessageConverters { converters -> converters.withJsonConverter(JacksonJsonHttpMessageConverter(JSON)) }
            .defaultRequest { it.accept(MediaType.APPLICATION_JSON) }
            .build(),
    )

    override fun checkTransaction(request: TransactionCheckRequest): TransactionDecision = execute("POST $CHECK_PATH") {
        rest.post()
            .uri(CHECK_PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .body(request)
            .retrieve()
            .onStatus({ status -> status.isError }) { _, response ->
                throw translate(response, "transaction", AegisClientException.DuplicateTransaction(request.transactionId))
            }
            .body(TransactionDecision::class.java)
    }

    override fun getDecision(decisionId: Long): AuditEntry = execute("GET $DECISION_PATH") {
        rest.get()
            .uri(DECISION_PATH, decisionId)
            .retrieve()
            .onStatus({ status -> status.isError }) { _, response -> throw translate(response, "decision $decisionId") }
            .body(AuditEntry::class.java)
    }

    override fun findDecisionByTransactionId(transactionId: String): AuditEntry? {
        // The page itself is required; an empty page is a valid answer and yields null.
        val page: PageResponse<AuditEntry> = execute("GET $SEARCH_PATH") {
            rest.get()
                .uri { builder ->
                    builder.path(SEARCH_PATH)
                        .queryParam("transactionId", transactionId)
                        .queryParam("size", 1)
                        .build()
                }
                .retrieve()
                .onStatus({ status -> status.isError }) { _, response -> throw translate(response, "audit search") }
                .body(object : ParameterizedTypeReference<PageResponse<AuditEntry>>() {})
        }
        return page.content.firstOrNull()
    }

    override fun getAccountActivity(accountId: String, hours: Int): AccountActivity = execute("GET $ACTIVITY_PATH") {
        rest.get()
            .uri { builder ->
                builder.path(ACTIVITY_PATH)
                    .queryParam("hours", hours)
                    .build(accountId)
            }
            .retrieve()
            .onStatus({ status -> status.isError }) { _, response -> throw translate(response, "account '$accountId'") }
            .body(AccountActivity::class.java)
    }

    override fun listRules(): List<RuleInfo> = execute("GET $RULES_PATH") {
        rest.get()
            .uri(RULES_PATH)
            .retrieve()
            .onStatus({ status -> status.isError }) { _, response -> throw translate(response, "rule inventory") }
            .body(object : ParameterizedTypeReference<List<RuleInfo>>() {})
    }

    override fun getRule(name: String): RuleInfo = execute("GET $RULE_PATH") {
        rest.get()
            .uri(RULE_PATH, name)
            .retrieve()
            .onStatus({ status -> status.isError }) { _, response -> throw translate(response, "rule '$name'") }
            .body(RuleInfo::class.java)
    }

    override fun flagForReview(request: FlagDecisionRequest): FlagDecisionResult = execute("POST $FLAG_PATH") {
        rest.post()
            .uri(FLAG_PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .body(request)
            .retrieve()
            .onStatus({ status -> status.isError }) { _, response ->
                throw translate(response, "decision ${request.decisionId}")
            }
            .body(FlagDecisionResult::class.java)
    }

    /**
     * Turns an error response into the typed exception. The payload is read on a
     * best-effort basis: an unreadable body degrades to a generic message, never to
     * a failure of the translation itself.
     */
    private fun translate(
        response: ClientHttpResponse,
        subject: String,
        conflict: AegisClientException? = null,
    ): AegisClientException {
        val status = runCatching { response.statusCode.value() }.getOrDefault(0)
        val payload = runCatching {
            JSON.readValue(response.body.readAllBytes().decodeToString(), AegisErrorPayload::class.java)
        }.getOrNull()

        return when {
            status == 409 && conflict != null -> conflict
            status == 422 -> AegisClientException.ValidationRejected(
                payload?.violations.orEmpty().ifEmpty { listOf(payload?.message ?: "the request is invalid") },
            )
            status == 404 -> AegisClientException.NotFound(subject)
            status == 429 -> AegisClientException.RateLimited(response.headers.retryAfter())
            status >= 500 -> AegisClientException.UpstreamFailed(status)
            else -> AegisClientException.UpstreamRejected(status, payload?.message ?: payload?.error ?: "HTTP $status")
        }
    }

    private fun HttpHeaders.retryAfter(): Duration? =
        this[HttpHeaders.RETRY_AFTER]?.firstOrNull()?.trim()?.toLongOrNull()?.let { Duration.ofSeconds(maxOf(it, 0)) }

    private inline fun <T : Any> execute(what: String, call: () -> T?): T =
        try {
            call() ?: throw AegisClientException.ProtocolError("empty body from $what")
        } catch (e: AegisClientException) {
            throw e
        } catch (e: RestClientException) {
            throw when (e) {
                is ResourceAccessException -> AegisClientException.Unavailable(e.cause ?: e)
                else -> AegisClientException.ProtocolError(e.message ?: e.javaClass.simpleName, e)
            }
        }

    private companion object {
        const val CHECK_PATH = "/api/v1/transactions/check"
        const val DECISION_PATH = "/api/v1/audit/{id}"
        const val SEARCH_PATH = "/api/v1/audit/search"
        const val ACTIVITY_PATH = "/api/v1/audit/stats/account/{accountId}"
        const val RULES_PATH = "/api/v1/rules"
        const val RULE_PATH = "/api/v1/rules/{name}"
        const val FLAG_PATH = "/api/v1/cases/from-decision"

        /** Dedicated mapper: the wire format is fixed by Aegis, not by the host application. */
        val JSON: JsonMapper = JsonMapper.builder().findAndAddModules().build()

        fun requestFactory(settings: AegisHttpSettings) = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(settings.connectTimeout)
            setReadTimeout(settings.readTimeout)
        }
    }
}
