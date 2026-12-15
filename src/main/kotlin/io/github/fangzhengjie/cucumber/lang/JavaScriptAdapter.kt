package io.github.fangzhengjie.cucumber.lang

import io.github.fangzhengjie.cucumber.core.HookInfo
import io.github.fangzhengjie.cucumber.core.Language
import io.github.fangzhengjie.cucumber.core.LanguageAdapter
import io.github.fangzhengjie.cucumber.core.Literals
import io.github.fangzhengjie.cucumber.core.ParameterTypeSpec
import io.github.fangzhengjie.cucumber.core.PatternKind
import io.github.fangzhengjie.cucumber.core.Patterns
import io.github.fangzhengjie.cucumber.core.Snippets
import io.github.fangzhengjie.cucumber.core.StepDefinitionInfo
import java.util.Locale

/**
 * cucumber-js: `Given('cucumber expression', fn)` and `Given(/regex/, fn)`, also `defineStep`,
 * `this.Given` and TypeScript generics (`Given<World>(...)`).
 */
object JavaScriptAdapter : LanguageAdapter {

  private val CALL =
      Regex(
          """(?<![\w${'$'}.])(?:this\.)?(Given|When|Then|defineStep|Step)\s*(?:<[^<>()]*>)?\s*\(\s*""")
  private val TYPESCRIPT_FILE = Regex("""(?i).*\.(ts|tsx|mts|cts)${'$'}""")

  // cucumber-js's defineParameterType({ name: 'color', regexp: /red|blue/ }), optionally with a
  // TypeScript type argument.
  private val PARAMETER_TYPE = Regex("""defineParameterType\s*(?:<[^<>()]*>)?\s*\(\s*\{""")

  override fun language(): Language = Language.JAVASCRIPT

  override fun mayContainSteps(text: CharSequence): Boolean =
      CALL.containsMatchIn(text) ||
          PARAMETER_TYPE.containsMatchIn(text) ||
          HOOK.containsMatchIn(text)

  /**
   * cucumber-js's `defineParameterType({ name: 'color', regexp: /red|blue/ })`: the `name` and
   * `regexp` properties of the object literal, at its top level (a nested object, as in a
   * transformer, does not register). A name or regexp that is not a literal (a variable, ...)
   * cannot be resolved: the type is skipped. The `transformer` and the other properties do not
   * affect matching. The first registration of a name wins.
   */
  override fun parseParameterTypes(text: String): Map<String, String> {
    val types = LinkedHashMap<String, String>()
    for (spec in parseParameterTypeSpecs(text)) {
      types.putIfAbsent(spec.name, spec.regex)
    }
    return types
  }

  override fun parseParameterTypeSpecs(text: String): List<ParameterTypeSpec> {
    val specs = LinkedHashMap<String, ParameterTypeSpec>()
    for (m in PARAMETER_TYPE.findAll(text)) {
      if (Literals.inComment(text, m.range.first, "//", true, false, true)) {
        continue
      }
      val spec = parameterType(text, m.range.last) ?: continue
      specs.putIfAbsent(spec.name, spec)
    }
    return specs.values.toList()
  }

  /** The `defineParameterType({...})` object literal, [brace] the offset of its `{`. */
  private fun parameterType(text: String, brace: Int): ParameterTypeSpec? {
    val close = matchingBrace(text, brace) ?: return null
    var name: String? = null
    var regex: String? = null
    var useForSnippets: String? = null
    var preferForRegexMatch = false
    var depth = 0
    var parens = 0
    var i = brace + 1
    while (i < close) {
      val c = text[i]
      if (c == '"' || c == '\'' || c == '`') {
        i = literalAt(text, i) ?: return null
        continue
      }
      if (c == '/') {
        val skipped = literalAt(text, i) ?: return null
        i = if (skipped > i) skipped else i + 1
        continue
      }
      if (c == '{') {
        depth++
        i++
        continue
      }
      if (c == '}') {
        depth--
        i++
        continue
      }
      // Parentheses nest too: a typed transformer parameter
      // (transformer(name: string): Subject) must not read as a top-level property.
      if (c == '(') {
        parens++
        i++
        continue
      }
      if (c == ')') {
        parens--
        i++
        continue
      }
      if (!Character.isJavaIdentifierStart(c)) {
        i++
        continue
      }
      val start = i
      while (i < close && Character.isJavaIdentifierPart(text[i])) {
        i++
      }
      var j = i
      while (j < close && text[j].isWhitespace()) {
        j++
      }
      if (j < close && text[j] == ':' && depth == 0 && parens == 0) {
        val key = text.substring(start, i)
        j++
        while (j < close && text[j].isWhitespace()) {
          j++
        }
        when (key) {
          "name" -> name = stringAt(text, j)
          "regexp" -> regex = regexAt(text, j)
          // A regex literal or a string; anything else (a variable, ...) is ignored.
          "useForSnippets" -> useForSnippets = regexAt(text, j) ?: stringAt(text, j)
          "preferForRegexMatch" -> preferForRegexMatch = boolAt(text, j) ?: false
          else -> {}
        }
        i = j
      }
      // Otherwise (a value, an arrow function, ...): keep scanning from i.
    }
    val pattern = regex ?: return null
    val typeName = name ?: return null
    return ParameterTypeSpec(typeName, pattern, useForSnippets, preferForRegexMatch)
  }

