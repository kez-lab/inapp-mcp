package io.github.kezlab.inappmcp.sample

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import io.github.kezlab.inappmcp.sample.auth.AuthState
import io.github.kezlab.inappmcp.sample.ui.DebugHudBar
import io.github.kezlab.inappmcp.sample.ui.HomeScreen
import io.github.kezlab.inappmcp.sample.ui.LoginScreen
import io.github.kezlab.inappmcp.sample.ui.OrderScreen
import io.github.kezlab.inappmcp.sample.ui.theme.ShopMcpSampleTheme

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val container = (application as SampleApplication).container

    if (container.mcpServer.isEnabled) {
      enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
      )
    } else {
      enableEdgeToEdge()
    }

    setContent {
      ShopMcpSampleTheme {
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = MaterialTheme.colorScheme.background,
        ) {
          ShopMcpAppRoot(container = container)
        }
      }
    }
  }
}

@Composable
private fun ShopMcpAppRoot(container: AppContainer) {
  val authState by container.authSessionStore.state.collectAsState()
  val route by container.currentRoute.collectAsState()
  val flags by container.featureFlagStore.flags.collectAsState()
  val localOrderCount by container.localOrderCount.collectAsState()
  val hudState by container.hudState.collectAsState()

  Column(
    modifier = Modifier
      .fillMaxSize()
      .navigationBarsPadding(),
  ) {
    if (hudState.mcpEnabled) {
      DebugHudBar(hudState = hudState)
    }

    val contentModifier = if (hudState.mcpEnabled) {
      Modifier.weight(1f)
    } else {
      Modifier.weight(1f).statusBarsPadding()
    }

    Surface(
      modifier = contentModifier,
      color = MaterialTheme.colorScheme.background,
    ) {
      val loggedInUser = (authState as? AuthState.LoggedIn)?.user
      when {
        loggedInUser == null || route == AppRoute.LOGIN -> {
          LoginScreen(
            authState = authState,
            onLogin = { email, password ->
              container.authSessionStore.login(email, password).onSuccess {
                container.navigateTo(AppRoute.HOME)
              }
            },
          )
        }
        route == AppRoute.ORDERS -> {
          OrderScreen(
            user = loggedInUser,
            container = container,
            onBack = { container.navigateTo(AppRoute.HOME) },
          )
        }
        else -> {
          HomeScreen(
            user = loggedInUser,
            featureFlags = flags,
            localOrderCount = localOrderCount,
            apiClient = container.apiClient,
            onOpenOrders = { container.navigateTo(AppRoute.ORDERS, refresh = true) },
            onLogout = {
              container.authSessionStore.logout()
              container.navigateTo(AppRoute.LOGIN)
            },
            onProductsLoaded = { container.refreshHud() },
          )
        }
      }
    }
  }
}
