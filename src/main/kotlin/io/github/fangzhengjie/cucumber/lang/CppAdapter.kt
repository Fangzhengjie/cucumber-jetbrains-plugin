package io.github.fangzhengjie.cucumber.lang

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
 * C++ step definition macros of three runners:
 * - Cucumber-CPP: `GIVEN("regex") { ... }`; every pattern is a regex.
 * - amp-cucumber-cpp-runner (files including `cucumber_cpp/...`): `STEP("expression", (args))`; as
 *   in its step registry, a pattern starting with `^` or ending with `$` is a regex, anything else
 *   a Cucumber Expression. `PARAMETER(Type, ("name", "regex", useForSnippets), ...)` registers a
 *   parameter type.
 * - cwt-cucumber: `GIVEN(function_name, "expression")`, always a Cucumber Expression;
 *   `CUSTOM_PARAMETER(function_name, "{name}", "regex", "description")` registers a type.
 */
object CppAdapter : LanguageAdapter {

  private val DEFINITION = Regex("""\b(GIVEN|WHEN|THEN|AND|BUT|STEP)\s*\(\s*""")

  /** The function name cwt-cucumber's macros take before the expression. */
  private val CWT_FUNCTION_NAME = Regex("""[A-Za-z_]\w*\s*,\s*""")

  private val AMP_INCLUDE = Regex("""#\s*include\s*["<]cucumber_cpp/""")

  /** `PARAMETER(Type, ("name", ...` (amp): group 0 ends at the name literal. */
  private val AMP_PARAMETER = Regex("""\bPARAMETER\s*\(\s*[^,()]+,\s*\(\s*""")

  /** `CUSTOM_PARAMETER(function, "{name}", ...` (cwt): group 0 ends at the key literal. */
  private val CWT_PARAMETER = Regex("""\bCUSTOM_PARAMETER\s*\(\s*[A-Za-z_]\w*\s*,\s*""")

  private val COMMA = Regex("""\s*,\s*""")

  override fun language(): Language = Language.CPP

  override fun mayContainSteps(text: CharSequence): Boolean =
      DEFINITION.containsMatchIn(text) ||
          AMP_PARAMETER.containsMatchIn(text) ||
          CWT_PARAMETER.containsMatchIn(text)

  override fun parse(text: String): List<StepDefinitionInfo> {
    val steps = ArrayList<StepDefinitionInfo>()
    val amp = AMP_INCLUDE.containsMatchIn(text)
    for (definition in DEFINITION.findAll(text)) {
      if (Literals.inComment(text, definition.range.first, "//", true, false, false)) {
        continue
      }
      val afterParen = definition.range.last + 1
      val cwtName = CWT_FUNCTION_NAME.matchAt(text, afterParen)
      val literal =
          Literals.cpp(text, if (cwtName != null) cwtName.range.last + 1 else afterParen)
              ?: continue
      val pattern = literal.value
      val keyword = definition.groupValues[1].lowercase(Locale.ROOT)
      val expression =
          cwtName != null || (amp && !pattern.startsWith("^") && !pattern.endsWith("$"))
      steps.add(
          StepDefinitionInfo.of(
              Language.CPP,
              keyword,
              if (expression) PatternKind.CUCUMBER_EXPRESSION else PatternKind.REGEX,
              pattern,
              when {
                expression -> Patterns.cucumberExpression(pattern)
                amp -> Patterns.normalizeRegex(pattern)
                else -> Patterns.fullMatch(pattern)
              },
              literal.start))
    }
    return steps
  }

  /** amp's `PARAMETER` and cwt's `CUSTOM_PARAMETER` registrations, name to regex. */
  override fun parseParameterTypes(text: String): Map<String, String> =
      parseParameterTypeSpecs(text).associate { it.name to it.regex }

