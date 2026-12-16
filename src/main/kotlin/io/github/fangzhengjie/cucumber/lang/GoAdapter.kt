package io.github.fangzhengjie.cucumber.lang

import io.github.fangzhengjie.cucumber.core.Language
import io.github.fangzhengjie.cucumber.core.LanguageAdapter
import io.github.fangzhengjie.cucumber.core.Literals
import io.github.fangzhengjie.cucumber.core.PatternKind
import io.github.fangzhengjie.cucumber.core.Patterns
import io.github.fangzhengjie.cucumber.core.Snippets
import io.github.fangzhengjie.cucumber.core.StepDefinitionInfo
import java.util.Locale

/**
 * Go step definitions, always regexes:
 * - godog: ``ctx.Step(`^regex$`, handler)`` and `.Given/.When/.Then`;
 * - gocuke: explicit ``runner.Step(`regex`, (*suite).M)``, and otherwise the methods of its suite
 *   type, which gocuke binds by name (`I have 5 cukes` calls `IHaveCukes`);
 * - GoBDD: ``suite.AddStep(`I add {int} and {int}`, add)`` with its `{int}`, `{float}`, `{word}`
 *   and `{text}` placeholders, and `AddRegexStep(regexp.MustCompile(...), ...)`.
 */
object GoAdapter : LanguageAdapter {

  private val CALL =
      Regex(
          """\.\s*(Step|Given|When|Then|AddStep|AddRegexStep)\s*\(\s*(?:regexp\.MustCompile\s*\(\s*)?""")

