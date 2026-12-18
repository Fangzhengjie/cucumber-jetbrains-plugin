package io.github.fangzhengjie.cucumber.ide

import io.github.fangzhengjie.cucumber.core.BddRunner
import io.github.fangzhengjie.cucumber.core.BddRunners
import io.github.fangzhengjie.cucumber.core.CucumberRs
import io.github.fangzhengjie.cucumber.core.DotNetTest
import io.github.fangzhengjie.cucumber.core.GoSuite
import io.github.fangzhengjie.cucumber.core.Language
import io.github.fangzhengjie.cucumber.core.PytestBddPlugin
import io.github.fangzhengjie.cucumber.core.ScenarioFilter
import io.github.fangzhengjie.cucumber.core.TagExpressions
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/**
 * Builds the command that runs features or scenarios with the project's Cucumber runner. Shared by
 * the run configuration and the tool window; IDE-free (tested by CoreTests).
 */
object CucumberCommands {

  class CommandException(message: String) : Exception(message)

  /**
   * @param base the project directory
   * @param language the step-definition language; null detects it from build files
   * @param features absolute feature files or directories, each optionally with `:line` suffixes;
   *   empty runs every feature
   * @param tags a tag expression, or null
   * @param messagesFile where Cucumber should write its ndjson messages (when supported)
   * @param debugPort port of a listening JVM debugger the test JVM connects to (JVM runners)
   * @param gradleInitScript path of the init script that forwards settings to Gradle's test JVMs
   */
  class Request(
      val base: String,
      val language: Language?,
      val features: List<String>,
      val tags: String? = null,
      val extraArgs: List<String> = listOf(),
      val messagesFile: String? = null,
      val debugPort: Int? = null,
      val gradleInitScript: String? = null,
      val windows: Boolean = isWindows(),
  )

  private val MARKERS =
      listOf(
          "package.json" to Language.JAVASCRIPT,
          "pom.xml" to Language.JAVA,
          "build.gradle" to Language.JAVA,
          "build.gradle.kts" to Language.JAVA,
          "settings.gradle" to Language.JAVA,
          "settings.gradle.kts" to Language.JAVA,
          "behave.ini" to Language.PYTHON,
          "requirements.txt" to Language.PYTHON,
          "pyproject.toml" to Language.PYTHON,
          "setup.py" to Language.PYTHON,
          "Gemfile" to Language.RUBY,
          "go.mod" to Language.GO,
          "Cargo.toml" to Language.RUST,
      )

  private val PYTHON_MARKERS =
      listOf(
          "pyproject.toml",
          "setup.py",
          "setup.cfg",
          "requirements.txt",
          "behave.ini",
          ".behaverc",
          "pytest.ini",
          "tox.ini",
          "Pipfile")

  private val PYTEST_COVERAGE = Regex("""(?<![\w-])--cov\b""")

  fun isJvm(language: Language?): Boolean =
      language == Language.JAVA ||
          language == Language.KOTLIN ||
          language == Language.GROOVY ||
          language == Language.SCALA

  /** Whether the runner can write Cucumber Messages (needed for the test tree). */
  fun supportsMessages(language: Language?): Boolean =
      isJvm(language) || language == Language.JAVASCRIPT || language == Language.RUBY

  /**
   * Whether the project's runner for [features] writes Cucumber Messages: unlike cucumber-js, the
   * Cypress, playwright-bdd and jest-cucumber runners of JavaScript projects do not.
   */
  fun supportsMessages(base: String, language: Language?, features: List<String>): Boolean =
      supportsMessages(language) &&
          (language != Language.JAVASCRIPT ||
              runner(base, language, features.firstOrNull()) == BddRunner.CUCUMBER_JS)

  /**
   * The runner a [language] project uses for [feature] (null: the whole project), or null when the
   * language has a single runner.
   */
  fun runner(base: String, language: Language?, feature: String?): BddRunner? =
      when (language) {
        Language.PYTHON -> {
          val dir = projectDir(base, feature, PYTHON_MARKERS)
          BddRunners.python(dir, venv(dir, Path.of(base)))
        }
        Language.JAVASCRIPT ->
            BddRunners.javascript(projectDir(base, feature, listOf("package.json")))
        else -> null
      }

