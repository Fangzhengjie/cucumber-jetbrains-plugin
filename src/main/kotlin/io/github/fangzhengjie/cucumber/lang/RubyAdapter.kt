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

/** cucumber-ruby: `Given('expression') do`, `Given(/regex/) do`, `%r{...}`. */
object RubyAdapter : LanguageAdapter {

  private val CALL = Regex("""(?<![\w.:@${'$'}])(Given|When|Then|And|But|Step)\b\s*\(?\s*""")
  private val HOOK = Regex("""(?<![\w.:])(Before|After|Around|AfterStep)\b\s*\(?""")

  override fun language(): Language = Language.RUBY

  override fun mayContainSteps(text: CharSequence): Boolean =
      CALL.containsMatchIn(text) ||
          HOOK.containsMatchIn(text) ||
          PARAMETER_TYPE.containsMatchIn(text)

  /** `ParameterType(name: 'person', regexp: /[A-Z][a-z]+/, transformer: ...)`. */
  private val PARAMETER_TYPE = Regex("""(?<![\w.:])ParameterType\s*\(""")

  override fun parseParameterTypes(text: String): Map<String, String> =
      parseParameterTypeSpecs(text).associate { it.name to it.regex }

  /**
   * cucumber-ruby's `ParameterType(...)` registrations: the `name:` and `regexp:` keyword arguments
   * (or `:name =>` hash keys), with the optional `use_for_snippets:` and
   * `prefer_for_regexp_match:`.
   */
  override fun parseParameterTypeSpecs(text: String): List<ParameterTypeSpec> {
    val specs = ArrayList<ParameterTypeSpec>()
    val matches = PARAMETER_TYPE.findAll(text).toList()
    for ((index, m) in matches.withIndex()) {
      if (Literals.inComment(text, m.range.first, "#", false, false, false)) {
        continue
      }
      val end = matches.getOrNull(index + 1)?.range?.first ?: text.length
      val region = text.substring(0, end)
      val name = keyLiteral(region, m.range.last, "name") ?: continue
      val regexp = keyLiteral(region, m.range.last, "regexp") ?: continue
      specs.add(
          ParameterTypeSpec(
              name,
              regexp,
              preferForRegexMatch =
                  keyBoolean(region, m.range.last, "prefer_for_regexp_match") ?: false,
              useInSnippets = keyBoolean(region, m.range.last, "use_for_snippets") ?: true))
    }
    return specs
  }

  private fun key(name: String) = Regex("""(?:\b$name:|:$name\s*=>)\s*""")

  private fun keyLiteral(text: String, from: Int, name: String): String? {
    val m = key(name).find(text, from) ?: return null
    return Literals.ruby(text, m.range.last + 1)?.value
  }

  private fun keyBoolean(text: String, from: Int, name: String): Boolean? {
    val m = key(name).find(text, from) ?: return null
    return when {
      text.startsWith("true", m.range.last + 1) -> true
      text.startsWith("false", m.range.last + 1) -> false
      else -> null
    }
  }

  /** cucumber-ruby's `Before('@tag') do`, `After`, `Around` and `AfterStep` blocks. */
  override fun parseHooks(text: String): List<HookInfo> {
    val hooks = ArrayList<HookInfo>()
    for (m in HOOK.findAll(text)) {
      if (Literals.inComment(text, m.range.first, "#", false, false, false)) {
        continue
      }
      val keyword = m.groupValues[1]
      var i = m.range.last + 1
      while (i < text.length && text[i].isWhitespace()) {
        i++
      }
      val literal =
          if (i < text.length && (text[i] == '"' || text[i] == '\'')) {
            Literals.ruby(text, i)
          } else {
            null
          }
      hooks.add(
          if (literal != null) {
            HookInfo(keyword, literal.value, literal.start, literal.end)
          } else {
            HookInfo(keyword, "", m.range.last)
          })
    }
    return hooks
  }

  override fun parse(text: String): List<StepDefinitionInfo> {
    val steps = ArrayList<StepDefinitionInfo>()
    for (call in CALL.findAll(text)) {
      if (Literals.inComment(text, call.range.first, "#", false, false, true)) {
        continue
      }
      val literal = Literals.ruby(text, call.range.last + 1) ?: continue
      val first = text[literal.start]
      val kind =
          if (first == '/' || first == '%') PatternKind.REGEX else PatternKind.CUCUMBER_EXPRESSION
      steps.add(
          StepDefinitionInfo.of(
              Language.RUBY,
              call.groupValues[1].lowercase(Locale.ROOT),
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
    val parameters = ArrayList(Snippets.argumentNames(request))
    if (request.docString) {
      parameters.add("doc_string")
    }
    if (request.dataTable) {
      parameters.add("table")
    }
    val code =
        Snippets.capitalized(request.keyword) +
            "('" +
            Snippets.escape(Snippets.cucumberExpression(request), '\'') +
            "') do" +
            (if (parameters.isEmpty()) "" else " |" + parameters.joinToString(", ") + "|") +
            "\n  pending\nend\n"
    return Snippets.Snippet.of(Snippets.separated(fileText, fileText.length, code), fileText.length)
  }
}
