package io.github.kezlab.inappmcp.ktor

import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.NetworkLogEntry
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.HttpClientCall
import io.ktor.client.call.save
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpResponseData
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.delay
import java.nio.charset.StandardCharsets

class McpKtorConfig {
  var server: InAppMcpServer? = null
  var maxPreviewChars: Int = 240
}

/**
 * Ktor Client plugin that evaluates runtime MCP mock rules via `Send` hook
 * and records real + mocked responses into [InAppMcpServer]'s log buffer.
 */
@OptIn(InternalAPI::class)
val McpKtorPlugin = createClientPlugin("InAppMcp", ::McpKtorConfig) {
  val mcpServer = pluginConfig.server
  val maxPreview = pluginConfig.maxPreviewChars

  on(Send) { request ->
    if (mcpServer == null || !mcpServer.isEnabled) {
      return@on proceed(request)
    }

    val method = request.method.value
    val url = request.url.buildString()
    val path = request.url.encodedPath
    val startNs = System.nanoTime()

    val matched = mcpServer.matchMockRule(method = method, path = path)
    if (matched != null) {
      if (matched.delayMs > 0L) {
        delay(matched.delayMs)
      }
      val requestData = request.build()
      val responseHeaders = Headers.build {
        append(HttpHeaders.ContentType, matched.contentType)
        append(InAppMcp.HEADER_MOCKED, "true")
        matched.headers.forEach { (k, v) -> append(k, v) }
      }
      val responseData = HttpResponseData(
        statusCode = HttpStatusCode.fromValue(matched.statusCode),
        requestTime = GMTDate(),
        headers = responseHeaders,
        version = HttpProtocolVersion.HTTP_1_1,
        body = ByteReadChannel(matched.body.toByteArray(StandardCharsets.UTF_8)),
        callContext = requestData.executionContext,
      )
      val syntheticCall = HttpClientCall(client, requestData, responseData)
      val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
      mcpServer.recordNetworkLog(
        NetworkLogEntry(
          method = method,
          url = url,
          path = path,
          statusCode = matched.statusCode,
          durationMs = elapsedMs,
          mocked = true,
          responsePreview = matched.body.take(maxPreview),
        ),
      )
      return@on syntheticCall
    }

    val call = proceed(request)
    val saved = call.save()
    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
    val preview = runCatching {
      saved.response.bodyAsText().take(maxPreview)
    }.getOrDefault("")
    mcpServer.recordNetworkLog(
      NetworkLogEntry(
        method = method,
        url = url,
        path = path,
        statusCode = saved.response.status.value,
        durationMs = elapsedMs,
        mocked = saved.response.headers[InAppMcp.HEADER_MOCKED] == "true",
        responsePreview = preview,
      ),
    )
    saved
  }
}

fun HttpClientConfig<*>.installInAppMcp(
  server: InAppMcpServer,
  maxPreviewChars: Int = 240,
) {
  install(McpKtorPlugin) {
    this.server = server
    this.maxPreviewChars = maxPreviewChars
  }
}
