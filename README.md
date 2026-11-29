# OVERTHINKER

### A robot with a face, a voice, and a habit of thinking twice.

OVERTHINKER is an experimental Android-and-ESP32 robotics project that pairs a conversational character with a four-wheel robot prototype. The Android app gives it a face, voice, and performance state; a separately guarded ESP32 bench controller provides authenticated, bounded motor commands and rear-ultrasonic telemetry.

> **Prototype, not autopilot.** Conversation, emotion, food responses, and Gemini output never grant movement permission. The food-triggered wall demo ships with floor movement disabled until hardware commissioning. Physical demos require explicit operator authorization and must not be treated as a certified safety system.

<p align="center">
  <img src="media/Corner_3d_view2.jpeg" alt="OVERTHINKER robot prototype, three-quarter view" width="720">
</p>

<p align="center">
  <strong>See the project in action</strong><br>
  <a href="https://youtu.be/K6gMRWMdavM">▶ Full demo video (YouTube)</a> ·
  <a href="media/Conversation_Demo.mp4">▶ Conversation demo</a> ·
  <a href="media/Wake_up.mp4">▶ Wake-up demo</a> ·
  <a href="media/operation_mode.mp4">▶ Operation-mode demo</a> ·
  <a href="media/movement.mp4">▶ Movement clip</a> ·
  <a href="media/panic.mp4">▶ Panic demo</a>
</p>

<p align="center">
  <a href="https://youtu.be/K6gMRWMdavM">Demo video</a> ·
  <a href="ARCHITECTURE.md">Architecture</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#project-tour">Project tour</a> ·
  <a href="#safety-first">Safety</a> ·
  <a href="#build-and-test">Build and test</a>
</p>

## What is OVERTHINKER?

OVERTHINKER explores a simple idea: a robot can feel expressive without pretending that expression is evidence of physical action. It combines a conversational Android character with an experimental mobile-robot platform:

- **A character on Android:** a Jetpack Compose dashboard, animated face, typed and spoken input, conversation, inner monologue, and Android text-to-speech.
- **A controlled performance pipeline.** Validated responses feed one performance-state owner. Narration keeps the selected emotional face throughout each line. Standalone speech can use the speaking pose.
- **A separately authorized bench link:** Android pairs with an ESP32 and uses signed telemetry plus typed, authenticated commands. This is separate from the conversation pipeline.
- **An experimental four-wheel base:** ESP32 firmware applies the established mixer and motor inversion mapping. Command telemetry represents requested/controller output state, not measured wheel movement.
- **Rear-ultrasonic software support:** firmware sampling and signed telemetry are implemented, but the sensor interface and physical installation have not been verified. Wall approach remains disabled.

## Project tour

### The robot

The supplied photographs show the prototype from several angles, including its enclosure, internal electronics, phone display, wheels, and rear sensor mounting. These are project photos, not engineering drawings or proof of a validated hardware installation.

<table>
  <tr>
    <td align="center"><img src="media/Corner_3d_view.jpeg" alt="OVERTHINKER prototype, low front-corner view" width="420"><br><sub>Front corner view</sub></td>
    <td align="center"><img src="media/Top_view.jpeg" alt="OVERTHINKER prototype, top view" width="420"><br><sub>Top view</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="media/Internal.jpeg" alt="Electronics inside the robot enclosure" width="420"><br><sub>Internal electronics</sub></td>
    <td align="center"><img src="media/Rear_view.jpeg" alt="Rear of the robot with ultrasonic module visible" width="420"><br><sub>Rear view and sensor mounting</sub></td>
  </tr>
  <tr>
    <td align="center" colspan="2"><img src="media/face.jpeg" alt="OVERTHINKER face rendered on the mounted phone" width="620"><br><sub>Face display with the operator control row</sub></td>
  </tr>
</table>

### Demo video

