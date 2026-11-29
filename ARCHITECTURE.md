# OVERTHINKER — System Architecture and Engineering Documentation

**A food-obsessed robot that cannot stop overthinking.**
Android cognitive interface · Gemini conversational performance · ESP32 deterministic motor control

▶ **Demo video:** [https://youtu.be/K6gMRWMdavM](https://youtu.be/K6gMRWMdavM)

---

## 0. About this document

This document describes the OVERTHINKER repository as it exists in source. It is an
engineering description, not a product claim. Every constant, endpoint, GPIO and class
name below was taken from the checked-in code, and the boundaries between implemented,
software-tested, physically unverified and intentionally disabled behaviour are stated
explicitly.

**Method.** The Android sources (`android/app/src/main/java/com/overthinker/bot/`), the
Android unit tests, the ESP-IDF firmware (`overthinker_motor_mapper/main/`), the host
protocol tests and the PlatformIO configuration were read before any claim was written.
No physical hardware was operated while producing this document.

**Verification performed for this revision (2026-11-29):**

| Check | Command | Result |
|---|---|---|
| Host bench protocol test | `cc -std=c11 -Wall -Wextra -Werror tests/bench_protocol_test.c` then execute | **PASS**, exit 0 |
| Host wall-sequence test | `cc -std=c11 -Wall -Wextra -Werror tests/wall_demo_test.c` then execute | **PASS**, exit 0 |
| Firmware build | `cd overthinker_motor_mapper && pio run` | **SUCCESS** in 9.57 s; RAM 11.7 % (38,240 / 327,680 B), flash 46.5 % (883,545 / 1,900,544 B) |
| Android unit tests | `cd android && ./gradlew :app:testDebugUnitTest --offline --rerun-tasks` | **BUILD SUCCESSFUL** in 23 s, 26 tasks executed |

Android lint, APK assembly, device installation, ESP32 upload/OTA and all physical checks
were **not** run for this revision. Nothing in this document should be read as evidence
that the robot moved, sensed a wall, or stopped safely in the real world.

---

## 1. Project identity

OVERTHINKER is an experimental two-computer robot:

- An **Android phone** mounted on the chassis is the cognitive and supervisory computer.
  It owns the face, voice, conversational performance, behaviour orchestration and the
  operator-facing bench interface.
- An **ESP32** is the embedded controller. It owns PWM generation, motor mixing, timing,
  rear-ultrasonic sampling, command authentication, command leases, the watchdog and STOP.
- A **Gemini model** supplies conversational text. It is a remote language service, not a
  control loop, and it has no route to a motor output.

The character is the organising idea: a robot that overanalyses food, narrates its
indecision, and acts out the result on its face. The engineering point is the separation
that makes that character safe to demo — expression and language can be rich and
unpredictable because they are structurally disconnected from deterministic actuation.

### Primary objectives

1. An emotionally expressive mobile robot.
2. LLM-driven conversational performance with a consistent personality.
3. An Android application that acts as face, voice and supervisory interface.
4. A dedicated ESP32 firmware architecture for real-time motor and sensor control.
5. Structured, authenticated Android↔ESP32 communication.
6. Ultrasonic perception for environmental awareness (software path implemented).
7. Behaviour orchestration linking conversational events, emotion and physical behaviour.
8. A hard separation between high-level intelligence and low-level deterministic control.

### Design principles observable in the code

| Principle | Where it is enforced |
|---|---|
| The LLM proposes, local code disposes | `OverthinkerResponseValidator`, `SafetySupervisor`, `FoodPerformanceContract` |
| The phone cannot bypass the controller's limits | `bench_protocol.h` validation, lease/watchdog, `main.c` command checks |
| Expression is independent of actuation | `BehaviourDirector` performances never write motor state |
| Motion is opt-in and bounded | `PanicDemoController.start` requires operator confirmation, fresh telemetry and a typed action |
| Sensors must be fresh to matter | `rear_sensor_fresh`, `WALL_HEADING_MAX_AGE_MS` |
| Fail-safe output is neutral | `stop_all_motors_locked()` at 1500 µs |
| Unverified hardware stays disabled | `WALL_ENABLED` requires two explicit commissioning macros |

---

## 2. Complete system architecture

```mermaid
flowchart LR
    subgraph Phone["Android phone — cognitive / supervisory"]
        UI["Compose UI<br/>face · chat · diagnostics · bench panel"]
        BD["BehaviourDirector<br/>performance state owner"]
        VAL["Response validator<br/>+ SafetySupervisor"]
        GEM["GeminiApiClient"]
        TTS["SpeechManager<br/>Android TTS"]
        ASR["On-device speech recognition"]
        BENCH["PanicDemoController<br/>typed authenticated commands"]
    end

    subgraph Cloud["Google Gemini"]
        API["Interactions API<br/>gemini-3.5-flash-lite"]
    end

    subgraph ESP["ESP32 — deterministic controller"]
        HTTP["HTTP server + HMAC auth"]
        CTRL["Motor control task<br/>mixer · ramps · lease · watchdog"]
        PWM["4 × 50 Hz RC PWM<br/>GPIO 17/16/19/21"]
        SONAR["Rear ultrasonic task<br/>TRIG 33 · ECHO 32"]
    end

    U["Operator voice / text"] --> ASR
    ASR --> UI
    UI --> BD
    BD --> VAL
    VAL --> GEM
    GEM --> API
    API --> GEM
    GEM --> VAL
    VAL --> BD
    BD --> UI
    BD --> TTS
    TTS --> SPK["Phone speaker"]
    UI --> BENCH
    BENCH -- "HTTP + HMAC-SHA256 proof" --> HTTP
    HTTP --> CTRL
    CTRL --> PWM
    PWM --> MOT["Motor controllers / wheels"]
    SONAR --> CTRL
    HTTP -- "signed telemetry" --> BENCH
    STOP["Operator STOP / fault / lease expiry"] --> CTRL
    STOP --> BD
```

Two data paths exist:

1. **Performance path** — input → Gemini → validation → `BehaviourDirector` → face and
   speech. It has no direct actuation edge.
2. **Bench path** — operator confirmation → typed authenticated command → ESP32 →
   bounded PWM. It has no language-model edge.

They meet at two guarded points. Presentation priority
(`OverthinkerExpressionEngine.priorityFace`) lets a safety/bench face override a
performance face, and `BenchUiState.blocksConversation` prevents a performance while a
bench movement is active or pending. Separately, a completed food conclusion can hand off
to **one previously armed** `WALL_DEMO` (Section 9); that handoff still requires the
operator to have armed the demo, fresh readiness and phone heading, and firmware
commissioning flags. Gemini text itself never becomes an actuator packet.

### Trust boundaries

| Boundary | Trusted for | Not trusted for |
|---|---|---|
| Gemini | Textual content within schema | Actions, hardware values, timing, safety |
| Android app | Conversation, expression, command construction | Physical safety, delivered motor motion |
| ESP32 | Deterministic output, command limits, lease/watchdog, STOP | Perception of its own motion (no encoders) |
| Operator | Explicit authorisation | Continuous supervision without a physical cutoff |

---

## 3. Android application — cognitive and supervisory interface

**Identity:** application ID and namespace `com.overthinker.bot`, min SDK 26,
compile/target SDK 37, version 1.1 (code 2). Kotlin, Jetpack Compose, Material 3,
coroutines/`StateFlow`, OkHttp, Gson, Android TTS and on-device speech recognition.

### Package map (actual)

| Package / file | Responsibility |
|---|---|
| `ai/` | Gemini Interactions client, response schema and validation, system prompt, bounded turn history, food performance contract |
| `behaviour/` | `BehaviourDirector`, `FoodPerformance`, `FoodTopicDetector` |
| `core/` | Personality/mood, robot context, simulation fixtures, state manager, safety supervisor/gate, command lifecycle, STOP controller, event log |
| `hardware/esp32/` | Pairing store (Keystore/AES-GCM), typed protocol models, OkHttp transport, `PanicDemoController` |
| `hardware/lidar/` | Retained YDLIDAR X2 USB-serial driver, scan model, sector classifier |
| `hardware/sensors/` | Phone IMU (`ImuManager`), phone battery monitor |
| `speech/` | TTS engine management and multi-utterance sequencing |
| `ui/` | Compose dashboard, animated face, expression engine, chat, diagnostics, speech and bench panels |
| `OverthinkerActivity.kt` | Entry point; wires speech, IMU, battery, bench controller and ViewModel |
| `OverthinkerViewModel.kt` | Screen state, request lifecycle, performance admission, diagnostics |

### Presentation layer

- Renders the face (`RobotFace.kt`), driven only by a `FaceExpression`.
- Shows chat, inner monologue, personality mode, simulation scenario, confidence and
  operational status.
- Provides diagnostics: performance phase/approved behaviour, TTS state, ESP32 readiness,
  rear-sensor fields, watchdog and STOP results.
- Provides the bench panel and confirmation dialogs. It never builds a raw motor packet;
  it selects a `BenchAction` and `BenchParameters`, and `PanicDemoController` constructs
  the typed request.

### Domain / application layer

- `BehaviourDirector` is the single owner of performance phase, emotion, expression,
  speech beat, approved behaviour name and displayed status. UI does not invent phases.
- `FoodTopicDetector` decides whether an utterance belongs to the food performance.
- `SafetySupervisor` / `RobotSafetyGate` evaluate proposals and maintain allowed/blocked
  actions; `MovementCommandManager` tracks command permits and invalidates them when the
  scan, source or mode changes.
- `MoodManager` resolves emotion for display; `SimulationManager` produces explicit
  fixtures (clear path, obstacle ahead/behind, stale scan, no sensor data).
- `ConversationManager` bounds history to eight exchanges (sixteen turns), supports a
  single retry of the pending turn, and stores the validated response as the model turn.

### Data / integration layer

- `GeminiApiClient` performs the HTTP request and schema extraction.
- `Esp32HttpClient` performs signed status/command calls with private-IPv4-only DNS,
  no proxy, no redirects and no automatic retry.
- `KeystoreBenchPairingStore` persists address, device ID and token.
- Gson serialises/deserialises both cloud and controller payloads.
- `SpeechManager` and `ImuManager` integrate platform services.

### Communication inside the app

```mermaid
flowchart TD
    A["OverthinkerActivity"] --> V["OverthinkerViewModel"]
    V --> D["BehaviourDirector"]
    V --> CM["ConversationManager"]
    V --> SS["SafetySupervisor"]
    V --> G["GeminiApiClient"]
    V --> M["MovementCommandManager"]
    A --> S["SpeechManager"]
    A --> P["PanicDemoController"]
    D -- "PerformanceSpeech" --> S
    P --> E["Esp32HttpClient"]
    E --> K["KeystoreBenchPairingStore"]
    V -- "state" --> U["Compose screen"]
    D -- "PerformanceState" --> U
    P -- "BenchUiState" --> U
```

Responsibilities are separated so that a slow or failing network call cannot block the
face, and so that neither the conversation layer nor the UI can emit a motor command
without passing through the typed bench controller and its authorisation checks.

### Conversation scope (important implementation boundary)

The live Gemini path is admitted through `BehaviourDirector.admit`, which requires
`FoodTopicDetector.detect(message)` to return a topic. If the message contains no
recognised food term and is not a general food question, `onAccepted` is never called and
`OverthinkerViewModel.submit` returns `false`; no request is sent. Additional admission
rules:

- an active performance rejects a new one;
- `ESTOP_LATCHED`/`FAULT`, or an active/pending bench movement, rejects it;
- messages longer than 600 characters are rejected;
- an identical message within 8 s, or any different message within 1.5 s of the last
  accepted one, is rejected;
- an immediate STOP phrase cancels the performance and is handled locally.

So in the current wiring, "conversation" means the **food-performance turn**, not an
open-ended chatbot. This is a deliberate current state, not a claim of general dialogue.

---

## 4. Gemini — conversational intelligence

### Request configuration (actual)

| Parameter | Value |
|---|---|
| Model | `gemini-3.5-flash-lite` |
| Endpoint | `https://generativelanguage.googleapis.com/v1beta/interactions` |
| Auth | `x-goog-api-key` header from `BuildConfig.GEMINI_API_KEY` |
| History | Typed `user_input` / `model_output` text turns, max 8 exchanges |
| `store` | `false` |
| Temperature | `0.8` |
| Max output tokens | 500 normal / 950 food performance |
| Thinking level | `minimal` |
| Response format | `application/json` with a supplied JSON schema |
| Timeouts | connect 15 s, read 45 s, write 15 s, call 60 s |
| Retries | HTTP 408/429/5xx only, up to 3, delays 2 s / 5 s / 10 s + up to 25 % jitter |
| Model fallback | none — a 404 is reported, never silently substituted |

### Interaction pipeline

```mermaid
sequenceDiagram
    participant O as Operator
    participant ASR as Speech recognition
    participant VM as OverthinkerViewModel
    participant D as BehaviourDirector
    participant C as ConversationManager
    participant G as GeminiApiClient
    participant API as Gemini Interactions API
    participant V as Response validator
    participant S as SafetySupervisor
    participant T as SpeechManager

    O->>ASR: speaks a food topic
    ASR->>VM: transcript
    VM->>D: admit(message)
    D->>D: FoodTopicDetector + debounce
    D-->>VM: performance id + topic
    VM->>VM: build simulation context + supervisor decision
    VM->>C: begin(prompt-wrapped turn)
    VM->>G: generate(history, scanId, supervisor, context, food)
    G->>API: POST /v1beta/interactions
    API-->>G: JSON text output
    G->>V: parseAndValidate(...)
    V-->>G: OverthinkerResponse or InvalidOverthinkerResponse
    G-->>VM: validated response
    VM->>S: validateCurrentProposal(...)
    S-->>VM: verdict
    VM->>C: complete(response)
    VM->>D: perform(id, response.performance)
    D->>T: narration beats with expressions
    T-->>O: spoken performance
```

### Actual response schema

The implemented schema is **not** the conceptual `emotion/expression/behaviour` document
schema. It is:

```json
{
  "scan_id": "SIM-0001",
  "emotion": "THINKING",
  "thoughts": ["consideration one", "consideration two"],
  "reason": "why this was considered",
  "outcome": "PROCEED | HESITATE | RECONSIDER | REFUSE | CONVERSE",
  "decision": "STOP | FORWARD | BACKWARD | LEFT | RIGHT | DO_NOTHING",
  "commitment": "SHORT | NORMAL | LONG",
  "confidence": 0.0,
  "blocked_by": null,
  "speech": "spoken line",
  "inner_monologue": "private aside"
}
```

For a food turn the schema is transformed: `reason`, `speech` and `inner_monologue` are
removed and a nested `performance` object is required:

```json
{
  "topic": { "name": "pizza", "category": "MEAL" },
  "premise": "short absurd setup",
  "conclusion": "fictional conclusion",
  "beats": [{ "expression": "SHOCKED", "text": "narration line" }],
  "primary_emotion": "CONFUSED",
  "reaction": "PANIC",
  "intensity": "HIGH",
  "closing": "short imaginary-wall line"
}
```

After validation, the app derives the flat fields: `reason = conclusion`,
`speech = penultimate beat`, `inner_monologue = last beat`. That derived response is what
`ConversationManager` stores as the model turn.

### Validation rules enforced locally

Structural:
- response must be one JSON object with **exactly** the expected key set — missing or
  extra fields fail;
- string fields must be strings, `thoughts` an array of strings, `confidence` a number,
  `blocked_by` a string or null;
- `scan_id` must equal the scan ID of the request.

Semantic:
- `emotion`, `outcome`, `decision`, `commitment`, `blocked_by` must be known enum values;
- `confidence` finite and within 0..1;
- two to four non-empty thoughts; speech ≤ 45 words; inner monologue ≤ 25 words;
- a decision other than `DO_NOTHING` must be in the supervisor's `allowedActions`;
- directional decisions are rejected when the scan is not usable;
- `CONVERSE` must be `DO_NOTHING`; `HESITATE`/`REFUSE` may only be `DO_NOTHING` or `STOP`.

Food-specific:
- topic name and category must echo the locally detected topic;
- two to five beats, each 22 words / 155 characters or fewer, from the allowed
  `FoodExpression` set, with no repeated beat;
- `premise` ≤ 180, `conclusion` ≤ 200, `closing` ≤ 120 characters (16 words);
- closing may not duplicate a beat; `primary_emotion`, `reaction`, `intensity` must be
  known enum values;
- exactly four display thoughts, each ≤ 180 characters;
- outcome `CONVERSE`, decision `DO_NOTHING`, `blocked_by` null.

### Conceptual schema versus implementation

The illustrative schema often used to describe the project —

```json
{
  "dialogue": "Wait... did someone say pizza?",
  "emotion": "excited",
  "expression": "happy",
  "speech_enabled": true,
  "behaviour": "food_excitement",
  "reasoning_summary": "Food-related conversation detected"
}
```

— is a **communication aid, not the source contract**. There is no `dialogue`,
`speech_enabled` or free-form `behaviour` field in the code. Expression is selected by
enum and by local orchestration, and `reaction`/`intensity` are theatrical cues, not
actuation commands.

### Critical separation

Gemini cannot emit raw PWM, GPIO operations, motor-driver commands, movement durations or
executable hardware instructions. It has no network path to the ESP32. Its `decision`
string is validated against a supervisor-provided allow-list and is displayed; the bench
movement path is constructed independently by `BenchRequest.start` after an explicit
operator confirmation. Even a fully valid `FORWARD` proposal does not produce motion.

Why this matters:
- **Reliability** — network latency and model variance never sit inside a control loop.
- **Security** — prompt-injected text cannot become an actuator command.
- **Determinism** — motor timing is owned by a 10 ms ESP-IDF task, not by a remote API.
- **Testability** — language behaviour and motor behaviour can be tested independently.

### Personality

The system prompt (`OverthinkerSystemPrompt`, ~1,500 lines) establishes an overthinking,
food-obsessed, self-questioning voice with short spoken lines, display thoughts and an
inner monologue. The food contract additionally asks for a fresh absurd premise and an
explicitly fictional wall scene. Humour lives in the text; the safety boundaries live in
code.

### API-key handling

`android/local.properties` supplies `GEMINI_API_KEY`; the build embeds it in `BuildConfig`.
The file is Git-ignored, but the value is recoverable from an APK. It is suitable for
private development only. Public distribution requires a backend proxy and key
restrictions/rotation.

---

## 5. Facial expression and emotion engine

The face is an **emotion-driven rendering system**, not two animated eyes. One
`FaceExpression` value parameterises eye shape (left/right aperture, gaze X/Y, tilt, pupil
size, tint) **and** a mouth pose (width, bend, opening, tilt, tremor). This guarantees the
mouth cannot stay happy while the eyes signal fear: both are derived from the same state.

There is no separate eyebrow geometry or eyelid mesh; the eyes are custom-drawn contours,
and expression is conveyed by contour, aperture, gaze, tilt, pupil and mouth. Lip
synchronisation is **not** implemented (see below).

### Expression catalogue (representative mapping)

| Requested emotion | Expression(s) | Visual behaviour |
|---|---|---|
| Idle | `IDLE` | Relaxed lids, neutral mouth, blinking and breathing |
| Happy | `HAPPY`, `EXCITED`, `AMUSED`, `PROUD` | Brighter, wider eyes; mouth curves upward |
| Listening | `LISTENING` | Attentive asymmetric eyes, slightly open mouth |
| Thinking | `THINKING`, `DEEP_THINKING`, `OVERTHINKING` | Narrowed/focused eyes, pursed asymmetric mouth, small tremor |
| Confused | `CONFUSED` | Asymmetric eyes, tilted mouth with tremor |
| Anxious | `ANXIOUS`, `PARANOID` | Slightly widened eyes, shallow trembling frown |
| Scared | `SCARED`, `TERRIFIED` | Wide eyes, small pupils, open mouth |
| Panic | `PANIC`, `SHIVERING` | Exaggerated lids, tiny pupils, open trembling mouth |
| Surprised | `SURPRISED`, `SHOCKED`, `MIND_BLOWN` | Very wide eyes, near-circular gasp |
| Sad | `SAD`, `REGRETTING`, `MISSION_FAILURE` | Drooping lids, downturned mouth |
| Speaking | `SPEAKING` | Dedicated pose; aperture oscillates during standalone TTS |
| Recovering | `RECOVERING` | Eases from distress toward neutral |

The enum contains 47 expressions, including narrative poses such as `SCANNING`,
`TARGET_LOCK`, `MISSION_SUCCESS`, `SYSTEM_OVERLOAD`, `GLITCHED`, `BONK` and
`OBSTACLE_SURPRISE`.

### State mapping and priority

```mermaid
flowchart TD
    SAFE["Safety state / fresh safety event"] --> ALERT["ALERT face"]
    BENCH["Bench phase<br/>STARTING / SHIVERING / RECOVERING"] --> BFACE["PANIC / SHIVERING / RECOVERING"]
    PERF["Performance expression"] --> FACE["Rendered FaceExpression"]
    ALERT --> FACE
    BFACE --> FACE
    TTS["Standalone TTS speaking (lowest)"] --> FACE
```

`priorityFace(safetyAlert, benchPhase, panicDemo, performance)` resolves
bench/safety first, then the active performance. Standalone TTS can use `SPEAKING` only
when no higher-priority pose is active. Narration keeps the line's emotional face for the
whole line; panic shivering and safety alerts keep their own mouth.

### Animation timing

| Element | Timing |
|---|---|
| Lids / mouth (normal) | 340 ms tween |
| Lids / mouth (quick expressions: shocked, surprised, panic, shivering, alert, obstacle surprise) | 100 ms tween |
| Gaze | 320 ms tween |
| Blink | 52 ms close / 85 ms open; occasional slow 145/235 ms blink |
| Idle breathing | continuous low-frequency eye-height and mouth-aperture modulation |
| Shiver mouth | continuous 11/13-cycle tremor waveform over a fixed zig-zag contour |

Transitions are interpolated, not cut, so emotion changes read as an expression morph.
Idle animation continues underneath (`breath`, blink, slight gaze), and `shiverMouthAlpha`
cross-fades the shivering contour against the standard mouth.

### Speaking animation versus speech

- The mouth aperture for `SPEAKING` oscillates with `shiverWave(time, 4)`, giving a
  talking-like motion.
- `SpeechManager` registers `UtteranceProgressListener.onRangeStart` and exposes
  `currentWordRange`, but the face does not consume that range.
- Therefore mouth motion is **activity-driven, not phoneme- or word-synchronised**.
  Do not describe it as lip sync.

### Performance recovery

`BehaviourDirector` ends a performance with `RECOVERING` for 700 ms, then returns to
`IDLE` (emotion/expression cleared). A failed Gemini turn shows `GLITCHED`, then recovers
after 800 ms. Immediate STOP cancels the job and clears state.

---

## 6. ESP32 embedded firmware architecture

**Project:** `overthinker_motor_mapper/` — PlatformIO, ESP-IDF 6.1.0, FreeRTOS, C.
**Build:** `framework = espidf`, board `esp32dev`, 4 MB flash, custom OTA partition table.

### Layers and files

| Layer | Implementation |
|---|---|
| Hardware abstraction | `init_motor_pwm` (LEDC timer/channels), `configure_rear_sensor` (GPIO), `esp_timer`, `esp_rom_delay_us` |
| Motor control | `build_motion_command`, `normalize_wheel_commands`, `apply_drive_outputs_locked`, `write_motor_pulse`, `stop_all_motors_locked`, `motor_control_task` |
| Sensor | `rear_sensor_sample_once`, `rear_sensor_task`, `rear_ultrasonic.h` state and filtering |
| Behaviour/control | `update_bench_locked`, `update_wall_locked`, `wall_demo.h`, `finish_bench_locked` |
| Communication | ESP-IDF `httpd`, handlers, `bench_parse`, `bench_authorize`, `bench_snapshot` |
| Safety | token/HMAC checks, `bench_valid`, `bench_execution`, lease/watchdog, `rear_approach_safety`, PWM-fault handling |

### FreeRTOS task architecture

| Task | Priority | Stack | Period | Responsibility |
|---|---:|---:|---|---|
| `motor_control` | 10 | 3072 B | 10 ms | Only task that continuously writes PWM; applies ramps, lease/watchdog, STOP |
| `rear_ultrasonic` | 4 | 2048 B | 75 ms | Trigger/echo measurement and filtered state update |
| ESP-IDF `httpd` | ESP-IDF default | 8192 B configured | event-driven | Parse, authenticate, snapshot telemetry |

Concurrency:
- A mutex (`motor_mutex`) serialises command handlers and the motor task around shared
  drive/bench/wall state.
- A critical section (`rear_sensor_mux`) protects the sensor snapshot, so the HTTP task can
  read a consistent sample without waiting for a 45 ms echo window.
- Sensor sampling runs in its own lower-priority task with blocking waits; it cannot
  stretch the 10 ms motor tick. This is the reason the architecture separates them.

```mermaid
flowchart LR
    subgraph Core0["FreeRTOS scheduling"]
        M["motor_control<br/>prio 10 · 10 ms"]
        S["rear_ultrasonic<br/>prio 4 · 75 ms"]
        H["httpd<br/>event-driven"]
    end
    M -- "motor_mutex" --> STATE["drive / bench / wall state"]
    H -- "motor_mutex" --> STATE
    S -- "critical section" --> SNAP["rear_sensor snapshot"]
    H -- "snapshot" --> SNAP
```

### Motor configuration (actual)

| Motor | Wheel position | GPIO | Logical inversion |
|---|---|---:|---|
| M1 | Front left | 17 | No |
| M2 | Front right | 16 | Yes |
| M3 | Rear left | 19 | No |
| M4 | Rear right | 21 | Yes |

Outputs are RC-style PWM generated by LEDC in low-speed mode:

- frequency **50 Hz** (20,000 µs period);
- resolution **14 bit**, duty = `pulse_us × 16383 / 20000`;
- neutral **1500 µs**, duty clamped to 500–2500 µs;
- drive offset default **70 µs**, clamped 50–180 µs for coordinated drive;
- individual mapping test offset 50–250 µs, duration 100–1500 ms.

No motor-driver model is assumed or documented; the firmware only assumes controllers that
accept 50 Hz RC PWM with 1500 µs neutral. It is not an H-bridge direction/speed interface.

### Signal flow

```mermaid
flowchart TD
    CMD["Action / mixer vector"] --> N["normalize_wheel_commands<br/>scale if abs(v) > 1000"]
    N --> INV["per-wheel logical inversion<br/>M2, M4"]
    INV -->     OFF["offset = abs(logical) × drive_offset / 1000"]
    OFF --> PULSE["pulse = 1500 ± offset"]
    PULSE --> CLAMP["pulse_us_to_duty clamp 500–2500"]
    CLAMP --> LEDC["LEDC duty update"]
    LEDC --> OUT["GPIO 17 / 16 / 19 / 21"]
    SAFE["STOP · fault · lease · watchdog"] --> NEUTRAL["write 1500 µs to all four"]
    NEUTRAL --> LEDC
```

### Mixing

Logical positive means forward rolling at each wheel.

| Motion | Logical vector |
|---|---|
| Forward | `+ + + +` |
| Reverse | `− − − −` |
| Clockwise yaw | `+ − + −` |
| Anticlockwise yaw | `− + − +` |
| Strafe right (mecanum-X default) | `+ − − +` |
| Strafe left | `− + + −` |

Diagonal commands combine forward/reverse with strafe, then normalise. The strafe signs
are a configuration assumption for a mecanum-X roller layout; forward/reverse and yaw do
not depend on it, and the README instructs changing `strafe_right_sign[]` if the rollers
differ.

### Ramping, neutral and fail-safe

- `bench_ramp(elapsed, remaining)` returns 0→1000 over a 40 ms edge at both the start and
  end of a pulse, so direction changes pass through neutral instead of stepping.
- `PANIC_SHIVER` alternates pulse/neutral phases (pulse 120–160 ms, neutral 20–40 ms) with
  60/75/90 µs peak offsets for intensity 1/2/3.
- Every non-running mode calls `stop_all_motors_locked()`, writing neutral to all channels.
- A PWM write failure sets `pwm_fault`, and the motor task finishes the bench routine with
  `PWM_FAULT`; `bench_stop_result` becomes `PWM_FAULT` rather than a false success.
- Neutral is the default fail-safe **software** state. It is not a hardware emergency stop.

---

## 7. Rear ultrasonic perception

### Wiring (configured, not electrically verified)

| Signal | GPIO |
|---|---:|
| TRIG | 33 |
| ECHO | 32 |

### Measurement flow

```mermaid
flowchart TD
    A["Ensure echo low<br/>else ECHO_STUCK_HIGH"] --> B["TRIG low 2 µs, high 10 µs"]
    B --> C["Wait for echo rise<br/>deadline 5 ms"]
    C -- timeout --> X1["ECHO_TIMEOUT"]
    C --> D["Wait for echo fall<br/>deadline 45 ms after rise"]
    D -- timeout --> X2["ECHO_STUCK_HIGH"]
    D --> E["pulse_us = fall − rise"]
    E --> F{"35–42 ms?"}
    F -- yes --> X3["NO_RETURN_PULSE<br/>operational, no distance"]
    F -- no --> G["distance = (pulse_us + 29) / 58"]
    G --> H{"2–400 cm?"}
    H -- no --> X4["INVALID_RANGE"]
    H -- yes --> I["push sample<br/>median of up to 3 within 250 ms"]
    I --> J["publish trigger time, latest, median, age"]
```

### Configuration (actual)

| Setting | Value |
|---|---|
| Sample interval | 75 ms |
| Echo rise bound | 5,000 µs |
| Echo fall bound | 45,000 µs after rise |
| No-return band | 35,000–42,000 µs |
| Reading freshness | 250 ms |
| Filtering | median of three samples, reset if a valid sample is older than 250 ms |
| Distance range | 2–400 cm |
| Default wall threshold | 35 cm |
| Sampling task priority | 4 (motor task is 10) |

> Some earlier prose described a 30 ms echo wait, 250 ms sampling and 750 ms freshness.
> Those values are **not** in the source; the table above is the implemented configuration.

Sensor error codes reported in telemetry: `OK`, `ECHO_TIMEOUT`, `NO_RETURN_PULSE`,
`ECHO_STUCK_HIGH`, `INVALID_RANGE`, `NOT_CONFIGURED`, and `STALE_READING` when the last
attempt is older than 250 ms.

A completed pulse in the no-return band is treated as "operational but no distance"; this
permits motion inside the wall phases while reporting no range. The README explicitly
requires verifying that band on the installed module.

### Why the design is shaped this way

- **Non-blocking control:** echo waits (up to 5 ms + 45 ms) live in a lower-priority task;
  the 10 ms motor task never waits on a sensor.
- **Bounded waits:** a missing edge, stuck-high pin or broken wiring cannot hang the sampler
  forever; each becomes a distinguishable fault.
- **Freshness:** a stale valid reading is not current. `rear_sensor_fresh` requires age
  ≤ 250 ms; motion decisions additionally treat stale/invalid as stop conditions.
- **Invalid ≠ far:** error states are separate from distance values, so "no data" can never
  be mistaken for "clear path".
- **Filtering:** the median of three reduces single-ping noise without hiding a sustained
  change; the filter resets after a data gap.
- **Geometry:** a single rear beam covers a narrow sector; mounting height, angle, sensor
  offset and chassis footprint change what "35 cm" means.

### Electrical safety

ESP32 GPIO is **not 5 V tolerant**. The installed module is marked HC-SR04 in project
photos, but its exact variant, supply, Echo voltage, divider/level shifter and wiring have
not been verified. A 5 V Echo must be reduced with a suitable divider or level shifter
before connecting GPIO32. Until then, treat the interface as unverified and do not power
the sensor from the robot.

**Software wall detection is not validated obstacle avoidance.** Host tests exercise the
state machine with synthetic pulses; they do not prove that the physical sensor sees the
wall, that the reported distance is accurate, or that the chassis stops before contact.

---

## 8. Phone–ESP32 communication architecture

Transport is **HTTP/1.1 over the local Wi-Fi hotspot, port 80** — cleartext, with
HMAC-SHA256 request proofs and signed responses. It is authenticated but **not
confidential** and **not TLS**. Telemetry must not be treated as private outside an
isolated, trusted network.

### Endpoints (actual)

| Method/path | Auth | Purpose |
|---|---|---|
| `GET /api/v1/status` | HMAC proof (`X-Robot-Nonce`, `X-Robot-Device`, `X-Robot-Proof`) | Readiness and full telemetry; unsigned legacy path when no nonce header |
| `POST /api/v1/command` | HMAC proof over exact body | Typed start / heartbeat / cancel / STOP |
| `GET /api/status` | `X-Robot-Token` | Legacy calibration and wheel-map status |
| `POST /api/drive` | `X-Robot-Token` | Browser hold-to-drive, 350 ms watchdog |
| `POST /api/test` | `X-Robot-Token` | Timed individual motor mapping test |
| `POST /api/stop` | `X-Robot-Token` | Browser STOP to neutral |
| `GET /api/ota`, `POST /api/ota` | `X-OTA-Token` | Firmware upload page and image upload |

`/api/v1/*` is the Android bench protocol. The browser endpoints are legacy bench tools
and are not used by the app for movement.

### Request signing

Canonical request string (firmware `bench_authorize`):

```text
req\n{32-hex nonce}\n/{uri}\n{device id or "-"}\n{raw JSON body}
```

- `X-Robot-Proof` = lowercase hex HMAC-SHA256 of that string, keyed with
  `ROBOT_CONTROL_TOKEN` (16–127 printable ASCII, compiled into the firmware from the
  ignored `main/robot_control_config.h`).
- `X-Robot-Nonce` must be exactly 32 lowercase hex characters.
- `X-Robot-Device` is `-` for the first pairing request or the 12-hex ESP32 MAC otherwise;
  a non-GET request cannot use `-`.
- Responses are signed as `res\n{nonce}\n{payload}` in `X-Robot-Proof`; Android rejects a
  mismatch with `BenchAuthenticationException`.
- Android additionally pins the 12-hex device ID after first pairing and rejects a
  different device on the same address.

Android never sends the token in the v1 request. Legacy headers still accept the token
directly. OTA keeps its independent `X-OTA-Token`.

### Command lifecycle

```mermaid
sequenceDiagram
    participant A as PanicDemoController
    participant E as ESP32 httpd
    participant M as motor_control task

    A->>E: GET /api/v1/status (signed)
    E-->>A: ready, boot, sequence, uptime, limits, signed
    A->>A: operator confirmation + parameter bounds
    A->>E: POST start (boot, sequence, expires_at_ms, lease_ms)
    E->>E: auth, parse, boot/sequence/expiry/limits checks
    E->>M: set mode CONTROL_BENCH, mix, lease
    E-->>A: accepted + snapshot
    loop every 100 ms (150 ms shiver)
        A->>E: HEARTBEAT (same request_id, boot, sequence, increasing heartbeat)
        E->>M: extend lease (only if not timed out)
        E-->>A: active, lease_remaining, neutral state
    end
    A->>E: STOP (or CANCEL)
    E->>M: finish, all outputs 1500 µs, sequence++
    E-->>A: accepted, motor_neutral, stop_result=NEUTRAL
```

Protocol fields:

- `version` must be `1`; `request_id` is ASCII and shorter than 39 characters.
- Start commands carry the fresh status `boot`, the next `sequence`, and
  `expires_at_ms` in ESP32 uptime, which must be in `(now, now+1000]`.
- Basic movement: `intensity` 1–3, `duration_ms` 120–600, lease 350 ms.
- `PANIC_SHIVER`: `pattern` LATERAL/ROTATIONAL, `pulse_ms` 120–160 in 20 ms steps,
  `neutral_ms` 20–40 in 20 ms steps, no `duration_ms`, lease 750 ms.
- `WALL_DEMO`: intensity 1 only, lease 350 ms, heartbeats must carry `yaw_mdeg` and
  `yaw_age_ms`.
- `HEARTBEAT` carries a strictly increasing integer; it renews the lease but cannot resume
  a motion whose lease already expired.
- `CANCEL` needs the active request ID, boot and sequence. `STOP` needs only version,
  request ID and action, and revokes outstanding starts.
- A start consumes its sequence; each sequence is single-use.

Android timeouts: status 700 ms, heartbeat 450 ms, STOP 850 ms, other commands 550 ms.
Response bodies are capped at 2,048 bytes; a wrong request ID, wrong device ID, non-2xx
status or bad signature is an error, never a success.

### Telemetry

`/api/v1/status` returns firmware `bench-v5` with:

- identity/readiness: `version`, `firmware`, `device_id`, `boot`, `sequence`, `ready`,
  `uptime_ms`, `rssi`, `free_heap`;
- command state: `request_id`, `accepted`, `reason`, `active`, `active_command`, `pattern`,
  `duration_ms`, `elapsed_ms`, `intensity`, `completed_cycles`, `motor_neutral`,
  `lease_remaining_ms`, `watchdog_stops`, `result`, `stop_result`, `watchdog_armed`;
- rear sensor: `rear_distance_cm`, `rear_sensor_valid`, `rear_wall_detected`,
  `rear_sensor_age_ms`, `rear_sensor_error`, `rear_wall_threshold_cm`,
  `rear_sample_age_ms`, `rear_range_operational`, `rear_latest_cm`, `rear_clearance`;
- wall sequence: `wall_approach_enabled`, `wall_ready_reason`, `wall_sequence_version`,
  `auto_phase`, `wall_direction`, first/second detection flags and distances,
  `rotation_direction`, `rotation_target_deg`, `rotation_progress_mdeg`,
  `rotation_status`, `wall_stop_reason`, `wall_safety`.

Android accepts older v1 responses by defaulting missing optional fields. It labels
`motor_neutral` as **controller output state**, not measured wheel motion.

### Error handling and recovery

- Connection failures set `connected = false`, clear telemetry and show
  `"ESP32 disconnected"`; no command is inferred to have succeeded.
- Polling backoff: 500 ms doubling to 8 s; a successful poll resets it.
- Authentication failure stops polling and asks for the correct address/token; it is not
  retried automatically.
- A lost link during motion triggers a STOP attempt; the UI then says
  `"Demo interrupted. Physical stop is unconfirmed."` if the link is still down.
- A STOP is reported as confirmed only when the reply is accepted, `motor_neutral` is true,
  `active` is false and `stop_result == "NEUTRAL"`. Otherwise the UI says
  `"Physical stop could not be confirmed."`
- Network changes and returning to the foreground restart polling.

### Security architecture

| Control | Implementation |
|---|---|
| Pairing record | `AtomicFile` `esp32-pairing` in `noBackupFilesDir`; format: version byte `1`, 12-byte IV, AES-256-GCM ciphertext |
| Key protection | Android Keystore alias `overthinker.esp32.pairing.v1`, AES-256, GCM, no user-auth requirement |
| Request authentication | HMAC-SHA256 proof with nonce, path, device ID and exact body |
| Replay resistance | 32-hex random nonce, boot/sequence, single-use sequence, `expires_at_ms` ≤ 1 s |
| Telemetry integrity | HMAC over nonce and payload; device-ID pinning |
| Transport confidentiality | **None** — HTTP cleartext; use an isolated hotspot |
| Command bounds | Enforced independently in firmware; app-side `BenchParameters.valid` is a second check |
| Bench authorisation | Operator confirmation dialog; wall demo additionally requires a fresh phone heading and `wallDemoReady` |
| Unauthorised requests | 401, no state change |

Authentication protects the communication interface. It does not make the physical robot
safe: a correctly signed command can still move a robot into an obstacle, and a signed
telemetry field is not a measurement of wheel position.

---

## 9. Behaviour orchestration

`BehaviourDirector` is the single writer of `PerformanceState`. It owns:

- `PerformancePhase`: `IDLE`, `LISTENING`, `THINKING`, `RESPONSE`, `CONCLUSION`,
  `REACTION`, `WALL_APPROACH`, `WALL_INSPECTION`, `RECOVERY`, `FAILED`;
- emotion and `FaceExpression`;
- speech beat text and the approved behaviour label;
- displayed behaviour status (for example `"Approved stationary reaction · no motor command"`).

Everything runs on a coroutine scope (UI dispatcher); transitions are explicit code paths,
not arbitrary UI events.

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> LISTENING: food topic admitted
    LISTENING --> THINKING: 800 ms intro
    THINKING --> THINKING: DEEP_THINKING → OVERTHINKING → THINKING (1.45 s each)
    THINKING --> RESPONSE: validated performance
    THINKING --> FAILED: Gemini/validation error
    RESPONSE --> CONCLUSION: wall demo armed
    CONCLUSION --> IDLE: conclusion spoken (completed)
    RESPONSE --> REACTION: stationary reaction selected
    REACTION --> WALL_APPROACH: simulated inspection
    WALL_APPROACH --> WALL_INSPECTION: 350 ms
    WALL_INSPECTION --> RECOVERY
    FAILED --> RECOVERY: 800 ms
    RECOVERY --> IDLE: 700 ms
    THINKING --> IDLE: STOP / cancel
    LISTENING --> IDLE: STOP / cancel
    RESPONSE --> IDLE: STOP / cancel
```

### The food-themed sequence

```text
LISTEN
  ↓  (local food-topic detection)
FOOD-RELATED CONVERSATION
  ↓  (Gemini food performance validated)
EXCITEMENT / PRIMARY EMOTION
  ↓
THINKING beats (4 display thoughts; narration builds to the punchline)
  ↓  (local reaction selector)
BEHAVIOUR DECISION (stationary reaction, or armed wall demo)
  ↓
APPROVED PERFORMANCE (narration + face)
  ↓
REACTION
  ↓
RECOVERY
  ↓
IDLE / LISTEN
```

Local details:

- Intro: 350 ms `CURIOUS`, then 450 ms later `THINKING`.
- While waiting for Gemini, the face cycles `DEEP_THINKING` → `OVERTHINKING` → `THINKING`
  every 1.45 s, so the robot visibly overthinks the request.
- Narration plays each beat with its expression, 180 ms pause by default; reaction beats use
  130/200/280 ms by HIGH/MEDIUM/LOW intensity.
- If TTS is disabled or unavailable, the director waits a silent fallback of
  `text.length × 24 ms` clamped to 600–2,100 ms and reports a silent fallback status.
- The wall-demo conclusion beat requires actual speech; if speech fails, the one-shot demo
  does not proceed.

### Reaction selection

`ReactionSelector` holds six stationary variants with weights: PANIC 25, OPERATION 20,
PARANOID_INSPECTION 20, CONFUSION 15, RETREAT 10, FREEZE_AND_INSPECT 10. It:

- filters by capability (only `STATIONARY` is currently available);
- avoids repeating the last reaction when alternatives exist;
- halves the weight of reactions in the recent three-selection window;
- doubles the weight of the Gemini-suggested cue;
- returns null if nothing is eligible.

All variants and beats are fixed local text. Gemini chooses a cue, not the script.

### Wall interaction: concept versus enabled capability

The intended demonstration is:

1. An authorised movement sequence runs.
2. The rear sensor measures distance to a wall.
3. A valid threshold crossing triggers a reaction.
4. The robot performs an overthinking sequence.
5. A bounded next action is requested.
6. The cycle repeats.

The implemented `WALL_DEMO` sequence is narrower and gated:

| Phase | Completion condition |
|---|---|
| `W_REVERSE` | fresh rear return ≤ 35 cm, or 3.5 s limit → `FIRST_WALL_NOT_FOUND` |
| `W_FIRST_FOUND` | neutral PWM confirmed, 300 ms settle |
| `W_TURN_180` | measured phone heading reaches 178°+ or 9 s timeout |
| `W_SETTLE_180` | neutral + 300 ms; ±3° tolerance else abort |
| `W_OVERTHINK` | neutral for 1.8 s |
| `W_SEARCH_125` | fresh post-sweep ping ≤ 35 cm before 125°, or brake 5° early at the limit; 9 s timeout |
| `W_SETTLE_125` | neutral; overshoot > 125° aborts; second found / not found |
| `W_COMPLETE` | neutral and heading settled |

Safety constants: critical distance 25 cm, clear/slow band 60 cm, reverse limit 3.5 s,
turn watchdog 9 s, heading freshness 300 ms, maximum heading step 25°, sweep brake 5°,
first turn direction configurable (`WALL_FIRST_CLOCKWISE` default 1), reverse/turn offsets
50 µs.

This sequence is **disabled at compile time by default** (`WALL_ENABLED` is `0`). It requires both
`WALL_DEMO_CALIBRATED` and `REAR_APPROACH_ELECTRICAL_INTERFACE_VERIFIED` to be `1`; the
configuration used by this build defines neither, so the macros default to `0`. Firmware then
reports `wall_approach_enabled: false` and `wall_ready_reason: COMMISSIONING_REQUIRED`,
and Android's `wallDemoReady` (which also requires protocol version 1, readiness, neutral
PWM, operational rear range and reason `READY`) stays false, so the arm button cannot start
a demo.

On the Android side, arming is a one-shot 60-second authorisation on the face page. It is
disarmed by STOP, leaving the page, a fault or safety event, a bench start, or a disconnect.
The conclusion utterance must finish with speech; then the app sends one `WALL_DEMO`
start and 100 ms heartbeats carrying mounted-phone heading. Telemetry's rotation fields
represent measured phone heading integration and PWM commands, not measured chassis
yaw or travel.

**Autonomous movement and wall approach are disabled.** The documented safety baseline is:
no autonomous movement; no wall approach; physical movement only with explicit operator
authorisation; safety conditions override performance.

---

## 10. Safety and fault management

### Priority hierarchy

```mermaid
flowchart TD
    STOP["Operator STOP / CANCEL"] --> NEUTRAL["All outputs neutral"]
    FAULT["PWM fault / invalid state"] --> NEUTRAL
    COMM["Communication loss / lease expiry / watchdog"] --> NEUTRAL
    AUTH["Missing authorisation or calibration"] --> DISABLE["Motion disabled"]
    SENSOR["Sensor invalid / stale / implausible"] --> DISABLE
    LIMIT["Distance, timeout or heading limit"] --> ABORT["Phase abort, neutral"]
    PERF["Performance / face / speech"] --> PRESENT["Presentation only"]
    NEUTRAL --> STATE["Safety state"]
    DISABLE --> STATE
    ABORT --> STATE
    STATE --> OVERRIDE["Overrides performance presentation"]
```

Firmware order inside `rear_approach_safety`: STOP → fault → communication → missing
authorisation → invalid sensor → stale → implausible change → distance → duration →
lease → continue. Inside the 10 ms motor task: PWM fault → OTA → bench → individual test →
browser drive → neutral.

### Safety controls

- **Authentication** — HMAC proof, device pinning, constant-time token compare, token
  length 16–127.
- **Command bounds** — enum actions, intensity 1–3, durations 120–600 ms, shiver pulse and
  neutral increments, lease values 350/750 ms, expiry ≤ 1 s.
- **Sequence/boot** — stale or reused commands are rejected.
- **Lease and heartbeat** — movement stops when renewal stops; a heartbeat cannot revive
  an expired motion.
- **Watchdog** — 10 ms motor task checks lease every tick; browser drive stops after
  350 ms without refresh. `watchdog_stops` counter increments.
- **STOP** — authenticated all-output neutral, sequence bump, confirmation reported as
  `NEUTRAL` or `PWM_FAULT`.
- **Neutral transitions** — ramps reach zero at pulse ends; STOP and idle write 1500 µs.
- **Sensor validity/freshness** — invalid or stale rear data aborts motion; no-return is
  explicitly distinguished.
- **Communication failure** — Android cannot claim a stop it did not receive; it says the
  stop is unconfirmed.
- **Explicit authorisation** — movement requires the confirmation dialog; wall demo
  requires a fresh heading and `READY` telemetry.
- **Fault priority** — safety face and STOP presentation override performance.

### PANIC_SHIVER

`PANIC_SHIVER` is continuous while authorised and leased:

- 750 ms lease, renewed by heartbeats about every 150 ms;
- alternates pulse and neutral phases using the mixer (LATERAL → strafe, ROTATIONAL → yaw);
- 60/75/90 µs peaks for intensity 1/2/3, ramped at each edge;
- completes no fixed duration (`duration_ms = 0` means continuous);
- interrupted by STOP, CANCEL, fault, lease expiry, watchdog, OTA, or loss of the bench
  mode.

The fearful expression is presentation state; it is not evidence the motors are moving.

### Distinctions that must not be lost

- Software STOP is **not** a hardware emergency stop. An independent physical power
  cutoff is required and must be reachable at the bench.
- Telemetry is **not odometry**. There are no wheel encoders; speed, position and distance
  travelled are not measured or reported.
- A motor command does not prove wheel motion; PWM acknowledgement is controller output.
- Ultrasonic readings do not constitute certified obstacle avoidance.
- Host-side tests do not establish real-world stopping distance.
- The robot is an experimental platform, not a certified safety system.

---

## 11. Current implementation status

Categories: **Implemented** (in source), **Software-tested** (automated/host tests
exist), **Hardware-integrated / unverified** (interface exists, physical operation not
validated), **Disabled / planned**.

| Subsystem | Status | Evidence / boundary |
|---|---|---|
| Android conversational interface | Implemented | Food-triggered Gemini path; not an open-domain chat |
| Gemini API integration | Implemented | `GeminiApiClient`, Interactions API, retries; live service depends on the configured key |
| Structured response handling and local validation | Implemented and unit-tested | `OverthinkerResponseValidator`, `OverthinkerSafetyTest` |
| Android TTS and speech input | Implemented | `SpeechManager`; on-device recognizer requires Android 12+ |
| Animated robotic face | Implemented and unit-tested | `RobotFace`, `FaceExpressionTest`, `OverthinkerExpressionEngineTest` |
| `BehaviourDirector` performance ownership | Implemented and unit-tested | `BehaviourDirectorTest`, `FoodPerformanceTest`, `SpeechNarrationTest` |
| Emotion-driven stationary performances | Implemented and unit-tested | Stationary reactions only; no motor command |
| Secure pairing and typed authenticated commands | Implemented and unit-tested | `BenchPairingStore`, `Esp32HttpClient`, `BenchIntegrationTest`, `RobotSafetyArchitectureTest` |
| ESP32 motor mixer | Implemented | `build_motion_command`; not unit-tested on host |
| Motor ramping and neutral transitions | Implemented and host-tested | `bench_ramp` assertions in `bench_protocol_test.c` |
| Command lease and watchdog | Implemented and host-tested | `bench_execution` assertions |
| STOP handling | Implemented; not physically exercised | `STOP` path in `bench_command_handler`; host tests exercise parsing, not the device handler or neutral confirmation |
| Bench protocol host tests | Software-tested, passing | Run 2026-11-29, exit 0 |
| Rear ultrasonic sampling task | Implemented | `rear_sensor_task`, GPIO32/33 |
| Signed rear-ultrasonic telemetry | Implemented | `/api/v1/status` fields |
| Wall sequence state machine | Implemented and host-tested | `wall_demo_test.c`; two full synthetic runs plus abort cases |
| Actual sensor electrical interface | **Unverified** | Echo voltage, divider/level shifter, module variant unknown |
| Physical sensor readings and mounting accuracy | **Unverified** | No physical measurement recorded |
| Wall-detection behaviour in physical operation | **Unverified** | Wall demo disabled at compile time |
| Autonomous movement | **Disabled** | No autonomous path; operator authorisation required |
| Wall approach | **Disabled** | `WALL_ENABLED = 0` without commissioning macros |
| Real-world stopping distance | **Not validated** | No coast/braking measurement |
| Hardware emergency cutoff | **Required, unverified** | Must be independently provided |
| YDLIDAR live integration | Retained, **not wired** | Driver/classifier exist; not in dashboard or safety path |
| Separate Arduino controller (`esp32/firmware/`) | Experimental, separate | Not the Android bench protocol |

The status table distinguishes code existence from physical validation. Nothing in the
"unverified" or "not validated" rows is claimed as working hardware.

---

## 12. Software testing and verification

### Host-side protocol tests

```bash
cd overthinker_motor_mapper
cc -std=c11 -Wall -Wextra -Werror tests/bench_protocol_test.c -o /tmp/overthinker-bench-test
/tmp/overthinker-bench-test

cc -std=c11 -Wall -Wextra -Werror tests/wall_demo_test.c -o /tmp/overthinker-wall-test
/tmp/overthinker-wall-test
```

`bench_protocol_test.c` establishes:

- strict flat-JSON parsing: whitespace, duplicate keys, trailing data, unterminated and
  dangling objects all reject;
- parameter bounds for shiver and timed motion, including invalid neutral/pulse steps;
- ramp values at 0/20/40 ms and symmetric decay;
- shiver phase direction pattern and lease/watchdog/completion decisions;
- median filtering, distance conversion, age/freshness, wall threshold and failure codes;
- `rear_approach_safety` ordering for stop, fault, communication, authorisation, invalid,
  stale, implausible, wall, timeout and lease;
- no-return and invalid-range handling.

`wall_demo_test.c` establishes:

- complete 180° turn and opposite 125° sweep, with and without a second wall;
- first-wall timeout, stale heading, wrong-direction heading, overshoot abort;
- no-return band operational window and sensor-invalid abort;
- lease expiry.

**What these do not establish:** real motor direction, PWM neutral calibration, sensor
electrical compatibility, measured distance accuracy, network behaviour, stopping distance,
or safety in physical operation.

### Android tests

```bash
cd android
./gradlew :app:testDebugUnitTest
./gradlew :app:lint
./gradlew :app:assembleDebug
```

The unit suite covers:

| Test file | Area |
|---|---|
| `OverthinkerSafetyTest` | Response schema/types/enums, scan mismatch, action allow-list, scan usability, word limits, STOP semantics, repeated commands, conversation history, prompt context |
| `FaceExpressionTest` | Emotion-to-expression mapping, eye-pose uniqueness, 12 distinct emotional mouths, shiver contour periodicity |
| `OverthinkerExpressionEngineTest` | Theatrical timelines, safety-override selection, voice poses, fiction classification |
| `BehaviourDirectorTest` | Performance ownership during TTS, cancellation, late-completion isolation |
| `FoodPerformanceTest` | Food detection and admission, contract validation, wall-turn gating, reaction weights, alert/bench/performance face priority |
| `SpeechNarrationTest` | Narration keeps expression; TTS sequencing |
| `BenchIntegrationTest` | Request serialisation, one-start plus lease, heading use, STOP confirmation/timeout, pairing restore, credential failure, shiver face |
| `RobotSafetyArchitectureTest` | Arming/state machine, E-stop, scan freshness, command lifecycle, LiDAR conservatism, simulation isolation |
| `GeminiApiRetryTest` | Retry/backoff, auth-error handling, request shape, no key logging, no fallback model |

`lint` and `assembleDebug` check Android correctness and packaging; they were not run for
this document revision (unit tests were).

### Firmware build

```bash
cd overthinker_motor_mapper
pio run
```

Only compilation and linking are established. It does not prove hardware behaviour. Do not
run `upload`, OTA, erase or deployment commands without explicit authorisation.

### Physical verification plan

Software verification is separate from physical commissioning. With the chassis securely
lifted, wheels clear and a reachable physical cutoff:

1. **Motor direction:** each wheel individually (50–70 µs), confirm forward/reverse sign,
   then all-wheel forward/reverse and yaw.
2. **Neutral calibration:** confirm 1500 µs neutral on all four outputs; check for creep.
3. **Ramped response:** observe start/stop edges and shiver phases; verify no jump.
4. **Communication reliability:** status polling, accepted/rejected commands, reconnect
   after link loss, address change handling.
5. **Command expiry:** stop heartbeats and confirm neutral within the lease; verify a
   heartbeat cannot resume an expired motion.
6. **STOP:** confirm STOP from each mode, all outputs neutral, `stop_result`, and Android's
   confirmed/unconfirmed messaging.
7. **Ultrasonic electrical compatibility:** measure Echo voltage before connection; add a
   divider/level shifter if 5 V; verify supply and common ground.
8. **Distance accuracy:** known distances, sensor offset, beam angle, no-return band on the
   installed module, unplugged-sensor handling.
9. **Orientation:** rear beam height/angle and chassis footprint; confirm the 35 cm
   standoff is measured from the sensor face.
10. **Stopping distance:** low-speed floor trials in a clear area; measure coast and update
    the threshold/braking margin. Compare against the 25 cm critical and 60 cm slow bands.
11. **Independent power cutoff:** verify it removes motor power under load, not just logic
    power.
12. **Heading:** phone mount rigidity, clockwise sign, 180° accuracy, ±3° tolerance and
    the 5° sweep brake with an independent reference.

Only after steps 1–12 may `REAR_APPROACH_ELECTRICAL_INTERFACE_VERIFIED` and
`WALL_DEMO_CALIBRATED` be set to `1` in the ignored local configuration.

---

## 13. Project structure (actual repository)

```text
OVERTHINKER/
├── android/
│   ├── app/
│   │   ├── src/main/java/com/overthinker/bot/
│   │   │   ├── ai/            Gemini client, schema, validation, prompt, contract
│   │   │   ├── behaviour/     BehaviourDirector, food topics/performances
│   │   │   ├── core/          safety, state, simulation, personality, commands
│   │   │   ├── hardware/esp32/ protocol, transport, pairing, bench controller
│   │   │   ├── hardware/lidar/ retained YDLIDAR X2 driver and classifier
│   │   │   ├── hardware/sensors/ IMU and phone battery
│   │   │   ├── speech/        TTS manager and sequencer
│   │   │   ├── ui/            Compose dashboard, face, expression engine, panels
│   │   │   ├── OverthinkerActivity.kt
│   │   │   └── OverthinkerViewModel.kt
│   │   └── src/test/java/com/overthinker/bot/   JVM unit tests
│   ├── README.md
│   ├── OVERTHINKER_SETUP.md
│   └── local.properties       (Git-ignored: SDK path + Gemini key)
│
├── overthinker_motor_mapper/
│   ├── main/
│   │   ├── main.c             controller, HTTP, OTA, tasks
│   │   ├── bench_protocol.h   parsing, bounds, ramp, execution
│   │   ├── rear_ultrasonic.h  sensor state, filtering, approach safety
│   │   ├── wall_demo.h        wall sequence state machine
│   │   ├── robot_control_config.h  (Git-ignored local token)
│   │   └── wifi_config.h      (Git-ignored local credentials/OTA token)
│   ├── tests/                 bench_protocol_test.c, wall_demo_test.c
│   ├── scripts/pio_http_ota.py
│   ├── platformio.ini
│   ├── partitions.csv
│   └── README.md
│
├── esp32/firmware/            separate experimental Arduino controller
├── media/                     prototype photos and demo clips
├── ARCHITECTURE.md            this document
├── PROJECT_SUBMISSION.md
└── README.md
```

Note: the host tests live in `overthinker_motor_mapper/tests/`, not a root `tests/`
directory. The Arduino sketch in `esp32/firmware/` is a distinct prototype and is not part
of the Android bench protocol; do not merge the two firmware descriptions.

---

## 14. Build and deployment

### Android

```bash
cd android
./gradlew :app:assembleDebug
```

APK output (filename configured for debug builds):

```text
android/app/build/outputs/apk/debug/OVERTHINKER.apk
```

Install and launch:

```bash
adb install -r app/build/outputs/apk/debug/OVERTHINKER.apk
adb shell am start -n com.overthinker.bot/.OverthinkerActivity
```

The app works in simulation/UI without a Gemini key; live requests report an error when
the key is missing or rejected.

### Gemini configuration

In `android/local.properties` (Git-ignored):

```properties
GEMINI_API_KEY=YOUR_API_KEY
```

The build embeds it in `BuildConfig`. It can be extracted from an APK; use it only for
private development. A public release needs a backend proxy plus key restrictions.

### ESP32

```bash
cd overthinker_motor_mapper
pio run
```

Compilation only. Upload, OTA, erase and deployment are separate, explicitly authorised
operations. The first USB flash must install the OTA partition table (`ota_0`, `ota_1`,
`otadata`); later updates can use the authenticated `/ota` page with `X-OTA-Token`.
Do not erase flash casually — it clears NVS configuration.

---

## 15. Technical summary and remaining path

### What is genuinely integrated

- A Compose character with a single expression model driving eyes and mouth, TTS narration,
  and explicit performance phases.
- A schema-constrained Gemini turn whose output is rejected unless it satisfies structural,
  semantic and food-specific checks.
- A typed, HMAC-authenticated bench protocol with replay resistance, command bounds, a
  software lease, a watchdog, and STOP confirmation.
- An ESP-IDF firmware that mixes four RC-PWM channels, ramps to neutral, samples a rear
  ultrasonic sensor in a lower-priority task, and exposes signed telemetry.
- A wall sequence state machine that is implemented and host-tested but disabled at
  compile time until commissioning macros are set.

### What is not established

- Any physical motor direction, neutral calibration, stopping distance or sensor reading.
- The sensor's electrical interface and mounting geometry.
- Live LiDAR data in the dashboard or safety context.
- That the wall demo operates correctly on real hardware; it is disabled by configuration.
- That the system is safe outside a supervised, wheels-lifted bench and a controlled arena
  with an independent power cutoff.

### Engineering path forward

1. Electrical commissioning of the rear sensor (Echo level, supply, divider) and mechanical
   measurement of the rear beam.
2. Wheels-lifted motor, ramp, lease, watchdog and STOP verification.
3. Low-speed floor trials to measure coast/braking and revise the 25/35/60 cm bands.
4. Phone-mount heading verification and wall-demo calibration in a clear arena.
5. Only then enable `WALL_DEMO_CALIBRATED` and
   `REAR_APPROACH_ELECTRICAL_INTERFACE_VERIFIED`.
6. If autonomy is ever pursued, it needs its own supervisor, sensor-fusion validation and a
   safety-rated stop — none of which this prototype currently claims.

---

*Document generated from repository source on 2026-11-29. Demo video:
[https://youtu.be/K6gMRWMdavM](https://youtu.be/K6gMRWMdavM).*
