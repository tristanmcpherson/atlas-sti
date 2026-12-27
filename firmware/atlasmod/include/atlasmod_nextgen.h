#ifndef ATLASMOD_NEXTGEN_H
#define ATLASMOD_NEXTGEN_H

#include "atlasmod_config.h"

#define AM_CAN_MAILBOX_MAGIC   0x43414E4Du /* 'CANM' */
#define AM_BLACKBOX_MAGIC      0x42424F58u /* 'BBOX' */
#define AM_NEXTGEN_ABI         0x00020100u /* v2.1 */

/* Next-Gen Feature Flags (AtlasModNextGenConfig.ng_feature_mask)
 * Default conservative mask enables ONLY AM_NG_CAN_SENSORS | AM_NG_BLACKBOX.
 * Active control loops (CL WOT, Auto-VE, 4W TC, Per-Cyl Knock) default OFF until bench-verified!
 */
#define AM_NG_CAN_SENSORS      (1u << 0) /* Zero-wire CAN Virtual Sensor Bus */
#define AM_NG_CL_WOT_LAMBDA    (1u << 1) /* Closed-Loop WOT Wideband PID */
#define AM_NG_AUTO_VE_LEARN    (1u << 2) /* Opt-In Auto-VE into RTT RAM (requires AM_RTT_AUTOVE_ARMED) */
#define AM_NG_TC_4WHEEL_SPARK  (1u << 3) /* 4-Wheel Ackermann Spark-Retard Traction Control */
#define AM_NG_PER_CYL_KNOCK    (1u << 4) /* OEM Crank-Synced Per-Cylinder Knock Trim (E165..E168) */
#define AM_NG_BLACKBOX         (1u << 5) /* On-ECU Auto-Freeze Flight Recorder */
#define AM_NG_GHOST_HUD        (1u << 6) /* Stealth Factory Cluster & Center-Dash MFD Ghost HUD */
#define AM_NG_P992_PRELOAD     (1u << 7) /* Porsche 992 Cold Air-Pump Dynamic Boost Preload */
#define AM_NG_ID_XTAU_FUEL     (1u << 8) /* ID 2D-Deadtime/SPWA + Ethanol X-Tau Wall-Film Observer */
#define AM_NG_TURBO_TWIN       (1u << 9) /* OPTIONAL: Virtual Turbo Compressor-Map Digital Twin */
#define AM_NG_CYL4_LSPI_SHIELD (1u << 10)/* EJ257 Cylinder #4 Thermal-Soak + LSPI Lugging Shield */

/* CAN Sensor Validity Bitmask (AtlasModCanMailbox.valid_mask) */
#define AM_CAN_VALID_WIDEBAND  (1u << 0)
#define AM_CAN_VALID_ETHANOL   (1u << 1)
#define AM_CAN_VALID_FUEL_P    (1u << 2)
#define AM_CAN_VALID_OIL       (1u << 3)
#define AM_CAN_VALID_EGT       (1u << 4)
#define AM_CAN_VALID_WHEELS    (1u << 5)
#define AM_CAN_VALID_STEER     (1u << 6)

/* Black-Box Freeze Trigger Reasons */
#define AM_BB_TRIG_NONE        0u
#define AM_BB_TRIG_KNOCK       1u
#define AM_BB_TRIG_FP_LOW      2u
#define AM_BB_TRIG_WB_LEAN     3u
#define AM_BB_TRIG_OVERBOOST   4u
#define AM_BB_TRIG_EGT_HIGH    5u
#define AM_BB_TRIG_OIL_LOW     6u
#define AM_BB_TRIG_MAP_FAULT   7u

#define AM_LAMBDA_RPM_BINS     8
#define AM_LAMBDA_MAP_BINS     8
#define AM_BLACKBOX_FRAMES     16 /* 16 frames x 32 B = 512 B (fits cleanly in FREE_RAM!) */
#define AM_AUTOVE_DELAY_TICKS  4  /* ~40 ms exhaust transport delay buffer @ 100 Hz */

