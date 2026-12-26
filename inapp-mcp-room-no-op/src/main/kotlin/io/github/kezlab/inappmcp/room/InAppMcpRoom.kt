package io.github.kezlab.inappmcp.room

import android.database.sqlite.SQLiteOpenHelper
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import io.github.kezlab.inappmcp.InAppMcpServer

/**
 * Release no-op drop-in replacement for `:inapp-mcp-room`.
 * Exposes the identical public API with zero SQL inspection or runtime overhead.
 */
class McpDatabaseConfig {
  var allowWrite: Boolean = false
  var allowDdl: Boolean = false
  var maxRows: Int = 100
  var redactedTables: Set<String> = emptySet()
  var redactedColumns: Set<String> = emptySet()
  var excludedSnapshotTables: Set<String> = emptySet()
  var maxSnapshotBytes: Long = 16L * 1024L * 1024L
}

data class McpTableInfo(
  val name: String,
  val type: String,
  val schema: String? = null,
)

data class McpQueryResult(
  val columns: List<String>,
  val rows: List<Map<String, Any?>>,
  val truncated: Boolean,
)

interface McpSqlDatabase {
  fun listTables(includeSchema: Boolean): List<McpTableInfo>
  fun query(sql: String, maxRows: Int): McpQueryResult
  fun execute(sql: String)
}

data class McpSqlTableSnapshot(
  val name: String,
  val columns: List<String>,
  val rows: List<List<Any?>>,
)

data class McpSqlDatabaseSnapshot(
  val tables: List<McpSqlTableSnapshot>,
  val sqliteSequence: List<Pair<String, Long>> = emptyList(),
  val totalRows: Int = tables.sumOf { it.rows.size },
  val approximateBytes: Long = 0L,
  val skippedVirtualTables: List<String> = emptyList(),
)

interface McpSnapshottableSqlDatabase : McpSqlDatabase {
  fun captureSnapshot(
    excludedTables: Set<String>,
    maxBytes: Long,
  ): McpSqlDatabaseSnapshot

  fun restoreSnapshot(snapshot: McpSqlDatabaseSnapshot)
}

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerDatabase(
  name: String,
  database: McpSqlDatabase,
  configure: McpDatabaseConfig.() -> Unit = {},
) = Unit

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerRoomDatabase(
  name: String,
  database: RoomDatabase,
  configure: McpDatabaseConfig.() -> Unit = {},
) = Unit

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerSupportSqliteDatabase(
  name: String,
  openHelper: SupportSQLiteOpenHelper,
  onWrite: (() -> Unit)? = null,
  configure: McpDatabaseConfig.() -> Unit = {},
) = Unit

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerSqliteDatabase(
  name: String,
  openHelper: SQLiteOpenHelper,
  onWrite: (() -> Unit)? = null,
  configure: McpDatabaseConfig.() -> Unit = {},
) = Unit
