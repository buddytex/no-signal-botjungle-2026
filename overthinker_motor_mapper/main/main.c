#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdbool.h>
#include <stdint.h>
#include <inttypes.h>

#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/semphr.h"

#include "esp_err.h"
#include "esp_random.h"
#include "esp_mac.h"
#include "psa/crypto.h"
#include "esp_system.h"
#include "bench_protocol.h"
#if __has_include("robot_control_config.h")
#include "robot_control_config.h"
#endif
#include "esp_event.h"
#include "esp_log.h"
#include "esp_netif.h"
#include "esp_timer.h"
#include "esp_wifi.h"
#include "esp_http_server.h"
#include "esp_ota_ops.h"
#include "esp_partition.h"
#include "nvs_flash.h"
#include "wifi_config.h"
#include "driver/gpio.h"
#include "driver/ledc.h"
#include "esp_rom_sys.h"
#include "wall_demo.h"

/* -------------------------------------------------------------------------- */
/* USER CONFIGURATION                                                         */
/* -------------------------------------------------------------------------- */

/* Hotspot credentials and OTA token are kept in main/wifi_config.h. */

#ifndef ROBOT_CONTROL_TOKEN
#define ROBOT_CONTROL_TOKEN ""
#endif

#define MOTOR_COUNT                4
#define PWM_FREQUENCY_HZ           50
#define PWM_PERIOD_US              20000
#define PWM_RESOLUTION             LEDC_TIMER_14_BIT
#define PWM_MAX_DUTY               ((1U << 14) - 1U)
#define DEFAULT_NEUTRAL_US         1500

/* Movement control starts gently. Increase only after verifying directions. */
#define DEFAULT_DRIVE_OFFSET_US    70
#define MIN_DRIVE_OFFSET_US        50
#define MAX_DRIVE_OFFSET_US        180

/* Individual mapping test parameters. */
#define DEFAULT_TEST_OFFSET_US     100
#define MIN_TEST_OFFSET_US         50
#define MAX_TEST_OFFSET_US         250
#define DEFAULT_TEST_MS            800
#define MIN_TEST_MS                100
#define MAX_TEST_MS                1500

/* A held movement command must be refreshed by the browser. */
#define DRIVE_WATCHDOG_MS           350
#define CONTROL_TASK_PERIOD_MS      10

/* Hardware and chassis checks are deliberately not assumed by this firmware. */
#ifndef REAR_APPROACH_ELECTRICAL_INTERFACE_VERIFIED
#define REAR_APPROACH_ELECTRICAL_INTERFACE_VERIFIED 0
#endif
#ifndef WALL_DEMO_CALIBRATED
#define WALL_DEMO_CALIBRATED 0
#endif
#define WALL_ENABLED (WALL_DEMO_CALIBRATED && REAR_APPROACH_ELECTRICAL_INTERFACE_VERIFIED)
#ifndef WALL_REVERSE_OFFSET_US
#define WALL_REVERSE_OFFSET_US 50
#endif
#ifndef WALL_TURN_OFFSET_US
#define WALL_TURN_OFFSET_US 50
#endif
_Static_assert(WALL_REVERSE_OFFSET_US >= 30 && WALL_REVERSE_OFFSET_US <= 75 &&
               WALL_TURN_OFFSET_US >= 30 && WALL_TURN_OFFSET_US <= 75, "Invalid wall PWM limits");

/*
 * Physical wheel order:
 *   M1 = Front Left  (GPIO17)
 *   M2 = Front Right (GPIO16)
 *   M3 = Rear Left   (GPIO19)
 *   M4 = Rear Right  (GPIO21)
 *
 * You observed M2 and M4 turning opposite to M1 and M3 for the same PWM
 * direction. These inversions make a positive logical command mean the same
 * physical rolling direction at all four wheels.
 */
static const gpio_num_t motor_gpio[MOTOR_COUNT] = {
    GPIO_NUM_17, GPIO_NUM_16, GPIO_NUM_19, GPIO_NUM_21
};

static const char *motor_position[MOTOR_COUNT] = {
    "Front Left", "Front Right", "Rear Left", "Rear Right"
};

static const bool motor_invert[MOTOR_COUNT] = {
    false,  /* M1 Front Left  */
    true,   /* M2 Front Right */
    false,  /* M3 Rear Left   */
    true    /* M4 Rear Right  */
};

static const int motor_neutral_us[MOTOR_COUNT] = {
    DEFAULT_NEUTRAL_US,
    DEFAULT_NEUTRAL_US,
    DEFAULT_NEUTRAL_US,
    DEFAULT_NEUTRAL_US
};

static const ledc_channel_t motor_channel[MOTOR_COUNT] = {
    LEDC_CHANNEL_0,
    LEDC_CHANNEL_1,
    LEDC_CHANNEL_2,
    LEDC_CHANNEL_3
};

/*
 * STRAFE CONFIGURATION
 * --------------------
 * The default is the common mecanum-X roller arrangement viewed from above.
 * For this arrangement, a logical strafe-right command uses:
 *   FL +, FR -, RL -, RR +
 *
 * This is NOT guaranteed for every four-omni-wheel layout. If the wheels do
 * not form an X roller pattern, change these four signs after identifying
 * the actual roller arrangement. Forward/reverse and yaw rotation do not
 * depend on this strafe pattern.
 */
static const int strafe_right_sign[MOTOR_COUNT] = {
    +1,  /* M1 Front Left  */
    -1,  /* M2 Front Right */
    -1,  /* M3 Rear Left   */
    +1   /* M4 Rear Right  */
};

/* Logical positive rotation is CLOCKWISE when viewed from above. */
static const int rotate_cw_sign[MOTOR_COUNT] = {
    +1, -1, +1, -1
};

#define TAG "OT_MOTOR_MAP"
#define FIRMWARE_VERSION "bench-v5"
#define REAR_SERIAL_INTERVAL_MS 1000

/* -------------------------------------------------------------------------- */
/* RUNTIME STATE                                                              */
/* -------------------------------------------------------------------------- */

typedef enum {
    CONTROL_IDLE = 0,
    CONTROL_INDIVIDUAL,
    CONTROL_DRIVE,
    CONTROL_BENCH
} control_mode_t;

static SemaphoreHandle_t motor_mutex;
static httpd_handle_t web_server = NULL;

static control_mode_t control_mode = CONTROL_IDLE;

/* Individual motor test state. */
static int active_motor_index = -1;
static int active_direction = 0;
static int active_test_offset_us = DEFAULT_TEST_OFFSET_US;
static int64_t test_deadline_us = 0;

/* Coordinated drive state. */
static int drive_command[MOTOR_COUNT] = {0, 0, 0, 0}; /* -1000..+1000 */
static int drive_offset_us = DEFAULT_DRIVE_OFFSET_US;
static int64_t last_drive_refresh_us = 0;
static char active_drive_name[20] = "STOP";

static uint32_t completed_tests = 0;
static uint32_t watchdog_stops = 0;
static bool ota_in_progress = false;

static uint32_t bench_sequence;
static uint32_t bench_boot;
static char bench_device_id[13];
static int64_t bench_started_ms, bench_finished_ms;
static uint32_t active_sequence;
static uint32_t heartbeat_sequence;
static char bench_request_id[40];
static const char *bench_result = "IDLE";
static const char *bench_stop_result = "NONE";
static const char *bench_pattern = "NONE";
static const char *bench_action = "STOP";
static bench_limits_t bench_limits;
static int bench_mix[MOTOR_COUNT];
static unsigned bench_phase;
static uint64_t bench_completed_cycles;
static int bench_lease_duration_ms;
static int64_t bench_phase_start_ms, bench_phase_end_ms, bench_end_ms, bench_lease_ms;
static bool bench_motors_neutral = true;
static bool pwm_fault = false;
static bool pwm_neutral_confirmed = false;
static portMUX_TYPE rear_sensor_mux = portMUX_INITIALIZER_UNLOCKED;
static rear_sensor_state_t rear_sensor = {
    .distance_cm = -1,
    .last_valid_ms = -1,
    .last_attempt_ms = -1,
    .latest_cm = -1,
    .valid = false,
    .error = REAR_SENSOR_NOT_CONFIGURED
};
static bool rear_sensor_configured = false;
static wall_demo_t wall_demo;
static wall_heading_t wall_heading;

static bool control_authorized(httpd_req_t *req);


/* -------------------------------------------------------------------------- */
/* PWM HELPERS                                                                */
/* -------------------------------------------------------------------------- */

static uint32_t pulse_us_to_duty(int pulse_us)
{
    if (pulse_us < 500) pulse_us = 500;
    if (pulse_us > 2500) pulse_us = 2500;

    return (uint32_t)(((uint64_t)pulse_us * PWM_MAX_DUTY) / PWM_PERIOD_US);
}

static void write_motor_pulse(int index, int pulse_us)
{
    if (index < 0 || index >= MOTOR_COUNT) return;

    if (ledc_set_duty(LEDC_LOW_SPEED_MODE, motor_channel[index], pulse_us_to_duty(pulse_us)) != ESP_OK ||
        ledc_update_duty(LEDC_LOW_SPEED_MODE, motor_channel[index]) != ESP_OK) {
        pwm_fault = true;
        pwm_neutral_confirmed = false;
    }
}

static void stop_all_motors_locked(void)
{
    bool previous_fault = pwm_fault;
    pwm_fault = false;
    for (int i = 0; i < MOTOR_COUNT; ++i) {
        write_motor_pulse(i, motor_neutral_us[i]);
    }
    pwm_neutral_confirmed = !pwm_fault;
    pwm_fault = pwm_fault || previous_fault;
}

static void normalize_wheel_commands(int command[MOTOR_COUNT])
{
    int largest = 0;
    for (int i = 0; i < MOTOR_COUNT; ++i) {
        int magnitude = abs(command[i]);
        if (magnitude > largest) largest = magnitude;
    }

    if (largest > 1000) {
        for (int i = 0; i < MOTOR_COUNT; ++i) {
            command[i] = (command[i] * 1000) / largest;
        }
    }
}

static void apply_drive_outputs_locked(void)
{
    for (int i = 0; i < MOTOR_COUNT; ++i) {
        int logical = drive_command[i];
        if (motor_invert[i]) logical = -logical;

        int offset = (abs(logical) * drive_offset_us) / 1000;
        int pulse = motor_neutral_us[i] + ((logical >= 0) ? offset : -offset);
        write_motor_pulse(i, pulse);
    }
}

