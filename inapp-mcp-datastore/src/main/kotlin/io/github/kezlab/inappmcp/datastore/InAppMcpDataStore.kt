package io.github.kezlab.inappmcp.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.McpSnapshotParticipant
import io.github.kezlab.inappmcp.McpSnapshotPayload
import io.github.kezlab.inappmcp.SnapshotBudgetExceededException
import io.github.kezlab.inappmcp.ToolResult
import io.github.kezlab.inappmcp.registerSnapshotParticipant
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Configuration for exposing AndroidX [DataStore] instances via In-App MCP.
 */
class McpDataStoreConfig {
  /** Allow `datastore_set` and single-key `datastore_remove`. Default is true for fast debug flag toggling. */
  var allowWrite: Boolean = true

  /** Allow `datastore_remove(clearAll = true)` to wipe an entire DataStore. Default is false. */
  var allowClearAll: Boolean = false

  /**
   * Case-insensitive substring patterns whose values are masked as `***REDACTED***` on read.
   */
  var redactedKeyPatterns: Set<String> = DEFAULT_REDACTED_PATTERNS

  /**
   * Maximum time in milliseconds to wait for DataStore read/write operations before failing.
   */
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

/**
 * Register a Preferences [DataStore] (`DataStore<Preferences>`) with this [InAppMcpServer].
 *
 * Updates written through `datastore_set` and `datastore_remove` run via `DataStore.edit`,
 * so active `Flow` / Compose collectors observe changes immediately.
 * Note: `byteArray` keys require AndroidX DataStore `1.1.0+`.
 */
fun InAppMcpServer.registerPreferencesDataStore(
  name: String,
  dataStore: DataStore<Preferences>,
  configure: McpDataStoreConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  val trimmed = name.trim()
  require(trimmed.isNotEmpty()) { "DataStore alias must not be blank" }
  val cfg = McpDataStoreConfig().apply(configure)
  require(cfg.operationTimeoutMs > 0L) { "operationTimeoutMs must be positive" }
  DataStoreRegistry.forServer(this).register(
    RegisteredDataStore(
      name = trimmed,
      kind = DataStoreKind.PREFERENCES,
      backend = PreferencesDataStoreBackend(dataStore),
      config = cfg,
    ),
  )
}

/**
 * Register a typed or Proto [DataStore] (`DataStore<T>`) with this [InAppMcpServer].
 *
 * Provide [serialize] to project the current snapshot into a key-value map for `datastore_get_all`
 * (sensitive keys are redacted automatically, including nested maps). Provide [update] and/or
 * [clear] to opt into mutating operations through `datastore_set` and `datastore_remove`.
 */
fun <T> InAppMcpServer.registerTypedDataStore(
  name: String,
  dataStore: DataStore<T>,
  serialize: (T) -> Map<String, Any?>,
  update: (suspend (current: T, key: String, value: String?, type: String) -> T)? = null,
  clear: (suspend (current: T) -> T)? = null,
  restore: (suspend (current: T, saved: T) -> T)? = null,
  configure: McpDataStoreConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  val trimmed = name.trim()
  require(trimmed.isNotEmpty()) { "DataStore alias must not be blank" }
  val cfg = McpDataStoreConfig().apply(configure)
  require(cfg.operationTimeoutMs > 0L) { "operationTimeoutMs must be positive" }
  DataStoreRegistry.forServer(this).register(
    RegisteredDataStore(
      name = trimmed,
      kind = DataStoreKind.TYPED,
      backend = TypedDataStoreBackend(dataStore, serialize, update, clear, restore),
      config = cfg,
    ),
  )
}

private enum class DataStoreKind(val wireName: String) {
  PREFERENCES("preferences"),
  TYPED("typed"),
}

private sealed interface DataStoreBackend {
  val supportsWrite: Boolean
  val supportsClearAll: Boolean
  val supportsSnapshotRestore: Boolean

