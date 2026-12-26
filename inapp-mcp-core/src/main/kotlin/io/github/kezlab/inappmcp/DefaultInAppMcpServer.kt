package io.github.kezlab.inappmcp

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class DefaultInAppMcpServer(
  private val requestedPort: Int,
  private val config: InAppMcpConfig,
) : InAppMcpServer, MockHoldSupport, McpSnapshotSupport {
  override val isEnabled: Boolean = true
  override val instanceId: String = UUID.randomUUID().toString()
  override val pid: Long = resolveProcessId()

  private val tools = ConcurrentHashMap<String, RegisteredTool>()
  private val mockLock = Any()
  private val mockRules = LinkedHashMap<String, StoredMockRule>()
  private val holds = LinkedHashMap<String, HeldEntry>()
  private val networkLogs = ArrayDeque<NetworkLogEntry>()
  private val endpoints = CopyOnWriteArrayList<EndpointDescriptor>()
  private val snapshotCoordinator = SnapshotCoordinator(
    server = this,
    maxSnapshots = config.maxSnapshots.coerceAtLeast(1),
    maxSnapshotBytes = config.maxSnapshotBytes.coerceAtLeast(1024L),
    resetMocks = { clearMockRulesAndHolds(null) },
  )

  @Volatile
  private var stopping: Boolean = false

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
    synchronized(mockLock) { stopping = false }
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

  override fun stop() {
    val pending = mutableListOf<Pair<HoldOutcome, List<(HoldOutcome) -> Unit>>>()
    val serverToStop: LoopbackMcpHttpServer?
    synchronized(this) {
      synchronized(mockLock) {
        stopping = true
        for (entry in holds.values) {
          if (entry.state == HoldState.HELD) {
            val outcome = HoldOutcome.Cancelled(entry.holdId, "server_stopped")
            val listeners = completeHoldLocked(entry, outcome)
            pending += outcome to listeners
          }
        }
      }
      serverToStop = httpServer
      httpServer = null
    }
    notifyPending(pending)
    snapshotCoordinator.clearAll()
    serverToStop?.stop()
  }

  override fun registerSnapshotParticipant(participant: McpSnapshotParticipant) {
    snapshotCoordinator.registerParticipant(participant)
  }

  override fun clearSnapshots() {
    snapshotCoordinator.clearAll()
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
    putMockRuleInternal(rule, hold = false, timeoutMs = DEFAULT_HOLD_TIMEOUT_MS)
  }

  private fun putMockRuleInternal(rule: ApiMockRule, hold: Boolean, timeoutMs: Long) {
    val normalizedPath = normalizePath(rule.path)
    val normalizedMethod = rule.method?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
    val key = ruleKey(normalizedMethod, normalizedPath)
    synchronized(mockLock) {
      mockRules[key] = StoredMockRule(
        rule = rule.copy(
          path = normalizedPath,
          method = normalizedMethod,
          delayMs = rule.delayMs.coerceIn(0L, MAX_DELAY_MS),
          remainingHits = rule.remainingHits?.coerceAtLeast(1),
        ),
        hold = hold,
        timeoutMs = timeoutMs.coerceIn(MIN_HOLD_TIMEOUT_MS, MAX_HOLD_TIMEOUT_MS),
      )
    }
  }

  override fun clearMockRules(path: String?) {
    clearMockRulesAndHolds(path)
  }

  private fun clearMockRulesAndHolds(path: String?): Pair<Int, Int> {
    val normalizedPath = path?.takeIf { it.isNotBlank() }?.let(::normalizePath)
    val pending = mutableListOf<Pair<HoldOutcome, List<(HoldOutcome) -> Unit>>>()
    var clearedRules = 0
    var cancelledHolds = 0
    synchronized(mockLock) {
      val it = mockRules.entries.iterator()
      while (it.hasNext()) {
        val rule = it.next().value.rule
        if (normalizedPath == null || rule.path == normalizedPath || rule.path.endsWith(normalizedPath)) {
          it.remove()
          clearedRules++
        }
      }
      for (entry in holds.values) {
        if (entry.state != HoldState.HELD) continue
        if (normalizedPath == null || entry.path == normalizedPath || entry.path.endsWith(normalizedPath)) {
          val outcome = HoldOutcome.Cancelled(
            entry.holdId,
            if (normalizedPath == null) "cleared" else "path_cleared",
          )
          val listeners = completeHoldLocked(entry, outcome)
          pending += outcome to listeners
          cancelledHolds++
        }
      }
    }
    notifyPending(pending)
    return clearedRules to cancelledHolds
  }

  override fun activeMockRules(): List<ApiMockRule> =
    activeMockRuleViews().map { it.rule }

  private fun activeMockRuleViews(): List<StoredMockRule> = synchronized(mockLock) {
    mockRules.values.sortedWith(
      compareBy<StoredMockRule> { it.rule.path }.thenBy { it.rule.method ?: "" },
    )
  }

  override fun matchMockRule(method: String, path: String): ApiMockRule? {
    val upperMethod = method.uppercase()
    val normalizedPath = normalizePath(path)
    return synchronized(mockLock) {
      val matchedEntry = findMatchingRuleLocked(upperMethod, normalizedPath) ?: return@synchronized null
      val stored = matchedEntry.value
      if (stored.hold) {
        throw IllegalStateException(
          "Mock rule '${stored.rule.method ?: "*"} ${stored.rule.path}' is configured with hold=true; " +
            "use a hold-aware InAppMcp client adapter.",
        )
      }
      consumeMatchedRuleLocked(matchedEntry)
    }
  }

  override fun dispatchMockRule(method: String, path: String): MockDispatch {
    val upperMethod = method.uppercase()
    val normalizedPath = normalizePath(path)
    val pending = mutableListOf<Pair<HoldOutcome, List<(HoldOutcome) -> Unit>>>()
    val result = synchronized(mockLock) {
      val now = System.nanoTime()
      for (entry in holds.values) {
        if (entry.state == HoldState.HELD && now >= entry.deadlineNanos) {
          val outcome = HoldOutcome.TimedOut(entry.holdId, entry.timeoutMs)
          val listeners = completeHoldLocked(entry, outcome)
          pending += outcome to listeners
        }
      }
      val matchedEntry = findMatchingRuleLocked(upperMethod, normalizedPath)
        ?: return@synchronized MockDispatch.NoMatch
      val stored = matchedEntry.value
      if (!stored.hold) {
        return@synchronized MockDispatch.Immediate(consumeMatchedRuleLocked(matchedEntry))
      }
      if (stopping) {
        return@synchronized MockDispatch.Rejected("In-App MCP server is stopping; cannot register a new held mock.")
      }
      val activeHold = holds.values.firstOrNull { it.state == HoldState.HELD }
      if (activeHold != null && holds.values.count { it.state == HoldState.HELD } >= MAX_CONCURRENT_HOLDS) {
        return@synchronized MockDispatch.Rejected(
          "Concurrent hold limit ($MAX_CONCURRENT_HOLDS) reached; active holdId=${activeHold.holdId}.",
        )
      }
      val rule = consumeMatchedRuleLocked(matchedEntry)
      val timeoutMs = stored.timeoutMs.coerceIn(MIN_HOLD_TIMEOUT_MS, MAX_HOLD_TIMEOUT_MS)
      val entry = HeldEntry(
        holdId = "hold-${UUID.randomUUID()}",
        method = upperMethod,
        path = rule.path,
        createdAtNanos = now,
        deadlineNanos = now + timeoutMs * 1_000_000L,
        timeoutMs = timeoutMs,
        response = rule.copy(delayMs = 0L, remainingHits = null),
      )
      holds[entry.holdId] = entry
      pruneTerminalHoldsLocked()
      MockDispatch.Held(DefaultHeldMockHandle(entry))
    }
    notifyPending(pending)
    return result
  }

  private fun findMatchingRuleLocked(
    upperMethod: String,
    normalizedPath: String,
  ): MutableMap.MutableEntry<String, StoredMockRule>? {
    return mockRules.entries.firstOrNull { (_, stored) ->
      val rule = stored.rule
      (rule.method == null || rule.method == upperMethod) && rule.path == normalizedPath
    } ?: mockRules.entries.firstOrNull { (_, stored) ->
      val rule = stored.rule
      (rule.method == null || rule.method == upperMethod) && normalizedPath.endsWith(rule.path)
    }
  }

  private fun consumeMatchedRuleLocked(entry: MutableMap.MutableEntry<String, StoredMockRule>): ApiMockRule {
    val stored = entry.value
    val matched = stored.rule
    val hits = matched.remainingHits
    if (hits != null) {
      if (hits <= 1) {
        mockRules.remove(entry.key)
      } else {
        mockRules[entry.key] = stored.copy(rule = matched.copy(remainingHits = hits - 1))
      }
    }
    return matched
  }

  private fun pruneTerminalHoldsLocked() {
    if (holds.size <= MAX_HOLD_HISTORY) return
    val iterator = holds.entries.iterator()
    while (iterator.hasNext() && holds.size > MAX_HOLD_HISTORY) {
      val entry = iterator.next()
      if (entry.value.state != HoldState.HELD) {
        iterator.remove()
      }
    }
  }

  private fun completeHoldLocked(entry: HeldEntry, outcome: HoldOutcome): List<(HoldOutcome) -> Unit> {
    if (entry.state != HoldState.HELD) return emptyList()
    entry.state = when (outcome) {
      is HoldOutcome.Released -> HoldState.RELEASED
      is HoldOutcome.TimedOut -> HoldState.TIMED_OUT
      is HoldOutcome.Cancelled -> HoldState.CANCELLED
    }
    entry.outcome = outcome
    val listeners = entry.observers.toList()
    entry.observers.clear()
    return listeners
  }

  private fun cancelEntry(entry: HeldEntry, reason: String) {
    val pending = mutableListOf<Pair<HoldOutcome, List<(HoldOutcome) -> Unit>>>()
    synchronized(mockLock) {
      if (entry.state == HoldState.HELD) {
        val outcome = HoldOutcome.Cancelled(entry.holdId, reason)
        val listeners = completeHoldLocked(entry, outcome)
        pending += outcome to listeners
      }
    }
    notifyPending(pending)
  }

  private fun notifyListeners(outcome: HoldOutcome, listeners: List<(HoldOutcome) -> Unit>) {
    listeners.forEach { listener -> runCatching { listener(outcome) } }
  }

  private fun notifyPending(pending: List<Pair<HoldOutcome, List<(HoldOutcome) -> Unit>>>) {
    pending.forEach { (outcome, listeners) -> notifyListeners(outcome, listeners) }
  }

  private inner class DefaultHeldMockHandle(private val entry: HeldEntry) : HeldMockHandle {
    override val holdId: String get() = entry.holdId
    override val timeoutMs: Long get() = entry.timeoutMs

    override fun remainingMillis(): Long {
      val remainingNanos = entry.deadlineNanos - System.nanoTime()
      if (remainingNanos <= 0L) return 0L
      return (remainingNanos + 999_999L) / 1_000_000L
    }

    override fun currentOutcome(): HoldOutcome? = synchronized(mockLock) { entry.outcome }

    override fun observe(listener: (HoldOutcome) -> Unit): () -> Unit {
      var immediateOutcome: HoldOutcome? = null
      synchronized(mockLock) {
        val outcome = entry.outcome
        if (outcome != null) {
          immediateOutcome = outcome
        } else {
          entry.observers += listener
        }
      }
      immediateOutcome?.let { outcome -> runCatching { listener(outcome) } }
      return {
        synchronized(mockLock) { entry.observers.remove(listener) }
        Unit
      }
    }

    override fun expireIfDue(): HoldOutcome? {
      val pending = mutableListOf<Pair<HoldOutcome, List<(HoldOutcome) -> Unit>>>()
      val outcome = synchronized(mockLock) {
        if (entry.state == HoldState.HELD && System.nanoTime() >= entry.deadlineNanos) {
          val timedOut = HoldOutcome.TimedOut(entry.holdId, entry.timeoutMs)
          val listeners = completeHoldLocked(entry, timedOut)
          pending += timedOut to listeners
          timedOut
        } else {
          entry.outcome
        }
      }
      notifyPending(pending)
      return outcome
    }

    override fun cancel() {
      cancelEntry(entry, "client_cancelled")
    }

    override fun awaitBlocking(isCancelled: () -> Boolean): HoldOutcome {
      currentOutcome()?.let { return it }
      val latch = CountDownLatch(1)
      val stopObserving = observe { latch.countDown() }
      try {
        while (true) {
          currentOutcome()?.let { return it }
          val cancelled = runCatching { isCancelled() }.getOrDefault(false)
          if (cancelled) {
            cancelEntry(entry, "client_cancelled")
            return currentOutcome() ?: HoldOutcome.Cancelled(entry.holdId, "client_cancelled")
          }
          val now = System.nanoTime()
          val deadlinePassed = synchronized(mockLock) { now >= entry.deadlineNanos }
          if (deadlinePassed) {
            val expired = expireIfDue()
            if (expired != null) return expired
          }
          val waitMs = remainingMillis().coerceIn(1L, CANCEL_POLL_INTERVAL_MS)
          try {
            latch.await(waitMs, TimeUnit.MILLISECONDS)
          } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            cancelEntry(entry, "interrupted")
            return currentOutcome() ?: HoldOutcome.Cancelled(entry.holdId, "interrupted")
          }
        }
      } finally {
        stopObserving()
      }
    }
  }

  private fun releaseHeld(holdId: String, overrides: ReleaseOverrides): ReleaseResult {
    val pending = mutableListOf<Pair<HoldOutcome, List<(HoldOutcome) -> Unit>>>()
    val result = synchronized(mockLock) {
      val entry = holds[holdId] ?: return@synchronized ReleaseResult.Failure("Unknown holdId '$holdId'.")
      when (entry.state) {
        HoldState.HELD -> {
          val now = System.nanoTime()
          if (now >= entry.deadlineNanos) {
            val outcome = HoldOutcome.TimedOut(entry.holdId, entry.timeoutMs)
            val listeners = completeHoldLocked(entry, outcome)
            pending += outcome to listeners
            ReleaseResult.Failure("Hold '$holdId' has expired after ${entry.timeoutMs} ms.")
          } else {
            val rule = entry.response.copy(
              statusCode = overrides.statusCode ?: entry.response.statusCode,
              body = overrides.body ?: entry.response.body,
              headers = overrides.headers ?: entry.response.headers,
            )
            val outcome = HoldOutcome.Released(rule)
            val listeners = completeHoldLocked(entry, outcome)
            pending += outcome to listeners
            ReleaseResult.Success(entry.holdId, rule.statusCode)
          }
        }
        HoldState.RELEASED -> ReleaseResult.Failure("Hold '$holdId' was already released.")
        HoldState.TIMED_OUT -> ReleaseResult.Failure("Hold '$holdId' has already timed out.")
        HoldState.CANCELLED -> ReleaseResult.Failure("Hold '$holdId' was cancelled.")
      }
    }
    notifyPending(pending)
    return result
  }

  private fun listHeldSnapshots(): List<Map<String, Any?>> {
    val pending = mutableListOf<Pair<HoldOutcome, List<(HoldOutcome) -> Unit>>>()
    val now = System.nanoTime()
    val items = synchronized(mockLock) {
      holds.values.mapNotNull { entry ->
        if (entry.state != HoldState.HELD) return@mapNotNull null
        if (now >= entry.deadlineNanos) {
          val outcome = HoldOutcome.TimedOut(entry.holdId, entry.timeoutMs)
          val listeners = completeHoldLocked(entry, outcome)
          pending += outcome to listeners
          return@mapNotNull null
        }
        linkedMapOf<String, Any?>(
          "holdId" to entry.holdId,
          "method" to entry.method,
          "path" to maskHeldPath(entry.path),
          "elapsedMs" to ((now - entry.createdAtNanos) / 1_000_000L).coerceAtLeast(0L),
          "remainingMs" to ((entry.deadlineNanos - now + 999_999L) / 1_000_000L).coerceAtLeast(0L),
        )
      }
    }
    notifyPending(pending)
    return items
  }

  private fun maskHeldPath(path: String): String {
    if (path.isEmpty()) return path
    return path.split('/').joinToString("/") { segment ->
      when {
        segment.isEmpty() -> segment
        segment.all { it.isDigit() } -> "{id}"
        UUID_PATTERN.matches(segment) -> "{id}"
        segment.contains('@') || segment.length >= 16 -> "{masked}"
        else -> segment
      }
    }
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
          "activeMockCount" to activeMockRules().size,
          "activeHeldCount" to listHeldSnapshots().size,
          "registeredEndpointCount" to endpoints.size,
          "snapshotParticipantCount" to snapshotCoordinator.participantCount(),
          "snapshotCount" to snapshotCoordinator.snapshotCount(),
          "webviewDevtoolsSocket" to if (pid > 0) "localabstract:webview_devtools_remote_$pid" else null,
        ),
      )
    }

    registerTool(
      name = "api_set_mock",
      description = "Register a runtime HTTP mock response for matching OkHttp or Ktor Client requests. Set hold=true to block delivery until api_release_held.",
      readOnly = false,
      schema = {
        string("path", description = "Exact API path or path suffix, e.g. /api/v1/orders", required = true)
        integer("statusCode", description = "HTTP status code to return, e.g. 200, 401, 500", required = true)
        string("body", description = "Raw response body string (JSON or text)")
        string("method", description = "Optional HTTP method filter: GET, POST, PUT, DELETE, PATCH")
        integer("delayMs", description = "Optional artificial latency in milliseconds (0..30000); cannot be combined with hold=true")
        string("contentType", description = "Optional Content-Type header (default: application/json; charset=utf-8)")
        stringMap("headers", description = "Optional custom response headers")
        integer("times", description = "Optional hit count limit (e.g. 1 for a one-shot failure); defaults to 1 when hold=true")
        boolean("hold", description = "When true, hold the matched mock response until api_release_held (default false)")
        integer("timeoutMs", description = "Maximum hold duration in milliseconds (1..60000, default 30000 when hold=true)")
      },
    ) { args ->
      val path = args.requireString("path")
      val statusCode = args.int("statusCode")
        ?: return@registerTool ToolResult.error("Missing required integer 'statusCode'")
      val raw = args.rawMap()
      val hold = when (val value = raw["hold"]) {
        null -> false
        is Boolean -> value
        is String -> value.toBooleanStrictOrNull()
          ?: return@registerTool ToolResult.error("Invalid boolean 'hold': $value")
        else -> return@registerTool ToolResult.error("Invalid boolean 'hold'.")
      }
      val delayMs = args.long("delayMs") ?: 0L
      val timeoutMs = if (hold) {
        val rawTimeout = raw["timeoutMs"]
        val parsed = if (rawTimeout == null) {
          DEFAULT_HOLD_TIMEOUT_MS
        } else {
          args.long("timeoutMs")
            ?: return@registerTool ToolResult.error("Invalid integer 'timeoutMs'.")
        }
        if (delayMs > 0L) {
          return@registerTool ToolResult.error("delayMs cannot be combined with hold=true.")
        }
        if (parsed !in MIN_HOLD_TIMEOUT_MS..MAX_HOLD_TIMEOUT_MS) {
          return@registerTool ToolResult.error(
            "timeoutMs must be between $MIN_HOLD_TIMEOUT_MS and $MAX_HOLD_TIMEOUT_MS when hold=true.",
          )
        }
        parsed
      } else {
        DEFAULT_HOLD_TIMEOUT_MS
      }
      val times = if (hold) args.int("times") ?: 1 else args.int("times")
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
        delayMs = delayMs,
        remainingHits = times,
      )
      putMockRuleInternal(rule, hold = hold, timeoutMs = timeoutMs)
      val payload = linkedMapOf<String, Any?>(
        "registered" to true,
        "path" to normalizePath(rule.path),
        "method" to (rule.method?.uppercase() ?: "*"),
        "statusCode" to rule.statusCode,
        "delayMs" to rule.delayMs.coerceIn(0L, MAX_DELAY_MS),
        "remainingHits" to rule.remainingHits?.coerceAtLeast(1),
        "hold" to hold,
      )
      if (hold) payload["timeoutMs"] = timeoutMs
      ToolResult.json(payload)
    }

    registerTool(
      name = "api_clear_mocks",
      description = "Clear active runtime API mock rules (all or a path) and cancel any matching held mock responses.",
      readOnly = false,
      schema = {
        string("path", description = "Optional API path to clear; omit to clear all mock rules and held responses")
      },
    ) { args ->
      val path = args.string("path")
      val (clearedRules, cancelledHolds) = clearMockRulesAndHolds(path)
      ToolResult.json(
        linkedMapOf(
          "clearedRules" to clearedRules,
          "cancelledHolds" to cancelledHolds,
        ),
      )
    }

    registerTool(
      name = "api_list_held",
      description = "List currently held mock responses with holdId, method, masked path, elapsedMs, and remainingMs.",
      readOnly = true,
    ) {
      ToolResult.json(listHeldSnapshots())
    }

    registerTool(
      name = "api_release_held",
      description = "Release a held mock response by holdId. Omitted fields keep their captured values; validation errors keep the hold active.",
      readOnly = false,
      schema = {
        string("holdId", description = "Hold ID returned by api_list_held", required = true)
        integer("statusCode", description = "Optional replacement HTTP status code")
        string("body", description = "Optional replacement response body string")
        stringMap("headers", description = "Optional replacement response headers")
      },
    ) { args ->
      val holdId = args.string("holdId")?.trim().orEmpty()
      if (holdId.isEmpty()) {
        return@registerTool ToolResult.error("Missing required string 'holdId'.")
      }
      val raw = args.rawMap()
      val statusCode = if (raw.containsKey("statusCode")) {
        val code = args.int("statusCode")
          ?: return@registerTool ToolResult.error("Invalid integer 'statusCode'.")
        if (code !in 100..599) {
          return@registerTool ToolResult.error("statusCode must be between 100 and 599.")
        }
        code
      } else {
        null
      }
      val body = if (raw.containsKey("body")) {
        val value = raw["body"]
        if (value !is String) {
          return@registerTool ToolResult.error("Invalid string 'body'.")
        }
        value
      } else {
        null
      }
      val headers = if (raw.containsKey("headers")) {
        args.stringMap("headers")
          ?: return@registerTool ToolResult.error("Invalid object 'headers'.")
      } else {
        null
      }
      when (val result = releaseHeld(holdId, ReleaseOverrides(statusCode, body, headers))) {
        is ReleaseResult.Success -> ToolResult.json(
          linkedMapOf(
            "released" to true,
            "holdId" to result.holdId,
            "statusCode" to result.statusCode,
          ),
        )
        is ReleaseResult.Failure -> ToolResult.error(result.message)
      }
    }

    registerTool(
      name = "api_list_mocks",
      description = "List all currently active runtime HTTP mock rules, including hold settings.",
      readOnly = true,
    ) {
      val list = activeMockRuleViews().map { stored ->
        val rule = stored.rule
        val item = linkedMapOf<String, Any?>(
          "path" to rule.path,
          "method" to (rule.method ?: "*"),
          "statusCode" to rule.statusCode,
          "delayMs" to rule.delayMs,
          "contentType" to rule.contentType,
          "remainingHits" to rule.remainingHits,
          "hold" to stored.hold,
        )
        if (stored.hold) item["timeoutMs"] = stored.timeoutMs
        item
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
    private const val MIN_HOLD_TIMEOUT_MS = 1L
    private const val MAX_HOLD_TIMEOUT_MS = 60_000L
    private const val DEFAULT_HOLD_TIMEOUT_MS = 30_000L
    private const val MAX_CONCURRENT_HOLDS = 1
    private const val MAX_HOLD_HISTORY = 256
    private const val CANCEL_POLL_INTERVAL_MS = 25L
    private const val META_TOOL_DISCOVER = "inapp_discover"
    private const val META_TOOL_CALL = "inapp_call"
    private val UUID_PATTERN = Regex(
      "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
    )
  }
}

private data class StoredMockRule(
  val rule: ApiMockRule,
  val hold: Boolean,
  val timeoutMs: Long,
)

private class HeldEntry(
  val holdId: String,
  val method: String,
  val path: String,
  val createdAtNanos: Long,
  val deadlineNanos: Long,
  val timeoutMs: Long,
  val response: ApiMockRule,
) {
  var state: HoldState = HoldState.HELD
  var outcome: HoldOutcome? = null
  val observers = mutableListOf<(HoldOutcome) -> Unit>()
}

private data class ReleaseOverrides(
  val statusCode: Int? = null,
  val body: String? = null,
  val headers: Map<String, String>? = null,
)

private sealed class ReleaseResult {
  data class Success(val holdId: String, val statusCode: Int) : ReleaseResult()
  data class Failure(val message: String) : ReleaseResult()
}