static void finish_bench_locked(const char *result)
{
    if (control_mode == CONTROL_BENCH) {
        if (!strcmp(bench_action, "WALL_DEMO") && !wall_terminal(wall_demo.phase)) {
            wall_abort(&wall_demo, result, esp_timer_get_time() / 1000);
        }
        bench_result = result;
        bench_finished_ms = esp_timer_get_time() / 1000;
        if (bench_end_ms && bench_finished_ms > bench_end_ms) bench_finished_ms = bench_end_ms;
        control_mode = CONTROL_IDLE;
    }
    bench_motors_neutral = true;
    memset(drive_command, 0, sizeof(drive_command));
    stop_all_motors_locked();
}

static bool build_motion_command(const char *name, int out[MOTOR_COUNT]);

static rear_sensor_state_t rear_snapshot(void)
{
    portENTER_CRITICAL(&rear_sensor_mux);
    rear_sensor_state_t sample = rear_sensor;
    portEXIT_CRITICAL(&rear_sensor_mux);
    return sample;
}

static void update_wall_locked(void)
{
    rear_sensor_state_t sample = rear_snapshot();
    int64_t now_us = esp_timer_get_time();
    int64_t now_ms = now_us / 1000;
    wall_demo_t next = wall_demo;
    wall_step(&next, &sample, wall_heading, now_ms, pwm_neutral_confirmed);
    bool reverse = next.phase == W_REVERSE;
    if (!reverse && !wall_turning(next.phase)) {
        stop_all_motors_locked();
        bench_motors_neutral = pwm_neutral_confirmed;
        if (!pwm_neutral_confirmed || pwm_fault) {
            finish_bench_locked("PWM_FAULT");
            return;
        }
        wall_demo = next;
        if (wall_terminal(next.phase)) {
            const char *result = next.phase == W_COMPLETE ? "COMPLETED" : next.stop_reason;
            finish_bench_locked(result);
        }
        return;
    }

    bool clockwise = wall_turn_direction(next.phase) > 0;
    build_motion_command(reverse ? "reverse" : clockwise ? "cw" : "ccw", drive_command);
    int scale = bench_ramp(now_ms - next.entered_ms, 100);
    if (!reverse) {
        int remaining_mdeg = (next.phase == W_TURN_180 ? WALL_FIRST_TARGET_MDEG :
            WALL_SECOND_LIMIT_MDEG - WALL_SWEEP_BRAKE_MDEG) - next.progress_mdeg;
        if (remaining_mdeg < 25000) scale = scale * (500 + remaining_mdeg / 50) / 1000;
    }
    for (int i = 0; i < MOTOR_COUNT; ++i) drive_command[i] = drive_command[i] * scale / 1000;
    drive_offset_us = reverse ? WALL_REVERSE_OFFSET_US : WALL_TURN_OFFSET_US;
    if (reverse && rear_sensor_fresh(&sample, now_ms) && sample.latest_cm <= WALL_CLEAR_CM)
        drive_offset_us = drive_offset_us * 3 / 4;
    bench_motors_neutral = drive_offset_us * scale < 1000;
    // Track when this specific sweep first produced non-neutral PWM.
    if (next.phase == W_SEARCH_125 && !bench_motors_neutral && !next.search_motion_started_us)
        next.search_motion_started_us = now_us;
    apply_drive_outputs_locked();
    pwm_neutral_confirmed = bench_motors_neutral && !pwm_fault;
    wall_demo = next;
}

static void update_bench_locked(int64_t now)
{
    bench_execution_t execution = bench_execution(now, bench_end_ms, bench_lease_ms);
    if (execution != BENCH_RUNNING) {
        if (execution == BENCH_WATCHDOG) watchdog_stops++;
        finish_bench_locked(execution == BENCH_WATCHDOG ? "WATCHDOG" : "COMPLETED");
        return;
    }
    if (!strcmp(bench_action, "WALL_DEMO")) {
        update_wall_locked();
        return;
    }
    bool shiver = bench_end_ms == 0;
    if (shiver && now >= bench_phase_end_ms) {
        bench_phase = (bench_phase + 1) % 4;
        if (bench_phase == 0) bench_completed_cycles++;
        bench_phase_start_ms = now;
        bench_phase_end_ms = now + (bench_phase % 2 ? bench_limits.neutral_ms : bench_limits.pulse_ms);
    }
    int64_t pulse_end = shiver ? bench_phase_end_ms : bench_end_ms;
    int direction = bench_phase_direction(bench_phase);
    int scale = direction ? bench_ramp(now - bench_phase_start_ms, pulse_end - now) : 0;
    for (int i = 0; i < MOTOR_COUNT; i++) drive_command[i] = bench_mix[i] * scale / 1000 * direction;
    bench_motors_neutral = scale == 0;
    apply_drive_outputs_locked();
}

static void init_motor_pwm(void)
{
    ledc_timer_config_t timer = {
        .speed_mode = LEDC_LOW_SPEED_MODE,
        .duty_resolution = PWM_RESOLUTION,
        .timer_num = LEDC_TIMER_0,
        .freq_hz = PWM_FREQUENCY_HZ,
        .clk_cfg = LEDC_AUTO_CLK
    };
    ESP_ERROR_CHECK(ledc_timer_config(&timer));

    for (int i = 0; i < MOTOR_COUNT; ++i) {
        ledc_channel_config_t channel = {
            .gpio_num = motor_gpio[i],
            .speed_mode = LEDC_LOW_SPEED_MODE,
            .channel = motor_channel[i],
            .intr_type = LEDC_INTR_DISABLE,
            .timer_sel = LEDC_TIMER_0,
            .duty = pulse_us_to_duty(motor_neutral_us[i]),
            .hpoint = 0
        };
        ESP_ERROR_CHECK(ledc_channel_config(&channel));
    }

    stop_all_motors_locked();
    ESP_LOGI(TAG, "PWM ready: %d Hz, neutral=%d us", PWM_FREQUENCY_HZ,
             DEFAULT_NEUTRAL_US);
    for (int i = 0; i < MOTOR_COUNT; ++i) {
        ESP_LOGI(TAG, "M%d GPIO%d: %s, invert=%s", i + 1, motor_gpio[i],
                 motor_position[i], motor_invert[i] ? "yes" : "no");
    }
}

/* The motor task is the only task that continuously updates PWM outputs. */
static void motor_control_task(void *arg)
{
    (void)arg;

    while (1) {
        if (xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(50)) == pdTRUE) {
            int64_t now_us = esp_timer_get_time();
            if (pwm_fault) {
                finish_bench_locked("PWM_FAULT");
                control_mode = CONTROL_IDLE;
            } else if (ota_in_progress) {
                control_mode = CONTROL_IDLE;
                active_motor_index = -1;
                memset(drive_command, 0, sizeof(drive_command));
                stop_all_motors_locked();
            } else if (control_mode == CONTROL_BENCH) {
                update_bench_locked(now_us / 1000);
            } else if (control_mode == CONTROL_INDIVIDUAL) {
                if (now_us >= test_deadline_us) {
                    control_mode = CONTROL_IDLE;
                    active_motor_index = -1;
                    active_direction = 0;
                    stop_all_motors_locked();
                    completed_tests++;
                    ESP_LOGI(TAG, "Individual motor test complete; outputs neutral");
                } else {
                    stop_all_motors_locked();
                    int pulse = motor_neutral_us[active_motor_index]
                              + (active_direction * active_test_offset_us);
                    write_motor_pulse(active_motor_index, pulse);
                }
            } else if (control_mode == CONTROL_DRIVE) {
                int64_t watchdog_us = (int64_t)DRIVE_WATCHDOG_MS * 1000;
                if ((now_us - last_drive_refresh_us) > watchdog_us) {
                    control_mode = CONTROL_IDLE;
                    memset(drive_command, 0, sizeof(drive_command));
                    strlcpy(active_drive_name, "WATCHDOG STOP", sizeof(active_drive_name));
                    stop_all_motors_locked();
                    watchdog_stops++;
                    ESP_LOGW(TAG, "Drive watchdog expired; all outputs neutral");
                } else {
                    apply_drive_outputs_locked();
                }
            } else {
                stop_all_motors_locked();
            }

            xSemaphoreGive(motor_mutex);
        }

        vTaskDelay(pdMS_TO_TICKS(CONTROL_TASK_PERIOD_MS));
    }
}

static bool configure_rear_sensor(void)
{
    gpio_config_t echo_config = {
        .pin_bit_mask = 1ULL << REAR_ECHO_GPIO,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_DISABLE,
        .pull_down_en = GPIO_PULLDOWN_ENABLE,
        .intr_type = GPIO_INTR_DISABLE
    };
    gpio_config_t trigger_config = {
        .pin_bit_mask = 1ULL << REAR_TRIGGER_GPIO,
        .mode = GPIO_MODE_OUTPUT,
        .pull_up_en = GPIO_PULLUP_DISABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE
    };
    if (gpio_config(&echo_config) != ESP_OK || gpio_config(&trigger_config) != ESP_OK) {
        rear_sensor_fail(&rear_sensor, REAR_SENSOR_NOT_CONFIGURED);
        ESP_LOGE(TAG, "Rear ultrasonic GPIO configuration failed; wall approach remains disabled");
        return false;
    }
    gpio_set_level(REAR_TRIGGER_GPIO, 0);
    rear_sensor_configured = true;
    ESP_LOGW(TAG, "Rear ultrasonic software configured on echo GPIO%d and trigger GPIO%d; electrical interface is unverified",
             REAR_ECHO_GPIO, REAR_TRIGGER_GPIO);
    return true;
}

static bool wait_for_echo_level(int level, int64_t deadline_us)
{
    while (gpio_get_level(REAR_ECHO_GPIO) != level) {
        if (esp_timer_get_time() >= deadline_us) return false;
    }
    return true;
}

static void rear_sensor_record_fault(rear_sensor_error_t error, int64_t trigger_us)
{
    portENTER_CRITICAL(&rear_sensor_mux);
    rear_sensor_fail(&rear_sensor, error);
    rear_sensor.last_attempt_ms = esp_timer_get_time() / 1000;
    rear_sensor.trigger_started_us = trigger_us;
    portEXIT_CRITICAL(&rear_sensor_mux);
}