  private val HOOK = Regex("""\b(BeforeAll|AfterAll|BeforeStep|AfterStep|Before|After)\s*\(""")

  /**
   * cucumber-js hooks: `Before(fn)`, `Before({ tags: '@smoke' }, fn)`, `After({ tags: ['@a', '@b']
   * }, fn)`, `BeforeStep({ tags: '@x' }, fn)`, ...; the tag expression selects the scenarios the
   * hook runs for.
   */
  override fun parseHooks(text: String): List<HookInfo> {
    val hooks = ArrayList<HookInfo>()
    for (m in HOOK.findAll(text)) {
      if (Literals.inComment(text, m.range.first, "//", true, false, true)) {
        continue
      }
      val keyword = m.groupValues[1]
      val open = m.range.last
      var i = open + 1
      while (i < text.length && text[i].isWhitespace()) {
        i++
      }
      when {
        i < text.length && isQuote(text[i]) ->
            Literals.javaScript(text, i)?.let {
              hooks.add(HookInfo(keyword, it.value, it.start, it.end))
            }
        i < text.length && text[i] == '{' ->
            tagsProperty(text, i)?.let {
              hooks.add(HookInfo(keyword, it.first, it.second.first, it.second.last))
            }
        else -> hooks.add(HookInfo(keyword, "", open))
      }
    }
    return hooks
  }

  private fun isQuote(c: Char): Boolean = c == '"' || c == '\'' || c == '`'

  /**
   * The `tags:` property of the object literal at [brace]: its text and the offset of its first
   * value, null when the object has no string tag list.
   */
  private fun tagsProperty(text: String, brace: Int): Pair<String, IntRange>? {
    val close = matchingBrace(text, brace) ?: return null
    var i = brace + 1
    var depth = 1
    while (i < close) {
      val c = text[i]
      if (isQuote(c)) {
        val literal = Literals.javaScript(text, i) ?: return null
        i = literal.end
        continue
      }
      if (c == '{') {
        depth++
        i++
        continue
      }
      if (c == '}') {
        depth--
        i++
        continue
      }
      if (depth == 1 && Character.isJavaIdentifierStart(c)) {
        val start = i
        while (i < close && Character.isJavaIdentifierPart(text[i])) {
          i++
        }
        if (text.substring(start, i) == "tags") {
          val tags = tagValue(text, i, close)
          if (tags != null) {
            return tags
          }
        }
        continue
      }
      i++
    }
    return null
  }

  /** The string or string-list value after [from], or null when there is none. */
  private fun tagValue(text: String, from: Int, close: Int): Pair<String, IntRange>? {
    var i = from
    // The caller stops at the `tags` identifier, so the colon comes first.
    while (i < close && (text[i].isWhitespace() || text[i] == ':')) {
      i++
    }
    if (i >= close) {
      return null
    }
    if (isQuote(text[i])) {
      val literal = Literals.javaScript(text, i) ?: return null
      return literal.value to (literal.start..literal.end)
    }
    if (text[i] != '[') {
      return null
    }
    val values = ArrayList<String>()
    var start = -1
    var end = -1
    i++
    while (i < close && text[i] != ']') {
      if (isQuote(text[i])) {
        val literal = Literals.javaScript(text, i) ?: return null
        if (start < 0) {
          start = literal.start
        }
        end = literal.end
        values.add(literal.value)
        i = literal.end
        continue
      }
      i++
    }
    if (values.isEmpty() || start < 0 || end < 0) {
      return null
    }
    return values.joinToString(" ") to (start..end)
  }

  /** The `true`/`false` literal at [start], null when it is not one. */
  private fun boolAt(text: String, start: Int): Boolean? {
    if (text.startsWith("true", start)) {
      return true
    }
    if (text.startsWith("false", start)) {
      return false
    }
    return null
  }

  /** The string literal at [start], null when it is not one (a variable, ...). */
  private fun stringAt(text: String, start: Int): String? {
    if (start >= text.length) {
      return null
    }
    val c = text[start]
    if (c != '"' && c != '\'') {
      return null
    }
    return Literals.javaScript(text, start)?.value
  }

