package io.github.kezlab.inappmcp

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

internal class DefaultInAppMcpServer(
  private val requestedPort: Int,
  private val config: InAppMcpConfig,
) : InAppMcpServer {
  override val isEnabled: Boolean = true
  override val instanceId: String = UUID.randomUUID().toString()
  override val pid: Long = resolveProcessId()

  private val tools = ConcurrentHashMap<String, RegisteredTool>()
  private val mockRules = ConcurrentHashMap<String, ApiMockRule>()
  private val networkLogs = ArrayDeque<NetworkLogEntry>()
  private val endpoints = CopyOnWriteArrayList<EndpointDescriptor>()

  @Volatile
  private var httpServer: LoopbackMcpHttpServer? = null

  override val isRunning: Boolean
    get() = httpServer?.isRunning == true

  override val port: Int
    get() = httpServer?.boundPort ?: requestedPort

  init {
    registerBuiltInTools()
    config.initialTools.forEach { t -> tools[t.name] = t }
  }

  @Synchronized
  override fun start(): InAppMcpServer {
    if (httpServer?.isRunning == true) return this
    val server = LoopbackMcpHttpServer(
      requestedPort = requestedPort,
      config = config,
      owner = this,
    )
    server.start()
    httpServer = server
    if (config.logStartupBanner) {
      emitStartupBanner(server.boundPort)
    }
    return this
  }

  @Synchronized
  override fun stop() {
    httpServer?.stop()
    httpServer = null
  }

  override fun registerTool(
    name: String,
    description: String,
    readOnly: Boolean,
    schema: ToolSchemaBuilder.() -> Unit,
    handler: (ToolArgs) -> ToolResult,
  ) {
    val built = ToolSchemaBuilder().apply(schema).build()
    tools[name] = RegisteredTool(
      name = name,
      description = description,
      readOnly = readOnly,
      inputSchema = built,
      handler = handler,
    )
  }

  override fun putMockRule(rule: ApiMockRule) {
    val normalizedPath = normalizePath(rule.path)
    val normalizedMethod = rule.method?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
    val key = ruleKey(normalizedMethod, normalizedPath)
    mockRules[key] = rule.copy(
      path = normalizedPath,
      method = normalizedMethod,
      delayMs = rule.delayMs.coerceIn(0L, MAX_DELAY_MS),
      remainingHits = rule.remainingHits?.coerceAtLeast(1),
    )
  }

  override fun clearMockRules(path: String?) {
    if (path.isNullOrBlank()) {
      mockRules.clear()
      return
    }
    val normalized = normalizePath(path)
    mockRules.entries.removeIf { (_, rule) ->
      rule.path == normalized || rule.path.endsWith(normalized)
    }
  }

  override fun activeMockRules(): List<ApiMockRule> =
    mockRules.values.sortedWith(compareBy<ApiMockRule> { it.path }.thenBy { it.method ?: "" })

  @Synchronized
  override fun matchMockRule(method: String, path: String): ApiMockRule? {
    val upperMethod = method.uppercase()
    val normalizedPath = normalizePath(path)

    val matchedEntry = mockRules.entries.firstOrNull { (_, rule) ->
      (rule.method == null || rule.method == upperMethod) && rule.path == normalizedPath
    } ?: mockRules.entries.firstOrNull { (_, rule) ->
      (rule.method == null || rule.method == upperMethod) && normalizedPath.endsWith(rule.path)
    } ?: return null

    val matched = matchedEntry.value
    val hits = matched.remainingHits
    if (hits != null) {
      if (hits <= 1) {
        mockRules.remove(matchedEntry.key)
      } else {
        mockRules[matchedEntry.key] = matched.copy(remainingHits = hits - 1)
      }
    }
    return matched
  }

  override fun recordNetworkLog(entry: NetworkLogEntry) {
    synchronized(networkLogs) {
      networkLogs.addFirst(entry)
      val max = config.maxLogEntries.coerceAtLeast(1)
      while (networkLogs.size > max) {
        networkLogs.removeLast()
      }
    }
  }

  override fun recentNetworkLogs(
    limit: Int,
    pathContains: String?,
    onlyMocked: Boolean,
  ): List<NetworkLogEntry> {
    synchronized(networkLogs) {
      return networkLogs.asSequence()
        .filter { !onlyMocked || it.mocked }
        .filter { pathContains.isNullOrBlank() || it.path.contains(pathContains, ignoreCase = true) }
        .take(limit.coerceIn(1, 200))
        .toList()
    }
  }

  override fun clearNetworkLogs() {
    synchronized(networkLogs) {
      networkLogs.clear()
    }
  }

  override fun registerEndpoints(endpoints: List<EndpointDescriptor>) {
    endpoints.forEach { incoming ->
      val exists = this.endpoints.any {
        it.httpMethod == incoming.httpMethod &&
          it.path == incoming.path &&
          it.service == incoming.service &&
          it.methodName == incoming.methodName
      }
      if (!exists) {
        this.endpoints.add(incoming)
      }
    }
  }

  override fun registeredEndpoints(): List<EndpointDescriptor> =
    endpoints.sortedWith(compareBy<EndpointDescriptor> { it.path }.thenBy { it.httpMethod })

  internal fun registeredToolCount(): Int = tools.size

  internal fun listToolDescriptors(): List<Map<String, Any?>> {
    if (config.toolExposureMode == ToolExposureMode.COMPACT) {
      return compactMetaToolDescriptors()
    }
    return tools.values.sortedBy { it.name }.map { tool ->
      val schema = copySchemaForWire(tool)
      linkedMapOf<String, Any?>(
        "name" to tool.name,
        "description" to tool.description,
        "inputSchema" to schema,
      )
    }
  }

  private fun compactMetaToolDescriptors(): List<Map<String, Any?>> {
    val discoverSchema = ToolSchemaBuilder().apply {
      string("namespace", description = "Optional namespace prefix filter (e.g. api, db, prefs, mcp, auth)")
      string("query", description = "Optional case-insensitive substring filter on action name or description")
      string("tool", description = "Optional exact action name to fetch its full inputSchema")
      boolean("includeSchema", description = "Include full JSON inputSchema (default true when namespace or tool is specified)")
    }.build()

    val callSchema = ToolSchemaBuilder().apply {
      string("name", description = "Exact action name discovered via inapp_discover", required = true)
      anyObject("arguments", description = "JSON arguments object for the target action")
      if (config.requireInstanceId) {
        string("instance_id", description = "Optional process instanceId forwarded to mutating actions")
      }
    }.build()

    val namespaces = tools.keys.map { namespaceOf(it) }.distinct().sorted().joinToString(", ")
    return listOf(
      linkedMapOf(
        "name" to META_TOOL_DISCOVER,
        "description" to "Discover available In-App MCP actions and schemas (${tools.size} tools across: $namespaces). Call this before inapp_call.",
        "inputSchema" to discoverSchema,
      ),
      linkedMapOf(
        "name" to META_TOOL_CALL,
        "description" to "Invoke any In-App MCP action discovered via inapp_discover.",
        "inputSchema" to callSchema,
      ),
    )
  }

  internal fun discoverActions(
    namespace: String? = null,
    query: String? = null,
    toolName: String? = null,
    includeSchema: Boolean? = null,
  ): Map<String, Any?> {
    val sorted = tools.values.sortedBy { it.name }
    val namespaceCounts = LinkedHashMap<String, Int>()
    sorted.forEach { t ->
      val ns = namespaceOf(t.name)
      namespaceCounts[ns] = (namespaceCounts[ns] ?: 0) + 1
    }

    val exactTool = toolName?.trim()?.takeIf { it.isNotEmpty() }
    val nsFilter = namespace?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val queryFilter = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val emitSchema = includeSchema ?: (exactTool != null || nsFilter != null)

    val matched = sorted.filter { t ->
      val okExact = exactTool == null || t.name == exactTool
      val okNs = nsFilter == null || namespaceOf(t.name) == nsFilter
      val okQuery = queryFilter == null ||
        t.name.lowercase().contains(queryFilter) ||
        t.description.lowercase().contains(queryFilter)
      okExact && okNs && okQuery
    }

    val items = matched.map { t ->
      val entry = linkedMapOf<String, Any?>(
        "name" to t.name,
        "namespace" to namespaceOf(t.name),
        "readOnly" to t.readOnly,
        "description" to t.description,
      )
      if (emitSchema) {
        entry["inputSchema"] = copySchemaForWire(t)
      }
      entry
    }

    return linkedMapOf(
      "mode" to config.toolExposureMode.name,
      "totalActions" to sorted.size,
      "namespaces" to namespaceCounts,
      "matchedCount" to items.size,
      "actions" to items,
    )
  }

  internal fun describeAction(name: String): Map<String, Any?>? {
    val tool = tools[name] ?: return null
    return linkedMapOf(
      "name" to tool.name,
      "namespace" to namespaceOf(tool.name),
      "readOnly" to tool.readOnly,
      "description" to tool.description,
      "inputSchema" to copySchemaForWire(tool),
    )
  }

  private fun namespaceOf(toolName: String): String {
    val idx = toolName.indexOf('_')
    return if (idx > 0) toolName.substring(0, idx).lowercase() else "custom"
  }

  @Suppress("UNCHECKED_CAST")
  private fun copySchemaForWire(tool: RegisteredTool): Map<String, Any?> {
    if (!config.requireInstanceId || tool.readOnly) {
      return tool.inputSchema
    }
    val props = LinkedHashMap((tool.inputSchema["properties"] as? Map<String, Any?>).orEmpty())
    props.putIfAbsent(
      "instance_id",
      linkedMapOf(
        "type" to "string",
        "description" to "Process instanceId returned by mcp_get_server_info",
      ),
    )
    val req = ((tool.inputSchema["required"] as? List<String>).orEmpty() + "instance_id").distinct()
    return linkedMapOf(
      "type" to "object",
      "properties" to props,
      "required" to req,
      "additionalProperties" to (tool.inputSchema["additionalProperties"] ?: false),
    )
  }

  @Suppress("UNCHECKED_CAST")
  internal fun invokeTool(name: String, arguments: Map<String, Any?>): ToolResult {
    if (name == META_TOOL_DISCOVER) {
      val args = ToolArgs(arguments)
      val payload = discoverActions(
        namespace = args.string("namespace"),
        query = args.string("query"),
        toolName = args.string("tool"),
        includeSchema = args.boolean("includeSchema"),
      )
      return ToolResult.json(payload)
    }

    if (name == META_TOOL_CALL) {
      val targetName = arguments["name"]?.toString()?.trim().orEmpty()
      if (targetName.isEmpty()) {
        return ToolResult.error("Missing required argument 'name' for $META_TOOL_CALL.")
      }
      if (targetName == META_TOOL_CALL || targetName == META_TOOL_DISCOVER) {
        return ToolResult.error("Recursive meta-tool invocation '$targetName' is not allowed.")
      }
      val nested = (arguments["arguments"] as? Map<String, Any?>).orEmpty()
      val merged = LinkedHashMap<String, Any?>(nested)
      if (!merged.containsKey("instance_id") && arguments.containsKey("instance_id")) {
        merged["instance_id"] = arguments["instance_id"]
      }
      return invokeTool(targetName, merged)
    }

    val tool = tools[name]
      ?: return ToolResult.error("Unknown tool '$name'.")

    if (!tool.readOnly) {
      if (config.requireInstanceId) {
        val provided = arguments["instance_id"]?.toString()
        if (provided != instanceId) {
          return ToolResult.error(
            "Instance ID mismatch for '$name'. Call mcp_get_server_info to fetch the current instanceId.",
          )
        }
      }
      val guardReason = config.executionGuard?.invoke()
      if (!guardReason.isNullOrBlank()) {
        return ToolResult.error("Blocked by executionGuard: $guardReason")
      }
    }

    return try {
      tool.handler(ToolArgs(arguments))
    } catch (t: Throwable) {
      ToolResult.error("Tool '$name' failed: ${t.message ?: t::class.java.simpleName}")
    }
  }

  private fun registerBuiltInTools() {
    registerTool(
      name = "mcp_get_server_info",
      description = "Return In-App MCP server metadata including instanceId, pid, port, active mock count, and registered endpoint count.",
      readOnly = true,
    ) {
      ToolResult.json(
        linkedMapOf(
          "serverName" to config.serverName,
          "serverVersion" to config.serverVersion,
          "instanceId" to instanceId,
          "pid" to pid,
          "port" to port,
          "toolExposureMode" to config.toolExposureMode.name,
          "registeredToolCount" to tools.size,
          "actionsEndpoint" to "/actions",
          "requireInstanceId" to config.requireInstanceId,
          "activeMockCount" to mockRules.size,
          "registeredEndpointCount" to endpoints.size,
          "webviewDevtoolsSocket" to if (pid > 0) "localabstract:webview_devtools_remote_$pid" else null,
        ),
      )
    }

    registerTool(
      name = "api_set_mock",
      description = "Register a runtime HTTP mock response for matching OkHttp or Ktor Client requests.",
      readOnly = false,
      schema = {
        string("path", description = "Exact API path or path suffix, e.g. /api/v1/orders", required = true)
        integer("statusCode", description = "HTTP status code to return, e.g. 200, 401, 500", required = true)
        string("body", description = "Raw response body string (JSON or text)")
        string("method", description = "Optional HTTP method filter: GET, POST, PUT, DELETE, PATCH")
        integer("delayMs", description = "Optional artificial latency in milliseconds (0..30000)")
        string("contentType", description = "Optional Content-Type header (default: application/json; charset=utf-8)")
        stringMap("headers", description = "Optional custom response headers")
        integer("times", description = "Optional hit count limit (e.g. 1 for a one-shot failure)")
      },
    ) { args ->
      val path = args.requireString("path")
      val statusCode = args.int("statusCode")
        ?: return@registerTool ToolResult.error("Missing required integer 'statusCode'")
      val defaultBody = if (statusCode in 200..299) {
        "{}"
      } else {
        """{"error":"HTTP $statusCode","message":"Mocked by InAppMcp"}"""
      }
      val rule = ApiMockRule(
        path = path,
        statusCode = statusCode,
        body = args.string("body") ?: defaultBody,
        method = args.string("method"),
        contentType = args.string("contentType") ?: "application/json; charset=utf-8",
        headers = args.stringMap("headers").orEmpty(),
        delayMs = args.long("delayMs") ?: 0L,
        remainingHits = args.int("times"),
      )
      putMockRule(rule)
      ToolResult.json(
        linkedMapOf(
          "registered" to true,
          "path" to normalizePath(rule.path),
          "method" to (rule.method?.uppercase() ?: "*"),
          "statusCode" to rule.statusCode,
          "delayMs" to rule.delayMs.coerceIn(0L, MAX_DELAY_MS),
          "remainingHits" to rule.remainingHits,
        ),
      )
    }

    registerTool(
      name = "api_clear_mocks",
      description = "Clear all active runtime API mock rules, or clear only rules matching a specific path.",
      readOnly = false,
      schema = {
        string("path", description = "Optional API path to clear; omit to clear all mock rules")
      },
    ) { args ->
      val path = args.string("path")
      clearMockRules(path)
      ToolResult.text(
        if (path.isNullOrBlank()) "Cleared all active API mock rules." else "Cleared API mock rules matching '$path'.",
      )
    }

    registerTool(
      name = "api_list_mocks",
      description = "List all currently active runtime HTTP mock rules.",
      readOnly = true,
    ) {
      val list = activeMockRules().map { rule ->
        linkedMapOf<String, Any?>(
          "path" to rule.path,
          "method" to (rule.method ?: "*"),
          "statusCode" to rule.statusCode,
          "delayMs" to rule.delayMs,
          "contentType" to rule.contentType,
          "remainingHits" to rule.remainingHits,
        )
      }
      ToolResult.json(list)
    }

    registerTool(
      name = "api_get_logs",
      description = "Inspect recent HTTP requests and responses captured by the OkHttp or Ktor Client adapter.",
      readOnly = true,
      schema = {
        integer("limit", description = "Maximum number of log entries to return (default: 20)")
        string("pathContains", description = "Optional case-insensitive path substring filter")
        boolean("onlyMocked", description = "When true, return only mocked responses")
      },
    ) { args ->
      val logs = recentNetworkLogs(
        limit = args.int("limit") ?: 20,
        pathContains = args.string("pathContains"),
        onlyMocked = args.boolean("onlyMocked") ?: false,
      ).map { log ->
        linkedMapOf<String, Any?>(
          "method" to log.method,
          "url" to log.url,
          "path" to log.path,
          "statusCode" to log.statusCode,
          "durationMs" to log.durationMs,
          "mocked" to log.mocked,
          "responsePreview" to log.responsePreview,
          "timestampMs" to log.timestampMs,
        )
      }
      ToolResult.json(logs)
    }

    registerTool(
      name = "api_clear_logs",
      description = "Clear captured in-memory HTTP network logs.",
      readOnly = false,
    ) {
      clearNetworkLogs()
      ToolResult.text("Cleared captured network logs.")
    }

    registerTool(
      name = "api_list_endpoints",
      description = "List registered Retrofit or manually declared API endpoints with HTTP methods, paths, and parameter names.",
      readOnly = true,
    ) {
      val items = registeredEndpoints().map { ep ->
        linkedMapOf<String, Any?>(
          "service" to ep.service,
          "methodName" to ep.methodName,
          "httpMethod" to ep.httpMethod,
          "path" to ep.path,
          "pathParams" to ep.pathParams,
          "queryParams" to ep.queryParams,
          "hasBody" to ep.hasBody,
          "returnType" to ep.returnType,
        )
      }
      ToolResult.json(items)
    }
  }

  private fun normalizePath(raw: String): String {
    val trimmed = raw.trim().substringBefore('?')
    return if (trimmed.startsWith("/")) trimmed else "/$trimmed"
  }

  private fun ruleKey(method: String?, path: String): String =
    "${method ?: "*"}:$path"

  private fun resolveProcessId(): Long {
    // Try Android android.os.Process.myPid() first without compile-time Android SDK dependency
    runCatching {
      val cls = Class.forName("android.os.Process")
      val m = cls.getMethod("myPid")
      val result = m.invoke(null) as? Int
      if (result != null && result > 0) return result.toLong()
    }
    // Fallback to JVM 9+ ProcessHandle.current().pid()
    runCatching {
      val cls = Class.forName("java.lang.ProcessHandle")
      val current = cls.getMethod("current").invoke(null)
      val pidVal = cls.getMethod("pid").invoke(current) as? Long
      if (pidVal != null && pidVal > 0) return pidVal
    }
    return -1L
  }

  private fun emitStartupBanner(boundPort: Int) {
    val message = buildString {
      append("[InAppMcp] '").append(config.serverName).append("' listening on http://127.0.0.1:").append(boundPort)
      append(" (mode=").append(config.toolExposureMode.name)
      append(", pid=").append(pid)
      append(", instanceId=").append(instanceId)
      append(") | adb forward tcp:").append(boundPort).append(" tcp:").append(boundPort)
      append(" | MCP: POST /mcp | CLI: GET /actions")
    }
    val customLogger = config.logger
    if (customLogger != null) {
      runCatching { customLogger(message) }
      return
    }
    // Emit to Android Logcat automatically when running on Android without pulling in Android SDK at compile time.
    runCatching {
      val logClass = Class.forName("android.util.Log")
      val iMethod = logClass.getMethod("i", String::class.java, String::class.java)
      iMethod.invoke(null, "InAppMcp", message)
    }
  }

  companion object {
    private const val MAX_DELAY_MS = 30_000L
    private const val META_TOOL_DISCOVER = "inapp_discover"
    private const val META_TOOL_CALL = "inapp_call"
  }
}
