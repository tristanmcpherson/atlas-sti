#include "atlasmod_engine.h"
#include "atlasmod_nextgen.h"
#include "atlasmod_physics.h"
#include "atlasmod_hud.h"
#include "atlasmod_math.h"
#include <stddef.h>

#if defined(ATLASMOD_PROFILE_AE5R200V)
#include "ae5r200v.h"
#else
#include "ae5r100v.h"
#endif

typedef float (*oem_2d_fn)(const void *desc, float x);
typedef float (*oem_3d_fn)(const void *desc, float x, float y);
typedef float (*oem_clamp_fn)(float val, float lo, float hi);
typedef void  (*oem_can_b8_fn)(uint16_t payload_len);
typedef void  (*oem_can_rx_fn)(uint8_t sid, uint8_t *dst, uint16_t len);
typedef void  (*oem_can_nrc_fn)(uint8_t sid, uint8_t nrc, uint8_t len);
typedef void  (*oem_can_tx_copy_fn)(uint8_t sid, const uint8_t *src, uint16_t len);
typedef void     (*oem_can_tx_send_fn)(const void *pkt);
typedef uint32_t (*oem_can_tx_idx_fn)(uint32_t idx);
typedef void     (*oem_boot_init_fn)(void);
typedef uint32_t (*oem_fcut_query_fn)(void);

#define RD_U32(addr)    (*(const volatile uint32_t *)(uintptr_t)(addr))
#define WR_U32(addr, v) (*(volatile uint32_t *)(uintptr_t)(addr) = (uint32_t)(v))
#define RD_F32(addr)    (*(const volatile float *)(uintptr_t)(addr))
#define RD_U16(addr)    (*(const volatile uint16_t *)(uintptr_t)(addr))
#define RD_U8(addr)     (*(const volatile uint8_t *)(uintptr_t)(addr))
#define WR_U8(addr, v)  (*(volatile uint8_t *)(uintptr_t)(addr) = (uint8_t)(v))
#define WR_U16(addr, v) (*(volatile uint16_t *)(uintptr_t)(addr) = (uint16_t)(v))
#define AM_SH2E_BARRIER() __asm__ __volatile__("" ::: "memory")

/* ONLY place in AtlasMod where OEM mmHg <-> kPa and OEM 0..84 deg throttle <-> 0..100% occur */
#define MMHG_TO_KPA     0.13332237f
#define KPA_TO_MMHG     7.50061683f
#define TPS_DEG_TO_PCT  (100.0f / 84.0f)
#define TPS_PCT_TO_DEG  0.84f

/* Fixed Flash Calibration Block — unified conservative defaults matching am_config_defaults() (M3!) */
__attribute__((section(".atlasmod_config"), aligned(4), used))
const AtlasModConfig g_atlasmod_cfg = {
    .magic = ATLASMOD_MAGIC,
    .abi_version = ATLASMOD_ABI_VERSION,
    .feature_mask = AM_FEAT_SPEED_DENSITY | AM_FEAT_FLEX_FUEL |
                    AM_FEAT_FLEX_EXTENDED | AM_FEAT_KNOCK_CEL |
                    AM_FEAT_FAILSAFES | AM_FEAT_RTT | AM_FEAT_FP_COMP,
    .tick_hz = 1000u, /* H3 verified: 0x00E270 calls 0x004938 (MAF) & 0x0141B8 (CAN) at 1.000 kHz! */
    .switch_debounce_ms = 20u,
    .sd_k_const = 0.07134f,
    .sd_charge_ect_weight = 0.10f,
    .sd_baro_ref_kpa = 101.325f,
    .sd_baro_ve_slope = 0.0f,
    .sd_maf_floor_gps = 0.50f,
    .sd_maf_ceil_gps = 650.0f,
    .ve_rpm_axis = { 500,750,1000,1500,2000,2500,3000,3500,4000,4500,5000,5500,6000,6500,7000,7500 },
    .ve_map_kpa_axis = { 20,35,50,65,80,100,125,155,185,215,245,275,305,335,365,400 },
    .hybrid_rpm_axis = { 800,1200,1800,2500,3200,4000,5000,6500 },
    .hybrid_map_kpa_axis = { 30,50,70,90,110,140,180,250 },
    .hybrid_sd_weight = {
        {0.0f,0.0f,0.0f,0.5f,1.0f,1.0f,1.0f,1.0f},
        {0.0f,0.0f,0.0f,0.5f,1.0f,1.0f,1.0f,1.0f},
        {0.0f,0.0f,0.0f,0.5f,1.0f,1.0f,1.0f,1.0f},
        {0.5f,0.5f,0.5f,0.5f,1.0f,1.0f,1.0f,1.0f},
        {1.0f,1.0f,1.0f,1.0f,1.0f,1.0f,1.0f,1.0f},
        {1.0f,1.0f,1.0f,1.0f,1.0f,1.0f,1.0f,1.0f},
        {1.0f,1.0f,1.0f,1.0f,1.0f,1.0f,1.0f,1.0f},
        {1.0f,1.0f,1.0f,1.0f,1.0f,1.0f,1.0f,1.0f}
    },
    .in_ethanol = AM_IN_TGV_L,
    .in_fuel_pressure = AM_IN_TGV_R,
    .eth_v_min = 0.50f, .eth_v_max = 4.50f,
    .eth_fault_lo_v = 0.25f, .eth_fault_hi_v = 4.75f,
    .eth_fault_default_pct = 10.0f,
    .eth_e0_ipw_mult = 1.000f, .eth_e100_ipw_mult = 1.428f,
    .eth_e10_boost_kpa = 239.0f, .eth_e85_boost_kpa = 270.0f,
    .eth_e85_wgdc_add_pct = 6.0f, .eth_e85_pol_mult = 1.03f,
    .eth_e85_crank_mult = 1.50f, .eth_e85_tipin_mult = 1.20f,
    .flex_rpm_axis = { 500,750,1000,1500,2000,2500,3000,3500,4000,4500,5000,5500,6000,6500,7000,7500 },
    .flex_load_axis = { 0.2f,0.4f,0.6f,0.8f,1.0f,1.2f,1.4f,1.6f,1.8f,2.0f,2.2f,2.5f,2.8f,3.1f,3.5f,4.0f },
    .avcs_rpm_axis = { 800,1500,2400,3200,4000,5000,6000,7200 },
    .avcs_load_axis = { 0.3f,0.6f,1.0f,1.4f,1.8f,2.4f,3.0f,3.8f },
    .map_switch_source = AM_MAPSW_SIDRIVE,
    .feedback_mode = AM_FEEDBACK_CEL,
    .default_slot = 1u,
    .pin_code = { 2u, 1u, 2u, 3u },
    .slots = {
        { 198.0f, 45.0f, -1.0f, 1.0f, 85.0f, 6500.0f, 0u, {0,0,0} },
        { 239.0f, 80.0f,  0.0f, 1.0f, 100.0f, 6700.0f, 0u, {0,0,0} },
        { 270.0f, 100.0f, 0.0f, 1.0f, 100.0f, 6700.0f, 0u, {0,0,0} },
        { 138.0f, 0.0f,  -2.0f, 1.0f, 30.0f, 3200.0f, 1u, {0,0,0} }
    },
    .gear_boost_cap_kpa  = { 212.0f, 245.0f, 270.0f, 270.0f, 260.0f, 245.0f },
    .gear_wgdc_cap_pct   = { 65.0f, 85.0f, 100.0f, 100.0f, 100.0f, 100.0f },
    .gear_rev_limit_rpm  = { 6700.0f, 6700.0f, 6700.0f, 6700.0f, 6700.0f, 6700.0f },
    .traction_max_accel_kph_s = 38.0f, .traction_gain_kpa = 3.5f, .traction_max_pull_kpa = 50.0f,
    .lc_cut_mode = AM_CUT_HYBRID, .lc_cruise_adjust = 1u,
    .lc_rpm_default = 4800.0f, .lc_rpm_min = 3200.0f, .lc_rpm_max = 6000.0f,
    .lc_rpm_step = 100.0f, .lc_hyst_rpm = 150.0f,
    .lc_max_vss_kph = 5.0f, .lc_min_tps_pct = 50.0f,
    .lc_timing_retard_deg = -12.0f, .lc_fuel_mult = 1.12f, .lc_wgdc_hold_pct = 80.0f,
    .ffs_cut_mode = AM_CUT_HYBRID, .ffs_dynamic_mode = 1u,
    .ffs_fixed_rpm = 5400.0f, .ffs_rpm_drop = 1400.0f, .ffs_min_rpm = 3800.0f,
    .ffs_min_vss_kph = 10.0f, .ffs_min_tps_pct = 75.0f, .ffs_hyst_rpm = 120.0f,
    .ffs_timing_retard_deg = -8.0f, .ffs_fuel_mult = 1.08f, .ffs_max_hold_ms = 1500u,
    .rolling_trigger = 0u, .rolling_cut_mode = AM_CUT_HYBRID,
    .rolling_min_vss_kph = 25.0f, .rolling_min_tps_pct = 65.0f, .rolling_min_rpm = 3200.0f,
    .rolling_hyst_rpm = 120.0f, .rolling_timing_retard_deg = -15.0f,
    .rolling_fuel_mult = 1.14f, .rolling_wgdc_hold_pct = 85.0f, .rolling_max_ms = 4000u,
    .blip_mode_mask = 0x07u, .blip_require_brake = 1u,
    .blip_min_vss_kph = 15.0f, .blip_min_rpm = 1800.0f, .blip_max_rpm = 5800.0f,
    .blip_max_tps_pct = 10.0f, .blip_base_dbw_pct = 32.0f, .blip_rpm_gain_pct = 4.0f,
    .blip_duration_ms = 240u,
    .burble_min_rpm = 2400.0f, .burble_max_rpm = 6000.0f, .burble_max_tps_pct = 2.5f,
    .burble_min_ect_c = 70.0f, .burble_timing_deg = -12.0f, .burble_fuel_mult = 1.04f,
    .burble_max_ms = 1500u,
    .ri_cadence = 5u, .ri_target_rpm = 950.0f, .ri_dbw_bypass_pct = 14.0f,
    .ri_min_ect_c = 75.0f, .ri_max_ect_c = 100.0f, .ri_qualify_ms = 750u, .ri_max_active_ms = 10000u,
    .als_min_rpm = 2800.0f, .als_max_tps_pct = 8.0f, .als_min_vss_kph = 10.0f,
    .als_max_ect_c = 98.0f, .als_dbw_crack_pct = 22.0f, .als_timing_retard_deg = -22.0f,
    .als_fuel_mult = 1.18f, .als_max_active_ms = 3000u, .als_cooldown_ms = 5000u,
    .fp_is_gauge = 0u,
    .fp_v_min = 0.50f, .fp_v_max = 4.50f, .fp_kpa_min = 101.3f, .fp_kpa_max = 791.0f,
    .fp_offset_kpa = 0.0f, .fp_ref_diff_kpa = 400.0f,
    .fp_boost_gate_kpa = 160.0f, .fp_rpm_gate = 3000.0f, .fp_min_diff_kpa = 300.0f,
    .fp_debounce_ms = 60u, .fp_cut_boost_kpa = 138.0f,
    .map_overboost_kpa = 280.0f,
    .knock_cel_fbkc_deg = -2.1f, .knock_cel_flkc_deg = -2.1f, .knock_cel_iam_min = 0.85f,
    .knock_severe_fbkc_deg = -4.2f, .knock_severe_iam_min = 0.65f,
    .wb_v_min = 0.0f, .wb_v_max = 5.0f, .wb_lambda_min = 0.68f, .wb_lambda_max = 1.36f,
    .wb_lean_gate_kpa = 170.0f, .wb_lean_max_lambda = 0.88f, .wb_lean_ms = 100u,
    .meth_gate_kpa = 180.0f, .meth_min_v = 1.50f, .meth_ms = 100u,
    .oil_v_min = 0.50f, .oil_v_max = 4.50f, .oil_kpa_max = 1000.0f,
    .oil_rpm_gate = 2500.0f, .oil_min_kpa = 180.0f, .oil_ms = 150u,
    .overheat_ect_c = 106.0f, .overheat_iat_c = 72.0f,
    .overheat_rev_limit = 4200.0f, .overheat_boost_kpa = 138.0f,
    .stock_rev_cut_rpm = 6700.0f, .stock_rev_resume_rpm = 6600.0f
};

