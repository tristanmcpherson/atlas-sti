#include "ri.h"

#include <stdio.h>
#include <stdlib.h>

static unsigned long events;
static const int32_t order[] = { 1, 3, 2, 4 };
static const int32_t cadences[] = { 5, 9, 13 };

#define CHECK(condition) do { if (!(condition)) { \
    fprintf(stderr, "%s:%d failed: %s\n", __FILE__, __LINE__, #condition); \
    exit(1); \
} } while (0)

typedef struct {
    ri_state core;
    ri_event event;
    unsigned index;
} fixture;

static fixture start(int32_t cadence, unsigned index)
{
    /* Both counters wrap during initial qualification. */
    fixture f;
    ri_init(&f.core, cadence);
    f.event = (ri_event){ UINT32_MAX - 333u, UINT32_MAX - 7u, order[index], 0, RI_ALL_PERMITS,
                          925, 900, 85 };
    f.index = index;
    return f;
}

static ri_result tick(fixture *f, uint32_t spacing)
{
    ++events;
    ri_result result = ri_step(&f->core, f->event);
    f->event.now_ms += spacing;
    ++f->event.serial;
    f->index = (f->index + 1u) % 4u;
    f->event.cylinder = order[f->index];
    return result;
}

static void expect(fixture *f, ri_phase phase, bool cut)
{
    ri_result result = tick(f, 25);
    CHECK(result.phase == phase);
    CHECK(result.omit_fuel == cut);
}

static void ready(fixture *f)
{
    f->event.switch_on = 0;
    for (int i = 0; i < 30; ++i) expect(f, RI_QUALIFY, false);
    expect(f, RI_READY, false);
    f->event.switch_on = 1;
}

/* This fixture is poised to request its very first omission on the next tick. */
static void due(fixture *f)
{
    ready(f);
    for (int i = 0; i < 5; ++i) expect(f, RI_ACTIVE, false);
    CHECK(f->event.cylinder == 1);
}

static void activation(void)
{
    fixture f = start(5, 0);
    f.event.switch_on = 1;
    for (int i = 0; i < 100; ++i) expect(&f, RI_LOCKED, false);
    f.event.switch_on = 0;
    for (int i = 0; i < 29; ++i) expect(&f, RI_QUALIFY, false);
    CHECK(tick(&f, 24).phase == RI_QUALIFY);
    f.event.switch_on = 1;                       /* 749 ms */
    expect(&f, RI_LOCKED, false);
    ready(&f);
    f.event.switch_on = 0;
    for (int i = 0; i < 600; ++i) expect(&f, RI_READY, false);
    f.event.switch_on = 1;
    f.event.rpm = 924;
    expect(&f, RI_WAIT, false);
    f.event.rpm = 925;
    expect(&f, RI_ACTIVE, false);
    f.event.rpm = 876;
    expect(&f, RI_ACTIVE, false);
    f.event.rpm = 875;
    expect(&f, RI_WAIT, false);
    f.event.switch_on = 0;
    expect(&f, RI_QUALIFY, false);
    f.event.switch_on = 1;
    expect(&f, RI_LOCKED, false);
}

static void guards(void)
{
    for (int32_t mask = 0; mask < 2048; ++mask) {
        fixture f = start(5, 0);
        due(&f);
        f.event.permits = mask;
        bool valid = mask == RI_ALL_PERMITS;
        expect(&f, valid ? RI_ACTIVE : RI_LOCKED, valid);
        if (!valid) {
            f.event.permits = RI_ALL_PERMITS;
            expect(&f, RI_LOCKED, false);
            ready(&f);
        }
    }
    const int32_t bad_cadences[] = { INT32_MIN, -1, 0, 1, 4, 6, 7, 8, 10, 12, 14, INT32_MAX };
    for (unsigned i = 0; i < sizeof bad_cadences / sizeof *bad_cadences; ++i) {
        fixture f = start(bad_cadences[i], 0);
        for (int j = 0; j < 100; ++j) {
            f.event.switch_on = j >= 40;
            expect(&f, RI_LOCKED, false);
        }
    }
    for (int fault = 0; fault < 20; ++fault) {
        fixture f = start(5, 0);
        due(&f);
        switch (fault) {
        case 0:  f.event.switch_on = -1; break;
        case 1:  f.event.switch_on = 2; break;
        case 2:  f.event.cylinder = 0; break;
        case 3:  f.event.cylinder = 5; break;
        case 4:  f.event.cylinder = 4; break;     /* Repeated cylinder */
        case 5:  f.event.coolant_c = 74; break;
        case 6:  f.event.coolant_c = 111; break;
        case 7:  f.event.target_rpm = 649; f.event.rpm = 700; break;
        case 8:  f.event.target_rpm = 1201; f.event.rpm = 1300; break;
        case 9:  f.event.target_rpm = INT32_MIN; break;
        case 10: f.event.target_rpm = INT32_MAX; break;
        case 11: f.event.rpm = 799; break;
        case 12: f.event.rpm = 1201; break;
        case 13: --f.event.serial; break;
        case 14: ++f.event.serial; break;
        case 15: f.event.now_ms -= 16; break;    /* 9 ms */
        case 16: f.event.now_ms += 56; break;    /* 81 ms */
        case 17: f.event.now_ms -= 25; break;    /* 0 ms */
        case 18: f.event.now_ms -= 26; break;    /* Backwards */
        case 19: f.event.permits = -1; break;
        }
        expect(&f, RI_LOCKED, false);
        f.event.switch_on = 0;
        f.event.permits = RI_ALL_PERMITS;
        f.event.coolant_c = 85;
        f.event.target_rpm = 900;
        f.event.rpm = 925;
        /* Last cylinder participates in validation even if it was invalid. */
        if (fault >= 2 && fault <= 4) expect(&f, RI_LOCKED, false);
        expect(&f, RI_QUALIFY, false);
    }
    fixture edges = start(5, 0);
    edges.event.coolant_c = 75;
    edges.event.target_rpm = 650;
    edges.event.rpm = 550;
    ready(&edges);
    expect(&edges, RI_WAIT, false);
    edges.event.coolant_c = 110;
    edges.event.target_rpm = 1200;
    edges.event.rpm = 1500;
    expect(&edges, RI_ACTIVE, false);
}

