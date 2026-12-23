package io.github.kezlab.inappmcp.okhttp

import io.github.kezlab.inappmcp.InAppMcp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpOkHttpInterceptorTest {

  @Test
  fun `OkHttp interceptor passes through real calls, applies MCP mocks, and records logs`() {
    val backend = MockWebServer()
    backend.enqueue(MockResponse().setResponseCode(200).setBody("""{"source":"real-backend"}"""))
    backend.enqueue(MockResponse().setResponseCode(200).setBody("""{"source":"after-oneshot"}"""))
    backend.start()

    val mcp = InAppMcp.start(port = 0)
    val client = OkHttpClient.Builder()
      .addInAppMcp(mcp)
      .build()

    try {
      // 1. Real request goes to backend and is recorded
      val realResp = client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build()).execute()
      assertEquals(200, realResp.code)
      assertTrue(realResp.body!!.string().contains("real-backend"))
      assertEquals(1, backend.requestCount)

      val logsAfterReal = mcp.recentNetworkLogs()
      assertEquals(1, logsAfterReal.size)
      assertFalse(logsAfterReal.first().mocked)

      // 2. Register a one-shot 401 mock via MCP HTTP endpoint
      val mcpReq = Request.Builder()
        .url("http://127.0.0.1:${mcp.port}/mcp")
        .post(
          """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"api_set_mock","arguments":{"path":"/api/v1/orders","statusCode":401,"body":"{\"error\":\"expired\"}","times":1,"headers":{"X-Custom":"yes"}}}}"""
            .toRequestBody("application/json".toMediaType()),
        )
        .build()
      val mcpResp = OkHttpClient().newCall(mcpReq).execute()
      assertEquals(200, mcpResp.code)

      // 3. Intercepted call never hits backend
      val mockedResp = client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build()).execute()
      assertEquals(401, mockedResp.code)
      assertEquals("true", mockedResp.header(InAppMcp.HEADER_MOCKED))
      assertEquals("yes", mockedResp.header("X-Custom"))
      assertTrue(mockedResp.body!!.string().contains("expired"))
      assertEquals(1, backend.requestCount) // still 1

      // 4. Next call falls back to real backend because times=1 expired
      val fallbackResp = client.newCall(Request.Builder().url(backend.url("/api/v1/orders")).build()).execute()
      assertEquals(200, fallbackResp.code)
      assertTrue(fallbackResp.body!!.string().contains("after-oneshot"))
      assertEquals(2, backend.requestCount)

      val mockedLogs = mcp.recentNetworkLogs(onlyMocked = true)
      assertEquals(1, mockedLogs.size)
      assertEquals(401, mockedLogs.first().statusCode)
    } finally {
      mcp.stop()
      backend.shutdown()
    }
  }
}
