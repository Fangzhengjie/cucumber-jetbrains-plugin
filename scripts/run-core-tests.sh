#!/bin/sh
# Compile and run the IDE-free CoreTests without the IntelliJ Platform.
#
# The gradle build resolves the whole IDE platform, which is heavy and fragile
# on CI. The CoreTests only needs the pure-Kotlin core/lang sources plus three
# IDE-free ide files, so it is compiled here directly with kotlinc from Maven
# Central artifacts. Run it as: sh scripts/run-core-tests.sh
set -e

KOTLIN_VERSION=2.3.20
REFLECT_VERSION=2.2.10
DEPS=${DEPS_DIR:-$HOME/.cache/cucumber-core-tests-deps}
OUT=${OUT_DIR:-build/core-tests-classes}
MAIN=src/main/kotlin/io/github/fangzhengjie/cucumber
TEST=src/test/kotlin/io/github/fangzhengjie/cucumber

mkdir -p "$DEPS" "$OUT"

fetch() {
  # fetch <maven path> <local name>
  if [ ! -f "$DEPS/$2" ]; then
    curl -sSfL -o "$DEPS/$2" "https://repo.maven.apache.org/maven2/$1"
  fi
}

fetch "org/jetbrains/kotlin/kotlin-compiler-embeddable/$KOTLIN_VERSION/kotlin-compiler-embeddable-$KOTLIN_VERSION.jar" kotlin-compiler-embeddable.jar
fetch "org/jetbrains/kotlin/kotlin-stdlib/$KOTLIN_VERSION/kotlin-stdlib-$KOTLIN_VERSION.jar" kotlin-stdlib.jar
fetch "org/jetbrains/kotlin/kotlin-script-runtime/$KOTLIN_VERSION/kotlin-script-runtime-$KOTLIN_VERSION.jar" kotlin-script-runtime.jar
fetch "org/jetbrains/kotlin/kotlin-reflect/$REFLECT_VERSION/kotlin-reflect-$REFLECT_VERSION.jar" kotlin-reflect.jar
fetch "org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330.jar" trove4j.jar
fetch "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.9.0/kotlinx-coroutines-core-jvm-1.9.0.jar" kotlinx-coroutines-core-jvm.jar
fetch "org/jetbrains/annotations/23.0.0/annotations-23.0.0.jar" annotations.jar

COMPILER_CP="$DEPS/kotlin-compiler-embeddable.jar:$DEPS/kotlin-stdlib.jar:$DEPS/kotlin-reflect.jar:$DEPS/kotlin-script-runtime.jar:$DEPS/trove4j.jar:$DEPS/kotlinx-coroutines-core-jvm.jar:$DEPS/annotations.jar"

rm -rf "$OUT"
mkdir -p "$OUT"

java -cp "$COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -cp "$DEPS/kotlin-stdlib.jar" -jvm-target 21 -nowarn \
  -d "$OUT" \
  "$MAIN"/core/*.kt \
  "$MAIN"/lang/*.kt \
  "$MAIN"/ide/JvmCommand.kt \
  "$MAIN"/ide/CucumberCommands.kt \
  "$MAIN"/ide/RunCommand.kt \
  "$TEST"/CoreTests.kt \
  "$TEST"/ReviewFixTests.kt

java -cp "$OUT:$DEPS/kotlin-stdlib.jar" io.github.fangzhengjie.cucumber.CoreTests \
  src/test/resources/testdata/multi-language