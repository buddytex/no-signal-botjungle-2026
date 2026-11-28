#include <assert.h>
#include "../main/bench_protocol.h"
#include "../main/rear_ultrasonic.h"

int main(void)
{
    bench_field_t fields[14];
    char request[] = "{\"version\":1,\"request_id\":\"test-1\",\"action\":\"PANIC_SHIVER\"}";
    assert(bench_parse(request, fields, 14) == 3);
    assert(!strcmp(fields[0].value, "1") && !fields[0].quoted);
    assert(!strcmp(fields[1].value, "test-1") && fields[1].quoted);
    char spaced[] = "{ \"version\" : 1 , \"action\" : \"STOP\" } \n";
    assert(bench_parse(spaced, fields, 14) == 2);
    char duplicate[] = "{\"version\":1,\"version\":2}";
    assert(bench_parse(duplicate, fields, 14) == 0);
    char trailing[] = "{\"version\":1}suffix";
    assert(bench_parse(trailing, fields, 14) == 0);
    char unterminated[] = "{\"version\":1";
    assert(bench_parse(unterminated, fields, 14) == 0);
    char dangling[] = "{\"version\":1,}";
    assert(bench_parse(dangling, fields, 14) == 0);
    bench_limits_t limits = {1, 140, 40, 0};
    assert(bench_valid(limits, true));
    assert(!bench_valid(limits, false));
    limits.neutral_ms = 0;
    assert(!bench_valid(limits, true));
    limits.neutral_ms = 40;
    limits.duration_ms = 10000;
    assert(!bench_valid(limits, true));
    limits.duration_ms = 0;
    limits.intensity = 4;
    assert(!bench_valid(limits, true));
    assert(bench_ramp(0, 140) == 0);
    assert(bench_ramp(20, 120) == 500);
    assert(bench_ramp(40, 100) == 1000);
    assert(bench_ramp(120, 20) == 500);
    for (unsigned phase = 0; phase < 52; phase += 4) {
        assert(bench_phase_direction(phase) == 1);
        assert(bench_phase_direction(phase + 1) == 0);
        assert(bench_phase_direction(phase + 2) == -1);
        assert(bench_phase_direction(phase + 3) == 0);
    }
    assert(bench_execution(749, 0, SHIVER_LEASE_MS) == BENCH_RUNNING);
    assert(bench_execution(750, 0, SHIVER_LEASE_MS) == BENCH_WATCHDOG);
    for (int now = 0; now < 60000; now += 150) {
        assert(bench_execution(now, 0, now + SHIVER_LEASE_MS) == BENCH_RUNNING);
    }
    assert(bench_execution(60250, 0, 60000) == BENCH_WATCHDOG);
    assert(bench_execution(240, 240, 350) == BENCH_COMPLETE);

    rear_sensor_state_t rear = {.last_valid_ms = -1, .error = REAR_SENSOR_NOT_CONFIGURED};
    assert(rear_sensor_age_ms(&rear, 1000) == -1);
    rear_sensor_record_pulse(&rear, 5800, 1000);
    assert(rear.valid && rear.distance_cm == 100 && rear_sensor_fresh(&rear, 1000));
    rear_sensor_record_pulse(&rear, 6380, 1250);
    assert(rear.distance_cm == 105);
    rear_sensor_record_pulse(&rear, 1740, 1500);
    assert(rear.distance_cm == 100);
    assert(!rear_wall_detected(&rear, 1500, REAR_WALL_THRESHOLD_CM));
    assert(rear_wall_detected(&rear, 1500, 100));
    assert(!rear_sensor_fresh(&rear, 2251));
    rear_sensor_fail(&rear, REAR_SENSOR_ECHO_TIMEOUT);
    assert(!rear.valid && !rear_wall_detected(&rear, 1500, REAR_WALL_THRESHOLD_CM));
    assert(strcmp(rear_sensor_error_name(rear.error), "ECHO_TIMEOUT") == 0);
    rear_sensor_record_pulse(&rear, 0, 1750);
    assert(!rear.valid && rear.error == REAR_SENSOR_INVALID_RANGE);
    rear_sensor_record_pulse(&rear, 58, 2000);
    assert(!rear.valid && rear.error == REAR_SENSOR_INVALID_RANGE);
    rear_sensor_record_pulse(&rear, 24000, 2000);
    assert(!rear.valid && rear.error == REAR_SENSOR_INVALID_RANGE);

    rear_sensor_record_pulse(&rear, 5800, 3000);
    rear_approach_authorization_t verified = {true, true, true, true, false};
    rear_approach_authorization_t unverified = {false, true, true, true, false};
    rear_approach_authorization_t competing = {true, true, true, true, true};
    assert(rear_approach_safety(&rear, verified, 3000, 20, 100, 5000, 300, false, false, true, true) ==
        REAR_APPROACH_CONTINUE);
    assert(rear_approach_safety(&rear, verified, 3000, 100, 100, 5000, 300, false, false, true, true) ==
        REAR_APPROACH_STOP_WALL);
    assert(rear_approach_safety(&rear, verified, 3751, 20, 100, 5000, 300, false, false, true, true) ==
        REAR_APPROACH_STOP_STALE);
    rear_sensor_fail(&rear, REAR_SENSOR_ECHO_TIMEOUT);
    assert(rear_approach_safety(&rear, verified, 3000, 20, 100, 5000, 300, false, false, true, true) ==
        REAR_APPROACH_STOP_INVALID);
    rear_sensor_record_pulse(&rear, 5800, 4000);
    assert(rear_approach_safety(&rear, verified, 4000, 20, 5000, 5000, 300, false, false, true, true) ==
        REAR_APPROACH_STOP_TIMEOUT);
    assert(rear_approach_safety(&rear, verified, 4000, 20, 100, 5000, 0, false, false, true, true) ==
        REAR_APPROACH_STOP_LEASE);
    assert(rear_approach_safety(&rear, verified, 4000, 20, 100, 5000, 300, true, false, true, true) ==
        REAR_APPROACH_STOP_OPERATOR);
    assert(rear_approach_safety(&rear, verified, 4000, 20, 100, 5000, 300, false, true, true, true) ==
        REAR_APPROACH_STOP_FAULT);
    assert(rear_approach_safety(&rear, verified, 4000, 20, 100, 5000, 300, false, false, false, true) ==
        REAR_APPROACH_STOP_COMMUNICATION);
    assert(rear_approach_safety(&rear, verified, 4000, 20, 100, 5000, 300, false, false, true, false) ==
        REAR_APPROACH_STOP_IMPLAUSIBLE);
    assert(rear_approach_safety(&rear, unverified, 4000, 20, 100, 5000, 300, false, false, true, true) ==
        REAR_APPROACH_DISABLED);
    assert(rear_approach_safety(&rear, competing, 4000, 20, 100, 5000, 300, false, false, true, true) ==
        REAR_APPROACH_DISABLED);
}