  suspend fun readEntries(): Map<String, Any?>
  suspend fun setValue(key: String, rawValue: Any, type: String)
  suspend fun removeKey(key: String)
  suspend fun clearAll()
  suspend fun captureSnapshot(maxBytes: Long): McpSnapshotPayload
  suspend fun restoreSnapshot(payload: Any?)
}

private class PreferencesDataStoreBackend(
  private val dataStore: DataStore<Preferences>,
) : DataStoreBackend {
  override val supportsWrite: Boolean = true
  override val supportsClearAll: Boolean = true
  override val supportsSnapshotRestore: Boolean = true

  override suspend fun readEntries(): Map<String, Any?> {
    val prefs = dataStore.data.first()
    val result = LinkedHashMap<String, Any?>()
    for ((key, value) in prefs.asMap()) {
      result[key.name] = value
    }
    return result
  }

  override suspend fun setValue(key: String, rawValue: Any, type: String) {
    val normalizedType = type.lowercase()
    val parsedValue: Any = when (normalizedType) {
      "string" -> rawValue.toString()
      "int" -> rawValue.toString().toIntOrNull()
        ?: throw IllegalArgumentException("Invalid int: '$rawValue'")
      "long" -> rawValue.toString().toLongOrNull()
        ?: throw IllegalArgumentException("Invalid long: '$rawValue'")
      "float" -> {
        val parsed = rawValue.toString().toFloatOrNull()
          ?: throw IllegalArgumentException("Invalid float: '$rawValue'")
        if (!parsed.isFinite()) throw IllegalArgumentException("Float must be finite: '$rawValue'")
        parsed
      }
      "double" -> {
        val parsed = rawValue.toString().toDoubleOrNull()
          ?: throw IllegalArgumentException("Invalid double: '$rawValue'")
        if (!parsed.isFinite()) throw IllegalArgumentException("Double must be finite: '$rawValue'")
        parsed
      }
      "boolean" -> rawValue.toString().lowercase().toBooleanStrictOrNull()
        ?: throw IllegalArgumentException("Invalid boolean: '$rawValue' (use true or false)")
      "stringset" -> parseStringSetValue(rawValue)
      "bytearray" -> Base64Codec.decode(rawValue.toString())
      else -> throw IllegalArgumentException(
        "Unsupported type '$type'. Use string, int, long, float, double, boolean, stringSet, or byteArray.",
      )
    }

    dataStore.edit { mutable ->
      mutable.asMap().keys
        .filter { it.name == key }
        .forEach { mutable.remove(it) }
      when (normalizedType) {
        "string" -> mutable[stringPreferencesKey(key)] = parsedValue as String
        "int" -> mutable[intPreferencesKey(key)] = parsedValue as Int
        "long" -> mutable[longPreferencesKey(key)] = parsedValue as Long
        "float" -> mutable[floatPreferencesKey(key)] = parsedValue as Float
        "double" -> mutable[doublePreferencesKey(key)] = parsedValue as Double
        "boolean" -> mutable[booleanPreferencesKey(key)] = parsedValue as Boolean
        "stringset" -> {
          @Suppress("UNCHECKED_CAST")
          mutable[stringSetPreferencesKey(key)] = parsedValue as Set<String>
        }
        "bytearray" -> mutable[byteArrayPreferencesKey(key)] = parsedValue as ByteArray
      }
    }
  }

  override suspend fun removeKey(key: String) {
    dataStore.edit { mutable ->
      mutable.asMap().keys
        .filter { it.name == key }
        .forEach { mutable.remove(it) }
    }
  }

  override suspend fun clearAll() {
    dataStore.edit { it.clear() }
  }

  override suspend fun captureSnapshot(maxBytes: Long): McpSnapshotPayload {
    val prefs = dataStore.data.first()
    val entries = LinkedHashMap<Preferences.Key<*>, Any>()
    var totalBytes = 0L
    for ((key, value) in prefs.asMap()) {
      val copied = copyDataStoreValue(value)
      totalBytes += estimateDataStoreEntryBytes(key.name, copied)
      if (totalBytes > maxBytes) {
        throw SnapshotBudgetExceededException(
          "Preferences DataStore exceeded snapshot byte budget ($maxBytes bytes).",
        )
      }
      entries[key] = copied
    }
    return McpSnapshotPayload(
      payload = entries,
      itemCount = entries.size,
      approximateBytes = totalBytes,
      details = linkedMapOf("kind" to DataStoreKind.PREFERENCES.wireName),
    )
  }

  @Suppress("UNCHECKED_CAST")
  override suspend fun restoreSnapshot(payload: Any?) {
    val target = payload as? Map<Preferences.Key<*>, Any>
      ?: throw IllegalStateException("Invalid Preferences DataStore snapshot payload.")
    dataStore.edit { mutable ->
      val currentMap = mutable.asMap().toMap()
      for (existingKey in currentMap.keys) {
        if (!target.containsKey(existingKey)) {
          mutable.remove(existingKey)
        }
      }
      for ((key, savedValue) in target) {
        if (currentMap.containsKey(key) && dataStoreValuesEqual(currentMap[key], savedValue)) {
          continue
        }
        val typedKey = key as Preferences.Key<Any>
        mutable[typedKey] = copyDataStoreValue(savedValue)
      }
    }
  }
}

private class TypedDataStoreBackend<T>(
  private val dataStore: DataStore<T>,
  private val serialize: (T) -> Map<String, Any?>,
  private val update: (suspend (current: T, key: String, value: String?, type: String) -> T)?,
  private val clear: (suspend (current: T) -> T)?,
  private val restore: (suspend (current: T, saved: T) -> T)?,
) : DataStoreBackend {
  override val supportsWrite: Boolean = update != null
  override val supportsClearAll: Boolean = clear != null
  override val supportsSnapshotRestore: Boolean = restore != null || update != null || clear != null

  override suspend fun readEntries(): Map<String, Any?> = serialize(dataStore.data.first())

  override suspend fun setValue(key: String, rawValue: Any, type: String) {
    val updater = update ?: throw UnsupportedOperationException("Typed DataStore does not provide an update handler.")
    val serialized = when (rawValue) {
      is List<*> -> {
        val items = parseStringListValue(rawValue)
        items.joinToString(separator = ",", prefix = "[", postfix = "]") { "\"${escapeJsonString(it)}\"" }
      }
      else -> rawValue.toString()
    }
    dataStore.updateData { current -> updater(current, key, serialized, type) }
  }

  override suspend fun removeKey(key: String) {
    val updater = update ?: throw UnsupportedOperationException("Typed DataStore does not provide an update handler.")
    dataStore.updateData { current -> updater(current, key, null, "remove") }
  }

  override suspend fun clearAll() {
    val clearer = clear ?: throw UnsupportedOperationException("Typed DataStore does not provide a clear handler.")
    dataStore.updateData { current -> clearer(current) }
  }

  override suspend fun captureSnapshot(maxBytes: Long): McpSnapshotPayload {
    val value = dataStore.data.first()
    val projected = serialize(value)
    var totalBytes = 0L
    for ((k, v) in projected) {
      totalBytes += estimateDataStoreEntryBytes(k, v)
      if (totalBytes > maxBytes) {
        throw SnapshotBudgetExceededException(
          "Typed DataStore exceeded snapshot byte budget ($maxBytes bytes).",
        )
      }
    }
    return McpSnapshotPayload(
      payload = value,
      itemCount = projected.size,
      approximateBytes = totalBytes,
      details = linkedMapOf("kind" to DataStoreKind.TYPED.wireName),
    )
  }

  @Suppress("UNCHECKED_CAST")
  override suspend fun restoreSnapshot(payload: Any?) {
    val saved = payload as T
    val customRestore = restore
    if (customRestore != null) {
      dataStore.updateData { current -> customRestore(current, saved) }
    } else if (supportsSnapshotRestore) {
      dataStore.updateData { saved }
    } else {
      throw UnsupportedOperationException(
        "Typed DataStore does not support restore. Provide 'update' or 'restore' in registerTypedDataStore.",
      )
    }
  }
}

private class RegisteredDataStore(
  val name: String,
  val kind: DataStoreKind,
  val backend: DataStoreBackend,
  val config: McpDataStoreConfig,
) {
  private val patternsLower = config.redactedKeyPatterns
    .map { it.trim().lowercase() }
    .filter { it.isNotEmpty() }

  val effectiveAllowWrite: Boolean
    get() = config.allowWrite && backend.supportsWrite

  val effectiveAllowClearAll: Boolean
    get() = config.allowWrite && config.allowClearAll && backend.supportsClearAll

  val effectiveAllowSnapshotRestore: Boolean
    get() = config.allowWrite && backend.supportsSnapshotRestore

  fun isRedactedKey(key: String): Boolean {
    val lower = key.lowercase()
    return patternsLower.any { lower.contains(it) }
  }
}

private class DataStoreSnapshotParticipant(
  private val store: RegisteredDataStore,
) : McpSnapshotParticipant {
  override val namespace: String = "datastore"
  override val targetName: String = store.name

  override fun restoreGuardError(): String? = when {
    !store.config.allowWrite -> "DataStore '${store.name}' is configured as read-only."
    !store.backend.supportsSnapshotRestore ->
      "Typed DataStore '${store.name}' is read-only. Provide 'update' or 'restore' in registerTypedDataStore to allow state_restore."
    else -> null
  }

  override fun capture(maxBytes: Long): McpSnapshotPayload = runWithTimeout(store) {
    store.backend.captureSnapshot(maxBytes)
  }

  override fun restore(payload: Any?) {
    runWithTimeout(store) {
      store.backend.restoreSnapshot(payload)
    }
  }

  private fun <R> runWithTimeout(ds: RegisteredDataStore, block: suspend () -> R): R =
    try {
      runBlocking {
        withTimeout(ds.config.operationTimeoutMs) {
          block()
        }
      }
    } catch (_: TimeoutCancellationException) {
      throw IllegalStateException("DataStore '${ds.name}' snapshot operation timed out after ${ds.config.operationTimeoutMs}ms.")
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw IllegalStateException("Interrupted during DataStore '${ds.name}' snapshot operation.", e)
    }
}

private class DataStoreRegistry(private val server: InAppMcpServer) {
  private val stores = ConcurrentHashMap<String, RegisteredDataStore>()

