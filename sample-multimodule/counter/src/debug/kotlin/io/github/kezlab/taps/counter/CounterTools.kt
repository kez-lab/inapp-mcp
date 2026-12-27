package io.github.kezlab.taps.counter

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.kezlab.inappmcp.InAppMcpConfig
import io.github.kezlab.inappmcp.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

fun InAppMcpConfig.registerCounterTools(app: Application) {
  val screen = CounterScreen()
  app.registerActivityLifecycleCallbacks(screen)
  tool("counter_status", "Read taps in the current session.", readOnly = true) {
    // The HTTP worker waits for one main-thread read. Never wait on the main thread for the worker.
    runBlocking(Dispatchers.Main.immediate) { screen.read() }
  }
}

private class CounterScreen : Application.ActivityLifecycleCallbacks {
  private var resumed: CounterActivity? = null

  // Same owner and default key as the private UI delegate. A probe must never start a session.
  private val lookupOnly = viewModelFactory {
    initializer<CounterModel> { error("Counter is not ready") }
  }

  fun read(): ToolResult {
    val owner = resumed ?: return ToolResult.error("Open Tap Counter first")
    val model = ViewModelProvider.create(owner, lookupOnly)[CounterModel::class]
    return ToolResult.json(mapOf("taps" to model.taps))
  }

  override fun onActivityResumed(activity: Activity) {
    if (activity is CounterActivity) resumed = activity
  }

  override fun onActivityPaused(activity: Activity) {
    if (activity === resumed) resumed = null
  }

  override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
  override fun onActivityStarted(activity: Activity) = Unit
  override fun onActivityStopped(activity: Activity) = Unit
  override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
  override fun onActivityDestroyed(activity: Activity) = Unit
}
