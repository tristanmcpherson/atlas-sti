#include "atlasmod_engine.h"
#include "atlasmod_physics.h"
#include "atlasmod_math.h"

static void phys_zero(void *ptr, uint32_t n) {
    uint8_t *b = (uint8_t *)ptr;
    uint32_t i;
    for (i = 0u; i < n; ++i) b[i] = 0u;
}

static float phys_maxf(float a, float b) {
    return (a > b) ? a : b;
}

static float phys_minf(float a, float b) {
    return (a < b) ? a : b;
}

void am_phys_init(AtlasModPhysicsState *phys) {
    if (phys == (AtlasModPhysicsState *)0) return;
    phys_zero(phys, (uint32_t)sizeof(*phys));
    phys->magic = AM_PHYSICS_MAGIC;
    phys->xtau_mult = 1.0f;
}

int am_inputs_plausible_dbw(const AtlasModInputs *in) {
    if (in == (const AtlasModInputs *)0) return 0;
    if (!am_is_finite(in->rpm) || in->rpm < -1.0f || in->rpm > 11000.0f) return 0;
    if (!am_is_finite(in->map_kpa) || in->map_kpa < 12.0f || in->map_kpa > 480.0f) return 0;
    if (!am_is_finite(in->baro_kpa) || in->baro_kpa < 45.0f || in->baro_kpa > 120.0f) return 0;
    if (!am_is_finite(in->iat_c) || in->iat_c < -45.0f || in->iat_c > 150.0f) return 0;
    if (!am_is_finite(in->ect_c) || in->ect_c < -45.0f || in->ect_c > 150.0f) return 0;
    if (!am_is_finite(in->vss_kph) || in->vss_kph < -1.0f || in->vss_kph > 340.0f) return 0;
    if (!am_is_finite(in->throttle_pct) || in->throttle_pct < -1.0f || in->throttle_pct > 105.0f) return 0;
    if (!am_is_finite(in->pedal_pct) || in->pedal_pct < -1.0f || in->pedal_pct > 105.0f) return 0;
    return 1;
}

/* =========================================================================
 * FEATURE 1: Porsche 992 Cold Air-Pump Dynamic Boost Preload (H1 + H-01 + H-02 Hardened)
 *   - Requires all feedback sensors (RPM, MAP, Baro, IAT, ECT, VSS, TPS, Pedal) finite & valid.
 *   - Cancels in 0 ticks on raw un-debounced clutch, brake, neutral, pedal touch, or fault!
 *   - Reader-Safe Acknowledged Handshake (H-01 fix):
 *       1. CUT_LEAD  (>=1 tick): Asserts AM_STAT_FUEL_CUT_REQ with DBW = 0.0% until all 4 OEM
 *          per-cylinder fuel-cut callbacks positively acknowledge the 0x0F cut!
 *       2. OPEN_DBW  (N ticks): Decaying open DBW butterfly + closed WGDC + AM_STAT_FUEL_CUT_REQ.
 *       3. Exit Drain (1 tick): Universally zeroes tel->dbw_override_pct = 0.0% (dominating ALS/motorsport)
 *          and sets preload_drain_active = 1 while holding AM_STAT_FUEL_CUT_REQ for 1 drain tick!
 * ========================================================================= */
