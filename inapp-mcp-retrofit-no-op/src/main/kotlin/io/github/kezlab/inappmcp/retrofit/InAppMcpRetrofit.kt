package io.github.kezlab.inappmcp.retrofit

import io.github.kezlab.inappmcp.EndpointDescriptor
import io.github.kezlab.inappmcp.InAppMcpServer
import retrofit2.Retrofit

/**
 * Release no-op drop-in replacement for `:inapp-mcp-retrofit`.
 */
object RetrofitEndpointScanner {
  @Suppress("UNUSED_PARAMETER")
  fun scan(serviceClass: Class<*>, basePath: String = ""): List<EndpointDescriptor> = emptyList()
}

@Suppress("UNUSED_PARAMETER")
fun InAppMcpServer.registerRetrofitService(
  serviceClass: Class<*>,
  basePath: String = "",
): List<EndpointDescriptor> = emptyList()

@Suppress("UNUSED_PARAMETER")
inline fun <reified T> InAppMcpServer.registerRetrofitService(
  basePath: String = "",
): List<EndpointDescriptor> = emptyList()

@Suppress("UNUSED_PARAMETER")
fun <T> Retrofit.createWithInAppMcp(
  server: InAppMcpServer,
  serviceClass: Class<T>,
  basePath: String = "",
): T = create(serviceClass)

@Suppress("UNUSED_PARAMETER")
inline fun <reified T> Retrofit.createWithInAppMcp(
  server: InAppMcpServer,
  basePath: String = "",
): T = create(T::class.java)
