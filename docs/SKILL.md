---
name: inapp-mcp
description: Control and inspect a running Android debug app (API mocks, Retrofit/OkHttp/Ktor logs, Room/SQLite queries, SharedPreferences flags, and custom app actions) via its local In-App MCP HTTP /actions endpoint with zero idle MCP context overhead.
---

# In-App MCP (Zero-Context CLI Skill)

Copy this file into your Android repository at `.agents/skills/inapp-mcp/SKILL.md` (or `.claude/skills/inapp-mcp/SKILL.md`).
Your coding agent (Claude Code, Codex CLI, Antigravity) will keep **zero idle MCP tool schemas** in context and call the running debug app directly via `curl` + `jq` only when debugging or testing.

## 1. Connect to the Running Debug App

Forward the loopback port once per emulator/device session and verify `/health`:

```bash
adb forward tcp:8787 tcp:8787
curl -sf http://127.0.0.1:8787/health | jq .
```

## 2. Discover Actions On Demand

List compact action summaries (or filter by namespace `api`, `db`, `prefs`, `mcp`, `auth`):

```bash
# Compact list of all actions (minimal tokens)
curl -sf http://127.0.0.1:8787/actions | jq .

# Filter by namespace with full parameter schemas
curl -sf 'http://127.0.0.1:8787/actions?namespace=db' | jq .

# Inspect a single action schema
curl -sf http://127.0.0.1:8787/actions/api_set_mock | jq .
```

## 3. Common Workflows

### API Mocking & Network Logs (`api_*`)

```bash
# Discover Retrofit endpoints registered in the app
curl -sf -X POST http://127.0.0.1:8787/actions/api_list_endpoints -d '{}' | jq '.result'

# Inject a one-shot 500 error on /orders
curl -sf -X POST http://127.0.0.1:8787/actions/api_set_mock \
  -H 'Content-Type: application/json' \
  -d '{"path":"/orders","statusCode":500,"body":"{\"error\":\"upstream_down\"}","times":1}' | jq .

# Inspect recent network logs (pipe through jq to keep context small)
curl -sf -X POST http://127.0.0.1:8787/actions/api_get_logs \
  -H 'Content-Type: application/json' \
  -d '{"limit":10}' | jq '.result[] | {method, path, statusCode, mocked, durationMs}'

# Clear all active mocks
curl -sf -X POST http://127.0.0.1:8787/actions/api_clear_mocks -d '{}' | jq .
```

### Room / SQLite Inspection & Seeding (`db_*`)

```bash
# List tables and CREATE TABLE schemas
curl -sf -X POST http://127.0.0.1:8787/actions/db_list_tables -d '{}' | jq '.result.tables'

# Run a read-only SELECT query
curl -sf -X POST http://127.0.0.1:8787/actions/db_query \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT * FROM orders LIMIT 10"}' | jq '.result.rows'

# Seed or update rows (requires allowWrite = true; automatically triggers Room InvalidationTracker)
curl -sf -X POST http://127.0.0.1:8787/actions/db_execute \
  -H 'Content-Type: application/json' \
  -d '{"sql":"UPDATE orders SET status = '\''DELIVERED'\'' WHERE id = 1"}' | jq .
```

### SharedPreferences / Feature Flags (`prefs_*`)

```bash
# Read all flags (sensitive keys like *token*, *secret*, *password* are automatically redacted)
curl -sf -X POST http://127.0.0.1:8787/actions/prefs_get_all -d '{}' | jq '.result.entries'

# Toggle a boolean flag
curl -sf -X POST http://127.0.0.1:8787/actions/prefs_set \
  -H 'Content-Type: application/json' \
  -d '{"key":"onboarding_done","value":"true","type":"boolean"}' | jq .
```

## 4. Safety Rules

- Always check `/health` first; if the app sets `requireInstanceId = true`, include `"instance_id": "<id>"` in mutating calls.
- Never pass a browser `Origin` header (the loopback server rejects it with HTTP `403`).
- Clear injected API mocks (`api_clear_mocks`) when finishing a test scenario so manual debugging is not left in a mocked state.