  private val GOCUKE_IMPORT = Regex(""""github\.com/regen-network/gocuke"""")

  /** A struct embedding `gocuke.TestingT`, or the type handed to `gocuke.NewRunner`. */
  private val GOCUKE_SUITE =
      listOf(
          Regex("""type\s+(\w+)\s+struct\s*\{[^}]*?\bgocuke\.TestingT\b"""),
          Regex("""gocuke\.NewRunner\s*\(\s*\w+\s*,\s*&?(\w+)\s*\{"""))

  /** `func (s *suite) Name(` — group 1 is the receiver type, group 2 the method. */
  private val METHOD = Regex("""func\s*\(\s*\w*\s*\*?\s*(\w+)\s*\)\s*(\p{Lu}\w*)\s*\(""")

  /** gocuke's lifecycle methods, which are never steps. */
  private val GOCUKE_HOOKS = setOf("Before", "After", "BeforeStep", "AfterStep")

  /** GoBDD's built-in placeholders (gobdd.go, NewSuite). */
  private val GOBDD_PLACEHOLDERS =
      mapOf(
          "{int}" to """(-?\d+)""",
          "{float}" to """([-+]?\d*\.?\d+)""",
          "{word}" to """([^\s]+)""",
          "{text}" to """(?:"([^"\\]*(?:\\.[^"\\]*)*)"|'([^'\\]*(?:\\.[^'\\]*)*)')""")

  /** `func X(ctx *godog.ScenarioContext) {}` — group 1 is the context parameter name. */
  private val INITIALIZER =
      Regex("""func\s+\w+\s*\(\s*(\w+)\s+\*godog\.ScenarioContext\s*\)\s*\{""")

  private val CTX_PREFIX = Regex("^ctx")

  override fun language(): Language = Language.GO

  override fun mayContainSteps(text: CharSequence): Boolean =
      CALL.containsMatchIn(text) || GOCUKE_IMPORT.containsMatchIn(text)

  override fun parse(text: String): List<StepDefinitionInfo> {
    val steps = ArrayList<StepDefinitionInfo>()
    for (call in CALL.findAll(text)) {
      if (Literals.inComment(text, call.range.first, "//", true, false, false)) {
        continue
      }
      val literal = Literals.go(text, call.range.last + 1)
      if (literal != null) {
        val name = call.groupValues[1]
        val regex =
            if (name == "AddStep") {
              GOBDD_PLACEHOLDERS.entries.fold(literal.value) { r, (from, to) ->
                r.replace(from, to)
              }
            } else {
              literal.value
            }
        steps.add(
            StepDefinitionInfo.of(
                Language.GO,
                if (name.startsWith("Add")) "step" else name.lowercase(Locale.ROOT),
                PatternKind.REGEX,
                literal.value,
                Patterns.normalizeRegex(regex),
                literal.start))
      }
    }
    steps.addAll(gocukeMethods(text))
    steps.sortBy { it.offset }
    return steps
  }

  /** The gocuke suite types declared in `text`. */
  private fun gocukeSuites(text: String): Set<String> {
    if (!GOCUKE_IMPORT.containsMatchIn(text)) {
      return emptySet()
    }
    return GOCUKE_SUITE.flatMapTo(LinkedHashSet()) { regex ->
      regex.findAll(text).map { it.groupValues[1] }
    }
  }

  /**
   * The suite methods gocuke binds by name. A method registered with an explicit `Step` is left to
   * that registration.
   */
  private fun gocukeMethods(text: String): List<StepDefinitionInfo> {
    val suites = gocukeSuites(text)
    if (suites.isEmpty()) {
      return emptyList()
    }
    val methods = ArrayList<StepDefinitionInfo>()
    for (m in METHOD.findAll(text)) {
      val name = m.groupValues[2]
      if (m.groupValues[1] !in suites ||
          name in GOCUKE_HOOKS ||
          Regex("""\)\s*\.\s*${Regex.escape(name)}\b""").containsMatchIn(text) ||
          Literals.inComment(text, m.range.first, "//", true, false, false)) {
        continue
      }
      val offset = m.range.first + m.value.lastIndexOf(name)
      methods.add(
          StepDefinitionInfo.of(
              Language.GO, "step", PatternKind.REGEX, name, gocukeRegex(name), offset))
    }
    return methods
  }

  /**
   * The step texts gocuke binds to method `name` (its guess.go): numbers and quoted strings are
   * arguments, punctuation is dropped, and each remaining word is capitalized and joined. The words
   * of `name` start at its upper-case letters; a digit may also start one.
   */
  internal fun gocukeRegex(name: String): String {
    val argument = """(?:-?\d+(?:\.\d+)?|"[^"]*"|'[^']*'|[^\p{L}\p{N}\s]+)"""
    val skipped = """(?:$argument\s+)*"""
    val punctuation = """[^\p{L}\p{N}\s]*"""
    val words = name.split(Regex("""(?=\p{Lu})""")).filter { it.isNotEmpty() }
    val regex = StringBuilder("^\\s*").append(skipped)
    for ((index, word) in words.withIndex()) {
      if (index > 0) {
        regex.append("\\s+").append(skipped)
      }
      for ((i, c) in word.withIndex()) {
        if (i > 0 && c.isDigit() && word[i - 1].isLetter()) {
          regex.append("(?:\\s+").append(skipped).append(")?")
        }
        regex.append(punctuation)
        val lower = c.lowercaseChar()
        val upper = c.uppercaseChar()
        regex.append(if (lower == upper) Regex.escape(c.toString()) else "[" + lower + upper + "]")
      }
      regex.append(punctuation)
    }
    return regex.append("""(?:\s+$argument)*\s*$""").toString()
  }

  override fun snippet(
      request: Snippets.Request,
      fileText: String,
      fileName: String
  ): Snippets.Snippet {
    gocukeSuites(fileText).firstOrNull()?.let { suite ->
      return gocukeSnippet(request, fileText, suite)
    }
    val regex = Snippets.regex(request)
    val pattern = if (regex.contains("`")) "\"" + Snippets.escape(regex, '"') + "\"" else "`$regex`"
    val name = Snippets.camelName(request)
    val parameters = ArrayList<String>()
    val names = Snippets.argumentNames(request)
    val types = request.parameterTypes()
    for (i in names.indices) {
      parameters.add(names[i] + " " + goType(types[i]))
    }
    if (request.docString) {
      parameters.add("docString *godog.DocString")
    }
    if (request.dataTable) {
      parameters.add("table *godog.Table")
    }
    val function =
        "func " +
            name +
            "(" +
            parameters.joinToString(", ") +
            ") error {\n\treturn godog.ErrPending\n}\n"
    val registration = "ctx.Step($pattern, $name)"
    val end = fileText.length
    val initializer = INITIALIZER.find(fileText)
    val close = if (initializer != null) matchingBrace(fileText, initializer.range.last) else -1
    if (initializer == null || close < 0) {
      // No scenario initializer to register in: say where the handler must be registered.
      val code = "// Register in the scenario initializer: $registration\n$function"
      return Snippets.Snippet.of(Snippets.separated(fileText, end, code), end)
    }
    val context = initializer.groupValues[1]
    val lineStart = fileText.lastIndexOf('\n', close - 1) + 1
    val register =
        Snippets.Edit(lineStart, "\t" + CTX_PREFIX.replaceFirst(registration, context) + "\n")
    val handler = Snippets.Edit(end, Snippets.separated(fileText, end, function))
    return Snippets.Snippet(listOf(register, handler), 1)
  }

  /** Index of the brace closing the one at `open`, skipping strings; -1 if unbalanced. */
  private fun matchingBrace(text: String, open: Int): Int {
    var depth = 0
    var i = open
    while (i < text.length) {
      val c = text[i]
      if (c == '\'') {
        // Rune literal: honor the \' escape so '\'' does not end it at the first quote.
        var j = i + 1
        while (j < text.length && text[j] != '\'') {
          j += if (text[j] == '\\') 2 else 1
        }
        if (j >= text.length) {
          return -1
        }
        i = j
      } else if (c == '"' || c == '`') {
        val literal = Literals.go(text, i)
        val end = literal?.end ?: (text.indexOf(c, i + 1) + 1)
        if (end <= 0) {
          return -1
        }
        i = end - 1
      } else if (c == '{') {
        depth++
      } else if (c == '}' && --depth == 0) {
        return i
      }
      i++
    }
    return -1
  }

  /** A gocuke suite method named the way gocuke looks it up, like its own suggestion. */
  private fun gocukeSnippet(
      request: Snippets.Request,
      fileText: String,
      suite: String,
  ): Snippets.Snippet {
    val name = StringBuilder()
    val types = ArrayList<String>()
    for (part in request.parts) {
      when (part.type) {
        Snippets.PartType.TEXT ->
            for (word in part.text.split(' ')) {
              val letters = word.filter { it.isLetterOrDigit() }
              if (letters.isNotEmpty()) {
                name.append(letters[0].uppercaseChar()).append(letters.substring(1).lowercase())
              }
            }
        Snippets.PartType.INT -> types.add("int64")
        Snippets.PartType.FLOAT -> types.add("*apd.Decimal")
        else -> types.add("string")
      }
    }
    if (request.dataTable) {
      types.add("gocuke.DataTable")
    } else if (request.docString) {
      types.add("gocuke.DocString")
    }
    val parameters = types.withIndex().joinToString(", ") { (i, type) -> "${'a' + i} $type" }
    val code =
        "func (s *$suite) ${name.ifEmpty { "Step" }}($parameters) {\n\tpanic(\"PENDING\")\n}\n"
    return Snippets.Snippet.of(Snippets.separated(fileText, fileText.length, code), fileText.length)
  }

  private fun goType(type: Snippets.PartType): String =
      when (type) {
        Snippets.PartType.INT -> "int"
        Snippets.PartType.FLOAT -> "float64"
        else -> "string"
      }
}
