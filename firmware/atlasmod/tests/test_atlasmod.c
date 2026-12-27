#include <stdio.h>
#include <math.h>
#include <string.h>
#include "atlasmod_engine.h"

static int g_pass = 0;
static int g_fail = 0;

#define CHECK(cond, msg) do { \
    if (cond) { g_pass++; } \
    else { g_fail++; printf("FAIL [%s:%d]: %s\n", __FILE__, __LINE__, msg); } \
} while (0)

static AtlasModInputs base_inputs(void) {
    AtlasModInputs in;
    memset(&in, 0, sizeof(in));
    in.rpm = 3500.0f;
    in.map_kpa = 100.0f;
    in.baro_kpa = 101.325f;
    in.iat_c = 25.0f;
    in.ect_c = 85.0f;
    in.vss_kph = 60.0f;
    in.throttle_pct = 30.0f;
    in.pedal_pct = 30.0f;
    in.load_grev = 1.5f;
    in.fbkc_deg = 0.0f;
    in.flkc_deg = 0.0f;
    in.iam = 1.0f;
    in.oem_maf_gps = 42.0f;
    in.maf_v = 2.50f;
    in.v_tgv_l = 0.90f; /* 10% ethanol */
    in.v_tgv_r = 2.813f;/* ~500 kPa abs rail -> 400 kPa diff @ 100 kPa MAP */
    in.gear = 3u;
    in.si_drive = 1u;   /* Sport */
    return in;
}

static void test_conservative_defaults_and_stock_limits(void) {
    AtlasModConfig cfg;
    am_config_defaults(&cfg);
    CHECK((cfg.feature_mask & (AM_FEAT_AUTO_BLIP | AM_FEAT_LAUNCH_CONTROL |
                               AM_FEAT_FLAT_FOOT_SHIFT | AM_FEAT_ROLLING_LAUNCH |
                               AM_FEAT_BURBLE | AM_FEAT_ROTATIONAL_IDLE |
                               AM_FEAT_ANTI_LAG | AM_FEAT_MAP_SWITCH)) == 0u,
          "Conservative defaults disable DBW Auto-Blip, motorsport cuts, and map-switch until verified");
    CHECK(cfg.switch_debounce_ms == 20u, "Unified 20 ms switch debounce default (M3)");
    CHECK(fabsf(cfg.stock_rev_cut_rpm - 6700.0f) < 0.1f &&
          fabsf(cfg.stock_rev_resume_rpm - 6600.0f) < 0.1f,
          "OEM 6700/6600 RPM rev limits preserved by default (H10)");
    CHECK(cfg.map_overboost_kpa <= 285.0f,
          "Default overboost ceiling reachable under stock 303.7 kPa MAP scaling (H10)");
}

