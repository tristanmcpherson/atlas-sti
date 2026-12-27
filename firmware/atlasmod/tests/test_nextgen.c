#include <stdio.h>
#include <math.h>
#include <string.h>
#include "atlasmod_engine.h"
#include "atlasmod_nextgen.h"
#include "atlasmod_physics.h"
#include "atlasmod_hud.h"

static int g_pass = 0;
static int g_fail = 0;

#define CHECK(cond, msg) do { \
    if (cond) { g_pass++; } \
    else { g_fail++; printf("FAIL [%s:%d]: %s\n", __FILE__, __LINE__, msg); } \
} while (0)

static AtlasModInputs wot_inputs(void) {
    AtlasModInputs in;
    memset(&in, 0, sizeof(in));
    in.rpm = 5000.0f;
    in.map_kpa = 240.0f;
    in.baro_kpa = 101.325f;
    in.iat_c = 28.0f;
    in.ect_c = 85.0f;
    in.vss_kph = 110.0f;
    in.throttle_pct = 100.0f;
    in.pedal_pct = 100.0f;
    in.load_grev = 2.8f;
    in.iam = 1.0f;
    in.v_tgv_l = 0.90f;
    in.v_tgv_r = 3.60f;
    in.gear = 3u;
    in.si_drive = 1u;
    return in;
}

static void test_c6_autove_dead_wideband_and_disarm(void) {
    AtlasModConfig cfg;
    AtlasModNextGenConfig ng_cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModNextGenState ng;
    AtlasModBlackBox bb;
    AtlasModCanMailbox can_mb;
    AtlasModInputs in = wot_inputs();
    float ve_before, ve_after, ve_after_timeout;
    uint32_t updates_before_timeout;
    int i;

    am_config_defaults(&cfg);
    am_nextgen_defaults(&ng_cfg);
    CHECK((ng_cfg.ng_feature_mask & (AM_NG_CL_WOT_LAMBDA | AM_NG_AUTO_VE_LEARN |
                                     AM_NG_TC_4WHEEL_SPARK | AM_NG_PER_CYL_KNOCK)) == 0u,
          "Conservative NextGen defaults disable CL WOT, Auto-VE, 4W TC, and Per-Cyl Knock");

    /* Explicitly enable CL WOT + Auto-VE and operator-arm RTT */
    ng_cfg.ng_feature_mask |= (AM_NG_CL_WOT_LAMBDA | AM_NG_AUTO_VE_LEARN);
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    memset(&can_mb, 0, sizeof(can_mb));
    can_mb.magic = AM_CAN_MAILBOX_MAGIC;
    can_mb.valid_mask = AM_CAN_VALID_WIDEBAND;
    can_mb.wideband_lambda = 0.84f; /* +0.06 lean vs 0.78 target */

    /* Prime H-06 initial heartbeat snapshot (retained SRAM before first new increment is NOT fresh!) */
    can_mb.heartbeat_seq = 1u;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    CHECK(ng.can_active_mask == 0u,
          "H-06 FIXED: Pre-existing retained mailbox seq is NOT treated as fresh until new increment");

    /* Without AM_RTT_AUTOVE_ARMED, Auto-VE MUST NOT learn or flip AM_RTT_VE_ENABLE! */
    for (i = 0; i < 25; ++i) {
        can_mb.heartbeat_seq++;
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    }
    CHECK(ng.autove_updates == 0u && (rtt.active_mask & AM_RTT_VE_ENABLE) == 0u,
          "C6 FIXED: Auto-VE refuses to learn or assert AM_RTT_VE_ENABLE when disarmed");

    /* Now operator explicitly arms VE + Auto-VE via transactional commit */
    am_rtt_commit(&rtt, rtt.revision_counter,
                  AM_RTT_VE_ENABLE | AM_RTT_AUTOVE_ARMED, am_rtt_compute_crc32(&rtt));
    ve_before = rtt.ve_table_pct[10][10];
    for (i = 0; i < 20; ++i) {
        can_mb.heartbeat_seq++;
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    }
    ve_after = rtt.ve_table_pct[10][10];
    CHECK(ng.cl_wot_active == 1u && ng.autove_updates >= 1u && ve_after > ve_before,
          "Armed Auto-VE learns cleanly from fresh CAN wideband");

    /* Freeze CAN heartbeat for 45 ticks (>200ms) -> BOTH CL WOT and Auto-VE MUST HALT (zero stale fallback!) */
    updates_before_timeout = ng.autove_updates;
    ve_after_timeout = rtt.ve_table_pct[10][10];
    for (i = 0; i < 45; ++i) {
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    }
    CHECK(ng.can_active_mask == 0u &&
          ng.cl_wot_active == 0u &&
          fabsf(ng.cl_wot_mult - 1.0f) < 0.001f &&
          ng.autove_updates <= updates_before_timeout + 1u &&
          tel.wideband_lambda == 0.0f,
          "C6 FIXED: Dead CAN wideband halts CL WOT (1.000x) & Auto-VE with ZERO stale analog fallback");

    /* Operator disarm MUST stay disarmed even when fresh CAN wideband resumes! */
    am_rtt_disarm(&rtt);
    updates_before_timeout = ng.autove_updates;
    ve_after_timeout = rtt.ve_table_pct[10][10];
    for (i = 0; i < 25; ++i) {
        can_mb.heartbeat_seq++;
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    }
    CHECK(rtt.active_mask == 0u && ng.autove_updates == updates_before_timeout &&
          rtt.ve_table_pct[10][10] == ve_after_timeout,
          "C6 FIXED: Auto-VE never overrides persistent operator disarm");
}

static void test_h7_can_oil_pressure_pre_arbitration(void) {
    AtlasModConfig cfg;
    AtlasModNextGenConfig ng_cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModNextGenState ng;
    AtlasModBlackBox bb;
    AtlasModCanMailbox can_mb;
    AtlasModInputs in = wot_inputs();
    int i;

    am_config_defaults(&cfg);
    am_nextgen_defaults(&ng_cfg);
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    memset(&can_mb, 0, sizeof(can_mb));
    can_mb.magic = AM_CAN_MAILBOX_MAGIC;
    can_mb.valid_mask = AM_CAN_VALID_OIL;
    can_mb.oil_pressure_kpa = 0.0f;
    can_mb.oil_temp_c = 140.0f;

    /* 30 ticks of valid CAN 0 kPa oil pressure @ 140 C + CAN E85 -> MUST raise BOTH faults,
     * fuel cut, WGDC=0%, AND blinking CEL! */
    can_mb.valid_mask = AM_CAN_VALID_OIL | AM_CAN_VALID_ETHANOL;
    can_mb.ethanol_pct = 85.0f;
    {
        int saw_blink_high = 0;
        for (i = 0; i < 31; ++i) {
            can_mb.heartbeat_seq++;
            am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
            if (tel.cel_blink_state == 1u) saw_blink_high = 1;
        }
        CHECK((tel.fault_flags & AM_FAULT_OIL_PRESSURE) != 0u &&
              (tel.fault_flags & AM_FAULT_OIL_OVERTEMP) != 0u &&
              (tel.status_flags & AM_STAT_CEL_BLINK_REQ) != 0u &&
              saw_blink_high == 1 &&
              tel.wgdc_cap_pct == 0.0f &&
              tel.active_mode == AM_MODE_FAILSAFE_CUT,
              "H7 FIXED: CAN 0 kPa oil pressure @ 140 C triggers low-oil fault, failsafe cut, and blinking CEL");
    }

    /* C-03: Freeze CAN heartbeat until timeout (>200ms) -> MUST keep oil fault, WGDC=0%, AND latched E85! */
    for (i = 0; i < 25; ++i) {
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    }
    CHECK((tel.fault_flags & AM_FAULT_CAN_TIMEOUT) != 0u &&
          (tel.fault_flags & AM_FAULT_OIL_PRESSURE) != 0u &&
          tel.wgdc_cap_pct == 0.0f &&
          tel.ethanol_pct >= 80.0f,
          "C-03 FIXED: CAN timeout preserves active oil protection, WGDC=0%, and latched E85 fuel");
}

