package io.github.fangzhengjie.cucumber.core

import java.util.regex.Pattern

/** Converts each pattern dialect to a Java regex used to match feature step text. */
object Patterns {

  private val EXPRESSION_PARAMETER: Pattern = Pattern.compile("\\{([^{}]*)}")
  private val PARSE_FIELD: Pattern = Pattern.compile("(?<!\\{)\\{([^{}:]*)(?::[^{}]*)?}")
  private val REGEX_GROUP: Pattern =
      Pattern.compile("(?<!\\\\)\\((?:\\?<([A-Za-z]\\w*)>|\\?P<(\\w+)>|(?!\\?))")
  private val PYTHON_BACKREFERENCE: Pattern = Pattern.compile("\\(\\?P=(\\w+)\\)")

  @JvmStatic
  fun toRegex(
      kind: PatternKind,
      pattern: String,
      customTypes: Map<String, String> = emptyMap(),
  ): String =
      when (kind) {
        PatternKind.EXACT -> "^" + Pattern.quote(pattern) + "\$"
        PatternKind.CUCUMBER_EXPRESSION -> cucumberExpression(pattern, customTypes)
        PatternKind.PARSE_FORMAT -> parseFormat(pattern)
        PatternKind.REGEX -> normalizeRegex(pattern)
      }

  /** Python / Go named groups in Java syntax. */
  @JvmStatic
  fun normalizeRegex(regex: String): String =
      PYTHON_BACKREFERENCE.matcher(regex.replace("(?P<", "(?<")).replaceAll("\\\\k<\$1>")

  /** A regex that must match the whole step (frameworks using full-match semantics). */
  @JvmStatic
  fun fullMatch(regex: String): String {
    val normalized = normalizeRegex(regex)
    val anchoredStart = normalized.startsWith("^") || normalized.startsWith("\\A")
    val anchoredEnd =
        (normalized.endsWith("\$") && !normalized.endsWith("\\\$")) || normalized.endsWith("\\z")
    return if (anchoredStart && anchoredEnd) normalized else "^(?:$normalized)\$"
  }

  @JvmStatic
  fun parameterNames(kind: PatternKind, pattern: String): List<String> {
    val names = ArrayList<String>()
    when (kind) {
      PatternKind.CUCUMBER_EXPRESSION -> {
        val m = EXPRESSION_PARAMETER.matcher(pattern)
        while (m.find()) {
          names.add(if (m.group(1).isEmpty()) "arg" + names.size else m.group(1))
        }
      }
      PatternKind.PARSE_FORMAT -> {
        val m = PARSE_FIELD.matcher(pattern)
        while (m.find()) {
          names.add(if (m.group(1).isEmpty()) "arg" + names.size else m.group(1))
        }
      }
      PatternKind.REGEX -> {
        val m = REGEX_GROUP.matcher(pattern)
        while (m.find()) {
          val name: String? = if (m.group(1) != null) m.group(1) else m.group(2)
          names.add(name ?: ("arg" + names.size))
        }
      }
      PatternKind.EXACT -> {}
    }
    return names
  }

  /**
   * The regex of one `{type}` parameter. A custom type (as registered through cucumber's
   * `@ParameterType` / `defineParameterType`) wins over the built-in types and may even replace
   * one; its regex is wrapped so the parameter stays exactly one capture group. An unknown type
   * matches anything.
   *
   * `{float}` is the official cucumber-expressions regex: an optional sign, no trailing `.` and an
   * upper-case `E` exponent only. Cucumber-JVM additionally accepts its locale's digit grouping
   * (`1,000.1`, or `1.000,1` in French); the locale is runtime configuration, so it is left out.
   */
  private fun expressionParameter(type: String, customTypes: Map<String, String>): String =
      customTypes[type]?.let { "((?:$it))" }
          ?: when (type) {
            "int",
            "byte",
            "short",
            "long",
            "biginteger" -> "(-?\\d+)"
            "float",
            "double",
            "bigdecimal" -> "([-+]?(?:\\d+(?:\\.\\d+)?|\\.\\d+)(?:E[-+]?\\d+)?)"
            "word" -> "([^\\s]+)"
            "string" -> "(\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*')"
            else -> "(.*)"
          }

