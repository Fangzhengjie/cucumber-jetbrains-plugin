package io.github.fangzhengjie.cucumber.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * How a `cargo test` run is scoped with the [`cucumber`](https://crates.io/crates/cucumber) crate.
 *
 * cucumber-rs reads its own filters *after* the `--` separator of `cargo test`: `--input <glob>`
 * restricts the feature files, `--name <regex>` the scenarios by name and `--tags <tagexpr>` by
 * tag. The filters may only reach the cucumber test binary, so the target has to be named: without
 * `--test <target>` the same flags are handed to every unit and doc test of the package, and
 * libtest rejects them as unknown flags.
 *
 * `--tags` is declared `conflicts_with = "name"`, so a scenario filter wins over a tag expression:
 * both at once would make the runner exit with a CLI error.
 */
object CucumberRs {

  /**
   * A `cargo test` target of a package: its name, the source file holding it, and whether cucumber
   * owns its command line (`harness = false`). The filters below only reach the runner when it
   * does: with libtest's harness the flags are libtest's own and unknown ones are rejected.
   */
  data class Target(val name: String, val source: Path, val ownsCli: Boolean = false)

  /**
   * The test targets of the package rooted at [packageDir]: the `[[test]]` entries of its
   * `Cargo.toml`, plus the `tests/<name>.rs` and `tests/<name>/main.rs` layout unless the package
   * sets `autotests = false`.
   */
  fun testTargets(packageDir: Path): List<Target> {
    val manifest = packageDir.resolve("Cargo.toml")
    val declared = declaredTargets(manifest, packageDir)
    if (read(manifest).contains(Regex("""(?m)^\s*autotests\s*=\s*false"""))) {
      return declared
    }
    val tests = packageDir.resolve("tests")
    if (!Files.isDirectory(tests)) {
      return declared
    }
    val inferred = ArrayList<Target>()
    try {
      Files.list(tests).use { entries ->
        entries.sorted().forEach { entry ->
          val name = entry.fileName.toString()
          if (name.endsWith(".rs")) {
            inferred.add(Target(name.substring(0, name.length - 3), entry))
          } else if (Files.isDirectory(entry)) {
            val main = entry.resolve("main.rs")
            if (Files.isRegularFile(main)) {
              inferred.add(Target(name, main))
            }
          }
        }
      }
    } catch (e: IOException) {
      return declared
    }
    // A `[[test]]` entry renames or moves what the layout would infer, so it wins by name.
    val names = declared.mapTo(HashSet()) { it.name }
    return declared + inferred.filter { it.name !in names }
  }

  /**
   * The target that runs [featureRelPath] (relative to [packageDir], `/` separators, may be empty
   * for every feature), or null when the package has no cucumber target or they cannot be told
   * apart. A target is chosen by the path its sources hand to the runner: `run("tests/features")`
   * covers `tests/features/book/cli.feature`.
   */
  fun target(packageDir: Path, featureRelPath: String): Target? {
    val cucumber =
        testTargets(packageDir).filter { read(it.source).contains("cucumber", ignoreCase = true) }
    if (cucumber.isEmpty()) {
      return null
    }
    if (cucumber.size == 1) {
      return cucumber.first()
    }
    if (featureRelPath.isEmpty()) {
      return null
    }
    var best: Target? = null
    var bestLength = -1
    for (target in cucumber) {
      for (literal in stringLiterals(read(target.source))) {
        val path = literal.trimStart('.', '/')
        if (path.length > bestLength && covers(path, featureRelPath)) {
          best = target
          bestLength = path.length
        }
      }
    }
    return best
  }

  /** The scenario containing [line] (1-based), or null when that line selects the whole feature. */
  fun scenarioAt(outline: FeatureOutline.Outline, line: Int): String? =
      outline.scenarios.firstOrNull { line >= it.line && line < it.endLine }?.name

  /**
   * [name] as a `--name` regex matching that scenario and nothing else. Example rows are not named
   * apart from their outline, so an exact match runs an outline with all of its examples — like the
   * JVM runners do.
   */
  fun nameFilter(name: String): String {
    val escaped = StringBuilder("^")
    for (char in name) {
      if (char in REGEX_METACHARACTERS) {
        escaped.append('\\')
      }
      escaped.append(char)
    }
    return escaped.append('$').toString()
  }

  /** [path] as an `--input` glob that matches just that file: wildcards of the name are escaped. */
  fun inputPattern(path: String): String {
    val glob = StringBuilder()
    for (char in path) {
      if (char in GLOB_METACHARACTERS) {
        glob.append('\\')
      }
      glob.append(char)
    }
    return glob.toString()
  }

  /**
   * The `--input` glob for [paths] (relative to the package, `/` separators, no `:line` suffix).
   * [directories] names the entries that are directories, which run every feature under them.
   * Several paths collapse onto their common directory: cucumber-rs takes a single glob.
   */
  fun inputPatternFor(paths: List<String>, directories: Set<String> = emptySet()): String {
    if (paths.isEmpty()) {
      return ""
    }
    if (paths.size == 1) {
      return patternFor(paths.first(), paths.first() in directories)
    }
    val parts = paths.map { it.substringBeforeLast('/', "").split("/") }
    val names = parts.first().commonWith(parts.drop(1)).filter { it.isNotEmpty() }
    val directory = if (names.isEmpty()) "" else names.joinToString("/")
    return directoryPattern(directory)
  }

  /** A glob of every feature under [path], which is either a directory or a single file. */
  private fun patternFor(path: String, isDirectory: Boolean): String =
      if (isDirectory) directoryPattern(path) else inputPattern(path)

  private fun directoryPattern(directory: String): String =
      inputPattern(directory.trimEnd('/') + (if (directory.isEmpty()) "" else "/")) + "**/*.feature"

  private fun covers(directory: String, featureRelPath: String): Boolean =
      directory.isNotEmpty() &&
          (featureRelPath == directory || featureRelPath.startsWith(directory.trimEnd('/') + "/"))

  /** The `[[test]]` entries of [manifest]: `path` is optional and defaults to `tests/<name>.rs`. */
  private fun declaredTargets(manifest: Path, packageDir: Path): List<Target> {
    val targets = ArrayList<Target>()
    var name: String? = null
    var path: String? = null
    var ownsCli = false
    var inTest = false

    fun close() {
      val declared = name
      if (inTest && declared != null) {
        val file = path ?: "tests/$declared.rs"
        targets.add(Target(declared, packageDir.resolve(file), ownsCli))
      }
      name = null
      path = null
      ownsCli = false
    }

    for (line in read(manifest).lines()) {
      val trimmed = line.trim()
      if (trimmed.startsWith("[")) {
        close()
        inTest = trimmed.startsWith("[[test]]")
        continue
      }
      if (!inTest) {
        continue
      }
      val assignment = KEY_VALUE.matchEntire(trimmed) ?: continue
      val value = assignment.groupValues[2].trim('"', '\'')
      when (assignment.groupValues[1]) {
        "name" -> name = value
        "path" -> path = value
        // harness = false is what lets cucumber read the command line itself.
        "harness" -> ownsCli = value == "false"
      }
    }
    close()
    return targets
  }

  private fun stringLiterals(text: String): List<String> =
      STRING_LITERAL.findAll(text).map { it.groupValues[1] }.toList()

  private fun read(file: Path): String =
      try {
        if (Files.isRegularFile(file)) String(Files.readAllBytes(file), Charsets.UTF_8) else ""
      } catch (e: IOException) {
        ""
      }

  /** `\Q…\E` is not understood by Rust's `regex` crate, so the metacharacters go one by one. */
  private const val REGEX_METACHARACTERS = ".^$*+?()[]{}|\\"

  private const val GLOB_METACHARACTERS = "*?[]\\"

  private val KEY_VALUE = Regex("""^(\w+)\s*=\s*(.+)$""")

  private val STRING_LITERAL = Regex(""""([^"\\\n]*)"""")

  private fun List<String>.commonWith(others: List<List<String>>): List<String> {
    var common = this
    for (other in others) {
      common = common.zip(other).takeWhile { it.first == it.second }.map { it.first }
    }
    return common
  }
}
