#pragma once

#include <stdbool.h>
#include <stdint.h>

#define REAR_ECHO_GPIO 32
#define REAR_TRIGGER_GPIO 33
#ifndef REAR_WALL_THRESHOLD_CM
#define REAR_WALL_THRESHOLD_CM 35
#endif
#define REAR_SENSOR_SAMPLE_INTERVAL_MS 75
#define REAR_SENSOR_RISE_TIMEOUT_US 5000
#define REAR_SENSOR_ECHO_TIMEOUT_US 45000
#ifndef REAR_NO_RETURN_MIN_US
#define REAR_NO_RETURN_MIN_US 35000
#endif
#ifndef REAR_NO_RETURN_MAX_US
#define REAR_NO_RETURN_MAX_US 42000
#endif
#define REAR_SENSOR_MAX_AGE_MS 250
#define REAR_SENSOR_MIN_CM 2
#define REAR_SENSOR_MAX_CM 400

typedef enum {
    REAR_SENSOR_OK,
    REAR_SENSOR_ECHO_TIMEOUT,
    REAR_SENSOR_OUT_OF_RANGE,
    REAR_SENSOR_ECHO_STUCK_HIGH,
    REAR_SENSOR_INVALID_RANGE,
    REAR_SENSOR_NOT_CONFIGURED
} rear_sensor_error_t;

typedef struct {
    int samples[3];
    unsigned count;
    unsigned next;
    int distance_cm;
    int latest_cm;
    int64_t last_attempt_ms;
    int64_t trigger_started_us;
    int64_t last_valid_ms;
    bool valid;
    rear_sensor_error_t error;
} rear_sensor_state_t;

static inline void rear_sensor_fail(rear_sensor_state_t *state, rear_sensor_error_t error)
{
    state->count = 0;
    state->next = 0;
    state->valid = false;
    state->latest_cm = -1;
    state->error = error;
}

static inline int rear_sensor_median(const int *values, unsigned count)
{
    int sorted[3];
    if (count > 3) count = 3;
    for (unsigned i = 0; i < count; ++i) {
        int value = values[i];
        unsigned position = i;
        while (position > 0 && sorted[position - 1] > value) {
            sorted[position] = sorted[position - 1];
            --position;
        }
        sorted[position] = value;
    }
    if (count == 0) return -1;
    if (count == 2) return (sorted[0] + sorted[1]) / 2;
    return sorted[count / 2];
}

static inline void rear_sensor_record_pulse(rear_sensor_state_t *state, int pulse_us, int64_t now_ms)
{
    state->last_attempt_ms = now_ms;
    if (pulse_us >= REAR_NO_RETURN_MIN_US && pulse_us <= REAR_NO_RETURN_MAX_US) {
        rear_sensor_fail(state, REAR_SENSOR_OUT_OF_RANGE);
        return;
    }
    int distance_cm = (pulse_us + 29) / 58;
    if (pulse_us <= 0 || distance_cm < REAR_SENSOR_MIN_CM || distance_cm > REAR_SENSOR_MAX_CM) {
        rear_sensor_fail(state, REAR_SENSOR_INVALID_RANGE);
        return;
    }
    if (state->count && now_ms - state->last_valid_ms > REAR_SENSOR_MAX_AGE_MS) {
        state->count = 0;
        state->next = 0;
    }
    state->latest_cm = distance_cm;
    state->samples[state->next] = distance_cm;
    state->next = (state->next + 1) % 3;
    if (state->count < 3) state->count++;
    state->distance_cm = rear_sensor_median(state->samples, state->count);
    state->last_valid_ms = now_ms;
    state->valid = true;
    state->error = REAR_SENSOR_OK;
}

static inline int64_t rear_sensor_age_ms(const rear_sensor_state_t *state, int64_t now_ms)
{
    return state->last_valid_ms < 0 ? -1 : now_ms - state->last_valid_ms;
}