static void rear_sensor_sample_once(void)
{
    if (gpio_get_level(REAR_ECHO_GPIO) != 0) {
        rear_sensor_record_fault(REAR_SENSOR_ECHO_STUCK_HIGH, 0);
        return;
    }
    gpio_set_level(REAR_TRIGGER_GPIO, 0);
    esp_rom_delay_us(2);
    int64_t trigger_us = esp_timer_get_time();
    gpio_set_level(REAR_TRIGGER_GPIO, 1);
    esp_rom_delay_us(10);
    gpio_set_level(REAR_TRIGGER_GPIO, 0);

    if (!wait_for_echo_level(1, trigger_us + REAR_SENSOR_RISE_TIMEOUT_US)) {
        rear_sensor_record_fault(REAR_SENSOR_ECHO_TIMEOUT, trigger_us);
        return;
    }
    int64_t pulse_start_us = esp_timer_get_time();
    if (!wait_for_echo_level(0, pulse_start_us + REAR_SENSOR_ECHO_TIMEOUT_US)) {
        rear_sensor_record_fault(REAR_SENSOR_ECHO_STUCK_HIGH, trigger_us);
        return;
    }
    int pulse_us = (int)(esp_timer_get_time() - pulse_start_us);
    portENTER_CRITICAL(&rear_sensor_mux);
    rear_sensor.trigger_started_us = trigger_us;
    rear_sensor_record_pulse(&rear_sensor, pulse_us, esp_timer_get_time() / 1000);
    portEXIT_CRITICAL(&rear_sensor_mux);
}

static void rear_sensor_task(void *arg)
{
    (void)arg;
    int64_t next_report_ms = 0;
    while (true) {
        rear_sensor_sample_once();
        int64_t now_ms = esp_timer_get_time() / 1000;
        if (now_ms >= next_report_ms) {
            next_report_ms = now_ms + REAR_SERIAL_INTERVAL_MS;
            rear_sensor_state_t sample = rear_snapshot();
            if (rear_sensor_fresh(&sample, now_ms)) {
                ESP_LOGI("REAR_SONAR", "valid=yes raw_cm=%d median_cm=%d wall=%s threshold_cm=%d",
                         sample.latest_cm, sample.distance_cm,
                         sample.latest_cm <= REAR_WALL_THRESHOLD_CM ? "yes" : "no",
                         REAR_WALL_THRESHOLD_CM);
            } else {
                int64_t age_ms = sample.last_attempt_ms < 0 ? -1 : now_ms - sample.last_attempt_ms;
                const char *reason = age_ms > REAR_SENSOR_MAX_AGE_MS ? "STALE_READING" :
                    rear_sensor_error_name(sample.error);
                ESP_LOGI("REAR_SONAR", "valid=no distance_cm=unavailable status=%s sample_age_ms=%" PRId64,
                         reason, age_ms);
            }
        }
        vTaskDelay(pdMS_TO_TICKS(REAR_SENSOR_SAMPLE_INTERVAL_MS));
    }
}

/* -------------------------------------------------------------------------- */
/* WI-FI STATION MODE — JOIN USER HOTSPOT                                    */
/* -------------------------------------------------------------------------- */

static int wifi_retry_count = 0;

static void wifi_event_handler(void *arg,
                               esp_event_base_t event_base,
                               int32_t event_id,
                               void *event_data)
{
    (void)arg;

    if (event_base == WIFI_EVENT && event_id == WIFI_EVENT_STA_START) {
        ESP_LOGI(TAG, "Wi-Fi station started; connecting to hotspot '%s'", WIFI_SSID);
        ESP_ERROR_CHECK(esp_wifi_connect());
    } else if (event_base == WIFI_EVENT && event_id == WIFI_EVENT_STA_DISCONNECTED) {
        wifi_retry_count++;
        ESP_LOGW(TAG, "Hotspot disconnected; reconnect attempt %d", wifi_retry_count);
        esp_err_t err = esp_wifi_connect();
        if (err != ESP_OK) {
            ESP_LOGW(TAG, "Reconnect request failed: %s", esp_err_to_name(err));
        }
    } else if (event_base == IP_EVENT && event_id == IP_EVENT_STA_GOT_IP) {
        const ip_event_got_ip_t *event = (const ip_event_got_ip_t *)event_data;
        wifi_retry_count = 0;
        ESP_LOGI(TAG, "Connected to hotspot '%s'", WIFI_SSID);
        ESP_LOGI(TAG, "OVERTHINKER IP address: " IPSTR, IP2STR(&event->ip_info.ip));
        ESP_LOGI(TAG, "Drive page: http://" IPSTR "/", IP2STR(&event->ip_info.ip));
        ESP_LOGI(TAG, "OTA page:   http://" IPSTR "/ota", IP2STR(&event->ip_info.ip));
    }
}

static void wifi_init_sta(void)
{
    ESP_ERROR_CHECK(esp_netif_init());
    ESP_ERROR_CHECK(esp_event_loop_create_default());
    esp_netif_create_default_wifi_sta();

    wifi_init_config_t init_config = WIFI_INIT_CONFIG_DEFAULT();
    ESP_ERROR_CHECK(esp_wifi_init(&init_config));
    ESP_ERROR_CHECK(esp_event_handler_register(WIFI_EVENT, ESP_EVENT_ANY_ID,
                                               &wifi_event_handler, NULL));
    ESP_ERROR_CHECK(esp_event_handler_register(IP_EVENT, IP_EVENT_STA_GOT_IP,
                                               &wifi_event_handler, NULL));

    wifi_config_t sta_config = {0};
    strlcpy((char *)sta_config.sta.ssid, WIFI_SSID, sizeof(sta_config.sta.ssid));
    strlcpy((char *)sta_config.sta.password, WIFI_PASSWORD,
            sizeof(sta_config.sta.password));
    sta_config.sta.threshold.authmode = WIFI_AUTH_WPA2_PSK;
    sta_config.sta.pmf_cfg.capable = true;
    sta_config.sta.pmf_cfg.required = false;

    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_STA));
    ESP_ERROR_CHECK(esp_wifi_set_config(WIFI_IF_STA, &sta_config));
    ESP_ERROR_CHECK(esp_wifi_set_ps(WIFI_PS_NONE));
    ESP_ERROR_CHECK(esp_wifi_start());

    ESP_LOGI(TAG, "Configured to join Wi-Fi hotspot '%s'", WIFI_SSID);
    ESP_LOGI(TAG, "Waiting for DHCP address; Wi-Fi password is not printed");
}

/* -------------------------------------------------------------------------- */
/* HTTP HELPERS                                                               */
/* -------------------------------------------------------------------------- */

static esp_err_t send_text(httpd_req_t *req, const char *text, const char *type)
{
    httpd_resp_set_type(req, type);
    httpd_resp_set_hdr(req, "Cache-Control", "no-store");
    return httpd_resp_sendstr(req, text);
}

static bool get_query_value(httpd_req_t *req,
                            const char *key,
                            char *out,
                            size_t out_size)
{
    char query[192] = {0};
    if (httpd_req_get_url_query_str(req, query, sizeof(query)) != ESP_OK) {
        return false;
    }
    return httpd_query_key_value(query, key, out, out_size) == ESP_OK;
}

static bool get_query_int(httpd_req_t *req,
                          const char *key,
                          int default_value,
                          int *out)
{
    char value[24] = {0};
    if (!get_query_value(req, key, value, sizeof(value))) {
        *out = default_value;
        return true;
    }

    char *end = NULL;
    long parsed = strtol(value, &end, 10);
    if (end == value || *end != '\0' || parsed < -100000 || parsed > 100000) {
        return false;
    }

    *out = (int)parsed;
    return true;
}

/* -------------------------------------------------------------------------- */
/* MOTION MIXER                                                               */
/* -------------------------------------------------------------------------- */

static bool build_motion_command(const char *name, int out[MOTOR_COUNT])
{
    int forward = 0;
    int strafe_right = 0;
    int rotate_cw = 0;

    if (strcmp(name, "forward") == 0) {
        forward = 1000;
    } else if (strcmp(name, "reverse") == 0) {
        forward = -1000;
    } else if (strcmp(name, "right") == 0 || strcmp(name, "strafe_right") == 0) {
        strafe_right = 1000;
    } else if (strcmp(name, "left") == 0 || strcmp(name, "strafe_left") == 0) {
        strafe_right = -1000;
    } else if (strcmp(name, "cw") == 0 || strcmp(name, "rotate_cw") == 0) {
        rotate_cw = 1000;
    } else if (strcmp(name, "ccw") == 0 || strcmp(name, "rotate_ccw") == 0) {
        rotate_cw = -1000;
    } else if (strcmp(name, "forward_left") == 0) {
        forward = 1000;
        strafe_right = -1000;
    } else if (strcmp(name, "forward_right") == 0) {
        forward = 1000;
        strafe_right = 1000;
    } else if (strcmp(name, "reverse_left") == 0) {
        forward = -1000;
        strafe_right = -1000;
    } else if (strcmp(name, "reverse_right") == 0) {
        forward = -1000;
        strafe_right = 1000;
    } else {
        return false;
    }

    for (int i = 0; i < MOTOR_COUNT; ++i) {
        out[i] = forward
               + (strafe_right * strafe_right_sign[i])
               + (rotate_cw * rotate_cw_sign[i]);
    }

    normalize_wheel_commands(out);
    return true;
}

/* -------------------------------------------------------------------------- */
/* WEB PAGE                                                                   */
/* -------------------------------------------------------------------------- */

