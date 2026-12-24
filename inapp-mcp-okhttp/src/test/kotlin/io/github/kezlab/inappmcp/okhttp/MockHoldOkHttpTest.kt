package io.github.kezlab.inappmcp.okhttp

import io.github.kezlab.inappmcp.ApiMockRule
import io.github.kezlab.inappmcp.InAppMcp
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MockHoldOkHttpTest {

  @Test
  fun `held mock waits for release while an independent B request completes first`() {
    val backend = MockWebServer()
    backend.start()
    val mcp = InAppMcp.start(port = 0)
    val client = OkHttpClient.Builder().addInAppMcp(mcp).build()
    try {
      val (setCode, setBody) = postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"times":1,"timeoutMs":30000}""",
      )
      assertEquals(setBody, 200, setCode)

      val events = Collections.synchronizedList(mutableListOf<String>())
      val latchA = CountDownLatch(1)
      val resultA = AtomicReference<Pair<Int, String>?>()
      val errorA = AtomicReference<Throwable?>()
      val callA = client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build())
      callA.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          errorA.set(e)
          latchA.countDown()
        }

        override fun onResponse(call: Call, response: Response) {
          val body = response.use { it.body?.string().orEmpty() }
          resultA.set(response.code to body)
          events += "A:${response.code}"
          latchA.countDown()
        }
      })

      val holdIdA = awaitHeldId(mcp.port)
      assertEquals(0, backend.requestCount)
      assertFalse(latchA.await(150, TimeUnit.MILLISECONDS))

      // B is registered only after A is captured, and completes while A is still held.
      val (setBCode, setBBody) = postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":401,"body":"{\"error\":\"expired\"}","times":1}""",
      )
      assertEquals(setBBody, 200, setBCode)
      val startB = System.nanoTime()
      val responseB = client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build()).execute()
      val elapsedB = (System.nanoTime() - startB) / 1_000_000L
      assertEquals(401, responseB.code)
      assertTrue(responseB.body!!.string().contains("expired"))
      responseB.close()
      events += "B:401"
      assertTrue("B should not be blocked by held A (took ${elapsedB}ms)", elapsedB < 2_000L)
      assertEquals(1, listHeldCount(mcp.port))
      assertEquals(0, backend.requestCount)

      val (releaseCode, releaseBody) = postAction(
        mcp.port,
        "api_release_held",
        """{"holdId":"$holdIdA","statusCode":200,"body":"{\"id\":\"OLD-42\"}"}""",
      )
      assertEquals(releaseBody, 200, releaseCode)

      assertTrue(latchA.await(3, TimeUnit.SECONDS))
      assertNull(errorA.get())
      val deliveredA = resultA.get()
      assertNotNull(deliveredA)
      assertEquals(200, deliveredA!!.first)
      assertEquals("{\"id\":\"OLD-42\"}", deliveredA.second)
      assertEquals(listOf("B:401", "A:200"), events)
      assertEquals(0, backend.requestCount)
      assertEquals(0, listHeldCount(mcp.port))

      val mockedLogs = mcp.recentNetworkLogs(onlyMocked = true)
      assertEquals(setOf(200, 401), mockedLogs.map { it.statusCode }.toSet())
    } finally {
      mcp.stop()
      backend.shutdown()
    }
  }

  @Test
  fun `OkHttp call cancellation cancels the held mock and never delivers a response`() {
    val backend = MockWebServer()
    backend.start()
    val mcp = InAppMcp.start(port = 0)
    val client = OkHttpClient.Builder().addInAppMcp(mcp).build()
    try {
      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"timeoutMs":5000}""",
      )
      val latch = CountDownLatch(1)
      val error = AtomicReference<Throwable?>()
      val delivered = AtomicReference<Pair<Int, String>?>()
      val call = client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build())
      call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          error.set(e)
          latch.countDown()
        }

        override fun onResponse(call: Call, response: Response) {
          val body = response.use { it.body?.string().orEmpty() }
          delivered.set(response.code to body)
          latch.countDown()
        }
      })

      val holdId = awaitHeldId(mcp.port)
      call.cancel()
      assertTrue(latch.await(3, TimeUnit.SECONDS))
      assertNull(delivered.get())
      assertTrue(error.get() is IOException)

      awaitNoHeld(mcp.port)
      assertEquals(0, backend.requestCount)
      assertTrue(mcp.recentNetworkLogs(onlyMocked = true).isEmpty())

      val (releaseCode, releaseBody) = postAction(
        mcp.port,
        "api_release_held",
        """{"holdId":"$holdId"}""",
      )
      assertEquals(400, releaseCode)
      assertTrue(releaseBody.contains("cancelled"))
    } finally {
      mcp.stop()
      backend.shutdown()
    }
  }

  @Test
  fun `OkHttp held mock timeout throws timeout error without hitting backend`() {
    val backend = MockWebServer()
    backend.start()
    val mcp = InAppMcp.start(port = 0)
    val client = OkHttpClient.Builder().addInAppMcp(mcp).build()
    try {
      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"timeoutMs":120}""",
      )
      val failure = runCatching {
        client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build()).execute()
      }.exceptionOrNull()
      assertTrue("Expected SocketTimeoutException, got $failure", failure is SocketTimeoutException)
      assertTrue(failure!!.message!!.contains("timed out"))

      awaitNoHeld(mcp.port)
      assertEquals(0, backend.requestCount)
      assertTrue(mcp.recentNetworkLogs(onlyMocked = true).isEmpty())
    } finally {
      mcp.stop()
      backend.shutdown()
    }
  }

  @Test
  fun `OkHttp thread interrupt cancels the held mock`() {
    val backend = MockWebServer()
    backend.start()
    val mcp = InAppMcp.start(port = 0)
    val client = OkHttpClient.Builder().addInAppMcp(mcp).build()
    try {
      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"hold":true,"timeoutMs":5000}""",
      )
      val failure = AtomicReference<Throwable?>()
      val worker = Thread {
        runCatching {
          client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build()).execute().close()
        }.onFailure { failure.set(it) }
      }
      worker.start()
      awaitHeldId(mcp.port)
      worker.interrupt()
      worker.join(3_000)
      assertFalse(worker.isAlive)
      val error = failure.get()
      assertTrue("Expected IOException, got $error", error is IOException)
      assertTrue(error!!.message!!.contains("cancelled"))
      awaitNoHeld(mcp.port)
      assertEquals(0, backend.requestCount)
    } finally {
      mcp.stop()
      backend.shutdown()
    }
  }

  @Test
  fun `OkHttp rejects a second concurrent hold but lets normal mocks proceed`() {
    val backend = MockWebServer()
    backend.start()
    val mcp = InAppMcp.start(port = 0)
    val client = OkHttpClient.Builder().addInAppMcp(mcp).build()
    try {
      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"timeoutMs":5000}""",
      )
      val latchA = CountDownLatch(1)
      val callA = client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build())
      callA.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = latchA.countDown()
        override fun onResponse(call: Call, response: Response) {
          response.close()
          latchA.countDown()
        }
      })
      val holdIdA = awaitHeldId(mcp.port)

      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/products","statusCode":200,"hold":true,"timeoutMs":5000}""",
      )
      val secondFailure = runCatching {
        client.newCall(Request.Builder().url(backend.url("/api/v1/products")).build()).execute().close()
      }.exceptionOrNull()
      assertTrue(secondFailure is IOException)
      assertTrue(secondFailure!!.message!!.contains("Concurrent hold limit"))

      postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/profile","statusCode":200,"body":"{\"name\":\"tester\"}"}""",
      )
      val profile = client.newCall(Request.Builder().url(backend.url("/api/v1/profile")).build()).execute()
      assertEquals(200, profile.code)
      assertTrue(profile.body!!.string().contains("tester"))
      profile.close()
      assertEquals(0, backend.requestCount)
      assertEquals(1, listHeldCount(mcp.port))

      postAction(mcp.port, "api_release_held", """{"holdId":"$holdIdA"}""")
      assertTrue(latchA.await(3, TimeUnit.SECONDS))
      awaitNoHeld(mcp.port)

      // The rejected B rule was not consumed and can be acquired after A is released.
      val latchB = CountDownLatch(1)
      val callB = client.newCall(Request.Builder().url(backend.url("/api/v1/products")).build())
      callB.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = latchB.countDown()
        override fun onResponse(call: Call, response: Response) {
          response.close()
          latchB.countDown()
        }
      })
      val holdIdB = awaitHeldId(mcp.port)
      postAction(mcp.port, "api_clear_mocks", """{"path":"/api/v1/products"}""")
      assertTrue(latchB.await(3, TimeUnit.SECONDS))
      assertNotNull(holdIdB)
      awaitNoHeld(mcp.port)
    } finally {
      mcp.stop()
      backend.shutdown()
    }
  }

  @Test
  fun `OkHttp immediate mock delayMs regression is preserved`() {
    val backend = MockWebServer()
    backend.start()
    val mcp = InAppMcp.start(port = 0)
    val client = OkHttpClient.Builder().addInAppMcp(mcp).build()
    try {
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
      val response = client.newCall(Request.Builder().url(backend.url("/api/v1/delayed")).build()).execute()
      val elapsedMs = (System.nanoTime() - started) / 1_000_000L
      assertEquals(200, response.code)
      assertTrue(response.body!!.string().contains("delayed"))
      response.close()
      assertTrue("Expected delayMs delay, elapsed=${elapsedMs}ms", elapsedMs >= 50L)
      assertEquals(0, backend.requestCount)
    } finally {
      mcp.stop()
      backend.shutdown()
    }
  }

  private fun postAction(port: Int, action: String, json: String): Pair<Int, String> {
    val request = Request.Builder()
      .url("http://127.0.0.1:$port/actions/$action")
      .post(json.toRequestBody("application/json".toMediaType()))
      .build()
    OkHttpClient().newCall(request).execute().use { response ->
      return response.code to response.body?.string().orEmpty()
    }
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
