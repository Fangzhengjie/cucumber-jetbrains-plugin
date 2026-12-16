package io.github.fangzhengjie.cucumber.core

/**
 * A hook — cucumber-js `Before`/`After`/`BeforeStep`/`AfterStep`/`BeforeAll`/`AfterAll`,
 * cucumber-jvm `@Before`/`@After`/`@BeforeStep`/`@AfterStep`/`@BeforeAll`/`@AfterAll` and tagged
 * lambda hooks (`Before("@tag", ...)`), behave `@before`/`@after`, cucumber-ruby
 * `Before`/`After`/`Around`/`AfterStep` — with the tag expression selecting the scenarios it runs
 * for.
 *
 * @property keyword the hook keyword as written (`Before`, `before`, ...)
 * @property tags the tag expression selecting scenarios; blank when the hook selects none
 * @property offset the offset of the tag expression in its file, for navigation
 * @property end the end of the tag expression, or -1 when unknown
 */
data class HookInfo(val keyword: String, val tags: String, val offset: Int, val end: Int = -1) {

  /**
   * Whether the hook runs for a scenario carrying [scenarioTags]; a blank or unparsable tag
   * expression selects every scenario, like the runtimes.
   */
  fun appliesTo(scenarioTags: Collection<String>): Boolean {
    val expression = TagExpressions.parseOrNull(tags) ?: return true
    return expression.evaluate(scenarioTags)
  }
}