/* 1. Zero-Wire CAN Virtual Sensor Bus Mailbox (exact address exported in atlasmod_layout.json) */
typedef struct {
    uint32_t magic;            /* AM_CAN_MAILBOX_MAGIC */
    uint32_t heartbeat_seq;    /* Incremented by bridge on every update */
    uint32_t valid_mask;       /* AM_CAN_VALID_* bits */
    float wideband_lambda;     /* 0.65..1.50 */
    float ethanol_pct;         /* 0..100% */
    float fuel_temp_c;         /* deg C */
    float fuel_pressure_kpa;   /* abs kPa */
    float oil_pressure_kpa;    /* abs kPa */
    float oil_temp_c;          /* deg C */
    float egt_c[4];            /* Cyl 1..4 EGT in deg C */
    float wheel_kph[4];        /* [0]=FL, [1]=FR, [2]=RL, [3]=RR */
    float steer_angle_deg;     /* +right / -left steering wheel angle (deg) */
    float lat_g;               /* lateral acceleration (g) */
    uint8_t bb_clear_cmd;      /* Rising-edge (0->non-zero) unfreezes/rearms black-box once (offset 76) */
    uint8_t tc_mode_override;  /* 0=use SI-Drive, 1..4=explicit TC mode (offset 77) */
    uint8_t hud_cmd_pad;       /* Dedicated pad byte for 2-byte CAN 0xB8 HUD command writes (offset 78, M3 fix!) */
    uint8_t hud_cmd;           /* Edge-triggered Ghost HUD command: 0x80 | [0x40 toggle] | page(0..5 or 0xF=next) */
} AtlasModCanMailbox;

/* 2. Next-Gen Calibration Block (placed in Flash CAL_CAVE after AtlasModConfig) */
typedef struct {
    uint32_t magic;
    uint32_t abi_version;
    uint32_t ng_feature_mask;  /* AM_NG_* bits */
    uint32_t can_timeout_ms;   /* Default 200 ms watchdog */

    /* Closed-Loop WOT Wideband PID & Target Lambda */
    float cl_wot_min_map_kpa;
    float cl_wot_min_rpm;
    float cl_wot_min_ect_c;
    float cl_wot_kp;
    float cl_wot_ki;
    float cl_wot_max_trim;
    float cl_wot_lean_cut_err;
    float lambda_rpm_axis[AM_LAMBDA_RPM_BINS];
    float lambda_map_axis[AM_LAMBDA_MAP_BINS];
    float target_lambda[AM_LAMBDA_RPM_BINS][AM_LAMBDA_MAP_BINS];

    /* Opt-In Auto-VE into RTT RAM */
    float autove_learn_gain;
    float autove_max_delta_pct;
    float autove_min_rpm;
    float autove_max_dtps;
    uint32_t autove_settle_ms;

    /* 4-Wheel Ackermann Spark-Retard Traction Control */
    float tc_wheelbase_m;
    float tc_track_m;
    float tc_steer_ratio;
    float tc_min_vss_kph;
    float tc_min_tps_pct;
    float tc_slip_targets_pct[4];
    float tc_spark_gain_deg;
    float tc_max_spark_retard;
    float tc_boost_gain_kpa;
    float tc_max_boost_pull;

    /* OEM Crank-Synced Per-Cylinder Knock Attribution */
    float cyl_knock_thresh_deg;
    float cyl_knock_step_deg;
    float cyl_knock_max_deg;
    float cyl_knock_decay_deg;
    float cyl_base_trim_deg[4];
    float cyl_egt_limit_c;
    float oil_temp_limit_c;
    float oil_temp_rev_limit;

    /* On-ECU Black-Box Flight Recorder */
    float bb_trigger_fbkc_deg;
    uint32_t bb_sample_div;
    uint32_t bb_post_frames;

    /* Stealth Factory Cluster & Center-Dash MFD Ghost HUD (offsets 492..499) */
    uint8_t hud_default_page;
    uint8_t hud_knock_alert;
    uint8_t hud_cel_can_flash;
    uint8_t hud_gear_page_flash;
    float hud_shift_light_rpm;

    /* Tier-1 Physics Suite Calibration (appended at offset 500..807; all default OFF in ng_feature_mask) */
    /* 1. Porsche 992 Cold Air-Pump Dynamic Boost Preload */
    uint8_t preload_sidrive_mask;      /* 500: bit0=I, bit1=S, bit2=S# (default 0x04 = S# only) */
    uint8_t xtau_replace_oem_tipin;    /* 501: 1=suppress OEM tip-in when AM_NG_ID_XTAU_FUEL active */
    uint16_t preload_max_ms;           /* 502: max overrun air-pump duration (default 1200 ms) */
    float preload_min_rpm;             /* 504: min RPM for air-pump preload (default 3300 RPM) */
    float preload_min_vss_kph;         /* 508: min vehicle speed (default 20 km/h) */
    float preload_arm_map_kpa;         /* 512: boost threshold required to arm preload (145 kPa) */
    float preload_max_pedal_pct;       /* 516: lift-off pedal threshold (default 2.0 %) */
    float preload_dbw_initial_pct;     /* 520: initial open-butterfly air-pump target (default 32.0 %) */
    float preload_wgdc_hold_pct;       /* 524: closed-wastegate WGDC floor during preload (default 68.0 %) */

    /* 2. Injector Dynamics 2D-Deadtime / SPWA + C.F. Aquino Ethanol X-Tau Wall-Film */
    float id_dt_dp_gain_us_per_kpa;    /* 528: differential-pressure deadtime slope @ 14V (0.95 us/kPa) */
    float id_spwa_pw_axis_us[8];       /* 532: ballistic short-pulse axis [250..2000 us] */
    float id_spwa_adder_us[8];         /* 564: non-linear ballistic pulse adder (us) */
    float xtau_x_base;                 /* 596: warm E10 port wall-impact fraction X (0.18) */
    float xtau_x_cold_add;             /* 600: cold coolant wall-impact adder (0.22) */
    float xtau_x_e85_add;              /* 604: E85 wall-impact adder (0.12) */
    float xtau_tau_warm_s;             /* 608: warm E10 puddle boil-off tau (0.085 s) */
    float xtau_tau_cold_mult;          /* 612: cold coolant tau multiplier (3.2x) */
    float xtau_tau_e85_mult;           /* 616: E85 tau multiplier (2.4x) */
    float xtau_max_transient_us;       /* 620: max transient wall-film clamp (4500 us) */

    /* 3. OPTIONAL Virtual Turbocharger Compressor-Map Digital Twin (AM_NG_TURBO_TWIN defaults OFF!) */
    float turbo_w_corr_axis_gps[8];    /* 624: SAE corrected mass flow axis (g/s) */
    float turbo_pr_surge[8];           /* 656: compressor surge pressure-ratio contour */
    float turbo_pr_max_rpm[8];         /* 688: max shaft speed pressure-ratio contour */
    float turbo_max_shaft_rpm;         /* 720: rated 100% turbo shaft speed (135000 RPM) */
    float turbo_surge_margin_pct;      /* 724: safety margin below surge contour (8.0 %) */
    float turbo_inlet_drop_k;          /* 728: intake filter/inlet depression coeff kPa/(g/s)^2 */
    float turbo_ic_drop_k;             /* 732: intercooler pressure drop coeff kPa/(g/s)^2 */

    /* 4. EJ257 Cylinder #4 Thermal-Soak Integrator + Residence-Time LSPI Shield */
    float cyl4_heat_gain;              /* 736: combustion heat-soak accumulation gain */
    float cyl4_cool_gain;              /* 740: waterpump coolant convection rejection gain */
    float cyl4_soak_onset;             /* 744: thermal-soak index where Cyl #4 trim begins */
    float cyl4_soak_max;               /* 748: thermal-soak index for full Cyl #4 trim */
    float cyl4_max_retard_deg;         /* 752: selective Cyl #4 thermal retard (default -2.8 deg) */
    float lspi_rpm_axis[6];            /* 756: low-RPM LSPI protection axis [1600..3600 RPM] */
    float lspi_base_map_cap_kpa[6];    /* 780: E10 4th-gear safe absolute MAP ceiling (kPa) */
    float lspi_e85_bonus_kpa;          /* 804: additional RON LSPI boost headroom on E85 (+35 kPa) */
} AtlasModNextGenConfig;