static void test_c7_map_dropout_and_ethanol_fault_safety(void) {
    AtlasModConfig cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModInputs in = base_inputs();
    float ipw_e85, ipw_eth_fault;

    am_config_defaults(&cfg);
    am_init(&cfg, &rt, &tel, &rtt);

    /* C7a: MAP drops from 245 kPa to 0 kPa at 5000 RPM -> MUST raise AM_FAULT_MAP_SENSOR,
     * drop WGDC cap to 0%, and fall back to OEM MAF (NOT collapse to 3.75 g/s!) */
    in.rpm = 5000.0f; in.map_kpa = 245.0f; in.oem_maf_gps = 240.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK((tel.fault_flags & AM_FAULT_MAP_SENSOR) == 0u && tel.maf_final_gps > 200.0f,
          "Valid 245 kPa MAP runs SD cleanly");

    in.map_kpa = 0.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK((tel.fault_flags & AM_FAULT_MAP_SENSOR) != 0u &&
          tel.wgdc_cap_pct == 0.0f &&
          tel.maf_final_gps >= 200.0f,
          "C7 FIXED: MAP dropout raises AM_FAULT_MAP_SENSOR, zeroes WGDC, and falls back to OEM MAF");

    /* C-02: Even when OEM MAF lookup returns 0.92454 g/s at 0.0V (disconnected MAF!),
     * MAP dropout MUST NOT collapse airflow to 0.925 g/s — must use baro limp SD (>50 g/s)! */
    in.maf_v = 0.0f;
    in.oem_maf_gps = 0.92454f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK((tel.fault_flags & AM_FAULT_MAP_SENSOR) != 0u && tel.maf_final_gps > 50.0f,
          "C-02 FIXED: Disconnected MAF (0.0V -> 0.925 g/s) ignored on MAP dropout -> baro limp SD (>50 g/s)");

    /* C7b: Ethanol sensor fault after running on E85 latches last-good E85% + caps WGDC to 0% */
    am_init(&cfg, &rt, &tel, &rtt);
    in = base_inputs();
    in.rpm = 4500.0f; in.map_kpa = 210.0f; in.v_tgv_l = 3.90f; /* E85 */
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    ipw_e85 = am_eval_ipw(&cfg, &in, &tel, &rtt, 10000.0f, 0.0f, 131072.0f);

    in.v_tgv_l = 0.05f; /* open/shorted ethanol sensor */
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    ipw_eth_fault = am_eval_ipw(&cfg, &in, &tel, &rtt, 10000.0f, 0.0f, 131072.0f);
    CHECK((tel.fault_flags & AM_FAULT_ETHANOL_SENSOR) != 0u &&
          tel.wgdc_cap_pct == 0.0f &&
          fabsf(ipw_eth_fault - ipw_e85) < 50.0f,
          "C7 FIXED: Ethanol sensor dropout latches last-good E85 fuel & zeroes WGDC (no -23.5% lean cliff)");
}

static void test_c3_boost_sub_baro_and_m5_ipw_bounds(void) {
    AtlasModConfig cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModInputs in = base_inputs();
    am_config_defaults(&cfg);
    am_init(&cfg, &rt, &tel, &rtt);
    am_tick(&cfg, &in, &rt, &tel, &rtt);

    /* Stock sub-100 kPa target (535 mmHg = 71.33 kPa) MUST NOT be floored to 100 kPa! */
    CHECK(fabsf(am_eval_boost_kpa(&cfg, &in, &tel, &rtt, 71.33f) - 71.33f) < 0.1f,
          "C3 FIXED: Sub-baro stock boost target (71.33 kPa) preserved verbatim");

    /* M5: IPW evaluator preserves caller's [lo, hi] bounds */
    CHECK(fabsf(am_eval_ipw(&cfg, &in, &tel, &rtt, 24000.0f, 100.0f, 25000.0f) - 25000.0f) <= 25000.0f &&
          am_eval_ipw(&cfg, &in, &tel, &rtt, 90000.0f, 100.0f, 25000.0f) <= 25000.0f,
          "M5 FIXED: IPW evaluator preserves caller [lo, hi] bounds");
}

static void test_h4_ffs_and_rolling_never_request_zero_rpm(void) {
    AtlasModConfig cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModInputs in = base_inputs();

    am_config_defaults(&cfg);
    cfg.switch_debounce_ms = 0u;
    cfg.feature_mask |= (AM_FEAT_FLAT_FOOT_SHIFT | AM_FEAT_ROLLING_LAUNCH);
    am_init(&cfg, &rt, &tel, &rtt);

    /* H4a: Hold clutch at 4500 RPM, 60 kph, 30% TPS, THEN raise TPS to 90% without releasing clutch */
    in.rpm = 4500.0f; in.vss_kph = 60.0f; in.throttle_pct = 30.0f; in.sw_clutch = 1u;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    in.throttle_pct = 90.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(tel.active_mode != AM_MODE_FFS && tel.active_rev_cut_rpm >= 6000.0f &&
          (tel.status_flags & (AM_STAT_FUEL_CUT_REQ | AM_STAT_TIMING_RETARD_CUT)) == 0u,
          "H4 FIXED: Holding clutch before TPS never triggers 0-RPM FFS cut");

    /* H4b: Hold rolling-launch button at 30% TPS, THEN raise TPS to 90% */
    in = base_inputs();
    in.rpm = 4500.0f; in.vss_kph = 60.0f; in.throttle_pct = 30.0f; in.sw_cruise_set = 1u;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    in.throttle_pct = 90.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(tel.active_mode != AM_MODE_ROLLING_LAUNCH && tel.active_rev_cut_rpm >= 6000.0f,
          "H4 FIXED: Holding rolling-launch button before TPS never triggers 0-RPM cut");
}

