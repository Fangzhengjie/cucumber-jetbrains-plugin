package io.github.fangzhengjie.cucumber.core

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/** The tool that executes a project's features; one step-definition language can have several. */
enum class BddRunner(val label: String) {
  BEHAVE("behave"),
  PYTEST_BDD("pytest-bdd"),
  CUCUMBER_JS("cucumber-js"),
  CYPRESS("Cypress (cypress-cucumber-preprocessor)"),
  PLAYWRIGHT_BDD("playwright-bdd"),
  JEST_CUCUMBER("jest-cucumber"),
}

/**
 * Tells which [BddRunner] a project uses from its dependency declarations, configuration files and
 * installed packages, so that a pytest-bdd project is not started with behave (or a Cypress project
 * with cucumber-js). IDE-free: reads files only.
 */
object BddRunners {

  private val PYTEST_BDD_DEPENDENCY = Regex("""pytest[-_]bdd""", RegexOption.IGNORE_CASE)

  /**
   * `behave` as a requirement: a requirements / setup.cfg / Pipfile / conda line (`behave==1.2.6`,
   * `- behave`) or a quoted PEP 508 string (`"behave>=1"`), not the English verb.
   */
  private val BEHAVE_DEPENDENCY =
      Regex(
          """(?m)(^\s*(-\s*)?behave\s*($|[<>=!~;\[#])|["']behave\s*([<>=!~;\[]|["']))""",
          RegexOption.IGNORE_CASE)

  private val PYTHON_DEPENDENCY_FILES =
      listOf("pyproject.toml", "setup.py", "setup.cfg", "Pipfile", "tox.ini", "environment.yml")

  private val BEHAVE_CONFIG_FILES = listOf("behave.ini", ".behaverc", "features/environment.py")

  private val BEHAVE_CONFIG_SECTION = Regex("""(?m)^\s*\[(tool\.)?behave]""")

  private val PYTEST_BDD_IMPORT = Regex("""(?m)^\s*(from|import)\s+pytest_bdd\b""")

  private val BEHAVE_IMPORT = Regex("""(?m)^\s*(from|import)\s+behave\b""")

  private val SKIPPED_DIRECTORIES =
      setOf("node_modules", "venv", "env", "site-packages", "build", "dist", "__pycache__")

  private const val MAX_SCANNED_FILES = 2000

  private val CUCUMBER_JS_CONFIG_FILES =
      listOf(
          "cucumber.js",
          "cucumber.cjs",
          "cucumber.mjs",
          "cucumber.json",
          "cucumber.yaml",
          "cucumber.yml")

  /**
   * The Python runner of the project in [dir]; [venv] is its virtual environment, if any. Declared
   * dependencies and behave configuration decide first, then the installed packages, then the
   * imports of the project's sources; behave when nothing tells.
   */
  fun python(dir: Path, venv: Path?): BddRunner {
    val declarations = pythonDeclarations(dir)
    val declared =
        decide(
            declarations.any { PYTEST_BDD_DEPENDENCY.containsMatchIn(it) },
            BEHAVE_CONFIG_FILES.any { Files.isRegularFile(dir.resolve(it)) } ||
                declarations.any {
                  BEHAVE_CONFIG_SECTION.containsMatchIn(it) || BEHAVE_DEPENDENCY.containsMatchIn(it)
                })
    if (declared != null) {
      return declared
    }
    val sitePackages = venv?.let { sitePackages(it) }
    val installed =
        sitePackages?.let {
          decide(
              Files.isDirectory(it.resolve("pytest_bdd")), Files.isDirectory(it.resolve("behave")))
        }
    return installed
        ?: decide(importsInSources(dir, PYTEST_BDD_IMPORT), importsInSources(dir, BEHAVE_IMPORT))
        ?: BddRunner.BEHAVE
  }

  /** The runner one signal points at, or null when both or neither do. */
  private fun decide(pytestBdd: Boolean, behave: Boolean): BddRunner? =
      when {
        pytestBdd && !behave -> BddRunner.PYTEST_BDD
        behave && !pytestBdd -> BddRunner.BEHAVE
        else -> null
      }

  /** The importable module of a Python runner. */
  fun pythonModule(runner: BddRunner): String =
      if (runner == BddRunner.PYTEST_BDD) "pytest_bdd" else "behave"

  /** The pip package of a Python runner. */
  fun pythonPackage(runner: BddRunner): String =
      if (runner == BddRunner.PYTEST_BDD) "pytest-bdd" else "behave"

  /**
   * Whether [venv] certainly lacks [runner]: its own `site-packages` is readable, does not see the
   * system packages and has no such module. False when that cannot be told.
   */
  fun missingFromVenv(venv: Path, runner: BddRunner): Boolean {
    val sitePackages = sitePackages(venv) ?: return false
    return !Files.isDirectory(sitePackages.resolve(pythonModule(runner)))
  }

