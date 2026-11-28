# OVERTHINKER

### Artificial Intelligence. Natural Indecision.

OVERTHINKER is an Android companion for an experimental mobile robot: analytical, sarcastic, philosophical, and prone to overthinking simple decisions.

The Android Studio project is in [`android/`](./android/). Read its [README](./android/README.md) for architecture, Gemini setup, simulation, safety boundaries, build/install instructions, and hardware integration status. The [setup guide](./android/OVERTHINKER_SETUP.md) covers local development and hardware prerequisites.

## Repository contents

- [`android/`](./android/) — Kotlin/Jetpack Compose application, Gemini client, simulation, safety scaffolding, TTS, and retained generic sensor drivers.
- [`esp32/firmware/`](./esp32/firmware/) — experimental four-wheel controller sketch; not integrated with the Android app or verified for physical use. Local Wi-Fi/OTA configuration is required and must not be committed.
- [`pcb/OVERTHINKER-Robot/`](./pcb/OVERTHINKER-Robot/) — retained robot power/ESP32 board design and manufacturing exports. Verify the design and electrical limits before fabrication or use.

The Android app identity is `OVERTHINKER` / `com.overthinker.bot`. Gemini API keys belong in the Android project's ignored `local.properties`; firmware credentials belong in the ignored local firmware configuration. Neither should be committed or distributed in an APK.

**Physical movement is not integrated or verified.** Android-side quick commands are AI tests only. The firmware sketch and PCB are prototype artifacts, not a validated safety system; the app has no verified motor transport or physical emergency-stop channel. Do not use this repository as authorization to operate powered hardware.

## Build

```shell
cd android
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:lint
```