static const char INDEX_HTML[] =
"<!doctype html><html lang='en'><head><meta charset='utf-8'>"
"<meta name='viewport' content='width=device-width,initial-scale=1'>"
"<title>OVERTHINKER Drive Test</title><style>"
"*{box-sizing:border-box}body{font-family:system-ui,Arial;margin:0;background:#10151d;color:#edf2f7;padding:16px}"
"main{max-width:760px;margin:auto}h1{margin:4px 0}p{color:#b7c2d0;line-height:1.4}"
".panel,.card{background:#1b2532;border:1px solid #344255;border-radius:12px;padding:14px;margin:12px 0}"
".grid{display:grid;grid-template-columns:repeat(3,1fr);gap:8px}.grid button{min-height:58px}"
"button{border:0;border-radius:9px;padding:12px 9px;font-size:15px;font-weight:700;cursor:pointer;touch-action:none;user-select:none}"
".move{background:#426f9e;color:white}.rotate{background:#8765ad;color:white}.diag{background:#526273;color:white}"
".stop{background:#dc4e58;color:white;width:100%;font-size:20px;min-height:58px;margin-top:12px}"
".muted{font-size:13px;color:#aab6c5}.status{white-space:pre-wrap;overflow-wrap:anywhere}"
"input{width:100%;accent-color:#75b8ea}.row{display:flex;justify-content:space-between;gap:12px}"
".small{font-size:13px}.motorgrid{display:grid;grid-template-columns:repeat(2,1fr);gap:8px}"
".motor{background:#304050;border:1px solid #526176;color:#fff}.warn{color:#ffd28a}code{color:#9dd5ff}"
"</style></head><body><main>"
"<h1>OVERTHINKER / DRIVE TEST</h1>"
"<p>Hold a movement button to run. Release it to stop. If the browser or Wi-Fi connection stops refreshing the command, the ESP32 watchdog returns all outputs to neutral.</p>"
"<div class='panel'><div class='row'><b>Drive output</b><b><span id='speedVal'>70</span> us</b></div>"
"<input id='speed' type='range' min='50' max='180' value='70' step='5'>"
"<p class='muted'>This controls the pulse offset from neutral (1500 us). Start low. Do not increase speed until wheel directions are verified.</p></div>"
"<div class='panel'><b>Translation</b><div class='grid' style='margin-top:10px'>"
"<span></span><button class='move' data-cmd='forward'>FORWARD</button><span></span>"
"<button class='move' data-cmd='left'>STRAFE LEFT</button><button class='stop' onclick='stopDrive()'>STOP</button><button class='move' data-cmd='right'>STRAFE RIGHT</button>"
"<span></span><button class='move' data-cmd='reverse'>REVERSE</button><span></span></div></div>"
"<div class='panel'><b>Rotation</b><div class='grid' style='margin-top:10px'>"
"<button class='rotate' data-cmd='ccw'>↶ ANTICLOCKWISE</button><span></span><button class='rotate' data-cmd='cw'>CLOCKWISE ↷</button></div></div>"
"<div class='panel'><b>Diagonal movement</b><div class='grid' style='margin-top:10px'>"
"<button class='diag' data-cmd='forward_left'>FORWARD LEFT</button><button class='diag' data-cmd='forward_right'>FORWARD RIGHT</button>"
"<button class='diag' data-cmd='reverse_left'>REVERSE LEFT</button><button class='diag' data-cmd='reverse_right'>REVERSE RIGHT</button></div></div>"
"<div class='panel'><b>Individual motor test (mapping)</b><p class='muted'>These remain timed tests and override coordinated movement. Use only with the chassis raised.</p>"
"<div class='motorgrid'>"
"<button class='motor' onclick=\"testMotor(1,'plus')\">M1 FL · SIGNAL +</button><button class='motor' onclick=\"testMotor(1,'minus')\">M1 FL · SIGNAL −</button>"
"<button class='motor' onclick=\"testMotor(2,'plus')\">M2 FR · SIGNAL +</button><button class='motor' onclick=\"testMotor(2,'minus')\">M2 FR · SIGNAL −</button>"
"<button class='motor' onclick=\"testMotor(3,'plus')\">M3 RL · SIGNAL +</button><button class='motor' onclick=\"testMotor(3,'minus')\">M3 RL · SIGNAL −</button>"
"<button class='motor' onclick=\"testMotor(4,'plus')\">M4 RR · SIGNAL +</button><button class='motor' onclick=\"testMotor(4,'minus')\">M4 RR · SIGNAL −</button>"
"</div><p class='muted'>Individual test duration: 800 ms. Offset: 100 us.</p></div>"
"<div class='panel'><button class='stop' onclick='stopDrive()'>EMERGENCY SOFTWARE STOP</button></div>"
"<div class='panel'><b>Controller status</b><p id='status' class='status'>Connecting...</p><button class='motor' onclick='refreshStatus()'>REFRESH STATUS</button></div>"
"<div class='panel'><b>Firmware maintenance</b><p class='muted'>Upload a compiled firmware image over Wi-Fi.</p><a href='/ota' style='color:#9dd5ff;font-weight:700'>OPEN OTA UPDATE PAGE →</a></div>"
"<div class='panel'><b>Important configuration</b><p class='muted'>Motor order: M1 Front Left, M2 Front Right, M3 Rear Left, M4 Rear Right. M2 and M4 are inverted in firmware. The current strafe mix is the common mecanum-X pattern (+, −, −, +), and must be changed if your wheel roller layout is different.</p>"
"<p class='muted warn'>Software STOP sends neutral PWM. Keep a physical motor-power cutoff within reach. This page is not a safety-rated controller.</p></div>"
"</main><script>"
"let robotToken='';function controlHeaders(){if(!robotToken)robotToken=prompt('Robot control token')||'';return {'X-Robot-Token':robotToken};}"
"let activeCmd=null,keepAlive=null,requestBusy=false,stopPending=false,stopInFlight=false,stopWaiters=[];"
"const speed=document.getElementById('speed');const speedVal=document.getElementById('speedVal');"
"speed.addEventListener('input',()=>{speedVal.textContent=speed.value;if(activeCmd)sendDrive(activeCmd);});"
"function sendDrive(cmd){if(requestBusy||stopPending)return;requestBusy=true;const ctl=new AbortController();const timer=setTimeout(()=>ctl.abort(),220);fetch(`/api/drive?cmd=${encodeURIComponent(cmd)}&speed=${speed.value}`,{method:'POST',headers:controlHeaders(),cache:'no-store',signal:ctl.signal}).catch(()=>{}).finally(()=>{clearTimeout(timer);requestBusy=false;if(stopPending){stopPending=false;sendStopRequest();}});}"
"async function api(path){try{const r=await fetch(path,{cache:'no-store',...(path.startsWith('/api/test?')?{method:'POST',headers:controlHeaders()}:{})});return await r.text();}catch(e){return 'Request failed: '+e;}}"
"function sendStopRequest(){if(requestBusy){stopPending=true;return;}requestBusy=true;stopInFlight=true;const ctl=new AbortController();const timer=setTimeout(()=>ctl.abort(),220);fetch('/api/stop',{method:'POST',headers:controlHeaders(),cache:'no-store',signal:ctl.signal}).then(r=>r.text()).then(t=>{document.getElementById('status').textContent=t;}).catch(()=>{}).finally(()=>{clearTimeout(timer);requestBusy=false;stopInFlight=false;refreshStatus();const waiters=stopWaiters;stopWaiters=[];waiters.forEach(resolve=>resolve());if(stopPending){stopPending=false;sendStopRequest();}});}"
"function startDrive(cmd){if(activeCmd===cmd)return;if(activeCmd)stopDrive();activeCmd=cmd;sendDrive(cmd);keepAlive=setInterval(()=>{if(activeCmd)sendDrive(activeCmd);},120);}"
"function stopDrive(){activeCmd=null;if(keepAlive){clearInterval(keepAlive);keepAlive=null;}const done=new Promise(resolve=>stopWaiters.push(resolve));if(stopInFlight)return done;if(requestBusy)stopPending=true;else sendStopRequest();return done;}"
"document.querySelectorAll('[data-cmd]').forEach(b=>{b.addEventListener('pointerdown',e=>{e.preventDefault();try{b.setPointerCapture(e.pointerId);}catch(_){ }startDrive(b.dataset.cmd);});b.addEventListener('contextmenu',e=>e.preventDefault());});"
"window.addEventListener('pointerup',()=>{if(activeCmd)stopDrive();});window.addEventListener('pointercancel',()=>{if(activeCmd)stopDrive();});window.addEventListener('blur',()=>{if(activeCmd)stopDrive();});"
"document.addEventListener('visibilitychange',()=>{if(document.hidden&&activeCmd)stopDrive();});"
"async function testMotor(m,dir){await stopDrive();const t=await api(`/api/test?m=${m}&dir=${dir}&offset=100&ms=800`);document.getElementById('status').textContent=t;refreshStatus();}"
"async function refreshStatus(){const t=await api('/api/status');try{document.getElementById('status').textContent=JSON.stringify(JSON.parse(t),null,2);}catch(e){document.getElementById('status').textContent=t;}}"
"refreshStatus();setInterval(refreshStatus,1500);"
"window.addEventListener('keydown',e=>{if(e.key==='Escape')stopDrive();});"
"</script></body></html>";

static esp_err_t index_handler(httpd_req_t *req)
{
    return send_text(req, INDEX_HTML, "text/html; charset=utf-8");
}

/* -------------------------------------------------------------------------- */
/* HTTP API                                                                   */
/* -------------------------------------------------------------------------- */

static esp_err_t drive_handler(httpd_req_t *req)
{
    if (!control_authorized(req)) {
        httpd_resp_set_status(req, "401 Unauthorized");
        return send_text(req, "Robot control token required", "text/plain");
    }
    char command_name[24] = {0};
    int requested_speed = DEFAULT_DRIVE_OFFSET_US;
    int command[MOTOR_COUNT] = {0, 0, 0, 0};

    if (!get_query_value(req, "cmd", command_name, sizeof(command_name))) {
        return send_text(req, "Missing cmd. See /api/status for current state.", "text/plain");
    }
    if (!build_motion_command(command_name, command)) {
        return send_text(req,
            "Unknown cmd. Use forward,reverse,left,right,cw,ccw,forward_left,forward_right,reverse_left,reverse_right",
            "text/plain");
    }
    if (!get_query_int(req, "speed", DEFAULT_DRIVE_OFFSET_US, &requested_speed)) {
        return send_text(req, "speed must be an integer", "text/plain");
    }

    if (requested_speed < MIN_DRIVE_OFFSET_US) requested_speed = MIN_DRIVE_OFFSET_US;
    if (requested_speed > MAX_DRIVE_OFFSET_US) requested_speed = MAX_DRIVE_OFFSET_US;

    if (xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(100)) != pdTRUE) {
        return send_text(req, "Controller busy; retry", "text/plain");
    }
    if (ota_in_progress || pwm_fault || control_mode == CONTROL_BENCH) {
        xSemaphoreGive(motor_mutex);
        httpd_resp_set_status(req, "503 Service Unavailable");
        return send_text(req, "OTA update in progress; drive commands are locked", "text/plain");
    }

    memcpy(drive_command, command, sizeof(drive_command));
    drive_offset_us = requested_speed;
    last_drive_refresh_us = esp_timer_get_time();
    strlcpy(active_drive_name, command_name, sizeof(active_drive_name));
    control_mode = CONTROL_DRIVE;

    xSemaphoreGive(motor_mutex);

    char response[256];
    snprintf(response, sizeof(response),
        "{\"result\":\"DRIVE_ACTIVE\",\"cmd\":\"%s\",\"speed_offset_us\":%d,\"watchdog_ms\":%d,\"motor_inversion\":[false,true,false,true]}",
        command_name, requested_speed, DRIVE_WATCHDOG_MS);
    return send_text(req, response, "application/json");
}

