package io.github.kezlab.inappmcp.ktor

import io.github.kezlab.inappmcp.ApiMockRule
import io.github.kezlab.inappmcp.HeldMockHandle
import io.github.kezlab.inappmcp.HoldOutcome
import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.MockDispatch
import io.github.kezlab.inappmcp.MockHoldSupport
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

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

    val buildMockCall: suspend (ApiMockRule) -> HttpClientCall = { rule ->
      if (rule.delayMs > 0L) {
        delay(rule.delayMs)
      }
      val requestData = request.build()
      val responseHeaders = Headers.build {
        append(HttpHeaders.ContentType, rule.contentType)
        append(InAppMcp.HEADER_MOCKED, "true")
        rule.headers.forEach { (k, v) -> append(k, v) }
      }
      val responseData = HttpResponseData(
        statusCode = HttpStatusCode.fromValue(rule.statusCode),
        requestTime = GMTDate(),
        headers = responseHeaders,
        version = HttpProtocolVersion.HTTP_1_1,
        body = ByteReadChannel(rule.body.toByteArray(StandardCharsets.UTF_8)),
        callContext = requestData.executionContext,
      )
      val syntheticCall = HttpClientCall(client, requestData, responseData)
      val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
      mcpServer.recordNetworkLog(
        NetworkLogEntry(
          method = method,
          url = url,
          path = path,
          statusCode = rule.statusCode,
          durationMs = elapsedMs,
          mocked = true,
          responsePreview = rule.body.take(maxPreview),
        ),
      )
      syntheticCall
    }

    val dispatch = when (mcpServer) {
      is MockHoldSupport -> mcpServer.dispatchMockRule(method = method, path = path)
      else -> mcpServer.matchMockRule(method = method, path = path)
        ?.let { MockDispatch.Immediate(it) }
        ?: MockDispatch.NoMatch
    }

    when (dispatch) {
      MockDispatch.NoMatch -> Unit
      is MockDispatch.Rejected -> throw IOException("InAppMcp mock rejected: ${dispatch.reason}")
      is MockDispatch.Immediate -> return@on buildMockCall(dispatch.rule)
      is MockDispatch.Held -> {
        val outcome = awaitHeld(dispatch.handle)
        return@on when (outcome) {
          is HoldOutcome.Released -> buildMockCall(outcome.rule)
          is HoldOutcome.TimedOut -> throw IOException(
            "InAppMcp hold '${outcome.holdId}' timed out after ${outcome.timeoutMs} ms",
          )
          is HoldOutcome.Cancelled -> throw IOException(
            "InAppMcp hold '${outcome.holdId}' was cancelled (${outcome.reason})",
          )
        }
      }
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

private suspend fun awaitHeld(handle: HeldMockHandle): HoldOutcome =
  suspendCancellableCoroutine { continuation ->
    val completed = AtomicBoolean(false)
    var timeoutJob: Job? = null
    val stopObserving = handle.observe { outcome ->
      if (completed.compareAndSet(false, true)) {
        timeoutJob?.cancel()
        if (continuation.isActive) {
          runCatching { continuation.resume(outcome) }
        }
      }
    }
    if (!completed.get()) {
      val job = CoroutineScope(continuation.context).launch {
        while (true) {
          val remaining = handle.remainingMillis()
          if (remaining <= 0L) {
            handle.expireIfDue()
            break
          }
          delay(remaining)
        }
      }
      timeoutJob = job
      if (completed.get()) {
        job.cancel()
      }
    }
    continuation.invokeOnCancellation {
      timeoutJob?.cancel()
      stopObserving()
      if (completed.compareAndSet(false, true)) {
        handle.cancel()
      }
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
