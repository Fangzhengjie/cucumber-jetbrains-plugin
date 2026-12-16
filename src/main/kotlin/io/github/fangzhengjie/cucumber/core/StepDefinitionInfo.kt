package io.github.fangzhengjie.cucumber.core

import java.util.regex.Pattern

/**
 * A step definition found in source text.
 *
 * @property keyword lower-case keyword as written (`given`, `when`, `then`, `step`, ...)
 * @property pattern the pattern as written in the source
 * @property regex the Java regex step text is matched against (with `find()`)
 * @property offset start of the pattern literal in the source text (the navigation target)
 * @property customTypes the project's custom parameter types (name to regex) [regex] was built
 *   with; empty when none are known. See [withCustomTypes].
 */
data class StepDefinitionInfo(
    val language: Language,
    val keyword: String,
    val kind: PatternKind,
    val pattern: String,
    val regex: String,
    val parameterNames: List<String>,
    val offset: Int,
    val customTypes: Map<String, String> = emptyMap(),
) {

  /** [regex] compiled once (null when invalid); not part of equality. */
  val compiled: Pattern? by
      lazy(LazyThreadSafetyMode.PUBLICATION) {
        try {
          Pattern.compile(regex)
        } catch (e: RuntimeException) {
          null
        }
      }

  /**
   * Why Cucumber rejects this definition's Cucumber Expression (see [ExpressionProblems]), null
   * when it is valid or not an expression; not part of equality.
   */
  val expressionProblem: String? by
      lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (kind == PatternKind.CUCUMBER_EXPRESSION) ExpressionProblems.of(pattern) else null
      }

  /**
   * Whether the pattern, read as a regex, finds `stepText`: an invalid expression that was meant as
   * an unanchored regex (`I have (\d+) cukes`).
   */
  fun matchesAsRegex(stepText: String): Boolean =
      try {
        Pattern.compile(pattern).matcher(stepText).find()
      } catch (e: RuntimeException) {
        false
      }

  /** Whether `stepText` is matched by this step definition. */
  fun matches(stepText: String): Boolean = compiled?.matcher(stepText)?.find() ?: false

  /**
   * Whether this definition may bind a step whose effective keyword (lower-case English `given` /
   * `when` / `then`, `And` / `But` / `*` already resolved) is `stepKeyword`; null means unknown.
   * Only [Language.keywordSensitive] frameworks look at it, and their generic `step` definitions
   * (`@step`, `[StepDefinition]`) bind any keyword, as do `And` / `But` ones (Xunit.Gherkin.Quick's
   * `[And]`, `[But]`), which no resolved keyword equals.
   */
  fun acceptsKeyword(stepKeyword: String?): Boolean =
      stepKeyword == null ||
          !language.keywordSensitive ||
          keyword == "step" ||
          keyword == "and" ||
          keyword == "but" ||
          keyword == stepKeyword

  /** [matches] and [acceptsKeyword] together. */
  fun matches(stepText: String, stepKeyword: String?): Boolean =
      acceptsKeyword(stepKeyword) && matches(stepText)

  /**
   * This definition with [customTypes] as its custom parameter types. A Cucumber Expression is
   * converted again with them (its `{type}` parameters then use the registered regexes); other
   * pattern kinds keep their regex. Returns this instance when nothing changes.
   */
  fun withCustomTypes(customTypes: Map<String, String>): StepDefinitionInfo {
    if (customTypes == this.customTypes) {
      return this
    }
    val regex =
        if (kind == PatternKind.CUCUMBER_EXPRESSION) {
          Patterns.toRegex(kind, pattern, customTypes)
        } else {
          regex
        }
    return copy(customTypes = customTypes, regex = regex)
  }

  companion object {
    @JvmStatic
    fun of(
        language: Language,
        keyword: String,
        kind: PatternKind,
        pattern: String,
        regex: String,
        offset: Int,
    ): StepDefinitionInfo =
        StepDefinitionInfo(
            language, keyword, kind, pattern, regex, Patterns.parameterNames(kind, pattern), offset)
  }
}
