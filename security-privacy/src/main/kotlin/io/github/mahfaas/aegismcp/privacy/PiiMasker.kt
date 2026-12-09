package io.github.mahfaas.aegismcp.privacy

/**
 * Deterministic, one-way masking of the personal data that flows through the server.
 *
 * Masked values are meant for tool responses, the audit log and log lines. The Aegis
 * engine always receives the original values; nothing here is reversible, because
 * a mask keeps only a short tail or prefix of the input and never encodes the rest.
 */
object PiiMasker {

    private const val MASK_CHAR = '*'
    private const val VISIBLE_TAIL = 4
    private const val VISIBLE_HEAD = 2
    private const val IPV6_VISIBLE_GROUPS = 3
    private const val EMAIL_VISIBLE_LOCAL = 2
    private const val BIN_LENGTH = 6
    private const val PAN_MIN_LENGTH = 13
    private const val PAN_MAX_LENGTH = 19

    private val emailPattern =
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}""")

    /** Dotted quad that is not glued to a word character, a hyphen or another dotted number. */
    private val ipv4Pattern =
        Regex("""(?<![\w.\-])((?:\d{1,3}\.){3}\d{1,3})(?!\.?\d)(?![A-Za-z_\-])""")

    /** Run of digits with optional single spaces or hyphens between groups. */
    private val digitRunPattern =
        Regex("""(?<![\w.\-])((?:\d[ -]?)*\d)(?!\.?\d)(?![A-Za-z_])""")

    /**
     * Keeps the last four characters, e.g. `ACC-998877` becomes `****8877`. An id too short
     * to leave at least four characters hidden becomes a fixed `****`, so its length is
     * not revealed either.
     */
    fun maskAccountId(accountId: String): String = tailMask(accountId.trim())

    /**
     * Keeps the first two digits of a card BIN, e.g. `411111` becomes `41****`. The BIN is
     * not a full card number, but it identifies the issuing institution together with the
     * account, so it is treated as personal data.
     */
    fun maskCardBin(cardBin: String): String {
        val value = cardBin.trim()
        if (value.length <= VISIBLE_HEAD) return MASK_CHAR.toString().repeat(value.length)
        return value.take(VISIBLE_HEAD) + MASK_CHAR.toString().repeat(value.length - VISIBLE_HEAD)
    }

    /**
     * Keeps the network part of an address: the first three octets of an IPv4 address
     * (`203.0.113.10` becomes `203.0.113.*`) or the first three groups of an IPv6 address.
     * Anything that does not parse becomes a single asterisk.
     */
    fun maskIp(ip: String): String {
        val value = ip.trim()
        if (value.isEmpty()) return value
        if (value.contains(':')) {
            val groups = value.split(':').filter(String::isNotEmpty).take(IPV6_VISIBLE_GROUPS)
            return groups.joinToString(":") + ":$MASK_CHAR"
        }
        val octets = value.split('.')
        if (octets.size == 4 && octets.all(::isOctet)) {
            return octets.take(3).joinToString(".") + ".$MASK_CHAR"
        }
        return MASK_CHAR.toString()
    }

    /** Keeps the first two characters of the local part, e.g. `john@example.com` becomes `jo***@example.com`. */
    fun maskEmail(email: String): String {
        val value = email.trim()
        val at = value.lastIndexOf('@')
        if (at <= 0 || at == value.length - 1) return "$MASK_CHAR$MASK_CHAR$MASK_CHAR"
        val visible = if (at > EMAIL_VISIBLE_LOCAL) value.take(EMAIL_VISIBLE_LOCAL) else ""
        return visible + "$MASK_CHAR$MASK_CHAR$MASK_CHAR" + value.substring(at)
    }

    /**
     * Masks personal data inside free text, such as the rule reasons produced by Aegis,
     * which mention the account id verbatim.
     *
     * Order matters: [knownSecrets] are replaced first, then email addresses, then card
     * numbers, then IPv4 addresses. Card numbers are accepted only when the Luhn check
     * passes, so long numeric runs that are not PANs (epoch timestamps, transaction ids)
     * are left alone in all but one case out of ten.
     *
     * @param knownSecrets identifiers that belong to the current request (account id, card
     *   BIN) and must not survive anywhere in the text, whatever the surrounding format
     */
    fun maskText(text: String, knownSecrets: Collection<String> = emptySet()): String {
        var result = text
        for (secret in knownSecrets.map(String::trim).filter(String::isNotEmpty).distinct()) {
            val replacement = when {
                secret.contains('@') -> maskEmail(secret)
                secret.length == BIN_LENGTH && secret.all(Char::isDigit) -> maskCardBin(secret)
                secret.length in PAN_MIN_LENGTH..PAN_MAX_LENGTH && secret.all(Char::isDigit) -> panMask(secret)
                else -> tailMask(secret)
            }
            result = Regex(Regex.escape(secret), RegexOption.IGNORE_CASE).replace(result) { replacement }
        }
        result = emailPattern.replace(result) { maskEmail(it.value) }
        result = digitRunPattern.replace(result) { match ->
            val digits = match.groupValues[1].filter(Char::isDigit)
            if (digits.length in PAN_MIN_LENGTH..PAN_MAX_LENGTH && luhnValid(digits)) panMask(digits) else match.value
        }
        result = ipv4Pattern.replace(result) { match ->
            val candidate = match.groupValues[1]
            if (candidate.split('.').all(::isOctet)) maskIp(candidate) else match.value
        }
        return result
    }

    private fun tailMask(value: String): String {
        if (value.isEmpty()) return value
        if (value.length < 2 * VISIBLE_TAIL) return MASK_CHAR.toString().repeat(VISIBLE_TAIL)
        return MASK_CHAR.toString().repeat(VISIBLE_TAIL) + value.takeLast(VISIBLE_TAIL)
    }

    private fun panMask(digits: String): String =
        MASK_CHAR.toString().repeat(digits.length - VISIBLE_TAIL) + digits.takeLast(VISIBLE_TAIL)

    private fun isOctet(octet: String): Boolean =
        octet.isNotEmpty() && octet.length <= 3 && octet.all(Char::isDigit) && octet.toInt() <= 255

    private fun luhnValid(digits: String): Boolean {
        var sum = 0
        var double = false
        for (index in digits.length - 1 downTo 0) {
            var digit = digits[index] - '0'
            if (double) {
                digit *= 2
                if (digit > 9) digit -= 9
            }
            sum += digit
            double = !double
        }
        return sum % 10 == 0
    }
}
