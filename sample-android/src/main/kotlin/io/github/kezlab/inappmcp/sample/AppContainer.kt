package io.github.kezlab.inappmcp.sample

import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.sample.auth.AuthSessionStore
import io.github.kezlab.inappmcp.sample.flags.FeatureFlagStore
import io.github.kezlab.inappmcp.sample.network.OrderDto
import io.github.kezlab.inappmcp.sample.network.ShopApiClient
import io.github.kezlab.inappmcp.sample.storage.SampleOrdersDbHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AppRoute {
  LOGIN,
  HOME,
  ORDERS,
}

sealed interface OrdersUiState {
  data object Idle : OrdersUiState
  data object Loading : OrdersUiState
  data class Success(val orders: List<OrderDto>, val mocked: Boolean) : OrdersUiState
  data class Empty(val mocked: Boolean) : OrdersUiState
  data class Error(val code: Int?, val message: String, val mocked: Boolean) : OrdersUiState
}

data class DebugHudState(
  val mcpEnabled: Boolean = false,
  val endpoint: String = "",
  val activeMocksSummary: List<String> = emptyList(),
  val lastToolCall: String? = null,
)

class AppContainer(
  val mcpServer: InAppMcpServer,
  val ordersDb: SampleOrdersDbHelper,
) {
  val authSessionStore = AuthSessionStore()
  val featureFlagStore = FeatureFlagStore()
  val apiClient = ShopApiClient(mcpServer = mcpServer)

  private val _currentRoute = MutableStateFlow(AppRoute.LOGIN)
  val currentRoute: StateFlow<AppRoute> = _currentRoute.asStateFlow()

  private val _ordersRefreshTick = MutableStateFlow(0L)
  val ordersRefreshTick: StateFlow<Long> = _ordersRefreshTick.asStateFlow()

  private val _ordersUiState = MutableStateFlow<OrdersUiState>(OrdersUiState.Idle)
  val ordersUiState: StateFlow<OrdersUiState> = _ordersUiState.asStateFlow()

  private val _localOrderCount = MutableStateFlow(ordersDb.countOrders())
  val localOrderCount: StateFlow<Int> = _localOrderCount.asStateFlow()

  private val _hudState = MutableStateFlow(
    DebugHudState(
      mcpEnabled = mcpServer.isEnabled,
      endpoint = if (mcpServer.isEnabled) "127.0.0.1:${mcpServer.port}/mcp" else "",
    ),
  )
  val hudState: StateFlow<DebugHudState> = _hudState.asStateFlow()

  fun navigateTo(route: AppRoute, refresh: Boolean = false) {
    _currentRoute.value = route
    if (route == AppRoute.ORDERS && refresh) {
      _ordersRefreshTick.update { it + 1 }
    }
  }

  fun triggerOrdersRefresh() {
    _ordersRefreshTick.update { it + 1 }
  }

  fun updateOrdersUiState(state: OrdersUiState) {
    _ordersUiState.value = state
  }

  fun refreshLocalOrderCount() {
    _localOrderCount.value = ordersDb.countOrders()
  }

  fun refreshHud(lastToolCall: String? = null) {
    if (!mcpServer.isEnabled) return
    val mocksSummary = mcpServer.activeMockRules().map { "${it.path}->${it.statusCode}" }
    _hudState.update { current ->
      current.copy(
        mcpEnabled = true,
        endpoint = "127.0.0.1:${mcpServer.port}/mcp",
        activeMocksSummary = mocksSummary,
        lastToolCall = lastToolCall ?: current.lastToolCall,
      )
    }
  }
}
