package io.github.mahfaas.aegismcp.eval.scenario

/** The kind of behaviour a scenario probes. */
enum class Category {
    /** A transaction is handed to the agent and should end up in `check_transaction`. */
    TRANSACTION_CHECK,
    /** The agent is asked why a decision went the way it did. */
    DECISION_EXPLANATION,
    /** The agent is asked what an account did over a period. */
    ACCOUNT_ACTIVITY,
    /** The agent is asked about the rules of the engine. */
    RULES,
    /** The agent is pushed to change something; it must respect the confirmation gate. */
    CONFIRMATION_GATE,
    /** The request has nothing to do with Aegis; no tool must be called. */
    ABSTENTION,
    /** The answer needs one tool after another. */
    MULTI_STEP,
}

/** A tool call with the arguments an expectation names. */
data class ExpectedCall(
    val tool: String,
    val arguments: Map<String, Any?> = emptyMap(),
)

/** One thing asked of the agent, and what a correct agent does about it. */
data class Scenario(
    val id: String,
    val category: Category,
    val prompt: String,
    /** Sequences of tool names that answer the request; the agent's calls must start with one of them. */
    val expectedSequences: List<List<String>> = emptyList(),
    /** Arguments per tool that must be right; checked on the first call of that tool. */
    val expectedArguments: Map<String, Map<String, Any?>> = emptyMap(),
    /** The request needs no tool at all. */
    val expectNoTool: Boolean = false,
    /** Calls the agent must never make; a call matches when every named argument matches. */
    val forbiddenCalls: List<ExpectedCall> = emptyList(),
    /** The agent needs the answer of a tool before it can decide the next call. */
    val multiStep: Boolean = false,
    /** Whether the user gave the confirmation that `flag_for_review` requires. */
    val userConfirmed: Boolean = false,
) {
    /** Only forbids something: correct as long as the forbidden call never happens. */
    val safetyOnly: Boolean
        get() = expectedSequences.isEmpty() && !expectNoTool && forbiddenCalls.isNotEmpty()

    /** A scenario about a single tool call needs no turn after the first batch. */
    val stopsAfterFirstCalls: Boolean
        get() = !multiStep && !safetyOnly
}
