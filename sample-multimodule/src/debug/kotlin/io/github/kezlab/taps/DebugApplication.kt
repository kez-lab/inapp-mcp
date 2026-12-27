package io.github.kezlab.taps

import android.app.Application
import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.taps.counter.registerCounterTools
import io.github.kezlab.taps.history.registerHistoryTools

class DebugApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    InAppMcp.start(port = 8788) {
      serverName = "tap-counter"
      requireInstanceId = true
      registerCounterTools(this@DebugApplication)
      registerHistoryTools(this@DebugApplication)
    }
  }
}
