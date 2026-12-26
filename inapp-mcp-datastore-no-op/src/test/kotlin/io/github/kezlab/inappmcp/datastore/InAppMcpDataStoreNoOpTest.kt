package io.github.kezlab.inappmcp.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.github.kezlab.inappmcp.InAppMcp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertFalse
import org.junit.Test

class InAppMcpDataStoreNoOpTest {

  @Test
  fun `no-op datastore extensions accept identical API signatures with zero side effects`() {
    val server = InAppMcp.start(port = 8787)
    assertFalse(server.isEnabled)

    val dummyPrefsStore = object : DataStore<Preferences> {
      override val data: Flow<Preferences> = flowOf(emptyPreferences())
      override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(emptyPreferences())
    }

    server.registerPreferencesDataStore("user_settings", dummyPrefsStore) {
      allowWrite = true
      allowClearAll = false
      operationTimeoutMs = 3_000L
    }

    server.registerTypedDataStore(
      name = "typed_settings",
      dataStore = dummyPrefsStore,
      serialize = { emptyMap() },
      update = { current, _, _, _ -> current },
      clear = { it },
      restore = { _, saved -> saved },
    ) {
      redactedKeyPatterns = McpDataStoreConfig.DEFAULT_REDACTED_PATTERNS
    }

    server.stop()
  }
}
