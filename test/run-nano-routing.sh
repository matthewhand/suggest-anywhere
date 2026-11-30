#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${BUILD_DEPS:?Set BUILD_DEPS to the pinned Kotlin JVM CLI jars}"
dep="$(cd "$BUILD_DEPS" && pwd)"
work="$(mktemp -d)"
trap 'rm -r -- "$work"' EXIT
compiler="$dep/kotlin-compiler-embeddable-2.3.20.jar:$dep/kotlin-stdlib-2.3.20.jar:$dep/kotlin-script-runtime-2.3.20.jar:$dep/kotlin-reflect-1.6.10.jar:$dep/kotlin-daemon-embeddable-2.3.20.jar:$dep/kotlinx-coroutines-core-jvm-1.8.0.jar:$dep/annotations-13.0.jar"
classpath="$dep/kotlin-stdlib-2.3.20.jar:$dep/kotlinx-coroutines-core-jvm-1.8.0.jar:$dep/gson-2.13.2.jar"
java -Djava.io.tmpdir="$work" -cp "$compiler" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -classpath "$classpath" adapter/src/core \
    src/main/dev/suggestanywhere/localtest/NanoDraftRouting.kt \
    src/main/dev/suggestanywhere/localtest/SearchSuggestions.kt test/NanoDraftRoutingTest.kt \
    -d "$work/tests.jar"
java -cp "$classpath:$work/tests.jar" dev.suggestanywhere.localtest.NanoDraftRoutingTestKt
