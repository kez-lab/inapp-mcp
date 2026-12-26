package io.github.kezlab.inappmcp.prefs

import android.content.Context
import android.content.SharedPreferences
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.McpSnapshotParticipant
import io.github.kezlab.inappmcp.McpSnapshotPayload
import io.github.kezlab.inappmcp.SnapshotBudgetExceededException
import io.github.kezlab.inappmcp.ToolResult
import io.github.kezlab.inappmcp.registerSnapshotParticipant
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Configuration for exposing [SharedPreferences] via In-App MCP.
 */
class McpPrefsConfig {
  /** Allow `prefs_set` and single-key `prefs_remove`. Default is true for fast debug flag toggling. */
  var allowWrite: Boolean = true

  /** Allow `prefs_remove(clearAll = true)` to wipe an entire preference file. Default is false. */
  var allowClearAll: Boolean = false

  /**
   * Case-insensitive substring patterns whose values are masked as `***REDACTED***` on read.
   */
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

/**
 * Pluggable key-value store backend used by `:inapp-mcp-prefs`.
 * Abstracts Android [SharedPreferences] and JVM test doubles.
 */
interface McpKeyValueStore {
  fun allEntries(): Map<String, Any?>
  fun putString(key: String, value: String)
  fun putInt(key: String, value: Int)
  fun putLong(key: String, value: Long)
  fun putFloat(key: String, value: Float)
  fun putBoolean(key: String, value: Boolean)
  fun putStringSet(key: String, value: Set<String>) {
    throw UnsupportedOperationException("putStringSet is not supported by ${this::class.java.simpleName}")
  }
  fun remove(key: String)
  fun clearAll()
}

/**
 * Optional capability implemented by [McpKeyValueStore] backends that support atomic diff-based
 * snapshot restoration (for example, a single `SharedPreferences.Editor.commit()` batch).
 */
interface McpSnapshottableKeyValueStore : McpKeyValueStore {
  fun restoreSnapshot(snapshot: Map<String, Any?>)
}

/**
 * Register a custom [McpKeyValueStore] backend with this [InAppMcpServer].
 */
fun InAppMcpServer.registerKeyValueStore(
  name: String,
  store: McpKeyValueStore,
  configure: McpPrefsConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  val trimmed = name.trim()
  require(trimmed.isNotEmpty()) { "Preferences alias must not be blank" }
  val cfg = McpPrefsConfig().apply(configure)
  PrefsRegistry.forServer(this).register(trimmed, store, cfg)
}

/**
 * Register an Android [SharedPreferences] instance with this [InAppMcpServer].
 */
fun InAppMcpServer.registerSharedPreferences(
  name: String,
  preferences: SharedPreferences,
  configure: McpPrefsConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  registerKeyValueStore(
    name = name,
    store = AndroidSharedPreferencesAdapter(preferences),
    configure = configure,
  )
}

/**
 * Convenience overload opening [prefsName] from [context] and registering it under [alias].
 */
fun InAppMcpServer.registerSharedPreferences(
  context: Context,
  prefsName: String,
  alias: String = prefsName,
  mode: Int = Context.MODE_PRIVATE,
  configure: McpPrefsConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  registerSharedPreferences(
    name = alias,
    preferences = context.getSharedPreferences(prefsName, mode),
    configure = configure,
  )
}

private class RegisteredPrefs(
  val name: String,
  val store: McpKeyValueStore,
  val config: McpPrefsConfig,
) {
  private val patternsLower = config.redactedKeyPatterns.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

  fun isRedactedKey(key: String): Boolean {
    val lower = key.lowercase()
    return patternsLower.any { lower.contains(it) }
  }
}

private class PrefsSnapshotParticipant(
  private val prefs: RegisteredPrefs,
) : McpSnapshotParticipant {
  override val namespace: String = "prefs"
  override val targetName: String = prefs.name

  override fun restoreGuardError(): String? =
    if (prefs.config.allowWrite) {
      null
    } else {
      "SharedPreferences '${prefs.name}' is configured as read-only."
    }

  override fun capture(maxBytes: Long): McpSnapshotPayload {
    val current = prefs.store.allEntries()
    val copied = LinkedHashMap<String, Any?>(current.size)
    var totalBytes = 0L
    for ((key, value) in current) {
      val defensiveValue = copyPreferenceValue(value)
      totalBytes += estimatePreferenceEntryBytes(key, defensiveValue)
      if (totalBytes > maxBytes) {
        throw SnapshotBudgetExceededException(
          "SharedPreferences '${prefs.name}' exceeded snapshot byte budget ($maxBytes bytes).",
        )
      }
      copied[key] = defensiveValue
    }
    return McpSnapshotPayload(
      payload = copied,
      itemCount = copied.size,
      approximateBytes = totalBytes,
    )
  }

  @Suppress("UNCHECKED_CAST")
  override fun restore(payload: Any?) {
    val target = payload as? Map<String, Any?>
      ?: throw IllegalStateException("Invalid SharedPreferences snapshot payload for '${prefs.name}'.")
    val store = prefs.store
    if (store is McpSnapshottableKeyValueStore) {
      store.restoreSnapshot(target)
      return
    }
    restoreKeyValueStoreByDiff(store, target)
  }
}

private class PrefsRegistry(private val server: InAppMcpServer) {
  private val stores = ConcurrentHashMap<String, RegisteredPrefs>()
  @Volatile
  private var toolsRegistered = false