static void cadence_and_phase(void)
{
    for (int c = 0; c < 3; ++c) {
        int32_t n = cadences[c];
        for (unsigned index = 0; index < 4; ++index) {
            for (uint32_t dt = 10; dt <= 80; dt += 70) {
                fixture f = start(n, index);
                ready(&f);
                unsigned count = 0;
                int previous = 0;
                for (int i = 1; i <= 120; ++i) {
                    int32_t cylinder = f.event.cylinder;
                    ri_result result = tick(&f, dt);
                    CHECK(result.phase == RI_ACTIVE);
                    if (!result.omit_fuel) continue;
                    CHECK(cylinder == order[count % 4u]);
                    if (count == 0) CHECK(i >= n && i <= n + 3);
                    else CHECK(i - previous == n);
                    previous = i;
                    ++count;
                }
                CHECK(count >= 8);
            }
        }
    }
}

static void interrupted(void)
{
    fixture f = start(5, 0);
    due(&f);
    expect(&f, RI_ACTIVE, true);
    for (int skip = 0; skip < 3; ++skip) expect(&f, RI_ACTIVE, false);
    f.event.rpm = 875;
    expect(&f, RI_WAIT, false);
    f.event.rpm = 925;
    /* After a pause the first four active events must always pass through. */
    for (int i = 0; i < 4; ++i) expect(&f, RI_ACTIVE, false);
    CHECK(f.event.cylinder == 3);
    expect(&f, RI_ACTIVE, true);
    for (unsigned session = 2; session < 34; ++session) {
        if (session % 2u == 0) {
            f.event.permits = 0;
            expect(&f, RI_LOCKED, false);
            f.event.permits = RI_ALL_PERMITS;
        }
        ready(&f);
        int distance = 0;
        for (;;) {
            int32_t cylinder = f.event.cylinder;
            ++distance;
            CHECK(distance <= 8);
            if (!tick(&f, 25).omit_fuel) continue;
            CHECK(distance >= 5);
            CHECK(cylinder == order[session % 4u]);
            break;
        }
    }
}

static void timeout(void)
{
    fixture f = start(5, 0);
    f.event.now_ms = UINT32_MAX - 1500u;       /* Wrap while active */
    ready(&f);
    for (int i = 0; i < 1000; ++i) {
        ri_result result = tick(&f, 10);
        CHECK(result.phase == RI_ACTIVE);
        CHECK(result.omit_fuel == (i > 0 && i % 5 == 0));
    }
    expect(&f, RI_LOCKED, false);               /* Due at exactly 10 seconds */
    expect(&f, RI_LOCKED, false);
    ready(&f);
    f.event.rpm = 900;
    for (int i = 0; i < 124; ++i) CHECK(tick(&f, 80).phase == RI_WAIT);
    CHECK(tick(&f, 79).phase == RI_WAIT);
    f.event.rpm = 925;
    expect(&f, RI_ACTIVE, false);               /* 9999 ms */
    expect(&f, RI_LOCKED, false);               /* WAIT never extended the lease */
}

/* Deterministic irregular traces complement the exact transition checks. */
static uint32_t random_u32(void)
{
    static uint32_t x = 0xAB13B051u;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    return x;
}

static void stress(void)
{
    for (int c = 0; c < 3; ++c) {
        int32_t n = cadences[c];
        fixture f = start(n, 0);
        int previous = -n;
        unsigned count = 0;
        bool on = false;
        for (int i = 0; i < 300000; ++i) {
            uint32_t x = random_u32();
            if (x % 128u == 0) on = !on;
            f.event.switch_on = on;
            f.event.permits = x % 307u ? RI_ALL_PERMITS : 0;
            f.event.rpm = x % 33u ? 930 : 870;
            ri_event before = f.event;
            ri_result result = tick(&f, 10u + (x % 71u));
            if (!result.omit_fuel) continue;
            CHECK(result.phase == RI_ACTIVE);
            CHECK(before.switch_on && before.permits == RI_ALL_PERMITS);
            CHECK(before.rpm == 930);
            CHECK(before.cylinder == order[count % 4u]);
            CHECK(i - previous >= n);
            previous = i;
            ++count;
        }
        CHECK(count > 1000);
    }
}

int main(void)
{
    activation();
    guards();
    cadence_and_phase();
    interrupted();
    timeout();
    stress();
    /* Street-idle mode: no brake pedal requirement, unlimited session, hot EJ257 coolant (103 C). */
    fixture street = start(5, 0);
    ri_init_config(&street.core, 5, RI_STREET_PERMITS, 0);
    street.event.permits = RI_STREET_PERMITS;
    street.event.coolant_c = 103;
    ready(&street);
    for (int i = 0; i < 2000; ++i) {
        ri_result r = tick(&street, 25);
        CHECK(r.phase == RI_ACTIVE);
    }
    printf("Passed %lu simulated events.\n", events);
    return 0;
}