static esp_err_t test_handler(httpd_req_t *req)
{
    if (!control_authorized(req)) {
        httpd_resp_set_status(req, "401 Unauthorized");
        return send_text(req, "Robot control token required", "text/plain");
    }
    int motor_number = 0;
    int offset_us = DEFAULT_TEST_OFFSET_US;
    int duration_ms = DEFAULT_TEST_MS;
    char direction[16] = {0};

    if (!get_query_int(req, "m", 0, &motor_number) ||
        !get_query_value(req, "dir", direction, sizeof(direction))) {
        return send_text(req,
            "Missing/invalid parameters. Use /api/test?m=1&dir=plus|minus",
            "text/plain");
    }

    if (motor_number < 1 || motor_number > MOTOR_COUNT) {
        return send_text(req, "Motor number must be 1..4", "text/plain");
    }
    if (strcmp(direction, "plus") != 0 && strcmp(direction, "minus") != 0) {
        return send_text(req, "dir must be plus or minus", "text/plain");
    }
    if (!get_query_int(req, "offset", DEFAULT_TEST_OFFSET_US, &offset_us) ||
        !get_query_int(req, "ms", DEFAULT_TEST_MS, &duration_ms)) {
        return send_text(req, "offset and ms must be integers", "text/plain");
    }

    if (offset_us < MIN_TEST_OFFSET_US) offset_us = MIN_TEST_OFFSET_US;
    if (offset_us > MAX_TEST_OFFSET_US) offset_us = MAX_TEST_OFFSET_US;
    if (duration_ms < MIN_TEST_MS) duration_ms = MIN_TEST_MS;
    if (duration_ms > MAX_TEST_MS) duration_ms = MAX_TEST_MS;

    if (xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(100)) != pdTRUE) {
        return send_text(req, "Controller busy; retry", "text/plain");
    }
    if (ota_in_progress || pwm_fault || control_mode == CONTROL_BENCH) {
        xSemaphoreGive(motor_mutex);
        httpd_resp_set_status(req, "503 Service Unavailable");
        return send_text(req, "OTA update in progress; motor tests are locked", "text/plain");
    }

    control_mode = CONTROL_INDIVIDUAL;
    active_motor_index = motor_number - 1;
    active_direction = (strcmp(direction, "plus") == 0) ? 1 : -1;
    active_test_offset_us = offset_us;
    test_deadline_us = esp_timer_get_time() + ((int64_t)duration_ms * 1000);

    xSemaphoreGive(motor_mutex);

    char response[256];
    snprintf(response, sizeof(response),
        "{\"result\":\"TEST_STARTED\",\"motor\":%d,\"position\":\"%s\",\"gpio\":%d,\"signal\":\"%s\",\"neutral_us\":%d,\"offset_us\":%d,\"duration_ms\":%d}",
        motor_number, motor_position[motor_number - 1], motor_gpio[motor_number - 1],
        direction, motor_neutral_us[motor_number - 1], offset_us, duration_ms);
    return send_text(req, response, "application/json");
}

static esp_err_t stop_handler(httpd_req_t *req)
{
    if (!control_authorized(req)) {
        httpd_resp_set_status(req, "401 Unauthorized");
        return send_text(req, "Robot control token required", "text/plain");
    }
    if (xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(100)) != pdTRUE) {
        return send_text(req, "Controller busy", "text/plain");
    }

    finish_bench_locked("STOPPED");
    bench_sequence++;
    bench_stop_result = pwm_neutral_confirmed ? "NEUTRAL" : "PWM_FAULT";
    control_mode = CONTROL_IDLE;
    active_motor_index = -1;
    active_direction = 0;
    memset(drive_command, 0, sizeof(drive_command));
    strlcpy(active_drive_name, "STOP", sizeof(active_drive_name));
    stop_all_motors_locked();

    bool confirmed = pwm_neutral_confirmed;
    xSemaphoreGive(motor_mutex);
    if (!confirmed) return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "PWM neutral failed");
    ESP_LOGW(TAG, "STOP requested; all four outputs set to neutral");
    return send_text(req, "STOPPED: all four outputs set to neutral", "text/plain");
}

static esp_err_t status_handler(httpd_req_t *req)
{
    control_mode_t mode;
    int motor_index;
    int direction;
    int test_offset;
    int drive_speed;
    int command_snapshot[MOTOR_COUNT];
    char drive_name[20];
    int64_t deadline;
    int64_t last_refresh;
    uint32_t test_count;
    uint32_t watchdog_count;

    if (xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(100)) != pdTRUE) {
        return send_text(req, "{\"error\":\"busy\"}", "application/json");
    }

    mode = control_mode;
    motor_index = active_motor_index;
    direction = active_direction;
    test_offset = active_test_offset_us;
    drive_speed = drive_offset_us;
    memcpy(command_snapshot, drive_command, sizeof(command_snapshot));
    strlcpy(drive_name, active_drive_name, sizeof(drive_name));
    deadline = test_deadline_us;
    last_refresh = last_drive_refresh_us;
    test_count = completed_tests;
    watchdog_count = watchdog_stops;

    xSemaphoreGive(motor_mutex);

    int remaining_ms = 0;
    if (mode == CONTROL_INDIVIDUAL) {
        int64_t remaining_us = deadline - esp_timer_get_time();
        if (remaining_us > 0) remaining_ms = (int)(remaining_us / 1000);
    }

    int watchdog_remaining_ms = 0;
    if (mode == CONTROL_DRIVE) {
        int64_t remaining_us = ((int64_t)DRIVE_WATCHDOG_MS * 1000)
                             - (esp_timer_get_time() - last_refresh);
        if (remaining_us > 0) watchdog_remaining_ms = (int)(remaining_us / 1000);
    }

    const char *mode_name = (mode == CONTROL_DRIVE) ? "DRIVE"
                          : (mode == CONTROL_INDIVIDUAL) ? "INDIVIDUAL_TEST"
                          : "IDLE";
    char response[1024];
    snprintf(response, sizeof(response),
        "{\"mode\":\"%s\",\"active_command\":\"%s\",\"speed_offset_us\":%d,\"watchdog_remaining_ms\":%d,\"individual_motor\":%d,\"individual_signal\":\"%s\",\"individual_remaining_ms\":%d,\"completed_tests\":%" PRIu32 ",\"watchdog_stops\":%" PRIu32 ",\"drive_mix_before_inversion\":[%d,%d,%d,%d],\"motors\":["
        "{\"m\":1,\"position\":\"Front Left\",\"gpio\":17,\"invert\":false},"
        "{\"m\":2,\"position\":\"Front Right\",\"gpio\":16,\"invert\":true},"
        "{\"m\":3,\"position\":\"Rear Left\",\"gpio\":19,\"invert\":false},"
        "{\"m\":4,\"position\":\"Rear Right\",\"gpio\":21,\"invert\":true}]}",
        mode_name, drive_name, drive_speed, watchdog_remaining_ms,
        (mode == CONTROL_INDIVIDUAL) ? motor_index + 1 : 0,
        (mode == CONTROL_INDIVIDUAL) ? (direction > 0 ? "PLUS" : "MINUS") : "NONE",
        remaining_ms, test_count, watchdog_count,
        command_snapshot[0], command_snapshot[1], command_snapshot[2], command_snapshot[3]);

    (void)test_offset;
    return send_text(req, response, "application/json");
}

/* -------------------------------------------------------------------------- */
/* AUTHENTICATED HTTP OTA                                                     */
/* -------------------------------------------------------------------------- */

static const char OTA_HTML[] =
"<!doctype html><html lang='en'><head><meta charset='utf-8'>"
"<meta name='viewport' content='width=device-width,initial-scale=1'>"
"<title>OVERTHINKER OTA</title><style>"
"body{font-family:system-ui,Arial;background:#10151d;color:#edf2f7;margin:0;padding:18px}"
"main{max-width:620px;margin:auto}.panel{background:#1b2532;border:1px solid #344255;border-radius:12px;padding:18px;margin:12px 0}"
"input,button{width:100%;padding:12px;margin:8px 0;border-radius:8px;box-sizing:border-box}"
"input{background:#0f1722;color:#fff;border:1px solid #536277}button{background:#3679ad;color:#fff;border:0;font-weight:700;font-size:16px}"
".muted{color:#afbdcc;font-size:14px;line-height:1.5}#status{white-space:pre-wrap;overflow-wrap:anywhere}</style></head><body><main>"
"<h1>OVERTHINKER OTA UPDATE</h1><div class='panel'>"
"<p class='muted'>Choose the firmware.bin file produced by PlatformIO. Enter the device OTA token. Do not disconnect power during the update.</p>"
"<label>OTA token</label><input id='token' type='password' autocomplete='off' placeholder='Enter OTA token'>"
"<label>Firmware image (.bin)</label><input id='firmware' type='file' accept='.bin,application/octet-stream'>"
"<button id='upload' onclick='uploadFirmware()'>UPLOAD FIRMWARE</button><p id='status'>Ready.</p></div>"
"<p class='muted'><a href='/' style='color:#9dd5ff'>Back to drive controls</a>. Motors are locked and held at neutral during upload.</p></main><script>"
"function uploadFirmware(){const token=document.getElementById('token').value;const file=document.getElementById('firmware').files[0];const status=document.getElementById('status');const button=document.getElementById('upload');"
"if(!token){status.textContent='Enter the OTA token.';return;}if(!file){status.textContent='Select a firmware .bin file.';return;}"
"if(!confirm('Upload firmware and restart OVERTHINKER? Ensure the robot is stationary and motor power is disconnected.'))return;"
"button.disabled=true;status.textContent='Uploading 0%...';const xhr=new XMLHttpRequest();xhr.open('POST','/api/ota');xhr.setRequestHeader('X-OTA-Token',token);xhr.setRequestHeader('Content-Type','application/octet-stream');"
"xhr.upload.onprogress=e=>{if(e.lengthComputable)status.textContent='Uploading '+Math.round(e.loaded/e.total*100)+'%...';};"
"xhr.onload=()=>{status.textContent=xhr.responseText||('HTTP '+xhr.status);button.disabled=false;};"
"xhr.onerror=()=>{status.textContent='Connection lost. Check serial logs and reconnect to the controller. The device may be restarting.';button.disabled=false;};"
"xhr.send(file);} </script></body></html>";

