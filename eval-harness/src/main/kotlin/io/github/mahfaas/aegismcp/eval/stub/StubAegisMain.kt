package io.github.mahfaas.aegismcp.eval.stub

/**
 * Runs the stand-in for the Aegis REST API on its own, so that the MCP server can be
 * tried or demonstrated without the engine: `./gradlew :eval-harness:stubAegis`.
 *
 * The first argument is the port, 8080 by default, which is where the server expects Aegis.
 * The process runs until it is stopped.
 */
fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: 8080
    val stub = StubAegis.start(port)
    Runtime.getRuntime().addShutdownHook(Thread { stub.stop() })
    println("Stub Aegis listening on ${stub.baseUrl} (answers are fixed; the endpoints are those of the Aegis REST API)")
    Thread.currentThread().join()
}
