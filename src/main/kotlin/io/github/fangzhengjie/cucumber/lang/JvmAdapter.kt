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
import io.github.fangzhengjie.cucumber.core.StepWords
import java.util.Locale

/**
 * cucumber-jvm for Java and Kotlin (`@Given("...")` annotations and java8/Kotlin lambda
 * `Given("...") { }`) and cucumber-groovy (`Given(~/regex/) { }`).
 *
 * Strings follow cucumber-jvm: `^...` or `...$` (or `/.../`) is a regex, anything else a Cucumber
 * Expression.
 */
class JvmAdapter private constructor(private val language: Language) : LanguageAdapter {

  override fun language(): Language = language

  override fun mayContainSteps(text: CharSequence): Boolean =
      StepWords.containsCall(text.toString(), CALL_WORDS, ".@$") ||
          ANNOTATION.containsMatchIn(text) ||
          PARAMETER_TYPE.containsMatchIn(text) ||
          LAMBDA_PARAMETER_TYPE.containsMatchIn(text) ||
          HOOK.containsMatchIn(text) ||
          LAMBDA_HOOK.containsMatchIn(text)

  override fun parse(text: String): List<StepDefinitionInfo> {
    val steps = ArrayList<StepDefinitionInfo>()
    for (syntax in listOf(ANNOTATION, CALL)) {
      for (m in syntax.findAll(text)) {
        if (!Literals.inComment(
            text, m.range.first, "//", true, false, language == Language.GROOVY)) {
          val step = step(text, m.groupValues[1], m.range.last + 1)
          if (step != null) {
            steps.add(step)
          }
        }
      }
    }
    steps.sortBy { it.offset }
    return steps
  }

  /**
   * cucumber-jvm's `@ParameterType("regexp")` and `@ParameterType(value = "...", name = "...")`:
   * the positional (or `value`) argument is the regexp, the type name defaults to the name of the
   * annotated method. A regexp or name that is not a string literal (a constant reference) cannot
   * be resolved: the type is skipped. The first registration of a name wins.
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
      if (Literals.inComment(text, m.range.first, "//", true, false, language == Language.GROOVY)) {
        continue
      }
      val type = parameterType(text, m.range.last) ?: continue
      specs.putIfAbsent(
          type.name,
          ParameterTypeSpec(
              type.name, type.regex, null, type.preferForRegexMatch, type.useForSnippets))
    }
    for (m in LAMBDA_PARAMETER_TYPE.findAll(text)) {
      if (Literals.inComment(text, m.range.first, "//", true, false, language == Language.GROOVY)) {
        continue
      }
      val open = text.indexOf('(', m.range.first)
      val close = matchingParen(text, open) ?: continue
      val arguments = splitArguments(text.substring(open + 1, close)).map { it.trim() }
      val name = arguments.getOrNull(0)?.let { stringLiteral(it) } ?: continue
      val regex = arguments.getOrNull(1)?.let { stringLiteral(it) } ?: continue
      specs.putIfAbsent(name, ParameterTypeSpec(name, regex))
    }
    return specs.values.toList()
  }

  /**
   * The lambda registration of cucumber-java8, Kotlin and Scala (`ParameterType("book", ".*",
   * transformer)`, `ParameterType("book", ".*") { ... }`): name and regex are the first two
   * arguments.
   */
  private val LAMBDA_PARAMETER_TYPE = Regex("""(?<![\w.@${'$'}])ParameterType\s*\(\s*(?=")""")

