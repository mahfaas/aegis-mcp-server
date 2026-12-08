package io.github.mahfaas.aegismcp.tools

import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Connectivity tools: a cheap way for an MCP client or a smoke test to verify
 * that the server is up without touching the Aegis engine.
 */
@Component
class SystemTools {

    @McpTool(
        name = "ping",
        description = "Check that the Aegis MCP server is reachable. Returns the server name and time. " +
            "Safe to call at any time.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false,
        ),
        generateOutputSchema = true,
    )
    fun ping(): PingResult = PingResult(
        pong = true,
        serverName = "aegis-mcp-server",
        serverTime = Instant.now().toString(),
    )
}

data class PingResult(
    val pong: Boolean,
    val serverName: String,
    val serverTime: String,
)