static void phys_update_p992_preload(const AtlasModConfig *cfg,
                                     const AtlasModNextGenConfig *ng_cfg,
                                     const AtlasModInputs *in,
                                     AtlasModTelemetry *tel,
                                     AtlasModPhysicsState *phys,
                                     uint32_t hz) {
    int sensors_valid = am_inputs_plausible_dbw(in) &&
                        (in->ect_c >= 65.0f) && (in->ect_c < cfg->overheat_ect_c) &&
                        (in->iat_c < cfg->overheat_iat_c);
    float rpm = sensors_valid ? am_clampf(in->rpm, 0.0f, 11000.0f) : 0.0f;
    float vss = sensors_valid ? am_clampf(in->vss_kph, 0.0f, 340.0f) : 0.0f;
    float pedal = sensors_valid ? am_clampf(in->pedal_pct, 0.0f, 100.0f) : 100.0f;
    float min_rpm = am_clampf(am_sanitize(ng_cfg->preload_min_rpm, 3300.0f), 2200.0f, 6500.0f);
    float min_vss = am_clampf(am_sanitize(ng_cfg->preload_min_vss_kph, 20.0f), 10.0f, 250.0f);
    float arm_map = am_clampf(am_sanitize(ng_cfg->preload_arm_map_kpa, 145.0f), 115.0f, 350.0f);
    float max_ped = am_clampf(am_sanitize(ng_cfg->preload_max_pedal_pct, 2.0f), 0.0f, 6.0f);
    float dbw_init = am_clampf(am_sanitize(ng_cfg->preload_dbw_initial_pct, 32.0f), 0.0f, 45.0f);
    uint32_t max_ms = (ng_cfg->preload_max_ms > 2500u) ? 2500u : ng_cfg->preload_max_ms;
    uint32_t max_ticks = am_ms_to_ticks(max_ms, hz);
    int si_ok = (in->si_drive < 3u) && (((ng_cfg->preload_sidrive_mask >> in->si_drive) & 1u) != 0u);
    int clutch_any = (in->sw_clutch != 0u) || (in->raw_sw_clutch != 0u);
    int base_safe;

    if (max_ticks > 60000u) max_ticks = 60000u;
    phys->preload_drain_active = 0u;

    /* Service post-cancel fuel-cut drain hold (DBW forced to 0.0% across ALL producers) */
    if (phys->preload_phase == AM_PRELOAD_CUT_TRAIL) {
        phys->preload_phase = AM_PRELOAD_IDLE;
        phys->preload_active = 0u;
        phys->preload_ticks_rem = 0u;
        phys->preload_dbw_pct = 0.0f;
        phys->preload_drain_active = 1u;
        tel->dbw_override_pct = 0.0f;
        tel->status_flags |= AM_STAT_FUEL_CUT_REQ;
        return;
    }

    if ((ng_cfg->ng_feature_mask & AM_NG_P992_PRELOAD) == 0u || max_ticks == 0u || !si_ok || !sensors_valid) {
        int had_open_dbw = (phys->preload_phase == AM_PRELOAD_OPEN_DBW);
        phys->preload_armed = 0u;
        phys->preload_active = 0u;
        phys->preload_ticks_rem = 0u;
        phys->preload_dbw_pct = 0.0f;
        phys->preload_phase = AM_PRELOAD_IDLE;
        phys->fcut_ack_active = 0u;
        phys->fcut_visited_mask = 0u;
        /* H-01 fix: universally override ALL DBW producers (including ALS) & hold 1-tick fuel-cut drain! */
        if (had_open_dbw) {
            phys->preload_drain_active = 1u;
            tel->dbw_override_pct = 0.0f;
            tel->status_flags |= AM_STAT_FUEL_CUT_REQ;
        }
        return;
    }

    base_safe = (tel->active_mode == AM_MODE_NORMAL) &&
                (tel->fault_flags == 0u) &&
                (!clutch_any) &&
                (in->sw_brake == 0u) &&
                (in->sw_neutral == 0u) &&
                (rpm >= min_rpm) &&
                (rpm <= (tel->active_rev_cut_rpm - 150.0f)) &&
                (vss >= min_vss);

    /* Arm once driver builds real boost under pedal demand */
    if (base_safe && pedal >= 15.0f && tel->map_kpa >= arm_map) {
        phys->preload_armed = 1u;
    } else if (!base_safe || rpm < (min_rpm - 250.0f) || vss < min_vss) {
        phys->preload_armed = 0u;
    }

    if (phys->preload_phase == AM_PRELOAD_IDLE) {
        if (phys->preload_armed != 0u && base_safe && pedal <= max_ped) {
            /* Phase 1 (CUT_LEAD): establish hard 4-cylinder fuel cut & clear ack BEFORE opening DBW! */
            phys->preload_armed = 0u;
            phys->preload_active = 1u;
            phys->preload_phase = AM_PRELOAD_CUT_LEAD;
            phys->preload_ticks_rem = (uint16_t)max_ticks;
            phys->preload_dbw_pct = 0.0f;
            phys->fcut_ack_active = 0u;
            phys->fcut_visited_mask = 0u;
            tel->dbw_override_pct = 0.0f;
            tel->status_flags |= (AM_STAT_FUEL_CUT_REQ | AM_STAT_PRELOAD_ACTIVE);
        }
        return;
    }

    /* Active (CUT_LEAD or OPEN_DBW): re-verify EVERY safety & driver-intent permit on EVERY tick! */
    if (!base_safe || pedal > max_ped || phys->preload_ticks_rem == 0u) {
        int had_open_dbw = (phys->preload_phase == AM_PRELOAD_OPEN_DBW);
        phys->preload_active = 0u;
        phys->preload_ticks_rem = 0u;
        phys->preload_dbw_pct = 0.0f;
        phys->preload_phase = AM_PRELOAD_IDLE;
        phys->fcut_ack_active = 0u;
        phys->fcut_visited_mask = 0u;
        /* H-01 fix: universally suppress ALL DBW overrides (ALS/motorsport) and hold 1-tick fuel-cut drain! */
        if (had_open_dbw) {
            phys->preload_drain_active = 1u;
            tel->dbw_override_pct = 0.0f;
            tel->status_flags |= AM_STAT_FUEL_CUT_REQ;
        }
        return;
    }

    /* H-01 fix: do NOT advance CUT_LEAD -> OPEN_DBW until OEM fuel-cut arbitrator positively acknowledged 0x0F cut! */
    if (phys->preload_phase == AM_PRELOAD_CUT_LEAD && in->oem_fcut_ack == 0u) {
        phys->preload_ticks_rem--;
        phys->preload_dbw_pct = 0.0f;
        tel->dbw_override_pct = 0.0f;
        tel->status_flags |= (AM_STAT_FUEL_CUT_REQ | AM_STAT_PRELOAD_ACTIVE);
        return;
    }

    /* Transition CUT_LEAD -> OPEN_DBW and command decaying air-pump throttle + WGDC hold */
    phys->preload_phase = AM_PRELOAD_OPEN_DBW;
    {
        float frac = (float)phys->preload_ticks_rem / (float)max_ticks;
        float rpm_scale = am_clampf((rpm - min_rpm) / 2500.0f + 0.45f, 0.45f, 1.0f);
        float cmd_dbw = am_clampf(dbw_init * (0.35f + 0.65f * frac) * rpm_scale, 0.0f, 45.0f);

        phys->preload_ticks_rem--;
        phys->preload_dbw_pct = cmd_dbw;
        tel->dbw_override_pct = phys_maxf(tel->dbw_override_pct, cmd_dbw);
        tel->status_flags |= (AM_STAT_FUEL_CUT_REQ | AM_STAT_PRELOAD_ACTIVE);
    }
}