  /** The `@ParameterType(...)` annotation, [open] the offset of its opening parenthesis. */
  private fun parameterType(text: String, open: Int): ParameterType? {
    val close = matchingParen(text, open) ?: return null
    var name: String? = null
    var regex: String? = null
    var useForSnippets = true
    var preferForRegexMatch = false
    for (argument in splitArguments(text.substring(open + 1, close))) {
      val trimmed = argument.trim()
      if (trimmed.isEmpty()) {
        continue
      }
      val separator = topLevelSeparator(trimmed)
      val key = if (separator < 0) null else trimmed.substring(0, separator).trim()
      val value = if (separator < 0) trimmed else trimmed.substring(separator + 1).trim()
      when (key) {
        // The positional argument is `value`, the regexp.
        null,
        "value" -> regex = stringLiteral(value) ?: return null
        "name" -> name = stringLiteral(value) ?: return null
        // These two do not affect matching, only snippet generation and priority; a value that
        // is not a literal keeps the default.
        "useForSnippets" -> useForSnippets = booleanLiteral(value) ?: useForSnippets
        "preferForRegexMatch" -> preferForRegexMatch = booleanLiteral(value) ?: preferForRegexMatch
        else -> {}
      }
    }
    val pattern = regex ?: return null
    val typeName = name ?: methodNameAfter(text, close + 1) ?: return null
    return ParameterType(typeName, pattern, useForSnippets, preferForRegexMatch)
  }

  /** The `true`/`false` literal, null for anything else (a constant, ...). */
  private fun booleanLiteral(value: String): Boolean? =
      when (value.trim()) {
        "true" -> true
        "false" -> false
        else -> null
      }

  private val HOOK =
      Regex(
          """@\s*(?:[A-Za-z_]\w*\.)*(BeforeAll|AfterAll|BeforeStep|AfterStep|Before|After)\b\s*\(?""")

  /** cucumber-java8 / Kotlin / Scala lambda hooks: `Before("@tag", ...)`, `After(arrayOf(...))`. */
  private val LAMBDA_HOOK =
      Regex("""(?<![\w.@${'$'}])(BeforeStep|AfterStep|Before|After)\s*\(\s*(?=["']|arrayOf\s*\()""")

  /**
   * `@Before("@tag")`, `@Before({"@a", "@b"})`, `@BeforeStep("@tag")`, ...: the tag expression
   * selects the scenarios. Lambda hooks count when their first argument is the tag expression
   * (`Before("@tag", ...)`, Kotlin `After(arrayOf("@tag")) { }`, Scala `Before("@tag") { }`); the
   * string literals of the hook body never do.
   */
  override fun parseHooks(text: String): List<HookInfo> {
    val hooks = ArrayList<HookInfo>()
    for (m in LAMBDA_HOOK.findAll(text)) {
      if (Literals.inComment(text, m.range.first, "//", true, false, language == Language.GROOVY)) {
        continue
      }
      val start = m.range.last + 1
      val literals =
          if (text.startsWith("arrayOf", start)) {
            val open = text.indexOf('(', start)
            val close = matchingParen(text, open) ?: continue
            stringLiterals(text, open + 1, close)
          } else {
            listOfNotNull(literalAt(text, start))
          }
      if (literals.isNotEmpty()) {
        hooks.add(
            HookInfo(
                m.groupValues[1],
                literals.joinToString(" ") { it.value },
                literals.first().start,
                literals.last().end))
      }
    }
    for (m in HOOK.findAll(text)) {
      if (Literals.inComment(text, m.range.first, "//", true, false, language == Language.GROOVY)) {
        continue
      }
      val keyword = m.groupValues[1]
      val open = m.range.last
      if (text.getOrNull(open) != '(') {
        hooks.add(HookInfo(keyword, "", open))
        continue
      }
      val close = matchingParen(text, open) ?: continue
      val literals = stringLiterals(text, open + 1, close)
      if (literals.isEmpty()) {
        hooks.add(HookInfo(keyword, "", m.range.last))
      } else {
        hooks.add(
            HookInfo(
                keyword,
                literals.joinToString(" ") { it.value },
                literals.first().start,
                literals.last().end))
      }
    }
    return hooks
  }

  /** The string literals in `text[start, end)`, in order. */
  private fun stringLiterals(text: String, start: Int, end: Int): List<Literals.Literal> {
    val literals = ArrayList<Literals.Literal>()
    var i = start
    while (i < end) {
      val c = text[i]
      if (c == '"' || c == '\'') {
        val literal = literalAt(text, i)
        if (literal != null) {
          literals.add(literal)
          i = literal.end
          continue
        }
      }
      i++
    }
    return literals
  }

