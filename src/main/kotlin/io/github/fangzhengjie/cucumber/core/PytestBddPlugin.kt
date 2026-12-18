package io.github.fangzhengjie.cucumber.core

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * The pytest plugin that runs chosen pytest-bdd scenarios: pytest-bdd binds features to test
 * functions, so `pytest path.feature:line` does not work. Loaded with `-p` [MODULE], it takes
 * `--cucumber-feature path[:line...]` and keeps the matching scenarios, Examples blocks or rows.
 */
object PytestBddPlugin {

  const val MODULE = "cucumber_jetbrains_pytest"

  const val OPTION = "--cucumber-feature"

  /** Starts pytest with the directory (first argument) holding [MODULE] on `sys.path`. */
  const val LAUNCHER =
      "import sys,pytest;sys.path.insert(0,sys.argv.pop(1));sys.exit(pytest.main(sys.argv[1:]))"

  val SOURCE: String =
      """
      # pytest plugin of the Cucumber JetBrains plugin: runs only the chosen pytest-bdd scenarios.
      #
      # --cucumber-feature PATH[:LINE...] (repeatable) keeps the scenarios of that feature file or
      # directory; a line selects the feature (its Feature line), a scenario, an Examples block or one
      # example row. Tests that are not pytest-bdd scenarios are deselected.

      import os

      import pytest


      def pytest_addoption(parser):
          parser.addoption(
              "--cucumber-feature",
              action="append",
              default=[],
              dest="cucumber_features",
              help="Feature file or directory, optionally with :LINE suffixes (Cucumber JetBrains plugin)",
          )


      def _norm(path):
          return os.path.normcase(os.path.realpath(path))


      def _split(entry):
          parts = entry.split(":")
          lines = []
          while len(parts) > 1 and parts[-1].isdigit():
              lines.insert(0, int(parts.pop()))
          return ":".join(parts), lines


      def _template(function):
          if function is None:
              return None
          template = getattr(function, "__scenario__", None)
          if template is not None:
              return template
          try:
              from pytest_bdd.scenario import scenario_wrapper_template_registry
          except ImportError:
              return None
          try:
              return scenario_wrapper_template_registry.get(function)
          except TypeError:
              return None


      _row_cache = {}


      def _tables(filename, start, end):
          # Row lines of each table between lines start and end (inclusive), the last one read to its end.
          key = (filename, start, end)
          if key not in _row_cache:
              try:
                  with open(filename, encoding="utf-8") as handle:
                      lines = handle.read().splitlines()
              except OSError:
                  lines = []
              tables = []
              for number in range(start, len(lines) + 1):
                  text = lines[number - 1].strip()
                  if text.startswith("|"):
                      if not tables or tables[-1][1]:
                          tables.append([[], False])
                      tables[-1][0].append(number)
                  elif text and not text.startswith("#"):
                      if tables:
                          tables[-1][1] = True
                      if tables and tables[-1][0][-1] > end:
                          break
              _row_cache[key] = [rows for rows, _ in tables]
          return _row_cache[key]


      def _locate(template, index):
          # (Examples line, row line) of the index-th example of the scenario outline.
          filename = template.feature.filename
          examples = getattr(template, "examples", None)
          if isinstance(examples, (list, tuple)):
              for block in examples:
                  count = len(getattr(block, "examples", None) or [])
                  if index < count:
                      line = getattr(block, "line_number", None)
                      if line is None:
                          return None, None
                      tables = _tables(filename, line + 1, line + 1)
                      rows = tables[0][1:] if tables else []
                      return line, (rows[index] if index < len(rows) else None)
                  index -= count
              return None, None
          # pytest-bdd < 8 merges every Examples block into one object at the last block's line: its rows
          # are the last data rows (headers excluded) of the tables from the scenario to that block.
          line = getattr(examples, "line_number", None)
          count = len(getattr(examples, "examples", None) or [])
          if line is None or index >= count:
              return None, None
          tables = _tables(filename, template.line_number + 1, line + 1)
          rows = [row for table in tables for row in table[1:]]
          rows = rows[len(rows) - count :] if len(rows) >= count else []
          return None, (rows[index] if index < len(rows) else None)


      class _Scenario:
          def __init__(self, item, template):
              self.item = item
              feature = template.feature
              self.filename = _norm(feature.filename)
              self.feature_line = getattr(feature, "line_number", None)
              self.line = template.line_number
              self.block_line = None
              self.row_line = None
              callspec = getattr(item, "callspec", None)
              if callspec is not None and "_pytest_bdd_example" in callspec.indices:
                  self.block_line, self.row_line = _locate(template, callspec.indices["_pytest_bdd_example"])

          def matches(self, line):
              return line in (self.feature_line, self.line) or (
                  line is not None and line in (self.block_line, self.row_line)
              )


      def _selected(scenarios, path, lines):
          target = _norm(path)
          prefix = target.rstrip(os.sep) + os.sep
          in_scope = [s for s in scenarios if s.filename == target or s.filename.startswith(prefix)]
          if not lines:
              return in_scope
          chosen = []
          for line in lines:
              exact = [s for s in in_scope if s.matches(line)]
              if not exact:
                  # A header row, a step or a description: the closest scenario (and block) above it.
                  above = [s for s in in_scope if s.line <= line]
                  if above:
                      start = max(s.line for s in above)
                      exact = [s for s in above if s.line == start]
                      blocks = [s.block_line for s in exact if s.block_line and s.block_line <= line]
                      if blocks:
                          exact = [s for s in exact if s.block_line == max(blocks)]
              chosen.extend(s for s in exact if s not in chosen)
          return chosen


      @pytest.hookimpl(tryfirst=True)
      def pytest_collection_modifyitems(config, items):
          scenarios = []
          for item in items:
              template = _template(getattr(item, "obj", None))
              if template is not None and getattr(template, "feature", None) is not None:
                  scenarios.append(_Scenario(item, template))
          entries = config.getoption("cucumber_features")
          if entries:
              base = str(config.invocation_params.dir)
              keep = set()
              for entry in entries:
                  path, lines = _split(entry)
                  if not os.path.isabs(path):
                      path = os.path.join(base, path)
                  keep.update(id(s.item) for s in _selected(scenarios, path, lines))
          else:
              keep = {id(s.item) for s in scenarios}
          deselected = [item for item in items if id(item) not in keep]
          if deselected:
              config.hook.pytest_deselected(items=deselected)
          items[:] = [item for item in items if id(item) in keep]
          if not items:
              reporter = config.pluginmanager.get_plugin("terminalreporter")
              if reporter is not None:
                  reporter.write_line(
                      "No pytest-bdd scenario matches the selected features. Are they bound with "
                      "scenarios() or @scenario in a collected test module?",
                      yellow=True,
                  )
      """
          .trimIndent()

  /** Writes [SOURCE] to a temporary directory (once) and returns that directory. */
  fun directory(): Path? =
      try {
        val dir =
            Path.of(System.getProperty("java.io.tmpdir"), "cucumber-jetbrains-plugin", "pytest")
        Files.createDirectories(dir)
        val file = dir.resolve("$MODULE.py")
        if (!Files.isRegularFile(file) ||
            Files.readString(file, StandardCharsets.UTF_8) != SOURCE) {
          Files.writeString(file, SOURCE, StandardCharsets.UTF_8)
        }
        dir
      } catch (e: IOException) {
        null
      }

  /** A Cucumber tag expression as a pytest `-m` expression: pytest-bdd tags become marks. */
  fun markExpression(tags: String): String = tags.replace(Regex("""(?<![\w])@(?=[^\s()])"""), "")
}
