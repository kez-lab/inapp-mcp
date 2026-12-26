package io.github.kezlab.inappmcp.sample.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.kezlab.inappmcp.sample.AppContainer
import io.github.kezlab.inappmcp.sample.AppRoute
import io.github.kezlab.inappmcp.sample.OrdersUiState
import io.github.kezlab.inappmcp.sample.auth.AuthUser
import io.github.kezlab.inappmcp.sample.network.ApiResult
import io.github.kezlab.inappmcp.sample.ui.theme.BrandIndigo
import io.github.kezlab.inappmcp.sample.ui.theme.BrandIndigoSoft
import io.github.kezlab.inappmcp.sample.ui.theme.CrimsonBg
import io.github.kezlab.inappmcp.sample.ui.theme.CrimsonError
import io.github.kezlab.inappmcp.sample.ui.theme.EmeraldBg
import io.github.kezlab.inappmcp.sample.ui.theme.EmeraldOk
import io.github.kezlab.inappmcp.sample.ui.theme.InkSecondary
import io.github.kezlab.inappmcp.sample.ui.theme.VipGold
import io.github.kezlab.inappmcp.sample.ui.theme.VipGoldBg
import java.text.NumberFormat
import java.util.Locale

@Composable
fun OrderScreen(
  user: AuthUser,
  container: AppContainer,
  onBack: () -> Unit,
) {
  val uiState by container.ordersUiState.collectAsState()
  val externalRefreshTick by container.ordersRefreshTick.collectAsState()
  var localReloadTick by remember { mutableIntStateOf(0) }
  val formatter = remember { NumberFormat.getNumberInstance(Locale.KOREA) }

  LaunchedEffect(user.token, externalRefreshTick, localReloadTick) {
    container.updateOrdersUiState(OrdersUiState.Loading)
    when (val result = container.apiClient.fetchOrders(user.token)) {
      is ApiResult.Success -> {
        if (result.data.isEmpty()) {
          container.updateOrdersUiState(OrdersUiState.Empty(mocked = result.mocked))
        } else {
          container.updateOrdersUiState(OrdersUiState.Success(result.data, mocked = result.mocked))
        }
      }
      is ApiResult.HttpError -> {
        if (result.code == 401) {
          container.updateOrdersUiState(OrdersUiState.Error(401, result.message, result.mocked))
          container.authSessionStore.expireSession("주문 API가 401 Unauthorized를 반환했습니다.")
          container.navigateTo(AppRoute.LOGIN)
        } else {
          container.updateOrdersUiState(OrdersUiState.Error(result.code, result.message, result.mocked))
        }
      }
      is ApiResult.NetworkFailure -> {
        container.updateOrdersUiState(OrdersUiState.Error(null, result.message, mocked = false))
      }
    }
    container.refreshHud()
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .testTag("order_screen"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("orders_back_button")) {
          Icon(imageVector = Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "뒤로")
        }
        Text(
          text = "주문 내역",
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.Bold,
        )
      }
      IconButton(
        onClick = { localReloadTick++ },
        modifier = Modifier.testTag("orders_refresh_button"),
      ) {
        Icon(imageVector = Icons.Outlined.Refresh, contentDescription = "새로고침")
      }
    }

    when (val state = uiState) {
      OrdersUiState.Idle,
      OrdersUiState.Loading -> {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .testTag("orders_loading_view"),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
          ) {
            CircularProgressIndicator(color = BrandIndigo)
            Text(
              text = "주문 내역을 불러오는 중...",
              style = MaterialTheme.typography.bodyMedium,
              color = InkSecondary,
            )
          }
        }
      }

      is OrdersUiState.Empty -> {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("orders_empty_view"),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(
              imageVector = Icons.Outlined.Inbox,
              contentDescription = null,
              tint = InkSecondary,
            )
            Text(
              text = "주문 내역이 없습니다",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
            )
            Text(
              text = if (state.mocked) "MCP API Mock으로 주입된 빈 응답입니다." else "첫 주문을 진행해 보세요.",
              style = MaterialTheme.typography.bodySmall,
              color = InkSecondary,
            )
          }
        }
      }

      is OrdersUiState.Error -> {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("orders_error_view"),
          contentAlignment = Alignment.Center,
        ) {
          Card(
            colors = CardDefaults.cardColors(containerColor = CrimsonBg),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(22.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = CrimsonError,
              )
              Text(
                text = if (state.code != null) "HTTP ${state.code} 오류가 발생했습니다" else "네트워크 오류",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = CrimsonError,
                modifier = Modifier.testTag("orders_error_title"),
              )
              Text(
                text = state.message,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = CrimsonError,
                modifier = Modifier.testTag("orders_error_message"),
              )
              if (state.mocked) {
                Text(
                  text = "MOCKED BY IN-APP MCP",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = VipGold,
                  modifier = Modifier
                    .background(VipGoldBg, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                )
              }
              Spacer(modifier = Modifier.height(4.dp))
              Button(
                onClick = { localReloadTick++ },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.testTag("orders_retry_button"),
              ) {
                Text("다시 시도", fontWeight = FontWeight.SemiBold)
              }
            }
          }
        }
      }

      is OrdersUiState.Success -> {
        LazyColumn(
          modifier = Modifier
            .fillMaxSize()
            .testTag("orders_list"),
          contentPadding = PaddingValues(20.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          if (state.mocked) {
            item {
              Text(
                text = "MOCK 응답 표시 중 (${state.orders.size}건)",
                color = VipGold,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                  .background(VipGoldBg, RoundedCornerShape(8.dp))
                  .padding(horizontal = 10.dp, vertical = 5.dp),
              )
            }
          }
          items(state.orders, key = { it.orderId }) { order ->
            Card(
              shape = RoundedCornerShape(14.dp),
              elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = order.orderId,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = InkSecondary,
                  )
                  Text(
                    text = order.status,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (order.status.contains("완료")) EmeraldOk else BrandIndigo,
                    modifier = Modifier
                      .background(
                        if (order.status.contains("완료")) EmeraldBg else BrandIndigoSoft,
                        RoundedCornerShape(6.dp),
                      )
                      .padding(horizontal = 8.dp, vertical = 3.dp),
                  )
                }
                Text(
                  text = order.title,
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                )
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Text(
                    text = "${formatter.format(order.totalKrw)}원",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                  )
                  Text(
                    text = order.orderedAt,
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary,
                  )
                }
              }
            }
          }
        }
      }
    }
  }
}