  fun register(name: String, store: McpKeyValueStore, config: McpPrefsConfig) {
    val registered = RegisteredPrefs(name, store, config)
    stores[name] = registered
    ensureToolsRegistered()
    server.registerSnapshotParticipant(PrefsSnapshotParticipant(registered))
  }

  @Synchronized
  private fun ensureToolsRegistered() {
    if (toolsRegistered) return
    toolsRegistered = true

    server.registerTool(
      name = "prefs_list_files",
      description = "List SharedPreferences files registered with In-App MCP.",
      readOnly = true,
    ) {
      val items = stores.values.sortedBy { it.name }.map { p ->
        linkedMapOf(
          "name" to p.name,
          "keyCount" to p.store.allEntries().size,
          "allowWrite" to p.config.allowWrite,
          "allowClearAll" to p.config.allowClearAll,
        )
      }
      ToolResult.json(items)
    }

    server.registerTool(
      name = "prefs_get_all",
      description = "Read entries from a registered SharedPreferences file (sensitive keys are automatically redacted).",
      readOnly = true,
      schema = {
        string("name", description = "Registered preferences alias (optional if only 1 is registered)")
        string("keyContains", description = "Optional case-insensitive key substring filter")
      },
    ) { args ->
      val prefs = resolvePrefs(args.string("name"))
        ?: return@registerTool ToolResult.error(missingPrefsMessage(args.string("name")))
      val filter = args.string("keyContains")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
      val all = prefs.store.allEntries()
      val entries = LinkedHashMap<String, Any?>()
      for (key in all.keys.sorted()) {
        if (filter != null && !key.lowercase().contains(filter)) continue
        val raw = all[key]
        val redacted = prefs.isRedactedKey(key)
        val entry = linkedMapOf<String, Any?>(
          "type" to valueTypeName(raw),
          "value" to if (redacted) REDACTED_VALUE else normalizeValue(raw),
        )
        if (redacted) entry["redacted"] = true
        entries[key] = entry
      }
      ToolResult.json(
        linkedMapOf(
          "name" to prefs.name,
          "count" to entries.size,
          "entries" to entries,
        ),
      )
    }

    server.registerTool(
      name = "prefs_set",
      description = "Write a typed preference value (string, int, long, float, boolean) to a registered SharedPreferences file.",
      readOnly = false,
      schema = {
        string("key", description = "Preference key", required = true)
        string("value", description = "Value serialized as string", required = true)
        string(
          name = "type",
          description = "Value type (default string)",
          enumValues = listOf("string", "int", "long", "float", "boolean"),
        )
        string("name", description = "Registered preferences alias (optional if only 1 is registered)")
      },
    ) { args ->
      val prefs = resolvePrefs(args.string("name"))
        ?: return@registerTool ToolResult.error(missingPrefsMessage(args.string("name")))
      if (!prefs.config.allowWrite) {
        return@registerTool ToolResult.error("SharedPreferences '${prefs.name}' is configured as read-only.")
      }
      val key = args.requireString("key")
      val rawValue = args.string("value")
        ?: return@registerTool ToolResult.error("Missing required argument 'value'.")
      val type = (args.string("type") ?: "string").trim().lowercase()
      when (type) {
        "string" -> prefs.store.putString(key, rawValue)
        "int" -> prefs.store.putInt(key, rawValue.toIntOrNull() ?: return@registerTool ToolResult.error("Invalid int: '$rawValue'"))
        "long" -> prefs.store.putLong(key, rawValue.toLongOrNull() ?: return@registerTool ToolResult.error("Invalid long: '$rawValue'"))
        "float" -> prefs.store.putFloat(key, rawValue.toFloatOrNull() ?: return@registerTool ToolResult.error("Invalid float: '$rawValue'"))
        "boolean" -> {
          val parsed = rawValue.lowercase().toBooleanStrictOrNull()
            ?: return@registerTool ToolResult.error("Invalid boolean: '$rawValue' (use true or false)")
          prefs.store.putBoolean(key, parsed)
        }
        else -> return@registerTool ToolResult.error("Unsupported type '$type'. Use string, int, long, float, or boolean.")
      }
      ToolResult.json(
        linkedMapOf(
          "name" to prefs.name,
          "key" to key,
          "type" to type,
          "status" to "updated",
        ),
      )
    }

    server.registerTool(
      name = "prefs_remove",
      description = "Remove a single key from a registered SharedPreferences file (or clear all when clearAll=true and allowed).",
      readOnly = false,
      schema = {
        string("key", description = "Preference key to remove")
        boolean("clearAll", description = "Clear all keys (requires allowClearAll=true)")
        string("name", description = "Registered preferences alias (optional if only 1 is registered)")
      },
    ) { args ->
      val prefs = resolvePrefs(args.string("name"))
        ?: return@registerTool ToolResult.error(missingPrefsMessage(args.string("name")))
      if (!prefs.config.allowWrite) {
        return@registerTool ToolResult.error("SharedPreferences '${prefs.name}' is configured as read-only.")
      }
      val clearAll = args.boolean("clearAll") ?: false
      if (clearAll) {
        if (!prefs.config.allowClearAll) {
          return@registerTool ToolResult.error(
            "clearAll is disabled for '${prefs.name}'. Set allowClearAll = true to permit wiping all keys.",
          )
        }
        prefs.store.clearAll()
        return@registerTool ToolResult.json(linkedMapOf("name" to prefs.name, "status" to "cleared"))
      }
      val key = args.requireString("key")
      prefs.store.remove(key)
      ToolResult.json(linkedMapOf("name" to prefs.name, "key" to key, "status" to "removed"))
    }
  }

