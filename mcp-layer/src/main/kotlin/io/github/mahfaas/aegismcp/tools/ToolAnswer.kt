package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.audit.AuditOutcome
import io.github.mahfaas.aegismcp.privacy.PiiMasker.FieldPolicy
import io.modelcontextprotocol.common.McpTransportContext

/**
 * Static description of a tool, shared by the tool method and the call handler:
 * how its arguments are masked and whether it changes anything in Aegis.
 *
 * @property maskingPolicy masking policy per argument name
 * @property mutating      `true` when a successful call changes state in Aegis; such
 *                         tools record their attempt before they act
 * @property limitedMessage answer given when the tool's rate limit is reached
 * @property validationHint extra guidance appended to a validation failure
 */
class ToolDescriptor<T : Any>(
    val name: String,
    val maskingPolicy: Map<String, FieldPolicy>,
    val mutating: Boolean = false,
    val limitedMessage: String = "This tool was called more often than its limit allows. Wait a few seconds and try again.",
    val validationHint: String? = null,
    /**
     * Identifiers that belong to the call without being among its arguments, such as the
     * account of the decision a tool acts on. Resolved after validation and before
     * anything is recorded or executed; the identifiers are masked everywhere the call is.
     */
    val relatedSecrets: ((T) -> List<String>)? = null,
    /**
     * Last check before a mutating tool records its attempt and acts. Returns the
     * refusal that ends the call, or `null` when the call may proceed. The confirmation
     * of the user is checked here, so that an unconfirmed call leaves no attempt behind.
     */
    val guard: ((T) -> ToolAnswer.Refused?)? = null,
)

/** What a tool hands back to the call handler. */
sealed interface ToolAnswer {

    /**
     * The tool answered with data.
     *
     * @property payload JSON-serialisable answer; it must already be built from masked values
     * @property decisionId     Aegis decision the answer is about, when there is one
     * @property transactionId  idempotency key of the transaction the answer is about, when there is one
     */
    data class Ok(
        val payload: Any,
        val decisionId: Long? = null,
        val transactionId: String? = null,
    ) : ToolAnswer

    /**
     * The tool refused to do what was asked, without touching Aegis or after Aegis
     * refused it. Returned as an error to the agent.
     *
     * @property outcome audit outcome that describes the refusal
     * @property code    stable error code shown to the agent
     * @property message what went wrong, in words the agent can relay
     * @property hint    what the agent should do next
     */
    data class Refused(
        val outcome: AuditOutcome,
        val code: String,
        val message: String,
        val hint: String? = null,
        val decisionId: Long? = null,
        val transactionId: String? = null,
    ) : ToolAnswer
}

/** Where a tool call came from and who made it. */
data class CallContext(
    /** Transport the call arrived on: `stdio` or `http`. */
    val transport: String,
    /** Hash of the caller's bearer token, or a fixed marker for the stdio transport. */
    val actorId: String,
) {
    companion object {
        /** Key under which the HTTP transport publishes its name. */
        const val TRANSPORT_KEY = "aegis.transport"

        /** Key under which the HTTP transport publishes the hash of the bearer token. */
        const val ACTOR_KEY = "aegis.actorId"

        /** The stdio transport has no caller to authenticate: local process, fixed identity. */
        val STDIO = CallContext(transport = "stdio", actorId = "stdio")

        /** The transport context an HTTP call receives: the name of the transport and the fingerprint of the caller. */
        fun transportContext(transport: String, actorId: String): McpTransportContext =
            McpTransportContext.create(mapOf(TRANSPORT_KEY to transport, ACTOR_KEY to actorId))

        /**
         * Reads the call context out of the MCP transport context. The stdio transport
         * carries no context at all, so an empty context means a local call.
         */
        fun of(context: McpTransportContext): CallContext {
            val transport = runCatching { context.get(TRANSPORT_KEY) }.getOrNull() as? String ?: return STDIO
            val actorId = runCatching { context.get(ACTOR_KEY) }.getOrNull() as? String ?: "unknown"
            return CallContext(transport, actorId)
        }
    }
}