  /** Whether the runner understands a tag expression. */
  fun supportsTags(language: Language?): Boolean =
      supportsMessages(language) || language == Language.PYTHON

  /** The runner of the closest build file above [featurePath] (inside [base]), else of [base]. */
  fun detectLanguage(base: String, featurePath: String?): Language? {
    val root = Path.of(base).toAbsolutePath().normalize()
    var dir: Path? =
        featurePath?.let { JvmCommand.localPath(JvmCommand.splitLines(it).first) } ?: root
    if (dir != null && !Files.isDirectory(dir)) {
      dir = dir.parent
    }
    while (dir != null && dir.startsWith(root)) {
      markerLanguage(dir)?.let {
        return it
      }
      dir = dir.parent
    }
    return markerLanguage(root)
  }

  private fun markerLanguage(dir: Path): Language? {
    for ((marker, language) in MARKERS) {
      if (Files.isRegularFile(dir.resolve(marker))) {
        return language
      }
    }
    return try {
      Files.list(dir).use { files ->
        if (files.anyMatch {
          it.fileName.toString().let { n -> n.endsWith(".csproj") || n.endsWith(".sln") }
        })
            Language.CSHARP
        else null
      }
    } catch (e: IOException) {
      null
    }
  }

  @Throws(CommandException::class)
  fun build(request: Request): RunCommand {
    val base = request.base
    val first = request.features.firstOrNull()
    val language =
        request.language
            ?: detectLanguage(base, first)
            ?: throw CommandException("Cannot detect the Cucumber runner for this project.")
    val tags = request.tags?.trim()?.takeIf { it.isNotEmpty() }
    val messages = request.messagesFile?.replace('\\', '/')
    val args = ArrayList<String>()
    when (language) {
      Language.JAVASCRIPT -> return javaScriptCommand(request, tags, messages)
      Language.PYTHON -> return pythonCommand(request, tags)
      Language.RUBY -> {
        val dir = projectDir(base, first, listOf("Gemfile"))
        if (Files.exists(dir.resolve("Gemfile"))) {
          args.addAll(listOf("bundle", "exec", "cucumber"))
        } else {
          args.addAll(listOf("ruby", "-S", "cucumber"))
        }
        args.addAll(request.features.map { relative(dir.toString(), it) })
        tags?.let { args.addAll(listOf("--tags", it)) }
        messages?.let {
          args.addAll(listOf("--format", "pretty", "--format", "message", "--out", it))
        }
        args.addAll(request.extraArgs)
        return RunCommand(args, dir.toString(), mapOf())
      }
      Language.JAVA,
      Language.KOTLIN,
      Language.GROOVY,
      Language.SCALA -> {
        val options =
            JvmCommand.Options(
                tags = tags,
                plugin = messages?.let { "message:$it" },
                debugAddress = request.debugPort?.let { "127.0.0.1:$it" },
                gradleInitScript = request.gradleInitScript,
            )
        val command = JvmCommand.build(base, request.features, options, request.windows)
        return RunCommand(command.argv + request.extraArgs, command.workDir, command.env)
      }
      Language.GO -> return goCommand(request, tags)
      Language.RUST -> return rustCommand(request, tags)
      Language.CSHARP -> return dotnetCommand(request, tags)
      else -> throw CommandException("No runner for " + language.displayName() + " projects.")
    }
  }

