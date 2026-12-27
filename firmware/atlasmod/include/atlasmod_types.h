#ifndef ATLASMOD_TYPES_H
#define ATLASMOD_TYPES_H

#include <stdint.h>

/* Magic identifiers */
#define ATLASMOD_MAGIC        0x414D4F44u /* 'AMOD' */
#define ATLASMOD_ABI_VERSION  0x00020100u /* v2.1 (provably free RAM, CAN 0xB8 RTT, unified safety) */
#define ATLASMOD_RTT_MAGIC    0x52545432u /* 'RTT2' */

/* Feature enable bitmask (AtlasModConfig.feature_mask) */
#define AM_FEAT_SPEED_DENSITY    (1u << 0)
#define AM_FEAT_MAF_SD_HYBRID    (1u << 1)
#define AM_FEAT_FLEX_FUEL        (1u << 2)
#define AM_FEAT_FLEX_EXTENDED    (1u << 3)  /* WGDC, POL, Crank, TipIn, 8x8 AVCS flex */
#define AM_FEAT_MAP_SWITCH       (1u << 4)
#define AM_FEAT_VALET_PIN        (1u << 5)
#define AM_FEAT_BOOST_BY_GEAR    (1u << 6)
#define AM_FEAT_TRACTION_TRIM    (1u << 7)
#define AM_FEAT_LAUNCH_CONTROL   (1u << 8)
#define AM_FEAT_FLAT_FOOT_SHIFT  (1u << 9)
#define AM_FEAT_ROLLING_LAUNCH   (1u << 10)
#define AM_FEAT_AUTO_BLIP        (1u << 11)
#define AM_FEAT_BURBLE           (1u << 12)
#define AM_FEAT_ROTATIONAL_IDLE  (1u << 13) /* Experimental: requires crank-sync before enabling */
#define AM_FEAT_ANTI_LAG         (1u << 14)
#define AM_FEAT_KNOCK_CEL        (1u << 15)
#define AM_FEAT_FAILSAFES        (1u << 16)
#define AM_FEAT_RTT              (1u << 17)
#define AM_FEAT_FP_COMP          (1u << 18) /* sqrt(P_ref / P_diff) IPW compensation */

/* Strict exclusive active motorsport / safety mode */
typedef enum {
    AM_MODE_NORMAL          = 0,
    AM_MODE_PIN_LOCKED      = 1,
    AM_MODE_FAILSAFE_CUT    = 2,
    AM_MODE_VALET           = 3,
    AM_MODE_LAUNCH          = 4,
    AM_MODE_FFS             = 5,
    AM_MODE_ROLLING_LAUNCH  = 6,
    AM_MODE_ALS             = 7,
    AM_MODE_AUTOBLIP        = 8,
    AM_MODE_ROTATIONAL_IDLE = 9,
    AM_MODE_BURBLE          = 10
} AtlasModActiveMode;

/* Live status bitmask (AtlasModTelemetry.status_flags) */
#define AM_STAT_SD_ACTIVE         (1u << 0)
#define AM_STAT_FLEX_VALID        (1u << 1)
#define AM_STAT_LC_ACTIVE         (1u << 2)
#define AM_STAT_FFS_ACTIVE        (1u << 3)
#define AM_STAT_ROLLING_ACTIVE    (1u << 4)
#define AM_STAT_AUTOBLIP_ACTIVE   (1u << 5)
#define AM_STAT_BURBLE_ACTIVE     (1u << 6)
#define AM_STAT_RI_ACTIVE         (1u << 7)
#define AM_STAT_ALS_ACTIVE        (1u << 8)
#define AM_STAT_VALET_ACTIVE      (1u << 9)
#define AM_STAT_PIN_LOCKED        (1u << 10)
#define AM_STAT_RTT_ACTIVE        (1u << 11)
#define AM_STAT_CEL_BLINK_REQ     (1u << 12)
#define AM_STAT_TIMING_RETARD_CUT (1u << 13) /* Timing-retard soft cut (no coil-driver ignition kill) */
#define AM_STAT_SPARK_CUT_REQ     AM_STAT_TIMING_RETARD_CUT /* Alias for compatibility */
#define AM_STAT_FUEL_CUT_REQ      (1u << 14)
#define AM_STAT_TRACTION_ACTIVE   (1u << 15)
#define AM_STAT_FP_COMP_ACTIVE    (1u << 16)
#define AM_STAT_PRELOAD_ACTIVE    (1u << 17) /* Porsche 992 cold air-pump boost preload active */

