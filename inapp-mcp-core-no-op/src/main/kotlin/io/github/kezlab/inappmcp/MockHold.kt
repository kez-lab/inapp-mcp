package io.github.kezlab.inappmcp

/**
 * Release no-op mirror of the `:inapp-mcp-core` hold API.
 * Kept signature-identical with `:inapp-mcp-core`.
 */
interface MockHoldSupport {
  fun dispatchMockRule(method: String, path: String): MockDispatch
}

sealed class MockDispatch {
  object NoMatch : MockDispatch()
  data class Immediate(val rule: ApiMockRule) : MockDispatch()
  data class Held(val handle: HeldMockHandle) : MockDispatch()
  data class Rejected(val reason: String) : MockDispatch()
}

enum class HoldState {
  HELD,
  RELEASED,
  TIMED_OUT,
  CANCELLED,
}

sealed class HoldOutcome {
  data class Released(val rule: ApiMockRule) : HoldOutcome()
  data class TimedOut(val holdId: String, val timeoutMs: Long) : HoldOutcome()
  data class Cancelled(val holdId: String, val reason: String) : HoldOutcome()
}

interface HeldMockHandle {
  val holdId: String
  val timeoutMs: Long
  fun remainingMillis(): Long
  fun currentOutcome(): HoldOutcome?
  fun observe(listener: (HoldOutcome) -> Unit): () -> Unit
  fun expireIfDue(): HoldOutcome?
  fun cancel()
  fun awaitBlocking(isCancelled: () -> Boolean = { false }): HoldOutcome
}
