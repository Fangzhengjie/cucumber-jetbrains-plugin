# Development

Contributing and maintainer documentation for the Cucumber JetBrains Plugin.
For user-facing documentation (features, running, install, limitations) see the
[README](../README.md).

## Build

Requirements: JDK 21+. The build uses the Gradle wrapper (Gradle 9.7.1), Kotlin 2.4 and the
IntelliJ Platform Gradle Plugin 2.x. The version is `pluginVersion` in `gradle.properties`. The
plugin compiles against an installed IntelliJ IDEA 2026.2
(`%LOCALAPPDATA%\Programs\IntelliJ IDEA`), or `-PplatformLocalPath=<IDE home>`. When neither
exists, IntelliJ IDEA `platformVersion` is downloaded.

```powershell
./gradlew.bat build              # compile + CoreTests + format check + build/distributions/cucumber-jetbrains-plugin-<version>.zip
./gradlew.bat spotlessApply      # format Kotlin sources and build scripts (ktfmt, Meta style)
./gradlew.bat buildPlugin        # plugin zip only
./gradlew.bat runIde             # start a sandbox IDE with the plugin
./gradlew.bat coreTests -PcucumberProjects=C:\src\my-service   # also check that project's steps all resolve
```

GitHub Actions runs the same checks on every push and pull request: the IDE-free core logic tests
and a full plugin build against a downloaded IntelliJ IDEA (`.github/workflows/ci.yml`). Locally,
the core tests also run without Gradle and without an IDE:

```sh
sh scripts/run-core-tests.sh
```

`build.ps1` (Windows) and `build.sh` (macOS and Linux) wrap the same build and can install
the result:

```powershell
./build.ps1 -Project C:\src\my-service        # build + CoreTests, also checking that project
./build.ps1 -Install -IdeHome "$env:LOCALAPPDATA\Programs\IntelliJ IDEA"   # install (IDE must be closed)
```

```sh
sh build.sh -project ~/src/my-service                        # build + CoreTests, also checking that project
sh build.sh -install -ide-home "/Applications/IntelliJ IDEA.app"   # install (IDE must be closed)
```

`-install` unpacks the zip and copies it into the IDE plugin directory (`~/Library/Application
Support/JetBrains/<id>/plugins` on macOS, `~/.local/share/JetBrains/<id>/plugins` on Linux);
without `-ide-home` it searches for an installed JetBrains IDE.

Repositories default to Maven Central, the Gradle Plugin Portal and JetBrains. Behind a corporate
mirror, override `repositoryMaven`, `repositoryGradlePlugins`, `repositoryIntellij` and
`repositoryIntellijDependencies` in `~/.gradle/gradle.properties`. If `services.gradle.org` is
blocked, also place the Gradle distribution in the wrapper cache.

`CoreTests` (no IDE, no JUnit) runs unit cases for the IDE-free `core` package (literals, patterns,
Gherkin dialects, formatter, outlines, tags, tag expressions, renames, run commands, Cucumber
Messages) and a create-step snippet round-trip for every language (generate, insert, re-parse, must
match). It also checks that every step in `src/test/resources/testdata/multi-language` matches
exactly one definition.


## Debug the plugin in IDEA

**Sandbox first.** `./gradlew runIde` (macOS / Linux) or `./gradlew.bat runIde` (Windows) starts a
throwaway sandbox IDE that loads the plugin from this project, with its own config, system and
plugin directories — the fastest way to check a change without touching your main IDE.

**With breakpoints: remote-debug an installed IDE.**

1. Build the zip: `./gradlew buildPlugin`. On Windows an installed IDEA is detected automatically
   (`%LOCALAPPDATA%\Programs\IntelliJ IDEA`); elsewhere pass the IDE home, e.g.
   `-PplatformLocalPath="/Applications/IntelliJ IDEA.app/Contents"` (macOS) or the extracted
   distribution directory (Linux).
2. Close the target IDE, then install the plugin into it the same way as in **Install** above
   (*Install Plugin from Disk…* → `build/distributions/cucumber-jetbrains-plugin-<version>.zip`;
   Windows: `./build.ps1 -IdeHome "C:\Path\To\IntelliJ IDEA" -Install`).
3. In the target IDE, open *Help | Edit Custom VM Options…*. Preserve the existing options and add:

   ```text
   -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:5005
   ```

   Restart that IDE. Use `suspend=y` instead of `suspend=n` only when you need to stop the IDE
   before plugin initialization; it will wait for the debugger before starting.