  @Volatile
  private var toolsRegistered = false

  fun register(store: RegisteredDataStore) {
    stores[store.name] = store
    ensureToolsRegistered()
    server.registerSnapshotParticipant(DataStoreSnapshotParticipant(store))
  }

  @Synchronized
  private fun ensureToolsRegistered() {
    if (toolsRegistered) return
    toolsRegistered = true

    server.registerTool(
      name = "datastore_list_stores",
      description = "List AndroidX DataStore instances registered with In-App MCP.",
      readOnly = true,
    ) {
      val items = stores.values.sortedBy { it.name }.map { ds ->
        val item = linkedMapOf<String, Any?>(
          "name" to ds.name,
          "kind" to ds.kind.wireName,
          "allowWrite" to ds.effectiveAllowWrite,
          "allowClearAll" to ds.effectiveAllowClearAll,
        )
        try {
          item["entryCount"] = awaitStore(ds) { ds.backend.readEntries().size }
        } catch (e: TimeoutCancellationException) {
          item["entryCount"] = null
          item["error"] = "Timed out after ${ds.config.operationTimeoutMs}ms"
        } catch (e: InterruptedException) {
          Thread.currentThread().interrupt()
          return@registerTool ToolResult.error("Interrupted while listing DataStores.")
        } catch (e: Exception) {
          item["entryCount"] = null
          item["error"] = e.message ?: e::class.java.simpleName
        }
        item
      }
      ToolResult.json(items)
    }

    server.registerTool(
      name = "datastore_get_all",
      description = "Read entries from a registered DataStore (sensitive keys are automatically redacted).",
      readOnly = true,
      schema = {
        string("name", description = "Registered DataStore alias (optional if only 1 is registered)")
        string("keyContains", description = "Optional case-insensitive key substring filter")
      },
    ) { args ->
      val ds = resolveStore(args.string("name"))
        ?: return@registerTool ToolResult.error(missingStoreMessage(args.string("name")))
      val filter = args.string("keyContains")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
      val all = try {
        awaitStore(ds) { ds.backend.readEntries() }
      } catch (e: TimeoutCancellationException) {
        return@registerTool ToolResult.error(
          "Reading DataStore '${ds.name}' timed out after ${ds.config.operationTimeoutMs}ms.",
        )
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        return@registerTool ToolResult.error("Interrupted while reading DataStore '${ds.name}'.")
      } catch (e: Exception) {
        return@registerTool ToolResult.error(
          "Failed to read DataStore '${ds.name}': ${e.message ?: e::class.java.simpleName}",
        )
      }

      val entries = LinkedHashMap<String, Any?>()
      for (key in all.keys.sorted()) {
        if (filter != null && !key.lowercase().contains(filter)) continue
        val raw = all[key]
        val redacted = ds.isRedactedKey(key)
        val entry = linkedMapOf<String, Any?>(
          "type" to valueTypeName(raw),
          "value" to if (redacted) REDACTED_VALUE else normalizeValue(raw, ds),
        )
        if (redacted) entry["redacted"] = true
        entries[key] = entry
      }

      ToolResult.json(
        linkedMapOf(
          "name" to ds.name,
          "kind" to ds.kind.wireName,
          "count" to entries.size,
          "entries" to entries,
        ),
      )
    }

    server.registerTool(
      name = "datastore_set",
      description = "Write a typed value (string, int, long, float, double, boolean, stringSet, byteArray) to a registered DataStore.",
      readOnly = false,
      schema = {
        string("key", description = "DataStore key", required = true)
        string(
          name = "value",
          description = "Value serialized as string (JSON string array e.g. [\"a\",\"b\"] for stringSet; Base64 for byteArray)",
          required = true,
        )
        string(
          name = "type",
          description = "Value type (default string)",
          enumValues = listOf("string", "int", "long", "float", "double", "boolean", "stringSet", "byteArray"),
        )
        string("name", description = "Registered DataStore alias (optional if only 1 is registered)")
      },
    ) { args ->
      val ds = resolveStore(args.string("name"))
        ?: return@registerTool ToolResult.error(missingStoreMessage(args.string("name")))
      if (!ds.effectiveAllowWrite) {
        return@registerTool ToolResult.error("DataStore '${ds.name}' is configured as read-only.")
      }
      val key = args.requireString("key")
      val rawValue = args.rawMap()["value"]
        ?: return@registerTool ToolResult.error("Missing required argument 'value'.")
      val requestedType = (args.string("type") ?: "string").trim()
      val normalizedType = requestedType.lowercase()
      val canonicalType = CANONICAL_TYPE_NAMES[normalizedType]
        ?: return@registerTool ToolResult.error(
          "Unsupported type '$requestedType'. Use string, int, long, float, double, boolean, stringSet, or byteArray.",
        )

      try {
        awaitStore(ds) { ds.backend.setValue(key, rawValue, canonicalType) }
      } catch (e: TimeoutCancellationException) {
        return@registerTool ToolResult.error(
          "Writing DataStore '${ds.name}' timed out after ${ds.config.operationTimeoutMs}ms.",
        )
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        return@registerTool ToolResult.error("Interrupted while writing DataStore '${ds.name}'.")
      } catch (e: IllegalArgumentException) {
        return@registerTool ToolResult.error(e.message ?: "Invalid value for type '$canonicalType'.")
      } catch (e: Exception) {
        return@registerTool ToolResult.error(
          "Failed to write DataStore '${ds.name}': ${e.message ?: e::class.java.simpleName}",
        )
      }

      ToolResult.json(
        linkedMapOf(
          "name" to ds.name,
          "key" to key,
          "type" to canonicalType,
          "status" to "updated",
        ),
      )
    }

    server.registerTool(
      name = "datastore_remove",
      description = "Remove a single key from a registered DataStore (or clear all when clearAll=true and allowed).",
      readOnly = false,
      schema = {
        string("key", description = "DataStore key to remove")
        boolean("clearAll", description = "Clear all keys (requires allowClearAll=true)")
        string("name", description = "Registered DataStore alias (optional if only 1 is registered)")
      },
    ) { args ->
      val ds = resolveStore(args.string("name"))
        ?: return@registerTool ToolResult.error(missingStoreMessage(args.string("name")))
      if (!ds.config.allowWrite) {
        return@registerTool ToolResult.error("DataStore '${ds.name}' is configured as read-only.")
      }
      val clearAll = args.boolean("clearAll") ?: false
      if (clearAll) {
        if (!ds.config.allowClearAll) {
          return@registerTool ToolResult.error(
            "clearAll is disabled for '${ds.name}'. Set allowClearAll = true to permit wiping all keys.",
          )
        }
        if (!ds.backend.supportsClearAll) {
          return@registerTool ToolResult.error(
            "DataStore '${ds.name}' does not support clearAll (no clear handler registered).",
          )
        }
        try {
          awaitStore(ds) { ds.backend.clearAll() }
        } catch (e: TimeoutCancellationException) {
          return@registerTool ToolResult.error(
            "Clearing DataStore '${ds.name}' timed out after ${ds.config.operationTimeoutMs}ms.",
          )
        } catch (e: InterruptedException) {
          Thread.currentThread().interrupt()
          return@registerTool ToolResult.error("Interrupted while clearing DataStore '${ds.name}'.")
        } catch (e: Exception) {
          return@registerTool ToolResult.error(
            "Failed to clear DataStore '${ds.name}': ${e.message ?: e::class.java.simpleName}",
          )
        }
        return@registerTool ToolResult.json(linkedMapOf("name" to ds.name, "status" to "cleared"))
      }

      if (!ds.backend.supportsWrite) {
        return@registerTool ToolResult.error("DataStore '${ds.name}' is configured as read-only.")
      }
      val key = args.requireString("key")
      try {
        awaitStore(ds) { ds.backend.removeKey(key) }
      } catch (e: TimeoutCancellationException) {
        return@registerTool ToolResult.error(
          "Removing key '$key' from DataStore '${ds.name}' timed out after ${ds.config.operationTimeoutMs}ms.",
        )
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        return@registerTool ToolResult.error("Interrupted while removing key '$key' from DataStore '${ds.name}'.")
      } catch (e: IllegalArgumentException) {
        return@registerTool ToolResult.error(e.message ?: "Failed to remove key '$key'.")
      } catch (e: Exception) {
        return@registerTool ToolResult.error(
          "Failed to remove key '$key' from DataStore '${ds.name}': ${e.message ?: e::class.java.simpleName}",
        )
      }
      ToolResult.json(linkedMapOf("name" to ds.name, "key" to key, "status" to "removed"))
    }
  }

