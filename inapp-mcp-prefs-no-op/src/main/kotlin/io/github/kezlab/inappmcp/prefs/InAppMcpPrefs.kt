package io.github.kezlab.inappmcp.prefs

import android.content.Context
import android.content.SharedPreferences
import io.github.kezlab.inappmcp.InAppMcpServer

/**
 * Release no-op drop-in replacement for `:inapp-mcp-prefs`.
 * Exposes the identical public API with zero SharedPreferences inspection or runtime overhead.
 */
class McpPrefsConfig {
  var allowWrite: Boolean = true
  var allowClearAll: Boolean = false
  var redactedKeyPatterns: Set<String> = DEFAULT_REDACTED_PATTERNS

  companion object {
    val DEFAULT_REDACTED_PATTERNS: Set<String> = setOf(
      "token",
      "secret",
      "password",
      "passwd",
      "auth",
      "cookie",
      "session",
      "api_key",
      "apikey",
    )
  }
}

interface McpKeyValueStore {
  fun allEntries(): Map<String, Any?>
  fun putString(key: String, value: String)
  fun putInt(key: String, value: Int)
  fun putLong(key: String, value: Long)
  fun putFloat(key: String, value: Float)
  fun putBoolean(key: String, value: Boolean)
  fun remove(key: String)
  fun clearAll()
}

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerKeyValueStore(
  name: String,
  store: McpKeyValueStore,
  configure: McpPrefsConfig.() -> Unit = {},
) = Unit

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerSharedPreferences(
  name: String,
  preferences: SharedPreferences,
  configure: McpPrefsConfig.() -> Unit = {},
) = Unit

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerSharedPreferences(
  context: Context,
  prefsName: String,
  alias: String = prefsName,
  mode: Int = Context.MODE_PRIVATE,
  configure: McpPrefsConfig.() -> Unit = {},
) = Unit