static void test_m1_4wheel_tc_plausibility_and_ackermann(void) {
    AtlasModConfig cfg;
    AtlasModNextGenConfig ng_cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModNextGenState ng;
    AtlasModBlackBox bb;
    AtlasModCanMailbox can_mb;
    AtlasModInputs in = wot_inputs();

    am_config_defaults(&cfg);
    am_nextgen_defaults(&ng_cfg);
    ng_cfg.ng_feature_mask |= AM_NG_TC_4WHEEL_SPARK;
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    memset(&can_mb, 0, sizeof(can_mb));
    can_mb.magic = AM_CAN_MAILBOX_MAGIC;
    can_mb.valid_mask = AM_CAN_VALID_WHEELS | AM_CAN_VALID_STEER;
    /* Prime H-06 baseline tick before fresh heartbeats */
    can_mb.heartbeat_seq = 0u;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);

    /* M1: Broken wheel sensor [80, 80, 80, 6] vs OEM VSS 80 kph -> MUST REJECT (0 deg pull!) */
    can_mb.heartbeat_seq = 1u;
    can_mb.steer_angle_deg = 0.0f;
    can_mb.wheel_kph[0] = 80.0f; can_mb.wheel_kph[1] = 80.0f;
    can_mb.wheel_kph[2] = 80.0f; can_mb.wheel_kph[3] = 6.0f;
    in.vss_kph = 80.0f;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    CHECK(ng.tc_active == 0u && ng.tc_spark_retard_deg == 0.0f && ng.tc_boost_pull_kpa == 0.0f,
          "M1 FIXED: Single dropped wheel sensor [80,80,80,6] rejected by VSS plausibility check");

    /* Real Ackermann cornering -> 0 intervention */
    can_mb.heartbeat_seq = 2u;
    can_mb.steer_angle_deg = 120.0f;
    can_mb.wheel_kph[0] = 60.0f; can_mb.wheel_kph[1] = 65.0f;
    can_mb.wheel_kph[2] = 60.0f; can_mb.wheel_kph[3] = 64.5f;
    in.vss_kph = 62.0f;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    CHECK(ng.tc_active == 0u, "Ackermann cornering compensation prevents false TC");

    /* Real wheelspin [80, 80, 91.2, 91.2] -> progressive spark retard + boost pull */
    can_mb.heartbeat_seq = 3u;
    can_mb.steer_angle_deg = 0.0f;
    can_mb.wheel_kph[0] = 80.0f; can_mb.wheel_kph[1] = 80.0f;
    can_mb.wheel_kph[2] = 91.2f; can_mb.wheel_kph[3] = 91.2f;
    in.vss_kph = 80.0f;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    CHECK(ng.tc_active == 1u && ng.tc_spark_retard_deg <= -13.0f && ng.tc_boost_pull_kpa > 15.0f,
          "Valid 4-wheel slip applies progressive spark retard & boost pull");
}

static void test_h6_oem_per_cyl_knock_and_m4_blackbox(void) {
    AtlasModConfig cfg;
    AtlasModNextGenConfig ng_cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModNextGenState ng;
    AtlasModBlackBox bb;
    AtlasModCanMailbox can_mb;
    AtlasModInputs in = wot_inputs();
    int i;

    am_config_defaults(&cfg);
    am_nextgen_defaults(&ng_cfg);
    ng_cfg.ng_feature_mask |= AM_NG_PER_CYL_KNOCK;
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    memset(&can_mb, 0, sizeof(can_mb));
    can_mb.magic = AM_CAN_MAILBOX_MAGIC;

    /* Baseline OEM Knock Sum Cylinder 1..4 = [0, 0, 0, 0] for arbitrary tick counts */
    for (i = 0; i < 17; ++i) {
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    }

    /* H6: Genuine OEM Knock Sum Cylinder 4 increments 0 -> 1 (independent of MAF tick phase!) */
    in.knock_sum_cyl[3] = 1u;
    in.fbkc_deg = -3.5f;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    CHECK(ng.last_knock_cyl == 4u && ng.cyl_knock_count[3] == 1u &&
          ng.cyl_knock_count[0] == 0u && ng.cyl_knock_count[1] == 0u && ng.cyl_knock_count[2] == 0u,
          "H6 FIXED: Per-cylinder knock uses genuine OEM Knock Sum Cyl 1..4 (tick-phase independent)");
    CHECK(fabsf(am_eval_cyl_timing(&ng_cfg, &ng, 3, 0.0f) - (-1.4f)) < 0.05f &&
          fabsf(am_eval_cyl_timing(&ng_cfg, &ng, 0, 0.0f) - 0.0f) < 0.01f,
          "Only Cylinder #4 retarded by -1.4 deg");

    /* Run enough fixed-cadence ticks for Black-Box to freeze */
    for (i = 0; i < 60; ++i) {
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    }
    CHECK(bb.frozen == 1u && bb.trigger_reason == AM_BB_TRIG_KNOCK,
          "Black-Box auto-froze on knock trigger at fixed sample cadence");

    /* M4: Edge-consumed bb_clear_cmd: holding bb_clear_cmd=1 unfreezes ONCE, then allows re-freeze! */
    can_mb.bb_clear_cmd = 1u;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    CHECK(bb.frozen == 0u, "M4 FIXED: Rising edge of bb_clear_cmd unfreezes black-box once");
    for (i = 0; i < 60; ++i) {
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    }
    CHECK(bb.frozen == 1u, "M4 FIXED: Stale bb_clear_cmd=1 does NOT repeatedly undo re-freezing");
}

