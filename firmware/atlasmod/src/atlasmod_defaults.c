#include "atlasmod_engine.h"
#include "atlasmod_nextgen.h"
#include "atlasmod_physics.h"
#include "atlasmod_math.h"

static void zero_bytes(void *ptr, uint32_t n) {
    uint8_t *p = (uint8_t *)ptr;
    uint32_t i;
    for (i = 0; i < n; ++i) p[i] = 0u;
}

static void copy_bytes(void *dst, const void *src, uint32_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    uint32_t i;
    for (i = 0; i < n; ++i) d[i] = s[i];
}

static void debounce_switch(uint8_t raw, uint32_t req_ticks, uint8_t *cnt, uint8_t *settled) {
    uint8_t r = (raw != 0u) ? 1u : 0u;
    if (req_ticks <= 1u) {
        *settled = r;
        *cnt = 0u;
        return;
    }
    if (r != *settled) {
        (*cnt)++;
        if ((uint32_t)(*cnt) >= req_ticks) {
            *settled = r;
            *cnt = 0u;
        }
    } else {
        *cnt = 0u;
    }
}

void am_config_defaults(AtlasModConfig *cfg) {
    int r, c;
    static const float kRpm16[16] = {
        500, 750, 1000, 1500, 2000, 2500, 3000, 3500,
        4000, 4500, 5000, 5500, 6000, 6500, 7000, 7500
    };
    static const float kMap16[16] = {
        20, 35, 50, 65, 80, 100, 125, 155,
        185, 215, 245, 275, 305, 335, 365, 400
    };
    static const float kLoad16[16] = {
        0.2f, 0.4f, 0.6f, 0.8f, 1.0f, 1.2f, 1.4f, 1.6f,
        1.8f, 2.0f, 2.2f, 2.5f, 2.8f, 3.1f, 3.5f, 4.0f
    };
    static const float kHybRpm[8] = { 800, 1200, 1800, 2500, 3200, 4000, 5000, 6500 };
    static const float kHybMap[8] = { 30, 50, 70, 90, 110, 140, 180, 250 };
    static const float kAvcsRpm[8]  = { 800, 1500, 2400, 3200, 4000, 5000, 6000, 7200 };
    static const float kAvcsLoad[8] = { 0.3f, 0.6f, 1.0f, 1.4f, 1.8f, 2.4f, 3.0f, 3.8f };

    zero_bytes(cfg, (uint32_t)sizeof(*cfg));
    cfg->magic = ATLASMOD_MAGIC;
    cfg->abi_version = ATLASMOD_ABI_VERSION;
    /* Conservative safe defaults:
     * Automatic throttle (Auto-Blip), Launch/FFS/Rolling/Burble/ALS/RI, and Map-Switch
     * are DISABLED by default until switches & actuators are bench-verified! */
    cfg->feature_mask = AM_FEAT_SPEED_DENSITY | AM_FEAT_FLEX_FUEL |
                        AM_FEAT_FLEX_EXTENDED | AM_FEAT_KNOCK_CEL |
                        AM_FEAT_FAILSAFES | AM_FEAT_RTT | AM_FEAT_FP_COMP;
    cfg->tick_hz = 100u;
    cfg->switch_debounce_ms = 20u; /* Unified 20 ms debounce in both host and flashed configs (M3) */

    /* 1. Speed Density & Hybrid */
    cfg->sd_k_const = 0.07134f;
    cfg->sd_charge_ect_weight = 0.10f;
    cfg->sd_baro_ref_kpa = 101.325f;
    cfg->sd_baro_ve_slope = 0.0f;
    cfg->sd_maf_floor_gps = 0.50f;
    cfg->sd_maf_ceil_gps = 650.0f;
    for (r = 0; r < AM_VE_RPM_BINS; ++r) {
        cfg->ve_rpm_axis[r] = kRpm16[r];
        cfg->flex_rpm_axis[r] = kRpm16[r];
        for (c = 0; c < AM_VE_MAP_BINS; ++c) {
            cfg->ve_map_kpa_axis[c] = kMap16[c];
            cfg->flex_load_axis[c] = kLoad16[c];
            cfg->ve_table_pct[r][c] = 58.0f + (float)c * 2.8f + ((r >= 5 && r <= 11) ? 6.0f : 0.0f);
            cfg->flex_spark_delta_deg[r][c] = (c >= 6 && r >= 4) ? 4.5f : 0.0f;
        }
    }
    for (r = 0; r < AM_HYBRID_RPM_BINS; ++r) {
        cfg->hybrid_rpm_axis[r] = kHybRpm[r];
        cfg->avcs_rpm_axis[r] = kAvcsRpm[r];
        for (c = 0; c < AM_HYBRID_MAP_BINS; ++c) {
            cfg->hybrid_map_kpa_axis[c] = kHybMap[c];
            cfg->avcs_load_axis[c] = kAvcsLoad[c];
            cfg->hybrid_sd_weight[r][c] = (kHybMap[c] >= 110.0f || kHybRpm[r] >= 3200.0f) ? 1.0f
                                        : (kHybMap[c] <= 70.0f && kHybRpm[r] <= 1800.0f) ? 0.0f : 0.5f;
            cfg->flex_avcs_in_delta_deg[r][c] = (r >= 2 && r <= 5 && c >= 3) ? 3.0f : 0.0f;
            cfg->flex_avcs_ex_delta_deg[r][c] = (r >= 3 && r <= 5 && c >= 4) ? 1.5f : 0.0f;
        }
    }

    /* 2. Analog Input Router */
    cfg->in_ethanol = AM_IN_TGV_L;
    cfg->in_fuel_pressure = AM_IN_TGV_R;
    cfg->in_oil_pressure = AM_IN_NONE;
    cfg->in_wideband = AM_IN_NONE;
    cfg->in_meth_flow = AM_IN_NONE;
    cfg->in_aux_switch = AM_IN_NONE;

    /* 3. Flex Fuel (stock MAP ceiling aware: 239 kPa E10 / 270 kPa E85 until 4-bar MAP calibrated) */
    cfg->eth_v_min = 0.50f;
    cfg->eth_v_max = 4.50f;
    cfg->eth_fault_lo_v = 0.25f;
    cfg->eth_fault_hi_v = 4.75f;
    cfg->eth_fault_default_pct = 10.0f;
    cfg->eth_e0_ipw_mult = 1.000f;
    cfg->eth_e100_ipw_mult = 1.428f;
    cfg->eth_e10_boost_kpa = 239.0f;
    cfg->eth_e85_boost_kpa = 270.0f;
    cfg->eth_e85_wgdc_add_pct = 6.0f;
    cfg->eth_e85_pol_mult = 1.03f;
    cfg->eth_e85_crank_mult = 1.50f;
    cfg->eth_e85_tipin_mult = 1.20f;

    /* 4. Multi-Map Switching & Valet (preserves OEM 6700 RPM rev limit by default - H10!) */
    cfg->map_switch_source = AM_MAPSW_SIDRIVE;
    cfg->feedback_mode = AM_FEEDBACK_CEL;
    cfg->default_slot = 1u;
    cfg->pin_length = 0u;
    cfg->pin_code[0] = 2u; cfg->pin_code[1] = 1u; cfg->pin_code[2] = 2u; cfg->pin_code[3] = 3u;

    cfg->slots[0].boost_cap_kpa = 198.0f;
    cfg->slots[0].wgdc_cap_pct = 45.0f;
    cfg->slots[0].timing_offset_deg = -1.0f;
    cfg->slots[0].pol_fuel_mult = 1.0f;
    cfg->slots[0].dbw_cap_pct = 85.0f;
    cfg->slots[0].rev_limit_rpm = 6500.0f;
    cfg->slots[0].valet_flag = 0u;

    cfg->slots[1].boost_cap_kpa = 239.0f;
    cfg->slots[1].wgdc_cap_pct = 80.0f;
    cfg->slots[1].timing_offset_deg = 0.0f;
    cfg->slots[1].pol_fuel_mult = 1.0f;
    cfg->slots[1].dbw_cap_pct = 100.0f;
    cfg->slots[1].rev_limit_rpm = 6700.0f;
    cfg->slots[1].valet_flag = 0u;

    cfg->slots[2].boost_cap_kpa = 270.0f;
    cfg->slots[2].wgdc_cap_pct = 100.0f;
    cfg->slots[2].timing_offset_deg = 0.0f;
    cfg->slots[2].pol_fuel_mult = 1.0f;
    cfg->slots[2].dbw_cap_pct = 100.0f;
    cfg->slots[2].rev_limit_rpm = 6700.0f;
    cfg->slots[2].valet_flag = 0u;

    cfg->slots[3].boost_cap_kpa = 138.0f;
    cfg->slots[3].wgdc_cap_pct = 0.0f;
    cfg->slots[3].timing_offset_deg = -2.0f;
    cfg->slots[3].pol_fuel_mult = 1.0f;
    cfg->slots[3].dbw_cap_pct = 30.0f;
    cfg->slots[3].rev_limit_rpm = 3200.0f;
    cfg->slots[3].valet_flag = 1u;

    /* 5. Boost-by-Gear & Traction */
    cfg->gear_boost_cap_kpa[0] = 212.0f;
    cfg->gear_boost_cap_kpa[1] = 245.0f;
    cfg->gear_boost_cap_kpa[2] = 270.0f;
    cfg->gear_boost_cap_kpa[3] = 270.0f;
    cfg->gear_boost_cap_kpa[4] = 260.0f;
    cfg->gear_boost_cap_kpa[5] = 245.0f;
    for (r = 0; r < AM_GEARS; ++r) {
        cfg->gear_wgdc_cap_pct[r] = (r == 0) ? 65.0f : (r == 1) ? 85.0f : 100.0f;
        cfg->gear_rev_limit_rpm[r] = 6700.0f;
    }
    cfg->traction_max_accel_kph_s = 38.0f;
    cfg->traction_gain_kpa = 3.5f;
    cfg->traction_max_pull_kpa = 50.0f;

    /* 6. Launch Control */
    cfg->lc_cut_mode = AM_CUT_HYBRID;
    cfg->lc_cruise_adjust = 1u;
    cfg->lc_rpm_default = 4800.0f;
    cfg->lc_rpm_min = 3200.0f;
    cfg->lc_rpm_max = 6000.0f;
    cfg->lc_rpm_step = 100.0f;
    cfg->lc_hyst_rpm = 150.0f;
    cfg->lc_max_vss_kph = 5.0f;
    cfg->lc_min_tps_pct = 50.0f;
    cfg->lc_timing_retard_deg = -12.0f;
    cfg->lc_fuel_mult = 1.12f;
    cfg->lc_wgdc_hold_pct = 80.0f;

    /* 7. Flat-Foot Shifting */
    cfg->ffs_cut_mode = AM_CUT_HYBRID;
    cfg->ffs_dynamic_mode = 1u;
    cfg->ffs_fixed_rpm = 5400.0f;
    cfg->ffs_rpm_drop = 1400.0f;
    cfg->ffs_min_rpm = 3800.0f;
    cfg->ffs_min_vss_kph = 10.0f;
    cfg->ffs_min_tps_pct = 75.0f;
    cfg->ffs_hyst_rpm = 120.0f;
    cfg->ffs_timing_retard_deg = -8.0f;
    cfg->ffs_fuel_mult = 1.08f;
    cfg->ffs_max_hold_ms = 1500u;

    /* 8. Rolling Launch */
    cfg->rolling_trigger = 0u;
    cfg->rolling_cut_mode = AM_CUT_HYBRID;
    cfg->rolling_min_vss_kph = 25.0f;
    cfg->rolling_min_tps_pct = 65.0f;
    cfg->rolling_min_rpm = 3200.0f;
    cfg->rolling_rpm_offset = 0.0f;
    cfg->rolling_hyst_rpm = 120.0f;
    cfg->rolling_timing_retard_deg = -15.0f;
    cfg->rolling_fuel_mult = 1.14f;
    cfg->rolling_wgdc_hold_pct = 85.0f;
    cfg->rolling_max_ms = 4000u;

    /* 9. Auto-Blip (disabled by default; when enabled, works in all SI-Drive modes via mask) */
    cfg->blip_mode_mask = 0x07u;
    cfg->blip_require_brake = 1u;
    cfg->blip_min_vss_kph = 15.0f;
    cfg->blip_min_rpm = 1800.0f;
    cfg->blip_max_rpm = 5800.0f;
    cfg->blip_max_tps_pct = 10.0f;
    cfg->blip_base_dbw_pct = 32.0f;
    cfg->blip_rpm_gain_pct = 4.0f;
    cfg->blip_duration_ms = 240u;

    /* 10. Overrun Burble */
    cfg->burble_min_rpm = 2400.0f;
    cfg->burble_max_rpm = 6000.0f;
    cfg->burble_max_tps_pct = 2.5f;
    cfg->burble_min_ect_c = 70.0f;
    cfg->burble_timing_deg = -12.0f;
    cfg->burble_fuel_mult = 1.04f;
    cfg->burble_max_ms = 1500u;

    /* 11. Rotational Idle & Rally ALS */
    cfg->ri_cadence = 5u;
    cfg->ri_trigger = 0u;
    cfg->als_trigger = 0u;
    cfg->ri_target_rpm = 950.0f;
    cfg->ri_dbw_bypass_pct = 14.0f;
    cfg->ri_min_ect_c = 75.0f;
    cfg->ri_max_ect_c = 100.0f;
    cfg->ri_qualify_ms = 750u;
    cfg->ri_max_active_ms = 10000u;

    cfg->als_min_rpm = 2800.0f;
    cfg->als_max_tps_pct = 8.0f;
    cfg->als_min_vss_kph = 10.0f;
    cfg->als_max_ect_c = 98.0f;
    cfg->als_dbw_crack_pct = 22.0f;
    cfg->als_timing_retard_deg = -22.0f;
    cfg->als_fuel_mult = 1.18f;
    cfg->als_max_active_ms = 3000u;
    cfg->als_cooldown_ms = 5000u;

    /* 12. Fuel Pressure & Multi-Sensor Failsafes (reachable with stock MAP calibration - H10!) */
    cfg->fp_is_gauge = 0u;
    cfg->fp_v_min = 0.50f;
    cfg->fp_v_max = 4.50f;
    cfg->fp_kpa_min = 101.3f;
    cfg->fp_kpa_max = 791.0f;
    cfg->fp_offset_kpa = 0.0f;
    cfg->fp_ref_diff_kpa = 400.0f;
    cfg->fp_boost_gate_kpa = 160.0f;
    cfg->fp_rpm_gate = 3000.0f;
    cfg->fp_min_diff_kpa = 300.0f;
    cfg->fp_debounce_ms = 60u;
    cfg->fp_cut_boost_kpa = 138.0f;

    cfg->map_overboost_kpa = 280.0f; /* Reachable under stock 303.7 kPa MAP; raise only with 3/4-bar cal */
    cfg->knock_cel_fbkc_deg = -2.1f;
    cfg->knock_cel_flkc_deg = -2.1f;
    cfg->knock_cel_iam_min = 0.85f;
    cfg->knock_severe_fbkc_deg = -4.2f;
    cfg->knock_severe_iam_min = 0.65f;

    cfg->wb_v_min = 0.0f;
    cfg->wb_v_max = 5.0f;
    cfg->wb_lambda_min = 0.68f;
    cfg->wb_lambda_max = 1.36f;
    cfg->wb_lean_gate_kpa = 170.0f;
    cfg->wb_lean_max_lambda = 0.88f;
    cfg->wb_lean_ms = 100u;

    cfg->meth_gate_kpa = 180.0f;
    cfg->meth_min_v = 1.50f;
    cfg->meth_ms = 100u;

    cfg->oil_v_min = 0.50f;
    cfg->oil_v_max = 4.50f;
    cfg->oil_kpa_max = 1000.0f;
    cfg->oil_rpm_gate = 2500.0f;
    cfg->oil_min_kpa = 180.0f;
    cfg->oil_ms = 150u;

    cfg->overheat_ect_c = 106.0f;
    cfg->overheat_iat_c = 72.0f;
    cfg->overheat_rev_limit = 4200.0f;
    cfg->overheat_boost_kpa = 138.0f;

    /* Preserve actual OEM AE5R100V / AE5R200V rev limits by default (H10!) */
    cfg->stock_rev_cut_rpm = 6700.0f;
    cfg->stock_rev_resume_rpm = 6600.0f;
}