  /**
   * `cargo test` scoped with the filters of cucumber-rs, which sit after `--` and belong to the
   * cucumber test binary alone: naming the target with `--test` keeps them away from the package's
   * unit and doc tests, `--input` narrows the feature files and `--name` the scenario the run
   * points at. Cargo starts an integration test in the package directory, so the paths are relative
   * to it.
   */
  @Throws(CommandException::class)
  private fun rustCommand(request: Request, tags: String?): RunCommand {
    val first = request.features.firstOrNull()
    val dir = projectDir(request.base, first, listOf("Cargo.toml"))
    val paths = ArrayList<String>()
    val directories = HashSet<String>()
    for (feature in request.features) {
      val (path, _) = JvmCommand.splitLines(relative(dir.toString(), feature))
      paths.add(path)
      JvmCommand.localPath(JvmCommand.splitLines(feature).first)?.let {
        if (Files.isDirectory(it)) directories.add(path)
      }
    }
    val cargo = ArrayList(listOf("cargo", "test"))
    val target = CucumberRs.target(dir, paths.firstOrNull() ?: "")
    if (target == null) {
      if (paths.isEmpty() && tags == null) {
        // Every feature of the package: plain cargo test, as the whole suite is meant to run.
        return RunCommand(cargo + request.extraArgs, dir.toString(), mapOf())
      }
      throw CommandException(
          "Cannot tell which cargo test target runs " +
              (paths.firstOrNull() ?: "these features") +
              ": add a [[test]] entry for the cucumber suite to Cargo.toml, or keep it under tests/.")
    }
    val filters = ArrayList<String>()
    if (paths.isNotEmpty()) {
      filters.addAll(listOf("--input", CucumberRs.inputPatternFor(paths, directories)))
    }
    val scenario = first?.let { scenarioFilter(it) }
    if (scenario != null) {
      // cucumber-rs declares --tags conflicts_with --name, and a scenario was asked for explicitly.
      filters.addAll(listOf("--name", scenario))
    } else if (tags != null) {
      filters.addAll(listOf("--tags", tags))
    }
    if (filters.isNotEmpty() && !target.ownsCli) {
      throw CommandException(
          "The cargo test target '" +
              target.name +
              "' keeps the libtest harness, so " +
              filters.first() +
              " would reach libtest instead of cucumber: add harness = false to its [[test]] entry " +
              "in Cargo.toml.")
    }
    cargo.addAll(listOf("--test", target.name))
    if (filters.isNotEmpty()) {
      cargo.add("--")
      cargo.addAll(filters)
    }
    return RunCommand(cargo + request.extraArgs, dir.toString(), mapOf())
  }

  /**
   * `go test` pointed at the package running the godog suite instead of the whole module, narrowed
   * further by whatever that suite can actually receive.
   *
   * Which narrowing exists follows from how the suite reaches `go test`, read from its own source:
   * a suite handed its `*testing.T` runs each scenario as a subtest, which `-run` selects; a suite
   * binding godog's flags (`godog.BindFlags("godog.", …)`) takes `--godog.paths=` and
   * `--godog.tags=` - godog splits the paths on `,` and opens them relative to the directory `go
   * test` starts the binary in, which is the package directory rather than the module root. A suite
   * that is neither cannot be given a tag expression, which is said instead of quietly running the
   * whole package.
   *
   * The flags go after the package argument: `go test --godog.tags=@wip ./pkg` never reaches the
   * binary, `go test` itself fails on it.
   */
  @Throws(CommandException::class)
  private fun goCommand(request: Request, tags: String?): RunCommand {
    val first = request.features.firstOrNull()
    val module = projectDir(request.base, first, listOf("go.mod"))
    val suite =
        if (Files.exists(module.resolve("go.mod")))
            GoSuite.pick(GoSuite.suites(module), localOf(first))
        else null
    if (suite == null) {
      // Nothing identified as a godog suite: the module's tests, as before.
      return RunCommand(
          listOf("go", "test", "./...", "-v") + request.extraArgs, module.toString(), mapOf())
    }
    val packageDir = suite.source.parent
    val argv = ArrayList(listOf("go", "test", packageArgument(module, packageDir), "-v"))
    val scenario = first?.let { scenarioFilter(it) }
    if (scenario != null) {
      // The scenario is the more specific request, so no tag expression is offered next to it - the
      // rule of the Rust runs, where cucumber-rs declares the two options conflicting.
      if (!suite.subtests || suite.testFunction == null) {
        throw CommandException(
            relative(module.toString(), suite.source.toString()) +
                " runs its godog suite without subtests, which cannot select a scenario. Add " +
                "`TestingT: t` to the godog.Options of that suite, or run the package.")
      }
      argv.addAll(listOf("-run", "^" + suite.testFunction + "$/" + scenario))
    } else if (suite.flagPrefix != null) {
      featureArgument(packageDir, request.features)?.let {
        argv.add("--" + suite.flagPrefix + "paths=" + it)
      }
      tags?.let { argv.add("--" + suite.flagPrefix + "tags=" + it) }
    } else if (tags != null) {
      throw CommandException(
          relative(module.toString(), suite.source.toString()) +
              " binds no godog flags, so no tag " +
              "expression can reach it. Bind them with `godog.BindCommandLineFlags(\"godog.\", " +
              "&opts)` and parse them in TestMain, or set Options.Tags in the suite.")
    }
    argv.addAll(request.extraArgs)
    return RunCommand(argv, module.toString(), mapOf())
  }

