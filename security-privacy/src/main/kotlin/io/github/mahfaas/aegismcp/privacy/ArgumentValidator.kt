package io.github.mahfaas.aegismcp.privacy

import jakarta.validation.Validation
import jakarta.validation.Validator
import org.hibernate.validator.HibernateValidatorConfiguration
import java.util.Locale

/** One rejected argument. */
data class Violation(
    val field: String,
    val message: String,
)

/** Outcome of checking one set of arguments against its constraints. */
data class ValidationResult(val violations: List<Violation>) {

    val isValid: Boolean
        get() = violations.isEmpty()

    /** One line that names every rejected argument, in a form a caller can act on. */
    fun summary(): String = violations.joinToString("; ") { "${it.field}: ${it.message}" }

    companion object {
        val VALID = ValidationResult(emptyList())
    }
}

/**
 * Checks tool arguments against the Bean Validation constraints declared on their type
 * and turns the outcome into a stable, caller-readable form.
 *
 * Validation is the first step of every tool call: an argument that fails here never
 * reaches the upstream and is never written anywhere in its raw form.
 *
 * Build it with [withEnglishMessages]: the default messages of the constraints follow
 * the JVM's default locale, and an answer returned to an LLM agent, or a record written
 * to the audit log, must not depend on where the server happens to run. The order of
 * the reported violations is deterministic as well.
 */
class ArgumentValidator(private val validator: Validator) {

    fun <T : Any> validate(arguments: T): ValidationResult = ValidationResult(
        validator.validate(arguments)
            .sortedWith(compareBy({ it.propertyPath.toString() }, { it.message }))
            .map { Violation(it.propertyPath.toString(), it.message ?: "is invalid") },
    )

    companion object {
        fun withEnglishMessages(): ArgumentValidator {
            val configuration = Validation.byDefaultProvider().configure() as HibernateValidatorConfiguration
            configuration.defaultLocale(Locale.ENGLISH)
            return ArgumentValidator(configuration.buildValidatorFactory().validator)
        }
    }
}
