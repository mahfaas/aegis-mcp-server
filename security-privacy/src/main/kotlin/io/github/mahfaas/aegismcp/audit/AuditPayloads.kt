package io.github.mahfaas.aegismcp.audit

import tools.jackson.databind.json.JsonMapper

/**
 * Turns values that are already masked into the JSON text stored in the audit log,
 * and keeps the stored payload short enough not to bloat the log.
 */
object AuditPayloads {

    /** Hard cap for a stored payload. */
    const val MAX_LENGTH = 4000

    private const val TRUNCATED_MARKER = "...[truncated]"

    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()

    /** Serialises [value] to JSON, cut to [MAX_LENGTH] characters when it is longer. */
    fun of(value: Any?): String = truncate(json.writeValueAsString(value))

    /** Cuts [text] to [maxLength] characters and marks the result as incomplete. */
    fun truncate(text: String, maxLength: Int = MAX_LENGTH): String {
        require(maxLength > TRUNCATED_MARKER.length) { "maxLength must leave room for the truncation marker" }
        if (text.length <= maxLength) return text
        return text.take(maxLength - TRUNCATED_MARKER.length) + TRUNCATED_MARKER
    }
}
