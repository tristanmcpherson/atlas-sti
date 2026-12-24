#include "ri.h"

void ri_init_config(ri_state *s, int32_t cadence, int32_t required_permits, uint32_t max_session_ms)
{
    if (!s) return;
    s->cadence = cadence;
    s->required_permits = required_permits;
    s->max_session_ms = max_session_ms;
    s->phase = RI_LOCKED;
    s->since_ms = 0;
    s->last_ms = 0;
    s->last_serial = 0;
    s->last_cylinder = 0;
    s->next_cut = 1;
    s->remaining = 0;
    s->have_last = false;
}

void ri_init(ri_state *s, int32_t cadence)
{
    ri_init_config(s, cadence, RI_ALL_PERMITS, RI_DEFAULT_MAX_SESSION_MS);
}

static int32_t following(int32_t cylinder)
{
    switch (cylinder) {
    case 1: return 3;
    case 3: return 2;
    case 2: return 4;
    case 4: return 1;
    default: return 0;
    }
}

static ri_result lock(ri_state *s)
{
    s->phase = RI_LOCKED;
    s->since_ms = 0;
    s->remaining = 0;
    /* Retain next_cut. Repeated short sessions must not favor cylinder 1. */
    return (ri_result){ RI_LOCKED, false };
}

static bool valid(const ri_state *s, ri_event e)
{
    if (s->cadence != 5 && s->cadence != 9 && s->cadence != 13) return false;
    if (e.switch_on != 0 && e.switch_on != 1) return false;
    if ((e.permits & ~RI_ALL_PERMITS) != 0) return false;
    if ((e.permits & s->required_permits) != s->required_permits) return false;
    if (e.cylinder < 1 || e.cylinder > 4) return false;
    if (e.target_rpm < 650 || e.target_rpm > 1200) return false;
    if (e.coolant_c < RI_MIN_COOLANT_C || e.coolant_c > RI_MAX_COOLANT_C) return false;
    if (e.rpm < e.target_rpm - 100 || e.rpm > e.target_rpm + 300) return false;
    if (!s->have_last) return true;

    uint32_t dt = (uint32_t)(e.now_ms - s->last_ms);
    return dt >= 10 && dt <= 80
        && (uint32_t)(e.serial - s->last_serial) == 1
        && e.cylinder == following(s->last_cylinder);
}

ri_result ri_step(ri_state *s, ri_event e)
{
    if (!s) return (ri_result){ RI_LOCKED, false };
    bool healthy = valid(s, e);
    /* Even rejected samples establish the sequence for the following call. */
    s->last_ms = e.now_ms;
    s->last_serial = e.serial;
    s->last_cylinder = e.cylinder;
    s->have_last = true;
    if (!healthy) return lock(s);

    if (!e.switch_on) {
        if (s->phase != RI_READY && s->phase != RI_QUALIFY) {
            s->phase = RI_QUALIFY;
            s->since_ms = e.now_ms;
            s->remaining = 0;
        } else if (s->phase == RI_QUALIFY && (uint32_t)(e.now_ms - s->since_ms) >= 750) {
            s->phase = RI_READY;
        }
        return (ri_result){ s->phase, false };
    }

    if (s->phase == RI_READY) {
        s->phase = RI_WAIT;
        s->since_ms = e.now_ms;
        s->remaining = s->cadence - 1;
    } else if (s->phase != RI_WAIT && s->phase != RI_ACTIVE) {
        return lock(s);
    }
    if (s->max_session_ms != 0 && (uint32_t)(e.now_ms - s->since_ms) >= s->max_session_ms) {
        return lock(s);
    }

    if (s->phase == RI_WAIT && e.rpm >= e.target_rpm + 25) {
        s->phase = RI_ACTIVE;
    } else if (s->phase == RI_ACTIVE && e.rpm <= e.target_rpm - 25) {
        s->phase = RI_WAIT;
        s->remaining = s->cadence - 1;
    }
    if (s->phase != RI_ACTIVE) return (ri_result){ s->phase, false };

    if (s->remaining > 0) {
        --s->remaining;
    } else if (e.cylinder == s->next_cut) {
        s->next_cut = following(s->next_cut);
        s->remaining = s->cadence - 1;
        return (ri_result){ RI_ACTIVE, true };
    }
    return (ri_result){ RI_ACTIVE, false };
}
