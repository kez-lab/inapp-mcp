package io.github.kezlab.inappmcp

/**
 * Self-contained RFC 8259 JSON parser and serializer so `:inapp-mcp-core`
 * requires zero third-party serialization dependencies (no Gson, Moshi, or kotlinx-serialization conflicts).
 */
internal object MiniJson {
  fun parse(text: String): Any? {
    val parser = Parser(text)
    val value = parser.parseValue()
    parser.skipWhitespace()
    if (!parser.isAtEnd()) {
      throw IllegalArgumentException("Unexpected trailing character at index ${parser.pos}")
    }
    return value
  }

  @Suppress("UNCHECKED_CAST")
  fun parseObject(text: String): Map<String, Any?> {
    val parsed = parse(text)
    if (parsed !is Map<*, *>) {
      throw IllegalArgumentException("Expected JSON object")
    }
    return parsed as Map<String, Any?>
  }

  fun stringify(value: Any?, pretty: Boolean = false): String {
    val sb = StringBuilder(256)
    writeValue(sb, value, pretty, indent = 0)
    return sb.toString()
  }

  private fun writeValue(sb: StringBuilder, value: Any?, pretty: Boolean, indent: Int) {
    when (value) {
      null -> sb.append("null")
      is Boolean -> sb.append(if (value) "true" else "false")
      is Number -> {
        val d = value.toDouble()
        if (d.isNaN() || d.isInfinite()) sb.append("null") else sb.append(value.toString())
      }
      is String -> writeString(sb, value)
      is Map<*, *> -> {
        sb.append('{')
        val entries = value.entries.toList()
        for (i in entries.indices) {
          val (k, v) = entries[i]
          if (i > 0) sb.append(',')
          if (pretty) {
            sb.append('\n')
            appendIndent(sb, indent + 2)
          }
          writeString(sb, k?.toString() ?: "null")
          sb.append(if (pretty) ": " else ":")
          writeValue(sb, v, pretty, indent + 2)
        }
        if (pretty && entries.isNotEmpty()) {
          sb.append('\n')
          appendIndent(sb, indent)
        }
        sb.append('}')
      }
      is Iterable<*> -> {
        sb.append('[')
        val list = value.toList()
        for (i in list.indices) {
          if (i > 0) sb.append(',')
          if (pretty) {
            sb.append('\n')
            appendIndent(sb, indent + 2)
          }
          writeValue(sb, list[i], pretty, indent + 2)
        }
        if (pretty && list.isNotEmpty()) {
          sb.append('\n')
          appendIndent(sb, indent)
        }
        sb.append(']')
      }
      is Array<*> -> writeValue(sb, value.toList(), pretty, indent)
      else -> writeString(sb, value.toString())
    }
  }

  private fun appendIndent(sb: StringBuilder, spaces: Int) {
    repeat(spaces) { sb.append(' ') }
  }

  private fun writeString(sb: StringBuilder, s: String) {
    sb.append('"')
    for (ch in s) {
      when (ch) {
        '"' -> sb.append("\\\"")
        '\\' -> sb.append("\\\\")
        '\b' -> sb.append("\\b")
        '\u000C' -> sb.append("\\f")
        '\n' -> sb.append("\\n")
        '\r' -> sb.append("\\r")
        '\t' -> sb.append("\\t")
        else -> {
          if (ch.code < 0x20) {
            sb.append("\\u")
            sb.append(ch.code.toString(16).padStart(4, '0'))
          } else {
            sb.append(ch)
          }
        }
      }
    }
    sb.append('"')
  }

  private class Parser(private val src: String) {
    var pos: Int = 0

    fun isAtEnd(): Boolean = pos >= src.length

    fun skipWhitespace() {
      while (pos < src.length && src[pos] in charArrayOf(' ', '\t', '\r', '\n')) {
        pos++
      }
    }

