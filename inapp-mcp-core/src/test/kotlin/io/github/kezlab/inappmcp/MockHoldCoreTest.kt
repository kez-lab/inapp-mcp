package io.github.kezlab.inappmcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MockHoldCoreTest {

  @Test
  fun `hold release returns captured response and list masks path without leaking body or headers`() {
    val server = InAppMcp.start(port = 0)
    try {
      val (setCode, setBody) = postAction(
        server.port,
        "api_set_mock",
        """
        {
          "method": "GET",
          "path": "/api/v1/orders/12345?token=secret",
          "statusCode": 200,
          "body": "{\"id\":\"OLD-42\"}",
          "headers": {"X-Secret": "do-not-leak"},
          "hold": true,
          "timeoutMs": 30000
        }
        """.trimIndent(),
      )
      assertEquals(setBody, 200, setCode)
      val setRoot = MiniJson.parseObject(setBody)
      @Suppress("UNCHECKED_CAST")
      val setResult = setRoot["result"] as Map<String, Any?>
      assertEquals(200L, setResult["statusCode"])
      assertEquals(1L, setResult["remainingHits"])
      assertEquals(true, setResult["hold"])
      assertEquals(30000L, setResult["timeoutMs"])

      val held = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders/12345") as MockDispatch.Held
      assertNull(held.handle.currentOutcome())
      assertTrue(server.activeMockRules().isEmpty())

      val (listCode, listBody) = postAction(server.port, "api_list_held", "{}")
      assertEquals(200, listCode)
      assertFalse(listBody.contains("OLD-42"))
      assertFalse(listBody.contains("do-not-leak"))
      assertFalse(listBody.contains("token=secret"))
      val heldItems = listHeld(server.port)
      assertEquals(1, heldItems.size)
      val item = heldItems.first()
      assertEquals(held.handle.holdId, item["holdId"])
      assertEquals("GET", item["method"])
      assertEquals("/api/v1/orders/{id}", item["path"])
      assertTrue((item["elapsedMs"] as Number).toLong() >= 0L)
      assertTrue((item["remainingMs"] as Number).toLong() > 0L)
      assertEquals(setOf("holdId", "method", "path", "elapsedMs", "remainingMs"), item.keys)

      val (releaseCode, releaseBody) = postAction(
        server.port,
        "api_release_held",
        """
        {
          "holdId": "${held.handle.holdId}",
          "statusCode": 201,
          "body": "{\"id\":\"NEW-1\"}",
          "headers": {"X-New": "yes"}
        }
        """.trimIndent(),
      )
      assertEquals(releaseBody, 200, releaseCode)
      assertTrue(releaseBody.contains("\"released\": true"))

      val outcome = held.handle.awaitBlocking()
      assertTrue(outcome is HoldOutcome.Released)
      val rule = (outcome as HoldOutcome.Released).rule
      assertEquals(201, rule.statusCode)
      assertEquals("{\"id\":\"NEW-1\"}", rule.body)
      assertEquals(mapOf("X-New" to "yes"), rule.headers)
      assertEquals("/api/v1/orders/12345", rule.path)
      assertTrue(listHeld(server.port).isEmpty())

      val (dupCode, dupBody) = postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${held.handle.holdId}"}""",
      )
      assertEquals(400, dupCode)
      assertTrue(dupBody.contains("already released"))
    } finally {
      server.stop()
    }
  }

  @Test
  fun `hold defaults and input validation reject invalid combinations without registering`() {
    val server = InAppMcp.start(port = 0)
    try {
      val (code, body) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":true}""",
      )
      assertEquals(body, 200, code)
      val result = parseResultObject(body)
      assertEquals(1L, result["remainingHits"])
      assertEquals(30000L, result["timeoutMs"])
      assertEquals(true, result["hold"])
      assertEquals(1, server.activeMockRules().size)

      postAction(server.port, "api_clear_mocks", "{}")

      val (delayCode, delayBody) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":true,"delayMs":10}""",
      )
      assertEquals(400, delayCode)
      assertTrue(delayBody.contains("delayMs cannot be combined with hold=true"))
      assertTrue(server.activeMockRules().isEmpty())

      val (zeroCode, zeroBody) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":true,"timeoutMs":0}""",
      )
      assertEquals(400, zeroCode)
      assertTrue(zeroBody.contains("timeoutMs must be between 1 and 60000"))
      assertTrue(server.activeMockRules().isEmpty())

      val (tooLargeCode, tooLargeBody) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":true,"timeoutMs":60001}""",
      )
      assertEquals(400, tooLargeCode)
      assertTrue(tooLargeBody.contains("timeoutMs must be between 1 and 60000"))

      val (maxCode, maxBody) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":true,"timeoutMs":60000}""",
      )
      assertEquals(maxBody, 200, maxCode)
      assertEquals(60000L, parseResultObject(maxBody)["timeoutMs"])
      postAction(server.port, "api_clear_mocks", "{}")

      val (invalidBoolCode, _) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":"maybe"}""",
      )
      assertEquals(400, invalidBoolCode)

      val (nonHoldCode, nonHoldBody) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"delayMs":25}""",
      )
      assertEquals(nonHoldBody, 200, nonHoldCode)
      val nonHold = parseResultObject(nonHoldBody)
      assertEquals(false, nonHold["hold"])
      assertNull(nonHold["timeoutMs"])
      assertNull(nonHold["remainingHits"])
      assertEquals(25L, nonHold["delayMs"])
    } finally {
      server.stop()
    }
  }

  @Test
  fun `release validation errors keep the hold active and omitted fields preserve captured values`() {
    val server = InAppMcp.start(port = 0)
    try {
      val (_, setBody) = postAction(
        server.port,
        "api_set_mock",
        """
        {
          "method": "GET",
          "path": "/api/v1/orders",
          "statusCode": 200,
          "body": "{\"id\":\"CAPTURED\"}",
          "headers": {"X-Captured": "yes"},
          "contentType": "application/json; charset=utf-8",
          "hold": true,
          "times": 1
        }
        """.trimIndent(),
      )
      assertTrue(parseOk(setBody))
      val held = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held

      val invalidStatus = postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${held.handle.holdId}","statusCode":99}""",
      )
      assertEquals(400, invalidStatus.first)
      assertTrue(invalidStatus.second.contains("statusCode must be between 100 and 599"))
      assertEquals(1, listHeld(server.port).size)
      assertNull(held.handle.currentOutcome())

      val invalidBody = postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${held.handle.holdId}","body":123}""",
      )
      assertEquals(400, invalidBody.first)
      assertTrue(invalidBody.second.contains("Invalid string 'body'"))
      assertEquals(1, listHeld(server.port).size)

      val invalidHeaders = postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${held.handle.holdId}","headers":"nope"}""",
      )
      assertEquals(400, invalidHeaders.first)
      assertTrue(invalidHeaders.second.contains("Invalid object 'headers'"))
      assertEquals(1, listHeld(server.port).size)
      assertNull(held.handle.currentOutcome())

      val (okCode, okBody) = postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${held.handle.holdId}","statusCode":202}""",
      )
      assertEquals(okBody, 200, okCode)
      val outcome = held.handle.awaitBlocking() as HoldOutcome.Released
      assertEquals(202, outcome.rule.statusCode)
      assertEquals("{\"id\":\"CAPTURED\"}", outcome.rule.body)
      assertEquals(mapOf("X-Captured" to "yes"), outcome.rule.headers)
      assertEquals("application/json; charset=utf-8", outcome.rule.contentType)
    } finally {
      server.stop()
    }
  }

  @Test
  fun `timeout transitions to TIMED_OUT, is reaped from list, and release errors explicitly`() {
    val server = InAppMcp.start(port = 0)
    try {
      postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"A\"}","hold":true,"timeoutMs":80}""",
      )
      val held = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held
      val outcome = held.handle.awaitBlocking()
      assertTrue(outcome is HoldOutcome.TimedOut)
      val timedOut = outcome as HoldOutcome.TimedOut
      assertEquals(held.handle.holdId, timedOut.holdId)
      assertEquals(80L, timedOut.timeoutMs)
      assertTrue(listHeld(server.port).isEmpty())

      val (releaseCode, releaseBody) = postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${held.handle.holdId}"}""",
      )
      assertEquals(400, releaseCode)
      assertTrue(releaseBody.contains("already timed out") || releaseBody.contains("expired"))
      assertTrue(listHeld(server.port).isEmpty())

      // Expired holds are reaped by api_list_held even if no waiter polls them.
      postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":true,"timeoutMs":40}""",
      )
      val unobserved = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
      while (unobserved.handle.remainingMillis() > 0L && System.nanoTime() < deadline) {
        Thread.sleep(5)
      }
      // No waiter polled this handle; api_list_held reaps the expired hold instead.
      assertTrue(listHeld(server.port).isEmpty())
      assertTrue(unobserved.handle.currentOutcome() is HoldOutcome.TimedOut)
      val expiredRelease = postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${unobserved.handle.holdId}"}""",
      )
      assertEquals(400, expiredRelease.first)
    } finally {
      server.stop()
    }
  }

  @Test
  fun `expired unobserved hold does not block a subsequent hold`() {
    val server = InAppMcp.start(port = 0)
    try {
      postAction(
        server.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"hold":true,"timeoutMs":40}""",
      )
      val first = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held
      // Let the deadline pass without listing, releasing, or awaiting the first hold.
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
      while (first.handle.remainingMillis() > 0L && System.nanoTime() < deadline) {
        Thread.sleep(5)
      }
      assertNull(first.handle.currentOutcome())

      postAction(
        server.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/products","statusCode":200,"hold":true,"timeoutMs":5000}""",
      )
      val second = server.dispatchMockRule("GET", "/api/v1/products")
      assertTrue("Expected expired hold to be reaped, got $second", second is MockDispatch.Held)
      assertTrue(first.handle.currentOutcome() is HoldOutcome.TimedOut)
      val listed = listHeld(server.port)
      assertEquals(1, listed.size)
      assertEquals((second as MockDispatch.Held).handle.holdId, listed.single()["holdId"])

      postAction(server.port, "api_clear_mocks", "{}")
      assertTrue(second.handle.awaitBlocking() is HoldOutcome.Cancelled)
    } finally {
      server.stop()
    }
  }

  @Test
  fun `release and timeout race resolves to exactly one terminal transition`() {
    val server = InAppMcp.start(port = 0)
    try {
      repeat(8) {
        postAction(
          server.port,
          "api_set_mock",
          """{"path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"RACE\"}","hold":true,"timeoutMs":45}""",
        )
        val held = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held
        val releaseResult = AtomicReference<Pair<Int, String>?>(null)
        val releaser = Thread {
          Thread.sleep(35)
          releaseResult.set(
            postAction(
              server.port,
              "api_release_held",
              """{"holdId":"${held.handle.holdId}","statusCode":201}""",
            ),
          )
        }
        releaser.start()
        val outcome = held.handle.awaitBlocking()
        releaser.join(3_000)
        val release = releaseResult.get()
        assertNotNull(release)
        val (releaseCode, releaseBody) = release!!
        if (releaseCode == 200) {
          assertTrue(outcome is HoldOutcome.Released)
          assertEquals(201, (outcome as HoldOutcome.Released).rule.statusCode)
        } else {
          assertTrue(outcome is HoldOutcome.TimedOut)
          assertTrue(releaseBody.contains("expired") || releaseBody.contains("timed out"))
        }
        assertTrue(listHeld(server.port).isEmpty())
        val secondRelease = postAction(
          server.port,
          "api_release_held",
          """{"holdId":"${held.handle.holdId}"}""",
        )
        assertEquals(400, secondRelease.first)
      }
    } finally {
      server.stop()
    }
  }

  @Test
  fun `clear mocks cancels matching exhausted one-shot holds and reports counts by scope`() {
    val server = InAppMcp.start(port = 0)
    try {
      postAction(
        server.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"A\"}","hold":true,"times":1}""",
      )
      val held = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held
      assertTrue(server.activeMockRules().isEmpty())

      postAction(
        server.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":500}""",
      )
      postAction(
        server.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/products","statusCode":503}""",
      )
      assertEquals(2, server.activeMockRules().size)

      val (clearCode, clearBody) = postAction(
        server.port,
        "api_clear_mocks",
        """{"path":"/api/v1/orders"}""",
      )
      assertEquals(clearBody, 200, clearCode)
      val clearResult = parseResultObject(clearBody)
      assertEquals(1L, clearResult["clearedRules"])
      assertEquals(1L, clearResult["cancelledHolds"])

      val outcome = held.handle.awaitBlocking()
      assertTrue(outcome is HoldOutcome.Cancelled)
      assertEquals("path_cleared", (outcome as HoldOutcome.Cancelled).reason)
      assertTrue(listHeld(server.port).isEmpty())
      assertEquals(listOf("/api/v1/products"), server.activeMockRules().map { it.path })

      val cancelledRelease = postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${held.handle.holdId}"}""",
      )
      assertEquals(400, cancelledRelease.first)
      assertTrue(cancelledRelease.second.contains("cancelled"))

      postAction(
        server.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders/archive","statusCode":200,"hold":true}""",
      )
      val heldAgain = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders/archive") as MockDispatch.Held

      val (clearAllCode, clearAllBody) = postAction(server.port, "api_clear_mocks", "{}")
      assertEquals(clearAllBody, 200, clearAllCode)
      val clearAllResult = parseResultObject(clearAllBody)
      assertEquals(1L, clearAllResult["clearedRules"])
      assertEquals(1L, clearAllResult["cancelledHolds"])
      val cancelledAll = heldAgain.handle.awaitBlocking()
      assertTrue(cancelledAll is HoldOutcome.Cancelled)
      assertEquals("cleared", (cancelledAll as HoldOutcome.Cancelled).reason)
      assertTrue(server.activeMockRules().isEmpty())
      assertTrue(listHeld(server.port).isEmpty())
    } finally {
      server.stop()
    }
  }

  @Test
  fun `server stop cancels holds and rejects new holds, and a restarted server rejects old IDs`() {
    val first = InAppMcp.start(port = 0)
    val heldId: String
    try {
      postAction(
        first.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":true}""",
      )
      val held = (first as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held
      heldId = held.handle.holdId
      first.stop()

      val outcome = held.handle.awaitBlocking()
      assertTrue(outcome is HoldOutcome.Cancelled)
      assertEquals("server_stopped", (outcome as HoldOutcome.Cancelled).reason)
      assertFalse(first.isRunning)

      val releaseAfterStop = postActionInternal(first, "api_release_held", """{"holdId":"$heldId"}""")
      assertTrue(releaseAfterStop.isError)
      assertTrue(releaseAfterStop.text.contains("cancelled"))

      // Registration is rejected while the server is stopping.
      postActionInternal(first, "api_set_mock", """{"path":"/api/v1/orders","statusCode":200,"hold":true}""")
      val rejected = (first as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders")
      assertTrue(rejected is MockDispatch.Rejected)
      assertTrue((rejected as MockDispatch.Rejected).reason.contains("stopping"))
    } finally {
      if (first.isRunning) first.stop()
    }

    val second = InAppMcp.start(port = 0)
    try {
      val (code, body) = postAction(
        second.port,
        "api_release_held",
        """{"holdId":"$heldId"}""",
      )
      assertEquals(400, code)
      assertTrue(body.contains("Unknown holdId"))
    } finally {
      second.stop()
    }
  }

  @Test
  fun `only one concurrent hold is allowed, rejection keeps rule, and other requests proceed`() {
    val server = InAppMcp.start(port = 0)
    try {
      postAction(
        server.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"hold":true}""",
      )
      val heldA = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held

      postAction(
        server.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/products","statusCode":200,"hold":true}""",
      )
      val rejected = server.dispatchMockRule("GET", "/api/v1/products")
      assertTrue(rejected is MockDispatch.Rejected)
      assertTrue((rejected as MockDispatch.Rejected).reason.contains("Concurrent hold limit"))
      assertTrue(server.activeMockRules().any { it.path == "/api/v1/products" })

      val normal = server.dispatchMockRule("GET", "/api/v1/profile")
      assertTrue(normal is MockDispatch.NoMatch)

      server.putMockRule(ApiMockRule(path = "/api/v1/profile", method = "GET", statusCode = 204))
      val immediate = server.dispatchMockRule("GET", "/api/v1/profile")
      assertTrue(immediate is MockDispatch.Immediate)
      assertEquals(204, (immediate as MockDispatch.Immediate).rule.statusCode)

      postAction(
        server.port,
        "api_release_held",
        """{"holdId":"${heldA.handle.holdId}"}""",
      )
      assertTrue(heldA.handle.awaitBlocking() is HoldOutcome.Released)

      // Rejected hold rule was not consumed and can be acquired after release.
      val heldB = server.dispatchMockRule("GET", "/api/v1/products") as MockDispatch.Held
      val cancelBody = postAction(
        server.port,
        "api_clear_mocks",
        """{"path":"/api/v1/products"}""",
      ).second
      assertEquals(1L, parseResultObject(cancelBody)["cancelledHolds"])
      assertTrue(heldB.handle.awaitBlocking() is HoldOutcome.Cancelled)
    } finally {
      server.stop()
    }
  }

  @Test
  fun `COMPACT meta-tool and actions enforce identical hold permissions and validation`() {
    val server = InAppMcp.start(port = 0) {
      toolExposureMode = ToolExposureMode.COMPACT
      requireInstanceId = true
      executionGuard = { null }
    }
    try {
      val (actionsBlockedCode, actionsBlockedBody) = postAction(
        server.port,
        "api_set_mock",
        """{"path":"/api/v1/orders","statusCode":200,"hold":true}""",
      )
      assertEquals(400, actionsBlockedCode)
      assertTrue(actionsBlockedBody.contains("Instance ID mismatch"))
      assertTrue(server.activeMockRules().isEmpty())

      val (_, mcpBlockedBody) = postMcp(
        server.port,
        """
        {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"inapp_call","arguments":{
          "name":"api_set_mock",
          "arguments":{"path":"/api/v1/orders","statusCode":200,"hold":true}
        }}}
        """.trimIndent(),
      )
      assertTrue(mcpBlockedBody.contains("Instance ID mismatch"))

      val (invalidCode, invalidBody) = postAction(
        server.port,
        "api_set_mock",
        """{"instance_id":"${server.instanceId}","path":"/api/v1/orders","statusCode":200,"hold":true,"delayMs":5}""",
      )
      assertEquals(400, invalidCode)
      assertTrue(invalidBody.contains("delayMs cannot be combined with hold=true"))

      val (_, mcpOkBody) = postMcp(
        server.port,
        """
        {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"inapp_call","arguments":{
          "name":"api_set_mock",
          "instance_id":"${server.instanceId}",
          "arguments":{"path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"A\"}","hold":true}
        }}}
        """.trimIndent(),
      )
      assertFalse(mcpOkBody.contains("\"isError\":true"))
      assertEquals(1, server.activeMockRules().size)

      val held = (server as MockHoldSupport).dispatchMockRule("GET", "/api/v1/orders") as MockDispatch.Held

      // api_list_held is read-only and needs no instance_id in either interface.
      val (listCode, _) = postAction(server.port, "api_list_held", "{}")
      assertEquals(200, listCode)

      val (_, mcpReleaseBlocked) = postMcp(
        server.port,
        """
        {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"inapp_call","arguments":{
          "name":"api_release_held",
          "arguments":{"holdId":"${held.handle.holdId}"}
        }}}
        """.trimIndent(),
      )
      assertTrue(mcpReleaseBlocked.contains("Instance ID mismatch"))
      assertNull(held.handle.currentOutcome())

      val (_, mcpReleaseOk) = postMcp(
        server.port,
        """
        {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"inapp_call","arguments":{
          "name":"api_release_held",
          "instance_id":"${server.instanceId}",
          "arguments":{"holdId":"${held.handle.holdId}"}
        }}}
        """.trimIndent(),
      )
      assertFalse(mcpReleaseOk.contains("\"isError\":true"))
      assertTrue(held.handle.awaitBlocking() is HoldOutcome.Released)
    } finally {
      server.stop()
    }
  }

  @Test
  fun `existing times, delayMs, method, and path suffix matching regressions are preserved`() {
    val server = InAppMcp.start(port = 0)
    try {
      server.putMockRule(
        ApiMockRule(
          path = "/orders",
          method = "get",
          statusCode = 500,
          delayMs = 12_345,
          remainingHits = 2,
        ),
      )
      val active = server.activeMockRules().single()
      assertEquals("/orders", active.path)
      assertEquals("GET", active.method)
      assertEquals(12_345L, active.delayMs)
      assertEquals(2, active.remainingHits)

      assertNull(server.matchMockRule("POST", "/api/v1/orders"))
      val first = server.matchMockRule("GET", "/api/v1/orders")
      assertNotNull(first)
      assertEquals(2, first?.remainingHits)
      val second = server.matchMockRule("GET", "/api/v1/orders")
      assertEquals(1, second?.remainingHits)
      assertNull(server.matchMockRule("GET", "/api/v1/orders"))
      assertTrue(server.activeMockRules().isEmpty())

      server.putMockRule(ApiMockRule(path = "/clamped", statusCode = 200, delayMs = 99_999))
      assertEquals(30_000L, server.activeMockRules().single().delayMs)

      postAction(
        server.port,
        "api_set_mock",
        """{"path":"/held-only","statusCode":200,"hold":true}""",
      )
      val legacyError = runCatching { server.matchMockRule("GET", "/held-only") }.exceptionOrNull()
      assertTrue(legacyError is IllegalStateException)
      assertTrue(legacyError?.message?.contains("hold-aware") == true)
    } finally {
      server.stop()
    }
  }

  private fun postAction(port: Int, action: String, json: String): Pair<Int, String> =
    httpRequest(
      method = "POST",
      url = "http://127.0.0.1:$port/actions/$action",
      body = json,
      headers = mapOf("Content-Type" to "application/json"),
    )

  private fun postActionInternal(server: InAppMcpServer, action: String, json: String): ToolResult {
    val args = MiniJson.parseObject(json)
    return (server as DefaultInAppMcpServer).invokeTool(action, args)
  }

  private fun listHeld(port: Int): List<Map<String, Any?>> {
    val (code, body) = postAction(port, "api_list_held", "{}")
    assertEquals(200, code)
    val root = MiniJson.parseObject(body)
    @Suppress("UNCHECKED_CAST")
    return (root["result"] as? List<Map<String, Any?>>).orEmpty()
  }

  private fun parseResultObject(actionBody: String): Map<String, Any?> {
    val root = MiniJson.parseObject(actionBody)
    @Suppress("UNCHECKED_CAST")
    return root["result"] as Map<String, Any?>
  }

  private fun parseOk(actionBody: String): Boolean =
    MiniJson.parseObject(actionBody)["ok"] == true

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
    val conn = URI(url).toURL().openConnection() as HttpURLConnection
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
}
