package io.github.kezlab.inappmcp.ktor

import io.github.kezlab.inappmcp.ApiMockRule
import io.github.kezlab.inappmcp.InAppMcp
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class MockHoldKtorTest {

  @Test
  fun `Ktor hold suspends Send, allows an independent B request, and delivers A after release`() = runBlocking {
    var engineHits = 0
    val engine = MockEngine { request ->
      engineHits++
      respond(
        content = """{"from":"mock-engine","path":"${request.url.encodedPath}"}""",
        status = HttpStatusCode.OK,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
      )
    }
    val mcp = InAppMcp.start(port = 0)
    val client = HttpClient(engine) { installInAppMcp(mcp) }
    try {
      val (setCode, setBody) = postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"times":1,"timeoutMs":30000}""",
      )
      assertEquals(setBody, 200, setCode)

      val events = Collections.synchronizedList(mutableListOf<String>())
      val deferredA = async(Dispatchers.Default) {
        val response = client.get("https://api.example.com/api/v1/orders")
        val body = response.bodyAsText()
        events += "A:${response.status.value}"
        response.status.value to body
      }

      val holdIdA = awaitHeldId(mcp.port)
      assertFalse(deferredA.isCompleted)
      assertEquals(0, engineHits)

      val (setBCode, setBBody) = postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":401,"body":"{\"error\":\"expired\"}","times":1}""",
      )
      assertEquals(setBBody, 200, setBCode)
      val responseB = client.get("https://api.example.com/api/v1/orders")
      assertEquals(401, responseB.status.value)
      assertTrue(responseB.bodyAsText().contains("expired"))
      events += "B:401"
      assertEquals(1, listHeldCount(mcp.port))
      assertEquals(0, engineHits)

      val (releaseCode, releaseBody) = postAction(
        mcp.port,
        "api_release_held",
        """{"holdId":"$holdIdA","statusCode":200,"body":"{\"id\":\"OLD-42\"}"}""",
      )
      assertEquals(releaseBody, 200, releaseCode)

      val (statusA, bodyA) = deferredA.await()
      assertEquals(200, statusA)
      assertTrue(bodyA.contains("OLD-42"))
      assertEquals(listOf("B:401", "A:200"), events)
      assertEquals(0, engineHits)
      awaitNoHeld(mcp.port)

      val mockedLogs = mcp.recentNetworkLogs(onlyMocked = true)
      assertEquals(setOf(200, 401), mockedLogs.map { it.statusCode }.toSet())
    } finally {
      client.close()
      mcp.stop()
    }
  }

  @Test
  fun `Ktor coroutine cancellation removes held registration and cancels the hold`() = runBlocking {
    var engineHits = 0
    val engine = MockEngine {
      engineHits++
      respond(content = "{}", status = HttpStatusCode.OK)
    }
    val mcp = InAppMcp.start(port = 0)
    val client = HttpClient(engine) { installInAppMcp(mcp) }
    try {
      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"timeoutMs":5000}""",
      )
      val delivered = AtomicBoolean(false)
      val failure = AtomicReference<Throwable?>()
      val job = launch(Dispatchers.Default) {
        try {
          client.get("https://api.example.com/api/v1/orders").bodyAsText()
          delivered.set(true)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Throwable) {
          failure.set(e)
        }
      }

      val holdId = awaitHeldId(mcp.port)
      job.cancelAndJoin()
      assertFalse(delivered.get())
      assertTrue(failure.get() == null || failure.get() is IOException)

      awaitNoHeld(mcp.port)
      assertEquals(0, engineHits)
      assertTrue(mcp.recentNetworkLogs(onlyMocked = true).isEmpty())

      val (releaseCode, releaseBody) = postAction(
        mcp.port,
        "api_release_held",
        """{"holdId":"$holdId"}""",
      )
      assertEquals(400, releaseCode)
      assertTrue(releaseBody.contains("cancelled"))
    } finally {
      client.close()
      mcp.stop()
    }
  }

  @Test
  fun `Ktor hold timeout throws timeout error without hitting the engine`() = runBlocking {
    var engineHits = 0
    val engine = MockEngine {
      engineHits++
      respond(content = "{}", status = HttpStatusCode.OK)
    }
    val mcp = InAppMcp.start(port = 0)
    val client = HttpClient(engine) { installInAppMcp(mcp) }
    try {
      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"timeoutMs":120}""",
      )
      val failure = runCatching {
        client.get("https://api.example.com/api/v1/orders").bodyAsText()
      }.exceptionOrNull()
      assertTrue("Expected IOException, got $failure", failure is IOException)
      assertTrue(failure!!.message!!.contains("timed out"))
      awaitNoHeld(mcp.port)
      assertEquals(0, engineHits)
      assertTrue(mcp.recentNetworkLogs(onlyMocked = true).isEmpty())
    } finally {
      client.close()
      mcp.stop()
    }
  }

  @Test
  fun `Ktor limit rejects a second hold, lets other mocks proceed, and keeps delayMs regression`() = runBlocking {
    var engineHits = 0
    val engine = MockEngine {
      engineHits++
      respond(content = "{}", status = HttpStatusCode.OK)
    }
    val mcp = InAppMcp.start(port = 0)
    val client = HttpClient(engine) { installInAppMcp(mcp) }
    try {
      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"timeoutMs":5000}""",
      )
      val deferredA = async(Dispatchers.Default) {
        runCatching {
          client.get("https://api.example.com/api/v1/orders").bodyAsText()
        }
      }
      awaitHeldId(mcp.port)

      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/products","statusCode":200,"hold":true,"timeoutMs":5000}""",
      )
      val secondFailure = runCatching {
        client.get("https://api.example.com/api/v1/products").bodyAsText()
      }.exceptionOrNull()
      assertTrue("Expected IOException, got $secondFailure", secondFailure is IOException)
      assertTrue(secondFailure!!.message!!.contains("Concurrent hold limit"))

      mcp.putMockRule(
        ApiMockRule(
          path = "/api/v1/profile",
          method = "GET",
          statusCode = 200,
          body = """{"name":"tester"}""",
        ),
      )
      val profile = client.get("https://api.example.com/api/v1/profile")
      assertEquals(200, profile.status.value)
      assertTrue(profile.bodyAsText().contains("tester"))

      mcp.putMockRule(
        ApiMockRule(
          path = "/api/v1/delayed",
          method = "GET",
          statusCode = 200,
          body = """{"delayed":true}""",
          delayMs = 70,
        ),
      )
      val started = System.nanoTime()
      val delayed = client.get("https://api.example.com/api/v1/delayed")
      val elapsedMs = (System.nanoTime() - started) / 1_000_000L
      assertEquals(200, delayed.status.value)
      assertTrue("Expected delayMs delay, elapsed=${elapsedMs}ms", elapsedMs >= 50L)
      assertEquals(0, engineHits)
      assertEquals(1, listHeldCount(mcp.port))

      val clearBody = postAction(mcp.port, "api_clear_mocks", "{}").second
      assertTrue(clearBody.contains("\"cancelledHolds\": 1"))
      val cancelledA = deferredA.await()
      assertTrue(cancelledA.isFailure)
      assertTrue(cancelledA.exceptionOrNull() is IOException)
      awaitNoHeld(mcp.port)
      assertEquals(0, engineHits)
    } finally {
      client.close()
      mcp.stop()
    }
  }

  private fun postAction(port: Int, action: String, json: String): Pair<Int, String> {
    val conn = URI("http://127.0.0.1:$port/actions/$action").toURL().openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.connectTimeout = 5_000
    conn.readTimeout = 5_000
    conn.setRequestProperty("Content-Type", "application/json")
    conn.doOutput = true
    conn.outputStream.use { it.write(json.toByteArray(StandardCharsets.UTF_8)) }
    val code = conn.responseCode
    val stream = if (code in 200..399) conn.inputStream else conn.errorStream
    val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
    conn.disconnect()
    return code to body
  }

  private fun parseHeldId(body: String): String? =
    Regex("\"holdId\"\\s*:\\s*\"([^\"]+)\"")
      .find(body)
      ?.groupValues
      ?.getOrNull(1)

  private fun listHeldCount(port: Int): Int {
    val (code, body) = postAction(port, "api_list_held", "{}")
    assertEquals(200, code)
    return Regex("\"holdId\"\\s*:").findAll(body).count()
  }

  private fun awaitHeldId(port: Int, timeoutMs: Long = 3_000): String {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      val (code, body) = postAction(port, "api_list_held", "{}")
      if (code == 200) {
        parseHeldId(body)?.let { return it }
      }
      Thread.sleep(10)
    }
    throw AssertionError("Timed out waiting for a held mock response")
  }

  private fun awaitNoHeld(port: Int, timeoutMs: Long = 3_000) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      if (listHeldCount(port) == 0) return
      Thread.sleep(10)
    }
    throw AssertionError("Held mock response was not cleaned up in time")
  }
}
