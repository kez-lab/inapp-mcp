<p align="center">
  <img src="docs/assets/banner.svg" width="100%" alt="inapp-mcp — OkHttp, Retrofit, Ktor Client, Room, SharedPreferences용 순수 In-App MCP 서버 라이브러리">
</p>

<p align="center">
  <a href="https://central.sonatype.com/artifact/io.github.kez-lab/inapp-mcp-core"><img src="https://img.shields.io/maven-central/v/io.github.kez-lab/inapp-mcp-core?label=Maven%20Central" alt="Maven Central"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue.svg" alt="Apache 2.0"></a>
</p>

<p align="center">
  <a href="README.md">English</a> &nbsp;·&nbsp; <strong>한국어</strong>
  &nbsp; / &nbsp; <a href="#모듈-구성">모듈 구성</a> &nbsp;·&nbsp; <a href="#컨텍스트-절약-compact-mcp-vs-zero-context-cli">컨텍스트 절약</a> &nbsp;·&nbsp; <a href="#빠른-시작">빠른 시작</a> &nbsp;·&nbsp; <a href="#기본-제공-툴">기본 툴</a> &nbsp;·&nbsp; <a href="#보안과-안전장치">안전장치</a> &nbsp;·&nbsp; <a href="#검증하기">검증하기</a>
</p>

**inapp-mcp**는 외부 호스트 도구가 접근할 수 없는 **앱 프로세스 내부 3대 제어면**만 순수하게 열어주는 Chucker식 경량 **In-App MCP 서버** 라이브러리입니다.

1. **네트워크** — **OkHttp**, **Retrofit**, **Ktor Client** 드롭인 어댑터
2. **로컬 저장소** — **Room / SQLite** (쓰기 시 `InvalidationTracker` 자동 갱신), **SharedPreferences**, **AndroidX DataStore** (Preferences·Typed 지원, 민감 키 자동 마스킹)
3. **도메인 액션** — 자동 로그인, 피처 플래그, 메모리 상태용 커스텀 `tool(...)` DSL

약 10 MB에 달하는 Ktor Server 의존성 트리를 끌어오지 않고, `:inapp-mcp-core`가 **76.7 KB 무의존성 루프백 HTTP/1.1 서버**(`127.0.0.1`)를 직접 띄웁니다. `release` 빌드에서는 `*-no-op` 아티팩트가 자동 치환되어 배포 APK DEX에 MCP 서버 코드가 **0바이트**만 남습니다.