  private fun <R> awaitStore(store: RegisteredDataStore, block: suspend () -> R): R =
    runBlocking {
      withTimeout(store.config.operationTimeoutMs) {
        block()
      }
    }

  private fun resolveStore(requested: String?): RegisteredDataStore? {
    val name = requested?.trim()?.takeIf { it.isNotEmpty() }
    if (name != null) return stores[name]
    if (stores.size == 1) return stores.values.first()
    return null
  }

  private fun missingStoreMessage(requested: String?): String {
    val available = stores.keys.sorted().joinToString(", ")
    return if (requested.isNullOrBlank()) {
      "Multiple or zero DataStores registered (available: [$available]). Specify the 'name' argument."
    } else {
      "Unknown DataStore '$requested'. Available: [$available]."
    }
  }

  private fun isStringSet(value: Set<*>): Boolean = value.all { it is String }

  private fun valueTypeName(value: Any?): String = when (value) {
    null -> "null"
    is Boolean -> "boolean"
    is Int -> "int"
    is Long -> "long"
    is Float -> "float"
    is Double -> "double"
    is String -> "string"
    is Set<*> -> if (isStringSet(value)) "stringSet" else "array"
    is ByteArray -> "byteArray"
    is Map<*, *> -> "object"
    is Iterable<*>,
    is Array<*>,
    is IntArray,
    is LongArray,
    is FloatArray,
    is DoubleArray,
    is BooleanArray,
    is ShortArray,
    is CharArray,
    -> "array"
    else -> value::class.java.simpleName.lowercase()
  }

