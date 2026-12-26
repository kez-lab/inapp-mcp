package io.github.kezlab.inappmcp.room

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.McpSnapshotParticipant
import io.github.kezlab.inappmcp.McpSnapshotPayload
import io.github.kezlab.inappmcp.SnapshotBudgetExceededException
import io.github.kezlab.inappmcp.ToolResult
import io.github.kezlab.inappmcp.registerSnapshotParticipant
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Configuration for exposing a Room / SQLite database via In-App MCP.
 * Defaults to strict read-only mode (`allowWrite = false`, `allowDdl = false`).
 */
class McpDatabaseConfig {
  /** Allow INSERT / UPDATE / DELETE / REPLACE via `db_execute`. Default is false (read-only). */
  var allowWrite: Boolean = false

  /** Allow DDL statements (DROP, ALTER, CREATE, ATTACH, VACUUM, etc.) in `db_execute`. Default is false. */
  var allowDdl: Boolean = false

  /** Hard cap on returned rows per `db_query` call to protect agent context windows. */
  var maxRows: Int = 100

  /** Table names blocked from both `db_query` and `db_execute` (case-insensitive). */
  var redactedTables: Set<String> = emptySet()

  /** Column names whose values are replaced with `***REDACTED***` in `db_query` output (case-insensitive). */
  var redactedColumns: Set<String> = emptySet()

  /** Table names excluded from in-process `state_snapshot` / `state_restore` (case-insensitive). */
  var excludedSnapshotTables: Set<String> = emptySet()

  /** Maximum in-memory byte budget for a single database snapshot (default: 16 MB). */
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

/**
 * Pluggable SQLite database backend used by `:inapp-mcp-room`.
 * Abstracts Room, SupportSQLite, Android SQLiteOpenHelper, and JVM test doubles.
 */
interface McpSqlDatabase {
  fun listTables(includeSchema: Boolean): List<McpTableInfo>
  fun query(sql: String, maxRows: Int): McpQueryResult
  fun execute(sql: String)
}

/**
 * In-process snapshot of a single SQL table preserving exact SQLite storage types
 * (`Null`, `Long`, `Double`, `String`, `ByteArray`).
 */
data class McpSqlTableSnapshot(
  val name: String,
  val columns: List<String>,
  val rows: List<List<Any?>>,
)

/**
 * In-process snapshot of a registered Room / SQLite database including `sqlite_sequence` state.
 */
data class McpSqlDatabaseSnapshot(
  val tables: List<McpSqlTableSnapshot>,
  val sqliteSequence: List<Pair<String, Long>> = emptyList(),
  val totalRows: Int = tables.sumOf { it.rows.size },
  val approximateBytes: Long = 0L,
  val skippedVirtualTables: List<String> = emptyList(),
)

/**
 * Optional capability implemented by [McpSqlDatabase] backends that support live transactional
 * in-process snapshot and restore (`state_snapshot` / `state_restore`).
 */
interface McpSnapshottableSqlDatabase : McpSqlDatabase {
  fun captureSnapshot(
    excludedTables: Set<String>,
    maxBytes: Long,
  ): McpSqlDatabaseSnapshot

