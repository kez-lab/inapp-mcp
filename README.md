<p align="center">
  <img src="docs/assets/banner.svg" width="100%" alt="inapp-mcp — Zero-dependency In-App MCP server library for OkHttp, Retrofit, Ktor Client, Room, and SharedPreferences">
</p>

<p align="center">
  <a href="https://central.sonatype.com/artifact/io.github.kez-lab/inapp-mcp-core"><img src="https://img.shields.io/maven-central/v/io.github.kez-lab/inapp-mcp-core?label=Maven%20Central" alt="Maven Central"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue.svg" alt="Apache 2.0"></a>
</p>

<p align="center">
  <strong>English</strong> &nbsp;·&nbsp; <a href="README.ko.md">한국어</a>
  &nbsp; / &nbsp; <a href="#modules">Modules</a> &nbsp;·&nbsp; <a href="#context-efficiency-compact-mcp-vs-zero-context-cli">Context efficiency</a> &nbsp;·&nbsp; <a href="#quick-start">Quick start</a> &nbsp;·&nbsp; <a href="#built-in-tools">Built-in tools</a> &nbsp;·&nbsp; <a href="#security--guardrails">Security</a> &nbsp;·&nbsp; <a href="#verification">Verification</a>
</p>

**inapp-mcp** is a pure, Chucker-style **In-App MCP Server** library for Android and JVM/Kotlin apps covering the three control planes host tools cannot reach from outside the process:

1. **Network** — drop-in adapters for **OkHttp**, **Retrofit**, and **Ktor Client**
2. **Local Storage** — **Room / SQLite** (with automatic `InvalidationTracker` refresh), **SharedPreferences**, and **AndroidX DataStore** (Preferences & Typed, with automatic secret redaction)
3. **App Domain Actions** — custom `tool(...)` DSL for auto-login, feature flags, and in-memory state

Instead of pulling in a ~10 MB Ktor Server dependency tree, `:inapp-mcp-core` runs a **76.7 KB zero-dependency loopback HTTP/1.1 server** (`127.0.0.1`) with matching `*-no-op` release artifacts so your `release` APK ships **0 bytes** of MCP server code.

