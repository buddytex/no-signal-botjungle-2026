#pragma once

#include <stdbool.h>
#include <stdint.h>
#include <string.h>

#define BENCH_LEASE_MS 350
#define SHIVER_LEASE_MS 750

typedef struct {
    int intensity, pulse_ms, neutral_ms, duration_ms;
} bench_limits_t;

static inline bool bench_valid(bench_limits_t p, bool shiver)
{
    if (p.intensity < 1 || p.intensity > 3) return false;
    if (!shiver) return p.duration_ms >= 120 && p.duration_ms <= 600;
    return p.duration_ms == 0 &&
        p.pulse_ms >= 120 && p.pulse_ms <= 160 && p.pulse_ms % 20 == 0 &&
        p.neutral_ms >= 20 && p.neutral_ms <= 40 && p.neutral_ms % 20 == 0;
}

static inline int bench_ramp(int elapsed_ms, int remaining_ms)
{
    int edge = elapsed_ms < remaining_ms ? elapsed_ms : remaining_ms;
    return edge >= 40 ? 1000 : edge <= 0 ? 0 : edge * 25;
}

typedef enum { BENCH_RUNNING, BENCH_COMPLETE, BENCH_WATCHDOG } bench_execution_t;

static inline bench_execution_t bench_execution(int64_t now, int64_t end, int64_t lease)
{
    if ((end == 0 || lease < end) && now >= lease) return BENCH_WATCHDOG;
    return end != 0 && now >= end ? BENCH_COMPLETE : BENCH_RUNNING;
}

static inline int bench_phase_direction(unsigned phase)
{
    return phase % 2 ? 0 : phase % 4 == 2 ? -1 : 1;
}

/* V1 accepts a bounded flat JSON object with decimal integers and unescaped ASCII strings. */
typedef struct { char *key; char *value; bool quoted; } bench_field_t;
static inline unsigned bench_parse(char *p, bench_field_t *fields, unsigned capacity)
{
    unsigned count = 0;
    p += strspn(p, " \t\r\n");
    if (*p++ != '{') return 0;
    do {
        p += strspn(p, " \t\r\n");
        if (*p++ != '"' || count == capacity) return 0;
        char *key = p;
        p += strspn(p, "abcdefghijklmnopqrstuvwxyz_");
        if (p == key || *p != '"') return 0;
        *p++ = 0;
        p += strspn(p, " \t\r\n");
        if (*p++ != ':') return 0;
        p += strspn(p, " \t\r\n");
        bool quoted = *p == '"';
        if (quoted) p++;
        char *value = p;
        p += strspn(p, quoted ?
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-" : "0123456789");
        if (p == value || (quoted && *p != '"')) return 0;
        char delimiter = *p;
        if (delimiter == '\0') return 0;
        *p++ = 0;
        if (quoted || delimiter == ' ' || delimiter == '\t' || delimiter == '\r' || delimiter == '\n') {
            p += strspn(p, " \t\r\n");
            delimiter = *p;
            if (!delimiter) return 0;
            p++;
        }
        for (unsigned i = 0; i < count; i++) if (!strcmp(fields[i].key, key)) return 0;
        fields[count++] = (bench_field_t){key, value, quoted};
        if (delimiter == '}') return p[strspn(p, " \t\r\n")] == '\0' ? count : 0;
        if (delimiter != ',') return 0;
    } while (*p);
    return 0;
}
