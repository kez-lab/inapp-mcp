<p align="center">
  <img src="docs/assets/banner.svg" width="100%" alt="inapp-mcp — Zero-dependency In-App MCP server library for OkHttp, Retrofit, and Ktor Client">
</p>

<p align="center">
  <strong>English</strong> &nbsp;·&nbsp; <a href="README.ko.md">한국어</a>
  &nbsp; / &nbsp; <a href="#modules">Modules</a> &nbsp;·&nbsp; <a href="#quick-start">Quick start</a> &nbsp;·&nbsp; <a href="#built-in-mcp-tools">MCP tools</a> &nbsp;·&nbsp; <a href="#security--guardrails">Security</a> &nbsp;·&nbsp; <a href="#verification">Verification</a>
</p>

**inapp-mcp** is a lightweight, Chucker-style **In-App MCP Server** library for Android and JVM/Kotlin apps with drop-in extensions for **OkHttp**, **Retrofit**, and **Ktor Client**.

Instead of pulling in a 10 MB Ktor Server dependency tree (and risking version clashes with your app's Ktor Client or Kotlin metadata), `:inapp-mcp-core` runs a **67 KB zero-dependency loopback HTTP/1.1 MCP server** (`127.0.0.1`) with matching `*-no-op` release artifacts so your `release` APK ships **0 bytes** of MCP server code.

> Related: [Blog post (Korean)](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/) &nbsp;·&nbsp; [Full Compose Sample App](https://github.com/kez-lab/android-inapp-mcp-sample)

## Why `inapp-mcp`?

- **Zero server dependencies (`67.1 KB` core JAR)**: Pure `java.net.ServerSocket` + built-in RFC 8259 JSON parser implementing MCP `2025-11-25` Stateless Streamable HTTP. Zero Ktor Server, zero `kotlinx-serialization`, zero Kotlin version lock-in.
- **Chucker-style `*-no-op` drop-in**: Pair `debugImplementation` with `releaseImplementation`—no `src/debug` vs `src/release` factory boilerplate needed in your app.
- **OkHttp, Retrofit & Ktor Client adapters**:
  - **OkHttp**: Runtime status/body/header/latency/one-shot mocking + real/mocked log capture in one line (`addInAppMcp(mcp)`).
  - **Retrofit**: `retrofit.createWithInAppMcp<MyApi>(mcp)` scans `@GET`/`@POST`/`@Path`/`@Query`/`@Body` annotations and exposes `api_list_endpoints` so AI agents know every endpoint without grepping your repo.
  - **Ktor Client**: `HttpClient { installInAppMcp(mcp) }` intercepts requests via the `Send` hook with non-blocking coroutine `delay(...)`.
- **Stateless across reinstalls**: Rebuilding or `am force-stop` restarting your app never breaks an active Claude Code, Codex CLI, or AGY connection.
- **Production-minded debug guardrails**: Loopback-only `127.0.0.1` binding, automatic `403 Forbidden` on browser `Origin` headers, optional `requireInstanceId` check for multi-emulator safety, and `executionGuard` hook (e.g. foreground-only or debug-UI edit lock).

## Modules

| Debug Artifact | Release No-Op Artifact | Core JAR Size | Purpose |
| --- | --- | ---: | --- |
| `inapp-mcp-core` | `inapp-mcp-core-no-op` | `67.1 KB` | Zero-dependency loopback MCP server, custom `tool(...)` DSL, mock/log stores |
| `inapp-mcp-okhttp` | `inapp-mcp-okhttp-no-op` | `5.4 KB` | `McpOkHttpInterceptor` & `OkHttpClient.Builder.addInAppMcp(mcp)` |
| `inapp-mcp-retrofit` | `inapp-mcp-retrofit-no-op` | `9.4 KB` | `RetrofitEndpointScanner` & `Retrofit.createWithInAppMcp<T>(mcp)` (transitively includes OkHttp) |
| `inapp-mcp-ktor` | `inapp-mcp-ktor-no-op` | `10.1 KB` | `McpKtorPlugin` & `HttpClientConfig.installInAppMcp(mcp)` for Ktor Client 3.x |

## Quick start

> Not yet published to Maven Central. Run `./gradlew publishToMavenLocal` to consume locally with `mavenLocal()`.

### 1. Add dependencies (`debug` + `release` no-op)

**Retrofit + OkHttp:**
```kotlin
dependencies {
  debugImplementation("io.github.kez-lab:inapp-mcp-retrofit:0.1.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-retrofit-no-op:0.1.0")
}
```

**Ktor Client:**
```kotlin
dependencies {
  debugImplementation("io.github.kez-lab:inapp-mcp-ktor:0.1.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-ktor-no-op:0.1.0")
}
```

*(Need OkHttp without Retrofit? Use `inapp-mcp-okhttp` / `inapp-mcp-okhttp-no-op`. Need custom tools only? Use `inapp-mcp-core` / `inapp-mcp-core-no-op`.)*

### 2. Wire it in `src/main` (identical code for debug & release)

```kotlin
val mcp = InAppMcp.start(port = 8787) {
  serverName = "my-android-app"
  rejectOriginHeader = true
  // Optional: enforce instance_id matching when running multiple emulators
  requireInstanceId = false
  // Optional: block mutating tools while app is backgrounded or debug UI is open
  executionGuard = { if (!isInForeground) "App is in background" else null }

  tool(
    name = "auth_auto_login",
    description = "Bypass login UI and sign in as member or vip.",
    schema = {
      string("role", description = "member or vip", required = true)
    },
  ) { args ->
    val role = args.requireString("role")
    authStore.forceLogin(role)
    ToolResult.text("Signed in as $role")
  }
}

// OkHttp + Retrofit
val okHttp = OkHttpClient.Builder()
  .addInAppMcp(mcp)
  .build()

val retrofit = Retrofit.Builder()
  .baseUrl("https://api.example.com/api/v1/")
  .client(okHttp)
  .build()

val orderApi = retrofit.createWithInAppMcp<OrderApi>(mcp)

// Ktor Client
val ktorClient = HttpClient(CIO) {
  installInAppMcp(mcp)
}
```

### 3. Forward port & connect your AI agent

```sh
adb forward tcp:8787 tcp:8787

# Claude Code
claude mcp add --transport http myapp http://127.0.0.1:8787/mcp

# Codex CLI
codex mcp add myapp --url http://127.0.0.1:8787/mcp

# AGY (Antigravity CLI)
agy mcp add myapp http://127.0.0.1:8787/mcp
```

## Built-in MCP tools

Every `InAppMcpServer` automatically registers 7 built-in tools alongside your custom `tool(...)` declarations:

| Tool | Read-only | Description |
| --- | :---: | --- |
| `mcp_get_server_info` | Yes | Returns `serverName`, `instanceId`, `pid`, `port`, active mock count, registered endpoint count, and `webviewDevtoolsSocket` (`localabstract:webview_devtools_remote_<pid>`) |
| `api_list_endpoints` | Yes | Lists all Retrofit services registered via `createWithInAppMcp` / `registerRetrofitService` (HTTP verb, full path, path/query params, body flag, unwrapped `suspend` return type) |
| `api_set_mock` | No | Sets a runtime mock rule (`path`, `statusCode`, `body?`, `method?`, `delayMs?`, `contentType?`, `headers?`, `times?` for one-shot faults) |
| `api_clear_mocks` | No | Clears all active mock rules or rules matching a given `path` |
| `api_list_mocks` | Yes | Lists all currently active runtime mock rules |
| `api_get_logs` | Yes | Returns recent captured OkHttp / Ktor Client requests and responses (`limit`, `pathContains`, `onlyMocked`) |
| `api_clear_logs` | No | Clears the in-memory network log ring buffer |

## Security & guardrails

1. **Loopback-only (`127.0.0.1`)**: Never binds to `0.0.0.0`; unreachable from other devices on the same Wi-Fi network.
2. **Browser `Origin` header rejection (`403 Forbidden`)**: Enabled by default (`rejectOriginHeader = true`) to prevent local browser tabs from calling the MCP port via DNS rebinding / CSRF.
3. **Process `instanceId` & `executionGuard`**: Enable `requireInstanceId = true` for multi-emulator setups so mutating calls must present the current process `instanceId`, and attach `executionGuard` to block mutations while backgrounded or editing debug UI manually.
4. **Zero release DEX footprint**: Verified automatically on `:sample-android` by [`scripts/verify-release-dex.sh`](scripts/verify-release-dex.sh).

## Verification

Run all JVM/library unit & integration tests (core HTTP/JSON-RPC, `Origin` blocking, `requireInstanceId`, `executionGuard`, OkHttp + `MockWebServer`, Retrofit annotation scanner, Ktor Client + `MockEngine`):

```sh
./gradlew test
```

Build `:sample-android` (`debug` + `release`) and verify `0` MCP server/runtime references in the release DEX:

```sh
./scripts/verify-release-dex.sh
```

```text
APK         Size (MB)   LoopbackMcpHttpServer   DefaultInAppMcpServer                MiniJson            api_set_mock     mcp_get_server_info
---------------------------------------------------------------------------------------------------------------------------------------------
debug           12.09                      22                      79                       9                       1                       3
release          8.81                       0                       0                       0                       0                       0

PASS: Release DEX contains 0 In-App MCP server/runtime references.
```

## References

- [Kez Lab (Korean): 앱 안에 MCP 서버를 띄워 AI 에이전트로 자동로그인과 API 모킹 테스트하기](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/)
- [GO Tech Blog (Japanese): iOSアプリにMCPサーバーを組み込み、AIエージェントからデバッグ機能を操作する](https://techblog.goinc.jp/entry/2026/12/20/090000)
- [Model Context Protocol: Transports (Streamable HTTP)](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)
- [Full Compose Demo Sample: kez-lab/android-inapp-mcp-sample](https://github.com/kez-lab/android-inapp-mcp-sample)

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