  fun restoreSnapshot(snapshot: McpSqlDatabaseSnapshot)
}

/**
 * Register a custom [McpSqlDatabase] backend with this [InAppMcpServer].
 */
fun InAppMcpServer.registerDatabase(
  name: String,
  database: McpSqlDatabase,
  configure: McpDatabaseConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  val trimmed = name.trim()
  require(trimmed.isNotEmpty()) { "Database name must not be blank" }
  val cfg = McpDatabaseConfig().apply(configure)
  DatabaseRegistry.forServer(this).register(trimmed, database, cfg)
}

/**
 * Register an AndroidX [RoomDatabase].
 * When `allowWrite = true`, `db_execute` automatically triggers Room's `InvalidationTracker`
 * so active Compose / Flow / LiveData observers refresh immediately.
 */
fun InAppMcpServer.registerRoomDatabase(
  name: String,
  database: RoomDatabase,
  configure: McpDatabaseConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  registerSupportSqliteDatabase(
    name = name,
    openHelper = database.openHelper,
    onWrite = { notifyRoomInvalidation(database) },
    configure = configure,
  )
}

/**
 * Register an AndroidX [SupportSQLiteOpenHelper] (Room, SQLDelight, or custom SupportSQLite).
 */
fun InAppMcpServer.registerSupportSqliteDatabase(
  name: String,
  openHelper: SupportSQLiteOpenHelper,
  onWrite: (() -> Unit)? = null,
  configure: McpDatabaseConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  registerDatabase(
    name = name,
    database = SupportSqliteDatabaseAdapter(openHelper, onWrite),
    configure = configure,
  )
}

/**
 * Register a standard Android [SQLiteOpenHelper].
 */
fun InAppMcpServer.registerSqliteDatabase(
  name: String,
  openHelper: SQLiteOpenHelper,
  onWrite: (() -> Unit)? = null,
  configure: McpDatabaseConfig.() -> Unit = {},
) {
  if (!isEnabled) return
  registerDatabase(
    name = name,
    database = AndroidSqliteDatabaseAdapter(openHelper, onWrite),
    configure = configure,
  )
}

private fun notifyRoomInvalidation(database: RoomDatabase) {
  runCatching {
    val tracker = database.invalidationTracker
    val method = tracker.javaClass.methods.firstOrNull {
      (it.name == "refreshVersionsAsync" || it.name == "refreshAsync") && it.parameterTypes.isEmpty()
    }
    method?.invoke(tracker)
  }
}

private class RegisteredDatabase(
  val name: String,
  val backend: McpSqlDatabase,
  val config: McpDatabaseConfig,
) {
  val redactedTablesLower: Set<String> = config.redactedTables.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
  val redactedColumnsLower: Set<String> = config.redactedColumns.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
  val excludedSnapshotTablesLower: Set<String> = config.excludedSnapshotTables.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
}

private class DatabaseSnapshotParticipant(
  private val db: RegisteredDatabase,
  private val snapshottable: McpSnapshottableSqlDatabase,
) : McpSnapshotParticipant {
  override val namespace: String = "db"
  override val targetName: String = db.name

  override fun restoreGuardError(): String? =
    if (db.config.allowWrite) {
      null
    } else {
      "Database '${db.name}' is read-only. Enable allowWrite = true in registerRoomDatabase/registerSqliteDatabase to allow state_restore."
    }

  override fun capture(maxBytes: Long): McpSnapshotPayload {
    val effectiveBudget = minOf(
      maxBytes.coerceAtLeast(0L),
      db.config.maxSnapshotBytes.coerceAtLeast(1024L),
    )
    val snapshot = snapshottable.captureSnapshot(
      excludedTables = db.excludedSnapshotTablesLower,
      maxBytes = effectiveBudget,
    )
    val details = linkedMapOf<String, Any?>(
      "tableCount" to snapshot.tables.size,
      "totalRows" to snapshot.totalRows,
    )
    if (snapshot.skippedVirtualTables.isNotEmpty()) {
      details["skippedVirtualTableCount"] = snapshot.skippedVirtualTables.size
    }
    return McpSnapshotPayload(
      payload = snapshot,
      itemCount = snapshot.totalRows,
      approximateBytes = snapshot.approximateBytes,
      details = details,
    )
  }

  override fun restore(payload: Any?) {
    val snapshot = payload as? McpSqlDatabaseSnapshot
      ?: throw IllegalStateException("Invalid SQL snapshot payload for database '${db.name}'.")
    snapshottable.restoreSnapshot(snapshot)
  }
}

private class DatabaseRegistry(private val server: InAppMcpServer) {
  private val databases = ConcurrentHashMap<String, RegisteredDatabase>()
  @Volatile
  private var toolsRegistered = false

  fun register(name: String, backend: McpSqlDatabase, config: McpDatabaseConfig) {
    val registered = RegisteredDatabase(name, backend, config)
    databases[name] = registered
    ensureToolsRegistered()
    if (backend is McpSnapshottableSqlDatabase) {
      server.registerSnapshotParticipant(DatabaseSnapshotParticipant(registered, backend))
    }
  }