static void test_h5_autoblip_continuous_permit_and_m2_als_burble(void) {
    AtlasModConfig cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModInputs in = base_inputs();
    int i;

    am_config_defaults(&cfg);
    cfg.switch_debounce_ms = 0u;
    cfg.feature_mask |= (AM_FEAT_AUTO_BLIP | AM_FEAT_ANTI_LAG | AM_FEAT_BURBLE);
    am_init(&cfg, &rt, &tel, &rtt);

    /* H5: Start valid Auto-Blip pulse at 3500 RPM with brake + clutch, then release brake & exceed 5800 RPM */
    in.si_drive = 1u; in.vss_kph = 60.0f; in.rpm = 3500.0f; in.pedal_pct = 0.0f;
    in.sw_brake = 1u; in.sw_clutch = 0u;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    in.sw_clutch = 1u;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(tel.active_mode == AM_MODE_AUTOBLIP && tel.dbw_override_pct > 30.0f,
          "Auto-Blip starts cleanly when all permits hold");

    /* Release brake & jump to 6200 RPM -> MUST cancel IMMEDIATELY! */
    in.sw_brake = 0u; in.rpm = 6200.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(tel.active_mode != AM_MODE_AUTOBLIP && tel.dbw_override_pct == 0.0f,
          "H5 FIXED: Auto-Blip cancels immediately on brake release / over-RPM");

    /* M2a: ALS thermal exposure accumulator cannot be bypassed by 1-tick permit drop */
    cfg.als_max_active_ms = 100u; /* 10 ticks */
    cfg.als_cooldown_ms = 500u;
    am_init(&cfg, &rt, &tel, &rtt);
    in = base_inputs();
    in.vss_kph = 60.0f; in.rpm = 4500.0f; in.pedal_pct = 0.0f; in.sw_defogger = 1u;
    for (i = 0; i < 9; ++i) am_tick(&cfg, &in, &rt, &tel, &rtt);
    in.sw_defogger = 0u; am_tick(&cfg, &in, &rt, &tel, &rtt); /* 1-tick dropout attempt */
    in.sw_defogger = 1u;
    for (i = 0; i < 4; ++i) am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(rt.als_cooldown_ticks > 0u, "M2 FIXED: 1-tick dropout cannot bypass ALS thermal cooldown");

    /* M2b: Stationary neutral cannot trigger overrun burble */
    am_init(&cfg, &rt, &tel, &rtt);
    in = base_inputs();
    in.vss_kph = 0.0f; in.sw_neutral = 1u; in.rpm = 3500.0f; in.pedal_pct = 0.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(tel.active_mode != AM_MODE_BURBLE, "M2 FIXED: Stationary neutral blocked from overrun burble");
}

