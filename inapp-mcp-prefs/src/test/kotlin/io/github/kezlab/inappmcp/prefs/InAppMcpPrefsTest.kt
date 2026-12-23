package io.github.kezlab.inappmcp.prefs

import io.github.kezlab.inappmcp.InAppMcp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class InAppMcpPrefsTest {

  @Test
  fun `prefs tools mask sensitive keys, set typed values, and enforce clearAll guard`() {
    val backing = linkedMapOf<String, Any?>(
      "onboarding_done" to false,
      "access_token" to "eyJ-super-secret",
    )
    val fakeStore = object : McpKeyValueStore {
      override fun allEntries(): Map<String, Any?> = backing.toMap()
      override fun putString(key: String, value: String) { backing[key] = value }
      override fun putInt(key: String, value: Int) { backing[key] = value }
      override fun putLong(key: String, value: Long) { backing[key] = value }
      override fun putFloat(key: String, value: Float) { backing[key] = value }
      override fun putBoolean(key: String, value: Boolean) { backing[key] = value }
      override fun remove(key: String) { backing.remove(key) }
      override fun clearAll() { backing.clear() }
    }

    val server = InAppMcp.start(port = 0) {
      logStartupBanner = false
    }
    server.registerKeyValueStore("app_flags", fakeStore)

    try {
      // prefs_get_all masks access_token automatically
      val (getCode, getBody) = postAction(server.port, "prefs_get_all", "{}")
      assertEquals(200, getCode)
      assertTrue(getBody.contains("onboarding_done"))
      assertTrue(getBody.contains("***REDACTED***"))
      assertFalse(getBody.contains("eyJ-super-secret"))

      // prefs_set writes typed boolean and int
      val (setBoolCode, _) = postAction(server.port, "prefs_set", """{"key":"onboarding_done","value":"true","type":"boolean"}""")
      assertEquals(200, setBoolCode)
      assertEquals(true, backing["onboarding_done"])

      val (setIntCode, _) = postAction(server.port, "prefs_set", """{"key":"retry_limit","value":"5","type":"int"}""")
      assertEquals(200, setIntCode)
      assertEquals(5, backing["retry_limit"])

      // prefs_remove deletes a single key
      val (rmCode, _) = postAction(server.port, "prefs_remove", """{"key":"retry_limit"}""")
      assertEquals(200, rmCode)
      assertNull(backing["retry_limit"])

      // clearAll blocked by default
      val (clearCode, clearBody) = postAction(server.port, "prefs_remove", """{"clearAll":true}""")
      assertEquals(400, clearCode)
      assertTrue(clearBody.contains("allowClearAll"))
      assertTrue(backing.isNotEmpty())
    } finally {
      server.stop()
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
}