  /** The string literal at [position], with the language's quoting rules. */
  private fun literalAt(text: String, position: Int): Literals.Literal? =
      when (language) {
        Language.KOTLIN -> Literals.kotlin(text, position)
        Language.GROOVY -> Literals.groovy(text, position)
        else -> Literals.java(text, position)
      }

  /** The value of a string literal argument, null when it is not a literal (a constant, ...). */
  private fun stringLiteral(value: String): String? {
    if (!value.startsWith("\"")) {
      return null
    }
    return when (language) {
      Language.KOTLIN -> Literals.kotlin(value, 0)
      Language.GROOVY -> Literals.groovy(value, 0)
      else -> Literals.java(value, 0)
    }?.value
  }

  /** The offset of an argument's `key =` separator, or -1 for a positional argument. */
  private fun topLevelSeparator(argument: String): Int {
    var depth = 0
    var i = 0
    while (i < argument.length) {
      val c = argument[i]
      when {
        c == '(' || c == '[' || c == '{' -> depth++
        c == ')' || c == ']' || c == '}' -> depth--
        c == '=' && depth == 0 -> return i
        c == '"' || c == '\'' -> i = (skipLiteral(argument, i) ?: return -1) - 1
        else -> {}
      }
      i++
    }
    return -1
  }

  /** The comma-separated arguments of an annotation, split at nesting depth zero. */
  private fun splitArguments(arguments: String): List<String> {
    val parts = ArrayList<String>()
    var depth = 0
    var start = 0
    var i = 0
    while (i < arguments.length) {
      val c = arguments[i]
      when {
        c == '(' || c == '[' || c == '{' -> depth++
        c == ')' || c == ']' || c == '}' -> depth--
        c == ',' && depth == 0 -> {
          parts.add(arguments.substring(start, i))
          start = i + 1
        }
        c == '"' || c == '\'' -> i = (skipLiteral(arguments, i) ?: return parts) - 1
        else -> {}
      }
      i++
    }
    parts.add(arguments.substring(start))
    return parts
  }

  /** The offset just after the string or char literal at [start], null when unterminated. */
  private fun skipLiteral(text: String, start: Int): Int? {
    val literal =
        when (language) {
          Language.KOTLIN -> Literals.kotlin(text, start)
          Language.GROOVY -> Literals.groovy(text, start)
          else -> Literals.java(text, start)
        }
    if (literal != null) {
      return literal.end
    }
    // A char literal ('x'): Literals does not read those.
    var i = start + 1
    while (i < text.length) {
      if (text[i] == '\\') {
        i += 2
      } else if (text[i] == text[start]) {
        return i + 1
      } else {
        i++
      }
    }
    return null
  }

  /** The offset of the parenthesis matching the `(` at [open], null when unterminated. */
  private fun matchingParen(text: String, open: Int): Int? {
    var depth = 0
    var i = open
    while (i < text.length) {
      val c = text[i]
      when {
        c == '(' -> depth++
        c == ')' -> {
          depth--
          if (depth == 0) {
            return i
          }
        }
        c == '"' || c == '\'' -> i = (skipLiteral(text, i) ?: return null) - 1
        else -> {}
      }
      i++
    }
    return null
  }

