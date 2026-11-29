# OVERTHINKER ESP32 Coordinated Drive Test

PlatformIO + ESP-IDF firmware for an ESP32 controlling four RC-PWM motor controllers. It preserves the original single-motor mapping tests and adds coordinated movement controls from a local Wi-Fi webpage.

## Hardware assumptions — verify before use

This firmware generates four RC-servo/ESC-style PWM signals:

- Frequency: 50 Hz
- Neutral pulse: 1500 us
- Drive pulse: neutral +/- 50..180 us (default +/-70 us)
- Individual test pulse: neutral +/-50..250 us for 100..1500 ms

It is not suitable for ordinary brushed DC motor drivers such as L298N, TB6612FNG or DRV8833 without rewriting the output stage. Do not connect motor power wires to ESP32 GPIOs. Connect signal ground as required by the motor controller and keep a physical motor-power cutoff available.

## Wheel mapping already established

| Motor | Wheel position | ESP32 GPIO | Signal inversion |
|---|---|---:|---|
| M1 | Front Left | 17 | No |
| M2 | Front Right | 16 | Yes |
| M3 | Rear Left | 19 | No |
| M4 | Rear Right | 21 | Yes |

The `motor_invert[]` array implements the above observations. Do not change the GPIO ordering unless the wiring changes.

## Drive mixing

The firmware assumes logical positive means forward rolling at each wheel. The movement matrix is:

- Forward: `+ + + +`
- Reverse: `- - - -`
- Clockwise yaw: `+ - + -`
- Anticlockwise yaw: `- + - +`
- Strafe right (default mecanum-X): `+ - - +`
- Strafe left (default mecanum-X): `- + + -`

The default strafe signs are for the common mecanum-X roller layout when viewed from above. If the four wheels are another omni-wheel arrangement or their rollers do not form an X, change `strafe_right_sign[]` in `main/main.c`. Forward/reverse and yaw mixing do not depend on that strafe pattern. Do not assume the default strafe direction is correct until the wheel roller orientation is confirmed.

## Wi-Fi hotspot connection

The firmware runs in Wi-Fi station mode and joins the configured hotspot. Credentials are in `main/wifi_config.h` (kept out of Git by `.gitignore`). The serial monitor prints the DHCP IP after connection. Open `http://<ESP32-IP>/` for driving and `http://<ESP32-IP>/ota` for authenticated firmware upload.

The password file currently contains the exact text supplied for this configuration. If the trailing `...` represents omitted characters rather than literal dots, replace it with the full hotspot password before building. The password is never printed to serial.

## HTTP OTA

The project uses a custom HTTP OTA endpoint at `POST /api/ota`, protected by `X-OTA-Token`. The OTA page at `/ota` prompts for the token and accepts the PlatformIO output `firmware.bin`. The unique token is in the local-only `main/wifi_config.h`; do not share that file or commit it publicly.

The partition table contains two OTA application slots and an OTA data partition. This changes the flash partition layout from the original single `factory` app layout. **The first USB flash of this firmware must write the new partition table and app**; after that, subsequent firmware updates can use the browser OTA page. See the procedure below.

Hold a movement button to drive; release to stop. The browser refreshes the command every 120 ms. The ESP32 stops all PWM outputs at neutral if no refreshed drive command arrives for 350 ms. The webpage also has individual timed motor tests and a STOP control.

Direct API examples:

```text
POST /api/drive?cmd=forward&speed=70
POST /api/drive?cmd=reverse&speed=70
POST /api/drive?cmd=right&speed=70
POST /api/drive?cmd=left&speed=70
POST /api/drive?cmd=cw&speed=70
POST /api/drive?cmd=ccw&speed=70
POST /api/drive?cmd=forward_left&speed=70
POST /api/drive?cmd=forward_right&speed=70
POST /api/drive?cmd=reverse_left&speed=70
POST /api/drive?cmd=reverse_right&speed=70
POST /api/stop
GET /api/status
POST /api/test?m=1&dir=plus&offset=100&ms=800
```

