package io.github.kezlab.inappmcp.retrofit

import io.github.kezlab.inappmcp.EndpointDescriptor
import io.github.kezlab.inappmcp.InAppMcpServer
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.HEAD
import retrofit2.http.HTTP
import retrofit2.http.OPTIONS
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import java.lang.reflect.Method

/**
 * Scans Retrofit HTTP annotations on [serviceClass] and registers them into [InAppMcpServer]
 * so AI agents can discover all endpoints via the built-in `api_list_endpoints` MCP tool.
 */
object RetrofitEndpointScanner {
  fun scan(serviceClass: Class<*>, basePath: String = ""): List<EndpointDescriptor> {
    val cleanBase = basePath.trim().trimEnd('/')
    val results = mutableListOf<EndpointDescriptor>()

    for (method in serviceClass.declaredMethods) {
      val (httpMethod, rawPath) = extractHttpVerbAndPath(method) ?: continue
      val joinedPath = joinPaths(cleanBase, rawPath)
      val pathParams = mutableListOf<String>()
      val queryParams = mutableListOf<String>()
      var hasBody = false

      for (paramAnnotations in method.parameterAnnotations) {
        for (ann in paramAnnotations) {
          when (ann) {
            is Path -> pathParams += ann.value
            is Query -> queryParams += ann.value
            is Body -> hasBody = true
          }
        }
      }

      results += EndpointDescriptor(
        service = serviceClass.simpleName,
        methodName = method.name,
        httpMethod = httpMethod,
        path = joinedPath,
        pathParams = pathParams,
        queryParams = queryParams,
        hasBody = hasBody,
        returnType = formatReturnType(method),
      )
    }

    return results.sortedWith(compareBy<EndpointDescriptor> { it.path }.thenBy { it.httpMethod })
  }

  private fun extractHttpVerbAndPath(method: Method): Pair<String, String>? {
    method.getAnnotation(GET::class.java)?.let { return "GET" to it.value }
    method.getAnnotation(POST::class.java)?.let { return "POST" to it.value }
    method.getAnnotation(PUT::class.java)?.let { return "PUT" to it.value }
    method.getAnnotation(DELETE::class.java)?.let { return "DELETE" to it.value }
    method.getAnnotation(PATCH::class.java)?.let { return "PATCH" to it.value }
    method.getAnnotation(HEAD::class.java)?.let { return "HEAD" to it.value }
    method.getAnnotation(OPTIONS::class.java)?.let { return "OPTIONS" to it.value }
    method.getAnnotation(HTTP::class.java)?.let { return it.method.uppercase() to it.path }
    return null
  }

  private fun joinPaths(basePath: String, endpointPath: String): String {
    val trimmed = endpointPath.trim()
    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
    val normalizedEndpoint = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
    return if (basePath.isBlank()) {
      normalizedEndpoint
    } else {
      val normalizedBase = if (basePath.startsWith("/")) basePath else "/$basePath"
      "$normalizedBase$normalizedEndpoint".replace("//", "/")
    }
  }

  private fun formatReturnType(method: Method): String {
    val genericParams = method.genericParameterTypes
    val lastParam = genericParams.lastOrNull()?.typeName
    // Kotlin suspend functions compile to (..., Continuation<? super ReturnType>): Object
    if (lastParam != null && lastParam.startsWith("kotlin.coroutines.Continuation<")) {
      return lastParam
        .removePrefix("kotlin.coroutines.Continuation<")
        .removeSuffix(">")
        .removePrefix("? super ")
    }
    return method.genericReturnType.typeName
  }
}

fun InAppMcpServer.registerRetrofitService(
  serviceClass: Class<*>,
  basePath: String = "",
): List<EndpointDescriptor> {
  val discovered = RetrofitEndpointScanner.scan(serviceClass, basePath)
  registerEndpoints(discovered)
  return discovered
}

inline fun <reified T> InAppMcpServer.registerRetrofitService(
  basePath: String = "",
): List<EndpointDescriptor> = registerRetrofitService(T::class.java, basePath)

fun <T> Retrofit.createWithInAppMcp(
  server: InAppMcpServer,
  serviceClass: Class<T>,
  basePath: String = baseUrl().encodedPath.trimEnd('/'),
): T {
  server.registerRetrofitService(serviceClass, basePath)
  return create(serviceClass)
}

inline fun <reified T> Retrofit.createWithInAppMcp(
  server: InAppMcpServer,
  basePath: String = baseUrl().encodedPath.trimEnd('/'),
): T = createWithInAppMcp(server, T::class.java, basePath)
