package io.github.fangzhengjie.cucumber.core

/**
 * The scenario-name filter shared by the runners whose name filter is a regular expression over the
 * name a scenario carries: cucumber-rs (`cargo test -- --name`) and godog (`go test -run`).
 *
 * Both match the name a Scenario Outline example has *after* the placeholders are filled in - `Eat
 * 1 cukes`, never `Eat <n> cukes` - so a literal placeholder would silently match nothing and the
 * run would end green without running a scenario. Measured with cucumber-rs 0.21.1 and godog's
 * `testingT.Run(pickle.Name, …)`. The values of the example row being run therefore fill the
 * placeholders, and the outline itself becomes a pattern keeping every one of its examples. A name
 * without placeholders stays an exact match, which runs an outline with all of its examples - like
 * the JVM runners do.
 */
object ScenarioFilter {
  /**
   * The pattern for the scenario or example row at [line] (1-based) of a feature file, or null when
   * that line selects the whole feature.
   */
  fun at(text: String, line: Int): String? {
    val scenario =
        FeatureOutline.parse(text).scenarios.firstOrNull { line >= it.line && line < it.endLine }
            ?: return null
    val name = scenario.name
    if (!name.contains('<')) {
      return anchored(name)
    }
    val values = exampleValues(text, line)
    return if (values == null) {
      placeholderPattern(name)
    } else {
      anchored(Outlines.substitute(name, values))
    }
  }

  /** The values of the Examples row written on [line], or null when no row is there. */
  private fun exampleValues(text: String, line: Int): Map<String, String>? {
    val starts = lineStarts(text)
    for (scenario in Outlines.scenarios(text)) {
      for (examples in scenario.examples) {
        for (row in examples.rows) {
          val first = row.firstOrNull() ?: continue
          if (lineOf(starts, first.start) != line) {
            continue
          }
          val values = LinkedHashMap<String, String>()
          examples.header.forEachIndexed { index, header ->
            row.getOrNull(index)?.let { values[header.text] = it.text }
          }
          return values
        }
      }
    }
    return null
  }

  /** [name] as a pattern matching that scenario alone, metacharacters escaped. */
  private fun anchored(name: String): String = "^${escape(name, REGEX_METACHARACTERS)}\$"

  /** [name] with each `<param>` turned into `.*`, so every example of the outline matches. */
  private fun placeholderPattern(name: String): String {
    val pattern = StringBuilder("^")
    var index = 0
    while (index < name.length) {
      val open = name.indexOf('<', index)
      val close = if (open < 0) -1 else name.indexOf('>', open + 1)
      if (open < 0 || close < 0) {
        pattern.append(escape(name.substring(index), REGEX_METACHARACTERS))
        break
      }
      pattern.append(escape(name.substring(index, open), REGEX_METACHARACTERS))
      pattern.append(".*")
      index = close + 1
    }
    return pattern.append('\$').toString()
  }

  private fun escape(text: String, metacharacters: String): String {
    val escaped = StringBuilder()
    for (char in text) {
      if (char in metacharacters) {
        escaped.append('\\')
      }
      escaped.append(char)
    }
    return escaped.toString()
  }

  /** Where each 1-based line of [text] starts. */
  private fun lineStarts(text: String): IntArray {
    val starts = ArrayList<Int>()
    starts.add(0)
    for (index in text.indices) {
      if (text[index] == '\n') {
        starts.add(index + 1)
      }
    }
    return starts.toIntArray()
  }

  /** The 1-based line holding [offset]. */
  private fun lineOf(starts: IntArray, offset: Int): Int {
    var line = 1
    for (index in starts.indices) {
      if (starts[index] > offset) {
        break
      }
      line = index + 1
    }
    return line
  }

  /** Escaped one by one: neither Rust's regex crate nor Go's RE2 knows `\Q…\E`. */
  private const val REGEX_METACHARACTERS = ".^$*+?()[]{}|\\"
}
