package io.github.kezlab.inappmcp.sample

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.ToolExposureMode
import io.github.kezlab.inappmcp.ToolResult
import io.github.kezlab.inappmcp.registerStateSnapshot
import io.github.kezlab.inappmcp.datastore.registerPreferencesDataStore
import io.github.kezlab.inappmcp.ktor.installInAppMcp
import io.github.kezlab.inappmcp.okhttp.addInAppMcp
import io.github.kezlab.inappmcp.prefs.registerSharedPreferences
import io.github.kezlab.inappmcp.retrofit.createWithInAppMcp
import io.github.kezlab.inappmcp.room.registerSqliteDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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

class SampleOrdersDbHelper(context: Context) : SQLiteOpenHelper(context, "sample_orders.db", null, 1) {
  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE orders (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        code TEXT NOT NULL,
        status TEXT NOT NULL,
        total_krw INTEGER NOT NULL
      )
      """.trimIndent(),
    )
    db.execSQL("INSERT INTO orders (code, status, total_krw) VALUES ('ORD-1001', 'PAID', 39000)")
    db.execSQL("INSERT INTO orders (code, status, total_krw) VALUES ('ORD-1002', 'SHIPPING', 72000)")
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

  fun countOrders(): Int {
    readableDatabase.rawQuery("SELECT COUNT(*) FROM orders", null).use { c ->
      return if (c.moveToFirst()) c.getInt(0) else 0
    }
  }
}

private val Context.sampleSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "sample_settings",
)

class SampleApplication : Application() {
  private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  val currentRole = MutableStateFlow("LOGGED_OUT")
  val localOrderCount = MutableStateFlow(0)

  lateinit var mcpServer: InAppMcpServer
    private set
  lateinit var orderApi: SampleOrderApi
    private set
  lateinit var ktorClient: HttpClient
    private set
  lateinit var ordersDb: SampleOrdersDbHelper
    private set

  override fun onCreate() {
    super.onCreate()

    ordersDb = SampleOrdersDbHelper(this)
    localOrderCount.value = ordersDb.countOrders()

    val flagsPrefs = getSharedPreferences("app_flags", Context.MODE_PRIVATE)
    if (!flagsPrefs.contains("onboarding_done")) {
      flagsPrefs.edit()
        .putBoolean("onboarding_done", false)
        .putBoolean("feature_checkout_v2", false)
        .putString("access_token", "demo-secret-token-should-be-redacted")
        .apply()
    }

    // Compiles identically in debug & release. In release, no-op artifacts strip server & sockets completely.
    mcpServer = InAppMcp.start(port = 8787) {
      serverName = "inapp-mcp-sample-android"
      toolExposureMode = ToolExposureMode.COMPACT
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
        description = "Return current auth role, local order count, flags, and MCP status.",
        readOnly = true,
      ) {
        ToolResult.json(
          mapOf(
            "role" to currentRole.value,
            "localOrderCount" to ordersDb.countOrders(),
            "onboardingDone" to flagsPrefs.getBoolean("onboarding_done", false),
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

    mcpServer.registerSqliteDatabase(
      name = "orders-db",
      openHelper = ordersDb,
      onWrite = { localOrderCount.value = ordersDb.countOrders() },
    ) {
      allowWrite = true
      maxRows = 50
    }

    mcpServer.registerSharedPreferences(
      name = "app_flags",
      preferences = flagsPrefs,
    )

    appScope.launch {
      sampleSettingsDataStore.edit { prefs ->
        val themeKey = stringPreferencesKey("theme")
        val darkModeKey = booleanPreferencesKey("dark_mode")
        val tokenKey = stringPreferencesKey("refresh_token")
        if (!prefs.contains(themeKey)) {
          prefs[themeKey] = "system"
          prefs[darkModeKey] = false
          prefs[tokenKey] = "demo-refresh-token-should-be-redacted"
        }
      }
    }

    mcpServer.registerPreferencesDataStore(
      name = "sample_settings",
      dataStore = sampleSettingsDataStore,
    )

    mcpServer.registerStateSnapshot(
      name = "auth_role",
      capture = { currentRole.value },
      restore = { saved -> currentRole.value = saved },
    )
  }
}