/* 3. Live Next-Gen State & Telemetry (exact address exported in atlasmod_layout.json) */
typedef struct {
    uint32_t magic;
    uint32_t abi_version;
    uint32_t can_active_mask;
    uint32_t can_age_ticks;
    uint32_t prev_can_seq;

    /* Closed-Loop WOT Wideband & Auto-VE */
    float target_lambda;
    float measured_lambda;
    float lambda_err;
    float cl_wot_integrator;
    float cl_wot_mult;
    uint32_t autove_updates;
    uint32_t autove_steady_ticks;
    uint8_t autove_last_row;
    uint8_t autove_last_col;
    uint8_t cl_wot_active;
    uint8_t autove_active;
    float autove_last_ve_pct;
    float prev_tps_pct;
    float prev_rpm;
    float prev_map_kpa;
    /* Exhaust transport delay FIFO (~40 ms) for accurate Auto-VE cell attribution */
    float delay_rpm[AM_AUTOVE_DELAY_TICKS];
    float delay_map[AM_AUTOVE_DELAY_TICKS];
    uint8_t delay_idx;
    uint8_t prev_bb_clear_cmd;
    uint8_t tc_active;
    uint8_t tc_mode_idx;

    /* 4-Wheel Ackermann Traction Control */
    float wheel_slip_raw_pct;
    float wheel_slip_corr_pct;
    float tc_slip_target_pct;
    float tc_spark_retard_deg;
    float tc_boost_pull_kpa;

    /* OEM Crank-Synced Per-Cylinder Knock Attribution (Cyl 1..4 = idx 0..3) */
    uint32_t cyl_knock_count[4];
    float cyl_flkc_deg[4];
    uint8_t prev_knock_sum[4];
    uint8_t knock_sum_inited;
    uint8_t can_seq_inited;    /* Prevents retained SRAM from looking fresh before first new heartbeat (H-06) */
    uint8_t last_knock_cyl;
    uint8_t egt_overtemp_cyl;
    uint8_t oil_overtemp;
    uint8_t post_cut_lockout_ticks; /* Inhibits CL-WOT & Auto-VE during exhaust transport flush after fuel cut (H6) */
    int16_t cyl4_soak_trim_x100;    /* Selective Cyl #4 thermal-soak trim in 0.01 deg (sizeof stays 168 B!) */
} AtlasModNextGenState;

