import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  java
  id("org.jetbrains.kotlin.jvm") version "2.4.20"
  id("org.jetbrains.intellij.platform") version "2.19.0"
  id("com.diffplug.spotless") version "8.11.0"
}

group = providers.gradleProperty("pluginGroup").get()

version = providers.gradleProperty("pluginVersion").get()

/** platformLocalPath, else an installed IntelliJ IDEA, else null (download platformVersion). */
val localIde: String? =
    providers.gradleProperty("platformLocalPath").orNull?.takeIf { it.isNotBlank() }
        ?: providers
            .environmentVariable("LOCALAPPDATA")
            .orNull
            ?.let { file("$it/Programs/IntelliJ IDEA") }
            ?.takeIf { it.resolve("product-info.json").isFile }
            ?.absolutePath

repositories {
  maven(providers.gradleProperty("repositoryMaven").get())
  maven(providers.gradleProperty("repositoryIntellij").get())
  maven(providers.gradleProperty("repositoryIntellijDependencies").get())
  intellijPlatform { localPlatformArtifacts() }
}

dependencies {
  intellijPlatform {
    if (localIde != null) {
      local(localIde)
    } else {
      intellijIdea(providers.gradleProperty("platformVersion"))
    }
    // feature: run - test tree (SM runner) and the optional Java debugger integration.
    bundledPlugin("intellij.testRunner.plugin")
    bundledPlugin("com.intellij.java")
    // Fixture tests (BasePlatformTestCase) need the platform test framework on the test classpath.
    // Bundled (the IDE's lib/testFramework.jar) does not exist in the 2026.x distributions, so the
    // framework comes from the platform Maven coordinates instead.
    testFramework(TestFrameworkType.Platform)
  }
  // The IDE provides the Kotlin stdlib to the plugin; CoreTests runs outside the IDE.
  testImplementation(kotlin("stdlib"))
  // JUnit 5 for the IDE-layer unit tests under src/test/kotlin.
  testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
  // Gradle 9 no longer injects the JUnit Platform launcher itself.
  testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
  // BasePlatformTestCase (fixture tests) is JUnit 3 style; the vintage engine runs it on the
  // JUnit Platform.
  testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.11.4")
}

java {
  sourceCompatibility = JavaVersion.VERSION_21
  targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
  compilerOptions {
    jvmTarget = JvmTarget.JVM_21
    freeCompilerArgs.add("-Xjdk-release=21")
    // Inherit Java interface default methods natively instead of generating
    // synthetic bridges; the bridges made the plugin verifier count deprecated
    // and experimental ToolWindowFactory methods we never override as usages.
    freeCompilerArgs.add("-Xjvm-default=all")
  }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
  compilerOptions.jvmTarget = JvmTarget.JVM_21
}

tasks.withType<JavaCompile>().configureEach {
  options.release = 21
  options.encoding = "UTF-8"
  options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-classfile,-options", "-Werror"))
}

intellijPlatform {
  instrumentCode = false
  buildSearchableOptions = false
  pluginConfiguration {
    version = providers.gradleProperty("pluginVersion")
    ideaVersion {
      sinceBuild = providers.gradleProperty("pluginSinceBuild")
      untilBuild = provider { null }
    }
  }
}

// CoreTests: unit cases, snippet round-trips and the multi-language fixture project.
// Check more projects with: ./gradlew coreTests -PcucumberProjects=C:\src\a,C:\src\b
val coreTests =
    tasks.register<JavaExec>("coreTests") {
      group = "verification"
      description = "Runs the IDE-free CoreTests."
      classpath = sourceSets.test.get().runtimeClasspath
      mainClass = "io.github.fangzhengjie.cucumber.CoreTests"
      args(
          layout.projectDirectory
              .dir("src/test/resources/testdata/multi-language")
              .asFile
              .absolutePath)
      providers
          .gradleProperty("cucumberProjects")
          .orNull
          ?.split(',')
          ?.filter { it.isNotBlank() }
          ?.forEach { args("--project", it.trim()) }
    }

// Windows only: arguments reach a .bat wrapper (gradlew.bat, npm shims) unchanged. Runs the real
// GeneralCommandLine, so the IntelliJ Platform jars (compile classpath) are added.
val windowsArgsTest =
    tasks.register<JavaExec>("windowsArgsTest") {
      group = "verification"
      description = "Checks command-line quoting through cmd.exe on Windows."
      classpath = sourceSets.test.get().runtimeClasspath + sourceSets.test.get().compileClasspath
      mainClass =
          providers
              .gradleProperty("argsMain")
              .orElse("io.github.fangzhengjie.cucumber.WindowsArgsMain")
      onlyIf { System.getProperty("os.name").lowercase().startsWith("windows") }
    }

// Formatting: ./gradlew spotlessApply; `check` runs spotlessCheck. Test fixtures are left as they
// are (the tests rely on their exact text), and GherkinDialectData.kt is generated.
spotless {
  kotlin {
    target("src/**/*.kt")
    targetExclude("src/test/resources/**", "**/GherkinDialectData.kt")
    ktfmt("0.53").metaStyle()
  }
  kotlinGradle {
    target("*.gradle.kts")
    ktfmt("0.53").metaStyle()
  }
}

tasks {
  // CoreTests stays a plain main class run by scripts/run-core-tests.sh; the gradle test task
  // runs the JUnit 5 IDE-layer tests (FeatureLexerTest and friends).
  test { useJUnitPlatform() }
  check { dependsOn(coreTests, windowsArgsTest) }
}
