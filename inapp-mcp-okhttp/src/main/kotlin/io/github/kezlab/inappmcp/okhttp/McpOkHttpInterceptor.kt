package io.github.kezlab.inappmcp.okhttp

import io.github.kezlab.inappmcp.ApiMockRule
import io.github.kezlab.inappmcp.HoldOutcome
import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.MockDispatch
import io.github.kezlab.inappmcp.MockHoldSupport
import io.github.kezlab.inappmcp.NetworkLogEntry
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * OkHttp [Interceptor] that evaluates runtime MCP mock rules and records
 * both real and mocked HTTP calls into [InAppMcpServer]'s log buffer.
 */
class McpOkHttpInterceptor(
  private val server: InAppMcpServer,
  private val maxPreviewChars: Int = 240,
) : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val method = request.method
    val url = request.url.toString()
    val path = request.url.encodedPath
    val startNs = System.nanoTime()

    val dispatch = when (server) {
      is MockHoldSupport -> server.dispatchMockRule(method = method, path = path)
      else -> server.matchMockRule(method = method, path = path)
        ?.let { MockDispatch.Immediate(it) }
        ?: MockDispatch.NoMatch
    }

    when (dispatch) {
      MockDispatch.NoMatch -> Unit
      is MockDispatch.Rejected -> throw IOException("InAppMcp mock rejected: ${dispatch.reason}")
      is MockDispatch.Immediate -> return buildMockResponse(
        request = request,
        rule = dispatch.rule,
        method = method,
        url = url,
        path = path,
        startNs = startNs,
      )
      is MockDispatch.Held -> {
        val outcome = dispatch.handle.awaitBlocking(isCancelled = { chain.call().isCanceled() })
        return when (outcome) {
          is HoldOutcome.Released -> buildMockResponse(
            request = request,
            rule = outcome.rule,
            method = method,
            url = url,
            path = path,
            startNs = startNs,
          )
          is HoldOutcome.TimedOut -> throw SocketTimeoutException(
            "InAppMcp hold '${outcome.holdId}' timed out after ${outcome.timeoutMs} ms",
          )
          is HoldOutcome.Cancelled -> throw IOException(
            "InAppMcp hold '${outcome.holdId}' was cancelled (${outcome.reason})",
          )
        }
      }
    }

    val response = chain.proceed(request)
    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
    val preview = runCatching {
      response.peekBody(maxPreviewChars.toLong().coerceAtLeast(64L)).string().take(maxPreviewChars)
    }.getOrDefault("")
    server.recordNetworkLog(
      NetworkLogEntry(
        method = method,
        url = url,
        path = path,
        statusCode = response.code,
        durationMs = elapsedMs,
        mocked = response.header(InAppMcp.HEADER_MOCKED) == "true",
        responsePreview = preview,
      ),
    )
    return response
  }

  private fun buildMockResponse(
    request: Request,
    rule: ApiMockRule,
    method: String,
    url: String,
    path: String,
    startNs: Long,
  ): Response {
    if (rule.delayMs > 0L) {
      Thread.sleep(rule.delayMs)
    }
    val builder = Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(rule.statusCode)
      .message(if (rule.statusCode in 200..299) "OK (InAppMcp)" else "Mocked Error (InAppMcp)")
      .header(InAppMcp.HEADER_MOCKED, "true")
      .body(rule.body.toResponseBody(rule.contentType.toMediaType()))

    rule.headers.forEach { (k, v) -> builder.header(k, v) }
    val response = builder.build()
    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
    server.recordNetworkLog(
      NetworkLogEntry(
        method = method,
        url = url,
        path = path,
        statusCode = response.code,
        durationMs = elapsedMs,
        mocked = true,
        responsePreview = rule.body.take(maxPreviewChars),
      ),
    )
    return response
  }
}

fun OkHttpClient.Builder.addInAppMcp(
  server: InAppMcpServer,
  maxPreviewChars: Int = 240,
): OkHttpClient.Builder = addInterceptor(McpOkHttpInterceptor(server, maxPreviewChars))
