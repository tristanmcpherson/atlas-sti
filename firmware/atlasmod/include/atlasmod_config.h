#ifndef ATLASMOD_CONFIG_H
#define ATLASMOD_CONFIG_H

#include "atlasmod_types.h"

#define AM_VE_RPM_BINS     16
#define AM_VE_MAP_BINS     16
#define AM_HYBRID_RPM_BINS 8
#define AM_HYBRID_MAP_BINS 8
#define AM_FLEX_RPM_BINS   16
#define AM_FLEX_LOAD_BINS  16
#define AM_AVCS_RPM_BINS   8
#define AM_AVCS_LOAD_BINS  8
#define AM_MAP_SLOTS       4
#define AM_GEARS           6

/* Calibration profile for each of the 4 switchable map slots (100% SI units) */
typedef struct {
    float boost_cap_kpa;
    float wgdc_cap_pct;
    float timing_offset_deg;
    float pol_fuel_mult;
    float dbw_cap_pct;
    float rev_limit_rpm;
    uint8_t valet_flag;
    uint8_t reserved[3];
} AtlasModMapSlot;

/* Complete Flash Calibration Block (linked in CAL_CAVE) */
typedef struct {
    uint32_t magic;
    uint32_t abi_version;
    uint32_t feature_mask;      /* AM_FEAT_* bitmask (conservative safe defaults!) */
    uint32_t tick_hz;           /* Nominal main loop rate (default 100 Hz) */
    uint32_t switch_debounce_ms;/* Switch debounce time in ms (unified 20 ms default) */

    /* --- 1. Speed Density & Hybrid MAF/SD --- */
    float sd_k_const;           /* (2.457 L * 28.97) / (120 * 8.3145) = 0.07134 for EJ257 */
    float sd_charge_ect_weight;
    float sd_baro_ref_kpa;
    float sd_baro_ve_slope;
    float sd_maf_floor_gps;
    float sd_maf_ceil_gps;
    float ve_rpm_axis[AM_VE_RPM_BINS];
    float ve_map_kpa_axis[AM_VE_MAP_BINS];
    float ve_table_pct[AM_VE_RPM_BINS][AM_VE_MAP_BINS];
    float hybrid_rpm_axis[AM_HYBRID_RPM_BINS];
    float hybrid_map_kpa_axis[AM_HYBRID_MAP_BINS];
    float hybrid_sd_weight[AM_HYBRID_RPM_BINS][AM_HYBRID_MAP_BINS];

    /* --- 2. Analog Input Router --- */
    uint8_t in_ethanol;
    uint8_t in_fuel_pressure;
    uint8_t in_oil_pressure;
    uint8_t in_wideband;
    uint8_t in_meth_flow;
    uint8_t in_aux_switch;
    uint8_t reserved_in[2];

    /* --- 3. Flex Fuel Calibration + 8x8 Intake & Exhaust AVCS Flex Delta Tables --- */
    float eth_v_min;
    float eth_v_max;
    float eth_fault_lo_v;
    float eth_fault_hi_v;
    float eth_fault_default_pct;
    float eth_e0_ipw_mult;
    float eth_e100_ipw_mult;
    float eth_e10_boost_kpa;
    float eth_e85_boost_kpa;
    float eth_e85_wgdc_add_pct;
    float eth_e85_pol_mult;
    float eth_e85_crank_mult;
    float eth_e85_tipin_mult;
    float flex_rpm_axis[AM_FLEX_RPM_BINS];
    float flex_load_axis[AM_FLEX_LOAD_BINS];
    float flex_spark_delta_deg[AM_FLEX_RPM_BINS][AM_FLEX_LOAD_BINS];
    float avcs_rpm_axis[AM_AVCS_RPM_BINS];
    float avcs_load_axis[AM_AVCS_LOAD_BINS];
    float flex_avcs_in_delta_deg[AM_AVCS_RPM_BINS][AM_AVCS_LOAD_BINS];
    float flex_avcs_ex_delta_deg[AM_AVCS_RPM_BINS][AM_AVCS_LOAD_BINS];

    /* --- 4. Multi-Map Switching & Anti-Theft PIN --- */
    uint8_t map_switch_source;
    uint8_t feedback_mode;
    uint8_t default_slot;
    uint8_t pin_length;
    uint8_t pin_code[4];
    AtlasModMapSlot slots[AM_MAP_SLOTS];

    /* --- 5. Boost-by-Gear & Traction Trim --- */
    float gear_boost_cap_kpa[AM_GEARS];
    float gear_wgdc_cap_pct[AM_GEARS];
    float gear_rev_limit_rpm[AM_GEARS];
    float traction_max_accel_kph_s;
    float traction_gain_kpa;
    float traction_max_pull_kpa;

    /* --- 6. Launch Control (2-Step) --- */
    uint8_t lc_cut_mode;
    uint8_t lc_cruise_adjust;
    uint8_t reserved_lc[2];
    float lc_rpm_default;
    float lc_rpm_min;
    float lc_rpm_max;
    float lc_rpm_step;
    float lc_hyst_rpm;
    float lc_max_vss_kph;
    float lc_min_tps_pct;
    float lc_timing_retard_deg;
    float lc_fuel_mult;
    float lc_wgdc_hold_pct;

    /* --- 7. Flat-Foot Shifting (FFS) --- */
    uint8_t ffs_cut_mode;
    uint8_t ffs_dynamic_mode;
    uint8_t reserved_ffs[2];
    float ffs_fixed_rpm;
    float ffs_rpm_drop;
    float ffs_min_rpm;
    float ffs_min_vss_kph;
    float ffs_min_tps_pct;
    float ffs_hyst_rpm;
    float ffs_timing_retard_deg;
    float ffs_fuel_mult;
    uint32_t ffs_max_hold_ms;

    /* --- 8. Rolling Launch --- */
    uint8_t rolling_trigger;
    uint8_t rolling_cut_mode;
    uint8_t reserved_roll[2];
    float rolling_min_vss_kph;
    float rolling_min_tps_pct;
    float rolling_min_rpm;
    float rolling_rpm_offset;
    float rolling_hyst_rpm;
    float rolling_timing_retard_deg;
    float rolling_fuel_mult;
    float rolling_wgdc_hold_pct;
    uint32_t rolling_max_ms;

    /* --- 9. Auto-Blip --- */
    uint8_t blip_mode_mask;
    uint8_t blip_require_brake;
    uint8_t reserved_blip[2];
    float blip_min_vss_kph;
    float blip_min_rpm;
    float blip_max_rpm;
    float blip_max_tps_pct;
    float blip_base_dbw_pct;
    float blip_rpm_gain_pct;
    uint32_t blip_duration_ms;

    /* --- 10. Overrun Burble --- */
    float burble_min_rpm;
    float burble_max_rpm;
    float burble_max_tps_pct;
    float burble_min_ect_c;
    float burble_timing_deg;
    float burble_fuel_mult;
    uint32_t burble_max_ms;

    /* --- 11. Rotational Idle & Rally ALS --- */
    uint8_t ri_cadence;
    uint8_t ri_trigger;
    uint8_t als_trigger;
    uint8_t reserved_als;
    float ri_target_rpm;
    float ri_dbw_bypass_pct;
    float ri_min_ect_c;
    float ri_max_ect_c;
    uint32_t ri_qualify_ms;
    uint32_t ri_max_active_ms;

    float als_min_rpm;
    float als_max_tps_pct;
    float als_min_vss_kph;
    float als_max_ect_c;
    float als_dbw_crack_pct;
    float als_timing_retard_deg;
    float als_fuel_mult;
    uint32_t als_max_active_ms;
    uint32_t als_cooldown_ms;

    /* --- 12. Fuel Pressure & Multi-Sensor Failsafes --- */
    uint8_t fp_is_gauge;
    uint8_t reserved_fp[3];
    float fp_v_min;
    float fp_v_max;
    float fp_kpa_min;
    float fp_kpa_max;
    float fp_offset_kpa;
    float fp_ref_diff_kpa;
    float fp_boost_gate_kpa;
    float fp_rpm_gate;
    float fp_min_diff_kpa;
    uint32_t fp_debounce_ms;
    float fp_cut_boost_kpa;

    float map_overboost_kpa;    /* Default 280 kPa matching stock 303.7 kPa MAP ceiling */
    float knock_cel_fbkc_deg;
    float knock_cel_flkc_deg;
    float knock_cel_iam_min;
    float knock_severe_fbkc_deg;
    float knock_severe_iam_min;

    float wb_v_min;
    float wb_v_max;
    float wb_lambda_min;
    float wb_lambda_max;
    float wb_lean_gate_kpa;
    float wb_lean_max_lambda;
    uint32_t wb_lean_ms;

    float meth_gate_kpa;
    float meth_min_v;
    uint32_t meth_ms;

    float oil_v_min;
    float oil_v_max;
    float oil_kpa_max;
    float oil_rpm_gate;
    float oil_min_kpa;
    uint32_t oil_ms;

    float overheat_ect_c;
    float overheat_iat_c;
    float overheat_rev_limit;
    float overheat_boost_kpa;

    float stock_rev_cut_rpm;    /* Preserves OEM 6700 RPM default */
    float stock_rev_resume_rpm; /* Preserves OEM 6600 RPM default */
} AtlasModConfig;

