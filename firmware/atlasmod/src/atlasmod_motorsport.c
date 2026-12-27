#include "atlasmod_engine.h"
#include "atlasmod_physics.h"
#include "atlasmod_math.h"

static void apply_cut_mode(uint8_t mode, float rpm, float cut_rpm, float hyst_rpm,
                           AtlasModTelemetry *tel) {
    /* Guard against any invalid/zero cut target (H4 hard safety floor) */
    if (!am_is_finite(cut_rpm) || cut_rpm < 2000.0f) return;
    if (tel->active_rev_cut_rpm > cut_rpm) {
        tel->active_rev_cut_rpm = cut_rpm;
        tel->active_rev_resume_rpm = cut_rpm - hyst_rpm;
    }
    if (rpm >= cut_rpm) {
        if (mode == AM_CUT_TIMING_RETARD) {
            tel->status_flags |= AM_STAT_TIMING_RETARD_CUT;
        } else if (mode == AM_CUT_HYBRID) {
            tel->status_flags |= (AM_STAT_TIMING_RETARD_CUT | AM_STAT_FUEL_CUT_REQ);
        } else {
            tel->status_flags |= AM_STAT_FUEL_CUT_REQ;
        }
    }
}

static uint8_t read_trigger(const AtlasModInputs *in, uint8_t trig) {
    if (trig == 0u) return in->sw_cruise_set;
    if (trig == 1u) return in->sw_cruise_res;
    return in->sw_defogger;
}

static uint8_t read_aux_trigger(const AtlasModConfig *cfg, const AtlasModInputs *in, uint8_t trig) {
    if (trig == 0u) return in->sw_defogger;
    switch (cfg->in_aux_switch) {
        case AM_IN_TGV_L:   return (in->v_tgv_l > 2.5f) ? 1u : 0u;
        case AM_IN_TGV_R:   return (in->v_tgv_r > 2.5f) ? 1u : 0u;
        case AM_IN_REAR_O2: return (in->v_rear_o2 > 2.5f) ? 1u : 0u;
        case AM_IN_SEC_AIR: return (in->v_sec_air > 2.5f) ? 1u : 0u;
        default:            return 0u;
    }
}

/* Strict Exclusive Priority Arbitration:
 * PIN_LOCKED > FAILSAFE_CUT > VALET > LAUNCH > FFS > ROLLING > ALS > AUTOBLIP > RI > BURBLE
 */
