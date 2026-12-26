package io.github.kezlab.inappmcp

/**
 * Release no-op drop-in replacement for snapshot APIs in `:inapp-mcp-core`.
 */
data class McpSnapshotPayload(
  val payload: Any?,
  val itemCount: Int = 0,
  val approximateBytes: Long = 0L,
  val details: Map<String, Any?> = emptyMap(),
)

class SnapshotBudgetExceededException(message: String) : IllegalStateException(message)

interface McpSnapshotParticipant {
  val namespace: String
  val targetName: String
  fun restoreGuardError(): String? = null
  fun capture(maxBytes: Long): McpSnapshotPayload
  fun restore(payload: Any?)
}

interface McpSnapshotSupport {
  fun registerSnapshotParticipant(participant: McpSnapshotParticipant)
  fun clearSnapshots()
}

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerSnapshotParticipant(participant: McpSnapshotParticipant) = Unit

@Suppress("UNUSED_PARAMETER")
fun <T> InAppMcpServer.registerStateSnapshot(
  name: String,
  capture: () -> T,
  restore: (T) -> Unit,
) = Unit