  /** The JS regex literal at [start] as a Java regex, null when it is not one. */
  private fun regexAt(text: String, start: Int): String? {
    if (start >= text.length || text[start] != '/') {
      return null
    }
    val literal = Literals.regex(text, start) ?: return null
    // The flags are the letters Literals.regex consumed after the closing slash; only the ones
    // Java has a counterpart for are kept.
    var flagsStart = literal.end
    while (flagsStart > literal.start + 1 && Character.isLetter(text[flagsStart - 1])) {
      flagsStart--
    }
    val flags = text.substring(flagsStart, literal.end).filter { it in "ims" }
    val prefix = if (flags.isEmpty()) "" else "(?$flags)"
    return prefix + literal.value
  }

  /**
   * The offset just after the literal at [start] (a string, template, comment or regex), or [start]
   * itself when none begins there. Null when one is unterminated.
   */
  private fun literalAt(text: String, start: Int): Int? {
    val c = text[start]
    if (c == '"' || c == '\'') {
      return Literals.javaScript(text, start)?.end
    }
    if (c == '`') {
      var i = start + 1
      while (i < text.length) {
        if (text[i] == '\\') {
          i += 2
        } else if (text[i] == '`') {
          return i + 1
        } else {
          i++
        }
      }
      return null
    }
    if (text.startsWith("//", start)) {
      val newline = text.indexOf('\n', start)
      return if (newline < 0) text.length else newline
    }
    if (text.startsWith("/*", start)) {
      val close = text.indexOf("*/", start)
      return if (close < 0) text.length else close + 2
    }
    if (c == '/' && regexMayStart(text, start)) {
      return Literals.regex(text, start)?.end
    }
    return start
  }

  /**
   * The offset of the `}` matching the `{` at [open], null when unterminated. Strings, templates,
   * comments and regexes are skipped, so a brace inside one does not end the object early.
   */
  private fun matchingBrace(text: String, open: Int): Int? {
    var depth = 0
    var i = open
    while (i < text.length) {
      val c = text[i]
      if (c == '{') {
        depth++
        i++
      } else if (c == '}') {
        depth--
        if (depth == 0) {
          return i
        }
        i++
      } else {
        val skipped = literalAt(text, i) ?: return null
        i = if (skipped > i) skipped else i + 1
      }
    }
    return null
  }

  /** Whether a `/` at [start] begins a regex rather than a division (what precedes it). */
  private fun regexMayStart(text: String, start: Int): Boolean {
    var i = start - 1
    while (i >= 0 && text[i].isWhitespace()) {
      i--
    }
    if (i < 0) {
      return true
    }
    return text[i] in ":,([{>=|&!?;+*-%"
  }

  override fun parse(text: String): List<StepDefinitionInfo> {
    val steps = ArrayList<StepDefinitionInfo>()
    for (call in CALL.findAll(text)) {
      if (Literals.inComment(text, call.range.first, "//", true, false, true)) {
        continue
      }
      val end = call.range.last + 1
      val regex = end < text.length && text[end] == '/'
      val literal =
          (if (regex) Literals.regex(text, end) else Literals.javaScript(text, end)) ?: continue
      val kind = if (regex) PatternKind.REGEX else PatternKind.CUCUMBER_EXPRESSION
      val keyword = call.groupValues[1].lowercase(Locale.ROOT)
      steps.add(
          StepDefinitionInfo.of(
              Language.JAVASCRIPT,
              if (keyword == "definestep") "step" else keyword,
              kind,
              literal.value,
              Patterns.toRegex(kind, literal.value),
              literal.start))
    }
    return steps
  }

  override fun snippet(
      request: Snippets.Request,
      fileText: String,
      fileName: String
  ): Snippets.Snippet {
    val typeScript = fileName.matches(TYPESCRIPT_FILE)
    val parameters = ArrayList<String>()
    val names = Snippets.argumentNames(request)
    val types = request.parameterTypes()
    for (i in names.indices) {
      val type =
          if (types[i] == Snippets.PartType.INT || types[i] == Snippets.PartType.FLOAT) "number"
          else "string"
      parameters.add(if (typeScript) names[i] + ": " + type else names[i])
    }
    if (request.docString) {
      parameters.add(if (typeScript) "docString: string" else "docString")
    }
    if (request.dataTable) {
      parameters.add(if (typeScript) "dataTable: DataTable" else "dataTable")
    }
    val code =
        Snippets.capitalized(request.keyword) +
            "('" +
            Snippets.escape(Snippets.cucumberExpression(request), '\'') +
            "', async function (" +
            parameters.joinToString(", ") +
            ") {\n  return 'pending';\n});\n"
    return Snippets.Snippet.of(Snippets.separated(fileText, fileText.length, code), fileText.length)
  }
}