Allowed movement speed offset is clamped to 50..180 us. The browser uses a default of 70 us.

## Build and upload

From the directory containing `platformio.ini`:

```bash
pio run
pio device monitor -p /dev/ttyUSB0 -b 115200
```

If a board lacks the dual OTA slots, plan a separate, explicitly authorized USB migration before deploying. The project sets the source directory to `main` and the flash size to 4 MB. Confirm the serial port with `pio device list` if it differs from `/dev/ttyUSB0`.

## Test sequence

1. Verify the motor controllers accept 50 Hz RC-style PWM and 1500 us neutral. If not, do not use this firmware.
2. Securely raise the chassis so all wheels are off the floor. Keep hands, clothing, wires and tools clear.
3. Keep a physical power cutoff within reach. Software STOP is not a safety-rated emergency stop.
4. Connect your phone/computer to the same `onuila` hotspot as the ESP32, then use the IP printed in the serial monitor.
5. Start with 50–70 us offset. Test forward and reverse briefly, then clockwise and anticlockwise rotation.
6. Check that logical forward rolls all wheels in the physical forward-driving direction. The `motor_invert[]` settings are based on the mapping observations; verify them with the assembled drivetrain.
7. Test strafe only after confirming the roller pattern matches the default mecanum-X configuration. First observe wheel directions with the chassis raised, then verify actual translation at low speed in a clear area.
8. Increase the pulse offset gradually only after each direction is confirmed.

The watchdog is a software fallback. It does not replace a hardware power disconnect, safe wiring, current limiting, or the motor controller's own protections.


### First flash / OTA partition migration

The earlier motor-mapper firmware used a single `factory` partition, which does not support safe OTA. This version replaces that table with `ota_0`, `ota_1`, and `otadata`. A USB flash is required once to install the new partition table. Erasing flash will also clear NVS configuration; this firmware stores hotspot credentials in `wifi_config.h`, so it reconnects on the next boot. **Do not use `pio run -t erase` after OTA is set up unless you intentionally want to erase all flash.**

After the first USB flash: wait for the serial monitor to report the hotspot IP. On a client connected to the same hotspot, open `http://<IP>/ota`, enter the OTA token from `main/wifi_config.h`, select `.pio/build/esp32dev/firmware.bin`, and upload. The ESP32 stops motor outputs during upload and reboots after image verification.


## Android bench protocol v1

Use an isolated, trusted hotspot. HTTP is cleartext. The Android robot client
accepts private IPv4 destinations, disables redirects and proxies, and keeps the
paired identity, address and token in an AES-GCM encrypted record under
Android’s no-backup directory. Android Keystore protects the key. Enter a host or address in Android Diagnostics.
Android 17 and later ask for local network permission.

Create an ignored `main/robot_control_config.h` with a distinct
`ROBOT_CONTROL_TOKEN` macro (16–127 printable ASCII characters). Preserve the
existing ignored Wi-Fi and OTA configuration. The firmware rejects robot
requests until a control token is compiled in. The Android client sends a random nonce, expected device identity and
HMAC-SHA256 proof instead of transmitting the token. It verifies a signed
response and pins the hardware identity on first pairing. The authenticated
legacy browser and diagnostic clients can still use `X-Robot-Token`.
OTA continues to use `X-OTA-Token` independently. Use a private hotspot
because HTTP does not encrypt telemetry.

| Method and path | Operation |
| --- | --- |
| `GET /api/v1/status` | Authenticated readiness and telemetry. |
| `POST /api/v1/command` | Typed start, heartbeat, cancellation, or STOP. |
| `GET /api/status` | Legacy read-only calibration and wheel-map status. |
| `POST /api/ota` | Existing authenticated binary OTA. |

