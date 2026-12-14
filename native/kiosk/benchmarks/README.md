# Frame performance checks

Run the kiosk build first. The benchmark loads the packaged assets from `build/base.apk`. Use JDK 17, Android SDK 34 and a JVM classpath containing JUnit 4.13.2, Robolectric 4.15.1 and their runtime dependencies, including the classes from AndroidX Test monitor and Espresso idling-resource AARs. Set `ROBOLECTRIC_CP` to that classpath and run `bash native/kiosk/benchmarks/run.sh` from the repository root.

The workload uses a seven-day forecast with 168 hourly readings, six sky types and a 1280 × 800 Canvas. Each CPU sample measures the calling thread. Each series discards the first four runs and reports the median of the next 15. Compare the same machine and power mode. The full rebuild disables reuse. The hourly case alternates the next reading and the temperature case changes today's marker and headline.

The JSON-to-pixels measurement includes parsing, preparing the scene and drawing one frame to a bitmap. It excludes network, persistence, the display compositor and GPU presentation. The shorter measurements isolate scene preparation. The test compares cached and uncached pixels and checks redraws and automatic return using a controlled clock. Timing varies, so only functional regressions fail the run.

For a separate local HTTP comparison run `pnpm check` then `BENCH_SYNC=1 pnpm test:worker`. This alternates the full settings route with a matching display revision on the same local D1 database. Bytes count the response body only. Run `PhotoCacheTest` with the other plain JVM tests to check album replacement and orphan cleanup.

On hardware, sample the LAN health endpoint separately during snow, scrolling, precipitation, drawing and idle. An idle forecast should stop requesting frames. Choreographer intervals measure callback cadence during activity. Confirm input latency and display smoothness on the physical LCD.
