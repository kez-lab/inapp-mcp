# One server, two Android modules

The sample uses the existing InApp MCP core API. Two Android libraries own their debug tools. The app registers both once before starting its server. Only the app's debug manifest selects a debug Application. The libraries need no startup provider, annotation processor or registration metadata.

## What to verify

| Action | Expected result |
| --- | --- |
| Start the debug app and list tools. | One `counter_status` and one `history_total` appear. |
| Tap once, then read both tools. | The active counter and the total each advance by one. |
| End the session and query the same process. | The counter returns a tool error. The history remains readable. |
| Open the activity again. | The session starts at zero. The total is unchanged. Both tool names are still present exactly once. |
| Build release. | The app keeps the counter and the history. It has no MCP dependency, server, debug Application or tool definitions. |

## Wire an existing project

1. Add `debugImplementation("io.github.kez-lab:inapp-mcp-core:0.3.0")` to the app and each participating Android library. This repository uses the local core project. Keep the app's normal module dependencies.
2. Define an `InAppMcpConfig` extension in each library's `src/debug`. The [counter](counter/src/debug/kotlin/io/github/kezlab/taps/counter/CounterTools.kt) resolves the resumed screen and an existing model on the main thread. The [history](history/src/debug/kotlin/io/github/kezlab/taps/history/HistoryTools.kt) reads one saved aggregate.
3. Call the extensions inside [DebugApplication](src/debug/kotlin/io/github/kezlab/taps/DebugApplication.kt). Select that class and request INTERNET in the [app debug manifest](src/debug/AndroidManifest.xml). If you already have an Application, retain its initialization in the debug variant. Give every tool a unique name.

```kotlin
InAppMcp.start(port = 8788) {
  registerCounterTools(this@DebugApplication)
  registerHistoryTools(this@DebugApplication)
}
```

Keep the callback for the process lifetime. Resolve a screen only during a call. Match the UI's actual ViewModelStore owner and key. Return a tool error when the screen is unavailable. Avoid capturing a ViewModel or its flow at registration.

## Run the example

From the repository root, use a test emulator and choose its serial.

```sh
./gradlew :sample-multimodule:assembleDebug :sample-multimodule:assembleRelease
device=emulator-5554
android run --device="$device" --apks=sample-multimodule/build/outputs/apk/debug/sample-multimodule-debug.apk --activity=io.github.kezlab.taps.counter.CounterActivity
port=$(adb -s "$device" forward tcp:0 tcp:8788)
echo "http://127.0.0.1:$port/mcp"
```

Connect an MCP client to the printed URL. Call both tools with empty arguments. Select **Add a tap**, then **End session**. Reopen Tap Counter from the launcher. If Android kills the process, reconnect before retrying. Remove the forward with `adb -s "$device" forward --remove "tcp:$port"`.

## 한국어 가이드

앱과 참여하는 각 Android 라이브러리에서 코어를 `debugImplementation`으로 추가한다. 각 모듈의 `src/debug`에 등록 함수를 두고 앱의 `DebugApplication`에서 한 번씩 호출한다. 앱의 디버그 매니페스트에만 Application과 인터넷 권한을 선언한다. 모듈별 초기화 메타데이터나 KSP는 필요 없다.

- 화면 모듈의 `counter_status`는 호출할 때마다 메인 스레드에서 현재 화면의 기존 ViewModel을 찾는다. 화면과 동일한 소유자와 키를 사용한다. 화면이 없으면 도구 오류를 반환하고 새 모델을 만들지 않는다.
- 데이터 모듈의 `history_total`은 화면이 닫혀도 저장된 합계를 읽는다. 등록할 때 Activity나 ViewModel을 붙잡아 두지 않는다.
- 위 명령으로 실행 후 출력된 주소를 MCP 클라이언트에 연결한다. **Add a tap**을 누르면 두 값이 1씩 늘어난다. **End session**을 누르면 화면 조회만 실패한다. 앱을 다시 열면 세션은 0부터 시작하고 누적값은 유지된다.