void am_motorsport_update(const AtlasModConfig *cfg, const AtlasModInputs *in,
                          AtlasModRuntime *rt, AtlasModTelemetry *tel) {
    uint32_t hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;
    /* H-02 fix: share centralized plausibility screening (RPM, MAP, Baro, IAT, ECT, VSS<=340, TPS, Pedal) */
    int inputs_valid = am_inputs_plausible_dbw(in);
    int locked_out = (!inputs_valid) ||
                     (tel->active_mode != AM_MODE_NORMAL) ||
                     ((tel->fault_flags & (AM_FAULT_FP_LOW_ACTIVE | AM_FAULT_FP_LOW_LATCHED |
                                           AM_FAULT_OVERHEAT_ECT | AM_FAULT_OVERHEAT_IAT |
                                           AM_FAULT_OIL_PRESSURE | AM_FAULT_MAP_SENSOR |
                                           AM_FAULT_MAP_OVERBOOST | AM_FAULT_KNOCK_SEVERE |
                                           AM_FAULT_WB_LEAN)) != 0u);

    if (rt->live_launch_rpm < cfg->lc_rpm_min || rt->live_launch_rpm > cfg->lc_rpm_max) {
        rt->live_launch_rpm = cfg->lc_rpm_default;
    }
    tel->launch_rpm_target = rt->live_launch_rpm;

    /* Always service ALS cooldown timer */
    if (rt->als_cooldown_ticks > 0u) {
        rt->als_cooldown_ticks--;
    }
    tel->als_cooldown_sec = (uint8_t)(rt->als_cooldown_ticks / hz);

    if (locked_out) {
        rt->ffs_armed = 0u;
        rt->ffs_latched_rpm = 0.0f;
        rt->ffs_hold_ticks = 0u;
        rt->rolling_armed = 0u;
        rt->rolling_latched_rpm = 0.0f;
        rt->rolling_hold_ticks = 0u;
        /* H-03 fix: always track button state during lockout so clearing a fault never synthesizes an edge! */
        rt->prev_rolling_btn = read_trigger(in, cfg->rolling_trigger);
        rt->autoblip_ticks = 0u;
        rt->burble_ticks = 0u;
        rt->ri_phase = 0u;
        tel->ri_phase = 0u;
        tel->ffs_rpm_target = 0.0f;
        tel->rolling_rpm_target = 0.0f;
        return;
    }

    /* 1. Launch Control (2-Step) + Live Cruise RES+/SET- RPM Adjust */
    if ((cfg->feature_mask & AM_FEAT_LAUNCH_CONTROL) != 0u) {
        if (cfg->lc_cruise_adjust != 0u && in->vss_kph <= cfg->lc_max_vss_kph &&
            in->sw_clutch != 0u && in->sw_cruise_main == 0u) {
            if (in->sw_cruise_res != 0u && rt->prev_cruise_res == 0u) {
                rt->live_launch_rpm = am_clampf(rt->live_launch_rpm + cfg->lc_rpm_step,
                                                cfg->lc_rpm_min, cfg->lc_rpm_max);
                tel->tach_override_rpm = rt->live_launch_rpm;
            } else if (in->sw_cruise_set != 0u && rt->prev_cruise_set == 0u) {
                rt->live_launch_rpm = am_clampf(rt->live_launch_rpm - cfg->lc_rpm_step,
                                                cfg->lc_rpm_min, cfg->lc_rpm_max);
                tel->tach_override_rpm = rt->live_launch_rpm;
            }
            tel->launch_rpm_target = rt->live_launch_rpm;
        }

        if (in->vss_kph <= cfg->lc_max_vss_kph &&
            in->sw_clutch != 0u &&
            in->throttle_pct >= cfg->lc_min_tps_pct) {
            tel->active_mode = AM_MODE_LAUNCH;
            tel->status_flags |= AM_STAT_LC_ACTIVE;
            rt->autoblip_ticks = 0u; /* H-04: preempt cancels any pending Auto-Blip */
            rt->prev_rolling_btn = read_trigger(in, cfg->rolling_trigger);
            apply_cut_mode(cfg->lc_cut_mode, in->rpm, rt->live_launch_rpm, cfg->lc_hyst_rpm, tel);
            if (in->rpm >= (rt->live_launch_rpm - 400.0f)) {
                tel->timing_delta_deg += cfg->lc_timing_retard_deg;
                tel->fuel_mult *= cfg->lc_fuel_mult;
            }
            return;
        }
    }

    /* 2. Flat-Foot Shifting (FFS) — H4 fix: requires qualifying rising clutch edge + explicit armed state! */
    if ((cfg->feature_mask & AM_FEAT_FLAT_FOOT_SHIFT) != 0u) {
        uint32_t max_ticks = am_ms_to_ticks(cfg->ffs_max_hold_ms, hz);
        int ffs_cond = (in->vss_kph >= cfg->ffs_min_vss_kph) &&
                       (in->sw_clutch != 0u) &&
                       (in->throttle_pct >= cfg->ffs_min_tps_pct) &&
                       (in->rpm >= cfg->ffs_min_rpm);
        if (ffs_cond) {
            if (rt->prev_clutch == 0u) {
                float dyn = in->rpm - cfg->ffs_rpm_drop;
                if (dyn < cfg->ffs_min_rpm) dyn = cfg->ffs_min_rpm;
                rt->ffs_latched_rpm = (cfg->ffs_dynamic_mode != 0u) ? dyn : cfg->ffs_fixed_rpm;
                if (rt->ffs_latched_rpm < cfg->ffs_min_rpm) rt->ffs_latched_rpm = cfg->ffs_min_rpm;
                rt->ffs_hold_ticks = 0u;
                rt->ffs_armed = 1u;
            }
            if (rt->ffs_armed != 0u && rt->ffs_latched_rpm >= cfg->ffs_min_rpm &&
                rt->ffs_hold_ticks < max_ticks) {
                rt->ffs_hold_ticks++;
                tel->active_mode = AM_MODE_FFS;
                tel->status_flags |= AM_STAT_FFS_ACTIVE;
                rt->autoblip_ticks = 0u;
                rt->prev_rolling_btn = read_trigger(in, cfg->rolling_trigger);
                tel->ffs_rpm_target = rt->ffs_latched_rpm;
                apply_cut_mode(cfg->ffs_cut_mode, in->rpm, rt->ffs_latched_rpm, cfg->ffs_hyst_rpm, tel);
                tel->timing_delta_deg += cfg->ffs_timing_retard_deg;
                tel->fuel_mult *= cfg->ffs_fuel_mult;
                return;
            } else {
                rt->ffs_armed = 0u;
                rt->ffs_latched_rpm = 0.0f;
                tel->ffs_rpm_target = 0.0f;
            }
        } else {
            rt->ffs_armed = 0u;
            rt->ffs_latched_rpm = 0.0f;
            rt->ffs_hold_ticks = 0u;
            tel->ffs_rpm_target = 0.0f;
        }
    }

    /* 3. Rolling Launch — H4 fix: requires qualifying rising button edge + explicit armed state! */
    if ((cfg->feature_mask & AM_FEAT_ROLLING_LAUNCH) != 0u) {
        uint32_t max_ticks = am_ms_to_ticks(cfg->rolling_max_ms, hz);
        uint8_t btn = read_trigger(in, cfg->rolling_trigger);
        int roll_cond = (btn != 0u) &&
                        (in->vss_kph >= cfg->rolling_min_vss_kph) &&
                        (in->throttle_pct >= cfg->rolling_min_tps_pct) &&
                        (in->rpm >= cfg->rolling_min_rpm) &&
                        (in->sw_clutch == 0u);
        if (roll_cond) {
            if (rt->prev_rolling_btn == 0u) {
                float tgt = in->rpm + cfg->rolling_rpm_offset;
                if (tgt < cfg->rolling_min_rpm) tgt = cfg->rolling_min_rpm;
                rt->rolling_latched_rpm = tgt;
                rt->rolling_hold_ticks = 0u;
                rt->rolling_armed = 1u;
            }
            rt->prev_rolling_btn = btn;
            if (rt->rolling_armed != 0u && rt->rolling_latched_rpm >= cfg->rolling_min_rpm &&
                rt->rolling_hold_ticks < max_ticks) {
                rt->rolling_hold_ticks++;
                tel->active_mode = AM_MODE_ROLLING_LAUNCH;
                tel->status_flags |= AM_STAT_ROLLING_ACTIVE;
                rt->autoblip_ticks = 0u;
                tel->rolling_rpm_target = rt->rolling_latched_rpm;
                apply_cut_mode(cfg->rolling_cut_mode, in->rpm, rt->rolling_latched_rpm,
                               cfg->rolling_hyst_rpm, tel);
                tel->timing_delta_deg += cfg->rolling_timing_retard_deg;
                tel->fuel_mult *= cfg->rolling_fuel_mult;
                return;
            } else {
                rt->rolling_armed = 0u;
                rt->rolling_latched_rpm = 0.0f;
                tel->rolling_rpm_target = 0.0f;
            }
        } else {
            rt->rolling_armed = 0u;
            rt->rolling_latched_rpm = 0.0f;
            rt->rolling_hold_ticks = 0u;
            tel->rolling_rpm_target = 0.0f;
            rt->prev_rolling_btn = btn;
        }
    }

    /* 4. Rally Anti-Lag (ALS) — M2 fix: preserves accumulated thermal exposure across brief dropouts! */
    if ((cfg->feature_mask & AM_FEAT_ANTI_LAG) != 0u) {
        uint32_t max_ticks = am_ms_to_ticks(cfg->als_max_active_ms, hz);
        uint8_t sw = read_aux_trigger(cfg, in, cfg->als_trigger);
        int als_cond = (sw != 0u) &&
                       (rt->als_cooldown_ticks == 0u) &&
                       (in->vss_kph >= cfg->als_min_vss_kph) &&
                       (in->sw_neutral == 0u) &&
                       (in->rpm >= cfg->als_min_rpm) &&
                       (in->pedal_pct <= cfg->als_max_tps_pct) &&
                       (in->ect_c <= cfg->als_max_ect_c);
        if (als_cond) {
            rt->als_active_ticks++;
            if (rt->als_active_ticks > max_ticks) {
                rt->als_cooldown_ticks = am_ms_to_ticks(cfg->als_cooldown_ms, hz);
                rt->als_active_ticks = 0u;
            } else {
                tel->active_mode = AM_MODE_ALS;
                tel->status_flags |= AM_STAT_ALS_ACTIVE;
                rt->autoblip_ticks = 0u; /* H-04 fix: ALS preemption cancels Auto-Blip cleanly! */
                if (tel->dbw_override_pct < cfg->als_dbw_crack_pct) {
                    tel->dbw_override_pct = cfg->als_dbw_crack_pct;
                }
                tel->timing_delta_deg += cfg->als_timing_retard_deg;
                tel->fuel_mult *= cfg->als_fuel_mult;
                if ((tel->tick_counter & 1u) != 0u) {
                    tel->status_flags |= AM_STAT_TIMING_RETARD_CUT;
                }
                return;
            }
        } else {
            /* Gradual thermal decay (1 tick cooled per 2 inactive ticks) prevents 1-tick cooldown bypass! */
            if (rt->als_active_ticks > 0u && ((tel->tick_counter & 1u) == 0u)) {
                rt->als_active_ticks--;
            }
        }
    }

    /* 5. Auto-Blip — H5 fix: re-evaluate EVERY safety permit on EVERY tick of the pulse! */
    if ((cfg->feature_mask & AM_FEAT_AUTO_BLIP) != 0u) {
        uint8_t mode_bit = (in->si_drive < 3u) ? (uint8_t)(1u << in->si_drive) : 0u;
        int mode_allowed = ((cfg->blip_mode_mask & mode_bit) != 0u);
        int brake_ok = (cfg->blip_require_brake == 0u) || (in->sw_brake != 0u);
        int permits_ok = mode_allowed && brake_ok &&
                         (in->sw_clutch != 0u) &&
                         (in->vss_kph >= cfg->blip_min_vss_kph) &&
                         (in->rpm >= cfg->blip_min_rpm && in->rpm <= cfg->blip_max_rpm) &&
                         (in->pedal_pct <= cfg->blip_max_tps_pct);
        if (permits_ok && rt->prev_clutch == 0u) {
            rt->autoblip_ticks = am_ms_to_ticks(cfg->blip_duration_ms, hz);
        }
        if (rt->autoblip_ticks > 0u) {
            if (!permits_ok) {
                /* Cancel immediately on brake release, over-RPM, speed drop, mode change, or pedal press! */
                rt->autoblip_ticks = 0u;
            } else {
                float extra = ((in->rpm - cfg->blip_min_rpm) / 1000.0f) * cfg->blip_rpm_gain_pct;
                float cmd = am_clampf(cfg->blip_base_dbw_pct + extra, 10.0f, 60.0f);
                rt->autoblip_ticks--;
                tel->active_mode = AM_MODE_AUTOBLIP;
                tel->status_flags |= AM_STAT_AUTOBLIP_ACTIVE;
                if (tel->dbw_override_pct < cmd) tel->dbw_override_pct = cmd;
                return;
            }
        }
    }

    /* 6. Rotational Idle (Disabled by default until crank-synchronized cylinder omission is wired!) */
    if ((cfg->feature_mask & AM_FEAT_ROTATIONAL_IDLE) != 0u) {
        static const uint8_t kOrder[4] = { 1u, 3u, 2u, 4u };
        uint32_t qual_ticks = am_ms_to_ticks(cfg->ri_qualify_ms, hz);
        uint32_t max_ticks = am_ms_to_ticks(cfg->ri_max_active_ms, hz);
        uint8_t sw = read_aux_trigger(cfg, in, cfg->ri_trigger);
        int cadence_ok = (cfg->ri_cadence == 5u || cfg->ri_cadence == 9u || cfg->ri_cadence == 13u);
        int permits_ok = cadence_ok &&
                         (in->vss_kph <= 1.5f) &&
                         (in->sw_neutral != 0u) &&
                         (in->sw_brake != 0u) &&
                         (in->pedal_pct <= 2.0f) &&
                         (in->ect_c >= cfg->ri_min_ect_c && in->ect_c <= cfg->ri_max_ect_c) &&
                         (in->rpm >= (cfg->ri_target_rpm - 100.0f) &&
                          in->rpm <= (cfg->ri_target_rpm + 300.0f));
        if (!permits_ok) {
            rt->ri_phase = 0u;
            rt->ri_qualify_ticks = 0u;
            rt->ri_active_ticks = 0u;
        } else if (sw == 0u) {
            rt->ri_active_ticks = 0u;
            if (rt->ri_phase == 0u) rt->ri_phase = 1u;
            if (rt->ri_phase == 1u) {
                rt->ri_qualify_ticks++;
                if (rt->ri_qualify_ticks >= qual_ticks) rt->ri_phase = 2u;
            } else {
                rt->ri_phase = 2u;
            }
        } else {
            if (rt->ri_phase == 2u && rt->ri_prev_sw == 0u) {
                rt->ri_phase = 3u;
                rt->ri_active_ticks = 0u;
            } else if (rt->ri_phase < 3u) {
                rt->ri_phase = 0u;
            }
            if (rt->ri_phase >= 3u) {
                rt->ri_active_ticks++;
                if (rt->ri_active_ticks > max_ticks) {
                    rt->ri_phase = 0u;
                } else {
                    if (rt->ri_phase == 3u && in->rpm >= (cfg->ri_target_rpm + 25.0f)) {
                        rt->ri_phase = 4u;
                        rt->ri_events_since_omit = 0u;
                    } else if (rt->ri_phase == 4u && in->rpm <= (cfg->ri_target_rpm - 25.0f)) {
                        rt->ri_phase = 3u;
                    }
                    if (rt->ri_phase == 4u) {
                        uint8_t cur_cyl = kOrder[rt->ri_cyl_idx & 3u];
                        rt->ri_cyl_idx = (uint8_t)((rt->ri_cyl_idx + 1u) & 3u);
                        tel->active_mode = AM_MODE_ROTATIONAL_IDLE;
                        tel->status_flags |= AM_STAT_RI_ACTIVE;
                        if (tel->dbw_override_pct < cfg->ri_dbw_bypass_pct) {
                            tel->dbw_override_pct = cfg->ri_dbw_bypass_pct;
                        }
                        if (rt->ri_events_since_omit + 1u >= cfg->ri_cadence &&
                            cur_cyl == rt->ri_next_cyl) {
                            tel->ri_omit_active = 1u;
                            rt->ri_omit_cyl_idx = (uint8_t)((cur_cyl - 1u) & 3u);
                            rt->ri_events_since_omit = 0u;
                            if (rt->ri_next_cyl == 1u) rt->ri_next_cyl = 3u;
                            else if (rt->ri_next_cyl == 3u) rt->ri_next_cyl = 2u;
                            else if (rt->ri_next_cyl == 2u) rt->ri_next_cyl = 4u;
                            else rt->ri_next_cyl = 1u;
                        } else {
                            rt->ri_events_since_omit++;
                        }
                        rt->ri_prev_sw = sw;
                        tel->ri_phase = rt->ri_phase;
                        return;
                    }
                }
            }
        }
        rt->ri_prev_sw = sw;
        tel->ri_phase = rt->ri_phase;
    }

    /* 7. Overrun Burble — M2 fix: requires genuine moving overrun (vss >= 10 kph & not neutral)! */
    if ((cfg->feature_mask & AM_FEAT_BURBLE) != 0u) {
        uint32_t max_ticks = am_ms_to_ticks(cfg->burble_max_ms, hz);
        int burble_cond = (in->vss_kph >= 10.0f) &&
                          (in->sw_neutral == 0u) &&
                          (in->rpm >= cfg->burble_min_rpm && in->rpm <= cfg->burble_max_rpm) &&
                          (in->pedal_pct <= cfg->burble_max_tps_pct) &&
                          (in->ect_c >= cfg->burble_min_ect_c) &&
                          (in->sw_clutch == 0u);
        if (burble_cond) {
            if (rt->burble_ticks < max_ticks) {
                rt->burble_ticks++;
                tel->active_mode = AM_MODE_BURBLE;
                tel->status_flags |= AM_STAT_BURBLE_ACTIVE;
                tel->timing_delta_deg += cfg->burble_timing_deg;
                tel->fuel_mult *= cfg->burble_fuel_mult;
            }
        } else {
            rt->burble_ticks = 0u;
        }
    }
}
