<p align="center">
  <img src="docs/assets/banner.svg" width="100%" alt="inapp-mcp — OkHttp, Retrofit, Ktor Client용 무의존성 In-App MCP 서버 라이브러리">
</p>

<p align="center">
  <a href="README.md">English</a> &nbsp;·&nbsp; <strong>한국어</strong>
  &nbsp; / &nbsp; <a href="#모듈-구성">모듈 구성</a> &nbsp;·&nbsp; <a href="#빠른-시작">빠른 시작</a> &nbsp;·&nbsp; <a href="#기본-제공-mcp-툴">기본 MCP 툴</a> &nbsp;·&nbsp; <a href="#보안과-안전장치">안전장치</a> &nbsp;·&nbsp; <a href="#검증하기">검증하기</a>
</p>

**inapp-mcp**는 Android 및 JVM/Kotlin 앱에서 Chucker처럼 인터셉터·플러그인 한 줄만 꽂아 쓸 수 있는 경량 **In-App MCP 서버** 확장 라이브러리입니다. **OkHttp**, **Retrofit**, **Ktor Client** 어댑터와 `release`용 `*-no-op` 아티팩트를 함께 제공합니다.

약 10 MB에 달하는 Ktor Server 의존성 트리(및 앱의 Ktor Client·Kotlin 메타데이터 버전 충돌 위험)를 끌어오지 않도록, `:inapp-mcp-core`는 외부 서버 의존성이 전혀 없는 **67 KB 순수 루프백 HTTP/1.1 MCP 서버**로 구현했습니다. `release` 빌드에서는 `*-no-op` 아티팩트가 자동 치환되어 배포 APK DEX에 MCP 서버 코드가 **0바이트**만 남습니다.

