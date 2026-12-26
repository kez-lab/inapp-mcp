package io.github.kezlab.inappmcp.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.github.kezlab.inappmcp.InAppMcpServer

/**
 * Release no-op drop-in replacement for `:inapp-mcp-datastore`.
 * Exposes the identical public API with zero DataStore inspection or runtime overhead.
 */
class McpDataStoreConfig {
  var allowWrite: Boolean = true
  var allowClearAll: Boolean = false
  var redactedKeyPatterns: Set<String> = DEFAULT_REDACTED_PATTERNS
  var operationTimeoutMs: Long = 5_000L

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

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerPreferencesDataStore(
  name: String,
  dataStore: DataStore<Preferences>,
  configure: McpDataStoreConfig.() -> Unit = {},
) = Unit

@Suppress("UNUSED_PARAMETER")
fun <T> InAppMcpServer.registerTypedDataStore(
  name: String,
  dataStore: DataStore<T>,
  serialize: (T) -> Map<String, Any?>,
  update: (suspend (current: T, key: String, value: String?, type: String) -> T)? = null,
  clear: (suspend (current: T) -> T)? = null,
  restore: (suspend (current: T, saved: T) -> T)? = null,
  configure: McpDataStoreConfig.() -> Unit = {},
) = Unit
