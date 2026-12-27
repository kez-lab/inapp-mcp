package io.github.kezlab.taps.history

import android.content.Context

class TapHistory(context: Context) {
  private val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)

  val total: Long get() = prefs.getLong("total", 0)

  fun recordTap() {
    prefs.edit().putLong("total", total + 1).apply()
  }
}
