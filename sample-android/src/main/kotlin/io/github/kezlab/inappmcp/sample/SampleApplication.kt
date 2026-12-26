package io.github.kezlab.inappmcp.sample

import android.app.Application
import android.content.Context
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
import io.github.kezlab.inappmcp.datastore.registerPreferencesDataStore
import io.github.kezlab.inappmcp.prefs.registerSharedPreferences
import io.github.kezlab.inappmcp.registerStateSnapshot
import io.github.kezlab.inappmcp.room.registerSqliteDatabase
import io.github.kezlab.inappmcp.sample.auth.AuthState
import io.github.kezlab.inappmcp.sample.auth.UserRole
import io.github.kezlab.inappmcp.sample.storage.SampleOrdersDbHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val Context.sampleSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "sample_settings",
)

private data class ShopAppSnapshot(
  val authState: AuthState,
  val featureFlags: Map<String, Boolean>,
  val route: AppRoute,
)

class SampleApplication : Application() {
  private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  lateinit var mcpServer: InAppMcpServer
    private set
  lateinit var container: AppContainer
    private set

  override fun onCreate() {
    super.onCreate()

    val ordersDb = SampleOrdersDbHelper(this)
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
    }

    container = AppContainer(
      mcpServer = mcpServer,
      ordersDb = ordersDb,
    )

    registerSampleDomainTools(flagsPrefs)

