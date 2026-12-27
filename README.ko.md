<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/banner-light.svg">
    <img src="docs/assets/banner-dark.svg" width="100%" alt="inapp-mcp — Android 및 JVM 앱용 순수 In-App MCP 및 HTTP /actions 서버 라이브러리">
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
  <a href="README.md">English</a> &nbsp;·&nbsp; <strong>한국어</strong>
  <br>
  <a href="#동작-데모">데모</a> &nbsp;·&nbsp;
  <a href="#아키텍처">아키텍처</a> &nbsp;·&nbsp;
  <a href="#컨텍스트-절약-compact-mcp-vs-zero-context-cli">컨텍스트 절약</a> &nbsp;·&nbsp;
  <a href="#빠른-시작">빠른 시작</a> &nbsp;·&nbsp;
  <a href="#보류-목-응답-hold--release">Hold &amp; Release</a> &nbsp;·&nbsp;
  <a href="#모듈-구성">모듈 구성</a> &nbsp;·&nbsp;
  <a href="#기본-제공-툴">기본 툴</a> &nbsp;·&nbsp;
  <a href="#보안과-안전장치">안전장치</a>
</p>

<br>

**inapp-mcp**는 외부 호스트 도구가 접근할 수 없는 **앱 프로세스 내부 3대 제어면(네트워크 · 로컬 저장소 · 도메인 액션)**을 AI 코딩 에이전트에게 순수하게 열어주는 Chucker식 경량 **In-App MCP & HTTP `/actions` 서버** 라이브러리입니다.

약 10 MB에 달하는 Ktor Server 의존성 트리를 끌어오지 않고, `:inapp-mcp-core`가 **`145.0 KB` (`0.3.1`) 무의존성 `java.net.ServerSocket` 루프백 서버**(`127.0.0.1`)를 직접 띄웁니다. `release` 및 기타 빌드 타입에서는 Gradle 플러그인이 `*-no-op` 아티팩트로 자동 치환해 배포 APK DEX에 MCP 서버 코드가 **`0바이트`**만 남습니다.

> 관련 자료: [블로그 제작 기록](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/) &nbsp;·&nbsp; [Jetpack Compose 샘플 앱 (`sample-android`)](sample-android) &nbsp;·&nbsp; [Zero-Context 에이전트 스킬 (`docs/SKILL.md`)](docs/SKILL.md)

---

## 동작 데모

<p align="center">
  <img src="docs/assets/demo.gif" width="96%" alt="inapp-mcp Android 에뮬레이터 실구동 데모: VIP 자동 로그인, Room SQLite 행 삽입 및 UI 즉시 갱신, HTTP 500 장애 모킹, HTTP 200 복구">
</p>

