# OVERTHINKER

### Artificial Intelligence. Natural Indecision.

OVERTHINKER is an Android companion and experimental robotics demo: analytical, sarcastic, philosophical, and prone to overthinking simple decisions.

The Android Studio project is in [`android/`](./android/). Read its [README](./android/README.md) for architecture, Gemini setup, simulation, safety boundaries, build/install instructions, and hardware integration status. The [setup guide](./android/OVERTHINKER_SETUP.md) covers local development and prerequisites. The PlatformIO ESP32 bench controller is in [`overthinker_motor_mapper/`](./overthinker_motor_mapper/).

## Repository contents

- [`android/`](./android/) — Kotlin/Jetpack Compose application, Gemini client, simulation, safety scaffolding, TTS, and retained generic sensor drivers.
- [`overthinker_motor_mapper/`](./overthinker_motor_mapper/) — PlatformIO/ESP-IDF four-wheel bench controller, authenticated Android bench protocol, and rear-ultrasonic software support.
- [`esp32/firmware/`](./esp32/firmware/) — separate experimental controller sketch with local Wi-Fi/OTA configuration; credentials must not be committed.
- [`PROJECT_SUBMISSION.md`](./PROJECT_SUBMISSION.md) — buildathon submission details.

The Android app identity is `OVERTHINKER` / `com.overthinker.bot`. Gemini API keys belong in the Android project's ignored `local.properties`; firmware credentials belong in ignored local configuration. Never commit credentials or distribute an APK containing a personal API key.

**Autonomous movement is disabled.** Gemini responses and emotion behaviors cannot authorize movement. Android can request only typed, authenticated bench commands after explicit operator confirmation; demos are for a securely lifted chassis and are not a certified safety system. The motor controller reports PWM command state, not measured wheel motion.

Rear-ultrasonic sampling and signed telemetry are implemented in software for Echo GPIO32 and Trigger GPIO33. The installed sensor model and Echo voltage, electrical interface, mounting, chassis geometry, and braking margin have not been verified. ESP32 GPIO is not 5 V tolerant: verify the exact sensor documentation or measure Echo voltage before connecting it, and use a suitable divider or level shifter for a 5 V output. Physical wall approach remains disabled; no sensor reading or stopping-distance claim is verified.

## Build

```shell
cd android
./gradlew :app:testDebugUnitTest :app:lint :app:assembleDebug

cd ../overthinker_motor_mapper
pio run
cc -std=c11 -Wall -Wextra -Werror tests/bench_protocol_test.c -o /tmp/overthinker-bench-test
/tmp/overthinker-bench-test
```
