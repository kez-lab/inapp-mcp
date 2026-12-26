package io.github.kezlab.inappmcp.sample.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val ShopColorScheme = lightColorScheme(
  primary = BrandIndigo,
  onPrimary = CardSurface,
  primaryContainer = BrandIndigoSoft,
  onPrimaryContainer = BrandIndigo,
  background = SurfaceCanvas,
  onBackground = InkPrimary,
  surface = CardSurface,
  onSurface = InkPrimary,
  onSurfaceVariant = InkSecondary,
  error = CrimsonError,
  errorContainer = CrimsonBg,
  onErrorContainer = CrimsonError,
)

@Composable
fun ShopMcpSampleTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = ShopColorScheme,
    typography = Typography,
    content = content,
  )
}
