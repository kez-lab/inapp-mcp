package io.github.kezlab.inappmcp.room

import io.github.kezlab.inappmcp.InAppMcp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class InAppMcpRoomTest {

  @Test
  fun `sql guard enforces read-only queries, blocks multi-statements, DDL, and redacted tables`() {
    assertNull(McpSqlGuard.validateReadQuery("SELECT * FROM orders LIMIT 10", setOf("tokens")))
    assertNull(McpSqlGuard.validateReadQuery("/* comment */ WITH x AS (SELECT 1) SELECT * FROM x;", setOf("tokens")))
    assertNull(McpSqlGuard.validateReadQuery("PRAGMA table_info(orders)", setOf("tokens")))

    assertNotNull(McpSqlGuard.validateReadQuery("DELETE FROM orders", emptySet()))
    assertNotNull(McpSqlGuard.validateReadQuery("SELECT * FROM orders; DROP TABLE orders", emptySet()))
    assertNotNull(McpSqlGuard.validateReadQuery("SELECT * FROM tokens", setOf("tokens")))
    assertNotNull(McpSqlGuard.validateReadQuery("PRAGMA user_version = 99", emptySet()))

    assertNull(McpSqlGuard.validateWriteStatement("UPDATE orders SET status = 'SHIPPED' WHERE id = 1", allowDdl = false, redactedTablesLower = setOf("tokens")))
    assertNotNull(McpSqlGuard.validateWriteStatement("DROP TABLE orders", allowDdl = false, redactedTablesLower = emptySet()))
    assertNull(McpSqlGuard.validateWriteStatement("DROP TABLE orders", allowDdl = true, redactedTablesLower = emptySet()))
    assertNotNull(McpSqlGuard.validateWriteStatement("DELETE FROM tokens", allowDdl = false, redactedTablesLower = setOf("tokens")))
  }

  @Test
  fun `db tools list tables, mask redacted columns, and guard writes via HTTP actions`() {
    val executedSql = mutableListOf<String>()
    val fakeDb = object : McpSqlDatabase {
      override fun listTables(includeSchema: Boolean): List<McpTableInfo> = listOf(
        McpTableInfo("orders", "table", if (includeSchema) "CREATE TABLE orders(id INT, secret TEXT)" else null),
        McpTableInfo("auth_tokens", "table", if (includeSchema) "CREATE TABLE auth_tokens(token TEXT)" else null),
      )

      override fun query(sql: String, maxRows: Int): McpQueryResult = McpQueryResult(
        columns = listOf("id", "secret"),
        rows = listOf(linkedMapOf("id" to 1, "secret" to "top-secret-value")),
        truncated = false,
      )

      override fun execute(sql: String) {
        executedSql += sql
      }
    }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerDatabase("app-db", fakeDb) {
      allowWrite = false
      redactedTables = setOf("auth_tokens")
      redactedColumns = setOf("secret")
    }

    try {
      // db_list_tables hides redacted table schema
      val (tablesCode, tablesBody) = postAction(server.port, "db_list_tables", "{}")
      assertEquals(200, tablesCode)
      assertTrue(tablesBody.contains("CREATE TABLE orders"))
      assertFalse(tablesBody.contains("CREATE TABLE auth_tokens"))

      // db_query redacts sensitive column values
      val (queryCode, queryBody) = postAction(server.port, "db_query", """{"sql":"SELECT id, secret FROM orders"}""")
      assertEquals(200, queryCode)
      assertTrue(queryBody.contains("***REDACTED***"))
      assertFalse(queryBody.contains("top-secret-value"))

      // db_query blocks redacted tables
      val (blockedCode, blockedBody) = postAction(server.port, "db_query", """{"sql":"SELECT * FROM auth_tokens"}""")
      assertEquals(400, blockedCode)
      assertTrue(blockedBody.contains("redacted table"))

      // db_execute rejected while read-only
      val (roCode, roBody) = postAction(server.port, "db_execute", """{"sql":"UPDATE orders SET id = 2"}""")
      assertEquals(400, roCode)
      assertTrue(roBody.contains("read-only"))
      assertTrue(executedSql.isEmpty())

      // Re-register with allowWrite = true and verify execution
      server.registerDatabase("app-db", fakeDb) {
        allowWrite = true
      }
      val (writeCode, _) = postAction(server.port, "db_execute", """{"sql":"UPDATE orders SET id = 2"}""")
      assertEquals(200, writeCode)
      assertEquals(listOf("UPDATE orders SET id = 2"), executedSql)
    } finally {
      server.stop()
    }
  }

  @Test
  fun `snapshot table plan excludes system tables, virtual FTS shadow tables, and excludedSnapshotTables`() {
    val rawTables = listOf(
      "android_metadata" to "CREATE TABLE android_metadata (locale TEXT)",
      "room_master_table" to "CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
      "orders" to "CREATE TABLE orders (id INTEGER PRIMARY KEY AUTOINCREMENT, status TEXT)",
      "auth_tokens" to "CREATE TABLE auth_tokens (token TEXT)",
      "image_cache" to "CREATE TABLE image_cache (k TEXT, v BLOB)",
      "notes_fts" to "CREATE VIRTUAL TABLE notes_fts USING fts4(title, body)",
      "notes_fts_content" to "CREATE TABLE notes_fts_content (docid INTEGER PRIMARY KEY)",
      "notes_fts_segdir" to "CREATE TABLE notes_fts_segdir (level INTEGER)",
    )

    val plan = buildSnapshotTablePlan(
      rawTables = rawTables,
      excludedTablesLower = setOf("image_cache"),
    )

    assertEquals(listOf("auth_tokens", "orders"), plan.includedTables)
    assertEquals(listOf("notes_fts", "notes_fts_content", "notes_fts_segdir"), plan.skippedVirtualTables)
    assertEquals("\"my\"\"table\"", quoteSqlIdentifier("my\"table"))
  }

  @Test
  fun `snapshottable SQL database participates in state_snapshot and state_restore preserving blobs and secrets`() {
    val ordersRows = mutableListOf(listOf<Any?>(1L, "ORD-1", byteArrayOf(1, 2, 3)))
    val secretRows = mutableListOf(listOf<Any?>("jwt-secret-token-value"))
    var sequenceValue = 1L
    var restoreCount = 0

    val snapDb = object : McpSnapshottableSqlDatabase {
      override fun listTables(includeSchema: Boolean): List<McpTableInfo> = listOf(
        McpTableInfo("orders", "table"),
        McpTableInfo("auth_tokens", "table"),
      )

      override fun query(sql: String, maxRows: Int): McpQueryResult =
        McpQueryResult(columns = emptyList(), rows = emptyList(), truncated = false)

      override fun execute(sql: String) = Unit

      override fun captureSnapshot(
        excludedTables: Set<String>,
        maxBytes: Long,
      ): McpSqlDatabaseSnapshot {
        val tables = mutableListOf<McpSqlTableSnapshot>()
        if ("orders" !in excludedTables) {
          tables += McpSqlTableSnapshot(
            name = "orders",
            columns = listOf("id", "code", "raw_blob"),
            rows = ordersRows.map { row -> row.map { if (it is ByteArray) it.copyOf() else it } },
          )
        }
        if ("auth_tokens" !in excludedTables) {
          tables += McpSqlTableSnapshot(
            name = "auth_tokens",
            columns = listOf("token"),
            rows = secretRows.map { it.toList() },
          )
        }
        return McpSqlDatabaseSnapshot(
          tables = tables,
          sqliteSequence = listOf("orders" to sequenceValue),
          approximateBytes = 256L,
        )
      }

      override fun restoreSnapshot(snapshot: McpSqlDatabaseSnapshot) {
        restoreCount++
        snapshot.tables.forEach { table ->
          when (table.name) {
            "orders" -> {
              ordersRows.clear()
              ordersRows.addAll(table.rows.map { row -> row.map { if (it is ByteArray) it.copyOf() else it } })
            }
            "auth_tokens" -> {
              secretRows.clear()
              secretRows.addAll(table.rows.map { it.toList() })
            }
          }
        }
        sequenceValue = snapshot.sqliteSequence.firstOrNull { it.first == "orders" }?.second ?: 0L
      }
    }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerDatabase("orders-db", snapDb) {
      allowWrite = false
      redactedTables = setOf("auth_tokens")
    }

    try {
      // Snapshot succeeds even while read-only, without leaking redacted table names or values
      val (snapCode, snapBody) = postAction(server.port, "state_snapshot", """{"name":"clean"}""")
      assertEquals(200, snapCode)
      assertFalse(snapBody.contains("jwt-secret-token-value"))
      assertFalse(snapBody.contains("auth_tokens"))

      // Restore is blocked while allowWrite = false
      val (blockedCode, blockedBody) = postAction(server.port, "state_restore", """{"name":"clean"}""")
      assertEquals(400, blockedCode)
      assertTrue(blockedBody.contains("read-only"))
      assertEquals(0, restoreCount)

      // Enable allowWrite and verify 3 error cycles restore cleanly including BLOB + redacted table + sequence
      server.registerDatabase("orders-db", snapDb) {
        allowWrite = true
        redactedTables = setOf("auth_tokens")
      }
      for (i in 1..3) {
        ordersRows.clear()
        ordersRows += listOf(99L + i, "BROKEN", byteArrayOf(9, 9))
        secretRows.clear()
        sequenceValue = 50L + i

        val (restoreCode, _) = postAction(server.port, "state_restore", """{"name":"clean"}""")
        assertEquals(200, restoreCode)
        assertEquals(1, ordersRows.size)
        assertEquals("ORD-1", ordersRows[0][1])
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(ordersRows[0][2] as ByteArray))
        assertEquals(listOf(listOf<Any?>("jwt-secret-token-value")), secretRows)
        assertEquals(1L, sequenceValue)
      }
      assertEquals(3, restoreCount)
    } finally {
      server.stop()
    }
  }

  private fun postAction(port: Int, action: String, jsonBody: String): Pair<Int, String> {
    val conn = URL("http://127.0.0.1:$port/actions/$action").openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.setRequestProperty("Content-Type", "application/json")
    conn.doOutput = true
    conn.outputStream.use { it.write(jsonBody.toByteArray(StandardCharsets.UTF_8)) }
    val code = conn.responseCode
    val stream = if (code in 200..399) conn.inputStream else conn.errorStream
    val resp = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
    conn.disconnect()
    return code to resp
  }
}
