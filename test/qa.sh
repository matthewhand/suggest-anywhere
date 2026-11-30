#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${QA_TOOLS:?Set QA_TOOLS to the directory prepared by test/qa-tools.py}"
: "${ANDROID_HOME:?Android SDK 35 is required}"
export BUILD_DEPS="$QA_TOOLS/compiler"
export JACOCO_HOME="$QA_TOOLS/jacoco"
export HOST_TEST_LIBS="$QA_TOOLS/host-libs"
export ROBOLECTRIC_SDK_DIR="$QA_TOOLS/sdk"
python3 test/qa-tools.py "$QA_TOOLS"
"${GRADLE_BIN:-gradle}" --offline --no-daemon --max-workers=2 --console=plain \
  -I test/coverage-classpath.gradle compileDebugKotlin writeCoverageClasspath
export QA_RUNTIME_CLASSPATH="$PWD/build/qa/classpath/runtime.txt"
python3 test/measure-coverage.py --out build/qa/core
export CORE_COVERAGE_EXEC="$PWD/build/qa/core/coverage.exec"
python3 test/android-host.py build/qa/android
