package io.github.kezlab.inappmcp

/**
 * In-process snapshot payload returned by a [McpSnapshotParticipant].
 *
 * [payload] stays strictly in process memory and is NEVER serialized into HTTP/MCP responses,
 * preserving redacted secrets and binary BLOBs faithfully across restore cycles.
 */
data class McpSnapshotPayload(
  val payload: Any?,
  val itemCount: Int = 0,
  val approximateBytes: Long = 0L,
  val details: Map<String, Any?> = emptyMap(),
)

/**
 * Thrown by a [McpSnapshotParticipant] when capturing state would exceed the configured byte budget.
 */
class SnapshotBudgetExceededException(message: String) : IllegalStateException(message)

/**
 * Participant in unified cross-store state snapshots (`state_snapshot` / `state_restore`).
 *
 * Implemented automatically by storage modules (`:inapp-mcp-room`, `:inapp-mcp-prefs`,
 * `:inapp-mcp-datastore`) and custom state hooks.
 */
interface McpSnapshotParticipant {
  /** Logical namespace, e.g. `"db"`, `"prefs"`, `"datastore"`, `"state"`. */
  val namespace: String

  /** Registered target name within [namespace], e.g. `"orders-db"` or `"app_flags"`. */
  val targetName: String

  /**
   * Preflight check invoked before ANY participant is mutated during `state_restore`.
   * Return a human-readable error message when restoring is disallowed, or `null` when allowed.
   */
  fun restoreGuardError(): String? = null

  /** Captures the current state into an opaque in-process [McpSnapshotPayload]. */
  fun capture(maxBytes: Long): McpSnapshotPayload

  /** Restores state atomically from a previously captured [payload]. */
  fun restore(payload: Any?)
}

/**
 * Optional capability implemented by [InAppMcpServer] instances that support unified state snapshots.
 *
 * Kept as a separate interface so existing [InAppMcpServer] implementations stay source and binary compatible.
 */
interface McpSnapshotSupport {
  fun registerSnapshotParticipant(participant: McpSnapshotParticipant)
  fun clearSnapshots()
}

/**
 * Register a [McpSnapshotParticipant] with this [InAppMcpServer].
 * On release (`*-no-op`) builds, this is a no-op.
 */
fun InAppMcpServer.registerSnapshotParticipant(participant: McpSnapshotParticipant) {
  if (!isEnabled) return
  (this as? McpSnapshotSupport)?.registerSnapshotParticipant(participant)
}

/**
 * Register a custom in-memory state hook (for example, a `MutableStateFlow` or session cache)
 * so it participates in unified `state_snapshot` / `state_restore` checkpoints alongside
 * Room, SharedPreferences, and DataStore.
 */
fun <T> InAppMcpServer.registerStateSnapshot(
  name: String,
  capture: () -> T,
  restore: (T) -> Unit,
) {
  if (!isEnabled) return
  val trimmed = name.trim()
  require(trimmed.isNotEmpty()) { "State snapshot participant name must not be blank" }
  @Suppress("UNCHECKED_CAST")
  registerSnapshotParticipant(
    object : McpSnapshotParticipant {
      override val namespace: String = "state"
      override val targetName: String = trimmed

      override fun capture(maxBytes: Long): McpSnapshotPayload =
        McpSnapshotPayload(payload = capture(), itemCount = 1, approximateBytes = 0L)

      override fun restore(payload: Any?) {
        restore(payload as T)
      }
    },
  )
}