__attribute__((section(".atlasmod_ng_config"), aligned(4), used))
const AtlasModNextGenConfig g_atlasmod_ng_cfg = {
    .magic = AM_CAN_MAILBOX_MAGIC,
    .abi_version = AM_NEXTGEN_ABI,
    /* Conservative defaults: passive CAN sensor ingest + BlackBox ONLY */
    .ng_feature_mask = AM_NG_CAN_SENSORS | AM_NG_BLACKBOX,
    .can_timeout_ms = 200u,
    .cl_wot_min_map_kpa = 125.0f, .cl_wot_min_rpm = 2200.0f, .cl_wot_min_ect_c = 70.0f,
    .cl_wot_kp = 0.85f, .cl_wot_ki = 0.60f, .cl_wot_max_trim = 0.12f, .cl_wot_lean_cut_err = 0.09f,
    .lambda_rpm_axis = { 1500,2400,3200,4000,4800,5600,6400,7200 },
    .lambda_map_axis = { 100,130,160,190,220,260,300,350 },
    .target_lambda = {
        {0.98f,0.90f,0.84f,0.80f,0.78f,0.78f,0.78f,0.78f},
        {0.98f,0.90f,0.84f,0.80f,0.78f,0.78f,0.78f,0.78f},
        {0.98f,0.90f,0.84f,0.80f,0.78f,0.78f,0.78f,0.78f},
        {0.98f,0.90f,0.84f,0.80f,0.78f,0.78f,0.78f,0.78f},
        {0.98f,0.90f,0.84f,0.80f,0.78f,0.78f,0.78f,0.78f},
        {0.98f,0.90f,0.84f,0.80f,0.78f,0.78f,0.78f,0.78f},
        {0.98f,0.90f,0.84f,0.80f,0.78f,0.78f,0.78f,0.78f},
        {0.98f,0.90f,0.84f,0.80f,0.78f,0.78f,0.78f,0.78f}
    },
    .autove_learn_gain = 0.08f, .autove_max_delta_pct = 15.0f,
    .autove_min_rpm = 1500.0f, .autove_max_dtps = 2.0f, .autove_settle_ms = 150u,
    .tc_wheelbase_m = 2.650f, .tc_track_m = 1.530f, .tc_steer_ratio = 13.0f,
    .tc_min_vss_kph = 15.0f, .tc_min_tps_pct = 40.0f,
    .tc_slip_targets_pct = { 4.0f, 7.0f, 10.0f, 100.0f },
    .tc_spark_gain_deg = -2.0f, .tc_max_spark_retard = -14.0f,
    .tc_boost_gain_kpa = 6.0f, .tc_max_boost_pull = 60.0f,
    .cyl_knock_thresh_deg = -1.4f, .cyl_knock_step_deg = -1.4f,
    .cyl_knock_max_deg = -6.0f, .cyl_knock_decay_deg = 0.005f,
    .cyl_base_trim_deg = { 0.0f, 0.0f, 0.0f, 0.0f },
    .cyl_egt_limit_c = 920.0f, .oil_temp_limit_c = 125.0f, .oil_temp_rev_limit = 5000.0f,
    .bb_trigger_fbkc_deg = -3.0f, .bb_sample_div = 10u, .bb_post_frames = 4u,
    .hud_default_page = 0u, .hud_knock_alert = 1u, .hud_cel_can_flash = 1u,
    .hud_gear_page_flash = 1u, .hud_shift_light_rpm = 6400.0f,
    /* Tier-1 Physics Suite defaults (all 4 AM_NG_* bits OFF by default; AM_NG_TURBO_TWIN strictly optional!) */
    .preload_sidrive_mask = 0x04u, .xtau_replace_oem_tipin = 1u, .preload_max_ms = 1200u,
    .preload_min_rpm = 3300.0f, .preload_min_vss_kph = 20.0f, .preload_arm_map_kpa = 145.0f,
    .preload_max_pedal_pct = 2.0f, .preload_dbw_initial_pct = 32.0f, .preload_wgdc_hold_pct = 68.0f,
    .id_dt_dp_gain_us_per_kpa = 0.95f,
    .id_spwa_pw_axis_us = { 250, 450, 650, 850, 1100, 1400, 1700, 2000 },
    .id_spwa_adder_us   = { 45.0f, 68.0f, 52.0f, 28.0f, 12.0f, 4.0f, 1.0f, 0.0f },
    .xtau_x_base = 0.18f, .xtau_x_cold_add = 0.22f, .xtau_x_e85_add = 0.12f,
    .xtau_tau_warm_s = 0.085f, .xtau_tau_cold_mult = 3.2f, .xtau_tau_e85_mult = 2.4f,
    .xtau_max_transient_us = 4500.0f,
    .turbo_w_corr_axis_gps = { 25, 60, 110, 170, 240, 320, 400, 490 },
    .turbo_pr_surge        = { 1.32f, 1.72f, 2.22f, 2.72f, 3.12f, 3.42f, 3.58f, 3.65f },
    .turbo_pr_max_rpm      = { 1.85f, 2.30f, 2.72f, 3.02f, 3.22f, 3.28f, 3.18f, 2.92f },
    .turbo_max_shaft_rpm = 135000.0f, .turbo_surge_margin_pct = 8.0f,
    .turbo_inlet_drop_k = 0.000045f, .turbo_ic_drop_k = 0.000085f,
    .cyl4_heat_gain = 0.14f, .cyl4_cool_gain = 0.22f,
    .cyl4_soak_onset = 35.0f, .cyl4_soak_max = 85.0f, .cyl4_max_retard_deg = -2.8f,
    .lspi_rpm_axis         = { 1600, 2000, 2400, 2800, 3200, 3600 },
    .lspi_base_map_cap_kpa = { 125.0f, 148.0f, 175.0f, 208.0f, 248.0f, 420.0f },
    .lspi_e85_bonus_kpa = 35.0f
};

