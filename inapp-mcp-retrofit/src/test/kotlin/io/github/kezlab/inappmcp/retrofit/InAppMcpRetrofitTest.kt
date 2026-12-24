package io.github.kezlab.inappmcp.retrofit

import io.github.kezlab.inappmcp.ApiMockRule
import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.inappmcp.okhttp.addInAppMcp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import retrofit2.Retrofit
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

private interface SampleShopApi {
  @GET("orders")
  fun getOrders(@Query("status") status: String? = null): Call<ResponseBody>

  @GET("orders/{id}")
  suspend fun getOrderDetail(@Path("id") id: String): ResponseBody

  @POST("orders")
  fun createOrder(@Body payload: RequestBody): Call<ResponseBody>
}

class InAppMcpRetrofitTest {

  @Test
  fun `createWithInAppMcp scans Retrofit annotations, exposes api_list_endpoints, and mocks calls`() {
    val mcp = InAppMcp.start(port = 0)
    val okHttp = OkHttpClient.Builder()
      .addInAppMcp(mcp)
      .build()
    val retrofit = Retrofit.Builder()
      .baseUrl("https://shop.invalid/api/v1/")
      .client(okHttp)
      .build()

    try {
      val api = retrofit.createWithInAppMcp<SampleShopApi>(mcp)

      // 1. Verify api_list_endpoints over real MCP HTTP
      val req = Request.Builder()
        .url("http://127.0.0.1:${mcp.port}/mcp")
        .post(
          """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"api_list_endpoints","arguments":{}}}"""
            .toRequestBody("application/json".toMediaType()),
        )
        .build()
      val listResp = OkHttpClient().newCall(req).execute().body!!.string()
      assertTrue(listResp.contains("/api/v1/orders"))
      assertTrue(listResp.contains("/api/v1/orders/{id}"))
      assertTrue(listResp.contains("status"))
      assertTrue(listResp.contains("POST"))

      val endpoints = mcp.registeredEndpoints()
      assertEquals(3, endpoints.size)
      val detail = endpoints.first { it.methodName == "getOrderDetail" }
      assertEquals(listOf("id"), detail.pathParams)
      assertTrue(detail.returnType.contains("ResponseBody"))

      // 2. Mock Retrofit call without any live server
      mcp.putMockRule(
        ApiMockRule(
          path = "/api/v1/orders",
          method = "GET",
          statusCode = 500,
          body = """{"error":"order_service_down"}""",
        ),
      )
      val callResp = api.getOrders("PENDING").execute()
      assertEquals(500, callResp.code())
      assertTrue(callResp.errorBody()!!.string().contains("order_service_down"))
    } finally {
      mcp.stop()
    }
  }

  @Test
  fun `Retrofit call waits for held mock release and cancel removes the hold`() {
    val mcp = InAppMcp.start(port = 0)
    val okHttp = OkHttpClient.Builder()
      .addInAppMcp(mcp)
      .build()
    val retrofit = Retrofit.Builder()
      .baseUrl("https://shop.invalid/api/v1/")
      .client(okHttp)
      .build()

    try {
      val api = retrofit.createWithInAppMcp<SampleShopApi>(mcp)

      val (setCode, setBody) = postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"timeoutMs":30000}""",
      )
      assertEquals(setBody, 200, setCode)

      val delivered = AtomicReference<Pair<Int, String>?>()
      val failure = AtomicReference<Throwable?>()
      val latch = CountDownLatch(1)
      val call = api.getOrders("PENDING")
      call.enqueue(object : Callback<ResponseBody> {
        override fun onResponse(call: Call<ResponseBody>, response: Response<ResponseBody>) {
          val body = response.body()?.string().orEmpty()
          response.body()?.close()
          response.errorBody()?.close()
          delivered.set(response.code() to body)
          latch.countDown()
        }

        override fun onFailure(call: Call<ResponseBody>, t: Throwable) {
          failure.set(t)
          latch.countDown()
        }
      })

      val holdId = awaitHeldId(mcp.port)
      assertFalse(latch.await(100, TimeUnit.MILLISECONDS))

      val (releaseCode, releaseBody) = postAction(
        mcp.port,
        "api_release_held",
        """{"holdId":"$holdId","statusCode":200,"body":"{\"id\":\"OLD-42\"}"}""",
      )
      assertEquals(releaseBody, 200, releaseCode)
      assertTrue(latch.await(3, TimeUnit.SECONDS))
      assertNull(failure.get())
      val response = delivered.get()
      assertNotNull(response)
      assertEquals(200, response!!.first)
      assertTrue(response.second.contains("OLD-42"))
      awaitNoHeld(mcp.port)

      val (setCode2, _) = postAction(
        mcp.port,
        "api_set_mock",
        """{"method":"GET","path":"/api/v1/orders","statusCode":200,"body":"{\"id\":\"OLD-42\"}","hold":true,"timeoutMs":5000}""",
      )
      assertEquals(200, setCode2)
      val cancelLatch = CountDownLatch(1)
      val cancelFailure = AtomicReference<Throwable?>()
      val cancelDelivered = AtomicReference<Pair<Int, String>?>()
      val cancelCall = api.getOrders("PENDING")
      cancelCall.enqueue(object : Callback<ResponseBody> {
        override fun onResponse(call: Call<ResponseBody>, response: Response<ResponseBody>) {
          val body = response.body()?.string().orEmpty()
          response.body()?.close()
          response.errorBody()?.close()
          cancelDelivered.set(response.code() to body)
          cancelLatch.countDown()
        }

        override fun onFailure(call: Call<ResponseBody>, t: Throwable) {
          cancelFailure.set(t)
          cancelLatch.countDown()
        }
      })
      val cancelHoldId = awaitHeldId(mcp.port)
      cancelCall.cancel()
      assertTrue(cancelLatch.await(3, TimeUnit.SECONDS))
      assertNull(cancelDelivered.get())
      assertTrue(cancelFailure.get() is IOException)
      awaitNoHeld(mcp.port)

      val (cancelledCode, cancelledBody) = postAction(
        mcp.port,
        "api_release_held",
        """{"holdId":"$cancelHoldId"}""",
      )
      assertEquals(400, cancelledCode)
      assertTrue(cancelledBody.contains("cancelled"))
    } finally {
      mcp.stop()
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
