package io.github.kezlab.inappmcp.sample.network

import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.ktor.installInAppMcp
import io.github.kezlab.inappmcp.okhttp.addInAppMcp
import io.github.kezlab.inappmcp.retrofit.createWithInAppMcp
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query

data class ProductDto(
  val id: String,
  val title: String,
  val category: String,
  val priceKrw: Int,
  val vipPriceKrw: Int,
)

data class OrderDto(
  val orderId: String,
  val title: String,
  val status: String,
  val totalKrw: Int,
  val orderedAt: String,
)

sealed interface ApiResult<out T> {
  data class Success<T>(val data: T, val mocked: Boolean) : ApiResult<T>
  data class HttpError(val code: Int, val message: String, val mocked: Boolean) : ApiResult<Nothing>
  data class NetworkFailure(val message: String) : ApiResult<Nothing>
}

interface ShopOrderApi {
  @GET("products")
  fun getProducts(@Header("Authorization") authorization: String? = null): Call<ResponseBody>

  @GET("orders")
  fun getOrders(
    @Header("Authorization") authorization: String? = null,
    @Query("status") status: String? = null,
  ): Call<ResponseBody>

  @GET("orders/{id}")
  fun getOrder(
    @Path("id") id: String,
    @Header("Authorization") authorization: String? = null,
  ): Call<ResponseBody>
}

class ShopApiClient(
  mcpServer: InAppMcpServer,
) {
  private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
    .addInAppMcp(mcpServer)
    // Keeps the sample self-contained without external server dependencies.
    .addInterceptor(DefaultLocalApiInterceptor())
    .build()

  val retrofitApi: ShopOrderApi = Retrofit.Builder()
    .baseUrl("https://api.shopmcp.local/api/v1/")
    .client(okHttpClient)
    .build()
    .createWithInAppMcp(mcpServer)

  val ktorClient: HttpClient = HttpClient(CIO) {
    installInAppMcp(mcpServer)
  }

  suspend fun fetchProducts(token: String?): ApiResult<List<ProductDto>> =
    executeCall(
      callFactory = { retrofitApi.getProducts(authorization = bearer(token)) },
      parser = ::parseProducts,
    )

  suspend fun fetchOrders(token: String?): ApiResult<List<OrderDto>> =
    executeCall(
      callFactory = { retrofitApi.getOrders(authorization = bearer(token)) },
      parser = ::parseOrders,
    )

  suspend fun probeKtorOrders(): String = withContext(Dispatchers.IO) {
    runCatching {
      val response = ktorClient.get("https://api.shopmcp.local/api/v1/orders")
      "Ktor HTTP ${response.status.value}: ${response.bodyAsText()}"
    }.getOrElse { "Ktor Error: ${it.message}" }
  }

  private fun bearer(token: String?): String? =
    token?.takeIf { it.isNotBlank() }?.let { "Bearer $it" }

  private suspend fun <T> executeCall(
    callFactory: () -> Call<ResponseBody>,
    parser: (String) -> T,
  ): ApiResult<T> = withContext(Dispatchers.IO) {
    try {
      val response = callFactory().execute()
      val mocked = response.headers()[InAppMcp.HEADER_MOCKED] == "true"
      val rawBody = (response.body()?.string() ?: response.errorBody()?.string()).orEmpty()
      if (response.isSuccessful) {
        ApiResult.Success(parser(rawBody), mocked = mocked)
      } else {
        ApiResult.HttpError(
          code = response.code(),
          message = rawBody.ifBlank { response.message().ifBlank { "HTTP ${response.code()}" } },
          mocked = mocked,
        )
      }
    } catch (t: Throwable) {
      ApiResult.NetworkFailure(t.message ?: t::class.java.simpleName)
    }
  }

  private fun parseProducts(rawJson: String): List<ProductDto> {
    if (rawJson.isBlank()) return emptyList()
    val array = JSONArray(rawJson)
    return List(array.length()) { index ->
      val obj = array.getJSONObject(index)
      ProductDto(
        id = obj.optString("id"),
        title = obj.optString("title"),
        category = obj.optString("category"),
        priceKrw = obj.optInt("priceKrw"),
        vipPriceKrw = obj.optInt("vipPriceKrw"),
      )
    }
  }

  private fun parseOrders(rawJson: String): List<OrderDto> {
    if (rawJson.isBlank()) return emptyList()
    val array = JSONArray(rawJson)
    return List(array.length()) { index ->
      val obj = array.getJSONObject(index)
      OrderDto(
        orderId = obj.optString("orderId"),
        title = obj.optString("title"),
        status = obj.optString("status"),
        totalKrw = obj.optInt("totalKrw"),
        orderedAt = obj.optString("orderedAt"),
      )
    }
  }
}

private class DefaultLocalApiInterceptor : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val path = request.url.encodedPath
    val authHeader = request.header("Authorization")

    if (path == "/api/v1/orders" && authHeader.isNullOrBlank()) {
      return jsonResponse(request, 401, """{"error":"Unauthorized","message":"로그인이 필요합니다."}""")
    }

    val (code, body) = when (path) {
      "/api/v1/products" -> 200 to """
        [
          {"id":"p-1","title":"기계식 로우프로파일 키보드","category":"주변기기","priceKrw":189000,"vipPriceKrw":151200},
          {"id":"p-2","title":"USB-C 100W GaN 충전기","category":"액세서리","priceKrw":64000,"vipPriceKrw":51200},
          {"id":"p-3","title":"노이즈캔슬링 스튜디오 헤드셋","category":"오디오","priceKrw":329000,"vipPriceKrw":263200}
        ]
      """.trimIndent()
      "/api/v1/orders" -> 200 to """
        [
          {"orderId":"ORD-2026-8841","title":"기계식 로우프로파일 키보드","status":"배송 중","totalKrw":151200,"orderedAt":"2026-12-22 14:20"},
          {"orderId":"ORD-2026-8790","title":"USB-C 100W GaN 충전기","status":"배송 완료","totalKrw":51200,"orderedAt":"2026-12-19 09:05"}
        ]
      """.trimIndent()
      else -> 404 to """{"error":"Not Found","path":"$path"}"""
    }

    return jsonResponse(request, code, body)
  }

  private fun jsonResponse(request: Request, code: Int, body: String): Response =
    Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code in 200..299) "OK" else "Error")
      .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
      .build()
}