/* All RAM objects linked cleanly inside provably free 0xFFFF1300..0xFFFF1FBF! */
__attribute__((section(".bss.atlasmod_rtt"), aligned(4)))
AtlasModRttRam g_am_rtt;

__attribute__((section(".bss.atlasmod_can"), aligned(4)))
AtlasModCanMailbox g_am_can_mb;

__attribute__((section(".bss.atlasmod_nextgen"), aligned(4)))
AtlasModNextGenState g_am_ng;

__attribute__((section(".bss.atlasmod_runtime"), aligned(4)))
AtlasModRuntime g_am_rt;

__attribute__((section(".bss.atlasmod_telemetry"), aligned(4)))
AtlasModTelemetry g_am_tel;

__attribute__((section(".bss.atlasmod_blackbox"), aligned(4)))
AtlasModBlackBox g_am_bb;

__attribute__((section(".bss.atlasmod_hud"), aligned(4)))
AtlasModHudState g_am_hud;

__attribute__((section(".bss.atlasmod_physics"), aligned(4)))
AtlasModPhysicsState g_am_phys;

/* Volatile pointer launderers prevent GCC -Os from constant-folding CAL_CAVE initializers! */
static const AtlasModConfig *flash_cfg_ptr(void) {
    const AtlasModConfig * volatile p = &g_atlasmod_cfg;
    return p;
}

static const AtlasModNextGenConfig *flash_ng_cfg_ptr(void) {
    const AtlasModNextGenConfig * volatile p = &g_atlasmod_ng_cfg;
    return p;
}

static void ensure_runtime_initialized(const AtlasModConfig *cfg,
                                       const AtlasModNextGenConfig *ng_cfg) {
    if (g_am_tel.magic != ATLASMOD_MAGIC) {
        /* H5 fix: preserve already-frozen BlackBox crash data across warm reset; re-init all live control! */
        AtlasModBlackBox *bb_init = (g_am_bb.magic == AM_BLACKBOX_MAGIC && g_am_bb.frozen == 1u)
                                  ? (AtlasModBlackBox *)0
                                  : &g_am_bb;
        am_init(cfg, &g_am_rt, &g_am_tel, &g_am_rtt);
        am_nextgen_init(&g_am_ng, bb_init);
        am_hud_init(ng_cfg, &g_am_hud);
        am_phys_init(&g_am_phys);
    }
}

/* Atomic single-read integer-gated OEM float reader (H-02 TOCTOU preemption fix!):
 * Captures the 32-bit word ONCE, screens IEEE-754 NaN/Inf in integer registers, and bit-casts
 * that exact captured register value without issuing a second memory read! */
static float rd_oem_f32_finite(uint32_t addr, float nonfinite_sentinel) {
    union {
        uint32_t u;
        float f;
    } conv;
    uint32_t bits = RD_U32(addr);
    if ((bits & 0x7F800000u) == 0x7F800000u) {
        return nonfinite_sentinel;
    }
    conv.u = bits;
    return conv.f;
}

/* Reconstruct true 4-bit OEM fuel-cut mask from 0x044E44 / 0x045000 inputs + final mask (H-05 fix!) */
static uint8_t sample_oem_fuel_cut_mask(uint16_t fcut_mask) {
    static const uint16_t kGlobalOffs[6] = {
        0x8038u, 0x803Cu, 0x8055u, 0x8068u, 0x8074u, 0x80CCu
    };
    static const uint16_t kCylBaseOffs[6] = {
        0x8023u, 0x8061u, 0x807Au, 0x8094u, 0x80AFu, 0x80D1u
    };
    uint8_t mask;
    uint32_t i, c;

    if ((fcut_mask & 0xFFF0u) != 0u || RD_U8(OEM_RAM_FUEL_CUT_FLAG) != 0u) {
        return 0x0Fu;
    }
    for (i = 0u; i < 6u; ++i) {
        if (RD_U8(0xFFFF0000u + kGlobalOffs[i] + OEM_RAM_FCUT_DELTA) != 0u) {
            return 0x0Fu;
        }
    }
    mask = (uint8_t)(RD_U8(&g_am_phys.oem_cyl_cut_seen) & 0x0Fu);
    /* Include any final low-nibble bits in OEM_RAM_FCUT_MASK not asserted by AtlasMod's own latch! */
    mask |= (uint8_t)((fcut_mask & 0x0Fu) & (uint8_t)(~RD_U8(&g_am_phys.fcut_latched_mask)));
    for (c = 0u; c < 4u; ++c) {
        for (i = 0u; i < 6u; ++i) {
            if (RD_U8(0xFFFF0000u + kCylBaseOffs[i] + OEM_RAM_FCUT_DELTA + c) != 0u) {
                mask |= (uint8_t)(1u << c);
                break;
            }
        }
    }
    return (uint8_t)(mask & 0x0Fu);
}

