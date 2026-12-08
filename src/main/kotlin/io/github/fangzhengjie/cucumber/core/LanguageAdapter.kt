package io.github.fangzhengjie.cucumber.core

/** Reads one language's step definitions and writes new ones. Pure text, no IDE classes. */
interface LanguageAdapter {

  fun language(): Language

  /** Cheap pre-check so most files are never parsed. */
  fun mayContainSteps(text: CharSequence): Boolean

  /** Step definitions in `text`, in source order. */
  fun parse(text: String): List<StepDefinitionInfo>

  /**
   * Custom parameter types registered in `text`, from the type name to its regex; empty for
   * languages or files without any. The project's types are merged across files and used to convert
   * Cucumber Expressions (see [Patterns.cucumberExpression]).
   */
  fun parseParameterTypes(text: String): Map<String, String> = emptyMap()

  /**
   * The same types with the properties that affect snippet generation and matching priority
   * ([ParameterTypeSpec]); adapters that cannot see those properties fall back to
   * [parseParameterTypes].
   */
  fun parseParameterTypeSpecs(text: String): List<ParameterTypeSpec> =
      parseParameterTypes(text).map { (name, regex) -> ParameterTypeSpec(name, regex) }

  /**
   * The hooks registered in `text` (`Before`, `After`, ...), in source order; empty for languages
   * without them. Used to report hooks whose tag expression selects no scenario.
   */
  fun parseHooks(text: String): List<HookInfo> = emptyList()

  /**
   * A step definition for `request`, and where to insert it into a file with `fileText` named
   * `fileName`.
   */
  fun snippet(request: Snippets.Request, fileText: String, fileName: String): Snippets.Snippet
}
