package io.github.fangzhengjie.cucumber.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * The `dotnet test` filter of a Reqnroll or SpecFlow project.
 *
 * Reqnroll turns every Gherkin tag into a test category — `Category`/`TestCategory` for NUnit,
 * `TestCategory` for MSTest, a `Category` trait for xUnit — and its own test driver picks the key
 * by the framework: `UnitTestProvider == xUnit ? "Category={tag}" : "TestCategory={tag}"`. The `@`
 * belongs to the Gherkin tag and not to the category, so it is dropped; Reqnroll's docs say the
 * same and show `dotnet test --filter "TestCategory=us123&TestCategory=done"` for a `@US123`
 * feature.
 *
 * Only the documented shapes are translated: one tag, or a flat `and` chain / `or` chain into `&`
 * and `|`. Grouping and negation are not documented for these filters, and a filter that matches
 * nothing reads like a passing run, so an expression that cannot be said faithfully is refused
 * instead of guessed.
 */
object DotNetTest {
  /** The key NUnit and MSTest projects filter on. */
  const val TEST_CATEGORY = "TestCategory"

  /** The key xUnit projects filter on, where Reqnroll writes a trait instead of a category. */
  const val CATEGORY = "Category"

  /**
   * The category key of the BDD projects below [root], or null when the framework cannot be told -
   * no Reqnroll/SpecFlow reference, or more than one framework sharing one command line.
   */
  fun categoryKey(root: Path): String? {
    val frameworks = HashSet<String>()
    for (project in projects(root)) {
      frameworks += frameworks(read(project))
    }
    if (frameworks.isEmpty()) {
      return null
    }
    val xunit = frameworks.contains("xunit")
    val others = frameworks - "xunit"
    return when {
      xunit && others.isNotEmpty() -> null
      xunit -> CATEGORY
      others.contains("nunit") || others.contains("mstest") -> TEST_CATEGORY
      else -> null
    }
  }

  /** The filter for [expression] on [key], or null when its shape is not expressible. */
  fun filter(expression: TagExpressions.Expression?, key: String): String? {
    val flat = expression?.let { flatten(it) } ?: return null
    val names = flat.second.map { it.removePrefix("@") }.distinct()
    if (names.isEmpty() || names.any { it.isEmpty() || it.any { c -> c in FILTER_SYNTAX } }) {
      return null
    }
    return names.joinToString(flat.first) { "$key=$it" }
  }

  /**
   * `&` or `|` plus the tags of a flat chain; null when `not`, grouping or both operators appear.
   */
  private fun flatten(expression: TagExpressions.Expression): Pair<String, List<String>>? =
      when (expression) {
        is TagExpressions.Tag -> ATOM to listOf(expression.name)
        is TagExpressions.And -> combine(expression.left, expression.right, "&")
        is TagExpressions.Or -> combine(expression.left, expression.right, "|")
        else -> null // not (...) and the empty expression have no faithful filter
      }

  private fun combine(
      left: TagExpressions.Expression,
      right: TagExpressions.Expression,
      operator: String,
  ): Pair<String, List<String>>? {
    val a = flatten(left) ?: return null
    val b = flatten(right) ?: return null
    if (a.first != ATOM && a.first != operator) {
      return null
    }
    if (b.first != ATOM && b.first != operator) {
      return null
    }
    return operator to a.second + b.second
  }

  /** Reqnroll/SpecFlow test frameworks referenced by a project: `xunit`, `nunit`, `mstest`. */
  private fun frameworks(text: String): Set<String> {
    val found = HashSet<String>()
    for (match in PACKAGE_REFERENCE.findAll(text)) {
      val name = match.groupValues[1].lowercase()
      if (!name.contains("reqnroll") && !name.contains("specflow")) {
        continue
      }
      for (framework in FRAMEWORKS) {
        if (name.contains(framework)) {
          found.add(framework)
        }
      }
    }
    return found
  }

  /** The `.csproj` files below [root], build output excluded. */
  private fun projects(root: Path): List<Path> {
    val found = ArrayList<Path>()
    val walk =
        try {
          Files.walk(root)
        } catch (e: IOException) {
          return listOf()
        }
    walk.use { paths ->
      paths
          .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".csproj") }
          .filter { !skipped(root, it) }
          .limit(200)
          .forEach { found.add(it) }
    }
    return found
  }

  private fun skipped(root: Path, file: Path): Boolean =
      root.relativize(file).toString().split('/', '\\').any {
        it == "bin" || it == "obj" || it == "node_modules" || it.startsWith(".")
      }

  private fun read(file: Path): String =
      try {
        String(Files.readAllBytes(file), Charsets.UTF_8)
      } catch (e: IOException) {
        ""
      }

  /** Marker for a single tag inside a chain. */
  private const val ATOM = "="

  /** Characters that would change the meaning of a VSTest filter expression. */
  private const val FILTER_SYNTAX = "&|()=~!;'\""

  private val PACKAGE_REFERENCE =
      Regex("""<PackageReference\s+Include\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)

  private val FRAMEWORKS = listOf("xunit", "nunit", "mstest")
}