  private fun normalizeValue(value: Any?, store: RegisteredDataStore): Any? = when (value) {
    null -> null
    is Boolean, is Int, is Long, is Float, is Double, is String -> value
    is ByteArray -> Base64Codec.encode(value)
    is Set<*> -> if (isStringSet(value)) {
      value.map { it as String }.sorted()
    } else {
      value.map { normalizeValue(it, store) }
    }
    is Iterable<*> -> value.map { normalizeValue(it, store) }
    is Array<*> -> value.map { normalizeValue(it, store) }
    is IntArray -> value.toList()
    is LongArray -> value.toList()
    is FloatArray -> value.toList()
    is DoubleArray -> value.toList()
    is BooleanArray -> value.toList()
    is ShortArray -> value.map { it.toInt() }
    is CharArray -> value.map { it.toString() }
    is Map<*, *> -> {
      val out = LinkedHashMap<String, Any?>()
      val sortedEntries = value.entries
        .map { (rawKey, rawVal) -> (rawKey?.toString() ?: "null") to rawVal }
        .sortedBy { it.first }
      for ((k, rawEntry) in sortedEntries) {
        out[k] = if (store.isRedactedKey(k)) REDACTED_VALUE else normalizeValue(rawEntry, store)
      }
      out
    }
    else -> value.toString()
  }

