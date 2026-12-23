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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpKtorPluginTest {

  @Test
  fun `McpKtorPlugin passes through real responses, mocks matched paths, and records network logs`() = runTest {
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
    val client = HttpClient(engine) {
      installInAppMcp(mcp)
    }

    try {
      // 1. Unmocked call hits engine, body remains readable, and log is captured
      val realResponse = client.get("https://api.example.com/api/v1/products")
      assertEquals(200, realResponse.status.value)
      assertTrue(realResponse.bodyAsText().contains("mock-engine"))
      assertEquals(1, engineHits)

      val logs1 = mcp.recentNetworkLogs()
      assertEquals(1, logs1.size)
      assertFalse(logs1.first().mocked)

      // 2. Register mock rule -> short-circuits before engine is hit
      mcp.putMockRule(
        ApiMockRule(
          path = "/api/v1/products",
          statusCode = 503,
          body = """{"error":"maintenance"}""",
          headers = mapOf("Retry-After" to "30"),
        ),
      )

      val mockedResponse = client.get("https://api.example.com/api/v1/products")
      assertEquals(503, mockedResponse.status.value)
      assertEquals("true", mockedResponse.headers[InAppMcp.HEADER_MOCKED])
      assertEquals("30", mockedResponse.headers["Retry-After"])
      assertTrue(mockedResponse.bodyAsText().contains("maintenance"))
      assertEquals(1, engineHits) // Engine was NOT called

      val mockedLogs = mcp.recentNetworkLogs(onlyMocked = true)
      assertEquals(1, mockedLogs.size)
      assertEquals(503, mockedLogs.first().statusCode)
    } finally {
      client.close()
      mcp.stop()
    }
  }
}
