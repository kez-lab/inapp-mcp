---
name: inapp-mcp
description: Control and inspect a running Android debug app (API mocks, Retrofit/OkHttp/Ktor logs, Room/SQLite queries, SharedPreferences & DataStore flags, and custom app actions) via its local In-App MCP HTTP /actions endpoint with zero idle MCP context overhead.
---

# In-App MCP (Zero-Context CLI Skill)

Copy this file into your Android repository at `.agents/skills/inapp-mcp/SKILL.md` (or `.claude/skills/inapp-mcp/SKILL.md`).
Your coding agent (Claude Code, Codex CLI, Antigravity) will keep **zero idle MCP tool schemas** in context and call the running debug app directly via `curl` + `jq` only when debugging or testing.

## 1. Connect to the Running Debug App

Run `adb devices` first. When more than one device is present, select the intended serial explicitly. Use a separate shell for each target. Replace the example serial with the selected device.

```bash
serial=emulator-5554
port=$(adb -s "$serial" forward --no-rebind tcp:0 tcp:8787) || exit 1
base="http://127.0.0.1:$port"
curl -sf "$base/health" | jq '{serverName, instanceId, port}'
```

Verify the app name and instance ID before sending actions. Keep each serial, URL and ID together. On restart, check the new ID before resuming. Never broadcast mutations. When finished, check `adb forward --list` and remove only your own mapping with `adb -s "$serial" forward --remove "tcp:$port"`.

In an InApp MCP checkout, `python3 scripts/mcp_devices.py list` discovers emulators and `python3 scripts/mcp_devices.py connect emulator-5554 emulator-5556` holds separate MCP URLs until Ctrl+C.

## 2. Discover Actions On Demand

List compact action summaries (or filter by namespace `api`, `db`, `prefs`, `datastore`, `state`, `mcp`, `auth`):

```bash
# Compact list of all actions (minimal tokens)
curl -sf "$base/actions" | jq .

# Filter by namespace with full parameter schemas
curl -sf "$base/actions?namespace=db" | jq .

# Inspect a single action schema
curl -sf "$base/actions/api_set_mock" | jq .
```

## 3. Common Workflows

### API Mocking & Network Logs (`api_*`)

```bash
# Discover Retrofit endpoints registered in the app
curl -sf -X POST "$base/actions/api_list_endpoints" -d '{}' | jq '.result'

# Inject a one-shot 500 error on /orders
curl -sf -X POST "$base/actions/api_set_mock" \
  -H 'Content-Type: application/json' \
  -d '{"path":"/orders","statusCode":500,"body":"{\"error\":\"upstream_down\"}","times":1}' | jq .

# Inspect recent network logs (pipe through jq to keep context small)
curl -sf -X POST "$base/actions/api_get_logs" \
  -H 'Content-Type: application/json' \
  -d '{"limit":10}' | jq '.result[] | {method, path, statusCode, mocked, durationMs}'

# Clear all active mocks (also cancels matching held responses and returns counts)
curl -sf -X POST "$base/actions/api_clear_mocks" -d '{}' | jq .
```

### Hold & Release Mock Responses (`api_*`)

Hold a matched mock response until explicitly released, so another request can observe a session expiry first:

```bash
# 1. Capture A as a one-shot held response (times defaults to 1, timeoutMs to 30000; 1..60000)
curl -sf -X POST "$base/actions/api_set_mock" \
  -H 'Content-Type: application/json' \
  -d '{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"times":1,"timeoutMs":30000}' | jq .

# 2. Start request A in the app, then poll until the hold appears (path is masked)
curl -sf -X POST "$base/actions/api_list_held" -d '{}' | jq '.result'

# 3. Only after A is captured, register B on the same path (e.g. one-shot 401)
curl -sf -X POST "$base/actions/api_set_mock" \
  -H 'Content-Type: application/json' \
  -d '{"method":"GET","path":"/api/v1/orders","statusCode":401,"times":1}' | jq .

# 4. Release A (omitted fields keep captured values; validation errors keep it held)
curl -sf -X POST "$base/actions/api_release_held" \
  -H 'Content-Type: application/json' \
  -d '{"holdId":"<holdId>","statusCode":200,"body":"{\"id\":\"OLD-42\"}"}' | jq .
```