  companion object {
    private const val REDACTED_VALUE = "***REDACTED***"

    private val CANONICAL_TYPE_NAMES = mapOf(
      "string" to "string",
      "int" to "int",
      "long" to "long",
      "float" to "float",
      "double" to "double",
      "boolean" to "boolean",
      "stringset" to "stringSet",
      "bytearray" to "byteArray",
    )

    private val registries = WeakHashMap<InAppMcpServer, DataStoreRegistry>()

    fun forServer(server: InAppMcpServer): DataStoreRegistry = synchronized(registries) {
      registries.getOrPut(server) { DataStoreRegistry(server) }
    }
  }
}

private fun copyDataStoreValue(value: Any): Any = when (value) {
  is ByteArray -> value.copyOf()
  is Set<*> -> LinkedHashSet(value.mapNotNull { it as? String })
  else -> value
}

private fun dataStoreValuesEqual(a: Any?, b: Any?): Boolean {
  if (a === b) return true
  if (a == null || b == null) return false
  if (a is ByteArray && b is ByteArray) return a.contentEquals(b)
  if (a is Float && b is Float) return a.toRawBits() == b.toRawBits()
  if (a is Double && b is Double) return a.toRawBits() == b.toRawBits()
  if (a is Set<*> && b is Set<*>) return a == b
  if (a::class != b::class) return false
  return a == b
}

private fun estimateDataStoreEntryBytes(key: String, value: Any?): Long {
  val keyBytes = 32L + key.length * 2L
  val valueBytes = estimateDataStoreValueBytes(value, depth = 0)
  return keyBytes + valueBytes
}

private fun estimateDataStoreValueBytes(value: Any?, depth: Int): Long {
  if (depth > 8) return 32L
  return when (value) {
    null -> 4L
    is Boolean, is Int, is Float -> 4L
    is Long, is Double -> 8L
    is String -> 16L + value.length * 2L
    is ByteArray -> 16L + value.size.toLong()
    is Set<*> -> 24L + value.sumOf { estimateDataStoreValueBytes(it, depth + 1) }
    is Iterable<*> -> 24L + value.sumOf { estimateDataStoreValueBytes(it, depth + 1) }
    is Map<*, *> -> 32L + value.entries.sumOf { (k, v) ->
      16L + (k?.toString()?.length ?: 0) * 2L + estimateDataStoreValueBytes(v, depth + 1)
    }
    else -> 32L
  }
}

private fun parseStringListValue(rawValue: List<*>): List<String> {
  val result = ArrayList<String>(rawValue.size)
  for (item in rawValue) {
    if (item !is String) {
      throw IllegalArgumentException("Invalid stringSet: every element must be a string.")
    }
    result += item
  }
  return result
}

private fun parseStringSetValue(rawValue: Any): Set<String> {
  if (rawValue is List<*>) {
    return LinkedHashSet(parseStringListValue(rawValue))
  }
  return JsonStringArrayParser(rawValue.toString()).parse()
}

private fun escapeJsonString(value: String): String {
  val sb = StringBuilder(value.length + 8)
  for (ch in value) {
    when (ch) {
      '"' -> sb.append("\\\"")
      '\\' -> sb.append("\\\\")
      '\b' -> sb.append("\\b")
      '\u000C' -> sb.append("\\f")
      '\n' -> sb.append("\\n")
      '\r' -> sb.append("\\r")
      '\t' -> sb.append("\\t")
      else -> if (ch.code < 0x20) {
        sb.append("\\u%04x".format(ch.code))
      } else {
        sb.append(ch)
      }
    }
  }
  return sb.toString()
}

/**
 * Self-contained strict RFC 8259 JSON string array parser (zero external JSON dependency).
 */
private class JsonStringArrayParser(private val text: String) {
  private var pos: Int = 0

