#pragma once

#include "rear_ultrasonic.h"

#ifndef WALL_CLEAR_CM
#define WALL_CLEAR_CM 60
#endif
#ifndef WALL_CRITICAL_CM
#define WALL_CRITICAL_CM 25
#endif
#ifndef WALL_MAX_REVERSE_MS
#define WALL_MAX_REVERSE_MS 3500
#endif
#ifndef WALL_FIRST_CLOCKWISE
#define WALL_FIRST_CLOCKWISE 1
#endif
#ifndef WALL_SWEEP_BRAKE_MDEG
#define WALL_SWEEP_BRAKE_MDEG 5000
#endif

#define WALL_TURN_MAX_MS 9000
#define WALL_SETTLE_MS 300
#define WALL_OVERTHINK_MS 1800
#define WALL_HEADING_MAX_AGE_MS 300
#define WALL_HEADING_STEP_MAX_MDEG 25000
#define WALL_FIRST_TOLERANCE_MDEG 3000
#define WALL_FIRST_TARGET_MDEG 180000
#define WALL_SECOND_LIMIT_MDEG 125000

_Static_assert(WALL_CRITICAL_CM < REAR_WALL_THRESHOLD_CM &&
               REAR_WALL_THRESHOLD_CM < WALL_CLEAR_CM, "Invalid rear standoff bands");
_Static_assert(WALL_MAX_REVERSE_MS > 0 && WALL_MAX_REVERSE_MS <= 6000, "Invalid reverse time limit");
_Static_assert(WALL_FIRST_CLOCKWISE == 0 || WALL_FIRST_CLOCKWISE == 1, "Invalid turn direction");
_Static_assert(WALL_SWEEP_BRAKE_MDEG >= 5000 && WALL_SWEEP_BRAKE_MDEG <= 20000, "Invalid sweep brake margin");

typedef enum {
    W_REVERSE, W_FIRST_FOUND, W_FIRST_NOT_FOUND, W_TURN_180, W_SETTLE_180, W_OVERTHINK,
    W_SEARCH_125, W_SETTLE_125, W_SECOND_FOUND, W_SECOND_NOT_FOUND, W_COMPLETE, W_ABORT
} wall_phase_t;

static const char *const wall_phase_names[] = {
    "REVERSE_TO_FIRST_WALL", "FIRST_WALL_DETECTED", "FIRST_WALL_NOT_FOUND", "ROTATING_180",
    "SETTLING_180", "OVERTHINK_AT_FIRST_WALL", "ROTATE_OPPOSITE_125_SEARCHING", "SETTLING_125",
    "SECOND_WALL_DETECTED", "SECOND_WALL_NOT_FOUND", "COMPLETED", "ABORTED"
};

typedef struct {
    int mdeg;
    int64_t received_ms;
    int age_at_receive_ms;
    uint32_t revision;
} wall_heading_t;

typedef struct {
    wall_phase_t phase;
    int64_t entered_ms;
    int64_t search_motion_started_us;
    int progress_mdeg;
    int target_deg;
    int first_wall_cm;
    int second_wall_cm;
    wall_heading_t heading_used;
    bool first_found;
    bool second_found;
    const char *rotation_status;
    const char *stop_reason;
} wall_demo_t;

static inline bool wall_heading_fresh(wall_heading_t heading, int64_t now_ms)
{
    return heading.revision != 0 && now_ms >= heading.received_ms &&
        now_ms - heading.received_ms + heading.age_at_receive_ms <= WALL_HEADING_MAX_AGE_MS;
}

static inline bool wall_turning(wall_phase_t phase)
{
    return phase == W_TURN_180 || phase == W_SEARCH_125;
}

static inline bool wall_tracking_heading(wall_phase_t phase)
{
    return wall_turning(phase) || phase == W_SETTLE_180 || phase == W_SETTLE_125;
}

static inline int wall_turn_direction(wall_phase_t phase)
{
    int first = WALL_FIRST_CLOCKWISE ? 1 : -1;
    return phase == W_TURN_180 || phase == W_SETTLE_180 ? first : -first;
}

static inline bool wall_terminal(wall_phase_t phase)
{
    return phase == W_ABORT || phase == W_COMPLETE || phase == W_FIRST_NOT_FOUND ||
        phase == W_SECOND_NOT_FOUND;
}

static inline void wall_enter(wall_demo_t *demo, wall_phase_t phase, int64_t now_ms)
{
    demo->phase = phase;
    demo->entered_ms = now_ms;
}

static inline void wall_abort(wall_demo_t *demo, const char *reason, int64_t now_ms)
{
    demo->stop_reason = reason;
    if (wall_tracking_heading(demo->phase)) demo->rotation_status = "ABORTED";
    wall_enter(demo, W_ABORT, now_ms);
}

static inline bool wall_check_heading(wall_demo_t *demo, wall_heading_t heading, int64_t now_ms)
{
    if (!wall_heading_fresh(heading, now_ms)) {
        wall_abort(demo, "WALL_HEADING_STALE", now_ms);
        return false;
    }
    if (heading.revision == demo->heading_used.revision) return true;
    int delta = heading.mdeg - demo->heading_used.mdeg;
    if (delta > 180000) delta -= 360000;
    if (delta < -180000) delta += 360000;
    demo->heading_used = heading;
    if (delta > WALL_HEADING_STEP_MAX_MDEG || delta < -WALL_HEADING_STEP_MAX_MDEG) {
        wall_abort(demo, "WALL_HEADING_JUMP", now_ms);
        return false;
    }
    demo->progress_mdeg += delta * wall_turn_direction(demo->phase);
    if (demo->progress_mdeg < -8000) {
        wall_abort(demo, "WALL_HEADING_WRONG_DIRECTION", now_ms);
        return false;
    }
    return true;
}