  /**
   * The name of the method an annotation is attached to (cucumber-jvm names a parameter type after
   * its method): the first identifier followed by `(` after the annotation, skipping comments,
   * strings and other annotations. Null within [METHOD_SCAN] characters.
   */
  private fun methodNameAfter(text: String, from: Int): String? {
    val end = minOf(text.length, from + METHOD_SCAN)
    var i = from
    while (i < end) {
      val c = text[i]
      when {
        c.isWhitespace() -> i++
        c == '@' -> i = skipAnnotation(text, i) ?: return null
        c == '"' || c == '\'' -> i = skipLiteral(text, i) ?: return null
        text.startsWith("//", i) -> {
          val newline = text.indexOf('\n', i)
          i = if (newline < 0) end else newline + 1
        }
        text.startsWith("/*", i) -> {
          val close = text.indexOf("*/", i)
          i = if (close < 0) end else close + 2
        }
        Character.isJavaIdentifierStart(c) -> {
          val start = i
          while (i < end && Character.isJavaIdentifierPart(text[i])) {
            i++
          }
          var next = i
          while (next < end && text[next].isWhitespace()) {
            next++
          }
          if (next < end && text[next] == '(') {
            return text.substring(start, i)
          }
        }
        else -> i++
      }
    }
    return null
  }

  /** Just after the annotation at the `@` at [start] (name and argument list), null if broken. */
  private fun skipAnnotation(text: String, start: Int): Int? {
    var i = start + 1
    while (i < text.length && (Character.isJavaIdentifierPart(text[i]) || text[i] == '.')) {
      i++
    }
    if (i < text.length && text[i] == '(') {
      return matchingParen(text, i)?.let { it + 1 }
    }
    return i
  }

  /** A cucumber-jvm `@ParameterType` registration. */
  private data class ParameterType(
      val name: String,
      val regex: String,
      val useForSnippets: Boolean = true,
      val preferForRegexMatch: Boolean = false,
  )

  private fun step(text: String, keyword: String, start: Int): StepDefinitionInfo? {
    var position = start
    var forcedRegex = false
    if (language == Language.GROOVY && position < text.length && text[position] == '~') {
      forcedRegex = true
      position = Literals.skipWhitespace(text, position + 1)
    }
    val literal =
        when (language) {
          Language.KOTLIN -> Literals.kotlin(text, position)
          Language.GROOVY -> Literals.groovy(text, position)
          Language.SCALA -> Literals.kotlin(text, position)
          else -> Literals.java(text, position)
        } ?: return null
    var pattern = literal.value
    val slashy = text[literal.start] == '/'
    val kind: PatternKind
    if (forcedRegex || slashy || pattern.startsWith("^") || pattern.endsWith("\$")) {
      kind = PatternKind.REGEX
    } else if (pattern.length > 1 && pattern.startsWith("/") && pattern.endsWith("/")) {
      kind = PatternKind.REGEX
      pattern = pattern.substring(1, pattern.length - 1)
    } else {
      kind = PatternKind.CUCUMBER_EXPRESSION
    }
    return StepDefinitionInfo.of(
        language,
        keyword.lowercase(Locale.ROOT),
        kind,
        pattern,
        // Cucumber-JVM matches a regex against the whole step (Matcher.matches()), anchored or not.
        if (kind == PatternKind.REGEX) Patterns.fullMatch(pattern)
        else Patterns.toRegex(kind, pattern),
        literal.start)
  }

