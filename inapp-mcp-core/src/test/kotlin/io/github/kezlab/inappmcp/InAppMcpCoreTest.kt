package io.github.kezlab.inappmcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class InAppMcpCoreTest {

  @Test
  fun `health, MCP lifecycle, custom tool, and Origin rejection work end to end`() {
    var signedInRole: String? = null
    val server = InAppMcp.start(port = 0) {
      serverName = "test-shop-app"
      serverVersion = "1.2.3"
      tool(
        name = "auth_auto_login",
        description = "Sign in as a role",
        schema = {
          string("role", description = "Role name", required = true)
        },
      ) { args ->
        val role = args.requireString("role")
        signedInRole = role
        ToolResult.text("로그인 완료: $role")
      }
    }

    try {
      assertTrue(server.isRunning)
      assertTrue(server.port > 0)

      // 1. GET /health
      val (healthCode, healthBody) = httpRequest("GET", "http://127.0.0.1:${server.port}/health")
      assertEquals(200, healthCode)
      val healthJson = MiniJson.parseObject(healthBody)
      assertEquals("ok", healthJson["status"])
      assertEquals(server.instanceId, healthJson["instanceId"])

      // 2. Origin header blocked with 403 (raw socket so JDK HttpURLConnection doesn't strip restricted Origin header)
      val rawOriginResp = rawTcpHttp(
        port = server.port,
        request = "POST /mcp HTTP/1.1\r\n" +
          "Host: 127.0.0.1:${server.port}\r\n" +
          "Origin: https://evil.example\r\n" +
          "Content-Type: application/json\r\n" +
          "Content-Length: 45\r\n\r\n" +
          """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
      )
      assertTrue("Expected 403 Forbidden, got: $rawOriginResp", rawOriginResp.startsWith("HTTP/1.1 403"))

      // 3. initialize
      val (initCode, initBody) = postMcp(server.port, """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")
      assertEquals(200, initCode)
      assertTrue(initBody.contains("test-shop-app"))
      assertTrue(initBody.contains("2025-11-25"))

      // 4. notifications/initialized -> 202 Accepted
      val (notifCode, _) = postMcp(server.port, """{"jsonrpc":"2.0","method":"notifications/initialized"}""")
      assertEquals(202, notifCode)

      // 5. tools/list includes built-in + custom tools
      val (listCode, listBody) = postMcp(server.port, """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
      assertEquals(200, listCode)
      assertTrue(listBody.contains("auth_auto_login"))
      assertTrue(listBody.contains("api_set_mock"))
      assertTrue(listBody.contains("api_list_endpoints"))

      // 6. Custom tool invocation with Korean UTF-8 output
      val (callCode, callBody) = postMcp(
        server.port,
        """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"auth_auto_login","arguments":{"role":"vip"}}}""",
      )
      assertEquals(200, callCode)
      assertEquals("vip", signedInRole)
      assertTrue(callBody.contains("로그인 완료: vip"))
    } finally {
      server.stop()
      assertFalse(server.isRunning)
    }
  }

  @Test
  fun `requireInstanceId and executionGuard protect mutating tools while allowing readOnly tools`() {
    var inBackground = true
    val server = InAppMcp.start(port = 0) {
      requireInstanceId = true
      executionGuard = { if (inBackground) "App is in background" else null }
    }

    try {
      // Read-only tool works without instance_id even while in background
      val (infoCode, infoBody) = postMcp(
        server.port,
        """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"mcp_get_server_info","arguments":{}}}""",
      )
      assertEquals(200, infoCode)
      assertTrue(infoBody.contains(server.instanceId))

      // Mutating tool rejected when instance_id is missing
      val (_, missingIdBody) = postMcp(
        server.port,
        """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"api_set_mock","arguments":{"path":"/orders","statusCode":500}}}""",
      )
      assertTrue(missingIdBody.contains("Instance ID mismatch"))
      assertTrue(server.activeMockRules().isEmpty())

      // Mutating tool rejected by executionGuard while in background even with valid instance_id
      val (_, bgBody) = postMcp(
        server.port,
        """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"api_set_mock","arguments":{"instance_id":"${server.instanceId}","path":"/orders","statusCode":500}}}""",
      )
      assertTrue(bgBody.contains("Blocked by executionGuard"))
      assertTrue(server.activeMockRules().isEmpty())

      // Succeeds once foregrounded + matching instance_id
      inBackground = false
      val (_, okBody) = postMcp(
        server.port,
        """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"api_set_mock","arguments":{"instance_id":"${server.instanceId}","path":"/orders","statusCode":500,"times":1}}}""",
      )
      assertFalse(okBody.contains("\"isError\":true"))
      assertEquals(1, server.activeMockRules().size)

      // One-shot mock consumes itself on first match
      val first = server.matchMockRule("GET", "/orders")
      assertNotNull(first)
      assertEquals(500, first?.statusCode)
      assertNull(server.matchMockRule("GET", "/orders"))
    } finally {
      server.stop()
    }
  }

  @Test
  fun `COMPACT mode exposes exactly 2 meta-tools and dispatches discover and call safely`() {
    val logs = mutableListOf<String>()
    val server = InAppMcp.start(port = 0) {
      serverName = "compact-test"
      toolExposureMode = ToolExposureMode.COMPACT
      requireInstanceId = true
      logger = { logs += it }
      tool(
        name = "auth_set_user",
        description = "Set active user id",
        schema = { string("userId", required = true) },
      ) { args ->
        ToolResult.json(mapOf("userId" to args.requireString("userId")))
      }
    }

    try {
      // Startup banner emitted via logger
      assertEquals(1, logs.size)
      assertTrue(logs[0].contains("mode=COMPACT"))
      assertTrue(logs[0].contains("adb forward tcp:${server.port} tcp:${server.port}"))

      // tools/list returns ONLY 2 meta-tools (inapp_discover & inapp_call)
      val (listCode, listBody) = postMcp(server.port, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
      assertEquals(200, listCode)
      val listObj = MiniJson.parseObject(listBody)
      @Suppress("UNCHECKED_CAST")
      val tools = ((listObj["result"] as Map<String, Any?>)["tools"] as List<Map<String, Any?>>)
      assertEquals(listOf("inapp_discover", "inapp_call"), tools.map { it["name"] })

      // inapp_discover filters by namespace and includes inputSchema
      val (discCode, discBody) = postMcp(
        server.port,
        """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"inapp_discover","arguments":{"namespace":"auth"}}}""",
      )
      assertEquals(200, discCode)
      assertTrue(discBody.contains("auth_set_user"))
      assertTrue(discBody.contains("userId"))

      // inapp_call enforces requireInstanceId on mutating targets
      val (_, blockedBody) = postMcp(
        server.port,
        """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"inapp_call","arguments":{"name":"auth_set_user","arguments":{"userId":"u-42"}}}}""",
      )
      assertTrue(blockedBody.contains("Instance ID mismatch"))

      // inapp_call succeeds when instance_id is forwarded
      val (_, okBody) = postMcp(
        server.port,
        """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"inapp_call","arguments":{"name":"auth_set_user","instance_id":"${server.instanceId}","arguments":{"userId":"u-42"}}}}""",
      )
      assertFalse(okBody.contains("\"isError\":true"))
      assertTrue(okBody.contains("u-42"))
    } finally {
      server.stop()
    }
  }

  @Test
  fun `HTTP actions endpoints enable zero-context CLI usage with structured JSON responses`() {
    val server = InAppMcp.start(port = 0) {
      serverName = "cli-actions-test"
      toolExposureMode = ToolExposureMode.COMPACT
      tool(
        name = "feature_toggle",
        description = "Toggle feature flag",
        schema = {
          string("flag", required = true)
          boolean("enabled", required = true)
        },
      ) { args ->
        ToolResult.json(mapOf("flag" to args.requireString("flag"), "enabled" to args.boolean("enabled")))
      }
    }

    try {
      // GET /actions?namespace=feature
      val (listCode, listBody) = httpRequest("GET", "http://127.0.0.1:${server.port}/actions?namespace=feature")
      assertEquals(200, listCode)
      val listJson = MiniJson.parseObject(listBody)
      assertEquals(1L, listJson["matchedCount"])
      assertTrue(listBody.contains("feature_toggle"))

      // GET /actions/feature_toggle
      val (descCode, descBody) = httpRequest("GET", "http://127.0.0.1:${server.port}/actions/feature_toggle")
      assertEquals(200, descCode)
      assertTrue(descBody.contains("inputSchema"))

      // POST /actions/feature_toggle returns parsed structured JSON in 'result'
      val (execCode, execBody) = httpRequest(
        method = "POST",
        url = "http://127.0.0.1:${server.port}/actions/feature_toggle",
        body = """{"flag":"checkout_v2","enabled":true}""",
        headers = mapOf("Content-Type" to "application/json"),
      )
      assertEquals(200, execCode)
      val execJson = MiniJson.parseObject(execBody)
      assertEquals(true, execJson["ok"])
      @Suppress("UNCHECKED_CAST")
      val resultObj = execJson["result"] as Map<String, Any?>
      assertEquals("checkout_v2", resultObj["flag"])
      assertEquals(true, resultObj["enabled"])

      // Unknown action returns 404
      val (missingCode, _) = httpRequest(
        method = "POST",
        url = "http://127.0.0.1:${server.port}/actions/does_not_exist",
        body = "{}",
      )
      assertEquals(404, missingCode)

      // Origin header is also rejected on /actions
      val rawOrigin = rawTcpHttp(
        port = server.port,
        request = "GET /actions HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\nOrigin: https://evil.example\r\n\r\n",
      )
      assertTrue("Expected 403 Forbidden, got: $rawOrigin", rawOrigin.startsWith("HTTP/1.1 403"))
    } finally {
      server.stop()
    }
  }

  private fun postMcp(port: Int, jsonBody: String): Pair<Int, String> =
    httpRequest(
      method = "POST",
      url = "http://127.0.0.1:$port/mcp",
      body = jsonBody,
      headers = mapOf("Content-Type" to "application/json"),
    )

  private fun httpRequest(
    method: String,
    url: String,
    body: String? = null,
    headers: Map<String, String> = emptyMap(),
  ): Pair<Int, String> {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = method
    conn.connectTimeout = 5_000
    conn.readTimeout = 5_000
    headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
    if (body != null) {
      conn.doOutput = true
      conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
    }
    val code = conn.responseCode
    val stream = if (code in 200..399) conn.inputStream else conn.errorStream
    val resp = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
    conn.disconnect()
    return code to resp
  }

  private fun rawTcpHttp(port: Int, request: String): String {
    java.net.Socket("127.0.0.1", port).use { socket ->
      socket.soTimeout = 5_000
      socket.getOutputStream().write(request.toByteArray(StandardCharsets.UTF_8))
      socket.getOutputStream().flush()
      return socket.getInputStream().bufferedReader(StandardCharsets.UTF_8).readText()
    }
  }
}
