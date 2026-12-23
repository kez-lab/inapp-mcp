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
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Call
import retrofit2.Retrofit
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
}
