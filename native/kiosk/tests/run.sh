#!/usr/bin/env bash
set -euo pipefail
sdk="${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK}"
json="${JSON_JAR:?Set JSON_JAR to the org.json jar}"
[[ "$json" = /* ]] || json="$PWD/$json"
cd "$(dirname "$0")/.."
[[ -d build/classes && -f "$json" ]] || { echo "Build the kiosk and check JSON_JAR first" >&2; exit 1; }
classpath="build/classes:$json:$sdk/platforms/android-34/android.jar"
app=$(cat build/gen/application-id)
tests=tests
if [[ -d build/gen/tests ]]; then tests=build/gen/tests; fi
mkdir -p build/tests
javac -cp "$classpath" -d build/tests "$tests"/*Test.java
for test in "$tests"/*Test.java; do
  java -cp "build/tests:$classpath" "$app.$(basename "$test" .java)"
done
