package io.github.kezlab.inappmcp.sample.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.kezlab.inappmcp.sample.auth.AuthUser
import io.github.kezlab.inappmcp.sample.auth.UserRole
import io.github.kezlab.inappmcp.sample.flags.FeatureFlags
import io.github.kezlab.inappmcp.sample.network.ApiResult
import io.github.kezlab.inappmcp.sample.network.ProductDto
import io.github.kezlab.inappmcp.sample.network.ShopApiClient
import io.github.kezlab.inappmcp.sample.ui.theme.BrandIndigo
import io.github.kezlab.inappmcp.sample.ui.theme.BrandIndigoSoft
import io.github.kezlab.inappmcp.sample.ui.theme.EmeraldBg
import io.github.kezlab.inappmcp.sample.ui.theme.EmeraldOk
import io.github.kezlab.inappmcp.sample.ui.theme.InkSecondary
import io.github.kezlab.inappmcp.sample.ui.theme.VipGold
import io.github.kezlab.inappmcp.sample.ui.theme.VipGoldBg
import java.text.NumberFormat
import java.util.Locale

@Composable
fun HomeScreen(
  user: AuthUser,
  featureFlags: Map<String, Boolean>,
  localOrderCount: Int,
  apiClient: ShopApiClient,
  onOpenOrders: () -> Unit,
  onLogout: () -> Unit,
  onProductsLoaded: () -> Unit,
) {
  var products by remember { mutableStateOf<List<ProductDto>>(emptyList()) }

  LaunchedEffect(user.token) {
    when (val result = apiClient.fetchProducts(user.token)) {
      is ApiResult.Success -> products = result.data
      else -> products = emptyList()
    }
    onProductsLoaded()
  }

  val showVipBannerV2 = user.role == UserRole.VIP && featureFlags[FeatureFlags.VIP_BANNER_V2] == true
  val expressCheckout = featureFlags[FeatureFlags.EXPRESS_CHECKOUT] == true
  val formatter = remember { NumberFormat.getNumberInstance(Locale.KOREA) }

  LazyColumn(
    modifier = Modifier
      .fillMaxSize()
      .testTag("home_screen"),
    contentPadding = PaddingValues(20.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = user.name,
              style = MaterialTheme.typography.titleLarge,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.testTag("home_user_name"),
            )
            val isVip = user.role == UserRole.VIP
            Text(
              text = if (isVip) "VIP" else "MEMBER",
              color = if (isVip) VipGold else BrandIndigo,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              modifier = Modifier
                .background(
                  color = if (isVip) VipGoldBg else BrandIndigoSoft,
                  shape = RoundedCornerShape(6.dp),
                )
                .padding(horizontal = 8.dp, vertical = 3.dp)
                .testTag("home_role_badge"),
            )
          }
          Text(
            text = "${user.email}  ·  로컬 DB 주문 ${localOrderCount}건",
            style = MaterialTheme.typography.bodySmall,
            color = InkSecondary,
            modifier = Modifier.testTag("home_local_db_summary"),
          )
        }
        IconButton(
          onClick = onLogout,
          modifier = Modifier.testTag("logout_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Outlined.Logout,
            contentDescription = "로그아웃",
          )
        }
      }
    }

    if (showVipBannerV2) {
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = VipGoldBg),
          shape = RoundedCornerShape(14.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("vip_banner_v2"),
        ) {
          Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Outlined.WorkspacePremium,
              contentDescription = null,
              tint = VipGold,
            )
            Column {
              Text(
                text = "VIP 전용 추가 20% 혜택 활성화됨",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = VipGold,
              )
              Text(
                text = "Feature Flag (vip_banner_v2 = true) 적용 상태입니다.",
                style = MaterialTheme.typography.bodySmall,
                color = VipGold,
              )
            }
          }
        }
      }
    }

    if (expressCheckout) {
      item {
        Text(
          text = "원클릭 익스프레스 결제 플래그 ON",
          color = EmeraldOk,
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier
            .background(EmeraldBg, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("express_checkout_badge"),
        )
      }
    }

    item {
      Button(
        onClick = onOpenOrders,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
          .fillMaxWidth()
          .height(50.dp)
          .testTag("open_orders_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Outlined.ReceiptLong,
          contentDescription = null,
          modifier = Modifier.padding(end = 8.dp),
        )
        Text("주문 내역 보기", fontWeight = FontWeight.SemiBold)
      }
    }

    item {
      Spacer(modifier = Modifier.height(4.dp))
      Text(
        text = "추천 상품",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
      )
    }

    items(products, key = { it.id }) { product ->
      Card(
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = product.category,
            style = MaterialTheme.typography.labelSmall,
            color = BrandIndigo,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = product.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
          )
          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            if (user.role == UserRole.VIP) {
              Text(
                text = "${formatter.format(product.vipPriceKrw)}원",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = VipGold,
              )
              Text(
                text = "${formatter.format(product.priceKrw)}원",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary,
                textDecoration = TextDecoration.LineThrough,
              )
            } else {
              Text(
                text = "${formatter.format(product.priceKrw)}원",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }
      }
    }
  }
}