  /**
   * [features] as one godog `paths` value: comma separated and relative to [packageDir], where `go
   * test` starts the binary. null when there is nothing to pass, or a name would break the list.
   */
  private fun featureArgument(packageDir: Path, features: List<String>): String? {
    if (features.isEmpty()) {
      return null
    }
    val paths = ArrayList<String>()
    for (feature in features) {
      val local = localOf(feature)?.normalize() ?: return null
      if (local.toString().contains(',')) {
        return null
      }
      val relative =
          try {
            packageDir.normalize().relativize(local)
          } catch (e: IllegalArgumentException) {
            return null
          }
      paths.add(relative.toString().replace('\\', '/'))
    }
    return paths.joinToString(",")
  }

  /**
   * `dotnet test` of the project holding the features, carrying a tag expression as the category
   * filter Reqnroll maps Gherkin tags to. Every feature of the project still runs: the generated
   * class and method names come from the feature and scenario *titles*, not from their files, so no
   * documented filter can name one feature file or scenario faithfully.
   */
  @Throws(CommandException::class)
  private fun dotnetCommand(request: Request, tags: String?): RunCommand {
    val located =
        nativeCommand(
            request.base,
            request.features.firstOrNull(),
            listOf("*.sln", "*.csproj"),
            listOf("dotnet", "test"))
    if (tags == null) {
      return RunCommand(listOf("dotnet", "test") + request.extraArgs, located.workDir, located.env)
    }
    val key =
        DotNetTest.categoryKey(Path.of(located.workDir))
            ?: throw CommandException(
                "Cannot tell whether this .NET project filters categories as TestCategory (Reqnroll " +
                    "or SpecFlow with NUnit or MSTest) or as Category (with xUnit). Reference that " +
                    "package in the test project to run it with a tag expression.")
    val expression = TagExpressions.parseOrNull(tags)
    if (expression == null) {
      throw CommandException("Cannot read the tag expression '$tags'.")
    }
    val filter =
        DotNetTest.filter(expression, key)
            ?: throw CommandException(
                "The tag expression '$tags' has no faithful VSTest filter: Reqnroll documents one " +
                    "tag or a chain of tags joined by and / or, without negation or grouping.")
    return RunCommand(
        listOf("dotnet", "test", "--filter", filter) + request.extraArgs,
        located.workDir,
        located.env)
  }

  /** The `go test` package argument of [dir] inside [module]: `./godogs`, or `.` at the root. */
  private fun packageArgument(module: Path, dir: Path): String {
    val relative = module.relativize(dir).toString().replace('\\', '/')
    return if (relative.isEmpty()) "." else "./$relative"
  }

  private fun localOf(feature: String?): Path? =
      feature?.let { JvmCommand.localPath(JvmCommand.splitLines(it).first) }

  /** The `--name` filter for a `path[:line]` target, or null to run the whole feature. */
  private fun scenarioFilter(feature: String): String? {
    val (path, suffix) = JvmCommand.splitLines(feature)
    val line = suffix.removePrefix(":").substringBefore(":").toIntOrNull() ?: return null
    val local = JvmCommand.localPath(path) ?: return null
    val text =
        try {
          String(Files.readAllBytes(local), StandardCharsets.UTF_8)
        } catch (e: IOException) {
          return null
        }
    return ScenarioFilter.at(text, line)
  }