/* Real-Time Tuning (RTT) Transactional RAM Shadow Block (in FREE_RAM 0xFFFF1300) */
#define AM_RTT_VE_ENABLE       (1u << 0)
#define AM_RTT_FLEX_SPK_ENABLE (1u << 1)
#define AM_RTT_TRIMS_ENABLE    (1u << 2)
#define AM_RTT_AUTOVE_ARMED    (1u << 3) /* Explicit persistent operator arm bit for Auto-VE */

#define AM_RTT_CMD_COMMIT      0x434D4954u /* 'CMIT': verify rev + CRC32 + bounds, then activate */
#define AM_RTT_CMD_DISARM      0x44495341u /* 'DISA': immediately set active_mask = 0 & rev++ */
#define AM_RTT_CMD_READ        0x52454144u /* 'READ': bounded readback of g_am_rtt [off:2, len:2] */

typedef struct {
    uint32_t magic;              /* ATLASMOD_RTT_MAGIC ('RTT2') */
    uint32_t active_mask;        /* Atomically updated ONLY via AM_RTT_CMD_COMMIT / DISARM */
    uint32_t revision_counter;   /* Monotonic revision counter for conflict detection */
    uint32_t payload_crc32;      /* IEEE CRC32 over live trims + ve_table + flex_spark */
    uint32_t commit_cmd;         /* Write AM_RTT_CMD_COMMIT/DISARM via CAN 0xB8 */
    float live_boost_trim_kpa;   /* Clamped -100..+55 kPa */
    float live_wgdc_trim_pct;    /* Clamped -50..+30 % */
    float live_timing_trim_deg;  /* Clamped -15..+10 deg */
    float live_fuel_trim_mult;   /* Clamped 0.70..1.30 */
    float ve_table_pct[AM_VE_RPM_BINS][AM_VE_MAP_BINS];
    float flex_spark_delta_deg[AM_FLEX_RPM_BINS][AM_FLEX_LOAD_BINS];
} AtlasModRttRam;

#endif /* ATLASMOD_CONFIG_H */
