package io.github.kezlab.taps.history

import android.app.Application
import io.github.kezlab.inappmcp.InAppMcpConfig
import io.github.kezlab.inappmcp.ToolResult

fun InAppMcpConfig.registerHistoryTools(app: Application) {
  val history = TapHistory(app)
  tool("history_total", "Read total taps across sessions.", readOnly = true) {
    ToolResult.json(mapOf("total" to history.total))
  }
}
