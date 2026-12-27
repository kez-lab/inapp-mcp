package io.github.kezlab.taps.counter

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import io.github.kezlab.taps.history.TapHistory

internal class CounterModel : ViewModel() {
  var taps by mutableLongStateOf(0)
    private set

  fun tap() { taps++ }
}

class CounterActivity : ComponentActivity() {
  private val model by viewModels<CounterModel>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val history = TapHistory(this)
    setContent {
      val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(primary = Color(0xFF3730A3))
      MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize()) {
          Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            var total by remember { mutableLongStateOf(history.total) }
            Text("Taps this session", style = MaterialTheme.typography.titleLarge)
            Text(model.taps.toString(), style = MaterialTheme.typography.displayLarge, color = colors.primary)
            Text("All sessions · $total", color = colors.onSurfaceVariant)
            Button(
              onClick = {
                model.tap()
                history.recordTap()
                total = history.total
              },
              modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(min = 52.dp),
            ) { Text("Add a tap") }
            TextButton(onClick = { finish() }) { Text("End session") }
          }
        }
      }
    }
  }
}