Send a flat JSON object with `version: 1`, a unique ASCII `request_id` of at
most 39 characters, and `action`. Movement uses the fresh status `boot` and
`sequence`, an `expires_at_ms` in ESP32 uptime, and an action-specific lease. Basic
commands use `lease_ms: 350` and panic uses `lease_ms: 750`. A
command consumes its sequence. STOP revokes outstanding starts. The original
sequence and request ID identify an active command on subsequent heartbeats.
Each `HEARTBEAT` includes a strictly increasing integer `heartbeat`;
a heartbeat cannot resume a timed-out motion. `CANCEL` carries the active
request ID, boot, and sequence. `STOP` requires only version, request ID,
and action and applies to all outputs.

Motion actions are `FORWARD`, `BACKWARD`, `STRAFE_LEFT`, `STRAFE_RIGHT`,
`ROTATE_CLOCKWISE`, `ROTATE_ANTICLOCKWISE`, and `PANIC_SHIVER`. Basic
movement uses integer `intensity` (1–3) and `duration_ms` (120–600).
Shiver takes `pattern` (`LATERAL` or `ROTATIONAL`), `pulse_ms` (120–160 in
20 ms steps), and `neutral_ms` (20–40 in 20 ms steps). Omit `duration_ms` for
shiver. It alternates until STOP, CANCEL, a fault or lease expiry. Defaults
are LATERAL, 140 ms pulses and 40 ms neutral intervals. Low, medium and high
use 60, 75 and 90 µs peak offsets with 40 ms ramp edges. Telemetry reports
elapsed time and completed cycles. A duration of zero identifies the
continuous routine.
The firmware uses the original calibrated mixer and ramps pulses at both ends.
It reports acceptance and a snapshot with active action, phase result, cycles,
watchdog stops, lease remaining, PWM state, firmware version, CPU uptime,
free heap, RSSI, and STOP result.

Android obtains fresh status before a start and sends heartbeats while the routine runs. Panic sends them about every 150 ms with a
450 ms response deadline. Basic movement keeps its 100 ms renewal interval. Idle polling uses a 1.5-second interval.
Connection recovery resumes telemetry with 500 ms to 8 s exponential
backoff. Android also retries when network links change. If DHCP assigns a
new address, enter the new host or IP in Diagnostics and select Reconnect
to reuse the saved token and pinned identity. Bench movements require explicit operator confirmation with all wheels lifted. The separately armed wall demo requires a commissioned test arena. A neutral PWM acknowledgement is
controller output evidence. Physical wheel motion and the independent
motor-power cutoff must be checked at the bench.

### Rear ultrasonic sensing

A lower-priority FreeRTOS task triggers GPIO33 and reads Echo on GPIO32.
It waits 75 ms between pings. Echo must rise within 5 ms and fall within
45 ms of rising. The task publishes the trigger timestamp, latest valid range,
and a three-reading median. Motion uses the latest valid pulse for the stop
decision. Faults clear the filter and a sample older than 250 ms is stale.

The module is marked HC-SR04. Verify the installed variant, its supply and
Echo levels, and the wiring. Use a suitable voltage divider or level shifter
if Echo is 5 V. A completed pulse in the configured 35–42 ms no-return band
permits motion within the phase limits and reports no distance. Verify that
band on the installed module. A missing edge, stuck-high pin, invalid pulse,
or stale sample stops motion. A missing edge can also indicate broken wiring.