static void ota_unlock_motors(void)
{
    if (motor_mutex != NULL && xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(200)) == pdTRUE) {
        ota_in_progress = false;
        control_mode = CONTROL_IDLE;
        active_motor_index = -1;
        active_direction = 0;
        memset(drive_command, 0, sizeof(drive_command));
        strlcpy(active_drive_name, "OTA FAILED - STOP", sizeof(active_drive_name));
        stop_all_motors_locked();
        xSemaphoreGive(motor_mutex);
    }
}

static bool constant_time_token_equal(const char *provided, const char *expected)
{
    size_t provided_len = strlen(provided);
    size_t expected_len = strlen(expected);
    size_t max_len = (provided_len > expected_len) ? provided_len : expected_len;
    unsigned char diff = (unsigned char)(provided_len ^ expected_len);
    for (size_t i = 0; i < max_len; ++i) {
        unsigned char a = (i < provided_len) ? (unsigned char)provided[i] : 0;
        unsigned char b = (i < expected_len) ? (unsigned char)expected[i] : 0;
        diff |= (unsigned char)(a ^ b);
    }
    return diff == 0;
}

static bool control_authorized(httpd_req_t *req)
{
    char token[128];
    size_t expected = strlen(ROBOT_CONTROL_TOKEN);
    return expected >= 16 && expected < sizeof(token) &&
        httpd_req_get_hdr_value_str(req, "X-Robot-Token", token, sizeof(token)) == ESP_OK &&
        constant_time_token_equal(token, ROBOT_CONTROL_TOKEN);
}

static bool bench_signature(const char *message, char hex[65])
{
    unsigned char digest[32];
    const unsigned char *token = (const unsigned char *)ROBOT_CONTROL_TOKEN;
    size_t length = strlen(ROBOT_CONTROL_TOKEN), used = 0;
    if (length < 16 || length > 127) return false;
    psa_key_attributes_t attributes = PSA_KEY_ATTRIBUTES_INIT;
    psa_set_key_type(&attributes, PSA_KEY_TYPE_HMAC);
    psa_set_key_usage_flags(&attributes, PSA_KEY_USAGE_SIGN_MESSAGE);
    const psa_algorithm_t algorithm = PSA_ALG_HMAC(PSA_ALG_SHA_256);
    psa_set_key_algorithm(&attributes, algorithm);
    psa_key_id_t key;
    if (psa_import_key(&attributes, token, length, &key) != PSA_SUCCESS) return false;
    psa_status_t status = psa_mac_compute(key, algorithm, (const unsigned char *)message,
        strlen(message), digest, sizeof(digest), &used);
    psa_destroy_key(key);
    if (status != PSA_SUCCESS || used != sizeof(digest)) return false;
    for (unsigned i = 0; i < sizeof(digest); i++) snprintf(hex + 2 * i, 3, "%02x", digest[i]);
    return true;
}

static bool bench_authorize(httpd_req_t *req, const char *body, char nonce[33])
{
    if (!httpd_req_get_hdr_value_len(req, "X-Robot-Nonce")) {
        nonce[0] = 0;
        return control_authorized(req);
    }
    char supplied[65], device[13], expected[65], message[640];
    if (httpd_req_get_hdr_value_str(req, "X-Robot-Nonce", nonce, 33) != ESP_OK ||
        strspn(nonce, "0123456789abcdef") != 32 || strlen(nonce) != 32 ||
        httpd_req_get_hdr_value_str(req, "X-Robot-Proof", supplied, sizeof(supplied)) != ESP_OK ||
        httpd_req_get_hdr_value_str(req, "X-Robot-Device", device, sizeof(device)) != ESP_OK ||
        (strcmp(device, "-") && strcmp(device, bench_device_id)) ||
        (!strcmp(device, "-") && req->method != HTTP_GET)) return false;
    int written = snprintf(message, sizeof(message), "req\n%s\n%s\n%s\n%s", nonce, req->uri, device, body);
    return written >= 0 && written < sizeof(message) && bench_signature(message, expected) &&
        constant_time_token_equal(supplied, expected);
}

static const char *field(bench_field_t *fields, unsigned count, const char *key, bool quoted)
{
    for (unsigned i = 0; i < count; i++) {
        if (!strcmp(key, fields[i].key) && fields[i].quoted == quoted) return fields[i].value;
    }
    return "";
}

static int64_t number(bench_field_t *fields, unsigned count, const char *key)
{
    const char *s = field(fields, count, key, false);
    return *s && strlen(s) <= 15 && (*s != '0' || s[1] == 0) ? strtoll(s, NULL, 10) : -1;
}

static esp_err_t bench_snapshot(httpd_req_t *req, const char *id, bool accepted, const char *reason, const char *nonce)
{
    char response[1700];
    wifi_ap_record_t info;
    int rssi = esp_wifi_sta_get_ap_info(&info) == ESP_OK ? info.rssi : 0;
    rear_sensor_state_t rear = rear_snapshot();
    int64_t now_ms = esp_timer_get_time() / 1000;
    int64_t sensor_age_ms = rear_sensor_age_ms(&rear, now_ms);
    bool sensor_fresh = rear_sensor_fresh(&rear, now_ms);
    bool sensor_operational = rear_sensor_operational(&rear, now_ms);
    int64_t sensor_attempt_age_ms = rear.last_attempt_ms < 0 ? -1 : now_ms - rear.last_attempt_ms;
    const char *sensor_error = !rear_sensor_configured ? "NOT_CONFIGURED" :
        sensor_attempt_age_ms > REAR_SENSOR_MAX_AGE_MS ? "STALE_READING" : rear_sensor_error_name(rear.error);
    if (xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(40)) != pdTRUE) {
        return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "Motor controller busy");
    }
    bool active = control_mode == CONTROL_BENCH;
    bool wall_known = !strcmp(bench_action, "WALL_DEMO");
    bool wall_active = active && wall_known;
    const char *rotation_direction = wall_active && wall_tracking_heading(wall_demo.phase) ?
        (wall_turn_direction(wall_demo.phase) > 0 ? "ROTATE_CLOCKWISE" : "ROTATE_ANTICLOCKWISE") : "NONE";
    const char *wall_direction = !wall_active || bench_motors_neutral ? "NONE" :
        wall_demo.phase == W_REVERSE ? "BACKWARD" : rotation_direction;
    const char *auto_phase = wall_known ? wall_phase_names[wall_demo.phase] : "IDLE";
    const char *rear_clearance = !sensor_fresh ? sensor_operational ? "NO_RETURN" : "UNKNOWN" :
        rear.latest_cm < WALL_CRITICAL_CM ? "CRITICAL" : rear.latest_cm <= REAR_WALL_THRESHOLD_CM ?
        "WALL_DETECTED" : rear.latest_cm <= WALL_CLEAR_CM ? "APPROACHING" : "CLEAR";
    bool rear_start_ready = sensor_operational && (!sensor_fresh || rear.latest_cm > REAR_WALL_THRESHOLD_CM);
    const char *wall_ready_reason = !WALL_ENABLED ? "COMMISSIONING_REQUIRED" :
        !rear_sensor_configured ? "REAR_SENSOR_UNAVAILABLE" :
        !sensor_operational ? sensor_error : !rear_start_ready ? "REAR_TOO_CLOSE" : "READY";
    int64_t now = esp_timer_get_time() / 1000;
    int lease_remaining = active ? bench_lease_ms - now : 0;
    bool watchdog_armed =
        (active && bench_lease_ms > now) ||
        (control_mode == CONTROL_DRIVE &&
            (esp_timer_get_time() - last_drive_refresh_us) < (int64_t)DRIVE_WATCHDOG_MS * 1000);
    int64_t elapsed = *bench_request_id ? (active ? now : bench_finished_ms) - bench_started_ms : 0;
    snprintf(response, sizeof(response),
        "{\"version\":1,\"firmware\":\"" FIRMWARE_VERSION "\",\"device_id\":\"%s\",\"request_id\":\"%s\","
        "\"accepted\":%s,\"reason\":\"%s\",\"ready\":%s,\"boot\":%" PRIu32 ","
        "\"sequence\":%" PRIu32 ",\"uptime_ms\":%" PRId64 ",\"rssi\":%d,\"free_heap\":%" PRIu32 ","
        "\"active\":%s,\"active_command\":\"%s\",\"pattern\":\"%s\","
        "\"duration_ms\":%d,\"elapsed_ms\":%" PRId64 ",\"intensity\":%d,\"cycles\":0,\"completed_cycles\":%" PRIu64 ",\"motor_neutral\":%s,"
        "\"watchdog_stops\":%" PRIu32 ",\"lease_remaining_ms\":%d,"
        "\"last_request_id\":\"%s\",\"result\":\"%s\",\"stop_result\":\"%s\","
        "\"rear_distance_cm\":%d,\"rear_sensor_valid\":%s,\"rear_wall_detected\":%s,"
        "\"rear_sensor_age_ms\":%" PRId64 ",\"rear_sensor_error\":\"%s\","
        "\"rear_wall_threshold_cm\":%d,\"rear_sample_age_ms\":%" PRId64 ",\"rear_range_operational\":%s,\"rear_latest_cm\":%d,"
        "\"auto_phase\":\"%s\",\"rear_clearance\":\"%s\",\"wall_direction\":\"%s\","
        "\"wall_approach_enabled\":%s,\"wall_ready_reason\":\"%s\",\"watchdog_armed\":%s,"
        "\"wall_sequence_version\":1,\"first_wall_found\":%s,\"second_wall_found\":%s,\"first_wall_cm\":%d,\"second_wall_cm\":%d,"
        "\"rotation_direction\":\"%s\",\"rotation_target_deg\":%d,\"rotation_progress_mdeg\":%d,"
        "\"rotation_status\":\"%s\",\"wall_stop_reason\":\"%s\",\"wall_safety\":\"%s\"}",
        bench_device_id, id, accepted ? "true" : "false", reason,
        (!ota_in_progress && !pwm_fault && control_mode == CONTROL_IDLE) ? "true" : "false",
        bench_boot, bench_sequence, esp_timer_get_time() / 1000, rssi, esp_get_free_heap_size(),
        active ? "true" : "false",
        active ? bench_action : control_mode == CONTROL_DRIVE ? "BROWSER_DRIVE" :
            control_mode == CONTROL_INDIVIDUAL ? "MOTOR_TEST" : "STOP",
        bench_pattern, bench_limits.duration_ms, elapsed, bench_limits.intensity, bench_completed_cycles,
        ((control_mode == CONTROL_IDLE && pwm_neutral_confirmed) || (active && bench_motors_neutral && !pwm_fault)) ? "true" : "false",
        watchdog_stops, lease_remaining > 0 ? lease_remaining : 0,
        bench_request_id, bench_result, bench_stop_result,
        sensor_fresh ? rear.distance_cm : -1, sensor_fresh ? "true" : "false",
        rear_wall_detected(&rear, now_ms, REAR_WALL_THRESHOLD_CM) ? "true" : "false",
        sensor_age_ms, sensor_error, REAR_WALL_THRESHOLD_CM,
        sensor_attempt_age_ms, sensor_operational ? "true" : "false", sensor_fresh ? rear.latest_cm : -1,
        auto_phase, rear_clearance, wall_direction,
        WALL_ENABLED && rear_sensor_configured ? "true" : "false", wall_ready_reason,
        watchdog_armed ? "true" : "false",
        wall_known && wall_demo.first_found ? "true" : "false",
        wall_known && wall_demo.second_found ? "true" : "false",
        wall_known && wall_demo.first_found ? wall_demo.first_wall_cm : -1,
        wall_known && wall_demo.second_found ? wall_demo.second_wall_cm : -1,
        rotation_direction, wall_known ? wall_demo.target_deg : 0, wall_known ? wall_demo.progress_mdeg : 0,
        wall_known ? wall_demo.rotation_status : "NONE",
        wall_known ? wall_demo.stop_reason : "NONE",
        pwm_fault ? "PWM_FAULT" : wall_known && wall_demo.phase == W_ABORT ? "ABORTED" :
        wall_active ? "LEASED" : "IDLE");
    xSemaphoreGive(motor_mutex);
    char proof[65];
    if (*nonce) {
        char message[1850];
        snprintf(message, sizeof(message), "res\n%s\n%s", nonce, response);
        if (!bench_signature(message, proof)) return ESP_FAIL;
        httpd_resp_set_hdr(req, "X-Robot-Proof", proof);
    }
    httpd_resp_set_hdr(req, "Cache-Control", "no-store");
    return send_text(req, response, "application/json");
}

