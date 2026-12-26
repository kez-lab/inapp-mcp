package io.github.kezlab.inappmcp

/**
 * Public API models and entry point for `:inapp-mcp-core`.
 * Kept signature-identical with `:inapp-mcp-core-no-op`.
 */
object InAppMcp {
  const val DEFAULT_PORT: Int = 8787
  const val HEADER_MOCKED: String = "X-InAppMcp-Mocked"

  fun create(
    port: Int = DEFAULT_PORT,
    configure: InAppMcpConfig.() -> Unit = {},
  ): InAppMcpServer {
    val config = InAppMcpConfig().apply(configure)
    return DefaultInAppMcpServer(requestedPort = port, config = config)
  }

  fun start(
    port: Int = DEFAULT_PORT,
    configure: InAppMcpConfig.() -> Unit = {},
  ): InAppMcpServer = create(port = port, configure = configure).start()
}

interface InAppMcpServer {
  val isEnabled: Boolean
  val isRunning: Boolean
  val port: Int
  val instanceId: String
  val pid: Long

  fun start(): InAppMcpServer
  fun stop()

  fun registerTool(
    name: String,
    description: String,
    readOnly: Boolean = false,
    schema: ToolSchemaBuilder.() -> Unit = {},
    handler: (ToolArgs) -> ToolResult,
  )

  fun putMockRule(rule: ApiMockRule)
  fun clearMockRules(path: String? = null)
  fun activeMockRules(): List<ApiMockRule>
  fun matchMockRule(method: String, path: String): ApiMockRule?

  fun recordNetworkLog(entry: NetworkLogEntry)
  fun recentNetworkLogs(
    limit: Int = 20,
    pathContains: String? = null,
    onlyMocked: Boolean = false,
  ): List<NetworkLogEntry>
  fun clearNetworkLogs()

  fun registerEndpoints(endpoints: List<EndpointDescriptor>)
  fun registeredEndpoints(): List<EndpointDescriptor>
}

enum class ToolExposureMode {
  /** Expose every registered tool schema directly in MCP `tools/list`. */
  FULL,

  /**
   * Expose only 2 meta-tools (`inapp_discover` and `inapp_call`) in MCP `tools/list`.
   * Keeps idle MCP context fixed at ~250 tokens regardless of how many modules or custom tools are registered.
   */
  COMPACT,
}

class InAppMcpConfig {
  var serverName: String = "inapp-mcp-debug"
  var serverVersion: String = "0.2.0"
  var rejectOriginHeader: Boolean = true
  var requireInstanceId: Boolean = false
  var maxLogEntries: Int = 50
  var maxSnapshots: Int = 5
  var maxSnapshotBytes: Long = 16L * 1024L * 1024L
  var toolExposureMode: ToolExposureMode = ToolExposureMode.FULL
  var logStartupBanner: Boolean = true
  var logger: ((String) -> Unit)? = null
  var executionGuard: (() -> String?)? = null

  internal val initialTools = mutableListOf<RegisteredTool>()

  fun tool(
    name: String,
    description: String,
    readOnly: Boolean = false,
    schema: ToolSchemaBuilder.() -> Unit = {},
    handler: (ToolArgs) -> ToolResult,
  ) {
    val built = ToolSchemaBuilder().apply(schema).build()
    initialTools += RegisteredTool(
      name = name,
      description = description,
      readOnly = readOnly,
      inputSchema = built,
      handler = handler,
    )
  }
}

class ToolSchemaBuilder {
  private val properties = LinkedHashMap<String, Map<String, Any?>>()
  private val required = mutableListOf<String>()
  var additionalProperties: Boolean = false

  fun string(
    name: String,
    description: String = "",
    required: Boolean = false,
    enumValues: List<String>? = null,
  ) {
    val prop = LinkedHashMap<String, Any?>()
    prop["type"] = "string"
    if (description.isNotBlank()) prop["description"] = description
    if (!enumValues.isNullOrEmpty()) prop["enum"] = enumValues
    properties[name] = prop
    if (required) this.required += name
  }

  fun integer(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) {
    val prop = LinkedHashMap<String, Any?>()
    prop["type"] = "integer"
    if (description.isNotBlank()) prop["description"] = description
    properties[name] = prop
    if (required) this.required += name
  }

  fun number(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) {
    val prop = LinkedHashMap<String, Any?>()
    prop["type"] = "number"
    if (description.isNotBlank()) prop["description"] = description
    properties[name] = prop
    if (required) this.required += name
  }

