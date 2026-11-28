# OVERTHINKER local setup

## Requirements

- Android Studio with Android SDK Platform 37 and a compatible Android SDK Build Tools installation.
- JDK 17 or an Android Studio installation that supplies its bundled JDK.
- A Nothing Phone (4a Pro) or another Android device for on-device testing.
- Optional: a YDLIDAR X2 and USB OTG adapter for future driver integration.

## Open and configure the Android project

Open `android/` in Android Studio and let Gradle sync complete. The Gradle project and app module are both named OVERTHINKER; the app ID is `com.overthinker.bot`.

The Android project reads local values from `android/local.properties`. Keep the existing `sdk.dir` entry and add a Gemini API key:

```properties
GEMINI_API_KEY=YOUR_API_KEY
```

Create the key in [Google AI Studio](https://aistudio.google.com/apikey). The file is ignored by Git. Gradle embeds this value in the app's `BuildConfig`, so it is extractable from an APK. Use this only for private development and testing; do not distribute an APK containing a personal key. A public release should use a protected backend proxy and a restricted, rotated key.

## Gemini integration

The app is configured to call the Gemini Interactions API using `gemini-3.5-flash-lite`. Requests include the system instruction, bounded conversation history, and structured response format; responses are validated locally. The app does not silently substitute another model. Model access depends on the configured API key and Google account.

The API client uses `store=false`; conversation history is held locally for the active app session. Without a configured key or internet connection, the dashboard and local simulation remain usable, but live Gemini responses will fail with a visible error.

## Build, test, and install

From `android/`, run:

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

Alternatively, enable developer options and USB debugging on the device, connect it to Android Studio, approve the debugging prompt, then run the `app` configuration.

## Simulation and safety

The app starts in simulation mode and DISARMED. Simulation fixtures test clear paths, obstacles, invalid or stale scans, missing sensor data, and conversation-only context. Movement phrases and quick commands are AI tests only; they do not send motor commands.

The local safety supervisor and response validator constrain AI proposals, but are not a certified safety system. The app has no verified ESP32 command transport or physical emergency-stop channel. Do not connect this prototype to powered actuators or infer that simulated sensor data is live.

## Hardware status

- **YDLIDAR X2:** the USB-serial driver, scan model, and directional-sector classifier are retained in `app/src/main/java/com/overthinker/bot/hardware/lidar/`. Connect through a compatible USB OTG adapter and grant Android's USB permission when prompted. The dashboard does not yet consume live scans; sensor completeness, installation calibration, and physical operation have not been verified.
- **Phone sensors:** IMU orientation and phone battery monitoring are available as phone data. They are not robot odometry or robot battery telemetry.
- **ESP32:** the experimental sketch in `../esp32/firmware/overthinker_robot_controller.ino` is not integrated with the Android app and is not validated for safe operation. Local Wi-Fi/OTA settings belong in the ignored `overthinker_secrets.h`, using `overthinker_secrets.example.h` as a blank template. Never commit credentials or expose the prototype controller to an untrusted network.
- **PCB:** `../pcb/OVERTHINKER-Robot/` contains retained design files. Review electrical ratings and validate the design before fabrication or use.

No physical movement, live LiDAR integration, ESP32 communication, or hardware emergency stop has been implemented and verified.
