package io.github.fangzhengjie.cucumber.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * The godog suites of a Go module, as far as `go test` can see them.
 *
 * godog is wired into `go test` in two documented ways and they filter differently. A suite handed
 * its `*testing.T` (`Options.TestingT: t`) runs each scenario as a subtest named after the scenario
 * - `suite.go` calls `testingT.Run(pickle.Name, …)` - which `go test -run '^TestFeatures$/^my_
 *   scenario$'` selects. A suite driven from `TestMain` instead binds godog's own flags under a
 *   prefix (`godog.BindFlags("godog.", …)`, run as `go test --godog.tags=wip`), and that shape has
 *   no scenario filter: naming a scenario there would run every feature while naming one.
 *
 * Neither shape can be pointed at one feature file from the command line when the suite lists its
 * `Options.Paths` in code, which is what the documented examples do; naming the package is then the
 * narrowest thing available.
 */
object GoSuite {
  /**
   * A package running a godog suite.
   *
   * @property source the `*_test.go` running the suite, whose directory is the package `go test`
   *   should be pointed at
   * @property testFunction the Go test function running the suite, null when the file holds more
   *   than one and naming one would be a guess
   * @property subtests whether scenarios become subtests, which is what makes `-run` work
   * @property flagPrefix prefix godog's flags are bound to (`godog.`), null when none are
   */
  data class Suite(
      val source: Path,
      val testFunction: String?,
      val subtests: Boolean,
      val flagPrefix: String?,
  )

  /** Every suite of the module at [root], shallowest package first. */
  fun suites(root: Path): List<Suite> {
    val found = ArrayList<Suite>()
    val walk =
        try {
          Files.walk(root)
        } catch (e: IOException) {
          return listOf()
        }
    walk.use { paths ->
      paths
          .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith("_test.go") }
          .filter { !skipped(root, it) }
          .forEach { file ->
            val text = read(file)
            if (text.contains("godog")) {
              suite(file, text)?.let { found.add(it) }
            }
          }
    }
    return found.sortedBy { depth(root, it.source) }
  }

  /** The suite of [dir] when there is one, else the suite closest to [dir]. */
  fun pick(suites: List<Suite>, dir: Path?): Suite? {
    if (suites.isEmpty()) {
      return null
    }
    val parent = dir?.let { if (Files.isDirectory(it)) it else it.parent } ?: return suites.first()
    return suites
        .map { it.source.parent }
        .distinct()
        .filter { parent.startsWith(it) || it.startsWith(parent) }
        .minByOrNull { distance(parent, it) }
        ?.let { closest -> suites.first { it.source.parent == closest } } ?: suites.first()
  }

  private fun suite(file: Path, text: String): Suite? {
    val prefix = FLAG_BINDING.find(text)?.groupValues?.get(1)
    var function: String? = null
    var subtests = false
    var seen = false
    for (match in TEST_FUNCTION.findAll(text)) {
      if (!match.groupValues[2].contains("godog")) {
        continue
      }
      seen = true
      if (function == null) {
        function = match.groupValues[1]
        subtests = match.groupValues[2].contains("TestingT")
      } else {
        function = null
        break
      }
    }
    if (!seen) {
      return null
    }
    return Suite(file, function, subtests, prefix)
  }

  /** Directories `go test` does not build, plus the usual noise. */
  private fun skipped(root: Path, file: Path): Boolean =
      root.relativize(file).toString().split('/', '\\').any {
        it == "vendor" ||
            it == "testdata" ||
            it == "node_modules" ||
            it.startsWith(".") ||
            it.startsWith("_")
      }

  private fun depth(root: Path, file: Path): Int = root.relativize(file).count()

  private fun distance(from: Path, to: Path): Int =
      if (from.startsWith(to)) from.nameCount - to.nameCount else to.nameCount - from.nameCount

  private fun read(file: Path): String =
      try {
        String(Files.readAllBytes(file), Charsets.UTF_8)
      } catch (e: IOException) {
        ""
      }

  /**
   * `func TestFeatures(t *testing.T) { … }` up to the next `func `, so options are per function.
   */
  private val TEST_FUNCTION =
      Regex("""(?s)^func\s+(Test\w+)\s*\([^)]*\)\s*\{(.*?)(?=^\}|\z)""", RegexOption.MULTILINE)

  /** `godog.BindFlags("godog.", …)` / `godog.BindCommandLineFlags("godog.", …)`. */
  private val FLAG_BINDING = Regex("""Bind(?:CommandLine)?Flags\(\s*"([^"]*)"""")
}