- `delayMs > 0` cannot be combined with `hold=true`.
- One concurrent hold per server. A second hold fails explicitly without consuming its rule.
- Keep client per-host concurrency above 1 (OkHttp default is 5) and check call timeouts so request B can start while A is held; `timeoutMs` is an upper bound.
- Timeout, clear, server stop, or client cancellation ends the hold with an error and never delivers the mock response or hits the real server.
- Always clean up with `api_clear_mocks`; it cancels held entries and reports `clearedRules` / `cancelledHolds`.

### Room / SQLite Inspection & Seeding (`db_*`)

```bash
# List tables and CREATE TABLE schemas
curl -sf -X POST "$base/actions/db_list_tables" -d '{}' | jq '.result.tables'

# Run a read-only SELECT query
curl -sf -X POST "$base/actions/db_query" \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT * FROM orders LIMIT 10"}' | jq '.result.rows'

# Seed or update rows (requires allowWrite = true; automatically triggers Room InvalidationTracker)
curl -sf -X POST "$base/actions/db_execute" \
  -H 'Content-Type: application/json' \
  -d '{"sql":"UPDATE orders SET status = '\''DELIVERED'\'' WHERE id = 1"}' | jq .
```

### SharedPreferences / Feature Flags (`prefs_*`)

```bash
# Read all flags (sensitive keys like *token*, *secret*, *password* are automatically redacted)
curl -sf -X POST "$base/actions/prefs_get_all" -d '{}' | jq '.result.entries'

# Toggle a boolean flag
curl -sf -X POST "$base/actions/prefs_set" \
  -H 'Content-Type: application/json' \
  -d '{"key":"onboarding_done","value":"true","type":"boolean"}' | jq .
```

### AndroidX DataStore (`datastore_*`)

```bash
# List registered Preferences / Typed DataStores
curl -sf -X POST "$base/actions/datastore_list_stores" -d '{}' | jq '.result'

# Read all entries (sensitive keys like *token*, *secret*, *password* are automatically redacted)
curl -sf -X POST "$base/actions/datastore_get_all" -d '{}' | jq '.result.entries'

# Write a typed value (string, int, long, float, double, boolean, stringSet, byteArray)
# Updates emit immediately to active DataStore Flow / Compose collectors
curl -sf -X POST "$base/actions/datastore_set" \
  -H 'Content-Type: application/json' \
  -d '{"key":"dark_mode","value":"true","type":"boolean"}' | jq .

# Remove a single key
curl -sf -X POST "$base/actions/datastore_remove" \
  -H 'Content-Type: application/json' \
  -d '{"key":"dark_mode"}' | jq .
```

### State Snapshot & Restore (`state_*`)

Capture an in-process baseline across registered Room/SQLite databases, SharedPreferences, DataStore, and custom state hooks, then test multiple error states in a row and roll back cleanly without `adb shell pm clear`:

```bash
# 1. Capture a clean baseline (raw secrets/BLOBs stay strictly in-process, never returned in JSON)
curl -sf -X POST "$base/actions/state_snapshot" \
  -H 'Content-Type: application/json' \
  -d '{"name":"clean_checkout"}' | jq .

# 2. Inject error state #1 (e.g. HTTP 500 mock, corrupted Room rows, toggled feature flags)
#    ... observe app behavior ...

# 3. Roll back Room + SharedPreferences + DataStore + clear leftover HTTP mocks/holds in one call
curl -sf -X POST "$base/actions/state_restore" \
  -H 'Content-Type: application/json' \
  -d '{"name":"clean_checkout"}' | jq .

# Optional: restore only specific targets or keep active HTTP mocks
curl -sf -X POST "$base/actions/state_restore" \
  -H 'Content-Type: application/json' \
  -d '{"name":"clean_checkout","targets":["db","prefs:app_flags"],"resetMocks":false}' | jq .

# List captured snapshots and registered snapshotable targets
curl -sf -X POST "$base/actions/state_list_snapshots" -d '{}' | jq .

# Free snapshot memory when done
curl -sf -X POST "$base/actions/state_delete_snapshot" \
  -H 'Content-Type: application/json' \
  -d '{"name":"clean_checkout"}' | jq .
```

## 4. Safety Rules

- Always check `/health` first; if the app sets `requireInstanceId = true`, include `"instance_id": "<id>"` in mutating calls.
- Never pass a browser `Origin` header (the loopback server rejects it with HTTP `403`).
- Clear injected API mocks (`api_clear_mocks`) when finishing a test scenario so manual debugging is not left in a mocked state.
