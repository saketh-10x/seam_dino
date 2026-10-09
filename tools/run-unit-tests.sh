#!/usr/bin/env bash
# Compiles the pure-Kotlin core (app/src/main/java/.../core) and the JVM unit tests with kotlinc and
# runs them with JUnit 4. Same tests Gradle runs with `./gradlew testDebugUnitTest`, without needing Gradle.
#
#   KOTLIN_HOME   kotlinc distribution (default /opt/tools/kotlinc)
#   JUNIT_JAR     junit-4.13.2.jar      HAMCREST_JAR  hamcrest-core-1.3.jar
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KOTLIN_HOME="${KOTLIN_HOME:-/opt/tools/kotlinc}"
JUNIT_JAR="${JUNIT_JAR:-/opt/tools/junit-4.13.2.jar}"
HAMCREST_JAR="${HAMCREST_JAR:-/opt/tools/hamcrest-core-1.3.jar}"
OUT="$ROOT/build/unit"

rm -rf "$OUT"
mkdir -p "$OUT/classes"

CORE_SRC="$ROOT/app/src/main/java/com/saketh/liftfuel/core"
TEST_SRC="$ROOT/app/src/test/java"

"$KOTLIN_HOME/bin/kotlinc" -nowarn -jvm-target 17 -d "$OUT/classes" -cp "$JUNIT_JAR:$HAMCREST_JAR" "$CORE_SRC" "$TEST_SRC" 2>&1 \
  | grep -v '^warning: unable to find kotlin-stdlib.jar' || true
[ -n "$(find "$OUT/classes" -name '*Test.class' -print -quit)" ] || { echo "compilation failed" >&2; exit 1; }

TESTS=$(cd "$TEST_SRC" && find . -name '*Test.kt' | sed 's|^\./||; s|\.kt$||; s|/|.|g' | sort)
java -cp "$OUT/classes:$KOTLIN_HOME/lib/kotlin-stdlib.jar:$JUNIT_JAR:$HAMCREST_JAR" org.junit.runner.JUnitCore $TESTS
