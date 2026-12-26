package io.github.kezlab.inappmcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InAppMcpNoOpTest {
  @Test
  fun `no-op server has identical API and performs zero runtime work`() {
    val server = InAppMcp.start(port = 8787) {
      serverName = "release-app"
      maxSnapshots = 3
      maxSnapshotBytes = 1024L
      tool(
        name = "auth_auto_login",
        description = "noop",
        schema = { stringArray("targets") },
      ) { args ->
        assertNull(args.stringList("targets"))
        ToolResult.text("ignored")
      }
    }

    assertFalse(server.isEnabled)
    assertFalse(server.isRunning)
    assertEquals(-1, server.port)
    server.putMockRule(ApiMockRule("/orders", 500))
    assertTrue(server.activeMockRules().isEmpty())
    assertNull(server.matchMockRule("GET", "/orders"))
    assertTrue(server is MockHoldSupport)
    assertEquals(MockDispatch.NoMatch, (server as MockHoldSupport).dispatchMockRule("GET", "/orders"))
    assertTrue(server is McpSnapshotSupport)
    server.registerSnapshotParticipant(
      object : McpSnapshotParticipant {
        override val namespace: String = "prefs"
        override val targetName: String = "flags"
        override fun capture(maxBytes: Long): McpSnapshotPayload = McpSnapshotPayload(null)
        override fun restore(payload: Any?) = Unit
      },
    )
    (server as McpSnapshotSupport).clearSnapshots()
    server.registerStateSnapshot(
      name = "auth_role",
      capture = { "LOGGED_OUT" },
      restore = {},
    )
    server.stop()
  }
}
