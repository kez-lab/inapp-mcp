package io.github.kezlab.inappmcp.sample.flags

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object FeatureFlags {
  const val VIP_BANNER_V2 = "vip_banner_v2"
  const val EXPRESS_CHECKOUT = "express_checkout"
}

class FeatureFlagStore {
  private val defaults = mapOf(
    FeatureFlags.VIP_BANNER_V2 to false,
    FeatureFlags.EXPRESS_CHECKOUT to false,
  )

  private val _flags = MutableStateFlow(defaults)
  val flags: StateFlow<Map<String, Boolean>> = _flags.asStateFlow()

  fun setFlag(key: String, enabled: Boolean) {
    _flags.update { current -> current + (key to enabled) }
  }

  fun restore(saved: Map<String, Boolean>) {
    _flags.value = saved.toMap()
  }

  fun reset() {
    _flags.value = defaults
  }
}
