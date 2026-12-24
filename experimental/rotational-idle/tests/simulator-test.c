/* Freestanding unit test, runs on the GNU SH processor simulator only. */
#include "ri.h"

static unsigned cylinder_at(unsigned event)
{
    static const unsigned order[4] = {1,3,2,4};
    return order[event & 3u];
}

static ri_event at(unsigned event, int on)
{
    /* Deliberately cross both 32-bit wraps during the simulated run. */
    return (ri_event){ UINT32_MAX-850u + 30u * event, UINT32_MAX-60u + event,
        (int32_t)cylinder_at(event), on, RI_ALL_PERMITS, 1000, 950, 85 };
}

static int steady(int n)
{
    ri_state s;
    ri_init(&s, n);
    unsigned skips = 0;
    unsigned due = (26u + (unsigned)n - 1u + 3u) & ~3u;
    for (unsigned i = 0; i < 400; ++i) {
        ri_event e = at(i, i >= 26);
        ri_result result = ri_step(&s, e);
        ri_phase expected = i < 25 ? RI_QUALIFY : i == 25 ? RI_READY :
            i < 360 ? RI_ACTIVE : RI_LOCKED;
        if (result.phase != expected) return 1;
        if (result.omit_fuel != (i == due && i < 360)) return 2;
        if (result.omit_fuel) {
            if (e.cylinder != (int32_t)cylinder_at(skips++)) return 3;
            due += (unsigned)n;
        }
    }
    if (skips < 20) return 4;
    return 0;
}

static int drop(int permit)
{
    ri_state s;
    ri_init(&s, 5);
    /* The missing permit is inserted at the event due for the very first omission. */
    for (unsigned i = 0; i < 101; ++i) {
        ri_event e = at(i, (i >= 26 && i < 50) || i >= 76);
        if (i == 32) e.permits &= ~permit;
        ri_result r = ri_step(&s, e);
        if (i < 50 && r.omit_fuel) return 5;
        if (i >= 32 && i < 50 && r.phase != RI_LOCKED) return 6;
        if (i == 75 && r.phase != RI_READY) return 7;
        if (i == 80 && (!r.omit_fuel || e.cylinder != 1)) return 8;
    }
    return 0;
}

int test_main(void)
{
#ifdef FAIL_CONTROL
    return 43;
#else
    for (int n = 5; n <= 13; n += 4) {
        int status = steady(n);
        if (status) return status;
    }
    for (int permit = 1; permit <= RI_ALL_PERMITS; permit *= 2) {
        int status = drop(permit);
        if (status) return status;
    }
    ri_state s;
    ri_init(&s, 5);
    for (unsigned i = 0; i < 200; ++i) {
        ri_result result = ri_step(&s, at(i, 1));
        if (result.phase != RI_LOCKED || result.omit_fuel) return 9;
    }
    return 0;
#endif
}