/* 4. On-ECU Black-Box Flight Recorder (16 frames x 32 B = 512 B + 24 B header = 536 B) */
typedef struct {
    uint32_t tick;
    float rpm;
    float map_kpa;
    float lambda;
    float timing_delta_deg;    /* Honestly labeled: AtlasMod timing delta (deg) */
    float diff_fp_kpa;
    float fbkc_deg;
    uint16_t faults_lo;
    uint8_t active_mode;
    uint8_t slip_pct_x2;
} AtlasModBlackBoxFrame;

typedef struct {
    uint32_t magic;
    uint32_t frozen;
    uint32_t trigger_reason;
    uint32_t trigger_tick;
    uint32_t write_idx;
    uint32_t post_remaining;
    AtlasModBlackBoxFrame frames[AM_BLACKBOX_FRAMES];
} AtlasModBlackBox;

/* Next-Gen API (split into Pre-Core Sensor Ingest, Control, and Post-Arbitration BlackBox!) */
void am_nextgen_defaults(AtlasModNextGenConfig *ng_cfg);
void am_nextgen_init(AtlasModNextGenState *ng, AtlasModBlackBox *bb);

/* Stage 1 (BEFORE Core & Safety Arbitration): Validate CAN heartbeat & populate resolved sensors */
void am_nextgen_ingest_can(const AtlasModConfig *cfg,
                           const AtlasModNextGenConfig *ng_cfg,
                           const AtlasModCanMailbox *can_mb,
                           AtlasModNextGenState *ng,
                           AtlasModResolvedSensors *sens);

/* Stage 2 (AFTER Core/MapSwitch/Motorsport, BEFORE Final Safety Arbitration): CL WOT, Auto-VE, 4W TC, Cyl Knock */
void am_nextgen_control(const AtlasModConfig *cfg,
                        const AtlasModNextGenConfig *ng_cfg,
                        const AtlasModInputs *in,
                        const AtlasModCanMailbox *can_mb,
                        const AtlasModResolvedSensors *sens,
                        AtlasModTelemetry *tel,
                        AtlasModRttRam *rtt,
                        AtlasModNextGenState *ng);

/* Stage 3 (AFTER Final Safety Arbitration): Record fixed-cadence Black-Box telemetry */
void am_nextgen_blackbox(const AtlasModNextGenConfig *ng_cfg,
                         const AtlasModInputs *in,
                         const AtlasModCanMailbox *can_mb,
                         const AtlasModTelemetry *tel,
                         AtlasModNextGenState *ng,
                         AtlasModBlackBox *bb);

/* Convenience full tick (for unit tests calling unified pipeline) */
void am_tick_full(const AtlasModConfig *cfg,
                  const AtlasModNextGenConfig *ng_cfg,
                  const AtlasModInputs *in,
                  const AtlasModCanMailbox *can_mb,
                  AtlasModRuntime *rt,
                  AtlasModTelemetry *tel,
                  AtlasModRttRam *rtt,
                  AtlasModNextGenState *ng,
                  AtlasModBlackBox *bb);

float am_eval_cyl_timing(const AtlasModNextGenConfig *ng_cfg,
                         const AtlasModNextGenState *ng,
                         int cyl_idx_0_3,
                         float oem_cyl_deg);

#endif /* ATLASMOD_NEXTGEN_H */
