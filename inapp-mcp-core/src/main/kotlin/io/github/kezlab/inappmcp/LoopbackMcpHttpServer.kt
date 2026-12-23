package io.github.kezlab.inappmcp

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-dependency HTTP/1.1 loopback MCP server bound strictly to 127.0.0.1.
 * Implements Stateless Streamable HTTP MCP (protocol 2025-11-25) without pulling in Ktor Server.
 */
internal class LoopbackMcpHttpServer(
  private val requestedPort: Int,
  private val config: InAppMcpConfig,
  private val owner: DefaultInAppMcpServer,
) {
  private val running = AtomicBoolean(false)

  @Volatile
  private var serverSocket: ServerSocket? = null

  @Volatile
  private var acceptThread: Thread? = null

  @Volatile
  private var workers: ExecutorService? = null

  val isRunning: Boolean
    get() = running.get()

  val boundPort: Int
    get() = serverSocket?.localPort ?: requestedPort

  fun start() {
    if (!running.compareAndSet(false, true)) return
    val loopback = InetAddress.getByName("127.0.0.1")
    val ss = ServerSocket(requestedPort, 50, loopback)
    serverSocket = ss

    val pool = Executors.newCachedThreadPool { r ->
      Thread(r, "inapp-mcp-worker").apply { isDaemon = true }
    }
    workers = pool

    val acceptor = Thread({
      while (running.get()) {
        val client = try {
          ss.accept()
        } catch (_: SocketException) {
          break
        } catch (_: Throwable) {
          if (!running.get()) break else continue
        }
        pool.execute { handleClient(client) }
      }
    }, "inapp-mcp-accept").apply {
      isDaemon = true
      start()
    }
    acceptThread = acceptor
  }

  fun stop() {
    if (!running.compareAndSet(true, false)) return
    runCatching { serverSocket?.close() }
    serverSocket = null
    runCatching { workers?.shutdownNow() }
    workers = null
    acceptThread = null
  }

  private fun handleClient(socket: Socket) {
    socket.use { s ->
      s.soTimeout = 10_000
      val input = BufferedInputStream(s.getInputStream())
      val output = s.getOutputStream()

      val request = try {
        readHttpRequest(input)
      } catch (_: Throwable) {
        writeResponse(output, 400, "Bad Request", """{"error":"Malformed HTTP request"}""")
        return
      } ?: return

      if (config.rejectOriginHeader && request.headers.containsKey("origin")) {
        writeResponse(
          output = output,
          statusCode = 403,
          reason = "Forbidden",
          jsonBody = """{"error":"Forbidden","message":"Browser Origin header is rejected by InAppMcp server."}""",
        )
        return
      }

      val pathOnly = request.path.substringBefore('?')
      val queryString = request.path.substringAfter('?', "")
      when {
        request.method == "GET" && pathOnly == "/health" -> {
          val health = MiniJson.stringify(
            linkedMapOf(
              "status" to "ok",
              "transport" to "stateless-streamable-http",
              "endpoint" to "/mcp",
              "actionsEndpoint" to "/actions",
              "toolExposureMode" to config.toolExposureMode.name,
              "toolCount" to owner.registeredToolCount(),
              "serverName" to config.serverName,
              "instanceId" to owner.instanceId,
              "pid" to owner.pid,
              "port" to boundPort,
            ),
          )
          writeResponse(output, 200, "OK", health)
        }
        request.method == "GET" && pathOnly == "/actions" -> {
          val params = parseQueryParams(queryString)
          val includeSchema = params["schema"]?.let { it.equals("true", ignoreCase = true) || it == "1" }
          val discovered = owner.discoverActions(
            namespace = params["namespace"],
            query = params["query"],
            toolName = params["tool"],
            includeSchema = includeSchema,
          )
          writeResponse(output, 200, "OK", MiniJson.stringify(discovered, pretty = true))
        }
        request.method == "GET" && pathOnly.startsWith("/actions/") -> {
          val actionName = urlDecode(pathOnly.removePrefix("/actions/").trim('/'))
          val described = owner.describeAction(actionName)
          if (described == null) {
            writeResponse(
              output = output,
              statusCode = 404,
              reason = "Not Found",
              jsonBody = MiniJson.stringify(linkedMapOf("ok" to false, "error" to "Unknown action '$actionName'.")),
            )
          } else {
            writeResponse(output, 200, "OK", MiniJson.stringify(described, pretty = true))
          }
        }
        request.method == "POST" && pathOnly.startsWith("/actions/") -> {
          val actionName = urlDecode(pathOnly.removePrefix("/actions/").trim('/'))
          handleActionPost(actionName, request.body, output)
        }
        request.method == "POST" && pathOnly == "/mcp" -> {
          handleMcpPost(request.body, output)
        }
        else -> {
          writeResponse(output, 404, "Not Found", """{"error":"Not Found","path":"$pathOnly"}""")
        }
      }
    }
  }

  private fun handleActionPost(actionName: String, rawBody: String, output: OutputStream) {
    val arguments = if (rawBody.isBlank()) {
      emptyMap()
    } else {
      try {
        MiniJson.parseObject(rawBody)
      } catch (e: Throwable) {
        val body = MiniJson.stringify(
          linkedMapOf("ok" to false, "action" to actionName, "error" to "Invalid JSON body: ${e.message}"),
        )
        writeResponse(output, 400, "Bad Request", body)
        return
      }
    }

    val result = owner.invokeTool(actionName, arguments)
    if (result.isError) {
      val status = if (result.text.startsWith("Unknown tool ")) 404 else 400
      val reason = if (status == 404) "Not Found" else "Bad Request"
      val body = MiniJson.stringify(
        linkedMapOf("ok" to false, "action" to actionName, "error" to result.text),
        pretty = true,
      )
      writeResponse(output, status, reason, body)
      return
    }

    val structured = parseStructuredOrText(result.text)
    val body = MiniJson.stringify(
      linkedMapOf("ok" to true, "action" to actionName, "result" to structured),
      pretty = true,
    )
    writeResponse(output, 200, "OK", body)
  }

  private fun parseStructuredOrText(text: String): Any? {
    val trimmed = text.trim()
    if ((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
      return runCatching { MiniJson.parse(trimmed) }.getOrElse { text }
    }
    return text
  }

  private fun parseQueryParams(query: String): Map<String, String> {
    if (query.isBlank()) return emptyMap()
    val out = LinkedHashMap<String, String>()
    for (pair in query.split('&')) {
      if (pair.isBlank()) continue
      val eq = pair.indexOf('=')
      if (eq < 0) {
        out[urlDecode(pair)] = ""
      } else {
        out[urlDecode(pair.substring(0, eq))] = urlDecode(pair.substring(eq + 1))
      }
    }
    return out
  }

  private fun urlDecode(value: String): String =
    runCatching { URLDecoder.decode(value, "UTF-8") }.getOrElse { value }

  @Suppress("UNCHECKED_CAST")
  private fun handleMcpPost(rawBody: String, output: OutputStream) {
    val rpc = try {
      MiniJson.parseObject(rawBody)
    } catch (e: Throwable) {
      val err = jsonRpcError(id = null, code = -32700, message = "Parse error: ${e.message}")
      writeResponse(output, 400, "Bad Request", MiniJson.stringify(err))
      return
    }

    val method = rpc["method"]?.toString()
    val hasId = rpc.containsKey("id")
    val id = rpc["id"]
    val params = (rpc["params"] as? Map<String, Any?>).orEmpty()

    if (method == null) {
      val err = jsonRpcError(id = id, code = -32600, message = "Invalid Request: missing 'method'")
      writeResponse(output, 400, "Bad Request", MiniJson.stringify(err))
      return
    }

    // JSON-RPC notifications (e.g. notifications/initialized) carry no 'id'
    if (!hasId || method.startsWith("notifications/")) {
      writeResponse(output, 202, "Accepted", "")
      return
    }

    val responseObj: Map<String, Any?> = when (method) {
      "initialize" -> {
        jsonRpcResult(
          id = id,
          result = linkedMapOf(
            "protocolVersion" to MCP_PROTOCOL_VERSION,
            "capabilities" to linkedMapOf(
              "tools" to linkedMapOf("listChanged" to false),
            ),
            "serverInfo" to linkedMapOf(
              "name" to config.serverName,
              "version" to config.serverVersion,
            ),
          ),
        )
      }
      "ping" -> {
        jsonRpcResult(id = id, result = emptyMap<String, Any?>())
      }
      "tools/list" -> {
        jsonRpcResult(
          id = id,
          result = linkedMapOf("tools" to owner.listToolDescriptors()),
        )
      }
      "tools/call" -> {
        val toolName = params["name"]?.toString()
        if (toolName.isNullOrBlank()) {
          jsonRpcError(id = id, code = -32602, message = "Invalid params: missing tool 'name'")
        } else {
          val arguments = (params["arguments"] as? Map<String, Any?>).orEmpty()
          val result = owner.invokeTool(toolName, arguments)
          val payload = linkedMapOf<String, Any?>(
            "content" to listOf(
              linkedMapOf("type" to "text", "text" to result.text),
            ),
          )
          if (result.isError) {
            payload["isError"] = true
          }
          jsonRpcResult(id = id, result = payload)
        }
      }
      else -> {
        jsonRpcError(id = id, code = -32601, message = "Method not found: $method")
      }
    }

    writeResponse(output, 200, "OK", MiniJson.stringify(responseObj))
  }

  private fun jsonRpcResult(id: Any?, result: Any?): Map<String, Any?> = linkedMapOf(
    "jsonrpc" to "2.0",
    "id" to id,
    "result" to result,
  )

  private fun jsonRpcError(id: Any?, code: Int, message: String): Map<String, Any?> = linkedMapOf(
    "jsonrpc" to "2.0",
    "id" to id,
    "error" to linkedMapOf(
      "code" to code,
      "message" to message,
    ),
  )

  private fun readHttpRequest(input: InputStream): HttpRequest? {
    val requestLine = readLineCrlf(input) ?: return null
    if (requestLine.isBlank()) return null
    val parts = requestLine.split(' ')
    if (parts.size < 2) throw IllegalArgumentException("Invalid request line")
    val method = parts[0].uppercase(Locale.US)
    val path = parts[1]

    val headers = LinkedHashMap<String, String>()
    while (true) {
      val line = readLineCrlf(input) ?: break
      if (line.isEmpty()) break
      val colon = line.indexOf(':')
      if (colon > 0) {
        val name = line.substring(0, colon).trim().lowercase(Locale.US)
        val value = line.substring(colon + 1).trim()
        headers[name] = value
      }
    }

    val bodyBytes = when {
      headers["transfer-encoding"]?.lowercase(Locale.US)?.contains("chunked") == true -> {
        readChunkedBody(input)
      }
      headers.containsKey("content-length") -> {
        val len = headers["content-length"]!!.toInt().coerceIn(0, MAX_BODY_BYTES)
        readExactBytes(input, len)
      }
      else -> ByteArray(0)
    }

    return HttpRequest(
      method = method,
      path = path,
      headers = headers,
      body = String(bodyBytes, StandardCharsets.UTF_8),
    )
  }

  private fun readLineCrlf(input: InputStream): String? {
    val out = ByteArrayOutputStream(128)
    var prev = -1
    var readAny = false
    while (true) {
      val b = input.read()
      if (b == -1) {
        return if (!readAny) null else String(out.toByteArray(), StandardCharsets.ISO_8859_1)
      }
      readAny = true
      if (b == '\n'.code) {
        val bytes = out.toByteArray()
        val end = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
        return String(bytes, 0, end, StandardCharsets.ISO_8859_1)
      }
      out.write(b)
      prev = b
    }
  }

  private fun readExactBytes(input: InputStream, length: Int): ByteArray {
    val buf = ByteArray(length)
    var offset = 0
    while (offset < length) {
      val n = input.read(buf, offset, length - offset)
      if (n == -1) throw EOFException("Unexpected EOF while reading HTTP body")
      offset += n
    }
    return buf
  }

  private fun readChunkedBody(input: InputStream): ByteArray {
    val out = ByteArrayOutputStream()
    while (true) {
      val sizeLine = readLineCrlf(input) ?: break
      val chunkSize = sizeLine.substringBefore(';').trim().toInt(16)
      if (chunkSize == 0) {
        readLineCrlf(input)
        break
      }
      if (out.size() + chunkSize > MAX_BODY_BYTES) {
        throw IllegalArgumentException("Chunked request body exceeds max limit")
      }
      out.write(readExactBytes(input, chunkSize))
      readLineCrlf(input) // trailing CRLF after chunk data
    }
    return out.toByteArray()
  }

  private fun writeResponse(output: OutputStream, statusCode: Int, reason: String, jsonBody: String) {
    val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
    val header = buildString {
      append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
      if (bytes.isNotEmpty()) {
        append("Content-Type: application/json; charset=utf-8\r\n")
      }
      append("Content-Length: ").append(bytes.size).append("\r\n")
      append("Cache-Control: no-store\r\n")
      append("Connection: close\r\n")
      append("\r\n")
    }
    output.write(header.toByteArray(StandardCharsets.ISO_8859_1))
    if (bytes.isNotEmpty()) {
      output.write(bytes)
    }
    output.flush()
  }

  private data class HttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
  )

  companion object {
    private const val MCP_PROTOCOL_VERSION = "2025-11-25"
    private const val MAX_BODY_BYTES = 4 * 1024 * 1024
  }
}