static void sample_oem_inputs(AtlasModInputs *in, float oem_maf, float maf_v) {
    uint8_t si_raw = RD_U8(OEM_RAM_SI_DRIVE);
    uint16_t fcut_mask = RD_U16(OEM_RAM_FCUT_MASK);
    uint8_t oem_cut_4bit = sample_oem_fuel_cut_mask(fcut_mask);
    float raw_map_mmhg  = rd_oem_f32_finite(OEM_RAM_MAP_MMHG, -9999.0f);
    float raw_baro_mmhg = rd_oem_f32_finite(OEM_RAM_BARO_MMHG, -9999.0f);
    float raw_tps_deg   = rd_oem_f32_finite(OEM_RAM_THROTTLE_DEG, -999.0f);
    float raw_pedal     = rd_oem_f32_finite(OEM_RAM_PEDAL_PCT, -999.0f);

    in->rpm = rd_oem_f32_finite(OEM_RAM_RPM, -999.0f);
    in->map_kpa = (raw_map_mmhg > -1000.0f) ? (raw_map_mmhg * MMHG_TO_KPA) : -999.0f;
    /* H-02 fix: preserve -999.0f invalidity on Baro, IAT, TPS (>90 deg), and Pedal (>105%)! */
    in->baro_kpa = (raw_baro_mmhg > -1000.0f) ? (raw_baro_mmhg * MMHG_TO_KPA) : -999.0f;
    in->iat_c = rd_oem_f32_finite(OEM_RAM_IAT_C, -999.0f);
    in->ect_c = rd_oem_f32_finite(OEM_RAM_ECT_C, -999.0f);
    in->vss_kph = rd_oem_f32_finite(OEM_RAM_VSS_KPH, -999.0f);
    in->throttle_pct = (raw_tps_deg >= -2.0f && raw_tps_deg <= 90.0f)
                     ? am_clampf(raw_tps_deg * TPS_DEG_TO_PCT, 0.0f, 100.0f)
                     : -999.0f;
    in->pedal_pct = (raw_pedal >= -2.0f && raw_pedal <= 105.0f)
                  ? am_clampf(raw_pedal, 0.0f, 100.0f)
                  : -999.0f;
    in->load_grev = rd_oem_f32_finite(OEM_RAM_LOAD_GREV, 0.0f);
    in->fbkc_deg = rd_oem_f32_finite(OEM_RAM_FBKC_DEG, 0.0f);
    in->flkc_deg = rd_oem_f32_finite(OEM_RAM_FLKC_DEG, 0.0f);
    in->iam = rd_oem_f32_finite(OEM_RAM_IAM, 1.0f);
    in->oem_maf_gps = oem_maf;
    in->maf_v = maf_v;
    in->v_tgv_l = am_adc16_to_volts(RD_U16(OEM_RAM_ADC_TGV_L));
    in->v_tgv_r = am_adc16_to_volts(RD_U16(OEM_RAM_ADC_TGV_R));
    in->v_rear_o2 = rd_oem_f32_finite(OEM_RAM_REAR_O2_V, 0.0f);
    in->v_sec_air = am_adc16_to_volts(RD_U16(OEM_RAM_ADC_SEC_AIR));
    in->gear = RD_U8(OEM_RAM_GEAR);
    /* H-02 fix: verified OEM SI-Drive byte 0xFFFF5E61: 1=Sport, 2=Sport Sharp, 3=Intelligent! */
    if (si_raw == 2u) in->si_drive = 2u;      /* Sport Sharp */
    else if (si_raw == 1u) in->si_drive = 1u; /* Sport */
    else in->si_drive = 0u;                   /* Intelligent (3 or default safe) */
    in->sw_clutch = (RD_U8(OEM_RAM_SW_CLUTCH) == 1u) ? 1u : 0u;
    in->sw_brake = (RD_U8(OEM_RAM_SW_BRAKE) == 1u) ? 1u : 0u;
    in->sw_neutral = (RD_U8(OEM_RAM_SW_NEUTRAL) == 1u) ? 1u : 0u;
    in->sw_defogger = (RD_U8(OEM_RAM_SW_DEFOGGER) == 1u) ? 1u : 0u;
    /* H-02 fix: cruise-main & cancel left 0 until bench-verified (old bit7 was crank signal!) */
    in->sw_cruise_main = 0u;
    in->sw_cruise_set = (RD_U8(OEM_RAM_SW_CRUISE_SET) == 1u) ? 1u : 0u;
    in->sw_cruise_res = (RD_U8(OEM_RAM_SW_CRUISE_RES) == 1u) ? 1u : 0u;
    in->sw_cruise_cancel = 0u;
    /* Genuine OEM crank-synchronized Knock Sum Cylinder 1..4 (E165..E168) */
    in->knock_sum_cyl[0] = RD_U8(OEM_RAM_KNOCK_SUM_C1);
    in->knock_sum_cyl[1] = RD_U8(OEM_RAM_KNOCK_SUM_C2);
    in->knock_sum_cyl[2] = RD_U8(OEM_RAM_KNOCK_SUM_C3);
    in->knock_sum_cyl[3] = RD_U8(OEM_RAM_KNOCK_SUM_C4);
    in->vbatt_v = rd_oem_f32_finite(OEM_RAM_VBATT, 14.0f);
    in->oem_fuel_cut_mask = oem_cut_4bit;
    /* H-05/H-06 fix: effective live cylinder cut mask includes retained final OEM_RAM_FCUT_MASK bits
     * even after AtlasMod clears its cut request before the next 0x044E44 / 0x045000 arbitration pass! */
    in->eff_fuel_cut_mask = ((fcut_mask & 0xFFF0u) != 0u)
                          ? 0x0Fu
                          : (uint8_t)((oem_cut_4bit | (fcut_mask & 0x0Fu)) & 0x0Fu);
    in->oem_fuel_cut = (oem_cut_4bit == 0x0Fu) ? 1u : 0u;
    in->oem_fcut_ack = (RD_U8(&g_am_phys.fcut_ack_active) != 0u &&
                        (fcut_mask & 0x000Fu) == 0x000Fu) ? 1u : 0u;
    in->raw_sw_clutch = in->sw_clutch;
}

/* Hook #0: Once-Per-Reset Pre-RTOS Startup Hook ([0x00DFA0] inside 0x00DE88, C1 + H5 fix!)
 * Runs ONCE per cold/warm reset with interrupts masked (SR.I=13) before any cyclic task wakes.
 * Fail-safe store ordering: invalidate magic FIRST, clear dbw_override_pct SECOND, clear status_flags THIRD! */
static void copy_f32_bytes_no_fpu(volatile void *dst, const volatile void *src) {
    volatile uint8_t *d = (volatile uint8_t *)dst;
    const volatile uint8_t *s = (const volatile uint8_t *)src;
    d[0] = s[0]; d[1] = s[1]; d[2] = s[2]; d[3] = s[3];
}

static void zero_f32_bytes_no_fpu(volatile void *dst) {
    volatile uint8_t *d = (volatile uint8_t *)dst;
    d[0] = 0u; d[1] = 0u; d[2] = 0u; d[3] = 0u;
}

void am_hook_boot_init(void) {
    const AtlasModConfig *cfg = flash_cfg_ptr();
    WR_U32(&g_am_tel.magic, 0u);
    zero_f32_bytes_no_fpu(&g_am_tel.dbw_override_pct);
    WR_U32(&g_am_tel.status_flags, 0u);
    copy_f32_bytes_no_fpu(&g_am_tel.active_rev_cut_rpm, &cfg->stock_rev_cut_rpm);
    copy_f32_bytes_no_fpu(&g_am_tel.active_rev_resume_rpm, &cfg->stock_rev_resume_rpm);
    WR_U32(&g_am_rtt.magic, 0u);
    WR_U32(&g_am_rtt.active_mask, 0u);
    WR_U32(&g_am_can_mb.magic, 0u);
    WR_U8(&g_am_can_mb.bb_clear_cmd, 0u);
    WR_U8(&g_am_can_mb.hud_cmd, 0u);
    WR_U32(&g_am_ng.magic, 0u);
    WR_U32(&g_am_hud.magic, 0u);
    WR_U32(&g_am_phys.magic, 0u);
    WR_U32(&g_am_phys.can_write_seq, 0u);
    WR_U8(&g_am_phys.fcut_latched_mask, 0u);
    WR_U8(&g_am_phys.oem_cyl_cut_seen, 0u);
    WR_U8(&g_am_phys.fcut_ack_active, 0u);
    WR_U8(&g_am_phys.fcut_visited_mask, 0u);
    WR_U8(&g_am_phys.can_b8_mode, 0u);
    WR_U8(&g_am_phys.can_b8_valid, 0u);
    WR_U8(&g_am_phys.preload_drain_active, 0u);
    ((oem_boot_init_fn)(uintptr_t)OEM_FN_BOOT_INIT_ORIG)();
}

/* Hooks #17..20: Coherent Non-Colliding OEM Per-Cylinder Fuel-Cut Query Hooks (H1 + H-01 + H7 fix!)
 * Latches a single 4-bit AtlasMod cut decision on c1 (always called first in 0x044E44 / 0x045000)
 * and sets fcut_ack_active ONLY after all 4 c1..c4 callbacks have positively returned cut == 1! */
