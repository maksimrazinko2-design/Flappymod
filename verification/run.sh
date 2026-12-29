#!/usr/bin/env sh
# Verifies the pure control/detection logic WITHOUT Gradle or Android SDK.
# Requires JDK 17+ (uses the javac module via `java -m`). Kotlin sources are NOT compiled here;
# these are line-by-line Java ports of PixelDetector.kt, FlightControlPolicy.kt and FrameTimestampMapper.kt.
# Keep the ports in sync with the Kotlin code when it changes.
set -eu
cd "$(dirname "$0")"
rm -rf out && mkdir out
java -m jdk.compiler/com.sun.tools.javac.Main -d out PixelDetector.java FlightControlPolicy.java FrameTimestampMapper.java Harness.java Sim.java
java -cp out Harness
echo "Simulation (ASSUMED physics, not calibrated to the game): java -cp out Sim"