/* =========================================================================
 * FEATURE 2A (POST-ARBITRATION, H5 + M2 Hardened):
 *   C.F. Aquino Ethanol- & Coolant-Aware X-Tau Wall-Film Observer
 *   - Unconditionally A/L-stable implicit discrete mass balance:
 *       u_raw = ((tau + dt) * q_d - m_f) / ((1 - X) * tau + dt)
 *       m_f^+ = (tau * (m_f + dt * X * u_clamped)) / (tau + dt)
 *   - Exact discrete mass conservation: dt * u_clamped == dt * q_cyl^+ + (m_f^+ - m_f)
 *   - Observes BOTH OEM DFCO/rev/boost cut (in->oem_fuel_cut) AND final arbitrated
 *     AtlasMod fuel cuts (P992, Overboost, Low FP, Oil, Launch/FFS, PIN Lock)!
 *   - Single dimensionless transient clamp [1 - max_frac, 1 + max_frac] ensures
 *     zero discrepancy between modeled film mass and delivered base IPW (M2 fix)!
 * ========================================================================= */
static void phys_update_xtau_observer_post(const AtlasModNextGenConfig *ng_cfg,
                                           const AtlasModInputs *in,
                                           const AtlasModRuntime *rt,
                                           const AtlasModTelemetry *tel,
                                           AtlasModPhysicsState *phys,
                                           float dt_s) {
    float rpm, ect, map_kpa, f_cold, f_eth, f_map, f_rpm;
    float x_imp, tau_s, q_d_us, max_frac, denom, u_raw, u_clamped;
    uint8_t eff_mask;
    int effective_cut;

    if ((ng_cfg->ng_feature_mask & AM_NG_ID_XTAU_FUEL) == 0u) {
        phys->xtau_mult = 1.0f;
        phys->state_flags &= (uint8_t)(~AM_PHYS_FLG_XTAU_INIT);
        return;
    }

    rpm = (am_is_finite(in->rpm) && in->rpm >= 0.0f) ? am_clampf(in->rpm, 0.0f, 12000.0f) : 0.0f;
    ect = (am_is_finite(in->ect_c) && in->ect_c >= -55.0f && in->ect_c <= 170.0f)
        ? am_clampf(in->ect_c, -40.0f, 160.0f) : 85.0f;
    map_kpa = am_clampf(tel->map_kpa, 15.0f, 450.0f);
    f_cold = am_clampf((85.0f - ect) / 85.0f, 0.0f, 1.25f);
    f_eth  = am_clampf((tel->ethanol_pct - 10.0f) / 75.0f, 0.0f, 1.0f);
    f_map  = am_clampf((map_kpa - 40.0f) / 160.0f, 0.0f, 1.0f);
    f_rpm  = am_clampf(2000.0f / phys_maxf(rpm, 800.0f), 0.45f, 1.50f);

    x_imp = am_sanitize(ng_cfg->xtau_x_base, 0.18f)
          + am_sanitize(ng_cfg->xtau_x_cold_add, 0.22f) * f_cold
          + am_sanitize(ng_cfg->xtau_x_e85_add, 0.12f) * f_eth * (0.40f + 0.60f * f_cold)
          + 0.06f * f_map;
    x_imp = am_clampf(x_imp, 0.02f, 0.82f);

    tau_s = am_sanitize(ng_cfg->xtau_tau_warm_s, 0.085f)
          * (1.0f + (am_clampf(am_sanitize(ng_cfg->xtau_tau_cold_mult, 3.2f), 1.0f, 8.0f) - 1.0f) * f_cold)
          * (1.0f + (am_clampf(am_sanitize(ng_cfg->xtau_tau_e85_mult, 2.4f), 1.0f, 6.0f) - 1.0f) * f_eth * (0.35f + 0.65f * f_cold))
          * f_rpm;
    tau_s = am_clampf(tau_s, 0.015f, 2.50f);

    /* H-05 fix: consume already-combined effective cylinder mask (which already includes the exact RI bit
     * from am_tick_full_phys without inventing a duplicate Cylinder-1 bit!) plus global AtlasMod fuel cut! */
    (void)rt;
    eff_mask = (uint8_t)((in->eff_fuel_cut_mask | in->oem_fuel_cut_mask |
                          ((in->oem_fuel_cut != 0u) ? 0x0Fu : 0u)) & 0x0Fu);
    if ((tel->status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u) {
        eff_mask = 0x0Fu;
    }
    effective_cut = (eff_mask == 0x0Fu) || (rpm < 250.0f);
    if (effective_cut) {
        q_d_us = 0.0f;
    } else {
        float grev = (60.0f * phys_maxf(tel->maf_final_gps, 0.5f)) / phys_maxf(rpm, 350.0f);
        q_d_us = grev * 1385.0f * am_clampf(am_sanitize(tel->fuel_mult, 1.0f), 0.5f, 2.5f);
    }

    if ((phys->state_flags & AM_PHYS_FLG_XTAU_INIT) == 0u) {
        phys->xtau_film_mass = x_imp * tau_s * q_d_us;
        phys->xtau_mult = 1.0f;
        phys->state_flags |= AM_PHYS_FLG_XTAU_INIT;
        return;
    }

    if (effective_cut || q_d_us <= 10.0f) {
        /* OEM DFCO / Preload / Failsafe port-drying: u_clamped = 0 -> puddle decays at exact tau rate! */
        phys->xtau_film_mass = (tau_s * phys->xtau_film_mass) / (tau_s + dt_s);
        if (phys->xtau_film_mass < 1e-4f) phys->xtau_film_mass = 0.0f;
        phys->xtau_mult = 1.0f;
        return;
    }

    /* Single scale-invariant dimensionless clamp [1 - max_frac, 1 + max_frac] (M2 fix!) */
    max_frac = am_clampf(am_sanitize(ng_cfg->xtau_max_transient_us, 4500.0f) * (1.0f / 4736.8f), 0.0f, 0.95f);
    denom = (1.0f - x_imp) * tau_s + dt_s;
    u_raw = ((tau_s + dt_s) * q_d_us - phys->xtau_film_mass) / denom;
    u_clamped = am_clampf(u_raw,
                          q_d_us * phys_maxf(0.45f, 1.0f - max_frac),
                          q_d_us * (1.0f + max_frac));

    /* Exact discrete mass conservation: dt * u_clamped == dt * q_cyl^+ + (m_f^+ - m_f) */
    phys->xtau_film_mass = (tau_s * (phys->xtau_film_mass + dt_s * x_imp * u_clamped)) / (tau_s + dt_s);
    phys->xtau_mult = u_clamped / q_d_us;
}

/* =========================================================================
 * FEATURE 3 (STRICTLY OPTIONAL — DEFAULT OFF):
 *   SAE-Standard Virtual Turbocharger Compressor-Map Digital Twin
 *   - Fails-safe on invalid TPS feedback (applies protective boost cap rather than bypassing!).
 * ========================================================================= */
static void phys_update_turbo_twin(const AtlasModNextGenConfig *ng_cfg,
                                   const AtlasModInputs *in,
                                   AtlasModTelemetry *tel,
                                   AtlasModPhysicsState *phys) {
    float maf_gps, baro_kpa, map_kpa, iat_c, t_in_k, dp_in, dp_ic, p_cin, p_cout;
    float pr_c, w_corr, pr_surge, pr_max, margin, pr_allow, cap_kpa, load_norm;
    int tps_valid, demand_active;

    phys->state_flags &= (uint8_t)(~AM_PHYS_FLG_TURBO_CAP);
    if ((ng_cfg->ng_feature_mask & AM_NG_TURBO_TWIN) == 0u) {
        phys->turbo_w_corr_gps = 0.0f;
        phys->turbo_est_rpm = 0.0f;
        phys->turbo_cap_kpa = 0.0f;
        return;
    }

    maf_gps  = am_clampf(am_sanitize(tel->maf_final_gps, 0.5f), 0.5f, 750.0f);
    baro_kpa = am_clampf(am_sanitize(tel->baro_kpa, 101.325f), 55.0f, 115.0f);
    map_kpa  = am_clampf(am_sanitize(tel->map_kpa, baro_kpa), 20.0f, 450.0f);
    iat_c    = (am_is_finite(in->iat_c) && in->iat_c >= -55.0f && in->iat_c <= 170.0f) ? in->iat_c : 25.0f;
    t_in_k   = am_clampf(iat_c + 273.15f, 223.15f, 413.15f);

    dp_in = am_clampf(am_sanitize(ng_cfg->turbo_inlet_drop_k, 0.000045f) * maf_gps * maf_gps, 0.0f, 14.0f);
    dp_ic = am_clampf(am_sanitize(ng_cfg->turbo_ic_drop_k, 0.000085f) * maf_gps * maf_gps, 0.0f, 28.0f);
    p_cin = phys_maxf(baro_kpa - dp_in, 45.0f);
    p_cout = phys_maxf(map_kpa + ((map_kpa > baro_kpa) ? dp_ic : 0.0f), p_cin);

    pr_c = p_cout / p_cin;
    w_corr = maf_gps * am_sqrtf(t_in_k * (1.0f / 298.15f)) / (p_cin * (1.0f / 101.325f));

    pr_surge = am_clampf(am_interp_1d(ng_cfg->turbo_w_corr_axis_gps, ng_cfg->turbo_pr_surge, 8, w_corr),
                         1.05f, 5.0f);
    pr_max   = am_clampf(am_interp_1d(ng_cfg->turbo_w_corr_axis_gps, ng_cfg->turbo_pr_max_rpm, 8, w_corr),
                         1.10f, 5.0f);
    margin   = am_clampf(am_sanitize(ng_cfg->turbo_surge_margin_pct, 8.0f) * 0.01f, 0.0f, 0.35f);

    pr_allow = phys_minf(1.0f + (1.0f - margin) * (pr_surge - 1.0f), pr_max);
    cap_kpa  = am_clampf(pr_allow * p_cin - dp_ic, baro_kpa, 450.0f);

    load_norm = (pr_max > 1.05f) ? am_clampf((pr_c - 1.0f) / (pr_max - 1.0f), 0.0f, 1.15f) : 0.0f;
    phys->turbo_w_corr_gps = w_corr;
    phys->turbo_est_rpm = am_sqrtf(load_norm) * am_clampf(am_sanitize(ng_cfg->turbo_max_shaft_rpm, 135000.0f),
                                                          50000.0f, 250000.0f);
    phys->turbo_cap_kpa = cap_kpa;

    /* H2 fix: if TPS feedback is invalid (-999/NaN), fail-safe by APPLYING the compressor cap! */
    tps_valid = am_is_finite(in->throttle_pct) && (in->throttle_pct >= -1.0f) && (in->throttle_pct <= 105.0f);
    demand_active = (!tps_valid) || (in->throttle_pct >= 20.0f) ||
                    (am_is_finite(in->pedal_pct) && in->pedal_pct >= 20.0f);
    if (am_is_finite(in->rpm) && in->rpm >= 1600.0f && demand_active) {
        if (tel->boost_cap_kpa > cap_kpa) {
            tel->boost_cap_kpa = cap_kpa;
            phys->state_flags |= AM_PHYS_FLG_TURBO_CAP;
        }
    }
}

/* =========================================================================
 * FEATURE 4: EJ257 Cylinder #4 Thermal-Soak Integrator + LSPI Lugging Shield
 * ========================================================================= */
static void phys_update_cyl4_and_lspi(const AtlasModNextGenConfig *ng_cfg,
                                      const AtlasModInputs *in,
                                      AtlasModTelemetry *tel,
                                      AtlasModNextGenState *ng,
                                      AtlasModPhysicsState *phys,
                                      float dt_s) {
    float rpm, iat, ect, vss, maf_gps, f_eth;
    float k_heat, k_cool, q_in, h_cool, onset, smax, max_ret, soak_frac, trim_deg;
    float base_lspi, gear_adj, iat_pen, lspi_cap, min_floor;
    int effective_cut;

    phys->state_flags &= (uint8_t)(~AM_PHYS_FLG_LSPI_CAP);
    if ((ng_cfg->ng_feature_mask & AM_NG_CYL4_LSPI_SHIELD) == 0u) {
        phys->cyl4_soak_idx = 0.0f;
        phys->lspi_cap_kpa = 0.0f;
        if (ng != (AtlasModNextGenState *)0) {
            ng->cyl4_soak_trim_x100 = 0;
        }
        return;
    }

    rpm     = (am_is_finite(in->rpm) && in->rpm >= 0.0f) ? am_clampf(in->rpm, 0.0f, 12000.0f) : 0.0f;
    iat     = (am_is_finite(in->iat_c) && in->iat_c >= -55.0f && in->iat_c <= 170.0f)
            ? am_clampf(in->iat_c, -40.0f, 160.0f) : 25.0f;
    ect     = (am_is_finite(in->ect_c) && in->ect_c >= -55.0f && in->ect_c <= 170.0f)
            ? am_clampf(in->ect_c, -40.0f, 160.0f) : 85.0f;
    vss     = (am_is_finite(in->vss_kph) && in->vss_kph >= 0.0f) ? am_clampf(in->vss_kph, 0.0f, 350.0f) : 0.0f;
    maf_gps = am_clampf(am_sanitize(tel->maf_final_gps, 0.5f), 0.5f, 750.0f);
    f_eth   = am_clampf((tel->ethanol_pct - 10.0f) / 75.0f, 0.0f, 1.0f);
    effective_cut = (in->oem_fuel_cut != 0u) ||
                    (in->eff_fuel_cut_mask == 0x0Fu) ||
                    (in->oem_fuel_cut_mask == 0x0Fu) ||
                    ((tel->status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u);

    k_heat = am_clampf(am_sanitize(ng_cfg->cyl4_heat_gain, 0.14f), 0.01f, 2.0f);
    k_cool = am_clampf(am_sanitize(ng_cfg->cyl4_cool_gain, 0.22f), 0.02f, 2.0f);

    if (effective_cut || maf_gps <= 45.0f) {
        q_in = 0.0f;
    } else {
        float iat_amp = 1.0f + 0.012f * phys_maxf(iat - 30.0f, 0.0f);
        float eth_cool = 1.0f - 0.22f * f_eth;
        q_in = k_heat * (maf_gps - 45.0f) * iat_amp * eth_cool;
    }

    h_cool = k_cool
           * am_clampf(rpm * (1.0f / 3000.0f), 0.25f, 1.85f)
           * am_clampf((112.0f - ect) * (1.0f / 24.0f), 0.25f, 1.15f);

    if (effective_cut && rpm > 1500.0f) {
        h_cool += 0.45f * am_clampf(maf_gps * (1.0f / 40.0f), 0.20f, 2.50f);
    }

    phys->cyl4_soak_idx = am_clampf((phys->cyl4_soak_idx + dt_s * q_in) / (1.0f + dt_s * h_cool),
                                    0.0f, 150.0f);

    onset   = am_clampf(am_sanitize(ng_cfg->cyl4_soak_onset, 35.0f), 5.0f, 120.0f);
    smax    = am_clampf(am_sanitize(ng_cfg->cyl4_soak_max, 85.0f), onset + 5.0f, 150.0f);
    max_ret = am_clampf(am_sanitize(ng_cfg->cyl4_max_retard_deg, -2.8f), -8.0f, 0.0f);
    soak_frac = am_clampf((phys->cyl4_soak_idx - onset) / (smax - onset), 0.0f, 1.0f);
    trim_deg = max_ret * soak_frac;
    if (ng != (AtlasModNextGenState *)0) {
        ng->cyl4_soak_trim_x100 = (int16_t)(trim_deg * 100.0f);
    }

    base_lspi = am_interp_1d(ng_cfg->lspi_rpm_axis, ng_cfg->lspi_base_map_cap_kpa, 6, rpm);
    if (in->gear == 1u || in->gear == 2u) {
        gear_adj = 30.0f;
    } else if (in->gear == 3u) {
        gear_adj = 12.0f;
    } else if (in->gear >= 5u || (in->gear == 0u && vss >= 75.0f && rpm < 3000.0f)) {
        gear_adj = -12.0f;
    } else {
        gear_adj = 0.0f;
    }
    iat_pen = 1.2f * phys_maxf(iat - 35.0f, 0.0f);
    min_floor = am_clampf(tel->baro_kpa + 18.0f, 110.0f, 140.0f);
    lspi_cap = am_clampf(base_lspi
                       + am_clampf(am_sanitize(ng_cfg->lspi_e85_bonus_kpa, 35.0f), 0.0f, 80.0f) * f_eth
                       + gear_adj - iat_pen,
                         min_floor, 420.0f);
    phys->lspi_cap_kpa = lspi_cap;

    if (rpm < 3650.0f) {
        if (tel->boost_cap_kpa > lspi_cap) {
            tel->boost_cap_kpa = lspi_cap;
            phys->state_flags |= AM_PHYS_FLG_LSPI_CAP;
        }
        if ((in->gear >= 5u || (in->gear == 0u && vss >= 75.0f)) &&
            rpm < 3000.0f && tel->map_kpa > (lspi_cap + 8.0f) && tel->wgdc_cap_pct > 35.0f) {
            tel->wgdc_cap_pct = 35.0f;
        }
    }
}

void am_phys_control(const AtlasModConfig *cfg,
                     const AtlasModNextGenConfig *ng_cfg,
                     const AtlasModInputs *in,
                     AtlasModTelemetry *tel,
                     AtlasModNextGenState *ng,
                     AtlasModPhysicsState *phys) {
    uint32_t hz;
    float dt_s;
    if (cfg == (const AtlasModConfig *)0 || ng_cfg == (const AtlasModNextGenConfig *)0 ||
        in == (const AtlasModInputs *)0 || tel == (AtlasModTelemetry *)0 ||
        phys == (AtlasModPhysicsState *)0) {
        return;
    }
    if (phys->magic != AM_PHYSICS_MAGIC) {
        am_phys_init(phys);
    }
    hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;
    dt_s = 1.0f / (float)hz;

    phys_update_p992_preload(cfg, ng_cfg, in, tel, phys, hz);
    phys_update_turbo_twin(ng_cfg, in, tel, phys);
    phys_update_cyl4_and_lspi(ng_cfg, in, tel, ng, phys, dt_s);
}

void am_phys_post_arbitrate(const AtlasModConfig *cfg,
                            const AtlasModNextGenConfig *ng_cfg,
                            const AtlasModInputs *in,
                            AtlasModTelemetry *tel,
                            AtlasModPhysicsState *phys) {
    uint32_t hz;
    float dt_s;
    if (tel == (AtlasModTelemetry *)0 || phys == (AtlasModPhysicsState *)0) return;

    /* H-01 fix: preload drain universally dominates EVERY DBW override producer (ALS/Auto-Blip/RI)! */
    if (phys->preload_drain_active != 0u) {
        tel->dbw_override_pct = 0.0f;
        tel->status_flags &= ~AM_STAT_PRELOAD_ACTIVE;
        tel->status_flags |= AM_STAT_FUEL_CUT_REQ;
    }

    /* Hard safety invariant: open-DBW preload can NEVER survive without active normal-mode fuel cut! */
    if (phys->preload_active != 0u || phys->preload_phase == AM_PRELOAD_OPEN_DBW) {
        if ((tel->status_flags & AM_STAT_FUEL_CUT_REQ) == 0u ||
            tel->active_mode != AM_MODE_NORMAL ||
            tel->fault_flags != 0u) {
            int was_open = (phys->preload_phase == AM_PRELOAD_OPEN_DBW);
            phys->preload_active = 0u;
            phys->preload_phase = AM_PRELOAD_IDLE;
            phys->preload_ticks_rem = 0u;
            phys->preload_dbw_pct = 0.0f;
            tel->dbw_override_pct = 0.0f;
            tel->status_flags &= ~AM_STAT_PRELOAD_ACTIVE;
            if (was_open) {
                phys->preload_drain_active = 1u;
                tel->status_flags |= AM_STAT_FUEL_CUT_REQ;
            }
        }
    }

    /* H-05 fix: run X-Tau wall-film observer AFTER final safety arbitration & effective cut check! */
    if (cfg != (const AtlasModConfig *)0 && ng_cfg != (const AtlasModNextGenConfig *)0 &&
        in != (const AtlasModInputs *)0) {
        hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;
        dt_s = 1.0f / (float)hz;
        phys_update_xtau_observer_post(ng_cfg, in, (const AtlasModRuntime *)0, tel, phys, dt_s);
    }
}

float am_phys_eval_base_ipw(const AtlasModConfig *cfg,
                            const AtlasModNextGenConfig *ng_cfg,
                            const AtlasModInputs *in,
                            const AtlasModTelemetry *tel,
                            const AtlasModRttRam *rtt,
                            const AtlasModPhysicsState *phys,
                            float oem_ipw_us,
                            float oem_lo,
                            float oem_hi) {
    float lo = am_sanitize(oem_lo, 0.0f);
    float hi = am_sanitize(oem_hi, 131072.0f);
    float base_us = am_eval_ipw(cfg, in, tel, rtt, oem_ipw_us, lo, hi);
    if (hi < lo) hi = lo;
    if (base_us <= 0.0f || ng_cfg == (const AtlasModNextGenConfig *)0 ||
        phys == (const AtlasModPhysicsState *)0 ||
        (ng_cfg->ng_feature_mask & AM_NG_ID_XTAU_FUEL) == 0u) {
        return base_us;
    }
    /* M2 fix: multiply directly by observer's already-clamped xtau_mult (exact conservation!) */
    return am_clampf(phys_maxf(0.0f, base_us * am_sanitize(phys->xtau_mult, 1.0f)), lo, hi);
}

float am_phys_eval_final_ipw(const AtlasModConfig *cfg,
                             const AtlasModNextGenConfig *ng_cfg,
                             const AtlasModInputs *in,
                             const AtlasModTelemetry *tel,
                             AtlasModPhysicsState *phys,
                             float eff_pw_us,
                             float oem_lo,
                             float oem_hi) {
    float lo = am_sanitize(oem_lo, 0.0f);
    float hi = am_sanitize(oem_hi, 65279.0f);
    float pw_us = am_sanitize(eff_pw_us, 0.0f);
    float spwa_us = 0.0f;
    float ddt_us = 0.0f;
    float vbatt;

    if (hi < lo) hi = lo;
    if (tel != (const AtlasModTelemetry *)0 &&
        (tel->status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u) {
        if (phys != (AtlasModPhysicsState *)0) phys->id_last_adder_us = 0.0f;
        return 0.0f;
    }
    if (pw_us <= 0.0f || cfg == (const AtlasModConfig *)0 ||
        ng_cfg == (const AtlasModNextGenConfig *)0 ||
        tel == (const AtlasModTelemetry *)0 ||
        (ng_cfg->ng_feature_mask & AM_NG_ID_XTAU_FUEL) == 0u) {
        if (phys != (AtlasModPhysicsState *)0) phys->id_last_adder_us = 0.0f;
        return am_clampf(pw_us, lo, hi);
    }

    /* M3 fix: evaluate SPWA on FINAL post-multiplier effective pulse width (< 2000 us knee)! */
    if (pw_us > 50.0f && pw_us < ng_cfg->id_spwa_pw_axis_us[7]) {
        float dp_scale = 1.0f;
        float ramp = (pw_us < ng_cfg->id_spwa_pw_axis_us[0])
                   ? (pw_us / phys_maxf(ng_cfg->id_spwa_pw_axis_us[0], 100.0f))
                   : 1.0f;
        if ((tel->status_flags & AM_STAT_FP_COMP_ACTIVE) != 0u && cfg->fp_ref_diff_kpa > 100.0f) {
            dp_scale = am_clampf(tel->diff_fp_kpa / cfg->fp_ref_diff_kpa, 0.75f, 1.30f);
        }
        spwa_us = am_interp_1d(ng_cfg->id_spwa_pw_axis_us, ng_cfg->id_spwa_adder_us, 8, pw_us)
                * ramp * dp_scale;
        spwa_us = am_clampf(spwa_us, 0.0f, 350.0f);
    }

    /* M3 fix: evaluate 2D dDT(V_batt, dP - dP_ref) in unscaled us at final injector output! */
    if ((tel->status_flags & AM_STAT_FP_COMP_ACTIVE) != 0u &&
        tel->diff_fp_kpa > 120.0f && cfg->fp_ref_diff_kpa > 100.0f) {
        vbatt = (in != (const AtlasModInputs *)0 && am_is_finite(in->vbatt_v) && in->vbatt_v >= 5.0f)
              ? am_clampf(in->vbatt_v, 6.5f, 18.0f)
              : 14.0f;
        ddt_us = am_sanitize(ng_cfg->id_dt_dp_gain_us_per_kpa, 0.95f)
               * (tel->diff_fp_kpa - cfg->fp_ref_diff_kpa)
               * (8.0f / am_clampf(vbatt - 6.0f, 3.0f, 11.0f));
        ddt_us = am_clampf(ddt_us, -350.0f, 450.0f);
    }

    if (phys != (AtlasModPhysicsState *)0) {
        phys->id_last_adder_us = spwa_us + ddt_us;
    }
    return am_clampf(phys_maxf(0.0f, pw_us + spwa_us + ddt_us), lo, hi);
}

float am_phys_eval_ipw(const AtlasModConfig *cfg,
                       const AtlasModNextGenConfig *ng_cfg,
                       const AtlasModInputs *in,
                       const AtlasModTelemetry *tel,
                       const AtlasModRttRam *rtt,
                       AtlasModPhysicsState *phys,
                       float oem_ipw_us,
                       float oem_lo,
                       float oem_hi) {
    float base_us = am_phys_eval_base_ipw(cfg, ng_cfg, in, tel, rtt, phys, oem_ipw_us, oem_lo, oem_hi);
    if (base_us <= 0.0f) {
        if (phys != (AtlasModPhysicsState *)0) phys->id_last_adder_us = 0.0f;
        return 0.0f;
    }
    return am_phys_eval_final_ipw(cfg, ng_cfg, in, tel, phys, base_us, oem_lo, oem_hi);
}

float am_phys_eval_tipin(const AtlasModConfig *cfg,
                         const AtlasModNextGenConfig *ng_cfg,
                         const AtlasModTelemetry *tel,
                         float oem_tipin_ms) {
    if (tel != (const AtlasModTelemetry *)0 &&
        (tel->status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u) {
        return 0.0f;
    }
    if (ng_cfg != (const AtlasModNextGenConfig *)0 &&
        (ng_cfg->ng_feature_mask & AM_NG_ID_XTAU_FUEL) != 0u &&
        ng_cfg->xtau_replace_oem_tipin != 0u) {
        return 0.0f;
    }
    return am_eval_tipin(cfg, tel, oem_tipin_ms);
}

float am_phys_eval_wgdc(const AtlasModConfig *cfg,
                        const AtlasModNextGenConfig *ng_cfg,
                        const AtlasModInputs *in,
                        const AtlasModTelemetry *tel,
                        const AtlasModRttRam *rtt,
                        float oem_wgdc_pct,
                        int is_max_table) {
    float wgdc = am_eval_wgdc(cfg, in, tel, rtt, oem_wgdc_pct, is_max_table);
    if (ng_cfg != (const AtlasModNextGenConfig *)0 &&
        tel != (const AtlasModTelemetry *)0 &&
        (tel->status_flags & AM_STAT_PRELOAD_ACTIVE) != 0u &&
        tel->wgdc_cap_pct > 0.0f) {
        float hold = am_clampf(am_sanitize(ng_cfg->preload_wgdc_hold_pct, 68.0f), 0.0f, 95.0f);
        if (hold > tel->wgdc_cap_pct) hold = tel->wgdc_cap_pct;
        if (wgdc < hold) wgdc = hold;
    }
    return am_clampf(wgdc, 0.0f, 100.0f);
}