/* Fault / Failsafe bitmask (AtlasModTelemetry.fault_flags) */
#define AM_FAULT_ETHANOL_SENSOR   (1u << 0)
#define AM_FAULT_FP_SENSOR        (1u << 1)
#define AM_FAULT_FP_LOW_ACTIVE    (1u << 2)
#define AM_FAULT_FP_LOW_LATCHED   (1u << 3)
#define AM_FAULT_MAP_OVERBOOST    (1u << 4)
#define AM_FAULT_KNOCK_WARN       (1u << 5)
#define AM_FAULT_KNOCK_SEVERE     (1u << 6)
#define AM_FAULT_WB_LEAN          (1u << 7)
#define AM_FAULT_METH_FLOW        (1u << 8)
#define AM_FAULT_OIL_PRESSURE     (1u << 9)
#define AM_FAULT_OVERHEAT_ECT     (1u << 10)
#define AM_FAULT_OVERHEAT_IAT     (1u << 11)
#define AM_FAULT_MAP_SENSOR       (1u << 12) /* MAP out-of-range / NaN / dropout */
#define AM_FAULT_CAN_TIMEOUT      (1u << 13) /* CAN virtual sensor watchdog expired */
#define AM_FAULT_EGT_OVERTEMP     (1u << 14) /* Per-cylinder EGT limit exceeded */
#define AM_FAULT_OIL_OVERTEMP     (1u << 15) /* CAN oil temp limit exceeded */

/* Generic analog input channel routing */
typedef enum {
    AM_IN_NONE    = 0,
    AM_IN_TGV_L   = 1, /* D10 / B137-10 */
    AM_IN_TGV_R   = 2, /* D11 / B137-11 */
    AM_IN_REAR_O2 = 3, /* C20 / B136-20 */
    AM_IN_SEC_AIR = 4  /* D9  / B137-9  */
} AtlasModInputChannel;

/* Map switch trigger source */
typedef enum {
    AM_MAPSW_DISABLED = 0,
    AM_MAPSW_SIDRIVE  = 1, /* I=0, S=1, S#=2 */
    AM_MAPSW_CRUISE   = 2, /* Cruise OFF: RES+ / SET- / CANCEL=default */
    AM_MAPSW_DEFOGGER = 3  /* Toggle Slot 0 <-> Slot 1 */
} AtlasModMapSwitchSource;

/* Launch / FFS cut strategy (honest: timing-retard + fuel cut, not hardware coil-driver cut) */
typedef enum {
    AM_CUT_FUEL          = 0,
    AM_CUT_TIMING_RETARD = 1,
    AM_CUT_SPARK         = 1, /* Compatibility alias */
    AM_CUT_HYBRID        = 2
} AtlasModCutMode;

/* Cluster visual feedback mode */
typedef enum {
    AM_FEEDBACK_NONE   = 0,
    AM_FEEDBACK_CEL    = 1,
    AM_FEEDBACK_CRUISE = 2,
    AM_FEEDBACK_TACH   = 3
} AtlasModFeedbackMode;