  override fun snippet(
      request: Snippets.Request,
      fileText: String,
      fileName: String
  ): Snippets.Snippet {
    val parameters = ArrayList<String>()
    val names = Snippets.argumentNames(request)
    val types = request.parameterTypes()
    for (i in names.indices) {
      parameters.add(parameter(names[i], types[i]))
    }
    if (request.docString) {
      parameters.add(if (language == Language.KOTLIN) "docString: String" else "String docString")
    }
    if (request.dataTable) {
      parameters.add(
          if (language == Language.KOTLIN) "dataTable: io.cucumber.datatable.DataTable"
          else "io.cucumber.datatable.DataTable dataTable")
    }
    val keyword = Snippets.capitalized(request.keyword)
    val expression = Snippets.escape(Snippets.cucumberExpression(request), '"')
    return when (language) {
      Language.GROOVY -> {
        val regex = Snippets.regex(request).replace("/", "\\/")
        val code =
            keyword +
                "(~/" +
                regex +
                "/) { " +
                (if (parameters.isEmpty()) "" else parameters.joinToString(", ") + " ") +
                "->\n    throw new io.cucumber.groovy.PendingException()\n}\n"
        Snippets.Snippet.of(Snippets.separated(fileText, fileText.length, code), fileText.length)
      }
      Language.KOTLIN -> {
        val inClass = fileText.contains("class ")
        val indent = if (inClass) "    " else ""
        val code =
            indent +
                "@" +
                keyword +
                "(\"" +
                expression.replace("\$", "\\\$") +
                "\")\n" +
                indent +
                "fun " +
                Snippets.camelName(request) +
                "(" +
                parameters.joinToString(", ") +
                ") {\n" +
                indent +
                "    throw io.cucumber.java.PendingException()\n" +
                indent +
                "}\n"
        val offset = if (inClass) Snippets.beforeClosingBrace(fileText, 1) else fileText.length
        Snippets.Snippet.of(Snippets.separated(fileText, offset, code), offset)
      }
      Language.SCALA -> {
        val scalaParameters = ArrayList<String>()
        for (i in names.indices) {
          scalaParameters.add(names[i] + ": " + scalaType(types[i]))
        }
        if (request.docString) {
          scalaParameters.add("docString: String")
        }
        if (request.dataTable) {
          scalaParameters.add("dataTable: io.cucumber.datatable.DataTable")
        }
        val lambdaParameters =
            if (scalaParameters.isEmpty()) "()" else "(" + scalaParameters.joinToString(", ") + ")"
        val code =
            keyword +
                "(\"\"\"" +
                Snippets.cucumberExpression(request) +
                "\"\"\") { " +
                lambdaParameters +
                " =>\n  ???\n}\n"
        Snippets.Snippet.of(Snippets.separated(fileText, fileText.length, code), fileText.length)
      }
      else -> {
        val code =
            "    @" +
                keyword +
                "(\"" +
                expression +
                "\")\n    public void " +
                Snippets.camelName(request) +
                "(" +
                parameters.joinToString(", ") +
                ") {\n        throw new io.cucumber.java.PendingException();\n    }\n"
        val offset = Snippets.beforeClosingBrace(fileText, 1)
        Snippets.Snippet.of(Snippets.separated(fileText, offset, code), offset)
      }
    }
  }

  private fun parameter(name: String, type: Snippets.PartType): String {
    if (language == Language.KOTLIN) {
      return name +
          ": " +
          when (type) {
            Snippets.PartType.INT -> "Int"
            Snippets.PartType.FLOAT -> "Double"
            else -> "String"
          }
    }
    return when (type) {
      Snippets.PartType.INT -> "int"
      Snippets.PartType.FLOAT -> "double"
      else -> "String"
    } + " " + name
  }

  companion object {
    @JvmField val JAVA = JvmAdapter(Language.JAVA)
    @JvmField val KOTLIN = JvmAdapter(Language.KOTLIN)
    @JvmField val GROOVY = JvmAdapter(Language.GROOVY)
    @JvmField val SCALA = JvmAdapter(Language.SCALA)

    private val ANNOTATION =
        Regex("""@(?:[\w.]*\.)?(Given|When|Then|And|But|Step)\s*\(\s*(?:value\s*=\s*)?""")
    private val CALL = Regex("""(?<![\w.@${'$'}])(Given|When|Then|And|But)\s*\(\s*""")
    // CALL's keywords and excluded preceding characters, for the fast StepWords.containsCall.
    private val CALL_WORDS = listOf("Given", "When", "Then", "And", "But")

    // cucumber-jvm's @ParameterType("regexp") / @ParameterType(value = "...", name = "...").
    private val PARAMETER_TYPE = Regex("""@(?:[\w.]*\.)?ParameterType\s*\(""")

    /** How far [methodNameAfter] looks for the method an annotation is attached to. */
    private const val METHOD_SCAN = 500

    private fun scalaType(type: Snippets.PartType): String =
        when (type) {
          Snippets.PartType.INT -> "Int"
          Snippets.PartType.FLOAT -> "Double"
          else -> "String"
        }
  }
}