> 관련 자료: [블로그 제작 기록](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/) &nbsp;·&nbsp; [Jetpack Compose 데모 샘플 앱](https://github.com/kez-lab/android-inapp-mcp-sample) &nbsp;·&nbsp; [Zero-Context 에이전트 스킬 (`docs/SKILL.md`)](docs/SKILL.md)

## 특징

- **외부 서버 의존성 0개 (`76.7 KB` 코어 JAR)**: 순수 `java.net.ServerSocket` + 내장 RFC 8259 JSON 파서로 MCP `2025-11-25` Stateless Streamable HTTP를 직접 구현했습니다. Ktor Server, `kotlinx-serialization`, Kotlin 메타데이터 버전 충돌이 발생하지 않습니다.
- **MCP 컨텍스트 폭탄 해결**: 툴이 20개 이상 늘어나도 상시 컨텍스트를 ~250토큰으로 고정하는 **`ToolExposureMode.COMPACT` (2-tool 모드)**와, MCP 상시 등록 없이 `curl` + `jq`로 호출하는 **Zero-Context CLI (`/actions` + [`docs/SKILL.md`](docs/SKILL.md))**를 동시에 지원합니다.
- **Chucker식 `*-no-op` 치환**: `debugImplementation`과 `releaseImplementation`만 선언하면 `src/debug` / `src/release` 분기 보일러플레이트 없이 `src/main` 코드를 그대로 씁니다.
- **네트워크 + 로컬 저장소 어댑터**:
  - **OkHttp**: `addInAppMcp(mcp)` 한 줄로 런타임 상태 코드, 응답 본문, 헤더, 지연(`delayMs`), 1회성 장애(`times`) 모킹, hold/release 응답 전달 제어, 로그 기록. 대기 중 `Call.cancel()`·스레드 인터럽트·기한을 감지합니다.
  - **Retrofit**: `retrofit.createWithInAppMcp<MyApi>(mcp)`가 `@GET`/`@POST`/`@Path`/`@Query`/`@Body`를 스캔해 `api_list_endpoints`로 자동 공개하고 OkHttp 어댑터를 통해 held 응답과 호출 취소를 지원.
  - **Ktor Client**: `HttpClient { installInAppMcp(mcp) }`가 `Send` 훅에서 논블로킹 코루틴 `delay(...)`와 합성 응답을 반환하며, 코루틴 중단 기반 hold/release 중 취소 시 대기 등록을 제거.
  - **Room / SQLite**: `registerRoomDatabase` / `registerSqliteDatabase`로 테이블 스키마 조회(`db_list_tables`), 안전한 읽기 쿼리(`db_query`), 옵트인 쓰기(`db_execute` + Room `InvalidationTracker` 자동 갱신) 제공.
  - **SharedPreferences**: `registerSharedPreferences`로 플래그 조회·수정 시 `*token*`, `*secret*`, `*password*`, `*auth*`, `*cookie*`, `*session*` 키 값을 자동 마스킹.
  - **AndroidX DataStore**: `registerPreferencesDataStore` / `registerTypedDataStore`로 Preferences(`string`, `int`, `long`, `float`, `double`, `boolean`, `stringSet`, `byteArray`) 및 Typed/Proto DataStore를 민감 키 자동 마스킹·타임아웃 가드와 함께 조회·수정하고, `Flow` / Compose UI에 즉시 반영.
- **재설치 생존 + Logcat 안내 배너**: 앱을 재빌드해도 Stateless로 즉시 재연결되며, 시작 시 Logcat(`I/InAppMcp`)에 바인딩 포트, `instanceId`, 바로 복사할 `adb forward` 명령을 1줄로 출력합니다.

## 컨텍스트 절약: `COMPACT` MCP vs Zero-Context CLI

네트워크·DB·Prefs·커스텀 툴이 합쳐져 20개 이상이 되면 일반 MCP `tools/list`는 매 턴 2,500~4,000토큰을 고정 소모합니다. `inapp-mcp`는 같은 인앱 서버 하나로 두 가지 해법을 모두 제공합니다.

| 연결 방식 | 평상시 컨텍스트 | 추천 환경 | 사용 방법 |
| --- | :---: | --- | --- |
| **Zero-Context CLI (`SKILL.md` + `/actions`)** | **~40 tokens** | Claude Code, Codex CLI, AGY (터미널 + `jq` 필터링) | [`docs/SKILL.md`](docs/SKILL.md)를 `.agents/skills/inapp-mcp/SKILL.md`에 복사 후 `GET /actions`, `POST /actions/{name}` 호출 |
| **MCP `COMPACT` 모드 (2-tool)** | **~250 tokens** | Cursor, Claude Desktop, MCP 전용 클라이언트 | `toolExposureMode = ToolExposureMode.COMPACT` 설정 → `inapp_discover` + `inapp_call` 딱 2개만 노출 |
| **MCP `FULL` 모드 (기본값)** | 툴 수에 비례 | 툴 개수가 적거나 개별 스키마 직접 노출이 필요할 때 | 기본 `ToolExposureMode.FULL` |

## 모듈 구성

| Debug 아티팩트 | Release No-Op 아티팩트 | 크기 (`0.2.0`) | 역할 |
| --- | --- | ---: | --- |
| `inapp-mcp-core` | `inapp-mcp-core-no-op` | `76.7 KB` | 무의존성 루프백 MCP + `/actions` 서버, `COMPACT` 2-tool 모드, 커스텀 `tool(...)` DSL |
| `inapp-mcp-okhttp` | `inapp-mcp-okhttp-no-op` | `5.4 KB` | `McpOkHttpInterceptor` 및 `OkHttpClient.Builder.addInAppMcp(mcp)` |
| `inapp-mcp-retrofit` | `inapp-mcp-retrofit-no-op` | `9.4 KB` | `RetrofitEndpointScanner` 및 `Retrofit.createWithInAppMcp<T>(mcp)` (`okhttp` 포함) |
| `inapp-mcp-ktor` | `inapp-mcp-ktor-no-op` | `10.1 KB` | Ktor Client 3.x용 `McpKtorPlugin` 및 `HttpClientConfig.installInAppMcp(mcp)` |
| `inapp-mcp-room` | `inapp-mcp-room-no-op` | `31.5 KB` | `registerRoomDatabase`, `registerSupportSqliteDatabase`, `registerSqliteDatabase` (`db_*` 툴) |
| `inapp-mcp-prefs` | `inapp-mcp-prefs-no-op` | `21.2 KB` | `registerSharedPreferences` (`prefs_*` 툴, 민감 키 자동 마스킹) |
| `inapp-mcp-datastore` | `inapp-mcp-datastore-no-op` | `68.0 KB` | `registerPreferencesDataStore` · `registerTypedDataStore` (`datastore_*` 툴, 민감 키 마스킹·`Flow` 즉시 반영, DataStore 1.1+) |
| `inapp-mcp-gradle-plugin` | *(`*-no-op` 자동 주입)* | `Gradle Plugin` | `io.github.kez-lab.inapp-mcp` — 모든 Android `buildType`에 실구현 / `*-no-op` 자동 연결 |

## 빠른 시작

[Maven Central](https://central.sonatype.com/search?q=g%3Aio.github.kez-lab+inapp-mcp) (`mavenCentral()`)에 정식 배포되어 있습니다.

### 1. 의존성 추가

#### 방법 A: Gradle Plugin 사용 (권장 — `*-no-op` 수동 짝 맞추기 불필요)

`debug`(또는 지정한 `enabledBuildTypes`)에는 실구현을, `release` 및 모든 커스텀 `buildType`(`staging`, `qa`, `benchmark` 등)에는 `*-no-op`을 자동 주입합니다. 실수로 `release`를 활성화하려 하면 기본 안전장치가 빌드를 즉시 차단합니다.

```kotlin
// settings.gradle.kts의 pluginManagement { repositories { mavenCentral() } } 필요
plugins {
  id("com.android.application")
  id("io.github.kez-lab.inapp-mcp") version "<version>"
}

inAppMcp {
  // 선택: 기본값은 setOf("debug"), 나머지 모든 buildType은 자동으로 *-no-op 주입
  // enableForBuildTypes("debug", "qa")

  retrofit() // 또는 okhttp()
  ktor()
  room()
  prefs()
  datastore()
}
```

#### 방법 B: 수동 의존성 추가 (`debug` + `release` no-op)

```kotlin
dependencies {
  // 네트워크 (Retrofit+OkHttp, OkHttp 단독, Ktor 중 필요한 것 선택)
  debugImplementation("io.github.kez-lab:inapp-mcp-retrofit:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-retrofit-no-op:0.2.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-ktor:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-ktor-no-op:0.2.0")

  // 로컬 저장소 (선택)
  debugImplementation("io.github.kez-lab:inapp-mcp-room:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-room-no-op:0.2.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-prefs:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-prefs-no-op:0.2.0")

  debugImplementation("io.github.kez-lab:inapp-mcp-datastore:0.2.0")
  releaseImplementation("io.github.kez-lab:inapp-mcp-datastore-no-op:0.2.0")
}
```

### 2. `src/main`에 연결 (`debug` / `release` 동일 코드)

```kotlin
val mcp = InAppMcp.start(port = 8787) {
  serverName = "my-android-app"
  toolExposureMode = ToolExposureMode.COMPACT // MCP tools/list를 메타 툴 2개(~250토큰)로 고정
  rejectOriginHeader = true
  requireInstanceId = false
  executionGuard = { if (!isInForeground) "App is in background" else null }

  tool(
    name = "auth_auto_login",
    description = "로그인 화면을 건너뛰고 member 또는 vip 계정으로 즉시 로그인합니다.",
    schema = { string("role", description = "member 또는 vip", required = true) },
  ) { args ->
    val role = args.requireString("role")
    authStore.forceLogin(role)
    ToolResult.text("Signed in as $role")
  }
}

// 네트워크
val okHttp = OkHttpClient.Builder().addInAppMcp(mcp).build()
val retrofit = Retrofit.Builder().baseUrl("https://api.example.com/api/v1/").client(okHttp).build()
val orderApi = retrofit.createWithInAppMcp<OrderApi>(mcp)
val ktorClient = HttpClient(CIO) { installInAppMcp(mcp) }

// 로컬 저장소
mcp.registerRoomDatabase("app-db", appDatabase) {
  allowWrite = false // 기본 읽기 전용. true 설정 시 db_execute + Room InvalidationTracker 자동 갱신
  redactedTables = setOf("auth_tokens")
  redactedColumns = setOf("password_hash")
}
mcp.registerSharedPreferences(context = this, prefsName = "app_flags")
mcp.registerPreferencesDataStore("user_settings", userSettingsDataStore)
```

### 3. Zero-Context CLI 또는 MCP로 연결

```sh
adb forward tcp:8787 tcp:8787

# 방법 A: Zero-Context CLI (MCP 등록 불필요, docs/SKILL.md와 함께 사용)
curl -sf http://127.0.0.1:8787/actions | jq .
curl -sf -X POST http://127.0.0.1:8787/actions/db_query \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT * FROM orders LIMIT 10"}' | jq '.result.rows'

# 방법 B: 표준 MCP (COMPACT 모드로 상시 컨텍스트 ~250토큰 고정)
claude mcp add --transport http myapp http://127.0.0.1:8787/mcp
codex mcp add myapp --url http://127.0.0.1:8787/mcp
agy mcp add myapp http://127.0.0.1:8787/mcp
```

## Held 응답 (Hold & Release)

디버그 에이전트가 매칭된 **모의 응답**을 보류하고, 독립적인 다른 요청이 세션 만료(예: 401 → 로그아웃)를 확인한 뒤 첫 응답을 원하는 순서로 전달할 수 있습니다. OkHttp, Retrofit(OkHttp 경유), Ktor Client 3.x에서 동작합니다. 실서버 응답 가로채기, 원본 요청 재전송, 임의의 성공 응답 생성은 하지 않습니다.

```sh
# 1. A 포착: 해제할 때까지 GET /api/v1/orders 모의 응답 보류 (times 기본 1, timeoutMs 기본 30000)
curl -sf -X POST http://127.0.0.1:8787/actions/api_set_mock -H 'Content-Type: application/json' \
  -d '{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"times":1,"timeoutMs":30000}'

# 2. 앱에서 요청 A 시작 후 holdId 조회 (path는 마스킹, 본문·헤더·전체 URL은 제외)
curl -sf -X POST http://127.0.0.1:8787/actions/api_list_held -d '{}'

# 3. A 포착 후에만 같은 경로에 B 등록 (규칙만 교체, A의 보류 복사본은 유지)
curl -sf -X POST http://127.0.0.1:8787/actions/api_set_mock -H 'Content-Type: application/json' \
  -d '{"method":"GET","path":"/api/v1/orders","statusCode":401,"times":1}'

# 4. A 해제 (생략한 필드는 포착 시점 값 유지)
curl -sf -X POST http://127.0.0.1:8787/actions/api_release_held -H 'Content-Type: application/json' \
  -d '{"holdId":"<A holdId>","statusCode":200,"body":"{\"id\":\"OLD-42\"}"}'
```

동작 규칙:

- `hold` 기본값은 `false`. `hold=true`면 `times` 기본값은 `1`, `timeoutMs` 기본값은 `30000`(허용 `1..60000`)입니다. 양수 `delayMs`는 `hold=true`와 함께 쓸 수 없습니다.
- 서버당 동시 보류는 1건입니다. 두 번째 보류는 규칙을 소비하지 않고 명시적으로 실패하며, 다른 일반 요청과 모킹은 계속 진행됩니다. A가 대기하는 동안 B가 시작될 수 있도록 클라이언트의 호스트별 동시성(OkHttp 기본 5)과 호출 타임아웃을 확인하세요. `timeoutMs`는 상한이며 진행 보장이 아닙니다.
- 정상 `api_release_held`만 모의 응답을 전달합니다. 시간 초과는 타임아웃 오류, 경로 정리·서버 종료·클라이언트 취소/인터럽트는 응답 없이 취소로 끝납니다.
- `api_list_held`는 `holdId`, `method`, 마스킹한 `path`, `elapsedMs`, `remainingMs`만 반환합니다. `api_release_held` 입력 검증 오류는 대기를 유지하며, 중복·만료·취소·미존재 ID는 명시적 오류를 반환합니다.
- `api_clear_mocks`는 기존 경로 선택 의미를 유지하면서 소진된 1회성 규칙의 대기 건까지 취소하고 `clearedRules` / `cancelledHolds`를 반환합니다.
- `FULL`, `COMPACT`(`inapp_discover` / `inapp_call`), `/actions`는 동일한 권한 검사(`instanceId`, `executionGuard`)와 입력 검증을 거칩니다.

## 기본 제공 툴

| 모듈 | 툴 이름 | 읽기 전용 | 설명 |
| --- | --- | :---: | --- |
| `core` (`COMPACT`) | `inapp_discover`, `inapp_call` | 예 / 아니오 | `ToolExposureMode.COMPACT` 시 노출되는 2-tool Progressive Disclosure 게이트웨이 |
| `core` | `mcp_get_server_info` | 예 | `serverName`, `instanceId`, `pid`, `port`, `toolExposureMode`, 툴/모킹 수, `webviewDevtoolsSocket` 반환 |
| `core` / `okhttp` / `retrofit` / `ktor` | `api_list_endpoints`, `api_set_mock`, `api_list_held`, `api_release_held`, `api_clear_mocks`, `api_list_mocks`, `api_get_logs`, `api_clear_logs` | 혼합 | Retrofit 엔드포인트 조회, 런타임 모킹(`statusCode`, `body`, `delayMs`, `times`, `hold`, `timeoutMs`), held 응답 조회·해제, 네트워크 로그 조회 |
| `room` | `db_list_databases`, `db_list_tables`, `db_query`, `db_execute` | 혼합 | 테이블·DDL 스키마 조회, 읽기 전용 SQL 쿼리, 옵트인 쓰기 + Room `InvalidationTracker` 자동 갱신 |
| `prefs` | `prefs_list_files`, `prefs_get_all`, `prefs_set`, `prefs_remove` | 혼합 | 민감 키 자동 마스킹 조회, 타입별 쓰기(`string/int/long/float/boolean`), 가드된 `clearAll` |
| `datastore` | `datastore_list_stores`, `datastore_get_all`, `datastore_set`, `datastore_remove` | 혼합 | Preferences·Typed DataStore 민감 키 자동 마스킹 조회, 타입별 쓰기(`stringSet`/`byteArray` 포함), 가드된 `clearAll`, `Flow` 즉시 반영 |

## 보안과 안전장치

1. **루프백 전용 바인딩(`127.0.0.1`)**: `0.0.0.0`을 열지 않아 같은 Wi-Fi 망 외부 기기에서 접근 불가.
2. **브라우저 `Origin` 헤더 차단(`403 Forbidden`)**: `/health`, `/mcp`, `/actions/*` 전 경로에 일괄 적용해 DNS Rebinding·CSRF 차단.
3. **SQL · Prefs · DataStore 기본 안전장치**:
   - `inapp-mcp-room`: 기본 **`allowWrite = false`**, **`allowDdl = false`**, 멀티 스테이트먼트(`;`) 차단, `redactedTables` 접근 차단, `redactedColumns` 값 마스킹.
   - `inapp-mcp-prefs` · `inapp-mcp-datastore`: `token`, `secret`, `password`, `auth`, `cookie`, `session`, `api_key` 포함 키 자동 마스킹, `clearAll` 기본 비활성화 (DataStore는 `operationTimeoutMs` 및 Typed Store 중첩 맵 재귀 마스킹 포함).
4. **`instanceId` 검증과 `executionGuard`**: `FULL`/`COMPACT` MCP 호출과 `POST /actions/{name}` 모두에 동일하게 적용.
5. **Release DEX 0바이트 검증**: [`scripts/verify-release-dex.sh`](scripts/verify-release-dex.sh)로 릴리스 APK 무유출 자동 검증.

## 검증하기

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

## 참고 자료

- [Kez Lab: 앱 안에 MCP 서버를 띄워 AI 에이전트로 자동로그인과 API 모킹 테스트하기](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/)
- [GO Tech Blog: iOSアプリにMCPサーバーを組み込み、AIエージェントからデバッグ機能を操作する](https://techblog.goinc.jp/entry/2026/12/20/090000)
- [Model Context Protocol: Transports (Streamable HTTP)](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)
- [Jetpack Compose 전체 데모 샘플 앱: kez-lab/android-inapp-mcp-sample](https://github.com/kez-lab/android-inapp-mcp-sample)

## 라이선스

[Apache License, Version 2.0](LICENSE) 라이선스를 따릅니다.