#if defined(__GNUC__)
typedef uint32_t __attribute__((__may_alias__)) am_alias_u32_t;
#else
typedef uint32_t am_alias_u32_t;
#endif

static void publish_telemetry_failsafe(AtlasModTelemetry *dst, const AtlasModTelemetry *src) {
    /* Atomic 32-bit word-aligned preemption-safe publish ordering (H-01 fix — zero torn DBW window!):
     *  - Increasing DBW under fuel cut: assert status_flags (word 3) FIRST, dbw_override_pct (word 26) LAST!
     *  - Decreasing/zeroing DBW or releasing fuel cut: write dbw_override_pct (word 26) FIRST before touching
     *    status_flags (word 3), so withdrawing AM_STAT_PRELOAD_ACTIVE on a drain tick NEVER leaves the previous
     *    open DBW override visible to an interrupting am_hook_dbw reader!
     *  - magic (word 0) is written LAST during cold/warm init so readers never see unseeded rev limits (M1)! */
    volatile am_alias_u32_t *dw = (volatile am_alias_u32_t *)(void *)dst;
    const am_alias_u32_t *sw = (const am_alias_u32_t *)(const void *)src;
    uint32_t n_words = (uint32_t)(sizeof(*dst) / sizeof(uint32_t));
    uint32_t w_magic = 0u; /* offset 0: magic */
    uint32_t w_stat  = 3u; /* offset 12: status_flags */
    uint32_t w_dbw   = 26u;/* offset 104: dbw_override_pct */
    uint32_t i;
    int next_cut = ((src->status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u);
    int raising_dbw = (src->dbw_override_pct > dst->dbw_override_pct);

    if (next_cut && raising_dbw) {
        dw[w_stat] = sw[w_stat];
        for (i = 1u; i < n_words; ++i) {
            if (i != w_stat && i != w_dbw) dw[i] = sw[i];
        }
        dw[w_dbw] = sw[w_dbw];
    } else {
        dw[w_dbw] = sw[w_dbw];
        for (i = 1u; i < n_words; ++i) {
            if (i != w_stat && i != w_dbw) dw[i] = sw[i];
        }
        dw[w_stat] = sw[w_stat];
    }
    dw[w_magic] = sw[w_magic];
}

void am_init(const AtlasModConfig *cfg, AtlasModRuntime *rt,
             AtlasModTelemetry *tel, AtlasModRttRam *rtt) {
    AtlasModTelemetry init_tel;
    zero_bytes(rt, (uint32_t)sizeof(*rt));
    zero_bytes(&init_tel, (uint32_t)sizeof(init_tel));

    rt->active_slot = (cfg->default_slot < AM_MAP_SLOTS) ? cfg->default_slot : 0u;
    rt->live_launch_rpm = cfg->lc_rpm_default;
    rt->pin_unlocked = (cfg->pin_length == 0u || (cfg->feature_mask & AM_FEAT_VALET_PIN) == 0u) ? 1u : 0u;
    rt->ri_next_cyl = 1u;

    init_tel.magic = ATLASMOD_MAGIC;
    init_tel.abi_version = ATLASMOD_ABI_VERSION;
    init_tel.active_map_slot = rt->active_slot;
    init_tel.active_mode = AM_MODE_NORMAL;
    init_tel.pin_unlocked = rt->pin_unlocked;
    init_tel.launch_rpm_target = rt->live_launch_rpm;
    init_tel.active_rev_cut_rpm = cfg->stock_rev_cut_rpm;
    init_tel.active_rev_resume_rpm = cfg->stock_rev_resume_rpm;
    init_tel.boost_cap_kpa = cfg->eth_e10_boost_kpa;
    init_tel.wgdc_cap_pct = 100.0f;
    init_tel.dbw_cap_pct = 100.0f;
    init_tel.fuel_mult = 1.0f;
    init_tel.fp_comp_mult = 1.0f;

    /* M1 fix: publish pre-populated init_tel atomically so active_rev_cut_rpm NEVER passes through 0.0f! */
    publish_telemetry_failsafe(tel, &init_tel);

    if (rtt != (AtlasModRttRam *)0) {
        am_rtt_init_shadow(cfg, rtt);
    }
}

/* Idempotent safety limit enforcement (can run both before and after NextGen control without double-stepping CEL!) */
static void enforce_safety_limits_only(const AtlasModConfig *cfg, AtlasModTelemetry *tel) {
    if ((tel->fault_flags & AM_FAULT_KNOCK_WARN) != 0u) {
        tel->status_flags |= AM_STAT_CEL_BLINK_REQ;
    }

    if ((tel->fault_flags & (AM_FAULT_FP_LOW_ACTIVE | AM_FAULT_FP_LOW_LATCHED |
                             AM_FAULT_MAP_OVERBOOST | AM_FAULT_MAP_SENSOR |
                             AM_FAULT_ETHANOL_SENSOR | AM_FAULT_WB_LEAN |
                             AM_FAULT_METH_FLOW | AM_FAULT_OIL_PRESSURE |
                             AM_FAULT_KNOCK_SEVERE | AM_FAULT_EGT_OVERTEMP |
                             AM_FAULT_CAN_TIMEOUT)) != 0u) {
        if (tel->boost_cap_kpa > cfg->fp_cut_boost_kpa) {
            tel->boost_cap_kpa = cfg->fp_cut_boost_kpa;
        }
        tel->wgdc_cap_pct = 0.0f;
        tel->status_flags |= AM_STAT_CEL_BLINK_REQ;
    }

    if ((tel->fault_flags & (AM_FAULT_OVERHEAT_ECT | AM_FAULT_OVERHEAT_IAT |
                             AM_FAULT_MAP_SENSOR)) != 0u) {
        if (tel->boost_cap_kpa > cfg->overheat_boost_kpa) {
            tel->boost_cap_kpa = cfg->overheat_boost_kpa;
        }
        if (tel->active_rev_cut_rpm > cfg->overheat_rev_limit) {
            tel->active_rev_cut_rpm = cfg->overheat_rev_limit;
            tel->active_rev_resume_rpm = cfg->overheat_rev_limit - 150.0f;
        }
        tel->status_flags |= AM_STAT_CEL_BLINK_REQ;
    }

    if ((tel->fault_flags & AM_FAULT_OIL_OVERTEMP) != 0u) {
        tel->status_flags |= AM_STAT_CEL_BLINK_REQ;
    }

    if ((tel->fault_flags & (AM_FAULT_FP_LOW_ACTIVE | AM_FAULT_MAP_OVERBOOST |
                             AM_FAULT_OIL_PRESSURE)) != 0u) {
        tel->status_flags |= AM_STAT_FUEL_CUT_REQ;
        tel->dbw_override_pct = 0.0f;
        if (tel->active_mode != AM_MODE_PIN_LOCKED) {
            tel->active_mode = AM_MODE_FAILSAFE_CUT;
        }
    }
}

/* Single Unified Final Safety Arbitration & CEL Blink Generator (H7 fix!) */
void am_safety_arbitrate(const AtlasModConfig *cfg, const AtlasModResolvedSensors *sens,
                         AtlasModRuntime *rt, AtlasModTelemetry *tel) {
    (void)sens;
    enforce_safety_limits_only(cfg, tel);

    if ((tel->status_flags & AM_STAT_CEL_BLINK_REQ) != 0u) {
        uint32_t hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;
        uint32_t hp = am_ms_to_ticks(100u, hz);
        if (hp < 1u) hp = 1u;
        rt->cel_blink_ticks++;
        tel->cel_blink_state = ((rt->cel_blink_ticks / hp) & 1u) ? 1u : 0u;
    } else {
        rt->cel_blink_ticks = 0u;
        tel->cel_blink_state = 0u;
    }
}

void am_tick_full_phys(const AtlasModConfig *cfg,
                       const AtlasModNextGenConfig *ng_cfg,
                       const AtlasModInputs *in,
                       const AtlasModCanMailbox *can_mb,
                       AtlasModRuntime *rt,
                       AtlasModTelemetry *tel,
                       AtlasModRttRam *rtt,
                       AtlasModNextGenState *ng,
                       AtlasModBlackBox *bb,
                       AtlasModPhysicsState *phys) {
    AtlasModInputs clean_in;
    AtlasModResolvedSensors can_sens;
    AtlasModResolvedSensors resolved_sens;
    AtlasModTelemetry work_tel;
    uint32_t db_ticks = am_ms_to_ticks(cfg->switch_debounce_ms, cfg->tick_hz);

    copy_bytes(&clean_in, in, (uint32_t)sizeof(clean_in));
    copy_bytes(&work_tel, tel, (uint32_t)sizeof(work_tel));
    zero_bytes(&can_sens, (uint32_t)sizeof(can_sens));
    zero_bytes(&resolved_sens, (uint32_t)sizeof(resolved_sens));

    work_tel.magic = ATLASMOD_MAGIC;
    work_tel.abi_version = ATLASMOD_ABI_VERSION;
    work_tel.tick_counter++;
    work_tel.status_flags = 0u;
    work_tel.active_mode = AM_MODE_NORMAL;
    work_tel.tach_override_rpm = 0.0f;
    work_tel.dbw_override_pct = 0.0f;
    work_tel.ri_omit_active = 0u;
    work_tel.rtt_active_mask = am_rtt_is_valid(rtt) ? (uint8_t)(rtt->active_mask & 0xFFu) : 0u;

    /* 1. Debounce tactile switches (preserve raw_sw_clutch for 0-tick preload cancel - H2!) */
    clean_in.raw_sw_clutch = ((in->sw_clutch != 0u) || (in->raw_sw_clutch != 0u)) ? 1u : 0u;
    debounce_switch(in->sw_cruise_res,    db_ticks, &rt->db_cnt_res,    &rt->sw_res_settled);
    debounce_switch(in->sw_cruise_set,    db_ticks, &rt->db_cnt_set,    &rt->sw_set_settled);
    debounce_switch(in->sw_cruise_cancel, db_ticks, &rt->db_cnt_cancel, &rt->sw_cancel_settled);
    debounce_switch(in->sw_defogger,      db_ticks, &rt->db_cnt_defog,  &rt->sw_defog_settled);
    debounce_switch(in->sw_clutch,        db_ticks, &rt->db_cnt_clutch, &rt->sw_clutch_settled);

    clean_in.sw_cruise_res    = rt->sw_res_settled;
    clean_in.sw_cruise_set    = rt->sw_set_settled;
    clean_in.sw_cruise_cancel = rt->sw_cancel_settled;
    clean_in.sw_defogger      = rt->sw_defog_settled;
    clean_in.sw_clutch        = rt->sw_clutch_settled;

    /* 2. Pre-Core Coherent Single-Generation CAN Virtual Sensor Ingest & Per-Sensor Loss Tracking (H-04!) */
    if (ng_cfg != (const AtlasModNextGenConfig *)0 && ng != (AtlasModNextGenState *)0) {
        uint8_t active_low;
        am_nextgen_ingest_can_coherent(cfg, ng_cfg, can_mb, ng, phys, &can_sens);
        active_low = (uint8_t)(can_sens.can_active_mask & 0x7Fu);
        rt->can_ever_active |= active_low;
        if ((rt->can_ever_active & (uint8_t)(~active_low)) != 0u) {
            /* H-04 fix: ANY previously active CAN sensor losing its validity bit raises AM_FAULT_CAN_TIMEOUT! */
            work_tel.fault_flags |= AM_FAULT_CAN_TIMEOUT;
        } else {
            work_tel.fault_flags &= ~AM_FAULT_CAN_TIMEOUT;
        }
    }

    /* 3. Core SD, Flex Fuel, True Diff FP, Input Router, Failsafe Detection */
    am_core_update(cfg, &clean_in, &can_sens, rt, &work_tel, rtt, &resolved_sens);

    /* 4. Multi-Map Switching, Valet/PIN, Boost-by-Gear, Accel Traction */
    am_mapswitch_update(cfg, &clean_in, rt, &work_tel);

    /* 5. Strict Priority-Arbitrated Motorsport Suite */
    am_motorsport_update(cfg, &clean_in, rt, &work_tel);

    /* 6a. Pre-Arbitration Physics (P992 Preload, Optional Turbo Twin, Cyl #4 + LSPI) + Initial Safety Limits
     *     Runs BEFORE NextGen CL-WOT/Auto-VE so CL-WOT & Auto-VE observe P992 and failsafe fuel cuts (H6)! */
#if !defined(__sh__)
    /* On host C99 unit tests (no SH-2E 0x044E44 task), auto-ack CUT_LEAD after 1 tick unless overridden */
    if (phys != (AtlasModPhysicsState *)0 &&
        phys->preload_phase == AM_PRELOAD_CUT_LEAD &&
        phys->fcut_visited_mask != 0xEEu) {
        clean_in.oem_fcut_ack = 1u;
    }
#endif
    if (ng_cfg != (const AtlasModNextGenConfig *)0 && phys != (AtlasModPhysicsState *)0) {
        am_phys_control(cfg, ng_cfg, &clean_in, &work_tel, ng, phys);
        /* H-01B fix: preload exit drain universally overrides ALS/Auto-Blip/RI DBW before telemetry publish! */
        if (phys->preload_drain_active != 0u) {
            work_tel.dbw_override_pct = 0.0f;
            work_tel.status_flags &= ~AM_STAT_PRELOAD_ACTIVE;
            work_tel.status_flags |= AM_STAT_FUEL_CUT_REQ;
        }
        /* Fold single-cylinder RI bit into eff_fuel_cut_mask so mixed 1-cyl RI + 3-cyl OEM == 0x0F (H-05)! */
        if (work_tel.ri_omit_active != 0u) {
            clean_in.eff_fuel_cut_mask |= (uint8_t)(1u << (rt->ri_omit_cyl_idx & 3u));
        }
    }
    /* H-05 + H-06 + H-07 fix: suppress AM_FAULT_WB_LEAN ONLY during real fuel cuts (including retained
     * final OEM mask eff_fuel_cut_mask!), 100 ms flush, or while waiting for a fresh post-flush CAN sample! */
    if (clean_in.oem_fuel_cut != 0u ||
        clean_in.oem_fuel_cut_mask != 0u ||
        clean_in.eff_fuel_cut_mask != 0u ||
        (work_tel.status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ | AM_STAT_PRELOAD_ACTIVE)) != 0u ||
        work_tel.ri_omit_active != 0u ||
        (ng != (AtlasModNextGenState *)0 && ng->post_cut_lockout_ticks > 0u) ||
        (phys != (AtlasModPhysicsState *)0 && phys->wb_need_fresh_seq != 0u &&
         resolved_sens.wb_from_can != 0u &&
         (ng == (AtlasModNextGenState *)0 || ng->prev_can_seq == phys->wb_lockout_seq))) {
        rt->lean_ticks = 0u;
        work_tel.fault_flags &= ~AM_FAULT_WB_LEAN;
    }
    enforce_safety_limits_only(cfg, &work_tel);

    /* 6b. NextGen Control Loops (CL WOT PID, Opt-In Auto-VE, 4W TC, OEM Per-Cyl Knock) */
    if (ng_cfg != (const AtlasModNextGenConfig *)0 && ng != (AtlasModNextGenState *)0) {
        am_nextgen_control_coherent(cfg, ng_cfg, &clean_in, can_mb, &resolved_sens, phys, &work_tel, rtt, ng);
    }

    /* 7. Final Unified Safety Arbitration, CEL Blink, Preload Post-Check & Post-Arbitration X-Tau Observer (H5/H7!) */
    am_safety_arbitrate(cfg, &resolved_sens, rt, &work_tel);
    if (phys != (AtlasModPhysicsState *)0) {
        am_phys_post_arbitrate(cfg, ng_cfg, &clean_in, &work_tel, phys);
    }

    /* Publish fully-arbitrated telemetry to live g_am_tel without any mid-tick torn window! */
    publish_telemetry_failsafe(tel, &work_tel);

    /* 8. Post-Arbitration Fixed-Cadence Black-Box Flight Recorder */
    if (ng_cfg != (const AtlasModNextGenConfig *)0 && ng != (AtlasModNextGenState *)0) {
        am_nextgen_blackbox(ng_cfg, &clean_in, can_mb, tel, ng, bb);
    }

    /* Update previous debounced switch states for clean rising-edge detection */
    rt->prev_cruise_res    = clean_in.sw_cruise_res;
    rt->prev_cruise_set    = clean_in.sw_cruise_set;
    rt->prev_cruise_cancel = clean_in.sw_cruise_cancel;
    rt->prev_defogger      = clean_in.sw_defogger;
    rt->prev_clutch        = clean_in.sw_clutch;
}

