#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
sdk="${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK}"
cp="${ROBOLECTRIC_CP:?Provide Robolectric 4.15.1, JUnit 4.13.2 and dependencies}:$sdk/platforms/android-34/android.jar"
app=$(cat build/gen/application-id)
benchmark=benchmarks/ForecastBenchmark.java
if [[ -d build/gen/benchmarks ]]; then benchmark=build/gen/$benchmark; fi
mkdir -p build/bench
javac -cp "build/classes:$cp" -d build/bench "$benchmark"
java -Xmx512m -Drobolectric.dependency.repo.url=https://repo.maven.apache.org/maven2 -cp "build/bench:build/classes:$cp" org.junit.runner.JUnitCore "$app.ForecastBenchmark"