The default standoff is 35 cm from the sensor face. Measure the mounting
offset, chassis footprint, sensor latency, and braking distance before
setting `REAR_WALL_THRESHOLD_CM`. The controller slows within 60 cm and
aborts below 25 cm. A single rear beam covers a narrow sector.
[HC-SR04 timing guide](https://cdn.sparkfun.com/datasheets/Sensors/Proximity/HCSR04.pdf) ·
[Espressif GPIO voltage limits](https://docs.espressif.com/projects/esp-faq/en/latest/esp-faq-en-master.pdf)

### Food-triggered wall demo

Android sends one authenticated `WALL_DEMO` after the confirmed conclusion
utterance finishes. The firmware starts reverse on the next motor-control
tick. One 350 ms renewable lease covers the full sequence. Android attaches
the mounted phone's rotation-vector heading and sample age to the same
authenticated heartbeats. The ESP32 stops on lease expiry, explicit STOP or
CANCEL, PWM failure, invalid sonar, or stale or implausible heading.

| Phase | Completion condition |
| --- | --- |
| Reverse | A fresh return reaches the standoff, or the bounded reverse interval ends with `FIRST_WALL_NOT_FOUND`. |
| First wall | Neutral PWM is confirmed before rotation. |
| Rotate 180° | The ESP32 controls the existing mixer from measured phone heading and confirms the settled result within ±3°. A timeout or out-of-tolerance result aborts. |
| Overthink | PWM stays neutral for 1.8 s while Android displays the overthinking expression. |
| Opposite search | A fresh ping triggered after sweep PWM began reaches the standoff, or the motor stops at the calibrated braking margin below 125°. |
| Finish | Neutral PWM and settled heading are checked. A completed sweep without a new return reports `SECOND_WALL_NOT_FOUND`. A measured overshoot reports a fault. |

The turn direction is configurable via `WALL_FIRST_CLOCKWISE`. The second
turn always uses its opposite. `WALL_SWEEP_BRAKE_MDEG` defaults to 5°.
Confirm coast and network/sensor latency before commissioning. Both turns
have a 9 s watchdog in addition to the command lease. The reverse defaults
to a 3.5 s limit. The device measures rotation using relative heading from
the mounted phone's horizontal screen axis. No timed rotation fallback is
enabled. The rear sensor can confirm a new return during the sweep. It
cannot identify the physical surface or determine side/front clearance.

#### Commission and run

1. Verify the Echo electrical interface and rear beam with the motors
   disabled. Check known distances, the actual no-return pulse, and
   unplugged-sensor handling.
2. With all wheels lifted, verify reverse and both turn directions using the
   existing bench controls. Verify STOP, lease expiry and 1500 µs neutral
   on all four outputs. Keep the independent cutoff within reach.
3. Secure the phone in its mount. Compare heading against known angles
   with the motor system powered. Verify positive clockwise progress and
   braking margin with an independent angular reference. Measure the
   stopping envelope and confirm the arena is clear throughout the sweeps.
4. After those checks, set `REAR_APPROACH_ELECTRICAL_INTERFACE_VERIFIED` and
   `WALL_DEMO_CALIBRATED` to `1` in the ignored
   `main/robot_control_config.h`. Build firmware and use the existing
   authenticated OTA with the robot idle. Install the matching Android APK.
5. Verify Diagnostics reports wall sequence version support and
   `READY`, then select **Arm food-triggered wall demo** and confirm.
   Enable TTS and **Food listening**. Say a food topic within 60 seconds.
   The one-shot authorization ends on STOP, disarm, screen exit, or fault.

The signed v1 status retains existing fields and adds the sonar attempt age,
raw distance, wall sequence phase, latched first and second detection
distances, rotation direction and target, measured angular progress, stop
reason and safety state. `wall_direction` and `motor_neutral` describe PWM
commands. Heading comes from the phone. Physical travel and remaining
clearance need bench observation.
[Android rotation matrix coordinates](https://developer.android.com/reference/android/hardware/SensorManager)

### Deployment and non-moving tests

```sh
cd ~/no_signal/overthinker_motor_mapper
pio run -t clean
pio run
cc -std=c11 -Wall -Wextra -Werror tests/bench_protocol_test.c -o /tmp/overthinker-bench-test
/tmp/overthinker-bench-test
cc -std=c11 -Wall -Wextra -Werror tests/wall_demo_test.c -o /tmp/overthinker-wall-test
/tmp/overthinker-wall-test
ip route get "$ESP32_IP"
curl --noproxy '*' --max-time 3 "http://$ESP32_IP/api/status"
pio run -t upload --upload-port "$ESP32_IP"
```

Set `ESP32_IP` to the current DHCP address and check that the read-only status
identifies this controller and reports idle before updating. Leave the
partition layout intact for routine OTA.

```sh
cd ~/no_signal/android
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lint
adb install -r app/build/outputs/apk/debug/OVERTHINKER.apk
adb shell am start -n com.overthinker.bot/.OverthinkerActivity
```