static inline bool rear_sensor_fresh(const rear_sensor_state_t *state, int64_t now_ms)
{
    int64_t age = rear_sensor_age_ms(state, now_ms);
    return state->valid && state->error == REAR_SENSOR_OK &&
        age >= 0 && age <= REAR_SENSOR_MAX_AGE_MS;
}

static inline bool rear_sensor_operational(const rear_sensor_state_t *state, int64_t now_ms)
{
    if (rear_sensor_fresh(state, now_ms)) return true;
    return state->error == REAR_SENSOR_OUT_OF_RANGE && now_ms >= state->last_attempt_ms &&
        now_ms - state->last_attempt_ms <= REAR_SENSOR_MAX_AGE_MS;
}

static inline bool rear_wall_detected(const rear_sensor_state_t *state, int64_t now_ms, int threshold_cm)
{
    return rear_sensor_fresh(state, now_ms) && state->distance_cm <= threshold_cm;
}

static inline const char *rear_sensor_error_name(rear_sensor_error_t error)
{
    switch (error) {
    case REAR_SENSOR_OK: return "OK";
    case REAR_SENSOR_ECHO_TIMEOUT: return "ECHO_TIMEOUT";
    case REAR_SENSOR_OUT_OF_RANGE: return "NO_RETURN_PULSE";
    case REAR_SENSOR_ECHO_STUCK_HIGH: return "ECHO_STUCK_HIGH";
    case REAR_SENSOR_INVALID_RANGE: return "INVALID_RANGE";
    case REAR_SENSOR_NOT_CONFIGURED: return "NOT_CONFIGURED";
    default: return "UNKNOWN";
    }
}

typedef enum {
    REAR_APPROACH_DISABLED,
    REAR_APPROACH_CONTINUE,
    REAR_APPROACH_STOP_WALL,
    REAR_APPROACH_STOP_INVALID,
    REAR_APPROACH_STOP_STALE,
    REAR_APPROACH_STOP_IMPLAUSIBLE,
    REAR_APPROACH_STOP_TIMEOUT,
    REAR_APPROACH_STOP_LEASE,
    REAR_APPROACH_STOP_OPERATOR,
    REAR_APPROACH_STOP_FAULT,
    REAR_APPROACH_STOP_COMMUNICATION
} rear_approach_result_t;

typedef struct {
    bool electrical_interface_verified;
    bool mounting_verified;
    bool standoff_geometry_verified;
    bool locally_authorized;
    bool competing_motion;
} rear_approach_authorization_t;

static inline rear_approach_result_t rear_approach_safety(
    const rear_sensor_state_t *sensor,
    rear_approach_authorization_t authorization,
    int64_t now_ms,
    int standoff_cm,
    int64_t elapsed_ms,
    int64_t maximum_duration_ms,
    int64_t lease_remaining_ms,
    bool stop_requested,
    bool faulted,
    bool communication_ok,
    bool distance_change_plausible)
{
    if (stop_requested) return REAR_APPROACH_STOP_OPERATOR;
    if (faulted) return REAR_APPROACH_STOP_FAULT;
    if (!communication_ok) return REAR_APPROACH_STOP_COMMUNICATION;
    if (!authorization.electrical_interface_verified || !authorization.mounting_verified ||
        !authorization.standoff_geometry_verified || !authorization.locally_authorized ||
        authorization.competing_motion) return REAR_APPROACH_DISABLED;
    if (!sensor->valid || sensor->error != REAR_SENSOR_OK) return REAR_APPROACH_STOP_INVALID;
    if (!rear_sensor_fresh(sensor, now_ms)) return REAR_APPROACH_STOP_STALE;
    if (!distance_change_plausible) return REAR_APPROACH_STOP_IMPLAUSIBLE;
    if (sensor->distance_cm <= standoff_cm) return REAR_APPROACH_STOP_WALL;
    if (elapsed_ms >= maximum_duration_ms) return REAR_APPROACH_STOP_TIMEOUT;
    if (lease_remaining_ms <= 0) return REAR_APPROACH_STOP_LEASE;
    return REAR_APPROACH_CONTINUE;
}