static uint32_t eval_fcut_query(uint32_t oem_fn_addr, uint8_t cyl_idx_0_3) {
    uint32_t oem_cut = ((oem_fcut_query_fn)(uintptr_t)oem_fn_addr)() & 1u;
    uint8_t bit = (uint8_t)(1u << cyl_idx_0_3);
    uint32_t ret_cut;
    uint8_t visited;
    if (cyl_idx_0_3 == 0u) {
        uint8_t mask = 0u;
        if (RD_U32(&g_am_tel.magic) == ATLASMOD_MAGIC) {
            if ((RD_U32(&g_am_tel.status_flags) & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u) {
                mask = 0x0Fu;
            } else if (RD_U8(&g_am_tel.ri_omit_active) != 0u) {
                mask = (uint8_t)(1u << (RD_U8(&g_am_rt.ri_omit_cyl_idx) & 3u));
            }
        }
        WR_U8(&g_am_phys.fcut_latched_mask, mask);
        WR_U8(&g_am_phys.oem_cyl_cut_seen, (oem_cut != 0u) ? 1u : 0u);
        visited = (oem_cut != 0u || (mask & 1u) != 0u) ? 1u : 0u;
        WR_U8(&g_am_phys.fcut_visited_mask, visited);
        if (visited == 0u) {
            WR_U8(&g_am_phys.fcut_ack_active, 0u);
        }
    } else {
        uint8_t seen = RD_U8(&g_am_phys.oem_cyl_cut_seen);
        if (oem_cut != 0u) seen |= bit;
        else seen &= (uint8_t)(~bit);
        WR_U8(&g_am_phys.oem_cyl_cut_seen, seen);
    }
    ret_cut = (oem_cut != 0u || (RD_U8(&g_am_phys.fcut_latched_mask) & bit) != 0u) ? 1u : 0u;
    if (cyl_idx_0_3 != 0u) {
        visited = RD_U8(&g_am_phys.fcut_visited_mask);
        if (ret_cut != 0u) visited |= bit;
        else visited &= (uint8_t)(~bit);
        WR_U8(&g_am_phys.fcut_visited_mask, visited);
        if (cyl_idx_0_3 == 3u) {
            WR_U8(&g_am_phys.fcut_ack_active, (visited == 0x0Fu) ? 1u : 0u);
        } else if (ret_cut == 0u) {
            WR_U8(&g_am_phys.fcut_ack_active, 0u);
        }
    }
    return ret_cut;
}

uint32_t am_hook_fcut_c1(void) { return eval_fcut_query(OEM_FN_FCUT_C1, 0u); }
uint32_t am_hook_fcut_c2(void) { return eval_fcut_query(OEM_FN_FCUT_C2, 1u); }
uint32_t am_hook_fcut_c3(void) { return eval_fcut_query(OEM_FN_FCUT_C3, 2u); }
uint32_t am_hook_fcut_c4(void) { return eval_fcut_query(OEM_FN_FCUT_C4, 3u); }

/* Hook #1: MAF / Speed Density + Unified Pipeline Tick (filtered strictly to OEM_DESC_MAF!) */
float am_hook_maf(const void *desc, float maf_v) {
    AtlasModInputs in;
    const AtlasModConfig *cfg;
    const AtlasModNextGenConfig *ng_cfg;
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem_maf = ((oem_2d_fn)(uintptr_t)OEM_FN_2D_LOOKUP)(desc, maf_v);
    if (d != OEM_DESC_MAF) return oem_maf;
    cfg = flash_cfg_ptr();
    ng_cfg = flash_ng_cfg_ptr();
    ensure_runtime_initialized(cfg, ng_cfg);
    sample_oem_inputs(&in, oem_maf, maf_v);
    am_tick_full_phys(cfg, ng_cfg, &in, &g_am_can_mb,
                      &g_am_rt, &g_am_tel, &g_am_rtt, &g_am_ng, &g_am_bb, &g_am_phys);
    am_hud_tick(cfg, ng_cfg, &in, &g_am_can_mb,
                &g_am_rt, &g_am_tel, &g_am_hud);
    /* No unverified raw MIL write (H8 fix): CEL state is exposed via g_am_tel.cel_blink_state */
    return am_eval_maf(cfg, &in, &g_am_tel, &g_am_rtt);
}

/* Hook #2: Base IPW Clamp Hook (multiplicative Flex + FP slope + CL-WOT + RTT + Aquino X-Tau ratio;
 * H7 fix: does NOT zero shared Base IPW on single-cylinder Rotational Idle!) */
float am_hook_ipw_clamp(float val, float lo, float hi) {
    AtlasModInputs in;
    float clamped = ((oem_clamp_fn)(uintptr_t)OEM_FN_CLAMP)(val, lo, hi);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return clamped;
    if ((g_am_tel.status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u) {
        return 0.0f;
    }
    in.rpm = rd_oem_f32_finite(OEM_RAM_RPM, 0.0f);
    in.vbatt_v = rd_oem_f32_finite(OEM_RAM_VBATT, 14.0f);
    return am_phys_eval_base_ipw(flash_cfg_ptr(), flash_ng_cfg_ptr(), &in, &g_am_tel,
                                 &g_am_rtt, &g_am_phys, clamped, lo, hi);
}

/* Hook #2b: Final Post-Multiplier Per-Cylinder IPW Clamp ([0x0377F0] on 100V, [0x0379AC] on 200V, M-01 fix!)
 * Preserves 100% unmodified OEM clamp on the 4 intermediate pre-cylinder-lookup calls inside 0x037664/0x037820,
 * applying SPWA (<2.0 ms) and 2D dDT(V_batt, dP - dP_ref) ONLY to the 4 final per-cylinder outputs! */
float am_hook_final_ipw_clamp(float eff_pw_us, float lo, float hi) {
    AtlasModInputs in;
    uint32_t ret_pr = (uint32_t)(uintptr_t)__builtin_return_address(0);
    float clamped = ((oem_clamp_fn)(uintptr_t)OEM_FN_CLAMP)(eff_pw_us, lo, hi);
    if (ret_pr >= OEM_PR_INTERM_IPW_MIN && ret_pr <= OEM_PR_INTERM_IPW_MAX) {
        return clamped;
    }
    if (g_am_tel.magic != ATLASMOD_MAGIC) return clamped;
    if ((g_am_tel.status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u) {
        return 0.0f;
    }
    in.rpm = rd_oem_f32_finite(OEM_RAM_RPM, 0.0f);
    in.vbatt_v = rd_oem_f32_finite(OEM_RAM_VBATT, 14.0f);
    return am_phys_eval_final_ipw(flash_cfg_ptr(), flash_ng_cfg_ptr(), &in, &g_am_tel,
                                  &g_am_phys, clamped, lo, hi);
}

/* Hook #3: Base Timing 3D Lookup Hook (strictly Cruise/Power Base Timing) */
float am_hook_timing(const void *desc, float load, float rpm) {
    AtlasModInputs in;
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem = ((oem_3d_fn)(uintptr_t)OEM_FN_3D_LOOKUP)(desc, load, rpm);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem;
    if (d != OEM_DESC_TIMING_PWR && d != OEM_DESC_TIMING_CRS) return oem;
    in.load_grev = load;
    in.rpm = rpm;
    return am_eval_timing(flash_cfg_ptr(), &in, &g_am_tel, &g_am_rtt, oem);
}

/* Hook #4: Target Boost 3D Lookup Hook — STRICTLY whitelisted to OEM_DESC_BOOST_TGT (C3 fix!)
 * Barometric compensation (0xE3600 / 0xE379C) and all other lookups pass through verbatim! */
float am_hook_boost(const void *desc, float x, float y) {
    AtlasModInputs in;
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem_mmhg = ((oem_3d_fn)(uintptr_t)OEM_FN_3D_LOOKUP)(desc, x, y);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem_mmhg;
    if (d != OEM_DESC_BOOST_TGT) return oem_mmhg;
    in.rpm = y;
    return am_eval_boost_kpa(flash_cfg_ptr(), &in, &g_am_tel, &g_am_rtt,
                             oem_mmhg * MMHG_TO_KPA) * KPA_TO_MMHG;
}

/* Hook #5: WGDC Initial & Max 3D Lookup Hook */
float am_hook_wgdc(const void *desc, float x, float y) {
    AtlasModInputs in;
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem = ((oem_3d_fn)(uintptr_t)OEM_FN_3D_LOOKUP)(desc, x, y);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem;
    if (d != OEM_DESC_WG_START && d != OEM_DESC_WG_MAX) return oem;
    in.rpm = y;
    return am_phys_eval_wgdc(flash_cfg_ptr(), flash_ng_cfg_ptr(), &in, &g_am_tel,
                             &g_am_rtt, oem, (d == OEM_DESC_WG_MAX));
}

/* Hook #6: Primary Open-Loop Fueling 3D Lookup Hook (strictly whitelisted to POL1..6!) */
float am_hook_pol_fuel(const void *desc, float load, float rpm) {
    AtlasModInputs in;
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem = ((oem_3d_fn)(uintptr_t)OEM_FN_3D_LOOKUP)(desc, load, rpm);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem;
    if (d != OEM_DESC_FUEL_POL1 && d != OEM_DESC_FUEL_POL2 && d != OEM_DESC_FUEL_POL3 &&
        d != OEM_DESC_FUEL_POL4 && d != OEM_DESC_FUEL_POL5 && d != OEM_DESC_FUEL_POL6) {
        return oem;
    }
    in.load_grev = load;
    in.rpm = rpm;
    return am_eval_pol_fuel(flash_cfg_ptr(), &in, &g_am_tel, &g_am_rtt, oem);
}

/* Hook #7: Cranking IPW 2D Lookup Hook (strictly whitelisted to all 6 Crank A..F!) */
float am_hook_crank(const void *desc, float ect) {
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem = ((oem_2d_fn)(uintptr_t)OEM_FN_2D_LOOKUP)(desc, ect);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem;
    if (d != OEM_DESC_CRANK_A && d != OEM_DESC_CRANK_B && d != OEM_DESC_CRANK_C &&
        d != OEM_DESC_CRANK_D && d != OEM_DESC_CRANK_E && d != OEM_DESC_CRANK_F) {
        return oem;
    }
    return am_eval_crank_fuel(flash_cfg_ptr(), &g_am_tel, oem);
}

/* Hook #8: Tip-In Enrichment 2D Lookup Hook — STRICTLY whitelisted to Base Tip-In A/B (H3 fix!)
 * Excludes compensation multipliers (0xE6998/0xE69AC/0xE69CC) so flex never double-applies! */
float am_hook_tipin(const void *desc, float d_tps) {
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem = ((oem_2d_fn)(uintptr_t)OEM_FN_2D_LOOKUP)(desc, d_tps);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem;
    if (d != OEM_DESC_TIPIN_A && d != OEM_DESC_TIPIN_B) return oem;
    return am_phys_eval_tipin(flash_cfg_ptr(), flash_ng_cfg_ptr(), &g_am_tel, oem);
}

/* Hook #9: DBW Target Throttle Plate 3D Lookup Hook (converts 0..84 deg <-> 0..100% - H8!) */
float am_hook_dbw(const void *desc, float req_tq, float rpm) {
    AtlasModInputs in;
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem_deg = ((oem_3d_fn)(uintptr_t)OEM_FN_3D_LOOKUP)(desc, req_tq, rpm);
    float out_pct;
    uint32_t live_stat;
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem_deg;
    if (d != OEM_DESC_THROTTLE_CRS && d != OEM_DESC_THROTTLE_PWR) return oem_deg;
    live_stat = RD_U32(&g_am_tel.status_flags);
    /* Fail-closed hardware invariant (H-01 fix): preload exit drain universally suppresses ALL DBW overrides,
     * and active preload requires BOTH live AM_STAT_FUEL_CUT_REQ AND positive 4-cylinder OEM ack! */
    if (RD_U8(&g_am_phys.preload_drain_active) != 0u) {
        return oem_deg;
    }
    if ((live_stat & AM_STAT_PRELOAD_ACTIVE) != 0u &&
        ((live_stat & AM_STAT_FUEL_CUT_REQ) == 0u ||
         RD_U8(&g_am_phys.fcut_ack_active) == 0u ||
         (RD_U16(OEM_RAM_FCUT_MASK) & 0x000Fu) != 0x000Fu)) {
        return oem_deg;
    }
    in.rpm = rpm;
    out_pct = am_eval_dbw(flash_cfg_ptr(), &in, &g_am_tel, oem_deg * TPS_DEG_TO_PCT);
    return out_pct * TPS_PCT_TO_DEG;
}

/* Hook #10: Intake AVCS 3D Lookup Hook — STRICTLY Cruise/Power */
float am_hook_avcs_in(const void *desc, float load, float rpm) {
    AtlasModInputs in;
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem = ((oem_3d_fn)(uintptr_t)OEM_FN_3D_LOOKUP)(desc, load, rpm);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem;
    if (d != OEM_DESC_AVCS_IN_CRS && d != OEM_DESC_AVCS_IN_PWR) return oem;
    in.load_grev = load;
    in.rpm = rpm;
    return am_eval_avcs(flash_cfg_ptr(), &in, &g_am_tel, oem, 0);
}

/* Hook #11: Exhaust AVCS 3D Lookup Hook — STRICTLY Cruise/Power */
float am_hook_avcs_ex(const void *desc, float load, float rpm) {
    AtlasModInputs in;
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem = ((oem_3d_fn)(uintptr_t)OEM_FN_3D_LOOKUP)(desc, load, rpm);
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem;
    if (d != OEM_DESC_AVCS_EX_CRS && d != OEM_DESC_AVCS_EX_PWR) return oem;
    in.load_grev = load;
    in.rpm = rpm;
    return am_eval_avcs(flash_cfg_ptr(), &in, &g_am_tel, oem, 1);
}

/* Hook #14: Individual Per-Cylinder Ignition Timing (Cyl 1..4 = timingCylA..D) */
float am_hook_cyl_timing(const void *desc, float load, float rpm) {
    uint32_t d = (uint32_t)(uintptr_t)desc;
    float oem = ((oem_3d_fn)(uintptr_t)OEM_FN_3D_LOOKUP)(desc, load, rpm);
    int cyl = -1;
    if (g_am_tel.magic != ATLASMOD_MAGIC) return oem;
    if (d == OEM_DESC_TIMING_CYL_A) cyl = 0;
    else if (d == OEM_DESC_TIMING_CYL_B) cyl = 1;
    else if (d == OEM_DESC_TIMING_CYL_C) cyl = 2;
    else if (d == OEM_DESC_TIMING_CYL_D) cyl = 3;
    if (cyl < 0) return oem;
    return am_eval_cyl_timing(flash_ng_cfg_ptr(), &g_am_ng, cyl, oem);
}

/* =========================================================================
 * Hook #15: Bounded Transactional ECU-Side CAN SSM2 0xB8 RTT Handler (H1 & H9!)
 *   - payload_len == 4: delegates untouched to OEM_FN_CAN_B8_ORIG(4) (stock SSM2 PID writes).
 *   - payload_len >= 5 && <= 128: AtlasMod extended write [addr24:3][data:N] strictly restricted
 *     to g_am_rtt and g_am_can_mb with NaN/Inf rejection & transactional CRC32 commit!
 * ========================================================================= */
static uint32_t be32_read(const uint8_t *p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) |
           ((uint32_t)p[2] << 8)  |  (uint32_t)p[3];
}

static void be32_write(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)((v >> 24) & 0xFFu);
    p[1] = (uint8_t)((v >> 16) & 0xFFu);
    p[2] = (uint8_t)((v >> 8)  & 0xFFu);
    p[3] = (uint8_t)(v & 0xFFu);
}

static int is_be32_finite_float(uint32_t w) {
    return ((w & 0x7F800000u) != 0x7F800000u) ? 1 : 0;
}

static void send_can_b8_pos(const uint8_t *tx_buf, uint16_t tx_len) {
    uint32_t pkt[4];
    WR_U16(OEM_RAM_CAN_TX_LEN, tx_len);
    ((oem_can_tx_copy_fn)(uintptr_t)OEM_FN_CAN_TX_COPY)(0xB8u, tx_buf, tx_len);
    ((oem_can_tx_copy_fn)(uintptr_t)OEM_FN_CAN_TX_COPY)(0xB8u, (const uint8_t *)(uintptr_t)OEM_CAN_TX_TRAILER, 8u);
    pkt[0] = 0xB8u;
    pkt[1] = (uint32_t)tx_len;
    pkt[2] = 0u;
    pkt[3] = 0u;
    ((oem_can_tx_send_fn)(uintptr_t)OEM_FN_CAN_TX_SEND)(pkt);
}

void am_hook_can_b8(uint16_t payload_len) {
    uint8_t rx[128];
    uint8_t tx[72];
    uint32_t addr, end_addr, data_len;
    uint32_t rtt_base = (uint32_t)(uintptr_t)&g_am_rtt;
    uint32_t rtt_cmd_addr = rtt_base + (uint32_t)offsetof(AtlasModRttRam, commit_cmd);
    uint32_t rtt_data_start = rtt_base + (uint32_t)offsetof(AtlasModRttRam, live_boost_trim_kpa);
    uint32_t rtt_end = rtt_base + (uint32_t)sizeof(AtlasModRttRam);
    uint32_t can_base = (uint32_t)(uintptr_t)&g_am_can_mb;
    uint32_t can_end = can_base + (uint32_t)sizeof(AtlasModCanMailbox);
    uint32_t i;

    /* Preserve 100% of stock 4-byte SSM2 0xB8 PID writes untouched! */
    if (payload_len == 4u) {
        ((oem_can_b8_fn)(uintptr_t)OEM_FN_CAN_B8_ORIG)(payload_len);
        return;
    }

    if (payload_len < 5u || payload_len > 128u) {
        ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x13u, 2u);
        return;
    }

    ((oem_can_rx_fn)(uintptr_t)OEM_FN_CAN_RX)(0xB8u, rx, payload_len);

    ensure_runtime_initialized(flash_cfg_ptr(), flash_ng_cfg_ptr());

    addr = 0xFF000000u | ((uint32_t)rx[0] << 16) | ((uint32_t)rx[1] << 8) | (uint32_t)rx[2];
    data_len = (uint32_t)(payload_len - 3u);
    end_addr = addr + data_len;

    /* Command 1: Transactional COMMIT, DISARM, or Bounded READ written to g_am_rtt.commit_cmd */
    if (addr == rtt_cmd_addr) {
        uint32_t cmd = (data_len >= 4u) ? be32_read(&rx[3]) : 0u;
        if (cmd == AM_RTT_CMD_DISARM && data_len == 4u) {
            am_rtt_disarm(&g_am_rtt);
            tx[0] = 0xF8u; tx[1] = 0x00u;
            be32_write(&tx[2], g_am_rtt.active_mask);
            be32_write(&tx[6], g_am_rtt.revision_counter);
            send_can_b8_pos(tx, 10u);
            return;
        }
        if (cmd == AM_RTT_CMD_COMMIT && data_len == 16u) {
            uint32_t exp_rev  = be32_read(&rx[7]);
            uint32_t new_mask = be32_read(&rx[11]);
            uint32_t exp_crc  = be32_read(&rx[15]);
            if (!am_rtt_commit(&g_am_rtt, exp_rev, new_mask, exp_crc)) {
                ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x72u, 2u);
                return;
            }
            tx[0] = 0xF8u; tx[1] = 0x00u;
            be32_write(&tx[2], g_am_rtt.active_mask);
            be32_write(&tx[6], g_am_rtt.revision_counter);
            send_can_b8_pos(tx, 10u);
            return;
        }
        /* H-01 fix: Bounded ECU-side RTT RAM readback (stock CAN 0xA8 blocks addr >= 0x350!) */
        if (cmd == AM_RTT_CMD_READ && data_len == 8u) {
            uint32_t r_off = ((uint32_t)rx[7] << 8) | (uint32_t)rx[8];
            uint32_t r_len = ((uint32_t)rx[9] << 8) | (uint32_t)rx[10];
            if (r_len == 0u || r_len > 64u || (r_off + r_len) > (uint32_t)sizeof(AtlasModRttRam)) {
                ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x31u, 2u);
                return;
            }
            tx[0] = 0xF8u; tx[1] = 0x00u;
            for (i = 0u; i < r_len; ++i) {
                tx[2u + i] = ((const volatile uint8_t *)&g_am_rtt)[r_off + i];
            }
            send_can_b8_pos(tx, (uint16_t)(2u + r_len));
            return;
        }
        ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x31u, 2u);
        return;
    }

    /* Command 2: Strictly aligned float payload write into g_am_rtt data region
     * C-04 fix: FORBID ANY write (even 4 bytes!) to trims/VE/Spark while that bit is ACTIVE!
     * Forces disarm -> write -> CRC32 + bounds commit so unvalidated values NEVER take effect! */
    if (addr >= rtt_data_start && end_addr <= rtt_end && end_addr > addr) {
        uint32_t ve_start = rtt_base + (uint32_t)offsetof(AtlasModRttRam, ve_table_pct);
        uint32_t spk_start = rtt_base + (uint32_t)offsetof(AtlasModRttRam, flex_spark_delta_deg);
        if ((addr & 3u) != 0u || (data_len & 3u) != 0u) {
            ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x31u, 2u);
            return;
        }
        if ((g_am_rtt.active_mask & AM_RTT_TRIMS_ENABLE) != 0u && addr < ve_start) {
            ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x22u, 2u);
            return;
        }
        if ((g_am_rtt.active_mask & AM_RTT_VE_ENABLE) != 0u &&
            addr < spk_start && end_addr > ve_start) {
            ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x22u, 2u);
            return;
        }
        if ((g_am_rtt.active_mask & AM_RTT_FLEX_SPK_ENABLE) != 0u &&
            end_addr > spk_start) {
            ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x22u, 2u);
            return;
        }
        for (i = 0u; i < data_len; i += 4u) {
            if (!is_be32_finite_float(be32_read(&rx[3u + i]))) {
                ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x31u, 2u);
                return;
            }
        }
        for (i = 0u; i < data_len; i += 4u) {
            *(volatile uint32_t *)(uintptr_t)(addr + i) = be32_read(&rx[3u + i]);
        }
        tx[0] = 0xF8u; tx[1] = 0x00u;
        be32_write(&tx[2], g_am_rtt.revision_counter);
        send_can_b8_pos(tx, 6u);
        return;
    }

    /* Command 3: Write into g_am_can_mb
     * H-05 + H4 fix: require aligned 4-byte word writes across header + floats (offsets 0..76) & reject non-finite floats! */
    if (addr >= can_base && end_addr <= can_end && end_addr > addr) {
        uint32_t flt_start = can_base + (uint32_t)offsetof(AtlasModCanMailbox, wideband_lambda);
        uint32_t word_end  = can_base + (uint32_t)offsetof(AtlasModCanMailbox, bb_clear_cmd);
        int touches_words = (addr < word_end);
        if (touches_words) {
            if ((addr & 3u) != 0u || (data_len & 3u) != 0u || (end_addr > word_end && (end_addr & 3u) != 0u)) {
                ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x31u, 2u);
                return;
            }
            for (i = 0u; i < data_len; i += 4u) {
                uint32_t a = addr + i;
                if (a >= flt_start && (a + 4u) <= word_end) {
                    if (!is_be32_finite_float(be32_read(&rx[3u + i]))) {
                        ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x31u, 2u);
                        return;
                    }
                }
            }
            /* H-03A.1 + H-03A.2 + H-03B preflighted ping-pong committed-generation boundary:
             *  - Mark sticky can_b8_mode = 1 so raw direct-mailbox fallback is permanently disabled!
             *  - Preflight `magic` and `heartbeat_seq` BEFORE writing any sensor payload words into
             *    `g_am_can_mb`, so a rejected combined packet (0, duplicate, or backward seq) can NEVER
             *    stage bogus sensor values for a subsequent heartbeat-only commit (`H-03A.1`)!
             *  - Explicit bridge-restart handshake (`magic == 0` AND `heartbeat_seq == 0` in one reset write):
             *    invalidates `can_b8_valid = 0`, increments the 7-bit bridge epoch (`bank_pad`), and resets
             *    `can_banks[0..1].seq = 0` without touching 1 kHz control-owned `wb_lockout_seq` (`H-03A.2`)! */
            uint32_t seq_addr = can_base + (uint32_t)offsetof(AtlasModCanMailbox, heartbeat_seq);
            int has_seq_word = 0;
            int has_magic_word = 0;
            uint32_t seq_val = 0u;
            uint32_t magic_val = 0u;
            uint32_t eff_magic;
            uint32_t last_b8_seq;
            uint32_t wseq;
            if (g_am_phys.magic != AM_PHYSICS_MAGIC) {
                am_phys_init(&g_am_phys);
            }
            /* Pass 1: Read-only preflight scan of incoming packet header words (ZERO writes to g_am_can_mb!) */
            for (i = 0u; i < data_len; i += 4u) {
                uint32_t a = addr + i;
                uint32_t v = be32_read(&rx[3u + i]);
                if (a == can_base) {
                    has_magic_word = 1;
                    magic_val = v;
                } else if (a == seq_addr) {
                    has_seq_word = 1;
                    seq_val = v;
                }
            }
            last_b8_seq = g_am_phys.can_banks[RD_U8(&g_am_phys.can_published_bank) & 1u].seq;
            wseq = RD_U32(&g_am_phys.can_write_seq);
            WR_U8(&g_am_phys.can_b8_mode, 1u);
            WR_U32(&g_am_phys.can_write_seq, (wseq | 1u));
            AM_SH2E_BARRIER();
            eff_magic = has_magic_word ? magic_val : RD_U32(&g_am_can_mb.magic);

            if (has_magic_word && magic_val == 0u && has_seq_word && seq_val == 0u) {
                /* Explicit bridge-restart handshake [magic=0, seq=0]: advance 7-bit epoch & reset seq! */
                uint8_t next_ep = (uint8_t)((g_am_phys.can_banks[0].bank_pad + 1u) & 0x7Fu);
                for (i = 0u; i < data_len; i += 4u) {
                    uint32_t a = addr + i;
                    if (a != seq_addr) {
                        *(volatile uint32_t *)(uintptr_t)a = be32_read(&rx[3u + i]);
                    }
                }
                *(volatile uint32_t *)(uintptr_t)seq_addr = 0u;
                WR_U8(&g_am_phys.can_b8_valid, 0u);
                AM_SH2E_BARRIER();
                g_am_phys.can_banks[0].bank_pad = next_ep;
                g_am_phys.can_banks[1].bank_pad = next_ep;
                g_am_phys.can_banks[0].seq = 0u;
                g_am_phys.can_banks[1].seq = 0u;
            } else if (eff_magic != AM_CAN_MAILBOX_MAGIC) {
                /* Invalid magic transaction: invalidate active B8 stream without staging stale-seq payloads! */
                WR_U8(&g_am_phys.can_b8_valid, 0u);
                AM_SH2E_BARRIER();
                if (has_magic_word) {
                    uint8_t next_ep = (uint8_t)((g_am_phys.can_banks[0].bank_pad + 1u) & 0x7Fu);
                    *(volatile uint32_t *)(uintptr_t)can_base = magic_val;
                    g_am_phys.can_banks[0].bank_pad = next_ep;
                    g_am_phys.can_banks[1].bank_pad = next_ep;
                }
                if (has_seq_word && am_can_seq_is_newer(seq_val, last_b8_seq)) {
                    *(volatile uint32_t *)(uintptr_t)seq_addr = seq_val;
                    g_am_phys.can_banks[0].seq = seq_val;
                    g_am_phys.can_banks[1].seq = seq_val;
                }
            } else if (has_seq_word) {
                /* Valid 'CANM' commit packet: apply payload words ONLY when seq_val strictly advances! */
                if (am_can_seq_is_newer(seq_val, last_b8_seq)) {
                    for (i = 0u; i < data_len; i += 4u) {
                        uint32_t a = addr + i;
                        if (a != seq_addr) {
                            *(volatile uint32_t *)(uintptr_t)a = be32_read(&rx[3u + i]);
                        }
                    }
                    *(volatile uint32_t *)(uintptr_t)seq_addr = seq_val;
                    am_can_commit_b8_snapshot(flash_ng_cfg_ptr(), &g_am_can_mb, &g_am_phys, seq_val);
                }
            } else {
                /* Separate staging write (no heartbeat_seq word): stage into mailbox without publishing! */
                for (i = 0u; i < data_len; i += 4u) {
                    *(volatile uint32_t *)(uintptr_t)(addr + i) = be32_read(&rx[3u + i]);
                }
            }
            /* Note: byte-only tail commands (offsets 76..79: bb_clear_cmd, tc_mode_override, hud_cmd) are
             * independent edge-triggered operator controls and intentionally do not alter sensor bank ownership. */
            AM_SH2E_BARRIER();
            WR_U32(&g_am_phys.can_write_seq, ((wseq | 1u) + 1u));
        } else {
            for (i = 0u; i < data_len; ++i) {
                *(volatile uint8_t *)(uintptr_t)(addr + i) = rx[3u + i];
            }
        }
        tx[0] = 0xF8u; tx[1] = 0x00u;
        be32_write(&tx[2], g_am_can_mb.heartbeat_seq);
        send_can_b8_pos(tx, 6u);
        return;
    }

    /* Everything outside g_am_rtt & g_am_can_mb is HARD-REJECTED! */
    ((oem_can_nrc_fn)(uintptr_t)OEM_FN_CAN_NRC)(0xB8u, 0x31u, 2u);
}