static esp_err_t bench_status_handler(httpd_req_t *req)
{
    char nonce[33];
    if (!bench_authorize(req, "", nonce)) return httpd_resp_send_err(req, HTTPD_401_UNAUTHORIZED, "Unauthorized");
    return bench_snapshot(req, "", true, "STATUS", nonce);
}

static const char *basic_motion(const char *action)
{
    if (!strcmp(action, "FORWARD")) return "forward";
    if (!strcmp(action, "BACKWARD")) return "reverse";
    if (!strcmp(action, "STRAFE_LEFT")) return "left";
    if (!strcmp(action, "STRAFE_RIGHT")) return "right";
    if (!strcmp(action, "ROTATE_CLOCKWISE")) return "cw";
    if (!strcmp(action, "ROTATE_ANTICLOCKWISE")) return "ccw";
    return NULL;
}

static esp_err_t bench_command_handler(httpd_req_t *req)
{
    char body[512], nonce[33];
    if (req->content_len < 2 || req->content_len >= sizeof(body)) {
        return httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "Invalid body length");
    }
    size_t received = 0;
    while (received < req->content_len) {
        int chunk = httpd_req_recv(req, body + received, req->content_len - received);
        if (chunk <= 0) return ESP_FAIL;
        received += chunk;
    }
    body[received] = 0;
    if (!bench_authorize(req, body, nonce)) return httpd_resp_send_err(req, HTTPD_401_UNAUTHORIZED, "Unauthorized");
    bench_field_t fields[16];
    unsigned count = strlen(body) == received ? bench_parse(body, fields, 16) : 0;
    const char *id = field(fields, count, "request_id", true);
    const char *action = field(fields, count, "action", true);
    if (number(fields, count, "version") != 1 || !*id || strlen(id) >= sizeof(bench_request_id)) {
        return httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "Invalid v1 request");
    }
    if (xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(40)) != pdTRUE) {
        return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "Motor controller busy");
    }

    int64_t now = esp_timer_get_time() / 1000;
    if (control_mode == CONTROL_BENCH && strcmp(action, "STOP") && strcmp(action, "CANCEL") &&
        bench_execution(now, bench_end_ms, bench_lease_ms) != BENCH_RUNNING) {
        update_bench_locked(now);
    }
    int64_t sequence = number(fields, count, "sequence");
    int64_t yaw_mdeg = number(fields, count, "yaw_mdeg");
    int64_t yaw_age_ms = number(fields, count, "yaw_age_ms");
    bool heading_ok = yaw_mdeg >= 0 && yaw_mdeg < 360000 &&
        yaw_age_ms >= 0 && yaw_age_ms <= WALL_HEADING_MAX_AGE_MS / 2;
    bool active_match = control_mode == CONTROL_BENCH && sequence == active_sequence &&
        number(fields, count, "boot") == bench_boot && !strcmp(id, bench_request_id);
    const char *reason = "ACCEPTED";
    bool accepted = false;
    if (!strcmp(action, "STOP")) {
        finish_bench_locked("STOPPED");
        control_mode = CONTROL_IDLE;
        active_motor_index = -1;
        strlcpy(active_drive_name, "STOP", sizeof(active_drive_name));
        bench_sequence++;
        bench_stop_result = pwm_neutral_confirmed ? "NEUTRAL" : "PWM_FAULT";
        accepted = pwm_neutral_confirmed;
        if (!accepted) reason = "PWM_FAULT";
    } else if (!strcmp(action, "CANCEL")) {
        if (active_match) {
            finish_bench_locked("CANCELLED");
            bench_sequence++;
            accepted = true;
        } else reason = "NO_MATCHING_ROUTINE";
    } else if (!strcmp(action, "HEARTBEAT")) {
        int64_t heartbeat = number(fields, count, "heartbeat");
        if (active_match && now < bench_lease_ms && heartbeat > heartbeat_sequence && heartbeat <= UINT32_MAX) {
            heartbeat_sequence = heartbeat;
            bench_lease_ms = now + bench_lease_duration_ms;
            if (!strcmp(bench_action, "WALL_DEMO") && heading_ok) {
                wall_heading = (wall_heading_t){yaw_mdeg, now, yaw_age_ms, (uint32_t)heartbeat + 1};
            }
            accepted = true;
        } else reason = "STALE_HEARTBEAT";
    } else {
        const char *pattern = field(fields, count, "pattern", true);
        bool wall = !strcmp(action, "WALL_DEMO");
        bool shiver = !strcmp(action, "PANIC_SHIVER");
        const char *motion = shiver ?
            (!strcmp(pattern, "LATERAL") ? "right" : !strcmp(pattern, "ROTATIONAL") ? "cw" : NULL) :
            wall ? "reverse" : basic_motion(action);
        int64_t intensity = number(fields, count, "intensity");
        int64_t pulse = number(fields, count, "pulse_ms");
        int64_t neutral = number(fields, count, "neutral_ms");
        int64_t duration = number(fields, count, "duration_ms");
        bool has_duration = false;
        for (unsigned i = 0; i < count; i++) {
            if (!strcmp(fields[i].key, "duration_ms")) has_duration = true;
        }
        bench_limits_t limits = {
            intensity <= 3 ? intensity : -1,
            pulse <= 160 ? pulse : -1,
            neutral <= 40 ? neutral : -1,
            shiver ? (has_duration ? -1 : 0) :
                (duration <= 600 ? duration : -1)
        };
        int64_t expiry = number(fields, count, "expires_at_ms");
        rear_sensor_state_t rear = wall ? rear_snapshot() : (rear_sensor_state_t){0};
        int64_t sample_now = esp_timer_get_time() / 1000;
        if (wall && (!WALL_ENABLED || !rear_sensor_configured || intensity != 1)) reason = "WALL_DEMO_UNAVAILABLE";
        else if (wall && !heading_ok) reason = "WALL_HEADING_UNAVAILABLE";
        else if (wall && !rear_sensor_operational(&rear, sample_now)) reason = "WALL_REAR_SENSOR_INVALID";
        else if (wall && rear_sensor_fresh(&rear, sample_now) &&
                 rear.latest_cm <= REAR_WALL_THRESHOLD_CM) reason = "WALL_START_TOO_CLOSE";
        else if (pwm_fault) reason = "PWM_FAULT";
        else if (ota_in_progress || control_mode != CONTROL_IDLE) reason = "BUSY";
        else if (wall && !pwm_neutral_confirmed) reason = "WALL_NEUTRAL_REQUIRED";
        else if (number(fields, count, "boot") != bench_boot || sequence != bench_sequence ||
                 !strcmp(id, bench_request_id) || expiry <= now || expiry > now + 1000) reason = "STALE_COMMAND";
        else if (number(fields, count, "lease_ms") != (shiver ? SHIVER_LEASE_MS : BENCH_LEASE_MS) ||
                 !motion || !bench_valid(limits, shiver)) reason = "INVALID_LIMITS";
        else if (build_motion_command(motion, bench_mix)) {
            bench_limits = limits;
            if (wall) {
                wall_demo = (wall_demo_t){
                    .phase = W_REVERSE, .entered_ms = now, .rotation_status = "NONE", .stop_reason = "NONE"
                };
                wall_heading = (wall_heading_t){yaw_mdeg, now, yaw_age_ms, 1};
            }
            bench_action = wall ? "WALL_DEMO" : shiver ? "PANIC_SHIVER" : motion;
            bench_pattern = shiver ? (!strcmp(pattern, "LATERAL") ? "LATERAL" : "ROTATIONAL") : "NONE";
            strlcpy(bench_request_id, id, sizeof(bench_request_id));
            active_sequence = bench_sequence++;
            heartbeat_sequence = 0;
            bench_result = "ACTIVE";
            bench_phase = 0;
            bench_completed_cycles = 0;
            bench_started_ms = bench_phase_start_ms = now;
            bench_phase_end_ms = now + (shiver ? limits.pulse_ms : limits.duration_ms);
            bench_end_ms = (wall || shiver) ? 0 : now + limits.duration_ms;
            bench_lease_duration_ms = shiver ? SHIVER_LEASE_MS : BENCH_LEASE_MS;
            bench_lease_ms = now + bench_lease_duration_ms;
            static const int shiver_offsets[] = {60, 75, 90};
            drive_offset_us = shiver ? shiver_offsets[limits.intensity - 1] : 40 + 10 * limits.intensity;
            control_mode = CONTROL_BENCH;
            accepted = true;
        }
    }
    xSemaphoreGive(motor_mutex);
    return bench_snapshot(req, id, accepted, reason, nonce);
}