static inline void wall_begin_turn(wall_demo_t *demo, wall_phase_t turn, wall_heading_t heading,
                                   int64_t now_ms)
{
    if (!wall_heading_fresh(heading, now_ms)) {
        wall_abort(demo, "WALL_HEADING_STALE", now_ms);
        return;
    }
    demo->progress_mdeg = 0;
    demo->target_deg = turn == W_TURN_180 ? 180 : 125;
    demo->heading_used = heading;
    demo->search_motion_started_us = 0;
    demo->rotation_status = "MEASURING";
    wall_enter(demo, turn, now_ms);
}

static inline void wall_step(wall_demo_t *demo, const rear_sensor_state_t *rear,
                             wall_heading_t heading, int64_t now_ms, bool neutral)
{
    if (wall_terminal(demo->phase)) return;
    bool range = rear_sensor_fresh(rear, now_ms);
    if (!rear_sensor_operational(rear, now_ms)) {
        wall_abort(demo, "WALL_REAR_SENSOR_INVALID", now_ms);
        return;
    }
    if (range && rear->latest_cm < WALL_CRITICAL_CM) {
        wall_abort(demo, "WALL_CRITICAL_DISTANCE", now_ms);
        return;
    }
    if (!wall_heading_fresh(heading, now_ms)) {
        wall_abort(demo, "WALL_HEADING_STALE", now_ms);
        return;
    }
    if (wall_tracking_heading(demo->phase) && !wall_check_heading(demo, heading, now_ms)) return;

    int64_t age = now_ms - demo->entered_ms;
    switch (demo->phase) {
    case W_REVERSE:
        if (range && rear->latest_cm <= REAR_WALL_THRESHOLD_CM) {
            demo->first_found = true;
            demo->first_wall_cm = rear->latest_cm;
            demo->stop_reason = "FIRST_WALL_DETECTED";
            wall_enter(demo, W_FIRST_FOUND, now_ms);
        } else if (age >= WALL_MAX_REVERSE_MS) {
            demo->stop_reason = "FIRST_WALL_NOT_FOUND";
            wall_enter(demo, W_FIRST_NOT_FOUND, now_ms);
        }
        break;
    case W_FIRST_FOUND:
        if (neutral && age >= WALL_SETTLE_MS) wall_begin_turn(demo, W_TURN_180, heading, now_ms);
        break;
    case W_TURN_180:
        if (demo->progress_mdeg >= WALL_FIRST_TARGET_MDEG - 2000) {
            demo->rotation_status = "SETTLING";
            wall_enter(demo, W_SETTLE_180, now_ms);
        } else if (age >= WALL_TURN_MAX_MS) {
            wall_abort(demo, "WALL_180_TIMEOUT", now_ms);
        }
        break;
    case W_SETTLE_180:
        if (neutral && age >= WALL_SETTLE_MS) {
            if (demo->progress_mdeg < WALL_FIRST_TARGET_MDEG - WALL_FIRST_TOLERANCE_MDEG ||
                demo->progress_mdeg > WALL_FIRST_TARGET_MDEG + WALL_FIRST_TOLERANCE_MDEG) {
                wall_abort(demo, "WALL_180_OUTSIDE_TOLERANCE", now_ms);
            } else {
                demo->rotation_status = "TARGET_VERIFIED";
                wall_enter(demo, W_OVERTHINK, now_ms);
            }
        }
        break;
    case W_OVERTHINK:
        if (neutral && age >= WALL_OVERTHINK_MS) wall_begin_turn(demo, W_SEARCH_125, heading, now_ms);
        break;
    case W_SEARCH_125:
        if (range && demo->search_motion_started_us > 0 &&
            rear->trigger_started_us > demo->search_motion_started_us &&
            rear->latest_cm <= REAR_WALL_THRESHOLD_CM &&
            demo->progress_mdeg <= WALL_SECOND_LIMIT_MDEG) {
            demo->second_found = true;
            demo->second_wall_cm = rear->latest_cm;
            demo->stop_reason = "SECOND_WALL_DETECTED";
            demo->rotation_status = "STOPPED_ON_ECHO";
            wall_enter(demo, W_SETTLE_125, now_ms);
        } else if (demo->progress_mdeg >= WALL_SECOND_LIMIT_MDEG - WALL_SWEEP_BRAKE_MDEG) {
            demo->rotation_status = "SWEEP_LIMIT";
            wall_enter(demo, W_SETTLE_125, now_ms);
        } else if (age >= WALL_TURN_MAX_MS) {
            wall_abort(demo, "WALL_125_TIMEOUT", now_ms);
        }
        break;
    case W_SETTLE_125:
        if (neutral && age >= WALL_SETTLE_MS) {
            if (demo->progress_mdeg > WALL_SECOND_LIMIT_MDEG) {
                wall_abort(demo, "WALL_125_OVERSHOOT", now_ms);
            } else if (demo->second_found) {
                wall_enter(demo, W_SECOND_FOUND, now_ms);
            } else {
                demo->stop_reason = "SECOND_WALL_NOT_FOUND";
                wall_enter(demo, W_SECOND_NOT_FOUND, now_ms);
            }
        }
        break;
    case W_SECOND_FOUND:
        if (neutral) wall_enter(demo, W_COMPLETE, now_ms);
        break;
    default:
        break;
    }
}