    fun parseValue(): Any? {
      skipWhitespace()
      if (isAtEnd()) throw IllegalArgumentException("Unexpected end of JSON")
      return when (val ch = src[pos]) {
        '{' -> parseObject()
        '[' -> parseArray()
        '"' -> parseString()
        't' -> parseLiteral("true", true)
        'f' -> parseLiteral("false", false)
        'n' -> parseLiteral("null", null)
        '-', in '0'..'9' -> parseNumber()
        else -> throw IllegalArgumentException("Unexpected character '$ch' at index $pos")
      }
    }

    private fun parseObject(): Map<String, Any?> {
      expect('{')
      val map = LinkedHashMap<String, Any?>()
      skipWhitespace()
      if (peek() == '}') {
        pos++
        return map
      }
      while (true) {
        skipWhitespace()
        val key = parseString()
        skipWhitespace()
        expect(':')
        val value = parseValue()
        map[key] = value
        skipWhitespace()
        when (peek()) {
          ',' -> pos++
          '}' -> {
            pos++
            return map
          }
          else -> throw IllegalArgumentException("Expected ',' or '}' at index $pos")
        }
      }
    }

    private fun parseArray(): List<Any?> {
      expect('[')
      val list = ArrayList<Any?>()
      skipWhitespace()
      if (peek() == ']') {
        pos++
        return list
      }
      while (true) {
        list.add(parseValue())
        skipWhitespace()
        when (peek()) {
          ',' -> pos++
          ']' -> {
            pos++
            return list
          }
          else -> throw IllegalArgumentException("Expected ',' or ']' at index $pos")
        }
      }
    }

    private fun parseString(): String {
      expect('"')
      val sb = StringBuilder()
      while (!isAtEnd()) {
        val ch = src[pos++]
        when (ch) {
          '"' -> return sb.toString()
          '\\' -> {
            if (isAtEnd()) throw IllegalArgumentException("Unterminated escape sequence")
            when (val esc = src[pos++]) {
              '"' -> sb.append('"')
              '\\' -> sb.append('\\')
              '/' -> sb.append('/')
              'b' -> sb.append('\b')
              'f' -> sb.append('\u000C')
              'n' -> sb.append('\n')
              'r' -> sb.append('\r')
              't' -> sb.append('\t')
              'u' -> {
                if (pos + 4 > src.length) throw IllegalArgumentException("Incomplete unicode escape")
                val hex = src.substring(pos, pos + 4)
                sb.append(hex.toInt(16).toChar())
                pos += 4
              }
              else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
            }
          }
          else -> sb.append(ch)
        }
      }
      throw IllegalArgumentException("Unterminated JSON string")
    }

    private fun parseNumber(): Number {
      val start = pos
      if (peek() == '-') pos++
      var isFloat = false
      while (!isAtEnd() && src[pos] in '0'..'9') pos++
      if (!isAtEnd() && src[pos] == '.') {
        isFloat = true
        pos++
        while (!isAtEnd() && src[pos] in '0'..'9') pos++
      }
      if (!isAtEnd() && (src[pos] == 'e' || src[pos] == 'E')) {
        isFloat = true
        pos++
        if (!isAtEnd() && (src[pos] == '+' || src[pos] == '-')) pos++
        while (!isAtEnd() && src[pos] in '0'..'9') pos++
      }
      val raw = src.substring(start, pos)
      return if (isFloat) {
        raw.toDouble()
      } else {
        raw.toLongOrNull() ?: raw.toDouble()
      }
    }

    private fun <T> parseLiteral(expected: String, result: T): T {
      if (!src.startsWith(expected, pos)) {
        throw IllegalArgumentException("Expected '$expected' at index $pos")
      }
      pos += expected.length
      return result
    }

    private fun expect(ch: Char) {
      if (isAtEnd() || src[pos] != ch) {
        throw IllegalArgumentException("Expected '$ch' at index $pos")
      }
      pos++
    }

    private fun peek(): Char? = if (pos < src.length) src[pos] else null
  }
}
