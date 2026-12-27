#ifndef ATLASMOD_MATH_H
#define ATLASMOD_MATH_H

#include <stdint.h>

int   am_is_finite(float x);
float am_sanitize(float x, float fallback);
float am_clampf(float x, float lo, float hi);
float am_lerpf(float a, float b, float t);
float am_sqrtf(float x);
float am_adc16_to_volts(uint16_t raw);
uint32_t am_ms_to_ticks(uint32_t ms, uint32_t tick_hz);
float am_interp_1d(const float *axis, const float *vals, int n, float x);
float am_interp_2d(const float *row_axis, int nrows,
                   const float *col_axis, int ncols,
                   const float *grid, float row_val, float col_val);

#endif /* ATLASMOD_MATH_H */