  private fun resolvePrefs(requested: String?): RegisteredPrefs? {
    val name = requested?.trim()?.takeIf { it.isNotEmpty() }
    if (name != null) return stores[name]
    if (stores.size == 1) return stores.values.first()
    return null
  }

  private fun missingPrefsMessage(requested: String?): String {
    val available = stores.keys.sorted().joinToString(", ")
    return if (requested.isNullOrBlank()) {
      "Multiple or zero SharedPreferences registered (available: [$available]). Specify the 'name' argument."
    } else {
      "Unknown SharedPreferences '$requested'. Available: [$available]."
    }
  }

  private fun valueTypeName(value: Any?): String = when (value) {
    null -> "null"
    is Boolean -> "boolean"
    is Int -> "int"
    is Long -> "long"
    is Float -> "float"
    is String -> "string"
    is Set<*> -> "stringSet"
    else -> value::class.java.simpleName.lowercase()
  }

  private fun normalizeValue(value: Any?): Any? = when (value) {
    is Set<*> -> value.map { it?.toString() }.sortedBy { it ?: "" }
    else -> value
  }

  companion object {
    private const val REDACTED_VALUE = "***REDACTED***"
    private val registries = WeakHashMap<InAppMcpServer, PrefsRegistry>()

    fun forServer(server: InAppMcpServer): PrefsRegistry = synchronized(registries) {
      registries.getOrPut(server) { PrefsRegistry(server) }
    }
  }
}

private class AndroidSharedPreferencesAdapter(
  private val prefs: SharedPreferences,
) : McpSnapshottableKeyValueStore {
  override fun allEntries(): Map<String, Any?> = prefs.all
  override fun putString(key: String, value: String) {
    prefs.edit().putString(key, value).apply()
  }
  override fun putInt(key: String, value: Int) {
    prefs.edit().putInt(key, value).apply()
  }
  override fun putLong(key: String, value: Long) {
    prefs.edit().putLong(key, value).apply()
  }
  override fun putFloat(key: String, value: Float) {
    prefs.edit().putFloat(key, value).apply()
  }
  override fun putBoolean(key: String, value: Boolean) {
    prefs.edit().putBoolean(key, value).apply()
  }
  override fun putStringSet(key: String, value: Set<String>) {
    prefs.edit().putStringSet(key, LinkedHashSet(value)).apply()
  }
  override fun remove(key: String) {
    prefs.edit().remove(key).apply()
  }
  override fun clearAll() {
    prefs.edit().clear().apply()
  }

  override fun restoreSnapshot(snapshot: Map<String, Any?>) {
    val current = prefs.all
    val editor = prefs.edit()
    var mutated = false

    for (existingKey in current.keys) {
      if (!snapshot.containsKey(existingKey)) {
        editor.remove(existingKey)
        mutated = true
      }
    }

    for ((key, targetValue) in snapshot) {
      if (current.containsKey(key) && preferenceValuesEqual(current[key], targetValue)) {
        continue
      }
      when (targetValue) {
        null -> editor.remove(key)
        is String -> editor.putString(key, targetValue)
        is Int -> editor.putInt(key, targetValue)
        is Long -> editor.putLong(key, targetValue)
        is Float -> editor.putFloat(key, targetValue)
        is Boolean -> editor.putBoolean(key, targetValue)
        is Set<*> -> editor.putStringSet(key, LinkedHashSet(targetValue.mapNotNull { it as? String }))
        else -> throw IllegalStateException(
          "Unsupported SharedPreferences value type '${targetValue::class.java.name}' for key '$key'.",
        )
      }
      mutated = true
    }

    if (mutated && !editor.commit()) {
      throw IllegalStateException("SharedPreferences.Editor.commit() returned false while restoring snapshot.")
    }
  }
}

private fun copyPreferenceValue(value: Any?): Any? = when (value) {
  is Set<*> -> LinkedHashSet(value.mapNotNull { it as? String })
  else -> value
}

private fun estimatePreferenceEntryBytes(key: String, value: Any?): Long {
  val keyBytes = 32L + key.length * 2L
  val valueBytes = when (value) {
    null -> 4L
    is Boolean -> 4L
    is Int -> 4L
    is Float -> 4L
    is Long -> 8L
    is String -> 16L + value.length * 2L
    is Set<*> -> 24L + value.sumOf { 16L + (it?.toString()?.length ?: 0) * 2L }
    else -> 32L
  }
  return keyBytes + valueBytes
}

private fun preferenceValuesEqual(a: Any?, b: Any?): Boolean {
  if (a === b) return true
  if (a == null || b == null) return false
  if (a is Float && b is Float) return a.toRawBits() == b.toRawBits()
  if (a is Set<*> && b is Set<*>) return a == b
  if (a::class != b::class) return false
  return a == b
}

private fun restoreKeyValueStoreByDiff(store: McpKeyValueStore, snapshot: Map<String, Any?>) {
  val current = store.allEntries()
  for (existingKey in current.keys) {
    if (!snapshot.containsKey(existingKey)) {
      store.remove(existingKey)
    }
  }
  for ((key, targetValue) in snapshot) {
    if (current.containsKey(key) && preferenceValuesEqual(current[key], targetValue)) {
      continue
    }
    when (targetValue) {
      null -> store.remove(key)
      is String -> store.putString(key, targetValue)
      is Int -> store.putInt(key, targetValue)
      is Long -> store.putLong(key, targetValue)
      is Float -> store.putFloat(key, targetValue)
      is Boolean -> store.putBoolean(key, targetValue)
      is Set<*> -> store.putStringSet(key, LinkedHashSet(targetValue.mapNotNull { it as? String }))
      else -> throw IllegalStateException(
        "Unsupported preference value type '${targetValue::class.java.name}' for key '$key'.",
      )
    }
  }
}