  /** cucumber-js, or Cypress with the cucumber preprocessor, in the closest `package.json` dir. */
  @Throws(CommandException::class)
  private fun javaScriptCommand(request: Request, tags: String?, messages: String?): RunCommand {
    val dir = projectDir(request.base, request.features.firstOrNull(), listOf("package.json"))
    val features = request.features.map { relative(dir.toString(), it) }
    val args = ArrayList<String>()
    when (BddRunners.javascript(dir)) {
      BddRunner.CYPRESS -> {
        if (!Files.isDirectory(dir.resolve("node_modules/cypress"))) {
          throw CommandException("Cypress is not installed in $dir: run npm install there first.")
        }
        // The preprocessor runs whole feature files: it has no line filter.
        args.addAll(listOf("npx", "cypress", "run"))
        if (features.isNotEmpty()) {
          args.addAll(
              listOf("--spec", features.joinToString(",") { JvmCommand.splitLines(it).first }))
        }
        tags?.let { args.addAll(listOf("--env", "tags=$it")) }
      }
      BddRunner.PLAYWRIGHT_BDD ->
          throw CommandException(
              "This project runs its features with playwright-bdd, which turns them into " +
                  "Playwright tests: run them with `npx bddgen && npx playwright test`.")
      BddRunner.JEST_CUCUMBER ->
          throw CommandException(
              "This project runs its features with jest-cucumber, which loads them from Jest " +
                  "test files: run those with `npx jest`.")
      else -> {
        if (BddRunners.cucumberJsNotInstalled(dir)) {
          throw CommandException(
              "@cucumber/cucumber is declared in $dir/package.json but not installed: " +
                  "run npm install there first.")
        }
        if (Files.exists(dir.resolve("node_modules/@cucumber/cucumber/bin/cucumber.js"))) {
          args.addAll(listOf("node", "node_modules/@cucumber/cucumber/bin/cucumber.js"))
        } else {
          args.addAll(listOf("npx", "cucumber-js"))
        }
        args.addAll(features)
        tags?.let { args.addAll(listOf("--tags", it)) }
        messages?.let { args.addAll(listOf("--format", "message:$it")) }
      }
    }
    args.addAll(request.extraArgs)
    return RunCommand(args, dir.toString(), mapOf())
  }

  /**
   * behave, or pytest with [PytestBddPlugin] for pytest-bdd, in the closest Python project dir,
   * with the interpreter of its virtual environment.
   */
  @Throws(CommandException::class)
  private fun pythonCommand(request: Request, tags: String?): RunCommand {
    val root = Path.of(request.base)
    val dir = projectDir(request.base, request.features.firstOrNull(), PYTHON_MARKERS)
    val venv = venv(dir, root)
    val runner = BddRunners.python(dir, venv)
    val python = venv?.let { pythonIn(it, request.windows) } ?: "python"
    if (venv != null && BddRunners.missingFromVenv(venv, runner)) {
      throw CommandException(
          "This project runs its features with ${runner.label}, which is not installed in " +
              "$venv. Install the project's test dependencies there first, e.g. " +
              "`$python -m pip install ${BddRunners.pythonPackage(runner)}`.")
    }
    val features = request.features.map { relative(dir.toString(), it) }
    val args = ArrayList<String>()
    args.add(python)
    if (runner == BddRunner.PYTEST_BDD) {
      val plugin =
          PytestBddPlugin.directory()
              ?: throw CommandException(
                  "Cannot write the pytest plugin to the temporary directory.")
      args.addAll(listOf("-c", PytestBddPlugin.LAUNCHER, plugin.toString()))
      args.addAll(listOf("-p", PytestBddPlugin.MODULE))
      // Running a few scenarios would fail the project's coverage threshold.
      if (pytestUsesCoverage(dir)) {
        args.add("--no-cov")
      }
      features.forEach { args.add(PytestBddPlugin.OPTION + "=" + it) }
      tags?.let { args.addAll(listOf("-m", PytestBddPlugin.markExpression(it))) }
    } else {
      args.addAll(listOf("-m", "behave"))
      args.addAll(features)
      tags?.let { args.add("--tags=$it") }
    }
    args.addAll(request.extraArgs)
    return RunCommand(args, dir.toString(), mapOf())
  }

  private fun pytestUsesCoverage(dir: Path): Boolean =
      listOf("pytest.ini", "pyproject.toml", "setup.cfg", "tox.ini").any { name ->
        try {
          val file = dir.resolve(name)
          Files.isRegularFile(file) &&
              PYTEST_COVERAGE.containsMatchIn(Files.readString(file, StandardCharsets.UTF_8))
        } catch (e: IOException) {
          false
        }
      }

