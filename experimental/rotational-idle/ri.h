#ifndef ATLAS_RI_H
#define ATLAS_RI_H

/* Freestanding SH-2E-safe four-cylinder rotational-idle event model.
 * No hardware I/O, libc heap, struct-by-value init, or background timer. */
#include <stdbool.h>
#include <stdint.h>

enum ri_permit {
    RI_RUNNING         = 1 << 0,
    RI_SYNCHRONIZED    = 1 << 1,
    RI_FRESH           = 1 << 2,
    RI_FAULT_FREE      = 1 << 3,
    RI_STATIONARY      = 1 << 4,
    RI_NEUTRAL         = 1 << 5,
    RI_IDLE            = 1 << 6,
    RI_PEDAL_RELEASED  = 1 << 7,
    RI_FACTORY_FUEL    = 1 << 8,
    RI_BRAKE_APPLIED   = 1 << 9,
    RI_ALL_PERMITS     = 1023,
    RI_STREET_PERMITS  = (1023 & ~(1 << 9))
};

enum {
    RI_MIN_COOLANT_C          = 75,
    RI_MAX_COOLANT_C          = 110,  /* EJ257 fans cycle at 101-103 C */
    RI_DEFAULT_MAX_SESSION_MS = 10000
};

typedef struct {
    uint32_t now_ms;
    uint32_t serial;
    int32_t cylinder;
    int32_t switch_on;  /* Require exactly 0 or 1, never coerce a bad sample. */
    int32_t permits;
    int32_t rpm;
    int32_t target_rpm;
    int32_t coolant_c;
} ri_event;

typedef enum { RI_LOCKED, RI_QUALIFY, RI_READY, RI_WAIT, RI_ACTIVE } ri_phase;

typedef struct {
    ri_phase phase;
    bool omit_fuel;  /* Only a simulated request for the current event. */
} ri_result;

/* Caller-owned static-RAM-safe state. Initialize via ri_init() or ri_init_config(). */
typedef struct {
    int32_t cadence;
    int32_t required_permits;
    uint32_t max_session_ms;  /* 0 = continuous (no session timeout) */
    ri_phase phase;
    uint32_t since_ms;
    uint32_t last_ms;
    uint32_t last_serial;
    int32_t last_cylinder;
    int32_t next_cut;
    int32_t remaining;
    bool have_last;
} ri_state;

void ri_init(ri_state *state, int32_t cadence);
void ri_init_config(ri_state *state, int32_t cadence, int32_t required_permits, uint32_t max_session_ms);
ri_result ri_step(ri_state *state, ri_event event);

#endif