static esp_err_t ota_page_handler(httpd_req_t *req)
{
    return send_text(req, OTA_HTML, "text/html; charset=utf-8");
}

static esp_err_t ota_upload_handler(httpd_req_t *req)
{
    char provided_token[128] = {0};
    size_t token_len = httpd_req_get_hdr_value_len(req, "X-OTA-Token");
    if (token_len == 0 || token_len >= sizeof(provided_token) ||
        httpd_req_get_hdr_value_str(req, "X-OTA-Token", provided_token,
                                    sizeof(provided_token)) != ESP_OK ||
        !constant_time_token_equal(provided_token, OTA_AUTH_TOKEN)) {
        httpd_resp_set_status(req, "401 Unauthorized");
        return send_text(req, "Unauthorized: invalid OTA token", "text/plain");
    }

    if (req->content_len <= 0) {
        httpd_resp_set_status(req, "400 Bad Request");
        return send_text(req, "Empty firmware image", "text/plain");
    }

    const esp_partition_t *update_partition = esp_ota_get_next_update_partition(NULL);
    if (update_partition == NULL) {
        httpd_resp_set_status(req, "500 Internal Server Error");
        return send_text(req, "No OTA app slot found. Check the OTA partition table.", "text/plain");
    }
    if ((size_t)req->content_len > update_partition->size) {
        httpd_resp_set_status(req, "413 Payload Too Large");
        return send_text(req, "Firmware image is larger than the available OTA slot", "text/plain");
    }

    if (xSemaphoreTake(motor_mutex, pdMS_TO_TICKS(200)) != pdTRUE) {
        httpd_resp_set_status(req, "503 Service Unavailable");
        return send_text(req, "Motor controller is busy", "text/plain");
    }
    if (ota_in_progress) {
        xSemaphoreGive(motor_mutex);
        httpd_resp_set_status(req, "409 Conflict");
        return send_text(req, "An OTA update is already in progress", "text/plain");
    }
    ota_in_progress = true;
    finish_bench_locked("OTA");
    bench_sequence++;
    control_mode = CONTROL_IDLE;
    active_motor_index = -1;
    active_direction = 0;
    memset(drive_command, 0, sizeof(drive_command));
    strlcpy(active_drive_name, "OTA UPDATE", sizeof(active_drive_name));
    stop_all_motors_locked();
    xSemaphoreGive(motor_mutex);

    ESP_LOGW(TAG, "Authenticated OTA update starting: %u bytes to partition %s",
             (unsigned)req->content_len, update_partition->label);

    esp_ota_handle_t ota_handle = 0;
    esp_err_t err = esp_ota_begin(update_partition, (size_t)req->content_len, &ota_handle);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "esp_ota_begin failed: %s", esp_err_to_name(err));
        ota_unlock_motors();
        httpd_resp_set_status(req, "500 Internal Server Error");
        return send_text(req, "Could not begin OTA write", "text/plain");
    }

    unsigned char buffer[1024];
    int remaining = req->content_len;
    int timeout_count = 0;
    while (remaining > 0) {
        int to_read = (remaining > (int)sizeof(buffer)) ? (int)sizeof(buffer) : remaining;
        int received = httpd_req_recv(req, (char *)buffer, to_read);
        if (received == HTTPD_SOCK_ERR_TIMEOUT && timeout_count++ < 8) {
            vTaskDelay(pdMS_TO_TICKS(100));
            continue;
        }
        if (received <= 0) {
            ESP_LOGE(TAG, "OTA receive failed; remaining=%d, recv=%d", remaining, received);
            esp_ota_abort(ota_handle);
            ota_unlock_motors();
            httpd_resp_set_status(req, "500 Internal Server Error");
            return send_text(req, "Firmware upload interrupted; current firmware retained", "text/plain");
        }
        timeout_count = 0;
        err = esp_ota_write(ota_handle, buffer, (size_t)received);
        if (err != ESP_OK) {
            ESP_LOGE(TAG, "esp_ota_write failed: %s", esp_err_to_name(err));
            esp_ota_abort(ota_handle);
            ota_unlock_motors();
            httpd_resp_set_status(req, "500 Internal Server Error");
            return send_text(req, "Flash write failed; current firmware retained", "text/plain");
        }
        remaining -= received;
    }

    err = esp_ota_end(ota_handle);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "esp_ota_end image validation failed: %s", esp_err_to_name(err));
        ota_unlock_motors();
        httpd_resp_set_status(req, "400 Bad Request");
        return send_text(req, "Invalid firmware image; current firmware retained", "text/plain");
    }

    err = esp_ota_set_boot_partition(update_partition);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "esp_ota_set_boot_partition failed: %s", esp_err_to_name(err));
        ota_unlock_motors();
        httpd_resp_set_status(req, "500 Internal Server Error");
        return send_text(req, "Could not select new firmware; current firmware retained", "text/plain");
    }

    ESP_LOGW(TAG, "OTA image verified. Restarting into partition %s", update_partition->label);
    httpd_resp_set_status(req, "200 OK");
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OTA SUCCESS. New firmware selected; device restarting now.");
    vTaskDelay(pdMS_TO_TICKS(1200));
    esp_restart();
    return ESP_OK;
}

/* -------------------------------------------------------------------------- */
/* HTTP SERVER                                                                */
/* -------------------------------------------------------------------------- */

static void register_uri(const char *uri,
                         httpd_method_t method,
                         esp_err_t (*handler)(httpd_req_t *))
{
    httpd_uri_t route = {
        .uri = uri,
        .method = method,
        .handler = handler,
        .user_ctx = NULL
    };
    ESP_ERROR_CHECK(httpd_register_uri_handler(web_server, &route));
}

static void start_web_server(void)
{
    httpd_config_t config = HTTPD_DEFAULT_CONFIG();
    config.server_port = 80;
    config.max_uri_handlers = 10;
    config.stack_size = 8192;

    ESP_ERROR_CHECK(httpd_start(&web_server, &config));
    register_uri("/", HTTP_GET, index_handler);
    register_uri("/api/drive", HTTP_POST, drive_handler);
    register_uri("/api/test", HTTP_POST, test_handler);
    register_uri("/api/stop", HTTP_POST, stop_handler);
    register_uri("/api/status", HTTP_GET, status_handler);
    register_uri("/api/v1/status", HTTP_GET, bench_status_handler);
    register_uri("/api/v1/command", HTTP_POST, bench_command_handler);
    register_uri("/ota", HTTP_GET, ota_page_handler);
    register_uri("/api/ota", HTTP_POST, ota_upload_handler);

    ESP_LOGI(TAG, "HTTP server started on port 80 (drive + authenticated OTA)");
}

/* -------------------------------------------------------------------------- */
/* MAIN                                                                       */
/* -------------------------------------------------------------------------- */

void app_main(void)
{
    esp_err_t nvs_result = nvs_flash_init();
    if (nvs_result == ESP_ERR_NVS_NO_FREE_PAGES ||
        nvs_result == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        nvs_result = nvs_flash_init();
    }
    ESP_ERROR_CHECK(nvs_result);

    motor_mutex = xSemaphoreCreateMutex();
    if (motor_mutex == NULL) {
        ESP_LOGE(TAG, "Could not create motor mutex; refusing to start");
        return;
    }

    init_motor_pwm();

    BaseType_t task_ok = xTaskCreate(
        motor_control_task,
        "motor_control",
        3072,
        NULL,
        10,
        NULL
    );
    if (task_ok != pdPASS) {
        ESP_LOGE(TAG, "Could not create motor control task");
        stop_all_motors_locked();
        return;
    }

    if (configure_rear_sensor()) {
        task_ok = xTaskCreate(
            rear_sensor_task,
            "rear_ultrasonic",
            2048,
            NULL,
            4,
            NULL
        );
        if (task_ok != pdPASS) {
            rear_sensor_configured = false;
            portENTER_CRITICAL(&rear_sensor_mux);
            rear_sensor_fail(&rear_sensor, REAR_SENSOR_NOT_CONFIGURED);
            portEXIT_CRITICAL(&rear_sensor_mux);
            ESP_LOGE(TAG, "Could not create rear ultrasonic task; wall approach remains disabled");
        }
    }

    wifi_init_sta();
    uint8_t identity[6];
    ESP_ERROR_CHECK(esp_efuse_mac_get_default(identity));
    snprintf(bench_device_id, sizeof(bench_device_id), "%02x%02x%02x%02x%02x%02x",
             identity[0], identity[1], identity[2], identity[3], identity[4], identity[5]);
    bench_boot = esp_random() & 0x7fffffff;
    ESP_ERROR_CHECK(psa_crypto_init() == PSA_SUCCESS ? ESP_OK : ESP_FAIL);
    start_web_server();

    ESP_LOGI(TAG, "OVERTHINKER firmware %s ready", FIRMWARE_VERSION);
    ESP_LOGI(TAG, "Waiting for hotspot DHCP address; see IP address in serial log");
    ESP_LOGI(TAG, "Drive watchdog: %d ms; default pulse offset: %d us",
             DRIVE_WATCHDOG_MS, DEFAULT_DRIVE_OFFSET_US);
}
