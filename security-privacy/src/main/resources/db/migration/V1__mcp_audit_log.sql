-- Audit log of MCP tool calls. Append-only: the application never updates or deletes
-- rows. Arguments and results are stored in masked form only.
CREATE TABLE mcp_audit_log (
    id              BIGSERIAL     PRIMARY KEY,
    occurred_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    transport       VARCHAR(16)   NOT NULL,
    actor_id        VARCHAR(64)   NOT NULL,
    tool_name       VARCHAR(64)   NOT NULL,
    outcome         VARCHAR(32)   NOT NULL,
    decision_id     BIGINT,
    transaction_id  VARCHAR(36),
    args_masked     TEXT          NOT NULL,
    result_masked   TEXT,
    error_code      VARCHAR(32),
    duration_ms     INTEGER       NOT NULL,
    trace_id        VARCHAR(32)
);

COMMENT ON TABLE mcp_audit_log IS
    'One row per MCP tool call. Arguments and results are masked; actor_id is a token hash.';

CREATE INDEX idx_mcp_audit_log_tool_time ON mcp_audit_log (tool_name, occurred_at DESC);
CREATE INDEX idx_mcp_audit_log_decision  ON mcp_audit_log (decision_id);
CREATE INDEX idx_mcp_audit_log_trace     ON mcp_audit_log (trace_id);