> Related: [Blog post (Korean)](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/) &nbsp;·&nbsp; [Full Compose Sample App](https://github.com/kez-lab/android-inapp-mcp-sample) &nbsp;·&nbsp; [Zero-Context Agent Skill (`docs/SKILL.md`)](docs/SKILL.md)

## Why `inapp-mcp`?

- **Pure in-app footprint (`76.7 KB` core JAR)**: Pure `java.net.ServerSocket` + built-in RFC 8259 JSON parser implementing MCP `2025-11-25` Stateless Streamable HTTP. Zero Ktor Server, zero `kotlinx-serialization`, zero Kotlin version lock-in.
- **No MCP context bloat**: Choose between **`ToolExposureMode.COMPACT`** (2 meta-tools: `inapp_discover` + `inapp_call`, capping MCP context at ~250 tokens no matter how many modules you attach) or **Zero-Context CLI mode** via `GET /actions` + `POST /actions/{name}` with [`docs/SKILL.md`](docs/SKILL.md).
- **Chucker-style `*-no-op` drop-in**: Pair `debugImplementation` with `releaseImplementation`—zero `src/debug` vs `src/release` boilerplate.
- **Network + Local Storage adapters**:
  - **OkHttp**: Runtime status/body/header/latency/one-shot mocking, hold/release delivery control, and real/mocked log capture (`addInAppMcp(mcp)`). Held waits honor the hold deadline, `Call.cancel()`, and thread interrupts.
  - **Retrofit**: `retrofit.createWithInAppMcp<MyApi>(mcp)` scans `@GET`/`@POST`/`@Path`/`@Query`/`@Body` into `api_list_endpoints` (including held responses and call cancellation through OkHttp).
  - **Ktor Client**: `HttpClient { installInAppMcp(mcp) }` intercepts via the `Send` hook with non-blocking coroutine `delay(...)` and suspend-based hold/release that removes the hold on coroutine cancellation.
  - **Room / SQLite**: `registerRoomDatabase` / `registerSqliteDatabase` exposes schema inspection (`db_list_tables`), read-only `db_query`, and opt-in `db_execute` that triggers Room's `InvalidationTracker` so Compose/Flow UI refreshes immediately.
  - **SharedPreferences**: `registerSharedPreferences` inspects and updates typed flags while automatically redacting keys matching `*token*`, `*secret*`, `*password*`, `*auth*`, `*cookie*`, `*session*`.
  - **AndroidX DataStore**: `registerPreferencesDataStore` and `registerTypedDataStore` inspect and update Preferences (`string`, `int`, `long`, `float`, `double`, `boolean`, `stringSet`, `byteArray`) and Typed/Proto DataStores with automatic secret redaction, bounded coroutine timeouts, and immediate `Flow` / Compose updates.
- **Stateless across reinstalls + automatic Logcat banner**: Rebuilding or `am force-stop` restarting your app never breaks an active agent session, and startup logs the bound port, `instanceId`, and copy-paste `adb forward` command directly to Logcat (`I/InAppMcp`).

## Context efficiency: `COMPACT` MCP vs Zero-Context CLI

Exposing 20+ tools in MCP `tools/list` consumes ~2,500–4,000 tokens on every turn. `inapp-mcp` solves this in two ways from the same in-app server:

| Consumption style | Idle context | Best for | How to use |
| --- | :---: | --- | --- |
| **Zero-Context CLI (`SKILL.md` + `/actions`)** | **~40 tokens** | Claude Code, Codex CLI, AGY (shell + `jq` filtering) | Copy [`docs/SKILL.md`](docs/SKILL.md) into `.agents/skills/inapp-mcp/SKILL.md`; call `GET /actions` & `POST /actions/{name}` |
| **MCP `COMPACT` mode (2-tool)** | **~250 tokens** | Cursor, Claude Desktop, MCP-only agents | Set `toolExposureMode = ToolExposureMode.COMPACT`; exposes only `inapp_discover` + `inapp_call` |
| **MCP `FULL` mode (default)** | Scales with tools | Small toolsets or explicit tool schemas | Default `ToolExposureMode.FULL` |

## Modules

| Debug Artifact | Release No-Op Artifact | Size (`0.2.0`) | Purpose |
| --- | --- | ---: | --- |
| `inapp-mcp-core` | `inapp-mcp-core-no-op` | `76.7 KB` | Zero-dependency loopback MCP + `/actions` server, `COMPACT` 2-tool mode, custom `tool(...)` DSL |
| `inapp-mcp-okhttp` | `inapp-mcp-okhttp-no-op` | `5.4 KB` | `McpOkHttpInterceptor` & `OkHttpClient.Builder.addInAppMcp(mcp)` |
| `inapp-mcp-retrofit` | `inapp-mcp-retrofit-no-op` | `9.4 KB` | `RetrofitEndpointScanner` & `Retrofit.createWithInAppMcp<T>(mcp)` (includes OkHttp) |
| `inapp-mcp-ktor` | `inapp-mcp-ktor-no-op` | `10.1 KB` | `McpKtorPlugin` & `HttpClientConfig.installInAppMcp(mcp)` for Ktor Client 3.x |
| `inapp-mcp-room` | `inapp-mcp-room-no-op` | `31.5 KB` | `registerRoomDatabase`, `registerSupportSqliteDatabase`, `registerSqliteDatabase` (`db_*` tools) |
| `inapp-mcp-prefs` | `inapp-mcp-prefs-no-op` | `21.2 KB` | `registerSharedPreferences` (`prefs_*` tools with automatic sensitive-key redaction) |
| `inapp-mcp-datastore` | `inapp-mcp-datastore-no-op` | `68.0 KB` | `registerPreferencesDataStore` & `registerTypedDataStore` (`datastore_*` tools with secret redaction and live `Flow` updates; DataStore 1.1+) |
| `inapp-mcp-gradle-plugin` | *(auto-wires `*-no-op`)* | `Gradle Plugin` | Plugin `io.github.kez-lab.inapp-mcp` — auto-wires real vs `*-no-op` across all Android buildTypes |

## Quick start

Published on [Maven Central](https://central.sonatype.com/search?q=g%3Aio.github.kez-lab+inapp-mcp) (`mavenCentral()`).

### 1. Add dependencies

#### Option A: Gradle Plugin (recommended — zero manual `*-no-op` pairing)

Automatically wires real artifacts into `debug` (or your `enabledBuildTypes`) and `*-no-op` stubs into `release` and every custom buildType (`staging`, `qa`, `benchmark`, etc.), while refusing to enable `release` by default:

```kotlin
// settings.gradle.kts: ensure pluginManagement { repositories { mavenCentral() } }
plugins {
  id("com.android.application")
  id("io.github.kez-lab.inapp-mcp") version "<version>"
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

#### Option B: Manual (`debug` + `release` no-op)

```kotlin
dependencies {
  // Network (choose Retrofit+OkHttp, OkHttp-only, and/or Ktor)
  debugImplementation("io.github.kez-lab:inapp-mcp-retrofit:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-retrofit-no-op:0.2.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-ktor:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-ktor-no-op:0.2.0")

  // Local Storage (optional)
  debugImplementation("io.github.kez-lab:inapp-mcp-room:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-room-no-op:0.2.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-prefs:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-prefs-no-op:0.2.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-datastore:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-datastore-no-op:0.2.0")
}
```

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

```sh
adb forward tcp:8787 tcp:8787

# Option A: Zero-context CLI (no MCP registration needed; pair with docs/SKILL.md)
curl -sf http://127.0.0.1:8787/actions | jq .
curl -sf -X POST http://127.0.0.1:8787/actions/db_query \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT * FROM orders LIMIT 10"}' | jq '.result.rows'

# Option B: Standard MCP (use COMPACT mode to keep context at ~250 tokens)
claude mcp add --transport http myapp http://127.0.0.1:8787/mcp
codex mcp add myapp --url http://127.0.0.1:8787/mcp
agy mcp add myapp http://127.0.0.1:8787/mcp
```

## Held mock responses (Hold & Release)

Debug agents can hold a matched mock response, let an independent request observe a session expiry (for example 401 → logout), and then release the first response in a controlled order. Hold works with OkHttp, Retrofit (through OkHttp), and Ktor Client 3.x. It only controls **mock** responses: it never intercepts real server responses, replays originals, or invents a success response.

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

Hold rules:

- `hold` defaults to `false`. When `hold=true`, `times` defaults to `1` and `timeoutMs` defaults to `30000` (allowed `1..60000`). Positive `delayMs` cannot be combined with `hold=true`.
- One concurrent hold per server. A second hold fails explicitly without consuming its rule; unrelated requests and normal mocks still proceed. Keep your client's per-host concurrency above 1 (OkHttp defaults to 5) and check call timeouts so request B can start while A is held; `timeoutMs` is an upper bound, not a progress guarantee.
- Only `api_release_held` delivers the held response. Timeout throws a timeout error; path clear, server stop, or client cancel/shutdown cancels the hold without delivering a response.
- `api_list_held` returns only `holdId`, `method`, masked `path`, `elapsedMs`, and `remainingMs`. `api_release_held` validation errors keep the hold active; releasing a duplicate, expired, cancelled, or unknown ID returns an explicit error.
- `api_clear_mocks` preserves path scope, also cancels matching held responses (including exhausted one-shot rules), and returns `clearedRules` / `cancelledHolds`.
- `FULL`, `COMPACT` (`inapp_discover` / `inapp_call`), and `/actions` share the same permission checks (`instanceId`, `executionGuard`) and input validation.

## Built-in tools

| Module | Tool | Read-only | Description |
| --- | --- | :---: | --- |
| `core` (`COMPACT`) | `inapp_discover`, `inapp_call` | Yes / No | 2-tool Progressive Disclosure gateway when `toolExposureMode = ToolExposureMode.COMPACT` |
| `core` | `mcp_get_server_info` | Yes | Returns `serverName`, `instanceId`, `pid`, `port`, `toolExposureMode`, counts, and `webviewDevtoolsSocket` |
| `core` / `okhttp` / `retrofit` / `ktor` | `api_list_endpoints`, `api_set_mock`, `api_list_held`, `api_release_held`, `api_clear_mocks`, `api_list_mocks`, `api_get_logs`, `api_clear_logs` | Mixed | Retrofit endpoint discovery, runtime mocking (`statusCode`, `body`, `delayMs`, `times`, `hold`, `timeoutMs`), held-response list/release, and captured network logs |
| `room` | `db_list_databases`, `db_list_tables`, `db_query`, `db_execute` | Mixed | Table/DDL discovery, safe read-only SQL queries, and opt-in writes with automatic Room `InvalidationTracker` refresh |
| `prefs` | `prefs_list_files`, `prefs_get_all`, `prefs_set`, `prefs_remove` | Mixed | SharedPreferences inspection with automatic secret redaction, typed writes, and guarded `clearAll` |
| `datastore` | `datastore_list_stores`, `datastore_get_all`, `datastore_set`, `datastore_remove` | Mixed | Preferences & Typed DataStore inspection with automatic secret redaction, typed writes (`stringSet`/`byteArray` included), guarded `clearAll`, and immediate `Flow` refresh |

## Security & guardrails

1. **Loopback-only (`127.0.0.1`)**: Never binds to `0.0.0.0`; unreachable from other devices on the same Wi-Fi network.
2. **Browser `Origin` header rejection (`403 Forbidden`)**: Enforced across `/health`, `/mcp`, and `/actions/*` to block DNS rebinding / CSRF from browser tabs.
3. **SQL, Prefs & DataStore safety defaults**:
   - `inapp-mcp-room` defaults to **`allowWrite = false`**, **`allowDdl = false`**, blocks multi-statement SQL injection (`;`), blocks `redactedTables`, and masks `redactedColumns`.
   - `inapp-mcp-prefs` & `inapp-mcp-datastore` automatically mask keys matching `token`, `secret`, `password`, `auth`, `cookie`, `session`, `api_key`, and disable `clearAll` by default (DataStore also enforces `operationTimeoutMs` and recursive nested-map redaction for typed stores).
4. **Process `instanceId` & `executionGuard`**: Optional `requireInstanceId = true` and `executionGuard` apply consistently to both `FULL` / `COMPACT` MCP calls and `POST /actions/{name}`.
5. **Zero release DEX footprint**: Verified automatically on `:sample-android` by [`scripts/verify-release-dex.sh`](scripts/verify-release-dex.sh).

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
- [Full Compose Demo Sample: kez-lab/android-inapp-mcp-sample](https://github.com/kez-lab/android-inapp-mcp-sample)

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
