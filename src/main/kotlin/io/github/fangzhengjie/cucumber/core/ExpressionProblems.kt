package io.github.fangzhengjie.cucumber.core

/**
 * Why Cucumber would reject a Cucumber Expression, with the official cucumber-expressions messages.
 * [Patterns.cucumberExpression] stays lenient and still converts such an expression, but Cucumber
 * fails to start with it, so the editor reports it.
 *
 * An undefined parameter type is not reported: types may come from libraries or registrations this
 * plugin cannot read.
 */
object ExpressionProblems {

  private sealed interface Node

  private data class Text(val c: Char) : Node

  private data object Space : Node

  private data object Slash : Node

  private data class Parameter(val name: String) : Node

  private class Optional(val children: MutableList<Node> = ArrayList()) : Node

  private const val ESCAPABLE = "{}()\\/"

  /** How a `language` step definition is written as a regex instead, for a hint. */
  @JvmStatic
  fun regexHint(language: Language): String =
      when (language) {
        Language.RUBY -> "Write it as a /…/ literal to make it a regular expression."
        Language.RUST -> "Use regex = \"…\" to make it a regular expression."
        else -> "Anchor it (^…\$) to make it a regular expression."
      }

  /** The first problem of `expression`, or null when Cucumber accepts it. */
  @JvmStatic
  fun of(expression: String): String? {
    val root = ArrayList<Node>()
    val stack = ArrayList<MutableList<Node>>()
    var current: MutableList<Node> = root
    var i = 0
    while (i < expression.length) {
      val c = expression[i]
      when {
        c == '\\' -> {
          val next = expression.getOrNull(i + 1) ?: return "The end of line can not be escaped."
          if (next !in ESCAPABLE && !next.isWhitespace()) {
            return "Only the characters '{', '}', '(', ')', '\\', '/' and whitespace can be escaped."
          }
          current.add(Text(next))
          i += 2
          continue
        }
        c == '{' -> {
          val close = closingBrace(expression, i) ?: return "The '{' does not have a matching '}'."
          val name = expression.substring(i + 1, close)
          if (name.any { it in "{}()\\/" }) {
            return "Parameter names may not contain '{', '}', '(', ')', '\\' or '/'."
          }
          current.add(Parameter(name))
          i = close + 1
          continue
        }
        c == '(' -> {
          val optional = Optional()
          current.add(optional)
          stack.add(current)
          current = optional.children
        }
        c == ')' && stack.isNotEmpty() -> current = stack.removeAt(stack.size - 1)
        c == '/' -> current.add(Slash)
        c.isWhitespace() -> current.add(if (stack.isEmpty()) Space else Text(c))
        else -> current.add(Text(c))
      }
      i++
    }
    if (stack.isNotEmpty()) {
      return "The '(' does not have a matching ')'."
    }
    return optionalProblem(root) ?: alternationProblem(root)
  }

  /** The index of the unescaped `}` closing the `{` at [open]. */
  private fun closingBrace(text: String, open: Int): Int? {
    var i = open + 1
    while (i < text.length) {
      when (text[i]) {
        '\\' -> i++
        '}' -> return i
      }
      i++
    }
    return null
  }

  private fun optionalProblem(nodes: List<Node>): String? {
    for (node in nodes) {
      if (node !is Optional) {
        continue
      }
      val children = node.children
      return when {
        children.any { it is Optional } -> "An optional may not contain an other optional."
        children.any { it is Parameter } -> "An optional may not contain a parameter type."
        children.any { it is Slash } -> "An alternation can not be used inside an optional."
        children.none { it is Text } -> "An optional must contain some text."
        else -> continue
      }
    }
    return null
  }

  /**
   * Alternations are bounded by whitespace and parameters; each alternative needs text of its own,
   * not only optionals.
   */
  private fun alternationProblem(nodes: List<Node>): String? {
    val word = ArrayList<Node>()
    fun check(): String? {
      if (word.none { it is Slash }) {
        word.clear()
        return null
      }
      val alternatives = ArrayList<MutableList<Node>>().apply { add(ArrayList()) }
      for (node in word) {
        if (node is Slash) alternatives.add(ArrayList()) else alternatives.last().add(node)
      }
      word.clear()
      for (alternative in alternatives) {
        if (alternative.isEmpty()) {
          return "Alternative may not be empty."
        }
        if (alternative.none { it is Text }) {
          return "An alternative may not exclusively contain optionals."
        }
      }
      return null
    }
    for (node in nodes) {
      if (node is Space || node is Parameter) {
        check()?.let {
          return it
        }
      } else {
        word.add(node)
      }
    }
    return check()
  }
}