/* Live sensor snapshot — STRICT UNIFIED SI UNITS (kPa, C, kph, deg, g/s, g/rev, %, V) */
typedef struct {
    float rpm;
    float map_kpa;            /* Absolute kPa (checked for plausibility before SD math!) */
    float baro_kpa;           /* Live atmospheric pressure absolute kPa */
    float iat_c;
    float ect_c;
    float vss_kph;
    float throttle_pct;       /* Normalized 0..100% (converted from 0..84 deg OEM E38 at HAL) */
    float pedal_pct;
    float load_grev;
    float fbkc_deg;           /* Verified E39 Feedback Knock Correction */
    float flkc_deg;           /* Verified E41 Fine Learning Knock Correction */
    float iam;
    float oem_maf_gps;
    float maf_v;              /* Raw MAF voltage (0.0V = disconnected; prevents 0.925 g/s fallback!) */
    float v_tgv_l;
    float v_tgv_r;
    float v_rear_o2;
    float v_sec_air;
    uint8_t gear;             /* Verified E59 Calculated Gear: 0=N, 1..6 */
    uint8_t si_drive;         /* Normalized: 0=I, 1=S, 2=S# */
    uint8_t sw_clutch;        /* 1=pressed */
    uint8_t sw_brake;         /* 1=pressed */
    uint8_t sw_neutral;       /* 1=neutral */
    uint8_t sw_defogger;      /* 1=on */
    uint8_t sw_cruise_main;   /* 1=cruise armed */
    uint8_t sw_cruise_set;    /* 1=SET pressed */
    uint8_t sw_cruise_res;    /* 1=RES pressed */
    uint8_t sw_cruise_cancel; /* 1=CANCEL pressed */
    uint8_t knock_sum_cyl[4]; /* OEM crank-synchronized Knock Sum Cyl 1..4 (E165..E168) */
    float vbatt_v;            /* Live battery voltage in V (0xFFFF4130; <5.0V falls back to 14.0V) */
    uint8_t oem_fuel_cut;     /* 1 = complete 4-cylinder OEM DFCO / rev / boost cut active */
    uint8_t raw_sw_clutch;    /* Un-debounced clutch input for 0-tick immediate preload cancel (H2) */
    uint8_t oem_fuel_cut_mask;/* 4-bit OEM-attributed per-cylinder fuel-cut mask (0x0..0xF) */
    uint8_t eff_fuel_cut_mask;/* 4-bit effective live cylinder cut mask including retained latches (H-05/H-06) */
    uint8_t oem_fcut_ack;     /* 1 = OEM fuel-cut arbitrator positively acknowledged 4-cyl cut (H-01) */
} AtlasModInputs;

/* Pre-arbitration resolved virtual/analog sensors (strictly separates freshness from telemetry!) */
typedef struct {
    uint32_t can_active_mask;
    float wb_lambda;
    uint8_t wb_fresh;
    uint8_t wb_from_can;
    float ethanol_pct;
    uint8_t ethanol_from_can;
    float fuel_pressure_kpa;
    uint8_t fp_from_can;
    float oil_pressure_kpa;
    uint8_t oil_from_can;
    float oil_temp_c;
    uint8_t oil_temp_valid;
    uint8_t egt_overtemp_cyl;
    float wheel_kph[4];       /* M-10: stack-local generation-matched FL, FR, RL, RR speeds */
    float steer_angle_deg;    /* M-10: stack-local generation-matched steering angle */
} AtlasModResolvedSensors;

