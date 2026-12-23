package io.github.kezlab.inappmcp.sample

import android.app.Application
import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.ToolResult
import io.github.kezlab.inappmcp.ktor.installInAppMcp
import io.github.kezlab.inappmcp.okhttp.addInAppMcp
import io.github.kezlab.inappmcp.retrofit.createWithInAppMcp
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

interface SampleOrderApi {
  @GET("orders")
  fun getOrders(@Query("status") status: String? = null): Call<ResponseBody>

  @GET("orders/{id}")
  fun getOrder(@Path("id") id: String): Call<ResponseBody>
}

class SampleApplication : Application() {
  val currentRole = MutableStateFlow("LOGGED_OUT")

  lateinit var mcpServer: InAppMcpServer
    private set
  lateinit var orderApi: SampleOrderApi
    private set
  lateinit var ktorClient: HttpClient
    private set

  override fun onCreate() {
    super.onCreate()

    // Compiles identically in debug & release. In release, no-op artifacts strip server & sockets completely.
    mcpServer = InAppMcp.start(port = 8787) {
      serverName = "inapp-mcp-sample-android"
      tool(
        name = "auth_auto_login",
        description = "Sign in immediately as member or vip.",
        schema = {
          string("role", description = "member or vip", required = true)
        },
      ) { args ->
        val role = args.requireString("role").uppercase()
        currentRole.value = role
        ToolResult.text("Signed in as $role")
      }
      tool(
        name = "app_get_state",
        description = "Return current auth role and MCP status.",
        readOnly = true,
      ) {
        ToolResult.json(
          mapOf(
            "role" to currentRole.value,
            "mcpEnabled" to mcpServer.isEnabled,
            "pid" to mcpServer.pid,
          ),
        )
      }
    }

    val okHttp = OkHttpClient.Builder()
      .addInAppMcp(mcpServer)
      .build()

    val retrofit = Retrofit.Builder()
      .baseUrl("https://api.example.invalid/api/v1/")
      .client(okHttp)
      .build()

    orderApi = retrofit.createWithInAppMcp<SampleOrderApi>(mcpServer)

    ktorClient = HttpClient(CIO) {
      installInAppMcp(mcpServer)
    }
  }
}