  @Synchronized
  private fun ensureToolsRegistered() {
    if (toolsRegistered) return
    toolsRegistered = true

    server.registerTool(
      name = "db_list_databases",
      description = "List Room/SQLite databases registered with In-App MCP and their safety settings.",
      readOnly = true,
    ) {
      val items = databases.values.sortedBy { it.name }.map { db ->
        linkedMapOf(
          "name" to db.name,
          "allowWrite" to db.config.allowWrite,
          "allowDdl" to db.config.allowDdl,
          "maxRows" to db.config.maxRows,
          "redactedTables" to db.config.redactedTables.sorted(),
          "redactedColumns" to db.config.redactedColumns.sorted(),
        )
      }
      ToolResult.json(items)
    }

    server.registerTool(
      name = "db_list_tables",
      description = "List tables and views in a registered SQLite/Room database along with CREATE TABLE schemas.",
      readOnly = true,
      schema = {
        string("database", description = "Registered database name (optional if only 1 database is registered)")
        boolean("includeSchema", description = "Include CREATE TABLE SQL schema (default true)")
      },
    ) { args ->
      val db = resolveDatabase(args.string("database"))
        ?: return@registerTool ToolResult.error(missingDatabaseMessage(args.string("database")))
      val includeSchema = args.boolean("includeSchema") ?: true
      val tables = db.backend.listTables(includeSchema).map { t ->
        val redacted = db.redactedTablesLower.contains(t.name.lowercase())
        linkedMapOf<String, Any?>(
          "name" to t.name,
          "type" to t.type,
          "redacted" to redacted,
          "schema" to if (redacted || !includeSchema) null else t.schema,
        )
      }
      ToolResult.json(
        linkedMapOf(
          "database" to db.name,
          "tableCount" to tables.size,
          "tables" to tables,
        ),
      )
    }

    server.registerTool(
      name = "db_query",
      description = "Execute a read-only SELECT query on a registered Room/SQLite database and return JSON rows.",
      readOnly = true,
      schema = {
        string("sql", description = "Read-only SQL query (SELECT / WITH / EXPLAIN / read-only PRAGMA)", required = true)
        string("database", description = "Registered database name (optional if only 1 database is registered)")
        integer("limit", description = "Maximum rows to return (capped by database maxRows)")
      },
    ) { args ->
      val db = resolveDatabase(args.string("database"))
        ?: return@registerTool ToolResult.error(missingDatabaseMessage(args.string("database")))
      val sql = args.requireString("sql")
      val validationError = McpSqlGuard.validateReadQuery(sql, db.redactedTablesLower)
      if (validationError != null) {
        return@registerTool ToolResult.error(validationError)
      }
      val effectiveLimit = (args.int("limit") ?: db.config.maxRows).coerceIn(1, db.config.maxRows.coerceAtLeast(1))
      val result = db.backend.query(sql, effectiveLimit)
      val sanitizedRows = if (db.redactedColumnsLower.isEmpty()) {
        result.rows
      } else {
        result.rows.map { row ->
          val copy = LinkedHashMap<String, Any?>(row.size)
          for ((k, v) in row) {
            copy[k] = if (db.redactedColumnsLower.contains(k.lowercase())) REDACTED_VALUE else v
          }
          copy
        }
      }
      ToolResult.json(
        linkedMapOf(
          "database" to db.name,
          "columns" to result.columns,
          "rowCount" to sanitizedRows.size,
          "truncated" to result.truncated,
          "rows" to sanitizedRows,
        ),
      )
    }

    server.registerTool(
      name = "db_execute",
      description = "Execute an INSERT/UPDATE/DELETE statement on a writable Room/SQLite database and notify Room observers.",
      readOnly = false,
      schema = {
        string("sql", description = "Write SQL statement (INSERT / UPDATE / DELETE / REPLACE)", required = true)
        string("database", description = "Registered database name (optional if only 1 database is registered)")
      },
    ) { args ->
      val db = resolveDatabase(args.string("database"))
        ?: return@registerTool ToolResult.error(missingDatabaseMessage(args.string("database")))
      if (!db.config.allowWrite) {
        return@registerTool ToolResult.error(
          "Database '${db.name}' is read-only. Enable allowWrite = true in registerRoomDatabase/registerSqliteDatabase to allow db_execute.",
        )
      }
      val sql = args.requireString("sql")
      val validationError = McpSqlGuard.validateWriteStatement(sql, db.config.allowDdl, db.redactedTablesLower)
      if (validationError != null) {
        return@registerTool ToolResult.error(validationError)
      }
      db.backend.execute(sql)
      ToolResult.json(
        linkedMapOf(
          "database" to db.name,
          "status" to "executed",
        ),
      )
    }
  }

