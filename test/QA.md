# Run the complete offline QA suite

Use the Android SDK, Gradle and JDK versions in the root README, plus Python 3.11 or newer. The test suite runs without a Google account, Firebase project, phone, Android emulator or model request. Its API 31 environment uses Robolectric 4.14.1. The additional API 35 archive supplies its compile SDK.

For the first setup, choose a cache outside the source checkout. Both tools and app dependencies must be cached before going offline.

```sh
export QA_TOOLS="$HOME/.cache/suggest-anywhere/qa-v1"
python3 test/qa-tools.py --fetch "$QA_TOOLS"
gradle -I test/coverage-classpath.gradle compileDebugKotlin writeCoverageClasspath
```

The tool lock records the SHA-256 of each public Maven artifact, including the Kotlin compiler and JaCoCo 0.8.13. The preparation command verifies each download. Set JAVA_HOME and ANDROID_HOME as for a normal app build. Set GRADLE_BIN if Gradle is outside PATH. Subsequent runs use the local caches.

```sh
bash test/qa.sh
```

The command compiles the actual debug variant and runs the Kotlin scenario suites and Android component tests against that bytecode. The Android tests run the IME controls, settings activities, consent activity and projection service. A synthetic OS producer supplies padded RGBA image planes. An injected test transport observes bytes and returns controlled outcomes. Separate tests feed synthetic Firebase SDK response objects to the same production validation used by a real request.

JaCoCo uses offline class instrumentation for Robolectric, which transforms classes in its own classloader. The report merges those probes with the Kotlin suite. Open `build/qa/android/html/index.html`, `merged.xml` or `source-files.csv` in the same directory. The command exits unsuccessfully if either whole-app line or branch coverage is below 80%.

The denominator includes all executable production classes from this Android variant with debug information, including each unvisited line and branch in OS-facing code, Firebase integration and the response schema. There are no application-class exclusion patterns in the report. Third-party libraries, tests, Android framework code and historical source outside this APK's configured source sets have no place in its denominator. JaCoCo merges source lines that compile to multiple classes and applies its standard bytecode filters. Source-file line totals can differ from JaCoCo's whole-bundle counter.

The suite uses synthetic responses and an API 31 Android host. Live cloud responses and physical-device behavior require separate verification.
