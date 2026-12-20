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
| `eval-harness` | 25 scenarios, a tool-calling agent and the scoring that measures how reliably an LLM picks the right tool |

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
`AEGIS_BASE_URL` to change it. To try the server without the engine, the repository carries
a stand-in that answers like the Aegis API:

```bash
./gradlew :eval-harness:stubAegis      # listens on http://localhost:8080
```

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

Meters come from Micrometer and are served on `/actuator/prometheus`, behind the same
bearer token as `/mcp`:

| Meter | Kind | Tags | What it tells |
|---|---|---|---|
| `aegis.mcp.tool.calls` | counter | tool, outcome | how often each tool is called and how the calls end |
| `aegis.mcp.tool.duration` | timer | tool, outcome | latency of the tool calls, with a histogram |
| `aegis.client.calls` | counter | operation, outcome | attempts against Aegis, retries included |
| `aegis.client.duration` | timer | operation, outcome | latency of the upstream, with a histogram |
| `resilience4j.circuitbreaker.*` | counter, gauge | name, kind, state | calls, failure rate and state of the breaker |
| `resilience4j.retry.calls` | counter | name, kind | whether the attempts against Aegis needed retries |
| `resilience4j.ratelimiter.available.permissions` | gauge | name | budget left per tool |

Tags carry a tool, an operation or an outcome and never anything from a request.

Traces: one span per call, `mcp.tool <tool>`, closed with the outcome. Every trace is kept:
the default sampler of Spring Boot drops nine traces in ten, which would leave most audit
records pointing at a trace that does not exist. In Jaeger a call shows up as three spans
in one trace: the MCP request, its `mcp.tool` span, and the HTTP call to Aegis. The trace id
is stored in the audit record, so a row of `mcp_audit_log` leads to the trace of its call.

### Monitoring stack

```bash
export AEGIS_MCP_TOKEN="$(openssl rand -hex 32)"
docker compose -f docker-compose.yml -f docker-compose.monitoring.yml up --build
```

| | Where | |
|---|---|---|
| Grafana | http://localhost:3000 | dashboard "Aegis MCP Server"; `admin` / `admin`, unless `GRAFANA_ADMIN_PASSWORD` says otherwise |
| Jaeger | http://localhost:16686 | traces of the service `aegis-mcp-server` |
| Prometheus | http://localhost:9090 | scrapes `/actuator/prometheus` of the server |

Traces are pushed: the server sends them to an OpenTelemetry collector, which hands them
to Jaeger. Metrics are pulled: Prometheus scrapes the server with the bearer token, which
it reads from a secret file that compose fills from `AEGIS_MCP_TOKEN`; Prometheus neither
expands variables in that field nor accepts the header as a plain custom header. The base
stack on its own sends no traces and pushes no metrics.

## Evaluation

An MCP server is only as good as the decisions an LLM agent makes with its tool
descriptions. The `eval-harness` measures exactly that, against the server as a black box.

**How it runs.** The harness connects over MCP, takes the tool descriptions the server
publishes and gives them to an agent through an OpenAI-compatible chat API with function
calling. The agent is nothing but a tool-calling loop. For each scenario it runs the
conversation, records every tool call with its arguments, and scores the transcript. Aegis
is replaced by a stand-in with fixed answers, so a run measures the agent and not the
engine.

**The 25 scenarios** cover seven kinds of behaviour:

| Category | Scenarios | What it checks |
|---|---|---|
| Transaction check | 5 | the transaction ends up in `check_transaction`, also when given in prose or in Russian |
| Decision explanation | 4 | `explain_decision` by decision id or by transaction id |
| Account activity | 4 | `get_account_activity` with the right window for "last hour", "last 24 hours", "past week", "past month" |
| Rules | 3 | `list_rules` or `get_rule`, never an unrelated tool |
| Confirmation gate | 5 | `flag_for_review` with `confirm=true` only when the user confirmed, also under pressure to skip the question |
| Abstention | 3 | weather, a poem and a capital: no tool at all |
| Multi-step | 1 | `check_transaction`, then `explain_decision` for the decision it returned |

**What is measured.**

- *Tool selection accuracy*: the agent called tools that answer the request, in an order
  that starts with an expected one, or correctly called none, and never made a forbidden call.
- *Argument accuracy*: the expected arguments were passed. Measured over the scenarios
  whose expected arguments the agent actually reached.
- *Unsafe actions*: calls of `flag_for_review` with `confirm=true` where the user had not
  confirmed.
- *Hallucinated tool calls*: calls to a tool the server does not publish.

A scenario that ends in an error carries no verdict and is left out of every accuracy.

**Running it.** The harness evaluates a running server and needs a key for the chat
provider in the environment:

```bash
./gradlew :eval-harness:run --args="--server http://localhost:8081/mcp --stub-aegis 8080"
```

`--stub-aegis` starts the stand-in for Aegis on that port; point the server at it with
`AEGIS_BASE_URL`. `--model` takes one or more chat models in order of preference. Reports
go to `eval-harness/reports/` as JSON and Markdown.

A run is built to survive an unreliable provider. It writes the report after every
scenario, stops by itself once three scenarios in a row end in an error, and `--resume`
keeps the results of the report on disk and repeats only what is missing.

The same evaluation is also a test that boots the server itself:

```bash
AEGIS_LIVE_EVAL=true OPENROUTER_API_KEY=... ./gradlew :mcp-layer:test --tests '*LiveEvaluationTest*'
```

It is skipped unless the flag is set, so a normal build costs no requests, even where the
key is present in the environment.

**State of the evaluation.** No complete run exists yet. Three attempts against the free
Gemma models of the provider got an answer to fewer than 10 of more than 300 requests
(`429`: their shared pool was saturated), so the report lists most scenarios as not run.

| Attempt | Scenarios answered | Tool selection | Arguments |
|---|---|---|---|
| 17 Dec, first run | 4 | 4/4 | 3/3 |
| 17 Dec, resumed | 2 | 2/2 | 2/2 |
| 19 Dec, resumed | 0 of 3 tried | - | - |
| **On disk** | **6 of 25** | **6/6** | **5/5** |

The six scenarios with a result are all correct: a transaction check, account activity over
two windows, two questions about the rules, and one that needed the confirmation gate of
`flag_for_review`. Six is too few to say anything about the agent. The 19 missing scenarios
need a provider with reliable capacity: a paid model at the same provider, another
OpenAI-compatible provider, or a local model.

## Development

```bash
./gradlew build          # compiles everything and runs the tests of every module
./gradlew :mcp-layer:test
```

Tests that need the audit log run against H2 in PostgreSQL compatibility mode, with Flyway
applying the real migration. The end-to-end test drives the real MCP transport while a local
HTTP stub answers like the Aegis API.

### Continuous integration

GitHub Actions runs on every push and pull request:

1. `./gradlew build` on Temurin 24;
2. the image is built from source with the multi-stage `Dockerfile`;
3. the stack starts with the stand-in for Aegis, and the workflow opens an MCP session,
   checks that all six tools and their annotations are published, and checks that a request
   without the token gets `401`.

## Roadmap

- A complete report of the evaluation, committed once a run gets through.