  fun parse(): Set<String> {
    skipWhitespace()
    if (pos >= text.length || text[pos] != '[') {
      throw IllegalArgumentException("Invalid stringSet: expected JSON array of strings like [\"a\",\"b\"].")
    }
    pos++
    skipWhitespace()
    val result = LinkedHashSet<String>()
    if (pos < text.length && text[pos] == ']') {
      pos++
      skipWhitespace()
      if (pos != text.length) {
        throw IllegalArgumentException("Invalid stringSet: unexpected trailing characters.")
      }
      return result
    }
    while (true) {
      skipWhitespace()
      result += parseString()
      skipWhitespace()
      if (pos >= text.length) {
        throw IllegalArgumentException("Invalid stringSet: unterminated JSON array.")
      }
      when (text[pos]) {
        ',' -> pos++
        ']' -> {
          pos++
          break
        }
        else -> throw IllegalArgumentException("Invalid stringSet: expected ',' or ']' at index $pos.")
      }
    }
    skipWhitespace()
    if (pos != text.length) {
      throw IllegalArgumentException("Invalid stringSet: unexpected trailing characters.")
    }
    return result
  }

  private fun parseString(): String {
    if (pos >= text.length || text[pos] != '"') {
      throw IllegalArgumentException("Invalid stringSet: expected string element at index $pos.")
    }
    pos++
    val sb = StringBuilder()
    while (pos < text.length) {
      val ch = text[pos++]
      when (ch) {
        '"' -> return sb.toString()
        '\\' -> {
          if (pos >= text.length) {
            throw IllegalArgumentException("Invalid stringSet: unterminated escape sequence.")
          }
          when (val esc = text[pos++]) {
            '"' -> sb.append('"')
            '\\' -> sb.append('\\')
            '/' -> sb.append('/')
            'b' -> sb.append('\b')
            'f' -> sb.append('\u000C')
            'n' -> sb.append('\n')
            'r' -> sb.append('\r')
            't' -> sb.append('\t')
            'u' -> {
              if (pos + 4 > text.length) {
                throw IllegalArgumentException("Invalid stringSet: truncated unicode escape.")
              }
              val hex = text.substring(pos, pos + 4)
              val code = hex.toIntOrNull(16)
                ?: throw IllegalArgumentException("Invalid stringSet: invalid unicode escape '\\u$hex'.")
              sb.append(code.toChar())
              pos += 4
            }
            else -> throw IllegalArgumentException("Invalid stringSet: unsupported escape '\\$esc'.")
          }
        }
        else -> {
          if (ch.code < 0x20) {
            throw IllegalArgumentException("Invalid stringSet: unescaped control character in string.")
          }
          sb.append(ch)
        }
      }
    }
    throw IllegalArgumentException("Invalid stringSet: unterminated string literal.")
  }