/* Live high-speed telemetry block (linked in provably free RAM 0xFFFF1300..0xFFFF1FBF) */
typedef struct {
    uint32_t magic;
    uint32_t abi_version;
    uint32_t tick_counter;
    uint32_t status_flags;
    uint32_t fault_flags;

    float maf_sd_gps;
    float maf_final_gps;
    float sd_blend_ratio;       /* 0.0=MAF, 1.0=SD */
    float map_kpa;
    float baro_kpa;
    float charge_temp_c;
    float ethanol_pct;          /* 0..100 */
    float rail_pressure_kpa;    /* Normalized absolute kPa */
    float diff_fp_kpa;          /* True differential across injector: P_rail_abs - MAP_abs */
    float fp_comp_mult;         /* sqrt(P_ref / P_diff) IPW multiplier (1.0 when disabled) */
    float oil_pressure_kpa;
    float wideband_lambda;

    float active_rev_cut_rpm;
    float active_rev_resume_rpm;
    float launch_rpm_target;
    float ffs_rpm_target;
    float rolling_rpm_target;

    float timing_delta_deg;
    float fuel_mult;
    float boost_cap_kpa;        /* Effective absolute boost ceiling in kPa */
    float wgdc_cap_pct;
    float dbw_override_pct;
    float dbw_cap_pct;

    uint8_t active_map_slot;    /* 0..3 */
    uint8_t active_mode;        /* AtlasModActiveMode */
    uint8_t cel_blink_state;    /* 0 or 1 (telemetry only; no unverified raw MIL write) */
    uint8_t pin_unlocked;       /* 1 if unlocked */
    uint8_t ri_phase;           /* 0=LOCKED..4=ACTIVE */
    uint8_t ri_omit_active;     /* 1 on omitted cylinder event */
    uint8_t als_cooldown_sec;
    uint8_t rtt_active_mask;

    float tach_override_rpm;
    float accel_rate_kph_s;
    float traction_boost_trim_kpa;
} AtlasModTelemetry;

/* Internal persistent runtime state (linked in provably free RAM 0xFFFF1300..0xFFFF1FBF) */
typedef struct {
    uint32_t fp_low_ticks;
    uint32_t lean_ticks;
    uint32_t meth_ticks;
    uint32_t oil_ticks;
    uint32_t ffs_hold_ticks;
    uint32_t rolling_hold_ticks;
    uint32_t burble_ticks;
    uint32_t autoblip_ticks;
    uint32_t als_active_ticks;      /* Thermal exposure accumulator (decays gradually, never 1-tick reset!) */
    uint32_t als_cooldown_ticks;
    uint32_t cel_blink_ticks;
    uint32_t map_feedback_ticks;
    uint32_t prev_tick_vss_sample;

    float prev_vss_kph;
    float rolling_latched_rpm;
    float ffs_latched_rpm;
    float live_launch_rpm;
    float eth_last_valid_pct;       /* Latched last-good ethanol % to prevent sudden 23% E85->E10 drop */

    uint8_t eth_last_valid_ok;
    uint8_t ffs_armed;              /* Explicit armed state prevents 0-RPM cut */
    uint8_t rolling_armed;          /* Explicit armed state prevents 0-RPM cut */
    uint8_t db_cnt_res;
    uint8_t db_cnt_set;
    uint8_t db_cnt_cancel;
    uint8_t db_cnt_defog;
    uint8_t db_cnt_clutch;

    uint8_t sw_res_settled;
    uint8_t sw_set_settled;
    uint8_t sw_cancel_settled;
    uint8_t sw_defog_settled;
    uint8_t sw_clutch_settled;

    uint8_t prev_cruise_res;
    uint8_t prev_cruise_set;
    uint8_t prev_cruise_cancel;
    uint8_t prev_defogger;
    uint8_t prev_clutch;
    uint8_t prev_rolling_btn;

    uint8_t pin_step;
    uint8_t pin_unlocked;
    uint8_t active_slot;

    /* Rotational Idle state */
    uint8_t ri_phase;
    uint8_t ri_next_cyl;
    uint8_t ri_events_since_omit;
    uint8_t ri_cyl_idx;
    uint32_t ri_qualify_ticks;
    uint32_t ri_active_ticks;
    uint8_t ri_prev_sw;
    uint8_t ri_omit_cyl_idx;        /* 0..3 cylinder index selected for RI single-cylinder omission (H7) */
    uint8_t can_ever_active;        /* Per-sensor AM_CAN_VALID_* history bitmask for source-loss detection (H4) */
    uint8_t eth_source_was_can;     /* Prevents CAN-loss fallback from dropping E85 -> analog E10 (C-03/H4) */
} AtlasModRuntime;

#endif /* ATLASMOD_TYPES_H */