/* =========================================================================
 * Hook #16: Stealth Factory Cluster & Center-Dash MFD Ghost HUD CAN TX Hook
 *   - Intercepts literal-pool calls to 0x0001911E ONLY for idx 1 (0x140), 3 (0x144),
 *     4 (0x360), and 5 (0x361). CAN 0x141 (idx 2, VDC/DCCD torque) is NEVER hooked!
 *   - Zero FPU usage: live stationary VDC/DCCD safety gate on 0x140 checks IEEE-754
 *     float words in pure integer registers (NaN/Inf fail-closed -> stock RPM!).
 * ========================================================================= */
static int ieee_f32_below_pos_limit(uint32_t raw, uint32_t pos_limit_bits) {
    if ((raw & 0x7F800000u) == 0x7F800000u) return 0; /* NaN / Inf -> fail-closed! */
    if ((raw & 0x80000000u) != 0u) {
        /* Allow small negative zero-offset noise [-1.0f .. -0.0f]; reject negative garbage */
        return ((raw & 0x7FFFFFFFu) <= 0x3F800000u) ? 1 : 0;
    }
    return (raw < pos_limit_bits) ? 1 : 0;
}

static int live_can_140_stationary_safe(void) {
    uint32_t raw_rpm = RD_U32(OEM_RAM_RPM);
    /* vss_kph < 0.5f (0x3F000000), pedal_pct < 3.0f (0x40400000),
     * M1 fix: require valid finite RPM (-1.0..12000.0 = 0x463B8000) BEFORE neutral/clutch exception! */
    if (!ieee_f32_below_pos_limit(RD_U32(OEM_RAM_VSS_KPH), 0x3F000000u)) return 0;
    if (!ieee_f32_below_pos_limit(RD_U32(OEM_RAM_PEDAL_PCT), 0x40400000u)) return 0;
    if (!ieee_f32_below_pos_limit(raw_rpm, 0x463B8000u)) return 0;
    if (!ieee_f32_below_pos_limit(raw_rpm, 0x43C80000u) &&
        RD_U8(OEM_RAM_SW_NEUTRAL) != 1u &&
        RD_U8(OEM_RAM_SW_CLUTCH) != 1u) {
        return 0;
    }
    return 1;
}

