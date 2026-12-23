package io.github.kezlab.inappmcp.room

import android.database.Cursor
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.ToolResult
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
}

private class DatabaseRegistry(private val server: InAppMcpServer) {
  private val databases = ConcurrentHashMap<String, RegisteredDatabase>()
  @Volatile
  private var toolsRegistered = false

  fun register(name: String, backend: McpSqlDatabase, config: McpDatabaseConfig) {
    databases[name] = RegisteredDatabase(name, backend, config)
    ensureToolsRegistered()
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
) : McpSqlDatabase {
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
}

private class AndroidSqliteDatabaseAdapter(
  private val openHelper: SQLiteOpenHelper,
  private val onWrite: (() -> Unit)?,
) : McpSqlDatabase {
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