> 관련 자료: [블로그 제작 기록](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/) &nbsp;·&nbsp; [Jetpack Compose 데모 샘플 앱](https://github.com/kez-lab/android-inapp-mcp-sample)

## 특징

- **외부 서버 의존성 0개 (`67.1 KB` 코어 JAR)**: 순수 `java.net.ServerSocket` + 내장 RFC 8259 JSON 파서로 MCP `2025-11-25` Stateless Streamable HTTP를 직접 구현했습니다. Ktor Server, `kotlinx-serialization`, Kotlin 메타데이터 버전 충돌이 발생하지 않습니다.
- **Chucker식 `*-no-op` 치환**: `debugImplementation`과 `releaseImplementation` 두 줄만 선언하면 `src/debug` / `src/release` 팩토리 보일러플레이트 없이 `src/main` 코드를 그대로 쓸 수 있습니다.
- **OkHttp · Retrofit · Ktor Client 어댑터**:
  - **OkHttp**: `addInAppMcp(mcp)` 한 줄로 런타임 상태 코드, 응답 본문, 헤더, 지연(`delayMs`), 1회성 장애(`times`) 모킹과 실·모킹 로그 기록을 지원합니다.
  - **Retrofit**: `retrofit.createWithInAppMcp<MyApi>(mcp)`가 `@GET`/`@POST`/`@Path`/`@Query`/`@Body` 어노테이션을 스캔해 `api_list_endpoints` MCP 툴로 자동 공개합니다. 에이전트가 코드를 뒤지지 않고도 정확한 엔드포인트 경로와 파라미터를 바로 파악합니다.
  - **Ktor Client**: `HttpClient { installInAppMcp(mcp) }`가 `Send` 훅에서 요청을 가로채 논블로킹 코루틴 `delay(...)`와 합성 응답을 반환합니다.
- **앱 재설치·재기동 생존**: Stateless 구조이므로 `./gradlew installDebug`나 `am force-stop` 직후에도 켜둔 Claude Code, Codex CLI, AGY 세션을 다시 연결할 필요가 없습니다.
- **실무용 안전장치 내장**: `127.0.0.1` 루프백 전용 바인딩, 브라우저 `Origin` 헤더 `403 Forbidden` 기본 차단, 멀티 에뮬레이터용 `requireInstanceId` 옵션, 포그라운드·UI 편집 충돌 방지를 위한 `executionGuard` 훅을 제공합니다.

## 모듈 구성

| Debug 아티팩트 | Release No-Op 아티팩트 | JAR 크기 | 역할 |
| --- | --- | ---: | --- |
| `inapp-mcp-core` | `inapp-mcp-core-no-op` | `67.1 KB` | 무의존성 루프백 MCP 서버, 커스텀 `tool(...)` DSL, 모킹·로그 저장소 |
| `inapp-mcp-okhttp` | `inapp-mcp-okhttp-no-op` | `5.4 KB` | `McpOkHttpInterceptor` 및 `OkHttpClient.Builder.addInAppMcp(mcp)` |
| `inapp-mcp-retrofit` | `inapp-mcp-retrofit-no-op` | `9.4 KB` | `RetrofitEndpointScanner` 및 `Retrofit.createWithInAppMcp<T>(mcp)` (`okhttp` 포함) |
| `inapp-mcp-ktor` | `inapp-mcp-ktor-no-op` | `10.1 KB` | Ktor Client 3.x용 `McpKtorPlugin` 및 `HttpClientConfig.installInAppMcp(mcp)` |

## 빠른 시작

> 아직 Maven Central에는 배포 전입니다. 저장소 루트에서 `./gradlew publishToMavenLocal`을 실행한 뒤 `mavenLocal()`로 바로 시험해볼 수 있습니다.

### 1. 의존성 추가 (`debug` + `release` no-op)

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

*(Retrofit 없이 OkHttp만 쓴다면 `inapp-mcp-okhttp` / `inapp-mcp-okhttp-no-op`, 커스텀 툴만 필요하다면 `inapp-mcp-core` / `inapp-mcp-core-no-op`만 넣으면 됩니다.)*

### 2. `src/main`에 연결 (`debug` / `release` 동일 코드)

```kotlin
val mcp = InAppMcp.start(port = 8787) {
  serverName = "my-android-app"
  rejectOriginHeader = true
  // 선택: 멀티 에뮬레이터 환경에서 변경 툴에 instance_id 일치를 강제
  requireInstanceId = false
  // 선택: 백그라운드 상태나 디버그 메뉴 편집 중 변경 요청 차단
  executionGuard = { if (!isInForeground) "App is in background" else null }

  tool(
    name = "auth_auto_login",
    description = "로그인 화면을 건너뛰고 member 또는 vip 계정으로 즉시 로그인합니다.",
    schema = {
      string("role", description = "member 또는 vip", required = true)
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

### 3. 포트 포워딩 및 AI 에이전트 등록

```sh
adb forward tcp:8787 tcp:8787

# Claude Code
claude mcp add --transport http myapp http://127.0.0.1:8787/mcp

# Codex CLI
codex mcp add myapp --url http://127.0.0.1:8787/mcp

# AGY (Antigravity CLI)
agy mcp add myapp http://127.0.0.1:8787/mcp
```

## 기본 제공 MCP 툴

`InAppMcpServer`는 사용자가 등록한 커스텀 `tool(...)` 외에 아래 7개 툴을 기본으로 제공합니다.

| 툴 이름 | 읽기 전용 | 설명 |
| --- | :---: | --- |
| `mcp_get_server_info` | 예 | `serverName`, `instanceId`, `pid`, `port`, 활성 모킹 수, 등록 엔드포인트 수, 하이브리드 앱 WebView CDP 소켓(`localabstract:webview_devtools_remote_<pid>`) 반환 |
| `api_list_endpoints` | 예 | `createWithInAppMcp` / `registerRetrofitService`로 등록된 Retrofit 엔드포인트 목록(HTTP 메서드, 경로, Path/Query 파라미터, Body 여부, `suspend` 반환 타입) 반환 |
| `api_set_mock` | 아니오 | 런타임 모킹 규칙 등록(`path`, `statusCode`, `body?`, `method?`, `delayMs?`, `contentType?`, `headers?`, 1회성 장애용 `times?`) |
| `api_clear_mocks` | 아니오 | 전체 모킹 규칙 또는 특정 `path` 모킹 규칙 제거 |
| `api_list_mocks` | 예 | 현재 활성화된 런타임 모킹 규칙 목록 조회 |
| `api_get_logs` | 예 | OkHttp / Ktor Client 어댑터가 기록한 최근 요청·응답 로그 조회(`limit`, `pathContains`, `onlyMocked`) |
| `api_clear_logs` | 아니오 | 메모리에 쌓인 네트워크 로그 초기화 |

## 보안과 안전장치

1. **루프백 전용 바인딩(`127.0.0.1`)**: `0.0.0.0`을 열지 않아 같은 Wi-Fi 망의 외부 기기에서 접근할 수 없습니다.
2. **브라우저 `Origin` 헤더 차단(`403 Forbidden`)**: `rejectOriginHeader = true`가 기본값이며, 로컬 웹 브라우저 스크립트의 DNS Rebinding·CSRF 요청을 원천 거부합니다.
3. **`instanceId` 검증과 `executionGuard`**: 멀티 에뮬레이터 환경에서는 `requireInstanceId = true`로 타겟 혼선을 막고, `executionGuard`에 포그라운드 여부나 디버그 메뉴 편집 상태를 연결해 충돌을 방지할 수 있습니다.
4. **Release DEX 0바이트 검증**: [`scripts/verify-release-dex.sh`](scripts/verify-release-dex.sh)로 `:sample-android` 릴리스 APK에 서버 런타임이 한 줄도 남지 않음을 자동 검증합니다.

## 검증하기

전체 라이브러리 단위·통합 테스트(코어 HTTP/JSON-RPC, `Origin` 차단, `requireInstanceId`, `executionGuard`, OkHttp + `MockWebServer`, Retrofit 어노테이션 스캐너, Ktor Client + `MockEngine`) 실행:

```sh
./gradlew test
```

`:sample-android`의 `debug`/`release` APK 빌드 및 릴리스 DEX 무유출 감사 실행:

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

## 참고 자료

- [Kez Lab: 앱 안에 MCP 서버를 띄워 AI 에이전트로 자동로그인과 API 모킹 테스트하기](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/)
- [GO Tech Blog: iOSアプリにMCPサーバーを組み込み、AIエージェントからデバッグ機能を操作する](https://techblog.goinc.jp/entry/2026/12/20/090000)
- [Model Context Protocol: Transports (Streamable HTTP)](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)
- [Jetpack Compose 전체 데모 샘플 앱: kez-lab/android-inapp-mcp-sample](https://github.com/kez-lab/android-inapp-mcp-sample)

## 라이선스

[Apache License, Version 2.0](LICENSE) 라이선스를 따릅니다.
