<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/banner-light.svg">
    <img src="docs/assets/banner-dark.svg" width="100%" alt="inapp-mcp — Pure In-App MCP and HTTP /actions server for Android and JVM apps">
  </picture>
</p>

<p align="center">
  <a href="https://central.sonatype.com/artifact/io.github.kez-lab/inapp-mcp-core"><img src="https://img.shields.io/maven-central/v/io.github.kez-lab/inapp-mcp-core?label=Maven%20Central&color=15803D" alt="Maven Central"></a>
  <a href="https://github.com/kez-lab/inapp-mcp/actions/workflows/ci.yml"><img src="https://github.com/kez-lab/inapp-mcp/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <img src="https://img.shields.io/badge/Release%20DEX-0%20bytes-3DDC84" alt="Release DEX 0 bytes">
  <img src="https://img.shields.io/badge/MCP-2025--11--25%20HTTP-0369A1" alt="MCP 2025-11-25 Streamable HTTP">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue.svg" alt="Apache 2.0"></a>
</p>

<p align="center">
  <strong>English</strong> &nbsp;·&nbsp; <a href="README.ko.md">한국어</a>
  <br>
  <a href="#see-it-in-action">Demo</a> &nbsp;·&nbsp;
  <a href="#architecture">Architecture</a> &nbsp;·&nbsp;
  <a href="#context-efficiency-compact-mcp-vs-zero-context-cli">Context Efficiency</a> &nbsp;·&nbsp;
  <a href="#quick-start">Quick Start</a> &nbsp;·&nbsp;
  <a href="#held-mock-responses-hold--release">Hold &amp; Release</a> &nbsp;·&nbsp;
  <a href="#modules">Modules</a> &nbsp;·&nbsp;
  <a href="#built-in-tools">Tools</a> &nbsp;·&nbsp;
  <a href="#security--guardrails">Security</a>
</p>

<br>

**inapp-mcp** is a pure, Chucker-style **In-App MCP & HTTP `/actions` Server** library for Android and JVM/Kotlin apps. It exposes the three internal control planes that host-side tools cannot reach from outside the process—**Network**, **Local Storage**, and **App Domain Actions**—with **zero runtime server dependencies** and **`0 bytes`** shipped in your release APK.

Instead of pulling in a ~10 MB Ktor Server dependency tree, `:inapp-mcp-core` runs a **`145.0 KB` (`0.3.0`) pure `java.net.ServerSocket` loopback server** (`127.0.0.1`), and the Gradle plugin automatically swaps every module for matching `*-no-op` stubs in `release` and custom build types.

> Related: [Blog post (Korean)](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/) &nbsp;·&nbsp; [Full Compose Sample App (`sample-android`)](sample-android) &nbsp;·&nbsp; [Zero-Context Agent Skill (`docs/SKILL.md`)](docs/SKILL.md)

---

## See it in action

<p align="center">
  <img src="docs/assets/demo.gif" width="96%" alt="inapp-mcp live Android emulator demo: VIP auto-login, Room SQLite row insert with live UI refresh, HTTP 500 mock injection, and HTTP 200 retry">
</p>