  private fun resolveDatabase(requested: String?): RegisteredDatabase? {
    val name = requested?.trim()?.takeIf { it.isNotEmpty() }
    if (name != null) return databases[name]
    if (databases.size == 1) return databases.values.first()
    return null
  }

  private fun missingDatabaseMessage(requested: String?): String {
    val available = databases.keys.sorted().joinToString(", ")
    return if (requested.isNullOrBlank()) {
      "Multiple or zero databases registered (available: [$available]). Specify the 'database' argument."
    } else {
      "Unknown database '$requested'. Available databases: [$available]."
    }
  }

  companion object {
    private const val REDACTED_VALUE = "***REDACTED***"
    private val registries = WeakHashMap<InAppMcpServer, DatabaseRegistry>()

    fun forServer(server: InAppMcpServer): DatabaseRegistry = synchronized(registries) {
      registries.getOrPut(server) { DatabaseRegistry(server) }
    }
  }
}

internal object McpSqlGuard {
  private val READ_KEYWORDS = setOf("SELECT", "WITH", "EXPLAIN", "VALUES")
  private val WRITE_KEYWORDS = setOf("INSERT", "UPDATE", "DELETE", "REPLACE")
  private val READ_ONLY_PRAGMAS = setOf(
    "TABLE_INFO",
    "TABLE_XINFO",
    "INDEX_LIST",
    "INDEX_INFO",
    "FOREIGN_KEY_LIST",
    "DATABASE_LIST",
    "USER_VERSION",
  )

  fun validateReadQuery(sql: String, redactedTablesLower: Set<String>): String? {
    val cleaned = stripCommentsAndWhitespace(sql)
    if (cleaned.isEmpty()) return "SQL query must not be blank."
    if (hasMultipleStatements(sql)) return "Multiple SQL statements in a single call are not allowed."

    val keyword = firstKeyword(cleaned)
    val allowed = when {
      keyword in READ_KEYWORDS -> true
      keyword == "PRAGMA" -> isReadOnlyPragma(cleaned)
      else -> false
    }
    if (!allowed) {
      return "db_query only allows read-only SELECT/WITH/EXPLAIN/read-only PRAGMA statements (got '$keyword')."
    }
    return checkRedactedTables(cleaned, redactedTablesLower)
  }

  fun validateWriteStatement(sql: String, allowDdl: Boolean, redactedTablesLower: Set<String>): String? {
    val cleaned = stripCommentsAndWhitespace(sql)
    if (cleaned.isEmpty()) return "SQL statement must not be blank."
    if (hasMultipleStatements(sql)) return "Multiple SQL statements in a single call are not allowed."

    val keyword = firstKeyword(cleaned)
    if (keyword !in WRITE_KEYWORDS && !allowDdl) {
      return "Statement '$keyword' is blocked because allowDdl is false. Only INSERT/UPDATE/DELETE/REPLACE are allowed."
    }
    return checkRedactedTables(cleaned, redactedTablesLower)
  }

  private fun checkRedactedTables(sql: String, redactedTablesLower: Set<String>): String? {
    for (table in redactedTablesLower) {
      val regex = Regex("(?i)(?<![A-Za-z0-9_])${Regex.escape(table)}(?![A-Za-z0-9_])")
      if (regex.containsMatchIn(sql)) {
        return "Access to redacted table '$table' is blocked."
      }
    }
    return null
  }

  private fun isReadOnlyPragma(cleaned: String): Boolean {
    if (cleaned.contains('=')) return false
    val rest = cleaned.removePrefix("PRAGMA").removePrefix("pragma").trim()
    val pragmaName = rest.takeWhile { it.isLetterOrDigit() || it == '_' }.uppercase()
    return pragmaName in READ_ONLY_PRAGMAS
  }

  private fun firstKeyword(cleaned: String): String =
    cleaned.takeWhile { it.isLetter() }.uppercase()

