# OVERTHINKER

### Artificial Intelligence. Natural Indecision.

OVERTHINKER is an Android companion for a small experimental robot. It is designed to feel like an analytical, sarcastic, curious character whose defining trait is thinking too much and doing too little.

The app provides a Compose dashboard, Gemini conversation, personality modes, an emotion-reactive face, inner monologue, Android text-to-speech, test scenarios, app-side safety checks, and an authenticated ESP32 bench client. It is **not an autonomous motor controller**. A physical demo requires explicit operator confirmation and the ESP32's existing typed command, lease, watchdog, and STOP protections; software STOP is not an independent hardware emergency stop.

## Application structure

The Android application is the Gradle `:app` module. Its namespace and application ID are both `com.overthinker.bot`.

| Package | Responsibility |
| --- | --- |
| `ai/` | Gemini Interactions API client, response schema and validation, prompt, and bounded conversation history |
| `core/` | Personality and mood, robot context, simulation scenarios, state machine, safety supervisor/gate, command lifecycle, STOP handling, and event log |
| `hardware/lidar/` | Retained YDLIDAR X2 USB-serial driver, scan model, and directional-sector classifier |
| `hardware/sensors/` | Phone IMU and phone battery monitoring |
| `speech/` | Android TextToSpeech setup, settings, and lifecycle |
| `ui/` | Compose dashboard, animated face, chat, inner monologue, diagnostics, and speech controls |
| `OverthinkerActivity.kt` / `OverthinkerViewModel.kt` | Android entry point and screen state/orchestration |

The duplicate Android source tree and unrelated legacy software modules have been removed. The retained LiDAR and sensor classes are reusable integration components; they are not evidence of a complete, validated robot.

## Technology

- Kotlin and Jetpack Compose with Material 3
- Android SDK: minimum 26, compile/target 37
- Gemini Developer API over OkHttp; Gson for JSON
- Kotlin coroutines and lifecycle-aware ViewModels/flows
- Android TextToSpeech
- USB Serial for Android, retained for YDLIDAR USB-host access
- JUnit 4 unit tests

## Gemini API setup

The app requests `gemini-3.5-flash-lite` through the Gemini Interactions API. Requests use the configured system instruction, typed conversation history, schema-constrained JSON, minimal thinking, and `store=false`. The complete response is locally validated before it is accepted. No alternate model is silently substituted.