uint32_t am_hook_can_tx(uint32_t idx) {
    /* MUST use volatile RD_U32 so GCC -Os never constant-folds Flash CAL_CAVE calibration edits!
     * M2 fix: require non-expired producer freshness budget so a stalled producer reverts to OEM CAN. */
    if ((RD_U32(&g_atlasmod_ng_cfg.ng_feature_mask) & AM_NG_GHOST_HUD) != 0u &&
        g_am_hud.magic == AM_HUD_MAGIC &&
        g_am_hud.tx_fresh_budget > 0u) {
        g_am_hud.tx_fresh_budget--;
        switch (idx & 0xFFu) {
            case 1u:
                am_hud_apply_140((uint8_t *)(uintptr_t)OEM_RAM_CAN_BUF_140,
                                 &g_am_hud, live_can_140_stationary_safe());
                break;
            case 3u:
                am_hud_apply_144((uint8_t *)(uintptr_t)OEM_RAM_CAN_BUF_144, &g_am_hud);
                break;
            case 4u:
                am_hud_apply_360((uint8_t *)(uintptr_t)OEM_RAM_CAN_BUF_360, &g_am_hud);
                break;
            case 5u:
                am_hud_apply_361((uint8_t *)(uintptr_t)OEM_RAM_CAN_BUF_361, &g_am_hud);
                break;
            default:
                break;
        }
    }
    return ((oem_can_tx_idx_fn)(uintptr_t)OEM_FN_CAN_TX_IDX)(idx);
}

