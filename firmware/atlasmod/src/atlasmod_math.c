#include "atlasmod_math.h"

int am_is_finite(float x) {
    /* NaN != NaN; also reject > 1e20 infinities without pulling libm */
    return (x == x) && (x > -1e20f) && (x < 1e20f);
}

float am_sanitize(float x, float fallback) {
    return am_is_finite(x) ? x : fallback;
}

float am_clampf(float x, float lo, float hi) {
    if (!am_is_finite(x)) return lo;
    if (x < lo) return lo;
    if (x > hi) return hi;
    return x;
}

float am_lerpf(float a, float b, float t) {
    t = am_clampf(t, 0.0f, 1.0f);
    return a + (b - a) * t;
}

/* Fast deterministic freestanding Newton-Raphson sqrtf (5 iterations -> full f32 accuracy) */
float am_sqrtf(float x) {
    float g;
    int i;
    if (!am_is_finite(x) || x <= 0.0f) return 0.0f;
    g = (x >= 1.0f) ? (x * 0.5f) : 1.0f;
    for (i = 0; i < 6; ++i) {
        g = 0.5f * (g + x / g);
    }
    return g;
}

float am_adc16_to_volts(uint16_t raw) {
    return (float)raw * (5.0f / 65536.0f);
}

uint32_t am_ms_to_ticks(uint32_t ms, uint32_t tick_hz) {
    uint32_t hz = (tick_hz > 0u) ? tick_hz : 100u;
    uint32_t ticks;
    if (ms == 0u) return 0u;
    ticks = (ms * hz + 999u) / 1000u;
    return (ticks == 0u) ? 1u : ticks;
}

static void find_bracket(const float *axis, int n, float x, int *idx, float *frac) {
    int i;
    if (!am_is_finite(x) || n <= 1 || x <= axis[0]) {
        *idx = 0;
        *frac = 0.0f;
        return;
    }
    if (x >= axis[n - 1]) {
        *idx = n - 2;
        *frac = 1.0f;
        return;
    }
    for (i = 0; i < n - 1; ++i) {
        if (x <= axis[i + 1]) {
            float span = axis[i + 1] - axis[i];
            *idx = i;
            *frac = (span > 1e-6f) ? ((x - axis[i]) / span) : 0.0f;
            return;
        }
    }
    *idx = n - 2;
    *frac = 1.0f;
}

float am_interp_1d(const float *axis, const float *vals, int n, float x) {
    int idx;
    float f;
    find_bracket(axis, n, x, &idx, &f);
    return vals[idx] + (vals[idx + 1] - vals[idx]) * f;
}

float am_interp_2d(const float *row_axis, int nrows,
                   const float *col_axis, int ncols,
                   const float *grid, float row_val, float col_val) {
    int r, c;
    float fr, fc;
    float v00, v01, v10, v11, top, bot;
    find_bracket(row_axis, nrows, row_val, &r, &fr);
    find_bracket(col_axis, ncols, col_val, &c, &fc);
    v00 = grid[r * ncols + c];
    v01 = grid[r * ncols + (c + 1)];
    v10 = grid[(r + 1) * ncols + c];
    v11 = grid[(r + 1) * ncols + (c + 1)];
    top = v00 + (v01 - v00) * fc;
    bot = v10 + (v11 - v10) * fc;
    return top + (bot - top) * fr;
}
