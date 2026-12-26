package io.github.kezlab.inappmcp

internal class SnapshotCoordinator(
  private val server: InAppMcpServer,
  private val maxSnapshots: Int,
  private val maxSnapshotBytes: Long,
  private val resetMocks: () -> Pair<Int, Int>,
) {
  private val lock = Any()
  private val participants = LinkedHashMap<String, McpSnapshotParticipant>()
  private val snapshots = LinkedHashMap<String, StoredSnapshot>()

  @Volatile
  private var toolsRegistered: Boolean = false

  fun registerParticipant(participant: McpSnapshotParticipant) {
    val ns = participant.namespace.trim().lowercase()
    val name = participant.targetName.trim()
    require(ns.isNotEmpty()) { "Snapshot participant namespace must not be blank" }
    require(name.isNotEmpty()) { "Snapshot participant targetName must not be blank" }
    val id = "$ns:$name"
    synchronized(lock) {
      participants[id] = participant
    }
    ensureToolsRegistered()
  }

  fun clearAll() {
    synchronized(lock) {
      snapshots.clear()
    }
  }

  fun participantCount(): Int = synchronized(lock) { participants.size }

  fun snapshotCount(): Int = synchronized(lock) { snapshots.size }

  @Synchronized
  private fun ensureToolsRegistered() {
    if (toolsRegistered) return
    toolsRegistered = true

    server.registerTool(
      name = "state_snapshot",
      description = "Capture an in-process baseline snapshot across registered local stores (Room/SQLite, SharedPreferences, DataStore, custom state) without exposing raw secrets over MCP.",
      readOnly = false,
      schema = {
        string("name", description = "Snapshot name (default: baseline)")
        stringArray("targets", description = "Optional target IDs (e.g. db:orders-db, prefs:app_flags) or namespaces (e.g. db, prefs). Omit to snapshot all registered stores.")
        boolean("overwrite", description = "Overwrite an existing snapshot with the same name (default: true)")
      },
    ) { args ->
      handleCreateSnapshot(args)
    }

    server.registerTool(
      name = "state_restore",
      description = "Roll registered local stores back to a previously captured in-process snapshot without wiping app data via adb. Also clears leftover HTTP mocks and holds by default.",
      readOnly = false,
      schema = {
        string("name", description = "Snapshot name to restore (default: baseline)")
        stringArray("targets", description = "Optional subset of target IDs or namespaces from the snapshot to restore. Omit to restore all captured targets.")
        boolean("resetMocks", description = "Clear active HTTP mock rules and cancel pending holds after restore (default: true)")
      },
    ) { args ->
      handleRestoreSnapshot(args)
    }

    server.registerTool(
      name = "state_list_snapshots",
      description = "List captured in-process state snapshots and registered snapshotable store targets.",
      readOnly = true,
    ) {
      handleListSnapshots()
    }

    server.registerTool(
      name = "state_delete_snapshot",
      description = "Delete one named snapshot or clear all in-process snapshots from memory.",
      readOnly = false,
      schema = {
        string("name", description = "Snapshot name to delete")
        boolean("all", description = "When true, delete all retained snapshots")
      },
    ) { args ->
      handleDeleteSnapshot(args)
    }
  }

  private fun handleCreateSnapshot(args: ToolArgs): ToolResult {
    val name = (args.string("name") ?: DEFAULT_SNAPSHOT_NAME).trim()
    if (name.isEmpty()) {
      return ToolResult.error("Snapshot 'name' must not be blank.")
    }
    val overwrite = args.boolean("overwrite") ?: true
    val requestedTargets = args.stringList("targets")

    synchronized(lock) {
      val existing = snapshots.containsKey(name)
      if (existing && !overwrite) {
        return ToolResult.error("Snapshot '$name' already exists and overwrite=false.")
      }
      if (!existing && snapshots.size >= maxSnapshots) {
        val names = snapshots.keys.joinToString(", ")
        return ToolResult.error(
          "Snapshot capacity reached ($maxSnapshots max; existing: [$names]). Overwrite an existing name or call state_delete_snapshot first.",
        )
      }

      val selected = resolveParticipantsLocked(requestedTargets)
        ?: return ToolResult.error(invalidTargetsMessage(requestedTargets.orEmpty(), participants.keys))
      if (selected.isEmpty()) {
        return ToolResult.error("No snapshotable stores are registered.")
      }

      val captured = LinkedHashMap<String, CapturedTarget>(selected.size)
      var totalBytes = 0L
      for ((id, participant) in selected) {
        val remaining = (maxSnapshotBytes - totalBytes).coerceAtLeast(0L)
        val result = try {
          participant.capture(remaining)
        } catch (e: SnapshotBudgetExceededException) {
          return ToolResult.error(
            "Snapshot '$name' exceeded maxSnapshotBytes ($maxSnapshotBytes bytes) while capturing '$id': ${e.message}",
          )
        } catch (t: Throwable) {
          return ToolResult.error(
            "Failed to capture snapshot '$name' for target '$id': ${t.message ?: t::class.java.simpleName}",
          )
        }
        val bytes = result.approximateBytes.coerceAtLeast(0L)
        totalBytes += bytes
        if (totalBytes > maxSnapshotBytes) {
          return ToolResult.error(
            "Snapshot '$name' exceeded maxSnapshotBytes ($maxSnapshotBytes bytes) at target '$id' (accumulated $totalBytes bytes). Exclude large tables or narrow 'targets'.",
          )
        }
        captured[id] = CapturedTarget(
          id = id,
          namespace = participant.namespace.trim().lowercase(),
          targetName = participant.targetName.trim(),
          payload = result.payload,
          itemCount = result.itemCount,
          approximateBytes = bytes,
          details = result.details,
        )
      }

      val stored = StoredSnapshot(
        name = name,
        createdAtMs = System.currentTimeMillis(),
        totalBytes = totalBytes,
        entries = captured,
      )
      snapshots[name] = stored

      return ToolResult.json(
        linkedMapOf(
          "name" to stored.name,
          "createdAtMs" to stored.createdAtMs,
          "overwritten" to existing,
          "targetCount" to stored.entries.size,
          "totalBytes" to stored.totalBytes,
          "targets" to stored.entries.values.map { it.toSummaryMap() },
        ),
      )
    }
  }

  private fun handleRestoreSnapshot(args: ToolArgs): ToolResult {
    val name = (args.string("name") ?: DEFAULT_SNAPSHOT_NAME).trim()
    if (name.isEmpty()) {
      return ToolResult.error("Snapshot 'name' must not be blank.")
    }
    val requestedTargets = args.stringList("targets")
    val shouldResetMocks = args.boolean("resetMocks") ?: true

    val startNanos = System.nanoTime()
    synchronized(lock) {
      val snapshot = snapshots[name] ?: run {
        val available = snapshots.keys.joinToString(", ")
        return ToolResult.error("Unknown snapshot '$name'. Available snapshots: [$available].")
      }

      val selectedEntries = resolveSnapshotEntries(snapshot, requestedTargets)
        ?: return ToolResult.error(invalidTargetsMessage(requestedTargets.orEmpty(), snapshot.entries.keys))
      if (selectedEntries.isEmpty()) {
        return ToolResult.error("Snapshot '$name' has no matching targets to restore.")
      }

      // Phase 1: Fail-fast preflight check across every target BEFORE any store is mutated.
      val resolvedTargets = ArrayList<Pair<CapturedTarget, McpSnapshotParticipant>>(selectedEntries.size)
      for (entry in selectedEntries) {
        val participant = participants[entry.id]
          ?: return ToolResult.error(
            "Cannot restore snapshot '$name': target '${entry.id}' is no longer registered.",
          )
        val guardError = participant.restoreGuardError()
        if (guardError != null) {
          return ToolResult.error(
            "Cannot restore snapshot '$name' because target '${entry.id}' blocked restore: $guardError",
          )
        }
        resolvedTargets += entry to participant
      }

      // Deterministic restore order: db -> prefs -> datastore -> other namespaces, then by ID.
      resolvedTargets.sortWith(
        compareBy<Pair<CapturedTarget, McpSnapshotParticipant>>(
          { namespaceRestoreRank(it.first.namespace) },
          { it.first.id },
        ),
      )

      // Phase 2: Capture best-effort ephemeral pre-restore backups for cross-store compensation.
      val backups = LinkedHashMap<String, Any?>(resolvedTargets.size)
      val backupAvailable = HashSet<String>(resolvedTargets.size)
      val ephemeralBudget = (maxSnapshotBytes * 2L).coerceAtLeast(maxSnapshotBytes)
      for ((entry, participant) in resolvedTargets) {
        try {
          backups[entry.id] = participant.capture(ephemeralBudget).payload
          backupAvailable += entry.id
        } catch (_: SnapshotBudgetExceededException) {
          // Current dirty state may exceed budget while rolling back to a smaller clean baseline.
        } catch (_: Throwable) {
          // Continue best-effort; if restore fails we report rollback availability accurately.
        }
      }

      // Phase 3: Apply restores and compensate already-applied stores on failure.
      val applied = ArrayList<Pair<CapturedTarget, McpSnapshotParticipant>>(resolvedTargets.size)
      for ((entry, participant) in resolvedTargets) {
        try {
          participant.restore(entry.payload)
          applied += entry to participant
        } catch (t: Throwable) {
          val rollbackFailures = mutableListOf<String>()
          val rolledBack = mutableListOf<String>()
          for ((prevEntry, prevParticipant) in applied.asReversed()) {
            if (!backupAvailable.contains(prevEntry.id)) {
              rollbackFailures += "${prevEntry.id} (no ephemeral backup)"
              continue
            }
            try {
              prevParticipant.restore(backups[prevEntry.id])
              rolledBack += prevEntry.id
            } catch (rb: Throwable) {
              rollbackFailures += "${prevEntry.id} (${rb.message ?: rb::class.java.simpleName})"
            }
          }
          val rollbackNote = when {
            applied.isEmpty() -> "No stores were modified."
            rollbackFailures.isEmpty() -> "Rolled back prior targets: ${rolledBack.joinToString(", ")}."
            else -> "Rollback issues: ${rollbackFailures.joinToString("; ")}."
          }
          return ToolResult.error(
            "Failed to restore snapshot '$name' at target '${entry.id}': ${t.message ?: t::class.java.simpleName}. $rollbackNote",
          )
        }
      }

      val (clearedMocks, cancelledHolds) = if (shouldResetMocks) resetMocks() else (0 to 0)
      val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)

      return ToolResult.json(
        linkedMapOf(
          "name" to snapshot.name,
          "restoredCount" to applied.size,
          "restored" to applied.map { it.first.id },
          "resetMocks" to shouldResetMocks,
          "clearedMockRules" to clearedMocks,
          "cancelledHolds" to cancelledHolds,
          "durationMs" to durationMs,
        ),
      )
    }
  }

  private fun handleListSnapshots(): ToolResult {
    synchronized(lock) {
      val participantViews = participants.entries
        .sortedWith(compareBy({ namespaceRestoreRank(it.value.namespace.trim().lowercase()) }, { it.key }))
        .map { (id, p) ->
          val guardError = p.restoreGuardError()
          val map = linkedMapOf<String, Any?>(
            "id" to id,
            "namespace" to p.namespace.trim().lowercase(),
            "name" to p.targetName.trim(),
            "canRestore" to (guardError == null),
          )
          if (guardError != null) map["restoreBlockedReason"] = guardError
          map
        }

      val snapshotViews = snapshots.values.map { s ->
        linkedMapOf(
          "name" to s.name,
          "createdAtMs" to s.createdAtMs,
          "targetCount" to s.entries.size,
          "totalBytes" to s.totalBytes,
          "targets" to s.entries.values.map { it.toSummaryMap() },
        )
      }

      return ToolResult.json(
        linkedMapOf(
          "maxSnapshots" to maxSnapshots,
          "maxSnapshotBytes" to maxSnapshotBytes,
          "participantCount" to participantViews.size,
          "participants" to participantViews,
          "snapshotCount" to snapshotViews.size,
          "snapshots" to snapshotViews,
        ),
      )
    }
  }

  private fun handleDeleteSnapshot(args: ToolArgs): ToolResult {
    val deleteAll = args.boolean("all") ?: false
    synchronized(lock) {
      if (deleteAll) {
        val count = snapshots.size
        snapshots.clear()
        return ToolResult.json(
          linkedMapOf(
            "deletedCount" to count,
            "status" to "cleared",
          ),
        )
      }
      val name = args.string("name")?.trim()?.takeIf { it.isNotEmpty() }
        ?: return ToolResult.error("Specify 'name' or set all=true to delete snapshots.")
      val removed = snapshots.remove(name)
        ?: return ToolResult.error("Unknown snapshot '$name'. Available snapshots: [${snapshots.keys.joinToString(", ")}].")
      return ToolResult.json(
        linkedMapOf(
          "name" to removed.name,
          "freedBytes" to removed.totalBytes,
          "status" to "deleted",
        ),
      )
    }
  }

  private fun resolveParticipantsLocked(requestedTargets: List<String>?): List<Pair<String, McpSnapshotParticipant>>? {
    val ordered = participants.entries
      .sortedWith(compareBy({ namespaceRestoreRank(it.value.namespace.trim().lowercase()) }, { it.key }))
      .map { it.key to it.value }
    if (requestedTargets.isNullOrEmpty()) return ordered

    val matched = LinkedHashMap<String, McpSnapshotParticipant>()
    for (rawFilter in requestedTargets) {
      val filter = rawFilter.trim()
      if (filter.isEmpty()) continue
      val filterLower = filter.lowercase()
      var foundAny = false
      for ((id, participant) in ordered) {
        val ns = participant.namespace.trim().lowercase()
        if (id == filter || id.lowercase() == filterLower || ns == filterLower) {
          matched[id] = participant
          foundAny = true
        }
      }
      if (!foundAny) return null
    }
    return matched.entries.map { it.key to it.value }
  }

  private fun resolveSnapshotEntries(
    snapshot: StoredSnapshot,
    requestedTargets: List<String>?,
  ): List<CapturedTarget>? {
    if (requestedTargets.isNullOrEmpty()) return snapshot.entries.values.toList()

    val matched = LinkedHashMap<String, CapturedTarget>()
    for (rawFilter in requestedTargets) {
      val filter = rawFilter.trim()
      if (filter.isEmpty()) continue
      val filterLower = filter.lowercase()
      var foundAny = false
      for ((id, entry) in snapshot.entries) {
        if (id == filter || id.lowercase() == filterLower || entry.namespace == filterLower) {
          matched[id] = entry
          foundAny = true
        }
      }
      if (!foundAny) return null
    }
    return matched.values.toList()
  }

  private fun invalidTargetsMessage(requested: List<String>, available: Set<String>): String {
    val availableList = available.sorted().joinToString(", ")
    return "Unknown target(s) in ${requested.joinToString(", ")}. Available targets: [$availableList]."
  }

  private fun namespaceRestoreRank(namespace: String): Int = when (namespace) {
    "db" -> 0
    "prefs" -> 1
    "datastore" -> 2
    "state" -> 3
    else -> 4
  }

  private data class CapturedTarget(
    val id: String,
    val namespace: String,
    val targetName: String,
    val payload: Any?,
    val itemCount: Int,
    val approximateBytes: Long,
    val details: Map<String, Any?>,
  ) {
    fun toSummaryMap(): Map<String, Any?> {
      val map = linkedMapOf<String, Any?>(
        "id" to id,
        "namespace" to namespace,
        "name" to targetName,
        "itemCount" to itemCount,
        "approximateBytes" to approximateBytes,
      )
      if (details.isNotEmpty()) map["details"] = details
      return map
    }
  }

  private data class StoredSnapshot(
    val name: String,
    val createdAtMs: Long,
    val totalBytes: Long,
    val entries: Map<String, CapturedTarget>,
  )

  companion object {
    private const val DEFAULT_SNAPSHOT_NAME = "baseline"
  }
}