1. Create a Gemini API key in [Google AI Studio](https://aistudio.google.com/apikey).
2. In the Android project root, add this property to `local.properties`, preserving any existing Android SDK settings:

   ```properties
   GEMINI_API_KEY=YOUR_API_KEY
   ```

3. Sync Gradle and run the `app` configuration.

`local.properties` is ignored by Git. The app reads the value during the build and embeds it in `BuildConfig`, so it can be extracted from an APK. This is suitable only for private development/testing; do not distribute an APK containing a personal key. Use a protected backend proxy and rotate/restrict the key before public release. The app does not print the key or display it in the UI.

## Simulation and safety

Simulation fixtures include clear path, obstacles ahead/behind, stale or invalid scans, missing sensor data, and conversation-only context. Quick movement phrases are sent to the AI for testing and **never directly drive motors**. Validated emotions select only predefined stationary performances; neither Gemini output nor food topics grant movement permission.

The app starts `DISARMED`. The supervisor and local safety gate treat AI responses as untrusted proposals. The separate bench panel requires a user-confirmed demo, verifies the paired ESP32 identity and signed telemetry, and sends only typed protocol actions. PANIC_SHIVER runs continuously under the ESP32 heartbeat lease until stopped or interrupted; movement checks are explicitly for a securely lifted chassis. A local STOP cancels pending AI/performance work and requests ESP32 neutral PWM when paired, but a physical power cutoff remains necessary.

The app-side state machine and safety checks are not a certified safety system. Independent hardware interlocks, a verified emergency stop, robot geometry, and calibrated sensor clearances are required before physical operation.

## Hardware status

### YDLIDAR X2 and USB OTG

The X2 serial driver, scan data type, USB permission handling, and directional scan classifier are retained under `hardware/lidar/`. The driver uses Android USB host support and the USB-serial library. The current dashboard does not connect the driver to live robot context or safety decisions; complete-scan boundaries and installation-specific calibration are not verified. No physical sensor test is claimed.

To prepare for later testing, use a compatible USB OTG adapter, connect the sensor, and grant Android's USB permission prompt. Do not treat the current app as a live LiDAR monitor or use its scan output to authorize motion.

### ESP32

The PlatformIO/ESP-IDF bench controller and Android protocol are documented in [`../overthinker_motor_mapper/README.md`](../overthinker_motor_mapper/README.md). Pairing secrets are stored using Android Keystore; authenticated requests and status responses use HMAC proofs. Commands are constrained to the existing motor mixer and explicit bench authorization. PWM neutral telemetry is controller output state, not measured wheel motion.

The separate Arduino sketch in `../esp32/firmware/overthinker_robot_controller.ino` remains experimental and is not the Android bench protocol. Its Wi-Fi and OTA credentials belong in local-only configuration. Do not commit credentials or connect either prototype controller to an untrusted network.

The PlatformIO firmware samples the rear ultrasonic sensor on Echo GPIO32 and Trigger GPIO33 and includes signed status fields for range, validity, wall threshold, reading age, and sensor error. The sensor model, Echo voltage, divider/level-shifter, mounting, chassis footprint, offset, latency, and stopping margin have not been verified. **Do not connect Echo until its output voltage is verified; ESP32 GPIO is not 5 V tolerant. Physical wall approach remains disabled**, and no physical reading or safe stopping distance is claimed.

### Sensors and voice

The phone IMU provides relative orientation only; it is not odometry. The battery panel reports the **phone** battery, not a robot battery. Speech uses the device's Android TTS engine and remains configurable in the app.

## Build, test, and install

Open the Android project directory in Android Studio and allow Gradle sync to complete. From that directory, run:

```shell
./gradlew clean
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:lint
```

The OVERTHINKER APK is written to `app/build/outputs/apk/debug/OVERTHINKER.apk`. Install it on a connected device with:

```shell
adb install -r app/build/outputs/apk/debug/OVERTHINKER.apk
```

The installed app identity is `OVERTHINKER` / `com.overthinker.bot`. Internet access and a configured Gemini API key are needed for live AI responses; simulation and local UI remain usable without a key.

## Implemented versus planned

**Implemented:** Compose dashboard and expressive animated face independent of TTS; chat and inner monologue; personality modes; Gemini request/response validation and retry handling; stationary performance director; simulation fixtures; defensive app-side safety/state logic; Android TTS; phone IMU and battery monitors; retained X2 USB driver and scan classifier; secure ESP32 pairing, authenticated bench commands, and compatible sensor telemetry.

**Not yet verified:** live LiDAR data in the dashboard/safety context; deployment-specific scan calibration; sensor identity/electrical interface/mounting; chassis geometry and stopping margin; physical wheel direction and behavior; hardware emergency stop; physical robot operation. Wall approach is intentionally disabled until the sensor and complete stopping envelope are verified.

## Known limitations

- The Gemini model/API may not be enabled for a particular Google AI Studio key or account; the app reports request errors rather than changing models.
- API keys embedded at build time are recoverable from the APK.
- The LiDAR, IMU, simulation context, and safety scaffolding are not a validated autonomous control system.
- ESP32 bench commands are explicit, bounded demonstrations only. Heartbeat/watchdog behavior does not replace an independent physical cutoff.
- Ultrasonic software support does not verify the connected hardware or make wall approach safe.
- The retained Arduino sketch is experimental and is separate from the Android/PlatformIO bench protocol.
- TTS voice availability depends on the Android device and installed speech services.

For exact local setup steps, see [OVERTHINKER_SETUP.md](./OVERTHINKER_SETUP.md).