<p align="center">
  <sub>실제 Android 디버그 에뮬레이터를 <code>POST /actions/*</code>로 제어하는 과정 — <code>auth_auto_login</code> → <code>db_execute</code> (Compose UI 즉시 갱신) → <code>api_set_mock (500)</code> → <code>api_set_mock (200)</code>.</sub>
</p>

---

## 아키텍처

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/architecture-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/architecture-light.svg">
    <img src="docs/assets/architecture-dark.svg" width="100%" alt="inapp-mcp 아키텍처: 호스트 AI 에이전트가 adb forward를 거쳐 디버그 앱 루프백 서버의 네트워크, 로컬 저장소, 도메인 액션 제어면에 연결되며 릴리스 빌드는 0바이트 no-op으로 치환">
  </picture>
</p>

### 왜 `inapp-mcp`인가요?

| 특징 | 상세 내용 |
| --- | --- |
| **외부 서버 의존성 0개** | 순수 `java.net.ServerSocket` + 내장 RFC 8259 JSON 파서로 MCP `2025-11-25` Stateless Streamable HTTP를 직접 구현했습니다(`0.3.1` 코어 JAR `145.0 KB`). Ktor Server, `kotlinx-serialization`, Kotlin 메타데이터 버전 충돌이 발생하지 않습니다. |
| **앱 내부 3대 제어면 통합** | **네트워크**(OkHttp · Retrofit · Ktor Client 3.x 모킹, 지연, Hold & Release, 로그), **로컬 저장소**(Room/SQLite `InvalidationTracker` 자동 갱신, SharedPreferences, AndroidX DataStore Preferences·Typed/Proto `Flow` 즉시 반영 및 민감 키 마스킹), **도메인 액션**(Kotlin `tool(...)` DSL)을 한 번에 연결합니다. |
| **Chucker식 `*-no-op` 드롭인** | `src/main`에 단 한 번만 연결하면 됩니다. `io.github.kez-lab.inapp-mcp` Gradle 플러그인이 `debug`에는 실구현을, `release`와 커스텀 `buildType`에는 `*-no-op` 스텁을 자동 연결해 배포 DEX에 **`0 B`**만 남깁니다. |
| **MCP 컨텍스트 폭탄 해결** | 툴이 20개 이상 늘어나도 상시 컨텍스트를 ~250토큰으로 고정하는 **`ToolExposureMode.COMPACT` (2-tool 모드)**와, MCP 등록 없이 `curl` + `jq`로 호출하는 **Zero-Context CLI (`/actions` + [`docs/SKILL.md`](docs/SKILL.md), ~40토큰)**를 모두 지원합니다. |
| **재설치 생존 + Logcat 안내** | 앱을 재빌드하거나 `am force-stop` 해도 Stateless로 즉시 재연결되며, 시작 시 Logcat(`I/InAppMcp`)에 바인딩 포트, `instanceId`, 복사 가능한 `adb forward` 명령을 1줄로 출력합니다. |

---

## 컨텍스트 절약: `COMPACT` MCP vs Zero-Context CLI

네트워크 · DB · Prefs · 커스텀 툴이 합쳐져 20개 이상이 되면 일반 MCP `tools/list`는 매 턴 **2,500~4,000토큰**을 고정 소모합니다. `inapp-mcp`는 같은 인앱 서버 하나로 두 가지 해법을 모두 제공합니다.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/context-efficiency-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/context-efficiency-light.svg">
    <img src="docs/assets/context-efficiency-dark.svg" width="100%" alt="턴당 평상시 컨텍스트 소모 비교: 일반 MCP FULL 2500~4000토큰, COMPACT 250토큰(-92%), Zero-Context CLI 40토큰(-99%)">
  </picture>
</p>

| 연결 방식 | 평상시 컨텍스트 | 추천 환경 | 사용 방법 |
| --- | :---: | --- | --- |
| **Zero-Context CLI (`SKILL.md` + `/actions`)** | **~40 tokens** | Claude Code, Codex CLI, AGY (터미널 + `jq` 필터링) | [`docs/SKILL.md`](docs/SKILL.md)를 `.agents/skills/inapp-mcp/SKILL.md`에 복사 후 `GET /actions`, `POST /actions/{name}` 호출 |
| **MCP `COMPACT` 모드 (2-tool)** | **~250 tokens** | Cursor, Claude Desktop, MCP 전용 클라이언트 | `toolExposureMode = ToolExposureMode.COMPACT` 설정 → `inapp_discover` + `inapp_call` 딱 2개만 노출 |
| **MCP `FULL` 모드 (기본값)** | 툴 수에 비례 | 툴 개수가 적거나 개별 스키마 직접 노출이 필요할 때 | 기본 `ToolExposureMode.FULL` |

---

## 빠른 시작

[Maven Central](https://central.sonatype.com/search?q=g%3Aio.github.kez-lab+inapp-mcp)에 배포되어 있습니다(`mavenCentral()`).

[디버그 전용 멀티 모듈 예제](sample-multimodule/README.md#한국어-가이드) · DebugApplication에서 한 번 등록하고 호출할 때마다 현재 화면을 조회합니다.

### 1. 의존성 추가

#### 방법 A: Gradle 플러그인 (권장 — `*-no-op` 수동 페어링 불필요)

`debug`(또는 지정한 `enabledBuildTypes`)에는 실구현을, `release`와 나머지 모든 커스텀 `buildType`(`staging`, `qa`, `benchmark` 등)에는 `*-no-op`을 자동 연결합니다. `release`는 기본으로 활성화를 거부합니다.

```kotlin
// settings.gradle.kts: pluginManagement { repositories { mavenCentral() } } 필요
plugins {
  id("com.android.application")
  id("io.github.kez-lab.inapp-mcp") version "0.3.1"
}

inAppMcp {
  // 선택: 기본값은 setOf("debug"), 그 외 모든 buildType에는 *-no-op 자동 연결
  // enableForBuildTypes("debug", "qa")

  retrofit() // 또는 okhttp()
  ktor()
  room()
  prefs()
  datastore()
}
```

<details>
<summary><strong>방법 B: 수동 의존성 연결 (<code>debugImplementation</code> + <code>releaseImplementation</code>)</strong></summary>

```kotlin
dependencies {
  // 네트워크 (Retrofit+OkHttp, OkHttp 단독, Ktor 중 필요한 것 선택)
  debugImplementation("io.github.kez-lab:inapp-mcp-retrofit:0.3.1")
  releaseImplementation("io.github.kez-lab:inapp-mcp-retrofit-no-op:0.3.1")

  debugImplementation("io.github.kez-lab:inapp-mcp-ktor:0.3.1")
  releaseImplementation("io.github.kez-lab:inapp-mcp-ktor-no-op:0.3.1")

  // 로컬 저장소 (선택)
  debugImplementation("io.github.kez-lab:inapp-mcp-room:0.3.1")
  releaseImplementation("io.github.kez-lab:inapp-mcp-room-no-op:0.3.1")

  debugImplementation("io.github.kez-lab:inapp-mcp-prefs:0.3.1")
  releaseImplementation("io.github.kez-lab:inapp-mcp-prefs-no-op:0.3.1")

  debugImplementation("io.github.kez-lab:inapp-mcp-datastore:0.3.1")
  releaseImplementation("io.github.kez-lab:inapp-mcp-datastore-no-op:0.3.1")
}
```

</details>

### 2. `src/main`에서 그대로 연결 (debug / release 동일 코드)

```kotlin
val mcp = InAppMcp.start(port = 8787) {
  serverName = "my-android-app"
  toolExposureMode = ToolExposureMode.COMPACT // MCP tools/list를 2개(~250토큰)로 고정
  rejectOriginHeader = true
  requireInstanceId = false
  executionGuard = { if (!isInForeground) "App is in background" else null }

  tool(
    name = "auth_auto_login",
    description = "로그인 화면을 건너뛰고 member 또는 vip 권한으로 즉시 로그인합니다.",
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
  allowWrite = false // 기본 읽기 전용; db_execute + Room 자동 UI 갱신이 필요하면 true
  redactedTables = setOf("auth_tokens")
  redactedColumns = setOf("password_hash")
}
mcp.registerSharedPreferences(context = this, prefsName = "app_flags")
mcp.registerPreferencesDataStore("user_settings", userSettingsDataStore)
```

### 3. Zero-Context CLI 또는 MCP로 연결

여러 에뮬레이터를 쓴다면 `python3 scripts/mcp_devices.py list`로 각 앱을 확인하세요. [기기 번호로 연결](docs/multiple-emulators.md)하면 에뮬레이터마다 다른 MCP URL을 받습니다. 기기 한 대는 아래처럼 연결합니다.

```sh
adb forward --no-rebind tcp:8787 tcp:8787

# 방법 A: Zero-Context CLI (MCP 상시 등록 없이 docs/SKILL.md와 함께 사용)
curl -sf http://127.0.0.1:8787/actions | jq .
curl -sf -X POST http://127.0.0.1:8787/actions/db_query \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT * FROM orders LIMIT 10"}' | jq '.result.rows'

# 방법 B: 표준 MCP (COMPACT 모드로 상시 컨텍스트를 ~250토큰으로 유지)
claude mcp add --transport http myapp http://127.0.0.1:8787/mcp
codex mcp add myapp --url http://127.0.0.1:8787/mcp
agy mcp add myapp http://127.0.0.1:8787/mcp
```

---

## 보류 목 응답 (Hold & Release)

재현하기 까다로운 동시성·레이스 컨디션을 결정적으로 검증할 수 있습니다. 일치한 목 응답(`요청 A`)을 잠시 보류한 뒤, 다른 요청(`요청 B`)이 `401` 세션 만료와 로그아웃을 먼저 트리거하도록 두고, 이후 `요청 A`를 해제해 **로그아웃 뒤에 도착한 지연(stale) 응답 방어 로직**을 테스트합니다.

**OkHttp**, **Retrofit**(OkHttp 경유), **Ktor Client 3.x**에서 동작하며 **목(mock) 응답만** 제어합니다. 실제 서버 응답을 가로채거나 재전송하지 않으며, 취소·만료 시 임의의 성공 응답을 만들어 내지도 않습니다.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/hold-release-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/hold-release-light.svg">
    <img src="docs/assets/hold-release-dark.svg" width="100%" alt="Hold & Release 시퀀스 다이어그램: 요청 A를 보류하고 요청 B가 HTTP 401로 로그아웃을 트리거한 뒤 요청 A의 지연 HTTP 200 응답을 해제">
  </picture>
</p>

```sh
# 1. 요청 A 보류 등록: 해제할 때까지 GET /api/v1/orders 보류 (times 기본값 1, timeoutMs 기본값 30000)
curl -sf -X POST http://127.0.0.1:8787/actions/api_set_mock -H 'Content-Type: application/json' \
  -d '{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"times":1,"timeoutMs":30000}'

# 2. 앱에서 요청 A를 시작하고 holdId를 조회 (path는 마스킹되며 body/headers/URL은 제외)
curl -sf -X POST http://127.0.0.1:8787/actions/api_list_held -d '{}'

# 3. A가 보류된 뒤에 같은 경로에 B용 401 목 등록 (이미 보류된 A의 복사본에는 영향 없음)
curl -sf -X POST http://127.0.0.1:8787/actions/api_set_mock -H 'Content-Type: application/json' \
  -d '{"method":"GET","path":"/api/v1/orders","statusCode":401,"times":1}'

# 4. A 해제 (생략한 필드는 보류 시점 값을 유지)
curl -sf -X POST http://127.0.0.1:8787/actions/api_release_held -H 'Content-Type: application/json' \
  -d '{"holdId":"<A holdId>","statusCode":200,"body":"{\"id\":\"OLD-42\"}"}'
```

<details>
<summary><strong>보류(Hold) 규칙 및 엣지 케이스 보장 사항</strong></summary>

- `hold` 기본값은 `false`입니다. `hold=true`일 때 `times` 기본값은 `1`, `timeoutMs` 기본값은 `30000`(허용 `1..60000`)이며, 양수 `delayMs`와 함께 쓸 수 없습니다.
- **서버당 동시 보류 1건**: 두 번째 보류 요청은 규칙을 소비하지 않고 명시적으로 실패하며, 무관한 요청과 일반 목은 계속 진행됩니다. A가 보류된 동안 B가 시작되려면 클라이언트의 호스트당 동시 요청 수가 1보다 커야 하고(OkHttp 기본값 5), 호출 타임아웃도 확인해야 합니다. `timeoutMs`는 진행 보장이 아니라 상한입니다.
- **명시적 해제 전용**: 보류 응답은 오직 `api_release_held`로만 전달됩니다. 시간 초과는 타임아웃 예외를 발생시키며, 경로 초기화·서버 종료·클라이언트 취소(`Call.cancel()`, 스레드 인터럽트, 코루틴 취소)는 응답을 전달하지 않고 보류를 취소합니다.
- **안전한 조회**: `api_list_held`는 `holdId`, `method`, 마스킹된 `path`, `elapsedMs`, `remainingMs`만 반환합니다. `api_release_held` 입력 검증 오류는 보류를 유지하며, 중복·만료·취소·미등록 ID 해제는 명시적 오류를 반환합니다.
- **정리**: `api_clear_mocks`는 경로 범위를 유지한 채 일치하는 보류 응답(1회성 규칙 소진 후 대기 중인 항목 포함)도 함께 취소하고 `clearedRules` / `cancelledHolds`를 반환합니다.
- **일관된 안전장치**: `FULL`, `COMPACT`(`inapp_discover` / `inapp_call`), `/actions` 모두 동일한 권한 검사(`instanceId`, `executionGuard`)와 입력 검증을 적용합니다.

</details>

---

## 인프로세스 상태 스냅샷 & 복원 (`state_*`)

에이전트가 3가지 에러 시나리오(예: HTTP `500` → 세션 만료 `401` → 로컬 캐시 오염)를 연속 검증할 때 `adb shell pm clear`를 쓰면 앱 프로세스와 `adb forward` 연결, 로그인 세션이 모두 초기화됩니다.

`inapp-mcp`는 이 문제를 **실행 중인 디버그 프로세스 내부**에서 해결합니다. 등록된 Room/SQLite, SharedPreferences, AndroidX DataStore, 그리고 선택적 인메모리 훅(`registerStateSnapshot`)이 자동으로 `state_snapshot` / `state_restore` 체크포인트에 참여합니다:

```kotlin
// registerRoomDatabase / registerSharedPreferences / registerPreferencesDataStore 호출 시 자동 참여.
// 선택적으로 인메모리 상태(예: auth role StateFlow)도 같은 체크포인트에 합류 가능:
mcp.registerStateSnapshot(
  name = "auth_role",
  capture = { currentRole.value },
  restore = { saved -> currentRole.value = saved },
)
```

```sh
# 1. 클린 베이스라인 1회 캡처 (민감 토큰·BLOB 원본은 프로세스 내부에만 유지, JSON 비노출)
curl -sf -X POST http://127.0.0.1:8787/actions/state_snapshot -d '{"name":"baseline"}' | jq .

# 2. 에러 시나리오 #1 -> #2 -> #3 사이마다 수 밀리초 만에 Room + Prefs + DataStore + HTTP 목 동시 롤백
curl -sf -X POST http://127.0.0.1:8787/actions/state_restore -d '{"name":"baseline"}' | jq .
```

- **열린 WAL Room DB 안전 복원**: `.db` 파일 덮어쓰기 대신 단일 `writableDatabase` 트랜잭션(`PRAGMA defer_foreign_keys = ON`, 원시 `ByteArray` BLOB·`sqlite_sequence` 보존, FTS 가상/섀도우 테이블 보호)으로 복원한 뒤 `InvalidationTracker` / `onWrite`를 즉시 갱신합니다.
- **SharedPreferences · DataStore 라이브 복원**: `editor.clear()`의 null-key 리스너 문제를 피하는 Diff 기반 동기 `SharedPreferences.Editor.commit()`(`Set<String>` 방어적 복사 포함)과 단일 `DataStore.edit`으로 활성 `Flow` / Compose 구독자를 즉시 갱신합니다.
- **민감정보 비노출 & 교차 스토어 원자성**: 마스킹 대상 토큰·테이블 원본을 LLM으로 내보내지 않고 인프로세스로 복구하며, 사전 `allowWrite` Fail-Fast 검증, 부분 실패 시 보상 롤백, `resetMocks = true`(기본값)로 잔여 HTTP 목·Hold 일괄 정리를 제공합니다.

---

## 모듈 구성

| Debug 아티팩트 | Release No-Op 아티팩트 | 크기 (`0.3.1`) | 역할 |
| --- | --- | ---: | --- |
| `inapp-mcp-core` | `inapp-mcp-core-no-op` | `145.0 KB` | 무의존성 루프백 MCP + `/actions` 서버, `COMPACT` 2-tool 모드, `state_*` 스냅샷, 커스텀 `tool(...)` DSL |
| `inapp-mcp-okhttp` | `inapp-mcp-okhttp-no-op` | `6.9 KB` | `McpOkHttpInterceptor` 및 `OkHttpClient.Builder.addInAppMcp(mcp)` (Hold/Release · `Call.cancel()` 지원) |
| `inapp-mcp-retrofit` | `inapp-mcp-retrofit-no-op` | `9.4 KB` | `RetrofitEndpointScanner` 및 `Retrofit.createWithInAppMcp<T>(mcp)` (`okhttp` 포함) |
| `inapp-mcp-ktor` | `inapp-mcp-ktor-no-op` | `20.2 KB` | Ktor Client 3.x용 `McpKtorPlugin` 및 `HttpClientConfig.installInAppMcp(mcp)` (논블로킹 `delay` · 코루틴 Hold) |
| `inapp-mcp-room` | `inapp-mcp-room-no-op` | `52.7 KB` | `registerRoomDatabase`, `registerSupportSqliteDatabase`, `registerSqliteDatabase` (`db_*` 툴 · 라이브 스냅샷) |
| `inapp-mcp-prefs` | `inapp-mcp-prefs-no-op` | `31.4 KB` | `registerSharedPreferences` (`prefs_*` 툴, 민감 키 자동 마스킹 · Diff 스냅샷) |
| `inapp-mcp-datastore` | `inapp-mcp-datastore-no-op` | `89.8 KB` | `registerPreferencesDataStore` · `registerTypedDataStore` (`datastore_*` 툴, 민감 키 마스킹 · `Flow` 즉시 반영 · 스냅샷) |
| `inapp-mcp-gradle-plugin` | *(`*-no-op` 자동 주입)* | `19.1 KB` | `io.github.kez-lab.inapp-mcp` — 모든 Android `buildType`에 실구현 / `*-no-op` 자동 연결 |

---

## 기본 제공 툴

| 모듈 | 툴 | 읽기 전용 | 설명 |
| --- | --- | :---: | --- |
| `core` (`COMPACT`) | `inapp_discover`, `inapp_call` | 예 / 아니오 | `toolExposureMode = ToolExposureMode.COMPACT` 시 노출되는 2-tool 게이트웨이 |
| `core` | `mcp_get_server_info` | 예 | `serverName`, `instanceId`, `pid`, `port`, `toolExposureMode`, 툴/로그 수, `webviewDevtoolsSocket` 반환 |
| `core` / `okhttp` / `retrofit` / `ktor` | `api_list_endpoints`, `api_set_mock`, `api_list_held`, `api_release_held`, `api_clear_mocks`, `api_list_mocks`, `api_get_logs`, `api_clear_logs` | 혼합 | Retrofit 엔드포인트 스캔, 런타임 목(`statusCode`, `body`, `delayMs`, `times`, `hold`, `timeoutMs`), 보류 응답 조회·해제, 네트워크 로그 |
| `room` | `db_list_databases`, `db_list_tables`, `db_query`, `db_execute` | 혼합 | 테이블/DDL 조회, 읽기 전용 SQL 쿼리, 옵트인 쓰기 및 Room `InvalidationTracker` 자동 갱신 |
| `prefs` | `prefs_list_files`, `prefs_get_all`, `prefs_set`, `prefs_remove` | 혼합 | 민감 키 자동 마스킹이 적용된 SharedPreferences 조회, 타입 지정 쓰기, 보호된 `clearAll` |
| `datastore` | `datastore_list_stores`, `datastore_get_all`, `datastore_set`, `datastore_remove` | 혼합 | Preferences · Typed DataStore 조회(민감 키 자동 마스킹), 타입 지정 쓰기(`stringSet` · `byteArray` 포함), 보호된 `clearAll`, `Flow` 즉시 반영 |
| `core` (`state`) | `state_snapshot`, `state_restore`, `state_list_snapshots`, `state_delete_snapshot` | 혼합 | Room/SQLite · SharedPreferences · DataStore · 커스텀 인메모리 상태(`registerStateSnapshot`) 통합 인프로세스 스냅샷 및 롤백 (잔여 HTTP 목/Hold 자동 정리) |

---

## 보안과 안전장치

1. **루프백 전용 바인딩 (`127.0.0.1`)**: `0.0.0.0`에 바인딩하지 않으므로 같은 Wi-Fi 네트워크의 다른 기기에서 접근할 수 없습니다.
2. **브라우저 `Origin` 헤더 차단 (`403 Forbidden`)**: `/health`, `/mcp`, `/actions/*` 전역에서 브라우저 탭의 DNS 리바인딩 / CSRF 요청을 차단합니다.
3. **SQL · Prefs · DataStore 안전 기본값**:
   - `inapp-mcp-room`은 기본 **`allowWrite = false`**, **`allowDdl = false`**이며, 다중 SQL 문(`;`), `redactedTables` 접근을 차단하고 `redactedColumns`를 마스킹합니다.
   - `inapp-mcp-prefs` · `inapp-mcp-datastore`는 `token`, `secret`, `password`, `auth`, `cookie`, `session`, `api_key` 포함 키를 자동 마스킹하며 `clearAll`은 기본 비활성입니다(DataStore는 `operationTimeoutMs` 및 Typed Store 중첩 맵 재귀 마스킹 포함).
4. **프로세스 `instanceId` 및 `executionGuard`**: `requireInstanceId = true` 및 `executionGuard` 검사가 `FULL` / `COMPACT` MCP와 `POST /actions/{name}` 양쪽에 동일하게 적용됩니다.
5. **Release DEX 0바이트 자동 검증**: [`scripts/verify-release-dex.sh`](scripts/verify-release-dex.sh)로 `:sample-android` 릴리스 APK DEX를 직접 검증합니다.

---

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

- [Kez Lab 블로그: 앱 안에 MCP 서버를 띄워 AI 에이전트로 자동로그인과 API 모킹 테스트하기](https://kez-lab.org/posts/android-inapp-mcp-server-agent-testing/)
- [GO Tech Blog (일본어): iOSアプリにMCPサーバーを組み込み、AIエージェントからデバッグ機能を操作する](https://techblog.goinc.jp/entry/2026/12/20/090000)
- [Model Context Protocol: Transports (Streamable HTTP)](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)
- [Jetpack Compose 전체 데모 샘플 앱 (ShopMcp): `sample-android/`](sample-android)

## 라이선스

[Apache License, Version 2.0](LICENSE) 라이선스를 따릅니다.
