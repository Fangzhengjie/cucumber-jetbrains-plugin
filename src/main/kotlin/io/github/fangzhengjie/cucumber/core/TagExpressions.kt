package io.github.fangzhengjie.cucumber.core

/**
 * Cucumber tag expressions: `@a and not (@b or @c)`. Precedence (lowest first): `or`, `and`, `not`.
 * A backslash escapes `(`, `)`, `\` and whitespace inside a tag; any other escape is an error. As
 * in the official grammar a tag is any other word: one without `@` is valid but matches no scenario
 * (see [literals]).
 */
object TagExpressions {

  sealed interface Expression {
    fun evaluate(tags: Collection<String>): Boolean
  }

  // Visible inside the module so a runner can translate an expression into what its own command
  // line understands; nothing outside the plugin can build or match on them.
  internal data class Tag(val name: String) : Expression {
    override fun evaluate(tags: Collection<String>): Boolean = tags.contains(name)

    override fun toString(): String = name
  }

  internal data class Not(val operand: Expression) : Expression {
    override fun evaluate(tags: Collection<String>): Boolean = !operand.evaluate(tags)

    override fun toString(): String = "not ($operand)"
  }

  internal data class And(val left: Expression, val right: Expression) : Expression {
    override fun evaluate(tags: Collection<String>): Boolean =
        left.evaluate(tags) && right.evaluate(tags)

    override fun toString(): String = "($left and $right)"
  }

  internal data class Or(val left: Expression, val right: Expression) : Expression {
    override fun evaluate(tags: Collection<String>): Boolean =
        left.evaluate(tags) || right.evaluate(tags)

    override fun toString(): String = "($left or $right)"
  }

  internal object True : Expression {
    override fun evaluate(tags: Collection<String>): Boolean = true

    override fun toString(): String = "true"
  }

  /** Parses [text]; a blank expression matches everything. Throws [IllegalArgumentException]. */
  fun parse(text: String): Expression {
    val tokens = tokenize(text)
    if (tokens.isEmpty()) {
      return True
    }
    val parser = Parser(tokens)
    val result = parser.or()
    if (parser.position != tokens.size) {
      throw IllegalArgumentException("Unexpected '${tokens[parser.position]}' in tag expression")
    }
    return result
  }

  /** The parsed expression, or null when [text] is not a valid tag expression. */
  fun parseOrNull(text: String): Expression? =
      try {
        parse(text)
      } catch (e: IllegalArgumentException) {
        null
      }

  /**
   * Whether a filter text is meant as a tag expression: it starts with `@`, `(` or `not ` and
   * parses.
   */
  fun looksLikeExpression(text: String): Boolean {
    val trimmed = text.trim()
    if (!(trimmed.startsWith("@") || trimmed.startsWith("(") || trimmed.startsWith("not "))) {
      return false
    }
    return trimmed.contains('@') && parseOrNull(trimmed) != null
  }

  /** Every tag an expression mentions, `@` or not, unescaped; empty when it does not parse. */
  fun literals(text: String): List<String> =
      try {
        tokenize(text).filter { it !in OPERATORS }
      } catch (e: IllegalArgumentException) {
        emptyList()
      }

  private val OPERATORS = setOf("and", "or", "not", "(", ")")

  /** The tags (`@x`) an expression mentions. */
  fun tags(text: String): List<String> =
      try {
        tokenize(text).filter { it.startsWith("@") }
      } catch (e: IllegalArgumentException) {
        emptyList()
      }

  private fun tokenize(text: String): List<String> {
    val tokens = ArrayList<String>()
    val current = StringBuilder()
    var i = 0
    fun flush() {
      if (current.isNotEmpty()) {
        tokens.add(current.toString())
        current.setLength(0)
      }
    }
    while (i < text.length) {
      val c = text[i]
      when {
        c == '\\' -> {
          if (i + 1 >= text.length) {
            throw IllegalArgumentException("Tag expression ends with an escape")
          }
          val escaped = text[i + 1]
          if (escaped != '\\' && escaped != '(' && escaped != ')' && !escaped.isWhitespace()) {
            throw IllegalArgumentException("Illegal escape before \"$escaped\" in tag expression")
          }
          current.append(escaped)
          i++
        }
        c.isWhitespace() -> flush()
        c == '(' || c == ')' -> {
          flush()
          tokens.add(c.toString())
        }
        else -> current.append(c)
      }
      i++
    }
    flush()
    return tokens
  }

  private class Parser(val tokens: List<String>) {
    var position = 0

    fun or(): Expression {
      var left = and()
      while (peek() == "or") {
        position++
        left = Or(left, and())
      }
      return left
    }

    fun and(): Expression {
      var left = not()
      while (peek() == "and") {
        position++
        left = And(left, not())
      }
      return left
    }

    fun not(): Expression {
      if (peek() == "not") {
        position++
        return Not(not())
      }
      return primary()
    }

    fun primary(): Expression {
      val token = peek() ?: throw IllegalArgumentException("Incomplete tag expression")
      position++
      return when (token) {
        "(" -> {
          val inner = or()
          if (peek() != ")") {
            throw IllegalArgumentException("Missing ')' in tag expression")
          }
          position++
          inner
        }
        ")",
        "and",
        "or" -> throw IllegalArgumentException("Unexpected '$token' in tag expression")
        else -> Tag(token)
      }
    }

    private fun peek(): String? = if (position < tokens.size) tokens[position] else null
  }
}
