package io.github.kezlab.inappmcp

/**
 * Release no-op drop-in replacement for `:inapp-mcp-core`.
 * Exposes the identical public API with zero sockets, zero threads, and zero JSON-RPC runtime.
 */
object InAppMcp {
  const val DEFAULT_PORT: Int = 8787
  const val HEADER_MOCKED: String = "X-InAppMcp-Mocked"

  @Suppress("UNUSED_PARAMETER")
  fun create(
    port: Int = DEFAULT_PORT,
    configure: InAppMcpConfig.() -> Unit = {},
  ): InAppMcpServer = NoOpInAppMcpServer

  @Suppress("UNUSED_PARAMETER")
  fun start(
    port: Int = DEFAULT_PORT,
    configure: InAppMcpConfig.() -> Unit = {},
  ): InAppMcpServer = NoOpInAppMcpServer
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
  FULL,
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

  @Suppress("UNUSED_PARAMETER")
  fun tool(
    name: String,
    description: String,
    readOnly: Boolean = false,
    schema: ToolSchemaBuilder.() -> Unit = {},
    handler: (ToolArgs) -> ToolResult,
  ) = Unit
}

class ToolSchemaBuilder {
  var additionalProperties: Boolean = false

  @Suppress("UNUSED_PARAMETER")
  fun string(
    name: String,
    description: String = "",
    required: Boolean = false,
    enumValues: List<String>? = null,
  ) = Unit

  @Suppress("UNUSED_PARAMETER")
  fun integer(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) = Unit

  @Suppress("UNUSED_PARAMETER")
  fun number(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) = Unit

  @Suppress("UNUSED_PARAMETER")
  fun boolean(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) = Unit

  @Suppress("UNUSED_PARAMETER")
  fun stringArray(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) = Unit

  @Suppress("UNUSED_PARAMETER")
  fun stringMap(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) = Unit

  @Suppress("UNUSED_PARAMETER")
  fun anyObject(
    name: String,
    description: String = "",
    required: Boolean = false,
  ) = Unit
}

class ToolArgs(private val raw: Map<String, Any?> = emptyMap()) {
  fun string(name: String): String? = null
  fun requireString(name: String): String = ""
  fun int(name: String): Int? = null
  fun long(name: String): Long? = null
  fun double(name: String): Double? = null
  fun boolean(name: String): Boolean? = null
  fun stringList(name: String): List<String>? = null
  fun stringMap(name: String): Map<String, String>? = null
  fun objectMap(name: String): Map<String, Any?>? = null
  fun rawMap(): Map<String, Any?> = raw
}

data class ToolResult(
  val text: String,
  val isError: Boolean = false,
) {
  companion object {
    fun text(value: String): ToolResult = ToolResult(text = value, isError = false)
    fun json(value: Any?): ToolResult = ToolResult(text = value?.toString() ?: "null", isError = false)
    fun error(message: String): ToolResult = ToolResult(text = message, isError = true)
  }
}

data class ApiMockRule(
  val path: String,
  val statusCode: Int,
  val body: String = "",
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
  val timestampMs: Long = 0L,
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

private object NoOpInAppMcpServer : InAppMcpServer, MockHoldSupport, McpSnapshotSupport {
  override val isEnabled: Boolean = false
  override val isRunning: Boolean = false
  override val port: Int = -1
  override val instanceId: String = ""
  override val pid: Long = -1L

  override fun start(): InAppMcpServer = this
  override fun stop() = Unit
  override fun registerTool(
    name: String,
    description: String,
    readOnly: Boolean,
    schema: ToolSchemaBuilder.() -> Unit,
    handler: (ToolArgs) -> ToolResult,
  ) = Unit
  override fun putMockRule(rule: ApiMockRule) = Unit
  override fun clearMockRules(path: String?) = Unit
  override fun activeMockRules(): List<ApiMockRule> = emptyList()
  override fun matchMockRule(method: String, path: String): ApiMockRule? = null
  override fun recordNetworkLog(entry: NetworkLogEntry) = Unit
  override fun recentNetworkLogs(limit: Int, pathContains: String?, onlyMocked: Boolean): List<NetworkLogEntry> = emptyList()
  override fun clearNetworkLogs() = Unit
  override fun registerEndpoints(endpoints: List<EndpointDescriptor>) = Unit
  override fun registeredEndpoints(): List<EndpointDescriptor> = emptyList()
  override fun dispatchMockRule(method: String, path: String): MockDispatch = MockDispatch.NoMatch
  override fun registerSnapshotParticipant(participant: McpSnapshotParticipant) = Unit
  override fun clearSnapshots() = Unit
}
