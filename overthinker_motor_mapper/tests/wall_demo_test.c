#include <assert.h>
#include <string.h>

#include "../main/bench_protocol.h"
#include "../main/wall_demo.h"

static rear_sensor_state_t reading(int pulse_us, int64_t now_ms, int64_t trigger_us)
{
    rear_sensor_state_t sensor = { .last_valid_ms = -1 };
    rear_sensor_record_pulse(&sensor, pulse_us, now_ms);
    sensor.trigger_started_us = trigger_us;
    return sensor;
}

static void step(wall_demo_t *demo, int64_t time_ms, int pulse_us, int64_t trigger_us,
                 wall_heading_t heading, bool neutral, wall_phase_t expected)
{
    rear_sensor_state_t sensor = reading(pulse_us, time_ms, trigger_us);
    wall_step(demo, &sensor, heading, time_ms, neutral);
    assert(demo->phase == expected);
}

static wall_heading_t advance_heading(wall_heading_t heading, int delta, int64_t now_ms)
{
    return (wall_heading_t) {
        (heading.mdeg + delta + 360000) % 360000, now_ms, 0, heading.revision + 1
    };
}

static void run_demo(bool second_wall)
{
    wall_demo_t demo = { .phase = W_REVERSE };
    wall_heading_t heading = { 350000, 0, 0, 1 };
    const int first_direction = wall_turn_direction(W_TURN_180);
    assert(wall_turn_direction(W_SEARCH_125) == -first_direction);
    step(&demo, 0, 38000, 0, heading, true, W_REVERSE);
    heading = advance_heading(heading, 0, 80);
    step(&demo, 80, 34 * 58, 79000, heading, false, W_FIRST_FOUND);
    assert(demo.first_found && demo.first_wall_cm == 34);
    heading = advance_heading(heading, 0, 380);
    step(&demo, 380, 34 * 58, 379000, heading, false, W_FIRST_FOUND);
    step(&demo, 390, 34 * 58, 389000, heading, true, W_TURN_180);

    int64_t now = 390;
    for (int progress = 20000; progress <= 180000; progress += 20000) {
        now += 100;
        heading = advance_heading(heading, 20000 * first_direction, now);
        step(&demo, now, 38000, now * 1000 - 1, heading, false,
             progress == 180000 ? W_SETTLE_180 : W_TURN_180);
        assert(demo.progress_mdeg == progress);
    }
    now += WALL_SETTLE_MS;
    heading = advance_heading(heading, 0, now);
    step(&demo, now, 38000, now * 1000 - 1, heading, true, W_OVERTHINK);
    assert(!strcmp(demo.rotation_status, "TARGET_VERIFIED"));
    now += WALL_OVERTHINK_MS - 1;
    heading = advance_heading(heading, 0, now);
    step(&demo, now, 38000, now * 1000 - 1, heading, true, W_OVERTHINK);
    ++now;
    step(&demo, now, 38000, now * 1000 - 1, heading, true, W_SEARCH_125);
    assert(demo.progress_mdeg == 0 && demo.target_deg == 125);
    demo.search_motion_started_us = (now + 10) * 1000;

    now += 100;
    heading = advance_heading(heading, -20000 * first_direction, now);
    // A ping fired before the second sweep cannot count, even if it completes during it.
    step(&demo, now, 34 * 58, demo.search_motion_started_us - 1, heading, false, W_SEARCH_125);
    assert(!demo.second_found);
    if (second_wall) {
        now += 100;
        heading = advance_heading(heading, -12000 * first_direction, now);
        step(&demo, now, 31 * 58, now * 1000 - 1, heading, false, W_SETTLE_125);
        assert(demo.second_found && demo.second_wall_cm == 31);
    } else {
        int limit = WALL_SECOND_LIMIT_MDEG - WALL_SWEEP_BRAKE_MDEG;
        for (int progress = demo.progress_mdeg; progress < limit;) {
            int delta = limit - progress < 20000 ? limit - progress : 20000;
            progress += delta;
            now += 100;
            heading = advance_heading(heading, -delta * first_direction, now);
            step(&demo, now, 38000, now * 1000 - 1, heading, false,
                 progress == limit ? W_SETTLE_125 : W_SEARCH_125);
        }
    }
    now += WALL_SETTLE_MS;
    heading = advance_heading(heading, 0, now);
    step(&demo, now, 38000, now * 1000 - 1, heading, true,
         second_wall ? W_SECOND_FOUND : W_SECOND_NOT_FOUND);
    if (second_wall)
        step(&demo, now + 10, 38000, now * 1000, heading, true, W_COMPLETE);
    assert(!strcmp(demo.stop_reason, second_wall ? "SECOND_WALL_DETECTED" : "SECOND_WALL_NOT_FOUND"));
}

int main(void)
{
    assert(!strcmp(wall_phase_names[W_REVERSE], "REVERSE_TO_FIRST_WALL"));
    run_demo(true);
    run_demo(false);

    wall_demo_t demo = { .phase = W_REVERSE };
    wall_heading_t heading = { 0, WALL_MAX_REVERSE_MS, 0, 1 };
    step(&demo, WALL_MAX_REVERSE_MS, 38000, 0, heading, false, W_FIRST_NOT_FOUND);
    assert(!demo.first_found && !strcmp(demo.stop_reason, "FIRST_WALL_NOT_FOUND"));

    const rear_sensor_state_t no_return = reading(38000, 100, 97000);
    assert(!rear_sensor_fresh(&no_return, 100));
    assert(rear_sensor_operational(&no_return, 100));
    assert(!rear_sensor_operational(&no_return, 351));
    const rear_sensor_state_t bad_pulse = reading(28000, 100, 97000);
    assert(!rear_sensor_operational(&bad_pulse, 100));

    demo = (wall_demo_t){ .phase = W_REVERSE, .entered_ms = 100 };
    wall_step(&demo, &no_return, heading, 351, false);
    assert(demo.phase == W_ABORT && !strcmp(demo.stop_reason, "WALL_REAR_SENSOR_INVALID"));

    demo = (wall_demo_t){ .phase = W_REVERSE, .entered_ms = 0 };
    step(&demo, 301, 38000, 300000, (wall_heading_t){0, 0, 0, 1}, false, W_ABORT);
    assert(!strcmp(demo.stop_reason, "WALL_HEADING_STALE"));

    demo = (wall_demo_t){ .phase = W_TURN_180, .heading_used = {0, 0, 0, 1} };
    heading = advance_heading(demo.heading_used, -10000 * wall_turn_direction(W_TURN_180), 100);
    step(&demo, 100, 38000, 99000, heading, false, W_ABORT);
    assert(!strcmp(demo.stop_reason, "WALL_HEADING_WRONG_DIRECTION"));

    demo = (wall_demo_t){ .phase = W_SETTLE_125, .progress_mdeg = 125100, .heading_used = {0, 0, 0, 1} };
    step(&demo, WALL_SETTLE_MS, 38000, 0, (wall_heading_t){0, WALL_SETTLE_MS, 0, 2}, true, W_ABORT);
    assert(!strcmp(demo.stop_reason, "WALL_125_OVERSHOOT"));

    assert(bench_execution(350, 0, BENCH_LEASE_MS) == BENCH_WATCHDOG);
}