void am_tick_full(const AtlasModConfig *cfg,
                  const AtlasModNextGenConfig *ng_cfg,
                  const AtlasModInputs *in,
                  const AtlasModCanMailbox *can_mb,
                  AtlasModRuntime *rt,
                  AtlasModTelemetry *tel,
                  AtlasModRttRam *rtt,
                  AtlasModNextGenState *ng,
                  AtlasModBlackBox *bb) {
#if !defined(__sh__)
    static AtlasModPhysicsState s_host_phys;
    if (tel->tick_counter == 0u || s_host_phys.magic != AM_PHYSICS_MAGIC) {
        am_phys_init(&s_host_phys);
    }
    am_tick_full_phys(cfg, ng_cfg, in, can_mb, rt, tel, rtt, ng, bb, &s_host_phys);
#else
    am_tick_full_phys(cfg, ng_cfg, in, can_mb, rt, tel, rtt, ng, bb, (AtlasModPhysicsState *)0);
#endif
}

void am_tick(const AtlasModConfig *cfg, const AtlasModInputs *in,
             AtlasModRuntime *rt, AtlasModTelemetry *tel,
             const AtlasModRttRam *rtt) {
    am_tick_full(cfg, (const AtlasModNextGenConfig *)0, in, (const AtlasModCanMailbox *)0,
                 rt, tel, (AtlasModRttRam *)rtt, (AtlasModNextGenState *)0, (AtlasModBlackBox *)0);
}
