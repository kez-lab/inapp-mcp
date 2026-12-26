package io.github.kezlab.inappmcp.sample.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kezlab.inappmcp.sample.DebugHudState
import io.github.kezlab.inappmcp.sample.ui.theme.HudAccent
import io.github.kezlab.inappmcp.sample.ui.theme.HudBg
import io.github.kezlab.inappmcp.sample.ui.theme.HudWarn

@Composable
fun DebugHudBar(hudState: DebugHudState) {
  if (!hudState.mcpEnabled) return

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(HudBg)
      .statusBarsPadding()
      .padding(horizontal = 14.dp, vertical = 8.dp)
      .testTag("debug_mcp_hud"),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = "IN-APP MCP",
          color = HudBg,
          fontSize = 10.sp,
          fontWeight = FontWeight.Bold,
          fontFamily = FontFamily.Monospace,
          modifier = Modifier
            .background(HudAccent, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        )
        Text(
          text = hudState.endpoint,
          color = Color(0xFFE2E8F0),
          fontSize = 11.sp,
          fontFamily = FontFamily.Monospace,
        )
      }
      if (hudState.activeMocksSummary.isNotEmpty()) {
        Text(
          text = "MOCK ${hudState.activeMocksSummary.size}",
          color = HudBg,
          fontSize = 10.sp,
          fontWeight = FontWeight.Bold,
          fontFamily = FontFamily.Monospace,
          modifier = Modifier
            .background(HudWarn, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        )
      }
    }

    val detailLine = buildString {
      hudState.lastToolCall?.let { append("last: $it") }
      if (hudState.activeMocksSummary.isNotEmpty()) {
        if (isNotEmpty()) append("  |  ")
        append(hudState.activeMocksSummary.joinToString(", "))
      }
    }
    if (detailLine.isNotEmpty()) {
      Text(
        text = detailLine,
        color = Color(0xFF94A3B8),
        fontSize = 11.sp,
        fontFamily = FontFamily.Monospace,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}
