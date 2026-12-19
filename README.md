# FlappyPilot 0.2 — Android / Codemagic

This is an experimental on-device Flappy Bird autopilot prototype for Android 8.0+ (tested target: Android 15 / Galaxy A17 class devices).

## What is implemented
- MediaProjection foreground service for screen capture.
- Frame detector tuned to the supplied winter Telegram game skin: red Santa hat + blue bird + orange beak, paired cyan/blue pipe runs.
- Basic gap tracking and descending-trajectory heuristic.
- AccessibilityService gesture dispatch for taps.
- Autopilot is OFF by default and can only be enabled after capture is running and the accessibility service is enabled.
- Fail-closed behavior when detection is lost or the capture service stops.
- Codemagic workflow to build a debug APK.

## Important limitations
This is **not a validated game-playing bot**. The detector is a hand-tuned pixel/shape heuristic, not a trained detector. The detector requires both a bird candidate and two pipe-body runs with a plausible gap; it rejects frames without both. It has been inspected against representative frames from the supplied 20.46-second recording, but has not been run on-device. Telegram mini-app rendering, skins, ads, screen scaling, overlays, and different Flappy Bird clones can cause false detections. No automated frame-by-frame accuracy benchmark or device/gameplay test has been performed on a Samsung Galaxy A17 4G. Do not assume it will survive a run. Autopilot must be validated in a disposable/test game session. It does not automate Telegram navigation or bypass game protections.

OpenCV 4.10.0 is included as a dependency for the next detector iteration; current frame detector uses Android Bitmap pixel sampling so the APK does not depend on OpenCV native initialization.

## Build with Codemagic
1. Push this folder to a GitHub repository (repository root must contain `codemagic.yaml`).
2. In Codemagic, add the repository and select workflow `android-apk`.
3. Start the build; download `app-debug.apk` from Artifacts.

The workflow uses Codemagic Linux with JDK 17 and the preinstalled Gradle command. Gradle 8.9 is pinned by the project configuration target; Codemagic resolves Android Gradle Plugin 8.7.3 from Maven repositories.

## Install / first run
- Install APK and open FlappyPilot.
- Tap **1 · Разрешить захват экрана**, approve Android screen-capture prompt.
- Tap **2 · Открыть специальные возможности**, enable FlappyPilot service.
- Open Telegram and start the Flappy Bird mini app.
- Only after visual detection is stable, enable Autopilot.
- Stop capture or switch app to stop; Autopilot switches off if capture is lost.

Android may display an ongoing screen-sharing notification while capture is active. The app does not silently capture the screen.
