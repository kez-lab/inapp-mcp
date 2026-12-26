package io.github.kezlab.inappmcp.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.github.kezlab.inappmcp.InAppMcp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class InAppMcpDataStoreTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `preferences datastore tools mask secrets, write all types, and enforce clearAll guard`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val file = File(tempFolder.newFolder(), "user_settings.preferences_pb")
    val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
    dataStore.edit { prefs ->
      prefs[booleanPreferencesKey("onboarding_done")] = false
      prefs[stringPreferencesKey("access_token")] = "eyJ-super-secret"
    }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerPreferencesDataStore("user_settings", dataStore)

    try {
      // datastore_list_stores
      val (listCode, listBody) = postAction(server.port, "datastore_list_stores", "{}")
      assertEquals(200, listCode)
      assertTrue(listBody.contains("user_settings"))
      assertTrue(listBody.contains("preferences"))

      // datastore_get_all masks access_token automatically
      val (getCode, getBody) = postAction(server.port, "datastore_get_all", "{}")
      assertEquals(200, getCode)
      assertTrue(getBody.contains("onboarding_done"))
      assertTrue(getBody.contains("***REDACTED***"))
      assertFalse(getBody.contains("eyJ-super-secret"))

      // keyContains filter
      val (filterCode, filterBody) = postAction(server.port, "datastore_get_all", """{"keyContains":"ONBOARD"}""")
      assertEquals(200, filterCode)
      assertTrue(filterBody.contains("onboarding_done"))
      assertFalse(filterBody.contains("access_token"))

      // datastore_set writes all supported Preferences types
      assertEquals(200, postAction(server.port, "datastore_set", """{"key":"onboarding_done","value":"true","type":"boolean"}""").first)
      assertEquals(200, postAction(server.port, "datastore_set", """{"key":"retry_limit","value":"5","type":"int"}""").first)
      assertEquals(200, postAction(server.port, "datastore_set", """{"key":"last_sync_ms","value":"1700000000123","type":"long"}""").first)
      assertEquals(200, postAction(server.port, "datastore_set", """{"key":"threshold","value":"0.75","type":"float"}""").first)
      assertEquals(200, postAction(server.port, "datastore_set", """{"key":"ratio","value":"3.14159","type":"double"}""").first)
      assertEquals(200, postAction(server.port, "datastore_set", """{"key":"theme","value":"dark","type":"string"}""").first)
      assertEquals(200, postAction(server.port, "datastore_set", """{"key":"tags","value":"[\"beta\",\"vip\"]","type":"stringSet"}""").first)
      assertEquals(200, postAction(server.port, "datastore_set", """{"key":"raw_flags","value":"SGVsbG8=","type":"byteArray"}""").first)

      val updated = dataStore.data.first()
      assertEquals(true, updated[booleanPreferencesKey("onboarding_done")])
      assertEquals(5, updated[intPreferencesKey("retry_limit")])
      assertEquals(1700000000123L, updated[longPreferencesKey("last_sync_ms")])
      assertEquals(0.75f, updated[floatPreferencesKey("threshold")])
      assertEquals(3.14159, updated[doublePreferencesKey("ratio")]!!, 0.00001)
      assertEquals("dark", updated[stringPreferencesKey("theme")])
      assertEquals(setOf("beta", "vip"), updated[stringSetPreferencesKey("tags")])
      assertArrayEquals("Hello".toByteArray(StandardCharsets.UTF_8), updated[byteArrayPreferencesKey("raw_flags")])

      // stringSet also accepts a direct JSON array value
      val (arrCode, _) = postAction(server.port, "datastore_set", """{"key":"tags","value":["alpha","omega"],"type":"stringSet"}""")
      assertEquals(200, arrCode)
      assertEquals(setOf("alpha", "omega"), dataStore.data.first()[stringSetPreferencesKey("tags")])

      // overwriting an existing key with a new type works cleanly
      val (retypeCode, _) = postAction(server.port, "datastore_set", """{"key":"retry_limit","value":"unlimited","type":"string"}""")
      assertEquals(200, retypeCode)
      assertEquals("unlimited", dataStore.data.first()[stringPreferencesKey("retry_limit")])

      // byteArray is read back as Base64 and accepts multiline Base64 input
      val (getAfterCode, getAfterBody) = postAction(server.port, "datastore_get_all", """{"keyContains":"raw_flags"}""")
      assertEquals(200, getAfterCode)
      assertTrue(getAfterBody.contains("SGVsbG8="))
      assertTrue(getAfterBody.contains("byteArray"))

      val (multilineB64Code, _) = postAction(
        server.port,
        "datastore_set",
        """{"key":"raw_flags","value":"SGVs\r\nbG8=","type":"byteArray"}""",
      )
      assertEquals(200, multilineB64Code)
      assertArrayEquals("Hello".toByteArray(StandardCharsets.UTF_8), dataStore.data.first()[byteArrayPreferencesKey("raw_flags")])

      // datastore_remove deletes a single key regardless of type
      val (rmCode, _) = postAction(server.port, "datastore_remove", """{"key":"last_sync_ms"}""")
      assertEquals(200, rmCode)
      assertNull(dataStore.data.first()[longPreferencesKey("last_sync_ms")])

      // clearAll blocked by default
      val (clearCode, clearBody) = postAction(server.port, "datastore_remove", """{"clearAll":true}""")
      assertEquals(400, clearCode)
      assertTrue(clearBody.contains("allowClearAll"))
      assertTrue(dataStore.data.first().asMap().isNotEmpty())
    } finally {
      server.stop()
      scope.cancel()
    }
  }

  @Test
  fun `preferences datastore enforces read-only, input validation, and clearAll opt-in`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val readOnlyFile = File(tempFolder.newFolder(), "readonly.preferences_pb")
    val writableFile = File(tempFolder.newFolder(), "writable.preferences_pb")
    val readOnlyStore = PreferenceDataStoreFactory.create(scope = scope) { readOnlyFile }
    val writableStore = PreferenceDataStoreFactory.create(scope = scope) { writableFile }
    readOnlyStore.edit { it[stringPreferencesKey("env")] = "prod" }
    writableStore.edit { it[stringPreferencesKey("mode")] = "qa" }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerPreferencesDataStore("readonly_store", readOnlyStore) {
      allowWrite = false
    }
    server.registerPreferencesDataStore("writable_store", writableStore) {
      allowWrite = true
      allowClearAll = true
    }

    try {
      // Multiple stores require 'name'
      val (ambigCode, ambigBody) = postAction(server.port, "datastore_get_all", "{}")
      assertEquals(400, ambigCode)
      assertTrue(ambigBody.contains("readonly_store"))
      assertTrue(ambigBody.contains("writable_store"))

      // Read-only store rejects set and remove
      val (roSetCode, roSetBody) = postAction(
        server.port,
        "datastore_set",
        """{"name":"readonly_store","key":"env","value":"dev"}""",
      )
      assertEquals(400, roSetCode)
      assertTrue(roSetBody.contains("read-only"))

      val (roRmCode, _) = postAction(
        server.port,
        "datastore_remove",
        """{"name":"readonly_store","key":"env"}""",
      )
      assertEquals(400, roRmCode)

      // Validation errors reject malformed values
      assertEquals(400, postAction(server.port, "datastore_set", """{"name":"writable_store","key":"n","value":"not-int","type":"int"}""").first)
      assertEquals(400, postAction(server.port, "datastore_set", """{"name":"writable_store","key":"f","value":"NaN","type":"float"}""").first)
      assertEquals(400, postAction(server.port, "datastore_set", """{"name":"writable_store","key":"d","value":"Infinity","type":"double"}""").first)
      assertEquals(400, postAction(server.port, "datastore_set", """{"name":"writable_store","key":"b","value":"yes","type":"boolean"}""").first)
      assertEquals(400, postAction(server.port, "datastore_set", """{"name":"writable_store","key":"s","value":"not-json","type":"stringSet"}""").first)
      assertEquals(400, postAction(server.port, "datastore_set", """{"name":"writable_store","key":"bin","value":"!!!bad!!!","type":"byteArray"}""").first)

      // clearAll succeeds when allowClearAll = true
      val (clearCode, clearBody) = postAction(
        server.port,
        "datastore_remove",
        """{"name":"writable_store","clearAll":true}""",
      )
      assertEquals(200, clearCode)
      assertTrue(clearBody.contains("cleared"))
      assertTrue(writableStore.data.first().asMap().isEmpty())
    } finally {
      server.stop()
      scope.cancel()
    }
  }

  @Test
  fun `typed datastore redacts nested secrets and supports optional update and clear handlers`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val file = File(tempFolder.newFolder(), "typed_settings.txt")
    val typedStore = DataStoreFactory.create(
      serializer = FakeSettingsSerializer,
      scope = scope,
    ) { file }
    typedStore.updateData {
      FakeSettings(
        theme = "light",
        nestedToken = "super-nested-secret",
        refreshCount = 1,
      )
    }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    val observedUpdates = mutableListOf<Triple<String, String?, String>>()
    server.registerTypedDataStore(
      name = "proto_ro",
      dataStore = typedStore,
      serialize = { s ->
        linkedMapOf(
          "theme" to s.theme,
          "refreshCount" to s.refreshCount,
          "credentials" to mapOf("access_token" to s.nestedToken, "scope" to "read"),
          "envEndpoints" to mapOf(SampleEnv.PROD to "https://api.example.com", SampleEnv.ACCESS_TOKEN to "enum-key-secret"),
          "idLabels" to mapOf(1 to "primary"),
          "accountSet" to setOf(mapOf("user" to "alice", "access_token" to "set-nested-secret")),
          "accountArray" to arrayOf(mapOf("user" to "bob", "api_key" to "array-nested-secret")),
        )
      },
    )
    server.registerTypedDataStore(
      name = "proto_rw",
      dataStore = typedStore,
      serialize = { s ->
        linkedMapOf(
          "theme" to s.theme,
          "refreshCount" to s.refreshCount,
        )
      },
      update = { current, key, value, type ->
        observedUpdates += Triple(key, value, type)
        when (key) {
          "theme" -> current.copy(theme = value ?: "system")
          "refreshCount" -> current.copy(refreshCount = value?.toInt() ?: 0)
          "tags", "rawBytes" -> current
          else -> throw IllegalArgumentException("Unknown field '$key'")
        }
      },
      clear = { FakeSettings() },
    ) {
      allowWrite = true
      allowClearAll = true
    }

    try {
      // Nested map secrets (including Set<Map>, Array<Map>, and non-String enum/int keys) are redacted & preserved
      val (getCode, getBody) = postAction(server.port, "datastore_get_all", """{"name":"proto_ro"}""")
      assertEquals(200, getCode)
      assertTrue(getBody.contains("light"))
      assertTrue(getBody.contains("***REDACTED***"))
      assertTrue(getBody.contains("https://api.example.com"))
      assertTrue(getBody.contains("primary"))
      assertFalse(getBody.contains("super-nested-secret"))
      assertFalse(getBody.contains("enum-key-secret"))
      assertFalse(getBody.contains("set-nested-secret"))
      assertFalse(getBody.contains("array-nested-secret"))

      // Read-only typed store rejects writes
      val (roCode, _) = postAction(server.port, "datastore_set", """{"name":"proto_ro","key":"theme","value":"dark"}""")
      assertEquals(400, roCode)

      // Writable typed store applies update, remove, clear, and delivers canonical camelCase type names
      val (setCode, _) = postAction(server.port, "datastore_set", """{"name":"proto_rw","key":"theme","value":"dark"}""")
      assertEquals(200, setCode)
      assertEquals("dark", typedStore.data.first().theme)

      assertEquals(
        200,
        postAction(server.port, "datastore_set", """{"name":"proto_rw","key":"tags","value":"[\"b\",\"a\"]","type":"stringSet"}""").first,
      )
      assertEquals(
        200,
        postAction(server.port, "datastore_set", """{"name":"proto_rw","key":"tags","value":["b","a"],"type":"stringSet"}""").first,
      )
      assertEquals(
        200,
        postAction(server.port, "datastore_set", """{"name":"proto_rw","key":"rawBytes","value":"SGVsbG8=","type":"byteArray"}""").first,
      )
      assertEquals(
        listOf(
          Triple("theme", "dark", "string"),
          Triple("tags", """["b","a"]""", "stringSet"),
          Triple("tags", """["b","a"]""", "stringSet"),
          Triple("rawBytes", "SGVsbG8=", "byteArray"),
        ),
        observedUpdates,
      )

      val (rmCode, _) = postAction(server.port, "datastore_remove", """{"name":"proto_rw","key":"theme"}""")
      assertEquals(200, rmCode)
      assertEquals("system", typedStore.data.first().theme)

      val (clearCode, _) = postAction(server.port, "datastore_remove", """{"name":"proto_rw","clearAll":true}""")
      assertEquals(200, clearCode)
      assertEquals(FakeSettings(), typedStore.data.first())
    } finally {
      server.stop()
      scope.cancel()
    }
  }

  @Test
  fun `hanging datastore returns timeout error instead of blocking server thread`() {
    val neverReady = CompletableDeferred<FakeSettings>()
    val hangingStore = object : DataStore<FakeSettings> {
      override val data: Flow<FakeSettings> = flow { emit(neverReady.await()) }
      override suspend fun updateData(transform: suspend (t: FakeSettings) -> FakeSettings): FakeSettings {
        return neverReady.await()
      }
    }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerTypedDataStore(
      name = "hanging",
      dataStore = hangingStore,
      serialize = { mapOf("theme" to it.theme) },
    ) {
      operationTimeoutMs = 150L
    }

    try {
      val (code, body) = postAction(server.port, "datastore_get_all", "{}")
      assertEquals(400, code)
      assertTrue(body.contains("timed out"))
    } finally {
      server.stop()
    }
  }

  @Test
  fun `preferences datastore participates in state_snapshot and state_restore preserving secrets, sets, and byteArrays`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val file = File(tempFolder.newFolder(), "snapshot_prefs.preferences_pb")
    val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
    val darkKey = booleanPreferencesKey("dark_mode")
    val tokenKey = stringPreferencesKey("refresh_token")
    val tagsKey = stringSetPreferencesKey("tags")
    val blobKey = byteArrayPreferencesKey("raw_blob")
    val extraKey = stringPreferencesKey("temp_error_marker")

    dataStore.edit { prefs ->
      prefs[darkKey] = false
      prefs[tokenKey] = "eyJ-refresh-secret-do-not-leak"
      prefs[tagsKey] = setOf("a", "b")
      prefs[blobKey] = byteArrayOf(10, 20, 30)
    }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerPreferencesDataStore("user_settings", dataStore)

    try {
      val (snapCode, snapBody) = postAction(server.port, "state_snapshot", """{"name":"baseline"}""")
      assertEquals(200, snapCode)
      assertTrue(snapBody.contains("datastore:user_settings"))
      assertFalse(snapBody.contains("eyJ-refresh-secret-do-not-leak"))

      // Dirty state across 2 error cycles and verify full restore each time
      for (attempt in 1..2) {
        dataStore.edit { prefs ->
          prefs[darkKey] = true
          prefs.remove(tokenKey)
          prefs[tagsKey] = setOf("dirty_$attempt")
          prefs[blobKey] = byteArrayOf(99)
          prefs[extraKey] = "error_$attempt"
        }

        val (restoreCode, _) = postAction(server.port, "state_restore", """{"name":"baseline"}""")
        assertEquals(200, restoreCode)

        val restored = dataStore.data.first()
        assertEquals(false, restored[darkKey])
        assertEquals("eyJ-refresh-secret-do-not-leak", restored[tokenKey])
        assertEquals(setOf("a", "b"), restored[tagsKey])
        assertArrayEquals(byteArrayOf(10, 20, 30), restored[blobKey])
        assertNull(restored[extraKey])
      }

      // Read-only config blocks restore
      server.registerPreferencesDataStore("user_settings", dataStore) {
        allowWrite = false
      }
      val (roCode, roBody) = postAction(server.port, "state_restore", """{"name":"baseline"}""")
      assertEquals(400, roCode)
      assertTrue(roBody.contains("read-only"))
    } finally {
      server.stop()
      scope.cancel()
    }
  }

  @Test
  fun `typed datastore supports default and custom state_restore and blocks read-only stores`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val file = File(tempFolder.newFolder(), "snapshot_typed.pb")
    val dataStore = DataStoreFactory.create(
      serializer = FakeSettingsSerializer,
      scope = scope,
    ) { file }
    dataStore.updateData { FakeSettings(theme = "light", nestedToken = "secret-typed-token", refreshCount = 1) }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }

    // Initially read-only (no update/clear/restore) -> capture works, restore blocked
    server.registerTypedDataStore(
      name = "typed_settings",
      dataStore = dataStore,
      serialize = { mapOf("theme" to it.theme, "token" to it.nestedToken, "refreshCount" to it.refreshCount) },
    )

    try {
      val (snapCode, snapBody) = postAction(server.port, "state_snapshot", """{"name":"typed_clean"}""")
      assertEquals(200, snapCode)
      assertFalse(snapBody.contains("secret-typed-token"))

      val (blockedCode, blockedBody) = postAction(server.port, "state_restore", """{"name":"typed_clean"}""")
      assertEquals(400, blockedCode)
      assertTrue(blockedBody.contains("read-only"))

      // Re-register with custom restore hook
      server.registerTypedDataStore(
        name = "typed_settings",
        dataStore = dataStore,
        serialize = { mapOf("theme" to it.theme, "token" to it.nestedToken, "refreshCount" to it.refreshCount) },
        restore = { _, saved -> saved.copy(refreshCount = saved.refreshCount + 10) },
      )

      dataStore.updateData { FakeSettings(theme = "broken", nestedToken = "wiped", refreshCount = 99) }
      val (restoreCode, _) = postAction(server.port, "state_restore", """{"name":"typed_clean"}""")
      assertEquals(200, restoreCode)

      val after = dataStore.data.first()
      assertEquals("light", after.theme)
      assertEquals("secret-typed-token", after.nestedToken)
      assertEquals(11, after.refreshCount)
    } finally {
      server.stop()
      scope.cancel()
    }
  }

  private fun postAction(port: Int, action: String, jsonBody: String): Pair<Int, String> {
    val conn = URL("http://127.0.0.1:$port/actions/$action").openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.setRequestProperty("Content-Type", "application/json")
    conn.doOutput = true
    conn.outputStream.use { it.write(jsonBody.toByteArray(StandardCharsets.UTF_8)) }
    val code = conn.responseCode
    val stream = if (code in 200..399) conn.inputStream else conn.errorStream
    val resp = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
    conn.disconnect()
    return code to resp
  }

  private enum class SampleEnv {
    PROD,
    ACCESS_TOKEN,
  }

  private data class FakeSettings(
    val theme: String = "default",
    val nestedToken: String = "",
    val refreshCount: Int = 0,
  )

  private object FakeSettingsSerializer : Serializer<FakeSettings> {
    override val defaultValue: FakeSettings = FakeSettings()

    override suspend fun readFrom(input: InputStream): FakeSettings {
      val text = input.readBytes().toString(StandardCharsets.UTF_8).trim()
      if (text.isEmpty()) return defaultValue
      val parts = text.split("|")
      return FakeSettings(
        theme = parts.getOrElse(0) { "default" },
        nestedToken = parts.getOrElse(1) { "" },
        refreshCount = parts.getOrElse(2) { "0" }.toIntOrNull() ?: 0,
      )
    }

    override suspend fun writeTo(t: FakeSettings, output: OutputStream) {
      output.write("${t.theme}|${t.nestedToken}|${t.refreshCount}".toByteArray(StandardCharsets.UTF_8))
    }
  }
}
