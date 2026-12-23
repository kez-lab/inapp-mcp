package io.github.kezlab.inappmcp.okhttp

import io.github.kezlab.inappmcp.InAppMcpServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Release no-op drop-in replacement for `:inapp-mcp-okhttp`.
 */
class McpOkHttpInterceptor(
  @Suppress("UNUSED_PARAMETER") server: InAppMcpServer,
  @Suppress("UNUSED_PARAMETER") maxPreviewChars: Int = 240,
) : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
}

@Suppress("UNUSED_PARAMETER")
fun OkHttpClient.Builder.addInAppMcp(
  server: InAppMcpServer,
  maxPreviewChars: Int = 240,
): OkHttpClient.Builder = this