  /**
   * A Cucumber Expression as an anchored regex. [customTypes] maps a parameter type name to its
   * regex (see [expressionParameter]).
   *
   * Like the official grammar, an alternation (`a/b`) is bounded by whitespace and by parameters:
   * `{int}st/nd/rd/th` alternates only the suffix, and `a/i{int}n/y` is `(a|i){int}(n|y)`.
   *
   * Invalid expressions are not rejected, which is safer than failing a real step definition:
   * parameters substitute inside an optional group (`( ... )`), where nested groups and slashes
   * stay literal text, and empty alternatives or optionals are kept.
   */
  @JvmStatic
  fun cucumberExpression(
      expression: String,
      customTypes: Map<String, String> = emptyMap(),
  ): String {
    val regex = StringBuilder("^")
    val alternatives = ArrayList<String>()
    val piece = StringBuilder()
    var i = 0
    while (i < expression.length) {
      val c = expression[i]
      if (c == '\\' && i + 1 < expression.length) {
        piece.append(Pattern.quote(expression[i + 1].toString()))
        i += 2
      } else if (c == '{' && expression.indexOf('}', i) > 0) {
        val close = expression.indexOf('}', i)
        flushWord(regex, alternatives, piece)
        regex.append(expressionParameter(expression.substring(i + 1, close), customTypes))
        i = close + 1
      } else if (c == '(' && matchingParen(expression, i) > 0) {
        piece.append("(?:").append(optionalGroup(expression, i, customTypes)).append(")?")
        i = matchingParen(expression, i) + 1
      } else if (c == '/') {
        alternatives.add(piece.toString())
        piece.setLength(0)
        i++
      } else if (Character.isWhitespace(c)) {
        flushWord(regex, alternatives, piece)
        regex.append(Pattern.quote(c.toString()))
        i++
      } else {
        piece.append(Pattern.quote(c.toString()))
        i++
      }
    }
    flushWord(regex, alternatives, piece)
    return regex.append('$').toString()
  }

  /**
   * Index of the `)` that closes the `(` at [open], or -1 when there is none. `{...}` parameters
   * and escapes are opaque, so a parenthesis inside either does not nest the group.
   */
  private fun matchingParen(text: String, open: Int): Int {
    var depth = 0
    var i = open
    while (i < text.length) {
      when (val c = text[i]) {
        '\\' -> i++
        '{' -> i = text.indexOf('}', i).let { if (it < 0) text.length else it }
        '(' -> depth++
        ')' ->
            if (--depth == 0) {
              return i
            }
      }
      i++
    }
    return -1
  }

  /**
   * The regex of an optional group's content: parameters substitute as everywhere, while nested
   * parentheses and slashes stay literal text (the official grammar rejects both, this stays
   * lenient instead of failing the whole expression).
   */
  private fun optionalGroup(
      text: String,
      open: Int,
      customTypes: Map<String, String>,
  ): String {
    val close = matchingParen(text, open)
    val content = StringBuilder()
    var i = open + 1
    while (i < close) {
      val c = text[i]
      if (c == '\\' && i + 1 < close) {
        content.append(Pattern.quote(text[i + 1].toString()))
        i += 2
        continue
      }
      val parameterEnd = text.indexOf('}', i)
      if (c == '{' && parameterEnd in (i + 1) until close) {
        content.append(expressionParameter(text.substring(i + 1, parameterEnd), customTypes))
        i = parameterEnd + 1
        continue
      }
      content.append(Pattern.quote(c.toString()))
      i++
    }
    return content.toString()
  }

  private fun flushWord(
      regex: StringBuilder,
      alternatives: MutableList<String>,
      piece: StringBuilder,
  ) {
    if (alternatives.isEmpty()) {
      regex.append(piece)
    } else {
      alternatives.add(piece.toString())
      regex.append("(?:").append(alternatives.joinToString("|")).append(')')
      alternatives.clear()
    }
    piece.setLength(0)
  }

  private fun parseType(spec: String): String {
    val type = if (spec.isEmpty()) ' ' else spec[spec.length - 1]
    return when (type) {
      'd',
      'n',
      'b',
      'o' -> "(-?\\d+)"
      'x',
      'X' -> "([0-9a-fA-F]+)"
      'f',
      'F',
      'e',
      'E',
      'g',
      'G',
      '%' -> "(-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)"
      'w' -> "(\\w+)"
      'W' -> "(\\W+)"
      's' -> "(\\s+)"
      'S' -> "(\\S+)"
      'l' -> "([a-z]+)"
      else -> "(.+?)"
    }
  }

  /** A Python `parse` format as an anchored regex (`parse` matches the whole text). */
  @JvmStatic
  fun parseFormat(format: String): String {
    val regex = StringBuilder("^")
    var i = 0
    while (i < format.length) {
      val c = format[i]
      if ((c == '{' || c == '}') && i + 1 < format.length && format[i + 1] == c) {
        regex.append(Pattern.quote(c.toString()))
        i += 2
      } else if (c == '{' && format.indexOf('}', i) > 0) {
        val close = format.indexOf('}', i)
        val field = format.substring(i + 1, close)
        val colon = field.indexOf(':')
        regex.append(parseType(if (colon < 0) "" else field.substring(colon + 1)))
        i = close + 1
      } else {
        var j = i + 1
        while (j < format.length && format[j] != '{' && format[j] != '}') {
          j++
        }
        regex.append(Pattern.quote(format.substring(i, j)))
        i = j
      }
    }
    return regex.append('$').toString()
  }
}
