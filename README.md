# Aegis MCP Server

An MCP (Model Context Protocol) server that lets an LLM agent work with the
[Aegis Fraud-Shield](https://github.com/mahfaas/aegis-fraud-shield) fraud engine: check a
transaction, have a decision explained, review the activity of an account, read the rules,
and send a decision to manual review.

The server is built for agents that act on production data, so every tool call goes through
the same pipeline: rate limit, validation, audit, masking. The only tool that changes
anything in Aegis, `flag_for_review`, does nothing without the explicit confirmation of the
user.

## Tools

| Tool | What it does | Changes Aegis |
|---|---|---|
| `check_transaction` | Submits one transaction to the engine and returns the verdict, the risk score and the rules that fired | yes, it is a real evaluation |
| `explain_decision` | Explains one recorded decision: verdict, rules that fired, why, and a summary in plain words | no |
| `get_account_activity` | Activity of one account over `1h`, `24h`, `7d` or `30d`: verdict counts, decline rate, amounts, top rules, latest decision ids | no |
| `list_rules` | The rules the engine applies, in execution order, with their current parameters | no |
| `get_rule` | One rule by name | no |
| `flag_for_review` | Sends a decision to the manual-review queue; needs `confirm=true` | yes |

Resources: `aegis://rules` and `aegis://decisions/{decisionId}`. Prompt:
`investigate_account`, a fixed workflow from account activity to a recommendation.

A transaction id is evaluated exactly once. Calling `check_transaction` again with the same
id returns the earlier decision with `alreadyEvaluated: true`, which also settles the case
of a call whose first attempt timed out after Aegis had evaluated it.

## How a tool call runs

```
agent -> MCP transport (stdio | Streamable HTTP) -> bearer token -> call pipeline -> Aegis REST API
                                                     |
   1. rate limit      per tool, before anything else
   2. validation      Bean Validation, English messages whatever the locale of the JVM
   3. write-ahead     mutating tools only: the attempt is stored before the tool acts
   4. the call        retry + circuit breaker; failures become answers for the agent
   5. audit           one row per call in mcp_audit_log, arguments masked
```

Every answer is a `CallToolResult` with the JSON payload as text and as structured content,
and `isError` set for every refusal or failure.

## Modules

| Module | Holds |
|---|---|
| `aegis-client` | Typed client of the Aegis REST API, error classification, retry and circuit breaker |
| `security-privacy` | Argument validation, PII masking, the append-only audit log |
| `observability` | Span per tool call, meters, trace id for the audit record |
| `mcp-layer` | The Spring Boot application: tools, resources, prompt, transport hardening |
| `eval-harness` | Reserved for the evaluation of an LLM agent against 25 scenarios (not built yet) |

## Requirements

- JDK 24
- Docker and Docker Compose
- Aegis Fraud-Shield, built from [its repository](https://github.com/mahfaas/aegis-fraud-shield),
  which provides the endpoints this server calls: `POST /api/v1/transactions/check`,
  `GET /api/v1/audit/{id}`, `GET /api/v1/audit/search`, `GET /api/v1/audit/stats/account/{id}`,
  `GET /api/v1/rules`, `GET /api/v1/rules/{name}` and `POST /api/v1/cases/from-decision`.

## Run over HTTP

```bash
export AEGIS_MCP_TOKEN="$(openssl rand -hex 32)"      # required; the server does not run open
docker compose up --build
```

This starts PostgreSQL for the audit log and the server on `http://localhost:8081/mcp`.
Flyway creates the schema on the first start. Every request must carry the token:

```bash
curl -H "Authorization: Bearer $AEGIS_MCP_TOKEN" http://localhost:8081/actuator/health
npx @modelcontextprotocol/inspector --cli http://localhost:8081/mcp \
  --header "Authorization: Bearer $AEGIS_MCP_TOKEN" --transport http --method tools/list
```

Aegis is expected at `http://host.docker.internal:8080` from inside the container; set
`AEGIS_BASE_URL` to change it.

## Run over stdio

The same jar serves stdio. Stdio reserves stdout for the protocol, so in that profile the
server logs to stderr only.

```json
{
  "mcpServers": {
    "aegis": {
      "command": "java",
      "args": ["-jar", "/path/to/aegis-mcp-server.jar", "--spring.profiles.active=stdio"],
      "env": {
        "AEGIS_AUDIT_DB_URL": "jdbc:postgresql://localhost:5432/aegis_mcp",
        "AEGIS_AUDIT_DB_USER": "aegis",
        "AEGIS_AUDIT_DB_PASSWORD": "aegis"
      }
    }
  }
}
```

The audit log is part of the server, so stdio needs the database as well. Callers of the
stdio transport are not authenticated; the audit log records them as `stdio`.

## Configuration

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `aegis.security.token` | `AEGIS_MCP_TOKEN` | none | Bearer token of the HTTP transport; required in the `http` profile |
| `aegis.security.allowed-origins` | `AEGIS_MCP_ALLOWED_ORIGINS` | local origins | Extra origins a browser may call from |
| `aegis.http.base-url` | `AEGIS_BASE_URL` | `http://localhost:8080` | Root of the Aegis API |
| `aegis.http.connect-timeout` | | `500ms` | Budget for the TCP connection |
| `aegis.http.read-timeout` | | `2s` | Budget for the answer |
| `aegis.resilience.*` | | 3 attempts, breaker at 50% of 20 calls | Retry and circuit breaker |
| `aegis.rate-limit.tools.<tool>` | | see below | Calls per period, per tool |
| `aegis.audit.enabled` | | `true` | Off also switches off the mutating tool |
| `spring.datasource.*` | `AEGIS_AUDIT_DB_URL`, `AEGIS_AUDIT_DB_USER`, `AEGIS_AUDIT_DB_PASSWORD` | local database | Audit log database |

Default rate limits per minute: `check_transaction` 20, `flag_for_review` 5, every other
tool 60.

## Resilience

Every operation is idempotent by construction, which is what makes the retry policy safe:
reads have no side effects, a check is keyed by its transaction id, and a flag creates at
most one case per transaction.

- **Retry**: up to 3 attempts with exponential back-off, only while the failure is transient
  (throttling, 5xx, unreachable upstream). A rejected request is never repeated.
- **Circuit breaker**: opens at 50% failures over the last 20 calls, stays open for 5 s,
  then lets 3 trial calls through. Only failures that blame the upstream count; an unknown
  id or an invalid request is ignored by the breaker.
- **Fail fast**: while the breaker is open a call is not retried.

## Privacy and audit

Personal data reaches Aegis, because the engine needs it, but it never reaches the agent or
the audit log in clear:

- account ids keep their last four characters (`ACC-998877` becomes `****8877`);
- card BINs keep their first two digits, IP addresses their network part;
- free text, such as the explanations of the engine or the reason given to
  `flag_for_review`, is searched for emails, card numbers that pass the Luhn check, card
  BINs named as such, IP addresses and every identifier of the same call.

Each call writes one row to `mcp_audit_log`: transport, a SHA-256 of the bearer token instead
of the token, tool, outcome, the decision and transaction it concerns, masked arguments and
result, duration, error code and trace id. The table is append-only. `flag_for_review` writes
its attempt before it acts, and refuses to act when that record cannot be written.

## Observability

- `aegis.mcp.tool.calls` (counter) and `aegis.mcp.tool.duration` (timer), by tool and outcome;
  nothing from the arguments is ever a tag.
- One span per call, `mcp.tool <tool>`, closed with the outcome. Calls to Aegis join the same
  trace. The trace id is stored in the audit record.
- `/actuator/prometheus` and OTLP export through Spring Boot's OpenTelemetry starter.

## Development

```bash
./gradlew build          # compiles everything and runs the tests of every module
./gradlew :mcp-layer:test
```

Tests that need the audit log run against H2 in PostgreSQL compatibility mode, with Flyway
applying the real migration. The end-to-end test drives the real MCP transport while a local
HTTP stub answers like the Aegis API.

## Roadmap

- `eval-harness`: 25 scenarios that measure how reliably an LLM agent picks the right tool
  and extracts the right arguments.
- A monitoring stack in Docker Compose (collector, Prometheus, Grafana).