  private fun stripCommentsAndWhitespace(sql: String): String {
    var i = 0
    val n = sql.length
    while (i < n) {
      when {
        sql[i].isWhitespace() -> i++
        i + 1 < n && sql[i] == '-' && sql[i + 1] == '-' -> {
          i += 2
          while (i < n && sql[i] != '\n') i++
        }
        i + 1 < n && sql[i] == '/' && sql[i + 1] == '*' -> {
          i += 2
          while (i + 1 < n && !(sql[i] == '*' && sql[i + 1] == '/')) i++
          i = (i + 2).coerceAtMost(n)
        }
        else -> break
      }
    }
    return sql.substring(i).trim()
  }

  private fun hasMultipleStatements(sql: String): Boolean {
    var inSingle = false
    var inDouble = false
    var seenSemicolon = false
    var i = 0
    val n = sql.length
    while (i < n) {
      val c = sql[i]
      if (!inSingle && !inDouble) {
        if (i + 1 < n && c == '-' && sql[i + 1] == '-') {
          i += 2
          while (i < n && sql[i] != '\n') i++
          continue
        }
        if (i + 1 < n && c == '/' && sql[i + 1] == '*') {
          i += 2
          while (i + 1 < n && !(sql[i] == '*' && sql[i + 1] == '/')) i++
          i = (i + 2).coerceAtMost(n)
          continue
        }
      }
      when {
        c == '\'' && !inDouble -> {
          if (inSingle && i + 1 < n && sql[i + 1] == '\'') {
            i += 2
            continue
          }
          inSingle = !inSingle
        }
        c == '"' && !inSingle -> {
          if (inDouble && i + 1 < n && sql[i + 1] == '"') {
            i += 2
            continue
          }
          inDouble = !inDouble
        }
        c == ';' && !inSingle && !inDouble -> {
          seenSemicolon = true
        }
        seenSemicolon && !c.isWhitespace() -> return true
      }
      i++
    }
    return false
  }
}

private class SupportSqliteDatabaseAdapter(
  private val openHelper: SupportSQLiteOpenHelper,
  private val onWrite: (() -> Unit)?,
) : McpSnapshottableSqlDatabase {
  override fun listTables(includeSchema: Boolean): List<McpTableInfo> {
    val db = openHelper.readableDatabase
    val sql = "SELECT name, type, sql FROM sqlite_master WHERE type IN ('table', 'view') AND name NOT LIKE 'sqlite_%' ORDER BY name"
    return db.query(sql).use { cursor ->
      readTableInfo(cursor, includeSchema)
    }
  }

  override fun query(sql: String, maxRows: Int): McpQueryResult {
    val db = openHelper.readableDatabase
    return db.query(sql).use { cursor ->
      readQueryCursor(cursor, maxRows)
    }
  }

  override fun execute(sql: String) {
    openHelper.writableDatabase.execSQL(sql)
    onWrite?.invoke()
  }

  override fun captureSnapshot(
    excludedTables: Set<String>,
    maxBytes: Long,
  ): McpSqlDatabaseSnapshot {
    val db = openHelper.readableDatabase
    db.beginTransactionNonExclusive()
    try {
      val snapshot = captureSupportDatabaseSnapshot(db, excludedTables, maxBytes)
      db.setTransactionSuccessful()
      return snapshot
    } finally {
      db.endTransaction()
    }
  }

  override fun restoreSnapshot(snapshot: McpSqlDatabaseSnapshot) {
    val db = openHelper.writableDatabase
    db.beginTransaction()
    try {
      db.query("PRAGMA defer_foreign_keys = ON").use { it.moveToFirst() }
      for (table in snapshot.tables) {
        db.execSQL("DELETE FROM ${quoteSqlIdentifier(table.name)}")
      }
      for (table in snapshot.tables) {
        if (table.rows.isEmpty() || table.columns.isEmpty()) continue
        val colList = table.columns.joinToString(", ") { quoteSqlIdentifier(it) }
        val placeholders = table.columns.joinToString(", ") { "?" }
        val insertSql = "INSERT INTO ${quoteSqlIdentifier(table.name)} ($colList) VALUES ($placeholders)"
        db.compileStatement(insertSql).use { stmt ->
          for (row in table.rows) {
            stmt.clearBindings()
            for (i in row.indices) {
              when (val value = row[i]) {
                null -> stmt.bindNull(i + 1)
                is Long -> stmt.bindLong(i + 1, value)
                is Int -> stmt.bindLong(i + 1, value.toLong())
                is Double -> stmt.bindDouble(i + 1, value)
                is Float -> stmt.bindDouble(i + 1, value.toDouble())
                is String -> stmt.bindString(i + 1, value)
                is ByteArray -> stmt.bindBlob(i + 1, value)
                else -> stmt.bindString(i + 1, value.toString())
              }
            }
            stmt.executeInsert()
          }
        }
      }
      if (hasSqliteSequenceTable { db.query(it) }) {
        db.compileStatement("DELETE FROM sqlite_sequence WHERE name = ?").use { deleteSeq ->
          for (table in snapshot.tables) {
            deleteSeq.clearBindings()
            deleteSeq.bindString(1, table.name)
            deleteSeq.executeUpdateDelete()
          }
        }
        if (snapshot.sqliteSequence.isNotEmpty()) {
          db.compileStatement("INSERT INTO sqlite_sequence (name, seq) VALUES (?, ?)").use { insertSeq ->
            for ((tableName, seq) in snapshot.sqliteSequence) {
              insertSeq.clearBindings()
              insertSeq.bindString(1, tableName)
              insertSeq.bindLong(2, seq)
              insertSeq.executeInsert()
            }
          }
        }
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    onWrite?.invoke()
  }
}

private class AndroidSqliteDatabaseAdapter(
  private val openHelper: SQLiteOpenHelper,
  private val onWrite: (() -> Unit)?,
) : McpSnapshottableSqlDatabase {
  override fun listTables(includeSchema: Boolean): List<McpTableInfo> {
    val db = openHelper.readableDatabase
    val sql = "SELECT name, type, sql FROM sqlite_master WHERE type IN ('table', 'view') AND name NOT LIKE 'sqlite_%' ORDER BY name"
    return db.rawQuery(sql, null).use { cursor ->
      readTableInfo(cursor, includeSchema)
    }
  }

  override fun query(sql: String, maxRows: Int): McpQueryResult {
    val db = openHelper.readableDatabase
    return db.rawQuery(sql, null).use { cursor ->
      readQueryCursor(cursor, maxRows)
    }
  }

  override fun execute(sql: String) {
    openHelper.writableDatabase.execSQL(sql)
    onWrite?.invoke()
  }

  override fun captureSnapshot(
    excludedTables: Set<String>,
    maxBytes: Long,
  ): McpSqlDatabaseSnapshot {
    val db = openHelper.readableDatabase
    db.beginTransactionNonExclusive()
    try {
      val snapshot = captureAndroidDatabaseSnapshot(db, excludedTables, maxBytes)
      db.setTransactionSuccessful()
      return snapshot
    } finally {
      db.endTransaction()
    }
  }

  override fun restoreSnapshot(snapshot: McpSqlDatabaseSnapshot) {
    val db = openHelper.writableDatabase
    db.beginTransaction()
    try {
      db.rawQuery("PRAGMA defer_foreign_keys = ON", null).use { it.moveToFirst() }
      for (table in snapshot.tables) {
        db.execSQL("DELETE FROM ${quoteSqlIdentifier(table.name)}")
      }
      for (table in snapshot.tables) {
        if (table.rows.isEmpty() || table.columns.isEmpty()) continue
        val colList = table.columns.joinToString(", ") { quoteSqlIdentifier(it) }
        val placeholders = table.columns.joinToString(", ") { "?" }
        val insertSql = "INSERT INTO ${quoteSqlIdentifier(table.name)} ($colList) VALUES ($placeholders)"
        db.compileStatement(insertSql).use { stmt ->
          for (row in table.rows) {
            stmt.clearBindings()
            for (i in row.indices) {
              when (val value = row[i]) {
                null -> stmt.bindNull(i + 1)
                is Long -> stmt.bindLong(i + 1, value)
                is Int -> stmt.bindLong(i + 1, value.toLong())
                is Double -> stmt.bindDouble(i + 1, value)
                is Float -> stmt.bindDouble(i + 1, value.toDouble())
                is String -> stmt.bindString(i + 1, value)
                is ByteArray -> stmt.bindBlob(i + 1, value)
                else -> stmt.bindString(i + 1, value.toString())
              }
            }
            stmt.executeInsert()
          }
        }
      }
      if (hasSqliteSequenceTable { db.rawQuery(it, null) }) {
        db.compileStatement("DELETE FROM sqlite_sequence WHERE name = ?").use { deleteSeq ->
          for (table in snapshot.tables) {
            deleteSeq.clearBindings()
            deleteSeq.bindString(1, table.name)
            deleteSeq.executeUpdateDelete()
          }
        }
        if (snapshot.sqliteSequence.isNotEmpty()) {
          db.compileStatement("INSERT INTO sqlite_sequence (name, seq) VALUES (?, ?)").use { insertSeq ->
            for ((tableName, seq) in snapshot.sqliteSequence) {
              insertSeq.clearBindings()
              insertSeq.bindString(1, tableName)
              insertSeq.bindLong(2, seq)
              insertSeq.executeInsert()
            }
          }
        }
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    onWrite?.invoke()
  }
}

private val INTERNAL_SQLITE_TABLES_LOWER = setOf(
  "android_metadata",
  "room_master_table",
)

internal data class SnapshotTablePlan(
  val includedTables: List<String>,
  val skippedVirtualTables: List<String>,
)

internal fun buildSnapshotTablePlan(
  rawTables: List<Pair<String, String?>>,
  excludedTablesLower: Set<String>,
): SnapshotTablePlan {
  val virtualTables = rawTables
    .filter { (_, sql) ->
      sql?.trimStart()?.startsWith("CREATE VIRTUAL TABLE", ignoreCase = true) == true
    }
    .map { it.first }
  val virtualPrefixesLower = virtualTables.map { "${it.lowercase()}_" }
  val virtualNamesLower = virtualTables.map { it.lowercase() }.toSet()

  val included = mutableListOf<String>()
  val skippedVirtual = mutableListOf<String>()

  for ((name, _) in rawTables) {
    val lower = name.lowercase()
    if (lower.startsWith("sqlite_") || lower in INTERNAL_SQLITE_TABLES_LOWER) continue
    if (lower in virtualNamesLower || virtualPrefixesLower.any { lower.startsWith(it) }) {
      skippedVirtual += name
      continue
    }
    if (lower in excludedTablesLower) continue
    included += name
  }
  return SnapshotTablePlan(
    includedTables = included.sorted(),
    skippedVirtualTables = skippedVirtual.sorted(),
  )
}

internal fun quoteSqlIdentifier(identifier: String): String =
  "\"${identifier.replace("\"", "\"\"")}\""

private fun captureSupportDatabaseSnapshot(
  db: SupportSQLiteDatabase,
  excludedTablesLower: Set<String>,
  maxBytes: Long,
): McpSqlDatabaseSnapshot = captureDatabaseSnapshotWithQuery(
  excludedTablesLower = excludedTablesLower,
  maxBytes = maxBytes,
  runQuery = { sql -> db.query(sql) },
)

private fun captureAndroidDatabaseSnapshot(
  db: SQLiteDatabase,
  excludedTablesLower: Set<String>,
  maxBytes: Long,
): McpSqlDatabaseSnapshot = captureDatabaseSnapshotWithQuery(
  excludedTablesLower = excludedTablesLower,
  maxBytes = maxBytes,
  runQuery = { sql -> db.rawQuery(sql, null) },
)

private fun captureDatabaseSnapshotWithQuery(
  excludedTablesLower: Set<String>,
  maxBytes: Long,
  runQuery: (String) -> Cursor,
): McpSqlDatabaseSnapshot {
  val rawTables = mutableListOf<Pair<String, String?>>()
  runQuery("SELECT name, sql FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").use { c ->
    while (c.moveToNext()) {
      val name = c.getString(0) ?: continue
      val sql = if (c.isNull(1)) null else c.getString(1)
      rawTables += name to sql
    }
  }

  val plan = buildSnapshotTablePlan(rawTables, excludedTablesLower)
  val tableSnapshots = mutableListOf<McpSqlTableSnapshot>()
  var totalRows = 0
  var totalBytes = 0L

  for (tableName in plan.includedTables) {
    val columns = mutableListOf<String>()
    runQuery("PRAGMA table_info(${quoteSqlIdentifier(tableName)})").use { c ->
      val nameIdx = c.getColumnIndex("name").let { if (it >= 0) it else 1 }
      while (c.moveToNext()) {
        val colName = c.getString(nameIdx) ?: continue
        columns += colName
      }
    }
    if (columns.isEmpty()) {
      tableSnapshots += McpSqlTableSnapshot(name = tableName, columns = emptyList(), rows = emptyList())
      continue
    }

    val colList = columns.joinToString(", ") { quoteSqlIdentifier(it) }
    val rows = mutableListOf<List<Any?>>()
    runQuery("SELECT $colList FROM ${quoteSqlIdentifier(tableName)}").use { c ->
      val colCount = columns.size
      while (c.moveToNext()) {
        val row = ArrayList<Any?>(colCount)
        var rowBytes = 24L
        for (i in 0 until colCount) {
          when (c.getType(i)) {
            Cursor.FIELD_TYPE_NULL -> {
              row += null
              rowBytes += 4L
            }
            Cursor.FIELD_TYPE_INTEGER -> {
              row += c.getLong(i)
              rowBytes += 8L
            }
            Cursor.FIELD_TYPE_FLOAT -> {
              row += c.getDouble(i)
              rowBytes += 8L
            }
            Cursor.FIELD_TYPE_STRING -> {
              val s = c.getString(i)
              row += s
              rowBytes += 16L + (s?.length ?: 0) * 2L
            }
            Cursor.FIELD_TYPE_BLOB -> {
              val bytes = c.getBlob(i)?.copyOf() ?: ByteArray(0)
              row += bytes
              rowBytes += 16L + bytes.size.toLong()
            }
            else -> {
              val s = c.getString(i)
              row += s
              rowBytes += 16L + (s?.length ?: 0) * 2L
            }
          }
        }
        totalBytes += rowBytes
        if (totalBytes > maxBytes) {
          throw SnapshotBudgetExceededException(
            "Table '$tableName' exceeded snapshot byte budget ($maxBytes bytes). Add large cache tables to excludedSnapshotTables.",
          )
        }
        rows += row
        totalRows++
      }
    }
    tableSnapshots += McpSqlTableSnapshot(name = tableName, columns = columns, rows = rows)
  }

  val includedSet = plan.includedTables.toSet()
  val sequences = mutableListOf<Pair<String, Long>>()
  if (hasSqliteSequenceTable(runQuery)) {
    runQuery("SELECT name, seq FROM sqlite_sequence").use { c ->
      while (c.moveToNext()) {
        val tableName = c.getString(0) ?: continue
        if (tableName in includedSet) {
          val seq = c.getLong(1)
          sequences += tableName to seq
          totalBytes += 24L + tableName.length * 2L
        }
      }
    }
  }

  return McpSqlDatabaseSnapshot(
    tables = tableSnapshots,
    sqliteSequence = sequences,
    totalRows = totalRows,
    approximateBytes = totalBytes,
    skippedVirtualTables = plan.skippedVirtualTables,
  )
}

private fun hasSqliteSequenceTable(runQuery: (String) -> Cursor): Boolean =
  runQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_sequence' LIMIT 1").use {
    it.moveToFirst()
  }

private fun readTableInfo(cursor: Cursor, includeSchema: Boolean): List<McpTableInfo> {
  val list = mutableListOf<McpTableInfo>()
  while (cursor.moveToNext()) {
    val name = cursor.getString(0) ?: continue
    val type = cursor.getString(1) ?: "table"
    val schema = if (includeSchema && !cursor.isNull(2)) cursor.getString(2) else null
    list += McpTableInfo(name = name, type = type, schema = schema)
  }
  return list
}

private fun readQueryCursor(cursor: Cursor, maxRows: Int): McpQueryResult {
  val columnCount = cursor.columnCount
  val columns = (0 until columnCount).map { cursor.getColumnName(it) }
  val rows = mutableListOf<Map<String, Any?>>()
  var truncated = false
  while (cursor.moveToNext()) {
    if (rows.size >= maxRows) {
      truncated = true
      break
    }
    val row = LinkedHashMap<String, Any?>(columnCount)
    for (i in 0 until columnCount) {
      row[columns[i]] = when (cursor.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
        Cursor.FIELD_TYPE_STRING -> cursor.getString(i)
        Cursor.FIELD_TYPE_BLOB -> "<BLOB ${cursor.getBlob(i)?.size ?: 0} bytes>"
        else -> cursor.getString(i)
      }
    }
    rows += row
  }
  return McpQueryResult(columns = columns, rows = rows, truncated = truncated)
}