  private fun skipWhitespace() {
    while (pos < text.length && text[pos] in charArrayOf(' ', '\t', '\r', '\n')) {
      pos++
    }
  }
}

/**
 * Pure-Kotlin RFC 4648 Base64 codec compatible with Android API 21+ and JVM 11+.
 */
private object Base64Codec {
  private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
  private val DECODE_TABLE = IntArray(128) { -1 }.apply {
    for (i in ALPHABET.indices) {
      this[ALPHABET[i].code] = i
    }
  }

  fun encode(bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
    var i = 0
    while (i < bytes.size) {
      val b0 = bytes[i].toInt() and 0xFF
      val hasB1 = i + 1 < bytes.size
      val hasB2 = i + 2 < bytes.size
      val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
      val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

      sb.append(ALPHABET[(b0 ushr 2) and 0x3F])
      sb.append(ALPHABET[((b0 shl 4) or (b1 ushr 4)) and 0x3F])
      sb.append(if (hasB1) ALPHABET[((b1 shl 2) or (b2 ushr 6)) and 0x3F] else '=')
      sb.append(if (hasB2) ALPHABET[b2 and 0x3F] else '=')
      i += 3
    }
    return sb.toString()
  }

  fun decode(input: String): ByteArray {
    val clean = input.trim().filter { it != '\r' && it != '\n' }
    if (clean.isEmpty()) return ByteArray(0)
    if (clean.length % 4 != 0) {
      throw IllegalArgumentException("Invalid Base64 byteArray: length must be a multiple of 4.")
    }
    val padding = when {
      clean.endsWith("==") -> 2
      clean.endsWith("=") -> 1
      else -> 0
    }
    val outSize = (clean.length / 4) * 3 - padding
    val out = ByteArray(outSize)
    var outIdx = 0
    var i = 0
    while (i < clean.length) {
      val c0 = decodeChar(clean[i], allowPad = false)
      val c1 = decodeChar(clean[i + 1], allowPad = false)
      val isLastGroup = i + 4 == clean.length
      val c2Char = clean[i + 2]
      val c3Char = clean[i + 3]
      val c2 = decodeChar(c2Char, allowPad = isLastGroup && c3Char == '=')
      val c3 = decodeChar(c3Char, allowPad = isLastGroup)

      out[outIdx++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
      if (c2Char != '=') {
        out[outIdx++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
        if (c3Char != '=') {
          out[outIdx++] = (((c2 and 0x03) shl 6) or c3).toByte()
        }
      }
      i += 4
    }
    return out
  }

  private fun decodeChar(ch: Char, allowPad: Boolean): Int {
    if (ch == '=') {
      if (allowPad) return 0
      throw IllegalArgumentException("Invalid Base64 byteArray: misplaced padding '='.")
    }
    val code = ch.code
    if (code >= DECODE_TABLE.size || DECODE_TABLE[code] == -1) {
      throw IllegalArgumentException("Invalid Base64 byteArray: illegal character '$ch'.")
    }
    return DECODE_TABLE[code]
  }
}