4. Open this project in IDEA, select **Cucumber Remote Debug** in the run-configuration selector
   (the shared `.run/Cucumber Remote Debug.run.xml` attaches to `127.0.0.1:5005`), and click
   **Debug**.
5. Set breakpoints in `CucumberToolWindowFactory` for sidebar interactions, or in
   `feature/FeatureParserDefinition`, `feature/FeatureStepInspection`, and `StepIndex` for parsing and
   step resolution. Rebuild and reinstall after changing code; close the target IDE before using
   `-Install` again.

For startup/plugin-loading failures, inspect *Help | Show Log in Explorer* in the target IDE and
check `idea.log`. Include the complete exception and `Caused by` stack when reporting an error.


## Verify inside a real IDE

`scripts/verify-in-ide.ps1` starts an IDE headless in a throwaway sandbox (its own config, system
and plugin directories and a copy of the project; nothing of yours is touched), disables Gherkin,
runs the plugin's own step-resolution inspection, and fails on unexpected problems or plugin errors.

```powershell
./scripts/verify-in-ide.ps1                                          # src/test/resources/testdata/multi-language in RustRover: 0 / 0
./scripts/verify-in-ide.ps1 -Control                                 # baseline without the plugin
./scripts/verify-in-ide.ps1 -IdeHome "$env:LOCALAPPDATA\Programs\WebStorm"
./scripts/verify-in-ide.ps1 -Project src\test\resources\testdata\ambiguous -ExpectUndefined 1 -ExpectAmbiguous 1
./scripts/verify-in-ide.ps1 -Project C:\src\my-service
```

`scripts/format-in-ide.ps1` runs the IDE's command-line formatter (`bin\format.bat`) in a sandbox on a
messy `.feature` file and checks the plugin's Gherkin formatting result.

`./scripts/verify-navigation.ps1 -Unused` adds unused definitions to a copy of the fixture (Java, Go,
Python, Rust), runs *Find Unused Step Definitions* (Find tool window), the editor's *Delete Unused
Step Definition* and the bulk deletion, prints the edited files, checks every step still resolves and
undoes the deletion.


## Layout

```
src/main/kotlin/io/github/fangzhengjie/cucumber/
  core/     IDE-free logic: languages, patterns, literal readers, snippets, Gherkin dialects and line
            classification (GherkinSyntax), formatter, outlines, tags, run commands
  feature/  standalone feature file type, lexer/parser, PSI, highlighting, completion, inspections,
            formatting, structure view, folding
  lang/     one adapter per source language: parse step definitions, write snippets
  ide/      step index and usages, navigation, rename, tool window, run configuration, settings
src/test/kotlin/…/CoreTests.kt   dependency-free tests (./gradlew.bat coreTests)
src/test/resources/testdata/multi-language/  features + step files in every language (all must resolve)
src/test/resources/testdata/ambiguous/ one undefined and one ambiguous step (negative IDE check)
```

For coding-agent guidance (commands, conventions, pitfalls), see [AGENTS.md](AGENTS.md).


## Maintainer guidelines

Conventions that maintainers and contributors follow in this repository:

- **Pull requests**: small and focused, one squash-merged commit per PR, English title, body and
  comments. Split unrelated changes into separate PRs.
- **Checks**: a PR must be green on CI — the *Core logic tests (IDE-free)* job and the *Build
  plugin zip* job. Run them locally first: `sh scripts/run-core-tests.sh` (fast, no IDE needed) and
  `./gradlew spotlessCheck buildPlugin`.
- **Formatting**: Kotlin sources are formatted with spotless (ktfmt, Meta style); run
  `./gradlew spotlessApply` before pushing.
- **Tests**: every new step-definition language or syntax shape gets coverage in
  `src/test/resources/testdata/multi-language` (each feature must resolve to exactly one
  definition); negative cases (undefined, ambiguous steps) go to `testdata/ambiguous`.
- **Compatibility**: the plugin supports platform build 262+ (`since-build="262"`). Before widening
  the range, install the built zip in a real IDE of the new line and review Plugin Verifier
  warnings.
- **Releases**: bump `pluginVersion` in `gradle.properties` — a published version is never reused —
  then dispatch the *Release* workflow on the `stable` channel; the zip is uploaded to the
  JetBrains Marketplace and waits for review. The Marketplace token exists only as the Actions
  secret `MARKETPLACE_PERMANENT_TOKEN` and is never committed.
- **Issues**: triage with labels (`bug`, `enhancement`, `question`), and reply with the release
  version that contains the fix once it ships.
