package io.github.kezlab.inappmcp.okhttp

import io.github.kezlab.inappmcp.InAppMcp
import io.github.kezlab.inappmcp.InAppMcpServer
import io.github.kezlab.inappmcp.NetworkLogEntry
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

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

    val matched = server.matchMockRule(method = method, path = path)
    if (matched != null) {
      if (matched.delayMs > 0L) {
        Thread.sleep(matched.delayMs)
      }
      val builder = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(matched.statusCode)
        .message(if (matched.statusCode in 200..299) "OK (InAppMcp)" else "Mocked Error (InAppMcp)")
        .header(InAppMcp.HEADER_MOCKED, "true")
        .body(matched.body.toResponseBody(matched.contentType.toMediaType()))

      matched.headers.forEach { (k, v) -> builder.header(k, v) }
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
          responsePreview = matched.body.take(maxPreviewChars),
        ),
      )
      return response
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
}

fun OkHttpClient.Builder.addInAppMcp(
  server: InAppMcpServer,
  maxPreviewChars: Int = 240,
): OkHttpClient.Builder = addInterceptor(McpOkHttpInterceptor(server, maxPreviewChars))