<p align="center">
  <sub>Live Android debug emulator driven over <code>POST /actions/*</code> — <code>auth_auto_login</code> → <code>db_execute</code> (live Compose refresh) → <code>api_set_mock (500)</code> → <code>api_set_mock (200)</code>.</sub>
</p>

---

## Architecture

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/architecture-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/architecture-light.svg">
    <img src="docs/assets/architecture-dark.svg" width="100%" alt="inapp-mcp architecture: AI coding agents connect over adb forward to loopback 127.0.0.1:8787 inside the debug app process across Network, Local Storage, and Domain Actions while release builds ship 0 bytes">
  </picture>
</p>

### Why `inapp-mcp`?

| Capability | What it gives you |
| --- | --- |
| **Zero external server deps** | Pure `java.net.ServerSocket` + built-in RFC 8259 JSON parser implementing MCP `2025-11-25` Stateless Streamable HTTP (`145.0 KB` core JAR in `0.3.0`). Zero Ktor Server, zero `kotlinx-serialization`, zero Kotlin metadata lock-in. |
| **Three internal control planes** | **Network** (OkHttp, Retrofit, Ktor Client 3.x mocks, latency, Hold & Release, logs), **Local Storage** (Room/SQLite with `InvalidationTracker` UI refresh, SharedPreferences, and AndroidX DataStore Preferences & Typed/Proto with live `Flow` refresh & secret redaction), and **App Domain Actions** via Kotlin `tool(...)` DSL. |
| **Chucker-style `*-no-op` drop-in** | Write wiring once in `src/main`. The `io.github.kez-lab.inapp-mcp` Gradle plugin auto-wires real implementations into `debug` and `*-no-op` stubs into `release` and every other build type (`0 B` in release DEX). |
| **No MCP context bloat** | Choose **`ToolExposureMode.COMPACT`** (2 meta-tools capped at ~250 tokens) or **Zero-Context CLI** (`GET /actions` + `POST /actions/{name}` with [`docs/SKILL.md`](docs/SKILL.md) at ~40 tokens idle). |
| **Stateless across rebuilds** | Reinstalling or `am force-stop` restarting your debug app never breaks an active agent session. Startup logs the bound port, `instanceId`, and copy-paste `adb forward` command straight to Logcat (`I/InAppMcp`). |

---

## Context efficiency: `COMPACT` MCP vs Zero-Context CLI

Exposing 20+ tools in standard MCP `tools/list` consumes **~2,500–4,000 tokens** on every turn. `inapp-mcp` solves this from the exact same in-app server in two ways:

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/context-efficiency-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/context-efficiency-light.svg">
    <img src="docs/assets/context-efficiency-dark.svg" width="100%" alt="Idle context overhead per turn: Standard MCP FULL uses 2500 to 4000 tokens, COMPACT uses 250 tokens (-92%), and Zero-Context CLI uses 40 tokens (-99%)">
  </picture>
</p>

| Consumption style | Idle context | Best for | How to use |
| --- | :---: | --- | --- |
| **Zero-Context CLI (`SKILL.md` + `/actions`)** | **~40 tokens** | Claude Code, Codex CLI, AGY (shell + `jq` filtering) | Copy [`docs/SKILL.md`](docs/SKILL.md) into `.agents/skills/inapp-mcp/SKILL.md`; call `GET /actions` & `POST /actions/{name}` |
| **MCP `COMPACT` mode (2-tool)** | **~250 tokens** | Cursor, Claude Desktop, MCP-only agents | Set `toolExposureMode = ToolExposureMode.COMPACT`; exposes only `inapp_discover` + `inapp_call` |
| **MCP `FULL` mode (default)** | Scales with tools | Small toolsets or explicit per-tool schemas | Default `ToolExposureMode.FULL` |

---

## Quick start

Published on [Maven Central](https://central.sonatype.com/search?q=g%3Aio.github.kez-lab+inapp-mcp) (`mavenCentral()`).

[Debug-only multi-module sample](sample-multimodule/README.md) · Register once in DebugApplication and resolve the current screen on each call.

### 1. Add dependencies

#### Option A: Gradle Plugin (recommended — zero manual `*-no-op` pairing)

Automatically wires real artifacts into `debug` (or your `enabledBuildTypes`) and `*-no-op` stubs into `release` and every custom buildType (`staging`, `qa`, `benchmark`, etc.), while refusing to enable `release` by default:

```kotlin
// settings.gradle.kts: ensure pluginManagement { repositories { mavenCentral() } }
plugins {
  id("com.android.application")
  id("io.github.kez-lab.inapp-mcp") version "0.3.0"
}

inAppMcp {
  // Optional: defaults to setOf("debug"); all other buildTypes automatically get *-no-op
  // enableForBuildTypes("debug", "qa")

  retrofit() // or okhttp()
  ktor()
  room()
  prefs()
  datastore()
}
```

<details>
<summary><strong>Option B: Manual dependency pairing (<code>debugImplementation</code> + <code>releaseImplementation</code>)</strong></summary>

```kotlin
dependencies {
  // Network (choose Retrofit+OkHttp, OkHttp-only, and/or Ktor)
  debugImplementation("io.github.kez-lab:inapp-mcp-retrofit:0.3.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-retrofit-no-op:0.3.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-ktor:0.3.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-ktor-no-op:0.3.0")

  // Local Storage (optional)
  debugImplementation("io.github.kez-lab:inapp-mcp-room:0.3.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-room-no-op:0.3.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-prefs:0.3.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-prefs-no-op:0.3.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-datastore:0.3.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-datastore-no-op:0.3.0")
}
```

</details>

### 2. Wire it in `src/main` (identical code for debug & release)

```kotlin
val mcp = InAppMcp.start(port = 8787) {
  serverName = "my-android-app"
  toolExposureMode = ToolExposureMode.COMPACT // Caps MCP tools/list to 2 meta-tools (~250 tokens)
  rejectOriginHeader = true
  requireInstanceId = false
  executionGuard = { if (!isInForeground) "App is in background" else null }

  tool(
    name = "auth_auto_login",
    description = "Bypass login UI and sign in as member or vip.",
    schema = { string("role", description = "member or vip", required = true) },
  ) { args ->
    val role = args.requireString("role")
    authStore.forceLogin(role)
    ToolResult.text("Signed in as $role")
  }
}

// Network
val okHttp = OkHttpClient.Builder().addInAppMcp(mcp).build()
val retrofit = Retrofit.Builder().baseUrl("https://api.example.com/api/v1/").client(okHttp).build()
val orderApi = retrofit.createWithInAppMcp<OrderApi>(mcp)
val ktorClient = HttpClient(CIO) { installInAppMcp(mcp) }

// Local Storage
mcp.registerRoomDatabase("app-db", appDatabase) {
  allowWrite = false // Read-only by default; set true to enable db_execute + Room invalidation
  redactedTables = setOf("auth_tokens")
  redactedColumns = setOf("password_hash")
}
mcp.registerSharedPreferences(context = this, prefsName = "app_flags")
mcp.registerPreferencesDataStore("user_settings", userSettingsDataStore)
```

### 3. Connect via Zero-Context CLI or MCP

With multiple emulators, run `python3 scripts/mcp_devices.py list` to identify each app. [Connect by serial](docs/multiple-emulators.md) to get one MCP URL per emulator. For one device, use the commands below.

```sh
adb forward --no-rebind tcp:8787 tcp:8787

# Option A: Zero-Context CLI (no MCP registration needed; pair with docs/SKILL.md)
curl -sf http://127.0.0.1:8787/actions | jq .
curl -sf -X POST http://127.0.0.1:8787/actions/db_query \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT * FROM orders LIMIT 10"}' | jq '.result.rows'

# Option B: Standard MCP (use COMPACT mode to keep idle context at ~250 tokens)
claude mcp add --transport http myapp http://127.0.0.1:8787/mcp
codex mcp add myapp --url http://127.0.0.1:8787/mcp
agy mcp add myapp http://127.0.0.1:8787/mcp
```

---

## Held mock responses (Hold & Release)

Reproduce flaky race conditions deterministically: hold a matched mock response (`Request A`), let an independent request (`Request B`) trigger a `401` session expiry and logout, and then release `Request A` afterward to verify your stale-response guards.

Works with **OkHttp**, **Retrofit** (through OkHttp), and **Ktor Client 3.x**. It controls **mock** responses only—it never intercepts real server responses, replays originals, or invents a success response.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/hold-release-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/hold-release-light.svg">
    <img src="docs/assets/hold-release-dark.svg" width="100%" alt="Hold and Release sequence diagram: hold Request A, let Request B receive HTTP 401 and log out, then release Request A with stale HTTP 200">
  </picture>
</p>

```sh
# 1. Capture A: hold GET /api/v1/orders until released (times defaults to 1, timeoutMs to 30000)
curl -sf -X POST http://127.0.0.1:8787/actions/api_set_mock -H 'Content-Type: application/json' \
  -d '{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"times":1,"timeoutMs":30000}'

# 2. Start request A in the app, then poll for its holdId (path is masked; body/headers/URL are excluded)
curl -sf -X POST http://127.0.0.1:8787/actions/api_list_held -d '{}'

# 3. Only after A is captured, register B on the same path (B replaces the rule, not A's held copy)
curl -sf -X POST http://127.0.0.1:8787/actions/api_set_mock -H 'Content-Type: application/json' \
  -d '{"method":"GET","path":"/api/v1/orders","statusCode":401,"times":1}'

# 4. Release A; omitted fields keep their captured values
curl -sf -X POST http://127.0.0.1:8787/actions/api_release_held -H 'Content-Type: application/json' \
  -d '{"holdId":"<A holdId>","statusCode":200,"body":"{\"id\":\"OLD-42\"}"}'
```

<details>
<summary><strong>Hold rules &amp; edge-case guarantees</strong></summary>

- `hold` defaults to `false`. When `hold=true`, `times` defaults to `1` and `timeoutMs` defaults to `30000` (allowed `1..60000`). Positive `delayMs` cannot be combined with `hold=true`.
- **One concurrent hold per server**: A second hold fails explicitly without consuming its rule; unrelated requests and normal mocks still proceed. Keep your client's per-host concurrency above 1 (OkHttp defaults to 5) and check call timeouts so request B can start while A is held; `timeoutMs` is an upper bound, not a progress guarantee.
- **Explicit delivery only**: Only `api_release_held` delivers the held response. Timeout throws a timeout error; path clear, server stop, or client cancel/shutdown (`Call.cancel()`, thread interrupt, or coroutine cancellation) cancels the hold without delivering a response.
- **Safe inspection**: `api_list_held` returns only `holdId`, `method`, masked `path`, `elapsedMs`, and `remainingMs`. Validation errors on `api_release_held` keep the hold active; releasing a duplicate, expired, cancelled, or unknown ID returns an explicit error.
- **Cleanup**: `api_clear_mocks` preserves path scope, also cancels matching held responses (including exhausted one-shot rules), and returns `clearedRules` / `cancelledHolds`.
- **Uniform guardrails**: `FULL`, `COMPACT` (`inapp_discover` / `inapp_call`), and `/actions` share the same permission checks (`instanceId`, `executionGuard`) and input validation.

</details>

---

## In-process State Snapshot & Restore (`state_*`)

When an agent tests three error states in a row (for example: HTTP `500` → token expiry `401` → corrupted local cache), wiping app data with `adb shell pm clear` kills the process, drops `adb forward`, and forces a full re-login every time.

`inapp-mcp` solves this **inside the running debug process**: any registered Room/SQLite DB, SharedPreferences, AndroidX DataStore, and optional in-memory hook (`registerStateSnapshot`) automatically participates in named `state_snapshot` / `state_restore` checkpoints:

```kotlin
// Already wired automatically when you call registerRoomDatabase / registerSharedPreferences / registerPreferencesDataStore.
// Optionally include in-memory state (e.g. auth role StateFlow) in the same checkpoint:
mcp.registerStateSnapshot(
  name = "auth_role",
  capture = { currentRole.value },
  restore = { saved -> currentRole.value = saved },
)
```

```sh
# 1. Capture clean baseline once (raw secrets & BLOBs stay in-process, never returned in JSON)
curl -sf -X POST http://127.0.0.1:8787/actions/state_snapshot -d '{"name":"baseline"}' | jq .

# 2. Run error state #1, #2, #3 — rolling back Room + Prefs + DataStore + HTTP mocks in milliseconds
curl -sf -X POST http://127.0.0.1:8787/actions/state_restore -d '{"name":"baseline"}' | jq .
```

- **Safe on live WAL Room DBs**: restores tables + `sqlite_sequence` inside a single `writableDatabase` transaction (`PRAGMA defer_foreign_keys = ON`, raw `ByteArray` BLOBs preserved, FTS virtual/shadow tables skipped) instead of swapping `.db` files on disk, then fires Room `InvalidationTracker` / `onWrite`.
- **Safe on SharedPreferences & DataStore**: uses diff-based synchronous `SharedPreferences.Editor.commit()` (preserving `Set<String>` without `editor.clear()` null-key listener quirks) and single-`edit` DataStore diffing so active `Flow` / Compose collectors refresh immediately.
- **Secret-safe & atomic**: redacted tokens/tables stay strictly in-process memory (never exposed over MCP/HTTP), preflight `allowWrite` checks fail fast before mutating any store, partial failures trigger compensating rollback, and `resetMocks = true` (default) clears leftover HTTP mocks and pending holds.

---

## Modules

| Debug Artifact | Release No-Op Artifact | Size (`0.3.0`) | Purpose |
| --- | --- | ---: | --- |
| `inapp-mcp-core` | `inapp-mcp-core-no-op` | `145.0 KB` | Zero-dependency loopback MCP + `/actions` server, `COMPACT` 2-tool mode, `state_*` snapshots, custom `tool(...)` DSL |
| `inapp-mcp-okhttp` | `inapp-mcp-okhttp-no-op` | `6.9 KB` | `McpOkHttpInterceptor` & `OkHttpClient.Builder.addInAppMcp(mcp)` (with hold/release & `Call.cancel()`) |
| `inapp-mcp-retrofit` | `inapp-mcp-retrofit-no-op` | `9.4 KB` | `RetrofitEndpointScanner` & `Retrofit.createWithInAppMcp<T>(mcp)` (includes OkHttp) |
| `inapp-mcp-ktor` | `inapp-mcp-ktor-no-op` | `20.2 KB` | `McpKtorPlugin` & `HttpClientConfig.installInAppMcp(mcp)` for Ktor Client 3.x (non-blocking `delay` & suspend hold) |
| `inapp-mcp-room` | `inapp-mcp-room-no-op` | `52.7 KB` | `registerRoomDatabase`, `registerSupportSqliteDatabase`, `registerSqliteDatabase` (`db_*` tools & live snapshots) |
| `inapp-mcp-prefs` | `inapp-mcp-prefs-no-op` | `31.4 KB` | `registerSharedPreferences` (`prefs_*` tools with automatic sensitive-key redaction & diff snapshots) |
| `inapp-mcp-datastore` | `inapp-mcp-datastore-no-op` | `89.8 KB` | `registerPreferencesDataStore` & `registerTypedDataStore` (`datastore_*` tools with secret redaction, live `Flow` updates & snapshots) |
| `inapp-mcp-gradle-plugin` | *(auto-wires `*-no-op`)* | `19.1 KB` | Plugin `io.github.kez-lab.inapp-mcp` — auto-wires real vs `*-no-op` across all Android buildTypes |

---

## Built-in tools

| Module | Tool | Read-only | Description |
| --- | --- | :---: | --- |
| `core` (`COMPACT`) | `inapp_discover`, `inapp_call` | Yes / No | 2-tool Progressive Disclosure gateway when `toolExposureMode = ToolExposureMode.COMPACT` |
| `core` | `mcp_get_server_info` | Yes | Returns `serverName`, `instanceId`, `pid`, `port`, `toolExposureMode`, counts, and `webviewDevtoolsSocket` |
| `core` / `okhttp` / `retrofit` / `ktor` | `api_list_endpoints`, `api_set_mock`, `api_list_held`, `api_release_held`, `api_clear_mocks`, `api_list_mocks`, `api_get_logs`, `api_clear_logs` | Mixed | Retrofit endpoint discovery, runtime mocking (`statusCode`, `body`, `delayMs`, `times`, `hold`, `timeoutMs`), held-response list/release, and captured network logs |
| `room` | `db_list_databases`, `db_list_tables`, `db_query`, `db_execute` | Mixed | Table/DDL discovery, safe read-only SQL queries, and opt-in writes with automatic Room `InvalidationTracker` refresh |
| `prefs` | `prefs_list_files`, `prefs_get_all`, `prefs_set`, `prefs_remove` | Mixed | SharedPreferences inspection with automatic secret redaction, typed writes, and guarded `clearAll` |
| `datastore` | `datastore_list_stores`, `datastore_get_all`, `datastore_set`, `datastore_remove` | Mixed | Preferences & Typed DataStore inspection with automatic secret redaction, typed writes (`stringSet`/`byteArray` included), guarded `clearAll`, and immediate `Flow` refresh |
| `core` (`state`) | `state_snapshot`, `state_restore`, `state_list_snapshots`, `state_delete_snapshot` | Mixed | Unified in-process baseline snapshot & rollback across Room/SQLite, SharedPreferences, DataStore, and custom `registerStateSnapshot` hooks (auto-clears leftover HTTP mocks/holds) |

---

## Security & guardrails

1. **Loopback-only (`127.0.0.1`)**: Never binds to `0.0.0.0`; unreachable from other devices on the same Wi-Fi network.
2. **Browser `Origin` header rejection (`403 Forbidden`)**: Enforced across `/health`, `/mcp`, and `/actions/*` to block DNS rebinding and CSRF from browser tabs.
3. **SQL, Prefs & DataStore safety defaults**:
   - `inapp-mcp-room` defaults to **`allowWrite = false`**, **`allowDdl = false`**, blocks multi-statement SQL injection (`;`), blocks `redactedTables`, and masks `redactedColumns`.
   - `inapp-mcp-prefs` & `inapp-mcp-datastore` automatically mask keys matching `token`, `secret`, `password`, `auth`, `cookie`, `session`, `api_key`, and disable `clearAll` by default (DataStore also enforces `operationTimeoutMs` and recursive nested-map redaction for typed stores).
4. **Process `instanceId` & `executionGuard`**: Optional `requireInstanceId = true` and `executionGuard` apply consistently to both `FULL` / `COMPACT` MCP calls and `POST /actions/{name}`.
5. **Zero release DEX footprint**: Verified automatically on `:sample-android` by [`scripts/verify-release-dex.sh`](scripts/verify-release-dex.sh).

---

## Verification

```sh
./gradlew test
./scripts/verify-release-dex.sh
```

```text
APK       Size (MB) LoopbackMcpHttpServer DefaultInAppMcpServer              MiniJson          api_set_mock        inapp_discover              db_query             prefs_set
-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------
debug         12.13                    27                    96                     9                     1                     3                     2                     1
release        8.81                     0                     0                     0                     0                     0                     0                     0

PASS: Release DEX contains 0 In-App MCP server/runtime/room/prefs references.
```

## References

- [Kez Lab (Korean): 앱 안에 MCP 서버를 띄워 AI 에이전트로 자동로그인과 API 모킹 테스트하기](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/)
- [GO Tech Blog (Japanese): iOSアプリにMCPサーバーを組み込み、AIエージェントからデバッグ機能を操作する](https://techblog.goinc.jp/entry/2026/12/20/090000)
- [Model Context Protocol: Transports (Streamable HTTP)](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)
- [Full Compose Demo Sample (ShopMcp): `sample-android/`](sample-android)

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
