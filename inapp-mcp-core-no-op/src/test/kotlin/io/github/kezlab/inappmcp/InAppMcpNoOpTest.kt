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
      tool("auth_auto_login", "noop") { ToolResult.text("ignored") }
    }

    assertFalse(server.isEnabled)
    assertFalse(server.isRunning)
    assertEquals(-1, server.port)
    server.putMockRule(ApiMockRule("/orders", 500))
    assertTrue(server.activeMockRules().isEmpty())
    assertNull(server.matchMockRule("GET", "/orders"))
    assertTrue(server is MockHoldSupport)
    assertEquals(MockDispatch.NoMatch, (server as MockHoldSupport).dispatchMockRule("GET", "/orders"))
    server.stop()
  }
}