typedef struct {
    uint32_t magic;
    uint32_t abi_version;
    const void *cfg_addr;
    void *telemetry_addr;
    void *rtt_addr;
    void *rev_cut_rpm_addr;
    void *rev_resume_rpm_addr;
    void *fn_maf;
    void *fn_ipw_clamp;
    void *fn_timing;
    void *fn_boost;
    void *fn_wgdc;
    void *fn_pol_fuel;
    void *fn_crank;
    void *fn_tipin;
    void *fn_dbw;
    void *fn_avcs_in;
    void *fn_avcs_ex;
    /* v2.1 Next-Gen & CAN RTT exports */
    const void *ng_cfg_addr;
    void *can_mailbox_addr;
    void *nextgen_state_addr;
    void *blackbox_addr;
    void *fn_cyl_timing;
    void *fn_can_b8;
    void *ram_start;
    void *ram_end;
    uint32_t cfg_size;
    uint32_t ng_cfg_size;
    uint32_t rtt_size;
    uint32_t can_mb_size;
    uint32_t ng_state_size;
    uint32_t telemetry_size;
    uint32_t blackbox_size;
    void *hud_state_addr;
    void *fn_can_tx;
    uint32_t hud_state_size;
    void *physics_state_addr;
    uint32_t physics_state_size;
    void *fn_boot_init;
    void *fn_fcut_c1;
    void *fn_fcut_c2;
    void *fn_fcut_c3;
    void *fn_fcut_c4;
    void *fn_final_ipw_clamp;
} AtlasModExportHeader;

__attribute__((section(".atlasmod_header"), aligned(4), used))
const AtlasModExportHeader g_atlasmod_header = {
    ATLASMOD_MAGIC,
    ATLASMOD_ABI_VERSION,
    &g_atlasmod_cfg,
    &g_am_tel,
    &g_am_rtt,
    &g_am_tel.active_rev_cut_rpm,
    &g_am_tel.active_rev_resume_rpm,
    (void *)am_hook_maf,
    (void *)am_hook_ipw_clamp,
    (void *)am_hook_timing,
    (void *)am_hook_boost,
    (void *)am_hook_wgdc,
    (void *)am_hook_pol_fuel,
    (void *)am_hook_crank,
    (void *)am_hook_tipin,
    (void *)am_hook_dbw,
    (void *)am_hook_avcs_in,
    (void *)am_hook_avcs_ex,
    &g_atlasmod_ng_cfg,
    &g_am_can_mb,
    &g_am_ng,
    &g_am_bb,
    (void *)am_hook_cyl_timing,
    (void *)am_hook_can_b8,
    (void *)&g_am_rtt,
    (void *)((uint8_t *)&g_am_phys + sizeof(g_am_phys)),
    (uint32_t)sizeof(AtlasModConfig),
    (uint32_t)sizeof(AtlasModNextGenConfig),
    (uint32_t)sizeof(AtlasModRttRam),
    (uint32_t)sizeof(AtlasModCanMailbox),
    (uint32_t)sizeof(AtlasModNextGenState),
    (uint32_t)sizeof(AtlasModTelemetry),
    (uint32_t)sizeof(AtlasModBlackBox),
    &g_am_hud,
    (void *)am_hook_can_tx,
    (uint32_t)sizeof(AtlasModHudState),
    &g_am_phys,
    (uint32_t)sizeof(AtlasModPhysicsState),
    (void *)am_hook_boot_init,
    (void *)am_hook_fcut_c1,
    (void *)am_hook_fcut_c2,
    (void *)am_hook_fcut_c3,
    (void *)am_hook_fcut_c4,
    (void *)am_hook_final_ipw_clamp
};