    mcpServer.registerSqliteDatabase(
      name = "orders-db",
      openHelper = ordersDb,
      onWrite = { container.refreshLocalOrderCount() },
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
      name = "shop_app_state",
      capture = {
        ShopAppSnapshot(
          authState = container.authSessionStore.state.value,
          featureFlags = container.featureFlagStore.flags.value.toMap(),
          route = container.currentRoute.value,
        )
      },
      restore = { saved ->
        container.authSessionStore.restore(saved.authState)
        container.featureFlagStore.restore(saved.featureFlags)
        container.navigateTo(saved.route, refresh = saved.route == AppRoute.ORDERS)
        container.refreshHud("restore(shop_app_state)")
      },
    )
  }

  private fun registerSampleDomainTools(flagsPrefs: android.content.SharedPreferences) {
    mcpServer.registerTool(
      name = "auth_auto_login",
      description = "Bypass the login screen and sign in immediately as a member, vip, or expired session.",
      schema = {
        string("role", description = "User role to inject: member, vip, or expired", required = true)
        string("name", description = "Optional display name override")
        string("navigateTo", description = "Optional route after login: home (default) or orders")
      },
    ) { args ->
      val roleArg = args.requireString("role").lowercase()
      val customName = args.string("name")
      val targetRoute = args.string("navigateTo")?.lowercase() ?: "home"

      when (roleArg) {
        "vip" -> {
          val user = container.authSessionStore.autoLogin(UserRole.VIP, customName)
          val route = if (targetRoute == "orders") AppRoute.ORDERS else AppRoute.HOME
          container.navigateTo(route, refresh = route == AppRoute.ORDERS)
          container.refreshHud("auth_auto_login(vip)")
          ToolResult.text("Signed in as VIP (${user.name}, ${user.email}) and navigated to ${route.name}.")
        }
        "member" -> {
          val user = container.authSessionStore.autoLogin(UserRole.MEMBER, customName)
          val route = if (targetRoute == "orders") AppRoute.ORDERS else AppRoute.HOME
          container.navigateTo(route, refresh = route == AppRoute.ORDERS)
          container.refreshHud("auth_auto_login(member)")
          ToolResult.text("Signed in as MEMBER (${user.name}, ${user.email}) and navigated to ${route.name}.")
        }
        "expired" -> {
          container.authSessionStore.expireSession("In-App MCP가 만료된 세션을 주입했습니다.")
          container.navigateTo(AppRoute.LOGIN)
          container.refreshHud("auth_auto_login(expired)")
          ToolResult.text("Injected expired session state and returned to LOGIN screen.")
        }
        else -> ToolResult.error("Unsupported role '$roleArg'. Use member, vip, or expired.")
      }
    }

    mcpServer.registerTool(
      name = "auth_logout",
      description = "Clear the current user session and return to the login screen.",
    ) {
      container.authSessionStore.logout()
      container.navigateTo(AppRoute.LOGIN)
      container.refreshHud("auth_logout()")
      ToolResult.text("Logged out and navigated to LOGIN.")
    }

    mcpServer.registerTool(
      name = "feature_flag_set",
      description = "Toggle a runtime feature flag inside the running Android app (e.g. vip_banner_v2, express_checkout).",
      schema = {
        string("key", description = "Feature flag key", required = true)
        boolean("enabled", description = "Target boolean value", required = true)
      },
    ) { args ->
      val key = args.requireString("key")
      val enabled = args.boolean("enabled") ?: return@registerTool ToolResult.error("Missing required boolean 'enabled'.")
      container.featureFlagStore.setFlag(key, enabled)
      container.refreshHud("feature_flag_set($key=$enabled)")
      ToolResult.text("Feature flag '$key' set to $enabled.")
    }

    mcpServer.registerTool(
      name = "app_navigate",
      description = "Navigate directly to a screen (login, home, orders) and optionally trigger a fresh API fetch.",
      schema = {
        string("route", description = "Target route: login, home, or orders", required = true)
        boolean("refresh", description = "When true and navigating to orders, triggers a fresh /api/v1/orders call")
      },
    ) { args ->
      val routeArg = args.requireString("route").uppercase()
      val refresh = args.boolean("refresh") ?: true
      val route = runCatching { AppRoute.valueOf(routeArg) }.getOrNull()
        ?: return@registerTool ToolResult.error("Unknown route '$routeArg'. Use login, home, or orders.")
      container.navigateTo(route, refresh = refresh)
      container.refreshHud("app_navigate(${route.name.lowercase()})")
      ToolResult.text("Navigated to ${route.name} (refresh=$refresh).")
    }

    mcpServer.registerTool(
      name = "app_get_state",
      description = "Inspect current internal app state: route, auth session, feature flags, orders UI state, local DB orders, active API mocks, and recent network logs.",
      readOnly = true,
    ) {
      val authMap = when (val auth = container.authSessionStore.state.value) {
        AuthState.LoggedOut -> mapOf("status" to "LOGGED_OUT")
        is AuthState.SessionExpired -> mapOf(
          "status" to "SESSION_EXPIRED",
          "reason" to auth.reason,
        )
        is AuthState.LoggedIn -> mapOf(
          "status" to "LOGGED_IN",
          "userId" to auth.user.id,
          "name" to auth.user.name,
          "email" to auth.user.email,
          "role" to auth.user.role.name,
        )
      }
      val ordersUiMap = when (val ui = container.ordersUiState.value) {
        OrdersUiState.Idle -> mapOf("type" to "IDLE")
        OrdersUiState.Loading -> mapOf("type" to "LOADING")
        is OrdersUiState.Empty -> mapOf("type" to "EMPTY", "mocked" to ui.mocked)
        is OrdersUiState.Success -> mapOf("type" to "SUCCESS", "count" to ui.orders.size, "mocked" to ui.mocked)
        is OrdersUiState.Error -> mapOf(
          "type" to "ERROR",
          "code" to (ui.code ?: -1),
          "message" to ui.message,
          "mocked" to ui.mocked,
        )
      }
      val activeMocks = mcpServer.activeMockRules().map { rule ->
        mapOf(
          "method" to rule.method,
          "path" to rule.path,
          "statusCode" to rule.statusCode,
          "delayMs" to rule.delayMs,
        )
      }
      val recentLogs = mcpServer.recentNetworkLogs(limit = 8).map { log ->
        mapOf(
          "method" to log.method,
          "path" to log.path,
          "statusCode" to log.statusCode,
          "durationMs" to log.durationMs,
          "mocked" to log.mocked,
          "responsePreview" to log.responsePreview,
        )
      }
      container.refreshHud("app_get_state()")
      ToolResult.json(
        mapOf(
          "instanceId" to mcpServer.instanceId,
          "pid" to mcpServer.pid,
          "mcpEnabled" to mcpServer.isEnabled,
          "route" to container.currentRoute.value.name,
          "auth" to authMap,
          "featureFlags" to container.featureFlagStore.flags.value,
          "ordersUiState" to ordersUiMap,
          "localOrderCount" to container.ordersDb.countOrders(),
          "onboardingDone" to flagsPrefs.getBoolean("onboarding_done", false),
          "activeMocks" to activeMocks,
          "recentNetworkLogs" to recentLogs,
        ),
      )
    }
  }
}