  /** `site-packages` of [venv], or null if unknown or if the venv also sees the system packages. */
  internal fun sitePackages(venv: Path): Path? {
    val config = read(venv.resolve("pyvenv.cfg")) ?: return null
    if (Regex("""(?mi)^\s*include-system-site-packages\s*=\s*true""").containsMatchIn(config)) {
      return null
    }
    val windows = venv.resolve("Lib").resolve("site-packages")
    if (Files.isDirectory(windows)) {
      return windows
    }
    for (lib in listOf("lib", "lib64")) {
      val dir = venv.resolve(lib)
      if (!Files.isDirectory(dir)) {
        continue
      }
      try {
            Files.list(dir).use { entries ->
              entries
                  .filter { it.fileName.toString().startsWith("python") }
                  .map { it.resolve("site-packages") }
                  .filter { Files.isDirectory(it) }
                  .findFirst()
                  .orElse(null)
            }
          } catch (e: IOException) {
            null
          }
          ?.let {
            return it
          }
    }
    return null
  }

  private fun pythonDeclarations(dir: Path): List<String> {
    val files = ArrayList<Path>()
    PYTHON_DEPENDENCY_FILES.mapTo(files) { dir.resolve(it) }
    files.addAll(requirementFiles(dir))
    files.addAll(requirementFiles(dir.resolve("requirements")))
    return files.mapNotNull { read(it) }
  }

  private fun requirementFiles(dir: Path): List<Path> =
      try {
        if (!Files.isDirectory(dir)) listOf()
        else
            Files.list(dir).use { entries ->
              entries
                  .filter {
                    val name = it.fileName.toString().lowercase(Locale.ROOT)
                    name.endsWith(".txt") || name.endsWith(".in")
                  }
                  .filter {
                    it.parent.fileName?.toString() == "requirements" ||
                        it.fileName.toString().lowercase(Locale.ROOT).contains("requirements")
                  }
                  .toList()
            }
      } catch (e: IOException) {
        listOf()
      }

  /** Whether a `.py` file under [dir] (bounded walk, no venvs or hidden dirs) matches [pattern]. */
  private fun importsInSources(dir: Path, pattern: Regex): Boolean {
    var scanned = 0
    fun walk(current: Path, depth: Int): Boolean {
      val entries =
          try {
            Files.list(current).use { it.sorted().toList() }
          } catch (e: IOException) {
            return false
          }
      for (entry in entries) {
        if (scanned >= MAX_SCANNED_FILES) {
          return false
        }
        val name = entry.fileName.toString()
        if (Files.isDirectory(entry)) {
          if (depth < 6 && !name.startsWith(".") && name !in SKIPPED_DIRECTORIES) {
            if (walk(entry, depth + 1)) {
              return true
            }
          }
        } else if (name.endsWith(".py")) {
          scanned++
          if (read(entry)?.let { pattern.containsMatchIn(it) } == true) {
            return true
          }
        }
      }
      return false
    }
    return walk(dir, 0)
  }

  /** The JavaScript runner of the project whose `package.json` is in [dir]. */
  fun javascript(dir: Path): BddRunner {
    val manifest = read(dir.resolve("package.json")) ?: return BddRunner.CUCUMBER_JS
    fun declares(name: String) =
        Regex("\"" + Regex.escape(name) + "\"\\s*:").containsMatchIn(manifest)
    val cucumber = declares("@cucumber/cucumber") || declares("cucumber")
    if (cucumber && CUCUMBER_JS_CONFIG_FILES.any { Files.isRegularFile(dir.resolve(it)) }) {
      return BddRunner.CUCUMBER_JS
    }
    return when {
      declares("playwright-bdd") -> BddRunner.PLAYWRIGHT_BDD
      declares("@badeball/cypress-cucumber-preprocessor") ||
          declares("cypress-cucumber-preprocessor") -> BddRunner.CYPRESS
      declares("jest-cucumber") -> BddRunner.JEST_CUCUMBER
      else -> BddRunner.CUCUMBER_JS
    }
  }

  /** Whether `package.json` in [dir] declares cucumber-js but `node_modules` lacks it. */
  fun cucumberJsNotInstalled(dir: Path): Boolean {
    val manifest = read(dir.resolve("package.json")) ?: return false
    return Regex("\"@cucumber/cucumber\"\\s*:").containsMatchIn(manifest) &&
        !Files.isDirectory(dir.resolve("node_modules/@cucumber/cucumber"))
  }

  private fun read(path: Path): String? =
      try {
        if (Files.isRegularFile(path)) Files.readString(path, StandardCharsets.UTF_8) else null
      } catch (e: IOException) {
        null
      }
}
