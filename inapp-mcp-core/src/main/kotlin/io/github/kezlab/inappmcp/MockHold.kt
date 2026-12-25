package io.github.kezlab.inappmcp

/**
 * Optional capability implemented by [InAppMcpServer] instances that support held mock responses.
 *
 * Kept as a separate interface so existing [InAppMcpServer] implementations stay source and binary compatible.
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

/**
 * Handle for a single held mock response. The handle is safe to use from multiple threads.
 */
interface HeldMockHandle {
  val holdId: String
  val timeoutMs: Long

  /** Milliseconds remaining until the hold deadline, clamped to zero. */
  fun remainingMillis(): Long

  /** Returns the terminal outcome, or null while the hold is still [HoldState.HELD]. */
  fun currentOutcome(): HoldOutcome?

  /**
   * Registers a one-shot listener for the terminal outcome.
   * Returns a function that removes the listener. If the hold is already terminal, [listener] is invoked immediately.
   */
  fun observe(listener: (HoldOutcome) -> Unit): () -> Unit

  /** Transitions the hold to [HoldOutcome.TimedOut] if its deadline has passed. */
  fun expireIfDue(): HoldOutcome?

  /** Cancels a still-held mock (client cancellation, clear, or shutdown). */
  fun cancel()

  /**
   * Blocking wait bounded by the hold deadline. Polls [isCancelled] and detects thread interrupts.
   */
  fun awaitBlocking(isCancelled: () -> Boolean = { false }): HoldOutcome
}
