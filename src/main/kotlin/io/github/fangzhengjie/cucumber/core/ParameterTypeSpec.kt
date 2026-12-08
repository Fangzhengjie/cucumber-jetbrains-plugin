package io.github.fangzhengjie.cucumber.core

/**
 * A custom parameter type as a step definition file registers it, including the properties that
 * only affect snippet generation and matching priority.
 *
 * @property name the type name used inside `{...}`
 * @property regex the type's regular expression
 * @property useForSnippets when set, the regular expression whose matches become the snippet
 *   arguments instead of [regex] (cucumber-js `defineParameterType({useForSnippets})`); null when
 *   the registration set none
 * @property preferForRegexMatch whether this type wins when another type with the same regular
 *   expression matches the same text (cucumber-js and cucumber-jvm)
 * @property useInSnippets whether the type participates in snippet generation at all
 *   (cucumber-jvm's `useForSnippets` is a boolean); cucumber-js always participates
 */
data class ParameterTypeSpec(
    val name: String,
    val regex: String,
    val useForSnippets: String? = null,
    val preferForRegexMatch: Boolean = false,
    val useInSnippets: Boolean = true,
) {

  /** The regular expression snippet generation matches against. */
  val snippetRegex: String
    get() = useForSnippets ?: regex
}
