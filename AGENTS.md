# AGENTS.md

Guidance for coding agents working in this repository.

## What this is

An IntelliJ IDEA plugin for Cucumber: Gherkin language support (lexer, parser, PSI,
inspections, completions) plus step-definition indexing, snippets, run configurations
and usage reports. Kotlin on the IntelliJ Platform plugin toolchain
(`org.jetbrains.intellij.platform`), single Gradle module, version from
`gradle.properties` (`pluginVersion`, `pluginSinceBuild`, …).

## Commands

| Task | Command |
| --- | --- |
| IDE-free core tests (fast, no IntelliJ SDK) | `sh scripts/run-core-tests.sh` |
| Full build + checks | `./gradlew build` |
| Packaging wrapper | Windows: `build.ps1`; macOS/Linux: `sh build.sh` (`-install` copies into the IDE plugin directory) |
| Core tests via Gradle | `./gradlew coreTests` |
| Windows argument-quoting test | `./gradlew windowsArgsTest` |
| Format | `./gradlew spotlessApply` (`check` runs `spotlessCheck`) |

`./gradlew test` runs the IDE-layer tests (see pitfalls). `CoreTests` is a plain `main` class
run by both the Gradle task and `scripts/run-core-tests.sh`; `ReviewFixTests` and
`WindowsArgsTest` are additional mains. `ArgDump` exists only as the target of the
Windows quoting test.

CI has two checks, both required: **Core logic tests (IDE-free)** runs
`scripts/run-core-tests.sh`; **Build plugin zip** runs the Gradle build. A change to
`ide/` code is only compiled by the latter — see pitfalls.

## Layout

- `src/main/kotlin/…/core/` — IDE-free logic: Gherkin dialects, step patterns,
  snippets, tag expressions, hooks model, file templates. **Must stay free of
  IntelliJ imports**: `scripts/run-core-tests.sh` and the fast CI job compile only
  `core/`, `lang/` and three `ide/` files (`JvmCommand`, `CucumberCommands`,
  `RunCommand`).
- `…/lang/` — one adapter per language (Jvm, JavaScript, Python, Ruby, Rust, Go,
  C#, C++, …): step-definition patterns, parameter types, snippets, hooks.
- `…/feature/` — Gherkin language plumbing: file type, lexer, parser definition, PSI
  elements, completions, inspections, line markers.
- `…/ide/` — everything IntelliJ-facing: `StepIndex`/`StepUsageIndex` (project-wide
  step and hook indexes), intentions, quick fixes, actions, tool window, run
  configuration, launcher.
- `src/test/kotlin/…/` — `CoreTests` (the suite), `ReviewFixTests`,
  `WindowsArgsTest`, `ArgDump`.
- `src/test/resources/testdata/` — fixture projects (`multi-language`, `ambiguous`)
  that `CoreTests` resolves steps against. Fixtures are deliberately unformatted:
  tests depend on their exact text.

## Conventions

- One PR per focused change; squash to a single commit before merging
  (`git reset --soft <base>` + force-push, or let the platform squash-merge).
  Never stack review commits on an open PR.
- PR titles, bodies and review comments in English; commit messages in English.
- Keep diffs small and reviewable; split unrelated concerns into separate PRs.
- Formatting is ktfmt 0.53 meta-style via Spotless. Do not reformat
  `src/test/resources/**` or the generated `GherkinDialectData.kt`.
- New behaviour in `core/` gets a case in `CoreTests`; run
  `sh scripts/run-core-tests.sh` before pushing and report the check count.
- `build.ps1` and `build.sh` wrap the same Gradle invocation and install layout;
  keep their flags and IDE-search behaviour in sync when changing either.

## Pitfalls

- The Gradle build downloads the whole IDE platform. On networks where that is
  blocked (proxy `403 URLBlocked`) local `./gradlew compileKotlin` cannot run; in
  that case the **Build plugin zip** CI check is the only compiler for `ide/`
  changes — review that layer extra carefully before pushing.
- `scripts/run-core-tests.sh` compiles a fixed file list. New IDE-free source must
  live in `core/` or `lang/`, or be added to that list, or CI will not see it.
- Step definition detection is text/regex based (no language PSI, no other plugin).
  Constants concatenated at runtime, macros or multi-line annotations in step files
  can be missed or misread; that is the accepted trade-off for staying standalone.
- `pluginSinceBuild = 262` matches the platform we compile against (2026.2).
  Lowering it means auditing every platform API the plugin touches first.
- Tool-window scan results live in the platform's `CachedValuesManager` with explicit
  dependencies, so invalidation and disposal are the platform's job; do not replace
  them with a hand-rolled cache.
- IDE-layer tests live in `src/test/kotlin` and run through `./gradlew test`; CI runs
  them in the build-plugin job. Plain unit tests use JUnit 5; editor-level behaviour
  (gutter markers, Ctrl+B handlers, actions) uses light platform fixtures
  (`BasePlatformTestCase`, JUnit 3 style, run by the vintage engine), e.g.
  `ControllerNavigationTest`. The fixtures need the `test-framework` artifacts plus a
  few from `repositoryIntellijDependencies`; where a proxy blocks that repository, pass
  `-PrepositoryIntellijDependencies=file:///…` pointing at a local stand-in repository
  (the classes themselves come from the IDE given by `platformLocalPath`).
- Adapters gate parsing with `mayContainSteps`; when adding a new kind of
  declaration (steps already there, hooks added recently), update the gate too or
  files containing only those declarations are never parsed.
- `StepIndex` caches parsed files by timestamp; `StepUsageIndex` derives usage and
  tag data from it. Both feed the unused-steps and unused-hooks reports — keep the
  three in sync when adding indexed declarations.
- Git access: the default credential helper may lack write access; push with a
  token URL when that happens. `github.com` connectivity can be flaky while
  `api.github.com` stays up; retry pushes before assuming an auth problem.