  override fun parseParameterTypeSpecs(text: String): List<ParameterTypeSpec> {
    val specs = ArrayList<ParameterTypeSpec>()
    for (m in AMP_PARAMETER.findAll(text)) {
      if (Literals.inComment(text, m.range.first, "//", true, false, false)) {
        continue
      }
      val name = Literals.cpp(text, m.range.last + 1) ?: continue
      val regex = literalAfterComma(text, name.end) ?: continue
      val rest = text.substring(regex.end).trimStart()
      val useForSnippets =
          !rest.startsWith(",") || !rest.removePrefix(",").trimStart().startsWith("false")
      specs.add(ParameterTypeSpec(name.value, regex.value, useInSnippets = useForSnippets))
    }
    for (m in CWT_PARAMETER.findAll(text)) {
      if (Literals.inComment(text, m.range.first, "//", true, false, false)) {
        continue
      }
      val key = Literals.cpp(text, m.range.last + 1) ?: continue
      val regex = literalAfterComma(text, key.end) ?: continue
      specs.add(
          ParameterTypeSpec(key.value.trim().removePrefix("{").removeSuffix("}"), regex.value))
    }
    return specs
  }

  private fun literalAfterComma(text: String, position: Int): Literals.Literal? {
    val comma = COMMA.matchAt(text, position) ?: return null
    return Literals.cpp(text, comma.range.last + 1)
  }

  override fun snippet(
      request: Snippets.Request,
      fileText: String,
      fileName: String
  ): Snippets.Snippet {
    val code =
        when {
          AMP_INCLUDE.containsMatchIn(fileText) -> ampSnippet(request)
          isCwt(fileText) -> cwtSnippet(request)
          else -> cucumberCppSnippet(request)
        }
    return Snippets.Snippet.of(Snippets.separated(fileText, fileText.length, code), fileText.length)
  }

  /** A cwt-cucumber file: one of its `GIVEN(name, "...")` definitions or argument macros. */
  private fun isCwt(text: String): Boolean =
      text.contains("CUKE_ARG(") ||
          DEFINITION.findAll(text).any {
            CWT_FUNCTION_NAME.matchAt(text, it.range.last + 1) != null
          }

  private fun macro(request: Snippets.Request): String =
      Snippets.capitalized(request.keyword).uppercase(Locale.ROOT)

  private fun ampSnippet(request: Snippets.Request): String {
    val names = Snippets.argumentNames(request)
    val types = request.parameterTypes()
    val arguments =
        names.indices.joinToString(", ") { i ->
          when (types[i]) {
            Snippets.PartType.INT -> "std::int32_t "
            Snippets.PartType.FLOAT -> "float "
            else -> "const std::string& "
          } + names[i]
        }
    val expression = Snippets.escape(Snippets.cucumberExpression(request), '"')
    return macro(request) +
        "(\"" +
        expression +
        "\"" +
        (if (names.isEmpty()) "" else ", ($arguments)") +
        ")\n{\n  // TODO: implement this step\n}\n"
  }

  private fun cwtSnippet(request: Snippets.Request): String {
    val code =
        StringBuilder()
            .append(macro(request))
            .append("(")
            .append(Snippets.snakeName(request).ifEmpty { "step" })
            .append(", \"")
            .append(Snippets.escape(Snippets.cucumberExpression(request), '"'))
            .append("\")\n{\n")
    val names = Snippets.argumentNames(request)
    val types = request.parameterTypes()
    for (i in names.indices) {
      code
          .append("  const ")
          .append(cppType(types[i]))
          .append(' ')
          .append(names[i])
          .append(" = CUKE_ARG(")
          .append(i + 1)
          .append(");\n")
    }
    return code.append("  // TODO: implement this step\n}\n").toString()
  }

  private fun cucumberCppSnippet(request: Snippets.Request): String {
    val code =
        StringBuilder()
            .append(Snippets.capitalized(request.keyword).uppercase(Locale.ROOT))
            .append("(\"")
            .append(Snippets.escape(Snippets.regex(request), '"'))
            .append("\") {\n")
    val names = Snippets.argumentNames(request)
    val types = request.parameterTypes()
    for (i in names.indices) {
      code
          .append("  REGEX_PARAM(")
          .append(cppType(types[i]))
          .append(", ")
          .append(names[i])
          .append(");\n")
    }
    if (request.docString) {
      code.append("  REGEX_PARAM(std::string, docString);\n")
    }
    if (request.dataTable) {
      code.append("  REGEX_PARAM(std::string, dataTable);\n")
    }
    return code.append("  // TODO: implement this step\n}\n").toString()
  }

  private fun cppType(type: Snippets.PartType): String =
      when (type) {
        Snippets.PartType.INT -> "int"
        Snippets.PartType.FLOAT -> "double"
        else -> "std::string"
      }
}
