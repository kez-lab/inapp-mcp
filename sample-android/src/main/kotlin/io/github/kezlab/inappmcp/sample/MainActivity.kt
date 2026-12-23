package io.github.kezlab.inappmcp.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val app = application as SampleApplication

    setContent {
      MaterialTheme {
        val role by app.currentRole.collectAsState()
        val orderCount by app.localOrderCount.collectAsState()
        val scope = rememberCoroutineScope()
        var responseText by remember { mutableStateOf("Tap a button after setting a mock via MCP or /actions.") }

        Scaffold { padding ->
          Column(
            modifier = Modifier
              .fillMaxSize()
              .padding(padding)
              .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
          ) {
            Text(
              text = "InAppMcp Library Sample",
              style = MaterialTheme.typography.headlineSmall,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text("MCP Enabled: ${app.mcpServer.isEnabled}")
                Text("MCP: http://127.0.0.1:${app.mcpServer.port}/mcp (COMPACT)")
                Text("CLI: http://127.0.0.1:${app.mcpServer.port}/actions")
                Text("Auth Role: $role | Local DB Orders: $orderCount")
              }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              Button(
                onClick = {
                  scope.launch {
                    responseText = withContext(Dispatchers.IO) {
                      runCatching {
                        val res = app.orderApi.getOrders().execute()
                        val body = res.body()?.string() ?: res.errorBody()?.string().orEmpty()
                        "Retrofit HTTP ${res.code()}: $body"
                      }.getOrElse { "Retrofit Error: ${it.message}" }
                    }
                  }
                },
              ) {
                Text("Fetch (Retrofit)")
              }
              Button(
                onClick = {
                  scope.launch {
                    responseText = withContext(Dispatchers.IO) {
                      runCatching {
                        val res = app.ktorClient.get("https://api.example.invalid/api/v1/orders")
                        "Ktor HTTP ${res.status.value}: ${res.bodyAsText()}"
                      }.getOrElse { "Ktor Error: ${it.message}" }
                    }
                  }
                },
              ) {
                Text("Fetch (Ktor)")
              }
            }
            Card(modifier = Modifier.fillMaxWidth()) {
              Text(
                text = responseText,
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
              )
            }
          }
        }
      }
    }
  }
}
