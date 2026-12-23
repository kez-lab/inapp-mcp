package io.github.kezlab.inappmcp.prefs

import android.content.Context
import android.content.SharedPreferences
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.ToolResult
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
  fun remove(key: String)
  fun clearAll()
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

private class PrefsRegistry(private val server: InAppMcpServer) {
  private val stores = ConcurrentHashMap<String, RegisteredPrefs>()
  @Volatile
  private var toolsRegistered = false

  fun register(name: String, store: McpKeyValueStore, config: McpPrefsConfig) {
    stores[name] = RegisteredPrefs(name, store, config)
    ensureToolsRegistered()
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
) : McpKeyValueStore {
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
  override fun remove(key: String) {
    prefs.edit().remove(key).apply()
  }
  override fun clearAll() {
    prefs.edit().clear().apply()
  }
}