static void test_ghost_hud_pages_parity_and_vdc_safety_gate(void) {
    AtlasModConfig cfg;
    AtlasModNextGenConfig ng_cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModNextGenState ng;
    AtlasModBlackBox bb;
    AtlasModHudState hud;
    AtlasModCanMailbox can_mb;
    AtlasModInputs in = wot_inputs();
    uint8_t f140[8] = { 0x10, 0x03, 0x92, 0x49, 0x20, 0x00, 0x00, 0x00 };
    uint8_t f144[8] = { 0x00, 0x00, 0x40, 0x10, 0x00, 0x00, 0x10, 0x05 }; /* OEM MIL bit 4 set! */
    uint8_t f360[8] = { 0x11, 0x22, 0x33, 0x44, 0x5A, 0x66, 0x77, 0x88 };
    uint8_t f361[8] = { 0x23, 0x00, 0x00, 220u, 0x04, 0x00, 0x00, 0x00 }; /* gear=3, baro=760 mmHg */
    float mfd_psi;
    int i;

    am_config_defaults(&cfg);
    am_nextgen_defaults(&ng_cfg);
    CHECK((ng_cfg.ng_feature_mask & AM_NG_GHOST_HUD) == 0u,
          "Ghost HUD defaults OFF in conservative NextGen feature mask");
    CHECK(sizeof(AtlasModCanMailbox) == 80u && sizeof(AtlasModHudState) == 32u,
          "AtlasModCanMailbox (80 B) and AtlasModHudState (32 B) sizes exact");

    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    am_hud_init(&ng_cfg, &hud);
    memset(&can_mb, 0, sizeof(can_mb));
    can_mb.magic = AM_CAN_MAILBOX_MAGIC;

    /* 1. Disabled by default: all 4 CAN frames stay 100% unmodified */
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    am_hud_tick(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &hud);
    am_hud_apply_360(f360, &hud);
    CHECK(f360[4] == 0x5Au, "Disabled Ghost HUD leaves 0x360[4] untouched");

    /* 2. Enable Ghost HUD, park stationary (VSS=0, Pedal=0, Neutral=1), E54 fuel, quick defogger tap (200 ms = 20 ticks) */
    ng_cfg.ng_feature_mask |= AM_NG_GHOST_HUD;
    in.vss_kph = 0.0f;
    in.pedal_pct = 0.0f;
    in.throttle_pct = 0.0f;
    in.rpm = 800.0f;
    in.sw_neutral = 1u;
    in.v_tgv_l = 0.50f + 0.54f * 4.00f; /* E54 -> 2.66 V */
    in.fbkc_deg = 0.0f;
    in.flkc_deg = 0.0f;

    /* Settle baseline */
    for (i = 0; i < 4; ++i) {
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
        am_hud_tick(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &hud);
    }
    /* Defogger ON for 20 ticks (200 ms), then OFF -> cycles Page 0 -> Page 1 (Ethanol %) */
    in.sw_defogger = 1u;
    for (i = 0; i < 20; ++i) {
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
        am_hud_tick(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &hud);
    }
    in.sw_defogger = 0u;
    for (i = 0; i < 4; ++i) {
        am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
        am_hud_tick(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &hud);
    }
    CHECK(hud.active_page == AM_HUD_PAGE_ETHANOL, "200 ms defogger tap cycled to Page 1 (Ethanol %)");

    am_hud_apply_360(f360, &hud);
    mfd_psi = (15.0f * (float)f360[4] - (100.0f + 3.0f * (float)f361[3])) / 51.71493f;
    CHECK(fabsf(mfd_psi - 5.4f) <= 0.30f, "Page 1 MFD encodes E54 as +5.4 psi");

    am_hud_apply_140(f140, &hud, 1);
    CHECK(((uint16_t)f140[2] | (((uint16_t)f140[3] & 0x3Fu) << 8)) == 5400u &&
          (f140[3] & 0xC0u) == 0x40u && am_can_has_odd_parity(f140),
          "Stationary Page 1 sweeps Tach to 5400 RPM, preserves 0x140[3] upper bits, and maintains 64-bit odd parity");

    /* Moving safety gate: is_stationary_safe == 0 MUST leave 0x140 RPM untouched! */
    f140[2] = 0x10u; f140[3] = 0x48u;
    am_can_set_odd_parity(f140, 7u, 0x80u);
    am_hud_apply_140(f140, &hud, 0);
    CHECK(f140[2] == 0x10u && f140[3] == 0x48u && am_can_has_odd_parity(f140),
          "VDC/DCCD moving lockout prevents 0x140 RPM override when non-stationary");

    /* Gear digit flash + Shift light @ 6600 RPM + 64-bit odd parity on 0x361 */
    in.vss_kph = 95.0f;
    in.rpm = 6700.0f;
    in.pedal_pct = 100.0f;
    in.sw_neutral = 0u;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    am_hud_tick(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &hud);
    am_hud_apply_361(f361, &hud);
    CHECK((f361[0] & 0x07u) == 1u && am_can_has_odd_parity(f361),
          "0x361[0] flashes Page 1 digit while preserving 64-bit odd parity");

    /* Genuine OEM DTC MIL (f144[6] bit 4 == 1) MUST NEVER be cleared even during HUD blink-OFF (H2 fix!) */
    in.fbkc_deg = -3.0f;
    am_tick_full(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb);
    am_hud_tick(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &hud);
    am_can_set_odd_parity(f144, 1u, 0x01u);
    am_hud_apply_144(f144, &hud);
    CHECK((f144[6] & 0x10u) != 0u && am_can_has_odd_parity(f144),
          "H2 FIXED: OEM warning bit 4 remains dominant (never cleared during HUD blink-off)");
}