The full demonstration is on YouTube: [https://youtu.be/K6gMRWMdavM](https://youtu.be/K6gMRWMdavM).
For the complete architecture, protocol and implementation-status reference, see
[ARCHITECTURE.md](./ARCHITECTURE.md).

### Demo clips

The video files below are included in [`media/`](./media/). Open a link to play or download the original clip; the README does not synthesize thumbnails or claim that a clip demonstrates an unverified safety function.

| Clip | File |
| --- | --- |
| Conversation demo | [▶ Conversation_Demo.mp4](./media/Conversation_Demo.mp4) |
| Wake-up demo | [▶ Wake_up.mp4](./media/Wake_up.mp4) |
| Operation-mode demo | [▶ operation_mode.mp4](./media/operation_mode.mp4) |
| Movement clip | [▶ movement.mp4](./media/movement.mp4) |
| Panic demo | [▶ panic.mp4](./media/panic.mp4) |

## How the software fits together

```mermaid
flowchart LR
    U[Typed or spoken input] --> A[Android conversation layer]
    A --> G[Gemini response]
    G --> V[Local response validation]
    V --> D[BehaviourDirector]
    D --> F[Face expression]
    D --> T[Speech narration and TTS]
    D --> S[Stationary performance status]
    O[Explicit operator action] --> P[Pairing and bench authorization]
    P --> C[Typed authenticated command]
    C --> E[ESP32 motor controller]
    E --> X[Signed status and rear sensor telemetry]
    X --> Q[Android Diagnostics]
    STOP[STOP / fault / lease expiry] --> E
    STOP --> D
```

Conversation and physical control are intentionally separate paths. Gemini output is validated for the Android experience and can select only predefined performances; it is never converted into raw GPIO, PWM, or arbitrary motor instructions. A motor command can originate only from the explicit bench-control surface after its authorization checks.

The wired Gemini turn is currently admitted by the local food-topic detector: a message must match the food vocabulary (or be a general food question) to start a request, and non-food input does not reach the model. See [ARCHITECTURE.md](./ARCHITECTURE.md#conversation-scope-important-implementation-boundary) for the exact admission rules and the full protocol/safety reference.

### Android application

The Android project is in [`android/`](./android/), with deeper setup and architecture notes in the [Android README](./android/README.md) and [setup guide](./android/OVERTHINKER_SETUP.md).

- **Application identity:** `OVERTHINKER` / `com.overthinker.bot`
- **UI:** Kotlin, Jetpack Compose, and Material 3
- **Conversation:** Gemini Interactions API client, bounded conversation history, schema-constrained responses, and local validation
- **Voice:** speech recognition input and Android TextToSpeech output
- **Expression:** the expression state is independent of TTS start/completion; SHIVERING and other expression animations can continue during narration
- **Performance coordination:** `BehaviourDirector` owns performance phase, emotion/expression, speech beat, approved behavior selection, and displayed status
- **Bench client:** encrypted pairing record protected by Android Keystore, authenticated protocol, signed telemetry validation, and explicit bench authorization
- **Diagnostics:** performance state, requested command, controller-reported motor mode, TTS state, rear-sensor status, watchdog, and STOP result where available

The app also retains generic sensor and LiDAR integration components. Their presence does not mean they are connected to a live, calibrated safety decision path.

### ESP32 firmware

The PlatformIO project is in [`overthinker_motor_mapper/`](./overthinker_motor_mapper/). Its [firmware README](./overthinker_motor_mapper/README.md) documents the controller protocol, build setup, and hardware assumptions.

The four RC-PWM outputs use the existing mapping:

| Motor | Wheel position | GPIO | Signal inversion |
| --- | --- | ---: | --- |
| M1 | Front-left | 17 | Normal |
| M2 | Front-right | 16 | Inverted |
| M3 | Rear-left | 19 | Normal |
| M4 | Rear-right | 21 | Inverted |

The established output configuration is **50 Hz PWM** with **1500 μs neutral**. The firmware retains the motor mixer, ramps, neutral transitions, command heartbeat/lease, watchdog, STOP handling, authenticated OTA flow, and legacy bench functions. Firmware must not be deployed as part of ordinary app verification.

## Facial expressions

The Compose face maps eyes and mouth to the same active expression. Idle has a
short neutral mouth. Happy curves upward at the corners, listening is slightly
open, thinking is pursed and asymmetric, and confusion has a wavy contour.
Anxiety has a shallow, trembling frown. Fear and panic have wider apertures and
rapid tremor. Sadness has a downturned mouth, surprise has a near-circular gasp,
and recovery eases toward neutral. The standalone speaking pose follows TTS
activity when an emotional pose has lower priority. Narration, panic shivering,
and safety alerts retain their own face during speech.

## Rear sensor and telemetry

The firmware includes a dedicated, lower-priority FreeRTOS sampling task for the rear ultrasonic sensor:

| Setting | Software configuration |
| --- | --- |
| Echo | GPIO32 |
| Trigger | GPIO33 |
| Echo wait bounds | 5 ms to rise, then 45 ms to fall |
| Delay between measurements | 75 ms |
| Reading freshness limit | 250 ms |
| Noise filtering | Median of three samples |
| Default wall threshold | 35 cm |

The authenticated, signed `/api/v1/status` response includes rear distance, validity, clearance band, reading age, sensor error, and threshold. It also reports wall-demo phase and commanded direction. Android accepts older v1 responses and labels PWM state as controller output.

### Electrical and physical commissioning

The supplied rear-view photograph shows a module with an **HC-SR04 marking**. That visual label alone does not verify the exact module variant, its Echo output voltage, level shifting, pin wiring, or safe operation with this ESP32 installation. **Do not connect Echo to GPIO32 until the exact sensor documentation or a direct measurement confirms the output voltage.** ESP32 GPIO is not 5 V tolerant; a 5 V Echo signal requires a suitable divider or level shifter.

After the spoken conclusion, the commissioned `WALL_DEMO` reverses to the first rear return, measures a 180° turn using the mounted phone, pauses at neutral PWM, then searches in the opposite direction for up to 125°. The sequence requires explicit operator authorization. See the [firmware guide](overthinker_motor_mapper/README.md#food-triggered-wall-demo) for calibration, telemetry, and operation. Sensor orientation, chassis offset, latency, braking distance, and swept clearance still require physical verification.

## Safety first

- **Ordinary conversations remain stationary.** An operator must arm the wall demo for one food performance.
- **Physical movement remains explicitly operator-authorized.** The app uses typed protocol actions and the firmware retains its command validation, leases/heartbeats, ramps, watchdog, and STOP behavior.
- **PANIC_SHIVER is continuous while authorized and leased.** It is interrupted by STOP, cancellation, a fault, or lease/watchdog expiry. The fearful expression is presentation state, not evidence that the motors are moving.
- **Safety state takes priority over performance.** STOP, fault, stale/invalid sensor data, watchdog expiry, and communication loss must not be hidden by theatrical state.
- **Wall motion defaults to disabled.** Enable it only after verifying the sensor, electrical interface, geometry, and stopping margin.
- **Telemetry reports commands, not odometry.** No wheel encoders or equivalent movement feedback are claimed, so the project does not report measured speed, position, or distance traveled.
- **Software STOP is not a hardware emergency stop.** Keep an independent physical power cutoff available during any authorized bench testing.
- **Start with the wheels lifted.** Use a securely lifted chassis and a reachable physical cutoff for bench checks. The firmware guide describes the separate commissioning steps for supervised floor trials.

These safeguards are engineering controls for an experimental prototype, not a safety certification.

## Quick start

### Prerequisites

- Android Studio and a compatible Android SDK/Gradle environment
- JDK supported by the Android project
- PlatformIO Core and the ESP32 platform/ESP-IDF dependencies for firmware builds
- A C compiler for the standalone host protocol tests

### Configure Gemini locally

Create or update `android/local.properties` and preserve any existing SDK configuration:

```properties
GEMINI_API_KEY=YOUR_API_KEY
```

This file is ignored by Git. The Android build embeds the configured key in `BuildConfig`, which means it can be extracted from an APK. Use this only for private development/testing; do not distribute an APK containing a personal key. A public release should use a protected backend proxy and appropriate key restrictions.

### Build the Android app

```bash
cd android
./gradlew :app:assembleDebug
```

The debug APK is written to:

```text
android/app/build/outputs/apk/debug/OVERTHINKER.apk
```

To install on a connected Android device:

```bash
adb install -r app/build/outputs/apk/debug/OVERTHINKER.apk
adb shell am start -n com.overthinker.bot/.OverthinkerActivity
```

### Build the ESP32 firmware

```bash
cd overthinker_motor_mapper
pio run
```

This compiles firmware only. Do not run upload, OTA, erase, or deployment commands unless separately authorized and prepared for the actual hardware.

### Run the host protocol tests

```bash
cd overthinker_motor_mapper
cc -std=c11 -Wall -Wextra -Werror tests/bench_protocol_test.c -o /tmp/overthinker-bench-test
/tmp/overthinker-bench-test
```

### Run Android checks

```bash
cd android
./gradlew :app:testDebugUnitTest :app:lint :app:assembleDebug
```

Tests cover selected expression behavior independent of speech, performance state and cancellation, authenticated bench protocol behavior, sensor filtering/freshness/threshold logic, and related response handling. A passing software test does not verify a connected sensor, motor direction, emergency stop, or safe physical behavior.

## Repository map

| Path | Contents |
| --- | --- |
| [`android/`](./android/) | Android app, tests, setup documentation, Gemini conversation, face, speech, performance coordinator, and bench client |
| [`overthinker_motor_mapper/`](./overthinker_motor_mapper/) | PlatformIO ESP-IDF firmware, typed bench protocol, rear ultrasonic sampling, and host tests |
| [`media/`](./media/) | Supplied prototype photos and demo video clips used on this page |
| [`esp32/firmware/`](./esp32/firmware/) | Separate experimental Arduino controller; not the Android bench protocol |
| [`ARCHITECTURE.md`](./ARCHITECTURE.md) | Detailed system architecture, protocol, safety model and implementation-status reference |
| [`PROJECT_SUBMISSION.md`](./PROJECT_SUBMISSION.md) | Project/buildathon submission information |

The Arduino controller and PlatformIO bench controller are distinct prototypes. Keep credentials and local configuration out of source control; see each project's documentation before building.

## Current status

| Area | Status |
| --- | --- |
| Android conversation, response validation, speech, and face | Implemented; live Gemini service availability depends on the configured key/account |
| Performance state owner and stationary emotion performances | Implemented and covered by unit tests |
| Secure Android-to-ESP32 pairing and typed authenticated commands | Implemented; requires local credentials and a trusted isolated network |
| Motor mixing, lease/heartbeat, watchdog, ramps, and STOP | Implemented in firmware; physical behavior is not certified |
| Rear ultrasonic sampling and signed telemetry | Implemented in software; electrical interface and physical readings are unverified |
| Autonomous movement | Disabled |
| Wall approach | Disabled |
| Physical movement/safe stopping distance | Not verified |
| Hardware emergency stop | Must be independently provided and physically verified |

For detailed Android setup and limitations, see the [Android README](./android/README.md). For firmware and protocol details, see the [ESP32 bench-controller README](./overthinker_motor_mapper/README.md).
