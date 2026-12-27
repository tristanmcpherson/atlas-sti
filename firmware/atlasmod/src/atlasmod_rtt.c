#include "atlasmod_engine.h"
#include "atlasmod_math.h"
#include <stddef.h>

static uint32_t crc32_update(uint32_t crc, const uint8_t *buf, uint32_t len) {
    /* 16-entry nibble table for IEEE CRC-32 (0xEDB88320): 4x faster on SH-2E, only 64 B Flash! */
    static const uint32_t kTbl[16] = {
        0x00000000u, 0x1DB71064u, 0x3B6E20C8u, 0x26D930ACu,
        0x76DC4190u, 0x6B6B51F4u, 0x4DB26158u, 0x5005713Cu,
        0xEDB88320u, 0xF00F9344u, 0xD6D6A3E8u, 0xCB61B38Cu,
        0x9B64C2B0u, 0x86D3D2D4u, 0xA00AE278u, 0xBDBDF21Cu
    };
    uint32_t i;
    for (i = 0u; i < len; ++i) {
        crc ^= (uint32_t)buf[i];
        crc = (crc >> 4) ^ kTbl[crc & 0x0Fu];
        crc = (crc >> 4) ^ kTbl[crc & 0x0Fu];
    }
    return crc;
}

uint32_t am_rtt_compute_crc32(const AtlasModRttRam *rtt) {
    uint32_t payload_off;
    uint32_t payload_len;
    const uint8_t *base;
    if (rtt == (const AtlasModRttRam *)0) return 0u;
    payload_off = (uint32_t)offsetof(AtlasModRttRam, live_boost_trim_kpa);
    payload_len = (uint32_t)sizeof(AtlasModRttRam) - payload_off;
    base = ((const uint8_t *)rtt) + payload_off;
    return ~crc32_update(0xFFFFFFFFu, base, payload_len);
}

int am_rtt_validate_tables(const AtlasModRttRam *rtt, uint32_t mask) {
    int r, c;
    if (rtt == (const AtlasModRttRam *)0 || rtt->magic != ATLASMOD_RTT_MAGIC) {
        return 0;
    }
    if ((mask & AM_RTT_TRIMS_ENABLE) != 0u) {
        if (!am_is_finite(rtt->live_boost_trim_kpa) ||
            rtt->live_boost_trim_kpa < -100.0f || rtt->live_boost_trim_kpa > 55.0f) return 0;
        if (!am_is_finite(rtt->live_wgdc_trim_pct) ||
            rtt->live_wgdc_trim_pct < -50.0f || rtt->live_wgdc_trim_pct > 30.0f) return 0;
        if (!am_is_finite(rtt->live_timing_trim_deg) ||
            rtt->live_timing_trim_deg < -15.0f || rtt->live_timing_trim_deg > 10.0f) return 0;
        if (!am_is_finite(rtt->live_fuel_trim_mult) ||
            rtt->live_fuel_trim_mult < 0.70f || rtt->live_fuel_trim_mult > 1.30f) return 0;
    }
    if ((mask & AM_RTT_VE_ENABLE) != 0u) {
        for (r = 0; r < AM_VE_RPM_BINS; ++r) {
            for (c = 0; c < AM_VE_MAP_BINS; ++c) {
                float v = rtt->ve_table_pct[r][c];
                if (!am_is_finite(v) || v < 25.0f || v > 165.0f) return 0;
            }
        }
    }
    if ((mask & AM_RTT_FLEX_SPK_ENABLE) != 0u) {
        for (r = 0; r < AM_FLEX_RPM_BINS; ++r) {
            for (c = 0; c < AM_FLEX_LOAD_BINS; ++c) {
                float v = rtt->flex_spark_delta_deg[r][c];
                if (!am_is_finite(v) || v < -15.0f || v > 15.0f) return 0;
            }
        }
    }
    return 1;
}

void am_rtt_init_shadow(const AtlasModConfig *cfg, AtlasModRttRam *rtt) {
    int r, c;
    if (rtt == (AtlasModRttRam *)0) return;

    rtt->magic = ATLASMOD_RTT_MAGIC;
    rtt->active_mask = 0u;
    rtt->revision_counter = 0u;
    rtt->commit_cmd = 0u;
    rtt->live_boost_trim_kpa = 0.0f;
    rtt->live_wgdc_trim_pct = 0.0f;
    rtt->live_timing_trim_deg = 0.0f;
    rtt->live_fuel_trim_mult = 1.0f;

    for (r = 0; r < AM_VE_RPM_BINS; ++r) {
        for (c = 0; c < AM_VE_MAP_BINS; ++c) {
            rtt->ve_table_pct[r][c] = cfg->ve_table_pct[r][c];
        }
    }
    for (r = 0; r < AM_FLEX_RPM_BINS; ++r) {
        for (c = 0; c < AM_FLEX_LOAD_BINS; ++c) {
            rtt->flex_spark_delta_deg[r][c] = cfg->flex_spark_delta_deg[r][c];
        }
    }
    rtt->payload_crc32 = 0u;
}

int am_rtt_is_valid(const AtlasModRttRam *rtt) {
    if (rtt == (const AtlasModRttRam *)0) return 0;
    if (rtt->magic != ATLASMOD_RTT_MAGIC) return 0;
    if (rtt->active_mask == 0u) return 1;
    /* Verify live trims remain finite whenever RTT is active */
    if ((rtt->active_mask & AM_RTT_TRIMS_ENABLE) != 0u) {
        if (!am_is_finite(rtt->live_boost_trim_kpa) ||
            !am_is_finite(rtt->live_wgdc_trim_pct) ||
            !am_is_finite(rtt->live_timing_trim_deg) ||
            !am_is_finite(rtt->live_fuel_trim_mult)) {
            return 0;
        }
    }
    return 1;
}

int am_rtt_commit(AtlasModRttRam *rtt, uint32_t expected_rev,
                  uint32_t new_mask, uint32_t expected_crc) {
    uint32_t calc_crc;
    uint32_t clean_mask = new_mask & (AM_RTT_VE_ENABLE | AM_RTT_FLEX_SPK_ENABLE |
                                      AM_RTT_TRIMS_ENABLE | AM_RTT_AUTOVE_ARMED);
    if (rtt == (AtlasModRttRam *)0 || rtt->magic != ATLASMOD_RTT_MAGIC) return 0;
    if (expected_rev != rtt->revision_counter) return 0;
    if (!am_rtt_validate_tables(rtt, clean_mask)) return 0;
    calc_crc = am_rtt_compute_crc32(rtt);
    if (calc_crc != expected_crc) return 0;

    rtt->payload_crc32 = calc_crc;
    rtt->active_mask = clean_mask;
    rtt->revision_counter++;
    rtt->commit_cmd = 0u;
    return 1;
}

void am_rtt_disarm(AtlasModRttRam *rtt) {
    if (rtt == (AtlasModRttRam *)0 || rtt->magic != ATLASMOD_RTT_MAGIC) return;
    rtt->active_mask = 0u;
    rtt->revision_counter++;
    rtt->commit_cmd = 0u;
}