static void test_h4_coherent_can_snapshot_and_physics_suite(void) {
    AtlasModConfig cfg;
    AtlasModNextGenConfig ng_cfg;
    AtlasModRuntime rt;
    AtlasModTelemetry tel;
    AtlasModRttRam rtt;
    AtlasModNextGenState ng;
    AtlasModBlackBox bb;
    AtlasModPhysicsState phys;
    AtlasModCanMailbox can_mb;
    AtlasModInputs in = wot_inputs();
    float ipw_base, ipw_spwa_14v, ipw_spwa_11v, ipw_warm_tipin, ipw_cold_e85_tipin, ipw_liftoff;
    float cap_turbo_off, cap_turbo_alt, cap_turbo_surge;
    float cap_lspi_e10, cap_lspi_e85, soak_hot, soak_after_preload;
    int i;

    am_config_defaults(&cfg);
    am_nextgen_defaults(&ng_cfg);

    /* 0. Exact struct sizes & conservative OFF defaults (especially OPTIONAL AM_NG_TURBO_TWIN!) */
    CHECK(sizeof(AtlasModNextGenConfig) == 808u &&
          sizeof(AtlasModNextGenState) == 168u &&
          sizeof(AtlasModPhysicsState) == 120u,
          "Exact ABI struct sizes: NextGenConfig=808 B, NextGenState=168 B, PhysicsState=120 B");
    CHECK((ng_cfg.ng_feature_mask & (AM_NG_P992_PRELOAD | AM_NG_ID_XTAU_FUEL |
                                     AM_NG_TURBO_TWIN | AM_NG_CYL4_LSPI_SHIELD)) == 0u,
          "All 4 Tier-1 Physics upgrades (including optional Turbo Twin) default OFF");

    /* 1. Astra H4: Mid-generation CAN mailbox float writes WITHOUT heartbeat_seq++ MUST NOT leak! */
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    am_phys_init(&phys);
    memset(&can_mb, 0, sizeof(can_mb));
    can_mb.magic = AM_CAN_MAILBOX_MAGIC;
    can_mb.valid_mask = AM_CAN_VALID_ETHANOL | AM_CAN_VALID_WIDEBAND;
    can_mb.ethanol_pct = 20.0f;
    can_mb.wideband_lambda = 0.85f;
    can_mb.heartbeat_seq = 1u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys); /* H-06 baseline */
    can_mb.heartbeat_seq = 2u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys); /* Latch seq 2 */
    CHECK(fabsf(tel.ethanol_pct - 20.0f) < 0.05f && fabsf(tel.wideband_lambda - 0.85f) < 0.005f,
          "H4: Generation seq=2 latched cleanly (E20, lambda 0.85)");

    /* Mutate mailbox floats mid-transfer WITHOUT incrementing heartbeat_seq! */
    can_mb.ethanol_pct = 85.0f;
    can_mb.wideband_lambda = 1.15f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(fabsf(tel.ethanol_pct - 20.0f) < 0.05f && fabsf(tel.wideband_lambda - 0.85f) < 0.005f,
          "H4 FIXED: Uncommitted mid-generation mailbox float writes ignored until heartbeat_seq increments");

    /* Now commit generation seq=3 -> atomically takes effect! */
    can_mb.heartbeat_seq = 3u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(fabsf(tel.ethanol_pct - 85.0f) < 0.05f && fabsf(tel.wideband_lambda - 1.15f) < 0.005f,
          "H4 FIXED: Incrementing heartbeat_seq atomically latches new generation (E85, lambda 1.15)");

    /* H3 Writer Seqlock: odd can_write_seq defers latching mid-packet without burning heartbeat_seq! */
    phys.can_write_seq = 1u; /* writer in progress */
    can_mb.ethanol_pct = 30.0f;
    can_mb.heartbeat_seq = 4u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(fabsf(tel.ethanol_pct - 85.0f) < 0.05f,
          "H3 FIXED: Odd can_write_seq defers latching while CAN 0xB8 writer is mid-packet");
    phys.can_write_seq = 2u; /* writer complete */
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(fabsf(tel.ethanol_pct - 30.0f) < 0.05f,
          "H3 FIXED: Completing can_write_seq (even) latches pending seq=4 without losing update");

    /* H-04 + M-07: Stopped 0.0 km/h wheel speeds MUST remain valid CAN sensors (0x20, NO AM_FAULT_CAN_TIMEOUT)! */
    can_mb.valid_mask = AM_CAN_VALID_WHEELS | AM_CAN_VALID_ETHANOL | AM_CAN_VALID_WIDEBAND;
    can_mb.ethanol_pct = 85.0f;
    can_mb.wideband_lambda = 0.85f;
    can_mb.wheel_kph[0] = 15.0f; can_mb.wheel_kph[1] = 15.0f;
    can_mb.wheel_kph[2] = 15.0f; can_mb.wheel_kph[3] = 15.0f;
    can_mb.heartbeat_seq++;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    can_mb.wheel_kph[0] = 0.0f; can_mb.wheel_kph[1] = 0.0f;
    can_mb.wheel_kph[2] = 0.0f; can_mb.wheel_kph[3] = 0.0f;
    can_mb.heartbeat_seq++;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK((ng.can_active_mask & AM_CAN_VALID_WHEELS) != 0u &&
          (tel.fault_flags & AM_FAULT_CAN_TIMEOUT) == 0u,
          "M-07 FIXED: Stopped 0.0 km/h CAN wheel speeds stay valid without false AM_FAULT_CAN_TIMEOUT");
    /* H-04 Per-Sensor CAN Source Loss across Ethanol, Wideband, and Oil Pressure (blocking analog takeover!) */
    cfg.in_oil_pressure = AM_IN_SEC_AIR; /* Configure analog oil at 500 kPa (2.50 V) to prove CAN loss blocks takeover! */
    in.v_sec_air = 2.50f;
    can_mb.valid_mask = AM_CAN_VALID_ETHANOL | AM_CAN_VALID_OIL | AM_CAN_VALID_WIDEBAND;
    can_mb.ethanol_pct = 85.0f;
    can_mb.oil_pressure_kpa = 70.0f; /* Low CAN oil pressure -> establish active low-oil protection cut! */
    can_mb.oil_temp_c = 95.0f;
    can_mb.wideband_lambda = 0.80f;
    for (i = 0; i < 20; ++i) {
        can_mb.heartbeat_seq++;
        am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    CHECK((tel.fault_flags & AM_FAULT_OIL_PRESSURE) != 0u && tel.active_mode == AM_MODE_FAILSAFE_CUT,
          "Established active CAN low-oil-pressure failsafe cut");
    /* Drop CAN Ethanol + CAN Oil while CAN Wideband stays valid -> MUST keep latched E85, keep OIL fault/cut, & set CAN_TIMEOUT! */
    can_mb.valid_mask = AM_CAN_VALID_WIDEBAND;
    can_mb.heartbeat_seq++;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.ethanol_pct >= 84.0f &&
          (tel.fault_flags & AM_FAULT_ETHANOL_SENSOR) != 0u &&
          (tel.fault_flags & AM_FAULT_OIL_PRESSURE) != 0u &&
          (tel.fault_flags & AM_FAULT_CAN_TIMEOUT) != 0u &&
          tel.active_mode == AM_MODE_FAILSAFE_CUT,
          "H-04 FIXED: Partial CAN Ethanol/Oil loss blocks analog oil takeover, preserves low-oil fuel cut & latched E85");
    cfg.in_oil_pressure = AM_IN_NONE;

    /* 2. Feature 1 (AM_NG_P992_PRELOAD): Hard fuel-cut-coupled cold air-pump + instant cancel */
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    am_phys_init(&phys);
    ng_cfg.ng_feature_mask = AM_NG_P992_PRELOAD | AM_NG_CYL4_LSPI_SHIELD;
    in = wot_inputs();
    in.si_drive = 2u; /* Sport Sharp (S#) */
    in.rpm = 4800.0f;
    in.map_kpa = 210.0f;
    in.pedal_pct = 85.0f;
    for (i = 0; i < 400; ++i) { /* Build Cyl #4 thermal soak & arm preload */
        am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    soak_hot = phys.cyl4_soak_idx;
    CHECK(phys.preload_armed == 1u && soak_hot > ng_cfg.cyl4_soak_onset &&
          am_eval_cyl_timing(&ng_cfg, &ng, 3, 15.0f) < 14.0f &&
          fabsf(am_eval_cyl_timing(&ng_cfg, &ng, 0, 15.0f) - 15.0f) < 1e-4f,
          "Sustained WOT arms P992 preload and selectively trims ONLY Cylinder #4 timing");

    /* Lift off throttle in S# -> 2-Phase Reader-Safe Handshake (H1: Tick 1 CUT_LEAD -> Tick 2 OPEN_DBW)! */
    in.pedal_pct = 0.0f;
    in.throttle_pct = 5.0f;
    in.map_kpa = 95.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(phys.preload_active == 1u &&
          phys.preload_phase == AM_PRELOAD_CUT_LEAD &&
          tel.dbw_override_pct == 0.0f &&
          (tel.status_flags & (AM_STAT_FUEL_CUT_REQ | AM_STAT_PRELOAD_ACTIVE)) ==
              (AM_STAT_FUEL_CUT_REQ | AM_STAT_PRELOAD_ACTIVE),
          "H1 FIXED: P992 Tick 1 (CUT_LEAD) establishes hard fuel cut 1 full tick BEFORE opening DBW");

    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(phys.preload_active == 1u &&
          phys.preload_phase == AM_PRELOAD_OPEN_DBW &&
          (tel.status_flags & (AM_STAT_FUEL_CUT_REQ | AM_STAT_PRELOAD_ACTIVE)) ==
              (AM_STAT_FUEL_CUT_REQ | AM_STAT_PRELOAD_ACTIVE) &&
          tel.dbw_override_pct > 20.0f &&
          am_phys_eval_ipw(&cfg, &ng_cfg, &in, &tel, &rtt, &phys, 4500.0f, 0.0f, 131072.0f) == 0.0f &&
          am_phys_eval_tipin(&cfg, &ng_cfg, &tel, 2.5f) == 0.0f &&
          am_phys_eval_wgdc(&cfg, &ng_cfg, &in, &tel, &rtt, 10.0f, 0) >= 67.9f,
          "P992 Preload Tick 2 (OPEN_DBW) opens DBW butterfly & holds WGDC ONLY under active hard fuel cut");

    for (i = 0; i < 40; ++i) {
        am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    soak_after_preload = phys.cyl4_soak_idx;
    CHECK(soak_after_preload < soak_hot - 8.0f,
          "P992 cold air-pump actively scrubs Cylinder #4 thermal soak during overrun");

    /* 1-tick driver pedal touch (3.0%) zeroes DBW in 0 ticks while holding 1-tick fuel-cut drain (H1)! */
    in.pedal_pct = 3.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(phys.preload_active == 0u && tel.dbw_override_pct == 0.0f &&
          (tel.status_flags & AM_STAT_FUEL_CUT_REQ) != 0u,
          "H1 FIXED: 3% pedal touch zeroes open DBW in 0 ticks while holding 1-tick fuel-cut drain");
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK((tel.status_flags & AM_STAT_FUEL_CUT_REQ) == 0u,
          "H1 FIXED: Normal fueling resumes immediately after 1-tick post-DBW drain");

    /* H-01 + H-02: Unacknowledged CUT_LEAD stays at 0% DBW, warning fault holds 1-tick drain, & Baro=0 rejected! */
    /* Re-enter OPEN_DBW and test raw_sw_clutch 0-tick cancel + Baro=0 rejection */
    in.pedal_pct = 85.0f; in.map_kpa = 210.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    phys.fcut_visited_mask = 0xEEu; /* Suppress host auto-ack to test unacknowledged OEM arbitration! */
    in.pedal_pct = 0.0f; in.map_kpa = 95.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    phys.fcut_visited_mask = 0xEEu;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.dbw_override_pct == 0.0f && phys.preload_phase == AM_PRELOAD_CUT_LEAD,
          "H-01 FIXED: Preload refuses to advance CUT_LEAD -> OPEN_DBW without OEM fuel-cut acknowledgment");
    phys.fcut_visited_mask = 0u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.dbw_override_pct > 20.0f, "Re-entered OPEN_DBW after OEM fuel-cut acknowledgment");
    /* Inject warning-level knock (FBKC = -3.0 deg -> AM_FAULT_KNOCK_WARN) during OPEN_DBW: MUST hold 1-tick cut drain! */
    in.fbkc_deg = -3.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.dbw_override_pct == 0.0f && (tel.status_flags & AM_STAT_FUEL_CUT_REQ) != 0u,
          "H-01 FIXED: Warning-level knock exit from OPEN_DBW zeroes DBW and guarantees 1-tick fuel-cut drain");
    in.fbkc_deg = 0.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);

    /* H-01B: Simultaneous ALS activation on preload cancellation drain tick MUST still keep DBW == 0.0%! */
    cfg.feature_mask |= AM_FEAT_ANTI_LAG;
    cfg.switch_debounce_ms = 0u;
    in.pedal_pct = 85.0f; in.map_kpa = 210.0f; in.sw_defogger = 0u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    in.pedal_pct = 0.0f; in.map_kpa = 95.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.dbw_override_pct > 20.0f, "Entered OPEN_DBW before ALS takeover test");
    in.sw_defogger = 1u; /* ALS turns ON during open preload -> triggers preload exit drain! */
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.dbw_override_pct == 0.0f && phys.preload_drain_active == 1u &&
          (tel.status_flags & AM_STAT_FUEL_CUT_REQ) != 0u,
          "H-01B FIXED: Preload exit drain universally overrides simultaneous ALS 22% DBW override");
    in.sw_defogger = 0u;
    cfg.feature_mask &= ~AM_FEAT_ANTI_LAG;
    cfg.switch_debounce_ms = 20u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    /* Re-enter OPEN_DBW and test raw_sw_clutch 0-tick cancel + Baro=0 rejection */
    in.pedal_pct = 85.0f; in.map_kpa = 210.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    in.pedal_pct = 0.0f; in.map_kpa = 95.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.dbw_override_pct > 20.0f, "Re-entered OPEN_DBW before raw clutch test");
    in.raw_sw_clutch = 1u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.dbw_override_pct == 0.0f, "H2 FIXED: Un-debounced raw_sw_clutch cancels P992 open DBW in 0 ticks");
    in.raw_sw_clutch = 0u;

    /* H-06 + H-07 + L-01: Enable AM_NG_CAN_SENSORS so CAN wideband is genuinely active, verify stale cut-era
     * sample is rejected after 100 ms flush until a NEW post-flush heartbeat arrives, AND verify ALS lean fault! */
    ng_cfg.ng_feature_mask = AM_NG_CAN_SENSORS | AM_NG_P992_PRELOAD | AM_NG_CL_WOT_LAMBDA | AM_NG_AUTO_VE_LEARN;
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    am_phys_init(&phys);
    am_rtt_commit(&rtt, rtt.revision_counter, AM_RTT_VE_ENABLE | AM_RTT_AUTOVE_ARMED, am_rtt_compute_crc32(&rtt));
    memset(&can_mb, 0, sizeof(can_mb));
    can_mb.magic = AM_CAN_MAILBOX_MAGIC;
    can_mb.valid_mask = AM_CAN_VALID_WIDEBAND;
    can_mb.wideband_lambda = 0.84f;
    can_mb.heartbeat_seq = 1u;
    in = wot_inputs();
    in.si_drive = 2u; in.rpm = 4800.0f; in.map_kpa = 210.0f; in.pedal_pct = 85.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    can_mb.heartbeat_seq = 2u;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(ng.cl_wot_active == 1u, "L-01 FIXED: CAN wideband genuinely drives CL-WOT before preload cut");
    /* Lift off with high load_grev/MAP & pumped-air lambda 1.32, then freeze heartbeat across >120 ms post-cut! */
    in.pedal_pct = 0.0f;
    in.map_kpa = 180.0f;
    in.load_grev = 2.1f;
    can_mb.wideband_lambda = 1.32f;
    for (i = 0; i < 6; ++i) {
        can_mb.heartbeat_seq++;
        am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    in.pedal_pct = 80.0f; /* Re-apply WOT and hold stale cut-era seq WITHOUT advancing heartbeat for 15 ticks (150 ms > 100 ms)! */
    for (i = 0; i < 15; ++i) {
        am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    CHECK(ng.cl_wot_active == 0u && fabsf(ng.cl_wot_mult - 1.0f) < 0.001f &&
          ng.autove_updates == 0u && (tel.fault_flags & AM_FAULT_WB_LEAN) == 0u,
          "H-06 FIXED: Stale cut-era 1.32 lambda sample cannot trigger CL-WOT, Auto-VE, or WB_LEAN after 100 ms timer");
    /* Now deliver a fresh post-flush sample (0.83 lambda) -> CL-WOT immediately resumes! */
    can_mb.wideband_lambda = 0.83f;
    can_mb.heartbeat_seq++;
    am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(ng.cl_wot_active == 1u, "H-06 FIXED: Fresh post-flush wideband generation cleanly resumes CL-WOT");

    /* H-07: ALS timing-retard (AM_STAT_TIMING_RETARD_CUT) with sustained 1.09 lean lambda MUST raise AM_FAULT_WB_LEAN! */
    cfg.feature_mask |= AM_FEAT_ANTI_LAG;
    cfg.switch_debounce_ms = 0u;
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    am_phys_init(&phys);
    in = wot_inputs();
    in.rpm = 4500.0f; in.map_kpa = 210.0f; in.vss_kph = 60.0f; in.pedal_pct = 0.0f; in.throttle_pct = 5.0f;
    in.sw_defogger = 1u;
    can_mb.wideband_lambda = 1.09f;
    for (i = 0; i < 16; ++i) {
        can_mb.heartbeat_seq++;
        am_tick_full_phys(&cfg, &ng_cfg, &in, &can_mb, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    CHECK((tel.fault_flags & AM_FAULT_WB_LEAN) != 0u,
          "H-07 FIXED: Fueled ALS timing-retard does NOT suppress genuine sustained wideband lean protection");
    cfg.feature_mask &= ~AM_FEAT_ANTI_LAG;
    cfg.switch_debounce_ms = 20u;

    /* 3. Feature 2 (AM_NG_ID_XTAU_FUEL): Exact steady-state conservation, cold E85 > warm E10, SPWA & 2D dDT(V,dP) */
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    am_phys_init(&phys);
    ng_cfg.ng_feature_mask = AM_NG_ID_XTAU_FUEL;
    in = wot_inputs();
    in.rpm = 2500.0f;
    in.map_kpa = 65.0f;
    in.ect_c = 85.0f;
    in.v_tgv_l = 0.90f;  /* E10 */
    in.v_tgv_r = 2.813f; /* ~465 kPa abs -> 400 kPa diff == fp_ref_diff_kpa! */
    in.vbatt_v = 14.0f;
    for (i = 0; i < 60; ++i) {
        am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    CHECK(fabsf(phys.xtau_mult - 1.0f) < 0.002f,
          "Aquino X-Tau converges to exact 1.000 steady-state unity gain");
    CHECK(am_phys_eval_tipin(&cfg, &ng_cfg, &tel, 3.0f) == 0.0f,
          "X-Tau suppresses OEM tip-in table to prevent double transient enrichment");

    /* Short-pulse (< 2000 us) gets ballistic SPWA; > 2000 us at dP == dP_ref gets 0 adder; low V_batt + high dP shifts dDT! */
    ipw_base = am_eval_ipw(&cfg, &in, &tel, &rtt, 700.0f, 0.0f, 131072.0f);
    ipw_spwa_14v = am_phys_eval_ipw(&cfg, &ng_cfg, &in, &tel, &rtt, &phys, 700.0f, 0.0f, 131072.0f);
    CHECK(ipw_spwa_14v > ipw_base + 30.0f,
          "ID non-linear SPWA adds ballistic pulse width in <2.0 ms knee region");
    in.v_tgv_r = 3.30f; /* Raise rail pressure above 400 kPa ref -> positive dP - dP_ref */
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    phys.xtau_mult = 1.0f;
    in.vbatt_v = 14.5f;
    ipw_spwa_14v = am_phys_eval_ipw(&cfg, &ng_cfg, &in, &tel, &rtt, &phys, 2600.0f, 0.0f, 131072.0f);
    in.vbatt_v = 11.0f;
    ipw_spwa_11v = am_phys_eval_ipw(&cfg, &ng_cfg, &in, &tel, &rtt, &phys, 2600.0f, 0.0f, 131072.0f);
    CHECK(ipw_spwa_11v > ipw_spwa_14v + 15.0f,
          "ID 2D differential-pressure deadtime shift increases at 11.0 V vs 14.5 V");

    /* Compare warm E10 tip-in vs cold 10C E85 tip-in (65 -> 185 kPa step) */
    in.v_tgv_r = 2.813f;
    in.vbatt_v = 14.0f;
    in.ect_c = 85.0f;
    in.v_tgv_l = 0.90f; /* E10 */
    in.map_kpa = 65.0f;
    am_phys_init(&phys);
    for (i = 0; i < 40; ++i) {
        am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    in.map_kpa = 185.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    ipw_warm_tipin = phys.xtau_mult;

    /* Lift-off 185 -> 55 kPa after puddle settles -> puddle boil-off leans injection (< 1.0x)! */
    for (i = 0; i < 40; ++i) {
        am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    in.map_kpa = 55.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    ipw_liftoff = phys.xtau_mult;

    /* Cold 10C E85 65 -> 185 kPa step */
    in.ect_c = 10.0f;
    in.v_tgv_l = 3.90f; /* E85 */
    in.map_kpa = 65.0f;
    am_phys_init(&phys);
    for (i = 0; i < 60; ++i) {
        am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    }
    in.map_kpa = 185.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    ipw_cold_e85_tipin = phys.xtau_mult;
    CHECK(ipw_warm_tipin > 1.10f && ipw_cold_e85_tipin > ipw_warm_tipin + 0.18f && ipw_liftoff < 0.92f,
          "Aquino X-Tau delivers stronger cold-E85 wall-wetting enrichment and clean lift-off puddle boil-off trim");

    /* H5: OEM DFCO (in.oem_fuel_cut = 1) MUST decay X-Tau wall puddle at exact tau rate! */
    {
        float film_wet;
        for (i = 0; i < 40; ++i) {
            am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
        }
        film_wet = phys.xtau_film_mass;
        in.oem_fuel_cut = 1u;
        for (i = 0; i < 40; ++i) {
            am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
        }
        CHECK(film_wet > 50.0f && phys.xtau_film_mass < film_wet * 0.85f,
              "H5 FIXED: OEM DFCO (in.oem_fuel_cut) dries Aquino X-Tau wall puddle cleanly");
        in.oem_fuel_cut = 0u;
    }

    /* M3: Downstream Final Per-Cylinder IPW applies SPWA on true <2000 us effective PW, NOT pre-multiplier Base IPW! */
    {
        float final_1050, final_2175;
        in.ect_c = 85.0f;
        in.v_tgv_r = 2.6093f; /* 465.0 kPa abs - 65.0 kPa MAP -> dP == 400.0 kPa == fp_ref_diff_kpa (2D dDT == 0 us) */
        in.map_kpa = 65.0f;
        in.vbatt_v = 14.0f;
        for (i = 0; i < 40; ++i) {
            am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
        }
        final_1050 = am_phys_eval_final_ipw(&cfg, &ng_cfg, &in, &tel, &phys, 1050.0f, 0.0f, 131072.0f);
        final_2175 = am_phys_eval_final_ipw(&cfg, &ng_cfg, &in, &tel, &phys, 2175.0f, 0.0f, 131072.0f);
        CHECK(final_1050 > 1062.0f && fabsf(final_2175 - 2175.0f) < 0.5f,
              "M3 FIXED: Downstream final per-cylinder IPW applies SPWA (+15.2 us) at 1050 us and 0 SPWA at 2175 us");
    }

    /* 4. Feature 3 (AM_NG_TURBO_TWIN — STRICTLY OPTIONAL): OFF vs ON at high altitude & low-RPM surge */
    am_init(&cfg, &rt, &tel, &rtt);
    am_nextgen_init(&ng, &bb);
    am_phys_init(&phys);
    ng_cfg.ng_feature_mask = 0u; /* Turbo Twin OFF (default for unmapped turbos!) */
    in = wot_inputs();
    in.v_tgv_l = 3.90f; /* E85 -> 270 kPa base cap */
    in.baro_kpa = 70.0f; /* High altitude (~3000 m) */
    in.rpm = 5800.0f;
    in.map_kpa = 250.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    cap_turbo_off = tel.boost_cap_kpa;

    ng_cfg.ng_feature_mask = AM_NG_TURBO_TWIN; /* Opt-in Turbo Twin ON */
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    cap_turbo_alt = tel.boost_cap_kpa;

    in.baro_kpa = 101.325f;
    in.rpm = 2300.0f;
    in.map_kpa = 175.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    cap_turbo_surge = tel.boost_cap_kpa;
    CHECK(fabsf(cap_turbo_off - 270.0f) < 0.1f &&
          cap_turbo_alt < 225.0f &&
          cap_turbo_surge < 220.0f &&
          phys.turbo_est_rpm > 80000.0f,
          "Optional Turbo Twin does nothing when OFF, and protects high-altitude overspeed + low-RPM surge when ON");

    /* H2: Invalid TPS (-999.0f) with pedal=0 MUST fail-safe by APPLYING Optional Turbo Twin boost cap! */
    in.baro_kpa = 70.0f;
    in.rpm = 5800.0f;
    in.map_kpa = 250.0f;
    in.throttle_pct = -999.0f;
    in.pedal_pct = 0.0f;
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    CHECK(tel.boost_cap_kpa < 225.0f,
          "H2 FIXED: Invalid TPS feedback fails-safe by enforcing Turbo Twin high-altitude compressor cap");

    /* 5. Feature 4B (AM_NG_CYL4_LSPI_SHIELD): Low-RPM 6th-gear lugging cap + E85 RON headroom */
    ng_cfg.ng_feature_mask = AM_NG_CYL4_LSPI_SHIELD;
    in = wot_inputs();
    in.rpm = 2200.0f;
    in.gear = 6u;
    in.vss_kph = 95.0f;
    in.map_kpa = 190.0f;
    in.v_tgv_l = 0.90f; /* E10 */
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    cap_lspi_e10 = tel.boost_cap_kpa;

    in.v_tgv_l = 3.90f; /* E85 */
    am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
    cap_lspi_e85 = tel.boost_cap_kpa;
    CHECK(cap_lspi_e10 < 160.0f && fabsf((cap_lspi_e85 - cap_lspi_e10) - 35.0f) < 1.0f,
          "LSPI shield bounds 2200 RPM 6th-gear boost on E10 and grants +35 kPa RON headroom on E85");

    /* 6. Round-4 Regressions: H-03A RFC-1982 CAN monotonicity/wraparound, M-10 stack wheel/steer snapshot,
     *    and H-05 residual (all 4 RI cylinder indices vs partial 3-cyl OEM masks vs complete 0x0F mask)! */
    CHECK(am_can_seq_is_newer(1u, 0u) &&
          !am_can_seq_is_newer(0u, 0u) &&
          !am_can_seq_is_newer(0u, 164u) &&
          !am_can_seq_is_newer(164u, 164u) &&
          !am_can_seq_is_newer(163u, 164u) &&
          !am_can_seq_is_newer(5u, 164u) &&
          am_can_seq_is_newer(165u, 164u) &&
          am_can_seq_is_newer(0xFFFFFFFFu, 0xFFFFFFFEu) &&
          am_can_seq_is_newer(1u, 0xFFFFFFFFu) &&
          !am_can_seq_is_newer(0xFFFFFFFEu, 1u),
          "H-03A FIXED: RFC-1982 CAN sequence progression rejects 0/duplicate/backward seqs and wraps cleanly across 2^32-1");

    /* H-03A.2 C99 Regression: Bridge epoch change after final flush tick MUST rebase wb_lockout_seq
     * and unlock immediate CL-WOT + severe lean protection on the 2nd advancing new-epoch commit! */
    {
        AtlasModCanMailbox mb_rst;
        memset(&mb_rst, 0, sizeof(mb_rst));
        am_init(&cfg, &rt, &tel, &rtt);
        am_nextgen_init(&ng, &bb);
        am_phys_init(&phys);
        ng_cfg.ng_feature_mask = AM_NG_CAN_SENSORS | AM_NG_CL_WOT_LAMBDA;
        in = wot_inputs();
        in.rpm = 4800.0f;
        in.map_kpa = 210.0f;
        mb_rst.magic = AM_CAN_MAILBOX_MAGIC;
        mb_rst.valid_mask = AM_CAN_VALID_WIDEBAND;
        mb_rst.wideband_lambda = 0.80f;
        am_can_commit_b8_snapshot(&ng_cfg, &mb_rst, &phys, 163u);
        am_tick_full_phys(&cfg, &ng_cfg, &in, &mb_rst, &rt, &tel, &rtt, &ng, &bb, &phys);
        am_can_commit_b8_snapshot(&ng_cfg, &mb_rst, &phys, 164u);
        in.oem_fuel_cut = 1u;
        am_tick_full_phys(&cfg, &ng_cfg, &in, &mb_rst, &rt, &tel, &rtt, &ng, &bb, &phys);
        in.oem_fuel_cut = 0u;
        while (ng.post_cut_lockout_ticks > 0u) {
            am_tick_full_phys(&cfg, &ng_cfg, &in, &mb_rst, &rt, &tel, &rtt, &ng, &bb, &phys);
        }
        /* Simulate new bridge epoch (bank_pad 0 -> 1) restarting at seq=1 (seed) -> seq=2 (live 1.09 lean)! */
        phys.can_banks[0].bank_pad = 1u;
        phys.can_banks[1].bank_pad = 1u;
        mb_rst.wideband_lambda = 1.09f;
        am_can_commit_b8_snapshot(&ng_cfg, &mb_rst, &phys, 1u);
        am_tick_full_phys(&cfg, &ng_cfg, &in, &mb_rst, &rt, &tel, &rtt, &ng, &bb, &phys);
        am_can_commit_b8_snapshot(&ng_cfg, &mb_rst, &phys, 2u);
        am_tick_full_phys(&cfg, &ng_cfg, &in, &mb_rst, &rt, &tel, &rtt, &ng, &bb, &phys);
        CHECK(phys.wb_need_fresh_seq == 0u && ng.cl_wot_active == 1u &&
              (tel.fault_flags & AM_FAULT_WB_LEAN) != 0u && tel.boost_cap_kpa <= 138.5f,
              "H-03A.2 FIXED: Post-flush bridge epoch restart rebases wb_lockout_seq and restores immediate lean protection on seq=2");
    }

    {
        AtlasModCanMailbox mb_m10;
        AtlasModResolvedSensors sens_m10;
        memset(&mb_m10, 0, sizeof(mb_m10));
        am_nextgen_init(&ng, &bb);
        am_phys_init(&phys);
        ng_cfg.ng_feature_mask = AM_NG_CAN_SENSORS | AM_NG_TC_4WHEEL_SPARK;
        mb_m10.magic = AM_CAN_MAILBOX_MAGIC;
        mb_m10.valid_mask = AM_CAN_VALID_WHEELS | AM_CAN_VALID_STEER;
        mb_m10.wheel_kph[0] = 61.5f;
        mb_m10.wheel_kph[1] = 62.5f;
        mb_m10.wheel_kph[2] = 63.5f;
        mb_m10.wheel_kph[3] = 64.5f;
        mb_m10.steer_angle_deg = -18.25f;
        am_can_commit_b8_snapshot(&ng_cfg, &mb_m10, &phys, 1u);
        am_nextgen_ingest_can_coherent(&cfg, &ng_cfg, &mb_m10, &ng, &phys, &sens_m10);
        am_can_commit_b8_snapshot(&ng_cfg, &mb_m10, &phys, 2u);
        am_nextgen_ingest_can_coherent(&cfg, &ng_cfg, &mb_m10, &ng, &phys, &sens_m10);
        CHECK(fabsf(sens_m10.wheel_kph[0] - 61.5f) < 0.05f &&
              fabsf(sens_m10.wheel_kph[3] - 64.5f) < 0.05f &&
              fabsf(sens_m10.steer_angle_deg - (-18.25f)) < 0.1f,
              "M-10 FIXED: Stack-local AtlasModResolvedSensors carries generation-matched wheel_kph[4] and steer_angle_deg");
    }

    {
        int ri_idx;
        int all_ri_ok = 1;
        for (ri_idx = 0; ri_idx < 4; ++ri_idx) {
            uint8_t ri_bit = (uint8_t)(1u << ri_idx);
            /* Partial 3-cylinder mask: cut two OTHER cylinders + RI cylinder (1 cylinder still fueled -> != 0x0F!) */
            uint8_t other1 = (uint8_t)(1u << ((ri_idx + 1) & 3));
            uint8_t other2 = (uint8_t)(1u << ((ri_idx + 2) & 3));
            uint8_t oem_partial = (uint8_t)(other1 | other2);
            uint8_t oem_complete_rest = (uint8_t)((~ri_bit) & 0x0Fu);
            float film_partial, mult_partial, film_complete, mult_complete;

            am_init(&cfg, &rt, &tel, &rtt);
            am_nextgen_init(&ng, &bb);
            am_phys_init(&phys);
            ng_cfg.ng_feature_mask = AM_NG_ID_XTAU_FUEL;
            in = wot_inputs();
            in.rpm = 1300.0f;
            in.map_kpa = 65.0f;
            for (i = 0; i < 30; ++i) {
                am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
            }
            /* Step MAP up on a partial 3-cylinder interruption (OEM 2 cyl + RI 1 cyl = 3 cyl < 4 cyl):
             * X-Tau MUST NOT enter complete 4-cylinder port drying! */
            in.map_kpa = 115.0f;
            in.eff_fuel_cut_mask = (uint8_t)(oem_partial | ri_bit);
            in.oem_fuel_cut_mask = oem_partial;
            am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
            film_partial = phys.xtau_film_mass;
            mult_partial = phys.xtau_mult;

            /* Compare against true 4-cylinder interruption (OEM 3 cyl + RI 1 cyl == 0x0F): MUST dry port film! */
            am_init(&cfg, &rt, &tel, &rtt);
            am_nextgen_init(&ng, &bb);
            am_phys_init(&phys);
            in = wot_inputs();
            in.rpm = 1300.0f;
            in.map_kpa = 65.0f;
            for (i = 0; i < 30; ++i) {
                am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
            }
            in.map_kpa = 115.0f;
            in.eff_fuel_cut_mask = (uint8_t)(oem_complete_rest | ri_bit);
            in.oem_fuel_cut_mask = oem_complete_rest;
            am_tick_full_phys(&cfg, &ng_cfg, &in, (const AtlasModCanMailbox *)0, &rt, &tel, &rtt, &ng, &bb, &phys);
            film_complete = phys.xtau_film_mass;
            mult_complete = phys.xtau_mult;

            if (!(mult_partial > 1.05f && fabsf(mult_complete - 1.0f) < 1e-4f && film_partial > film_complete)) {
                all_ri_ok = 0;
            }
        }
        CHECK(all_ri_ok,
              "H-05 residual FIXED: All 4 RI cylinder positions keep partial 3-cyl masks active in X-Tau and dry only on 0x0F");
    }
}

int main(void) {
    test_c6_autove_dead_wideband_and_disarm();
    test_h7_can_oil_pressure_pre_arbitration();
    test_m1_4wheel_tc_plausibility_and_ackermann();
    test_h6_oem_per_cyl_knock_and_m4_blackbox();
    test_ghost_hud_pages_parity_and_vdc_safety_gate();
    test_h4_coherent_can_snapshot_and_physics_suite();
    printf("AtlasMod v2.1 Next-Gen & Safety Suite: %d PASSED, %d FAILED\n", g_pass, g_fail);
    return (g_fail == 0) ? 0 : 1;
}