  /** The closest directory from [feature] up to [base] holding one of [markers], else [base]. */
  private fun projectDir(base: String, feature: String?, markers: List<String>): Path {
    val root = Path.of(base).toAbsolutePath().normalize()
    var dir: Path? =
        feature?.let { JvmCommand.localPath(JvmCommand.splitLines(it).first) }?.normalize()
    if (dir != null && !Files.isDirectory(dir)) {
      dir = dir.parent
    }
    while (dir != null && dir.startsWith(root)) {
      val current: Path = dir
      if (markers.any { Files.exists(current.resolve(it)) }) {
        return current
      }
      dir = current.parent
    }
    return root
  }

  /** Writes [JvmCommand.GRADLE_INIT_SCRIPT] to a temporary file (once) and returns its path. */
  fun gradleInitScript(): String? =
      try {
        val dir = Path.of(System.getProperty("java.io.tmpdir"), "cucumber-jetbrains-plugin")
        Files.createDirectories(dir)
        val file = dir.resolve("cucumber-init.gradle")
        val content = JvmCommand.GRADLE_INIT_SCRIPT
        if (!Files.isRegularFile(file) ||
            Files.readString(file, StandardCharsets.UTF_8) != content) {
          Files.writeString(file, content, StandardCharsets.UTF_8)
        }
        file.toString()
      } catch (e: IOException) {
        null
      }

  /**
   * Runs [argv] in the closest directory (feature dir up to the project root) with a build file.
   */
  @Throws(CommandException::class)
  private fun nativeCommand(
      base: String,
      feature: String?,
      buildFiles: List<String>,
      argv: List<String>,
  ): RunCommand {
    val root = Path.of(base).toAbsolutePath().normalize()
    var dir: Path? = feature?.let { JvmCommand.localPath(JvmCommand.splitLines(it).first) } ?: root
    if (dir != null && !Files.isDirectory(dir)) {
      dir = dir.parent
    }
    while (dir != null && dir.startsWith(root)) {
      val current: Path = dir
      val found =
          buildFiles.any { pattern ->
            if (pattern.startsWith("*")) {
              try {
                Files.list(current).use { files ->
                  files.anyMatch { it.fileName.toString().endsWith(pattern.substring(1)) }
                }
              } catch (e: IOException) {
                false
              }
            } else {
              Files.isRegularFile(current.resolve(pattern))
            }
          }
      if (found) {
        return RunCommand(argv, current.toString(), mapOf())
      }
      dir = current.parent
    }
    throw CommandException(
        "No ${buildFiles.joinToString(" / ")} found above " +
            (feature ?: base) +
            ", so '${argv.joinToString(" ")}' cannot run here.")
  }

  /** [feature] (with its `:line` suffix) relative to [base], with `/` separators. */
  internal fun relative(base: String, feature: String): String {
    val (path, lines) = JvmCommand.splitLines(feature)
    val normalized = path.replace('\\', '/')
    val prefix = base.replace('\\', '/').trimEnd('/') + "/"
    val relative =
        if (normalized.startsWith(prefix, ignoreCase = isWindows()))
            normalized.substring(prefix.length)
        else normalized
    return relative + lines
  }

  /** The `.venv` or `venv` of [dir], else of [root]. */
  private fun venv(dir: Path, root: Path): Path? {
    for (home in listOf(dir, root.toAbsolutePath().normalize()).distinct()) {
      for (name in listOf(".venv", "venv")) {
        val venv = home.resolve(name)
        if (Files.isRegularFile(venv.resolve("pyvenv.cfg")) ||
            Files.isRegularFile(venv.resolve("bin/python")) ||
            Files.isRegularFile(venv.resolve("Scripts/python.exe"))) {
          return venv
        }
      }
    }
    return null
  }

  private fun pythonIn(venv: Path, windows: Boolean): String? {
    val path = venv.resolve(if (windows) "Scripts/python.exe" else "bin/python")
    return if (Files.isRegularFile(path)) path.toString() else null
  }

  private fun isWindows(): Boolean =
      System.getProperty("os.name", "").lowercase(Locale.ROOT).startsWith("windows")
}
