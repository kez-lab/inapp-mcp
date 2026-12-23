package io.github.kezlab.inappmcp.ktor

import io.github.kezlab.inappmcp.InAppMcpServer
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.api.createClientPlugin

class McpKtorConfig {
  var server: InAppMcpServer? = null
  var maxPreviewChars: Int = 240
}

/**
 * Release no-op drop-in replacement for `:inapp-mcp-ktor`.
 */
val McpKtorPlugin = createClientPlugin("InAppMcp", ::McpKtorConfig) {
  // Intentionally empty in release builds.
}

@Suppress("UNUSED_PARAMETER")
fun HttpClientConfig<*>.installInAppMcp(
  server: InAppMcpServer,
  maxPreviewChars: Int = 240,
) = Unit