static void test_h9_transactional_rtt_commit_and_disarm(void) {
    AtlasModConfig cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    uint32_t crc;

    am_config_defaults(&cfg);
    am_init(&cfg, &rt, &tel, &rtt);
    rtt.live_boost_trim_kpa = 12.0f;
    crc = am_rtt_compute_crc32(&rtt);

    /* Wrong CRC rejected */
    CHECK(am_rtt_commit(&rtt, 0u, AM_RTT_TRIMS_ENABLE, crc ^ 1u) == 0 && rtt.active_mask == 0u,
          "H9 FIXED: RTT commit rejects bad CRC32");
    /* Wrong expected revision rejected */
    CHECK(am_rtt_commit(&rtt, 99u, AM_RTT_TRIMS_ENABLE, crc) == 0 && rtt.active_mask == 0u,
          "H9 FIXED: RTT commit rejects stale revision");
    /* Valid commit activates & increments revision */
    CHECK(am_rtt_commit(&rtt, 0u, AM_RTT_TRIMS_ENABLE, crc) == 1 &&
          rtt.active_mask == AM_RTT_TRIMS_ENABLE && rtt.revision_counter == 1u,
          "H9 FIXED: Transactional RTT commit succeeds with matching rev & CRC32");
    /* NaN trim rejected */
    rtt.live_boost_trim_kpa = 0.0f / 0.0f;
    CHECK(am_rtt_commit(&rtt, 1u, AM_RTT_TRIMS_ENABLE, am_rtt_compute_crc32(&rtt)) == 0,
          "H9 FIXED: RTT commit rejects NaN payload");
    /* Disarm clears active_mask & bumps revision */
    am_rtt_disarm(&rtt);
    CHECK(rtt.active_mask == 0u && rtt.revision_counter == 2u, "H9 FIXED: RTT disarm confirmed");
}

static void test_sd_flex_diff_fp_and_avcs(void) {
    AtlasModConfig cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModInputs in = base_inputs();
    float maf_20psi, maf_35psi;

    am_config_defaults(&cfg);
    cfg.map_overboost_kpa = 365.0f; /* explicitly configured 4-bar MAP cal for high-boost test */
    am_init(&cfg, &rt, &tel, &rtt);

    in.rpm = 0.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(fabsf(tel.maf_final_gps - 0.50f) < 0.01f, "KOEO SD floor = 0.50 g/s");

    in.rpm = 6200.0f; in.map_kpa = 239.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    maf_20psi = tel.maf_final_gps;

    in.map_kpa = 345.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    maf_35psi = tel.maf_final_gps;
    CHECK(maf_35psi > 430.0f && maf_35psi > maf_20psi * 1.45f,
          "SD fueling scales past 35 psi when 4-bar MAP cal is configured");

    /* Gauge FP at Denver altitude + offset + sqrt IPW comp */
    cfg.fp_is_gauge = 1u; cfg.fp_kpa_min = 0.0f; cfg.fp_kpa_max = 689.5f; cfg.fp_offset_kpa = -5.0f;
    am_init(&cfg, &rt, &tel, &rtt);
    in = base_inputs();
    in.baro_kpa = 83.0f; in.map_kpa = 200.0f;
    in.v_tgv_r = 0.50f + (400.0f / 689.5f) * 4.0f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(fabsf(tel.diff_fp_kpa - 278.0f) < 0.5f &&
          fabsf(tel.fp_comp_mult - sqrtf(400.0f / 278.0f)) < 0.01f,
          "Gauge differential FP w/ live baro, offset & sqrt IPW comp OK");

    /* 8x8 Flex AVCS */
    in = base_inputs(); in.v_tgv_l = 3.90f; in.rpm = 3500.0f; in.load_grev = 2.4f;
    am_tick(&cfg, &in, &rt, &tel, &rtt);
    CHECK(fabsf(am_eval_avcs(&cfg, &in, &tel, 20.0f, 0) - 23.0f) < 0.05f &&
          fabsf(am_eval_avcs(&cfg, &in, &tel, 10.0f, 1) - 11.5f) < 0.05f,
          "8x8 Flex Intake/Exhaust AVCS OK");
}

int main(void) {
    test_conservative_defaults_and_stock_limits();
    test_c7_map_dropout_and_ethanol_fault_safety();
    test_c3_boost_sub_baro_and_m5_ipw_bounds();
    test_h4_ffs_and_rolling_never_request_zero_rpm();
    test_h5_autoblip_continuous_permit_and_m2_als_burble();
    test_h9_transactional_rtt_commit_and_disarm();
    test_sd_flex_diff_fp_and_avcs();
    printf("AtlasMod v2.1 Core & Adversarial Safety Suite: %d PASSED, %d FAILED\n", g_pass, g_fail);
    return (g_fail == 0) ? 0 : 1;
}
