package io.github.kezlab.inappmcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class SnapshotCoordinatorTest {

  @Test
  fun `state tools are lazily registered only when a snapshot participant is registered`() {
    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    try {
      val (beforeCode, beforeBody) = getJson(server.port, "/actions")
      assertEquals(200, beforeCode)
      assertFalse(beforeBody.contains("state_snapshot"))

      server.registerSnapshotParticipant(InMemoryParticipant("prefs", "flags", linkedMapOf("k" to "v")))

      val (afterCode, afterBody) = getJson(server.port, "/actions?namespace=state")
      assertEquals(200, afterCode)
      assertTrue(afterBody.contains("state_snapshot"))
      assertTrue(afterBody.contains("state_restore"))
      assertTrue(afterBody.contains("state_list_snapshots"))
      assertTrue(afterBody.contains("state_delete_snapshot"))
    } finally {
      server.stop()
    }
  }

  @Test
  fun `supports three consecutive error states rolled back to the same baseline and clears mocks and holds`() {
    val dbState = linkedMapOf("order_1" to "PAID", "secret_token" to "raw-jwt-do-not-leak")
    val prefsState = linkedMapOf("onboarding_done" to "true", "retry_count" to "0")

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerSnapshotParticipant(InMemoryParticipant("db", "orders", dbState))
    server.registerSnapshotParticipant(InMemoryParticipant("prefs", "app_flags", prefsState))

    try {
      // Capture clean baseline
      val (snapCode, snapBody) = postAction(server.port, "state_snapshot", """{"name":"baseline"}""")
      assertEquals(200, snapCode)
      assertTrue(snapBody.contains("db:orders"))
      assertTrue(snapBody.contains("prefs:app_flags"))
      assertFalse("Raw secret payload must never cross the wire", snapBody.contains("raw-jwt-do-not-leak"))

      // Test 3 consecutive error states rolling back to the same baseline each time
      for (attempt in 1..3) {
        server.putMockRule(ApiMockRule(path = "/orders", statusCode = 500 + attempt, remainingHits = 2))
        dbState["order_1"] = "CORRUPTED_$attempt"
        dbState.remove("secret_token")
        prefsState["onboarding_done"] = "false"
        prefsState["error_attempt"] = attempt.toString()

        val (restoreCode, restoreBody) = postAction(server.port, "state_restore", """{"name":"baseline"}""")
        assertEquals(200, restoreCode)
        assertTrue(restoreBody.contains("\"clearedMockRules\": 1"))
        assertEquals("PAID", dbState["order_1"])
        assertEquals("raw-jwt-do-not-leak", dbState["secret_token"])
        assertEquals("true", prefsState["onboarding_done"])
        assertFalse(prefsState.containsKey("error_attempt"))
        assertTrue(server.activeMockRules().isEmpty())
      }

      // Verify resetMocks=false preserves active mock rules
      server.putMockRule(ApiMockRule(path = "/keep", statusCode = 503))
      dbState["order_1"] = "DIRTY"
      val (keepCode, keepBody) = postAction(
        server.port,
        "state_restore",
        """{"name":"baseline","resetMocks":false}""",
      )
      assertEquals(200, keepCode)
      assertTrue(keepBody.contains("\"clearedMockRules\": 0"))
      assertEquals("PAID", dbState["order_1"])
      assertEquals(1, server.activeMockRules().size)
    } finally {
      server.stop()
    }
  }

  @Test
  fun `state_restore cancels pending held mock responses when resetMocks is true`() {
    val state = linkedMapOf("flag" to "clean")
    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerSnapshotParticipant(InMemoryParticipant("prefs", "flags", state))

    try {
      assertEquals(200, postAction(server.port, "state_snapshot", """{"name":"baseline"}""").first)
      val (mockCode, _) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/orders","statusCode":200,"hold":true,"timeoutMs":10000}""",
      )
      assertEquals(200, mockCode)
      val dispatch = (server as MockHoldSupport).dispatchMockRule("GET", "/orders")
      assertTrue(dispatch is MockDispatch.Held)
      val handle = (dispatch as MockDispatch.Held).handle

      state["flag"] = "dirty"
      val (restoreCode, restoreBody) = postAction(server.port, "state_restore", """{"name":"baseline"}""")
      assertEquals(200, restoreCode)
      assertTrue(restoreBody.contains("\"cancelledHolds\": 1"))
      assertEquals("clean", state["flag"])
      assertTrue(handle.currentOutcome() is HoldOutcome.Cancelled)
    } finally {
      server.stop()
    }
  }

  @Test
  fun `preflight guard fails fast before mutating any store`() {
    val dbState = linkedMapOf("status" to "CLEAN")
    val prefsState = linkedMapOf("flag" to "on")
    var prefsWritable = true

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerSnapshotParticipant(InMemoryParticipant("db", "orders", dbState))
    server.registerSnapshotParticipant(
      InMemoryParticipant(
        namespace = "prefs",
        targetName = "flags",
        backing = prefsState,
        guard = { if (prefsWritable) null else "prefs is read-only" },
      ),
    )

    try {
      assertEquals(200, postAction(server.port, "state_snapshot", """{"name":"baseline"}""").first)

      dbState["status"] = "MUTATED"
      prefsState["flag"] = "off"
      prefsWritable = false

      val (code, body) = postAction(server.port, "state_restore", """{"name":"baseline"}""")
      assertEquals(400, code)
      assertTrue(body.contains("prefs is read-only"))
      // Preflight failed before db:orders was touched
      assertEquals("MUTATED", dbState["status"])
      assertEquals("off", prefsState["flag"])
    } finally {
      server.stop()
    }
  }

  @Test
  fun `compensating rollback reverts already-restored stores when a later participant fails`() {
    val dbState = linkedMapOf("status" to "CLEAN")
    val prefsState = linkedMapOf("flag" to "on")
    var failPrefsRestore = false

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerSnapshotParticipant(InMemoryParticipant("db", "orders", dbState))
    server.registerSnapshotParticipant(
      InMemoryParticipant(
        namespace = "prefs",
        targetName = "flags",
        backing = prefsState,
        onRestore = {
          if (failPrefsRestore) throw IllegalStateException("disk full")
        },
      ),
    )

    try {
      assertEquals(200, postAction(server.port, "state_snapshot", """{"name":"baseline"}""").first)

      dbState["status"] = "DIRTY_BEFORE_RESTORE"
      prefsState["flag"] = "dirty"
      failPrefsRestore = true

      val (code, body) = postAction(server.port, "state_restore", """{"name":"baseline"}""")
      assertEquals(400, code)
      assertTrue(body.contains("disk full"))
      assertTrue(body.contains("Rolled back prior targets: db:orders"))
      // db:orders must be rolled back to its pre-restore state
      assertEquals("DIRTY_BEFORE_RESTORE", dbState["status"])
      assertEquals("dirty", prefsState["flag"])
    } finally {
      server.stop()
    }
  }

  @Test
  fun `enforces maxSnapshots, overwrite flag, byte budget, target filters, and delete`() {
    val dbState = linkedMapOf("a" to "1")
    val prefsState = linkedMapOf("b" to "2")

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
      maxSnapshots = 2
      maxSnapshotBytes = 2048L
    }
    server.registerSnapshotParticipant(InMemoryParticipant("db", "orders", dbState, reportedBytes = 600L))
    server.registerSnapshotParticipant(InMemoryParticipant("prefs", "flags", prefsState, reportedBytes = 600L))

    try {
      assertEquals(200, postAction(server.port, "state_snapshot", """{"name":"s1"}""").first)
      assertEquals(
        400,
        postAction(server.port, "state_snapshot", """{"name":"s1","overwrite":false}""").first,
      )

      // Selective snapshot by namespace
      val (s2Code, s2Body) = postAction(server.port, "state_snapshot", """{"name":"s2","targets":["prefs"]}""")
      assertEquals(200, s2Code)
      assertTrue(s2Body.contains("prefs:flags"))
      assertFalse(s2Body.contains("db:orders"))

      // Capacity reached at 2
      val (capCode, capBody) = postAction(server.port, "state_snapshot", """{"name":"s3"}""")
      assertEquals(400, capCode)
      assertTrue(capBody.contains("capacity reached"))

      // Delete one snapshot and re-capture
      val (delCode, _) = postAction(server.port, "state_delete_snapshot", """{"name":"s2"}""")
      assertEquals(200, delCode)

      // Byte budget exceeded
      server.registerSnapshotParticipant(InMemoryParticipant("db", "orders", dbState, reportedBytes = 3000L))
      val (budgetCode, budgetBody) = postAction(server.port, "state_snapshot", """{"name":"too_big"}""")
      assertEquals(400, budgetCode)
      assertTrue(budgetBody.contains("maxSnapshotBytes"))

      // List snapshots and delete all
      val (listCode, listBody) = postAction(server.port, "state_list_snapshots", "{}")
      assertEquals(200, listCode)
      assertTrue(listBody.contains("\"snapshotCount\": 1"))

      val (clearCode, clearBody) = postAction(server.port, "state_delete_snapshot", """{"all":true}""")
      assertEquals(200, clearCode)
      assertTrue(clearBody.contains("\"deletedCount\": 1"))
    } finally {
      server.stop()
    }
  }

  @Test
  fun `registerStateSnapshot wires custom in-memory state into unified checkpoints`() {
    var currentRole = "MEMBER"
    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerStateSnapshot(
      name = "auth_role",
      capture = { currentRole },
      restore = { saved -> currentRole = saved },
    )

    try {
      val (snapCode, snapBody) = postAction(server.port, "state_snapshot", """{"name":"clean"}""")
      assertEquals(200, snapCode)
      assertTrue(snapBody.contains("state:auth_role"))

      currentRole = "EXPIRED_SESSION"
      val (restoreCode, _) = postAction(server.port, "state_restore", """{"name":"clean"}""")
      assertEquals(200, restoreCode)
      assertEquals("MEMBER", currentRole)
    } finally {
      server.stop()
    }
  }

  private class InMemoryParticipant(
    override val namespace: String,
    override val targetName: String,
    private val backing: MutableMap<String, String>,
    private val reportedBytes: Long = 128L,
    private val guard: () -> String? = { null },
    private val onRestore: () -> Unit = {},
  ) : McpSnapshotParticipant {
    override fun restoreGuardError(): String? = guard()

    override fun capture(maxBytes: Long): McpSnapshotPayload {
      if (reportedBytes > maxBytes) {
        throw SnapshotBudgetExceededException("needed $reportedBytes > $maxBytes")
      }
      return McpSnapshotPayload(
        payload = LinkedHashMap(backing),
        itemCount = backing.size,
        approximateBytes = reportedBytes,
      )
    }

    @Suppress("UNCHECKED_CAST")
    override fun restore(payload: Any?) {
      onRestore()
      val saved = payload as Map<String, String>
      backing.clear()
      backing.putAll(saved)
    }
  }

  private fun getJson(port: Int, path: String): Pair<Int, String> {
    val conn = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
    conn.requestMethod = "GET"
    val code = conn.responseCode
    val stream = if (code in 200..399) conn.inputStream else conn.errorStream
    val resp = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
    conn.disconnect()
    return code to resp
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
