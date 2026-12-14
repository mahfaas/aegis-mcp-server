package io.github.mahfaas.aegismcp.tools

import io.github.mahfaas.aegismcp.privacy.PiiMasker

/** One rule that fired for a decision, with the engine's explanation. */
data class TriggeredRule(
    /** Name of the rule, as the engine reports it. */
    val rule: String,
    /** Why the rule fired, with the values it compared at the time of the decision. Personal data is masked. */
    val explanation: String,
    /** What the rule does in general, from the rule inventory; absent when the inventory could not be read. */
    val description: String? = null,
)

/** Reads the reason strings of the engine, which are formatted as `[RULE_NAME] explanation`. */
object Reasons {

    private val PATTERN = Regex("""^\[([A-Z_]+)]\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)

    /** Splits one reason string into rule name and explanation; an unformatted string is kept as the explanation. */
    fun parse(reason: String, knownSecrets: Collection<String> = emptyList()): TriggeredRule {
        val match = PATTERN.matchEntire(reason.trim())
        return if (match == null) {
            TriggeredRule(rule = "", explanation = PiiMasker.maskText(reason, knownSecrets))
        } else {
            TriggeredRule(rule = match.groupValues[1], explanation = PiiMasker.maskText(match.groupValues[2], knownSecrets))
        }
    }

    /** Parses every reason of a decision, in the order the engine listed them. */
    fun parseAll(reasons: List<String>, knownSecrets: Collection<String> = emptyList()): List<TriggeredRule> =
        reasons.map { parse(it, knownSecrets) }
}