  fun boolean(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) {
    val prop = LinkedHashMap<String, Any?>()
    prop["type"] = "boolean"
    if (description.isNotBlank()) prop["description"] = description
    properties[name] = prop
    if (required) this.required += name
  }

  fun stringArray(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) {
    val prop = LinkedHashMap<String, Any?>()
    prop["type"] = "array"
    prop["items"] = mapOf("type" to "string")
    if (description.isNotBlank()) prop["description"] = description
    properties[name] = prop
    if (required) this.required += name
  }

  fun stringMap(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) {
    val prop = LinkedHashMap<String, Any?>()
    prop["type"] = "object"
    prop["additionalProperties"] = mapOf("type" to "string")
    if (description.isNotBlank()) prop["description"] = description
    properties[name] = prop
    if (required) this.required += name
  }

  fun anyObject(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) {
    val prop = LinkedHashMap<String, Any?>()
    prop["type"] = "object"
    prop["additionalProperties"] = true
    if (description.isNotBlank()) prop["description"] = description
    properties[name] = prop
    if (required) this.required += name
  }

  internal fun build(): Map<String, Any?> = linkedMapOf(
    "type" to "object",
    "properties" to LinkedHashMap(properties),
    "required" to required.distinct(),
    "additionalProperties" to additionalProperties,
  )
}

class ToolArgs(private val raw: Map<String, Any?>) {
  fun string(name: String): String? = raw[name]?.toString()

  fun requireString(name: String): String =
    string(name)?.takeIf { it.isNotBlank() }
      ?: throw IllegalArgumentException("Missing required string argument '$name'")

  fun int(name: String): Int? = when (val v = raw[name]) {
    is Number -> v.toInt()
    is String -> v.toIntOrNull()
    else -> null
  }

  fun long(name: String): Long? = when (val v = raw[name]) {
    is Number -> v.toLong()
    is String -> v.toLongOrNull()
    else -> null
  }

  fun double(name: String): Double? = when (val v = raw[name]) {
    is Number -> v.toDouble()
    is String -> v.toDoubleOrNull()
    else -> null
  }

  fun boolean(name: String): Boolean? = when (val v = raw[name]) {
    is Boolean -> v
    is String -> v.toBooleanStrictOrNull()
    else -> null
  }

  fun stringList(name: String): List<String>? {
    val list = raw[name] as? List<*> ?: return null
    return list.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
  }

  fun stringMap(name: String): Map<String, String>? {
    val m = raw[name] as? Map<*, *> ?: return null
    val out = LinkedHashMap<String, String>()
    for ((k, v) in m) {
      if (k != null && v != null) out[k.toString()] = v.toString()
    }
    return out
  }

  fun objectMap(name: String): Map<String, Any?>? {
    val m = raw[name] as? Map<*, *> ?: return null
    val out = LinkedHashMap<String, Any?>()
    for ((k, v) in m) {
      if (k != null) out[k.toString()] = v
    }
    return out
  }

  fun rawMap(): Map<String, Any?> = raw
}

data class ToolResult(
  val text: String,
  val isError: Boolean = false,
) {
  companion object {
    fun text(value: String): ToolResult = ToolResult(text = value, isError = false)
    fun json(value: Any?): ToolResult = ToolResult(text = MiniJson.stringify(value, pretty = true), isError = false)
    fun error(message: String): ToolResult = ToolResult(text = message, isError = true)
  }
}

data class ApiMockRule(
  val path: String,
  val statusCode: Int,
  val body: String = if (statusCode in 200..299) "{}" else """{"error":"HTTP $statusCode","message":"Mocked by InAppMcp"}""",
  val method: String? = null,
  val contentType: String = "application/json; charset=utf-8",
  val headers: Map<String, String> = emptyMap(),
  val delayMs: Long = 0L,
  val remainingHits: Int? = null,
)

data class NetworkLogEntry(
  val method: String,
  val url: String,
  val path: String,
  val statusCode: Int,
  val durationMs: Long,
  val mocked: Boolean,
  val responsePreview: String,
  val timestampMs: Long = System.currentTimeMillis(),
)

data class EndpointDescriptor(
  val service: String,
  val methodName: String,
  val httpMethod: String,
  val path: String,
  val pathParams: List<String> = emptyList(),
  val queryParams: List<String> = emptyList(),
  val hasBody: Boolean = false,
  val returnType: String = "",
)

internal data class RegisteredTool(
  val name: String,
  val description: String,
  val readOnly: Boolean,
  val inputSchema: Map<String, Any?>,
  val handler: (ToolArgs) -> ToolResult,
)
