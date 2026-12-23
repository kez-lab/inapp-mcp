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
