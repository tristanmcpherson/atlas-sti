#include "atlasmod_engine.h"
#include "atlasmod_math.h"

static uint8_t detect_cruise_button_edge(const AtlasModInputs *in, const AtlasModRuntime *rt) {
    if (in->sw_cruise_set != 0u && rt->prev_cruise_set == 0u) return 1u;
    if (in->sw_cruise_res != 0u && rt->prev_cruise_res == 0u) return 2u;
    if (in->sw_cruise_cancel != 0u && rt->prev_cruise_cancel == 0u) return 3u;
    return 0u;
}

void am_mapswitch_update(const AtlasModConfig *cfg, const AtlasModInputs *in,
                         AtlasModRuntime *rt, AtlasModTelemetry *tel) {
    uint8_t prev_slot = rt->active_slot;
    uint32_t hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;

    /* 1. Anti-Theft Cruise PIN Immobilizer */
    if ((cfg->feature_mask & AM_FEAT_VALET_PIN) != 0u && cfg->pin_length > 0u) {
        if (rt->pin_unlocked == 0u) {
            uint8_t btn = detect_cruise_button_edge(in, rt);
            if (btn != 0u) {
                uint8_t expect = cfg->pin_code[rt->pin_step];
                if (btn == expect) {
                    rt->pin_step++;
                    if (rt->pin_step >= cfg->pin_length || rt->pin_step >= 4u) {
                        rt->pin_unlocked = 1u;
                        rt->pin_step = 0u;
                        rt->map_feedback_ticks = am_ms_to_ticks(1000u, hz);
                    }
                } else {
                    rt->pin_step = 0u;
                }
            }
            if (rt->pin_unlocked == 0u) {
                tel->status_flags |= (AM_STAT_PIN_LOCKED | AM_STAT_CEL_BLINK_REQ);
                tel->active_mode = AM_MODE_PIN_LOCKED;
                tel->pin_unlocked = 0u;
            } else {
                tel->pin_unlocked = 1u;
            }
        } else {
            tel->pin_unlocked = 1u;
        }
    } else {
        rt->pin_unlocked = 1u;
        tel->pin_unlocked = 1u;
    }

    /* 2. Multi-Map Switching */
    if ((cfg->feature_mask & AM_FEAT_MAP_SWITCH) != 0u) {
        switch (cfg->map_switch_source) {
            case AM_MAPSW_SIDRIVE:
                if (in->vss_kph <= 2.0f && in->sw_brake != 0u && in->sw_cruise_set != 0u &&
                    in->sw_defogger != 0u && rt->prev_defogger == 0u) {
                    rt->active_slot = (rt->active_slot == 3u) ? (in->si_drive < 3u ? in->si_drive : 1u) : 3u;
                } else if (rt->active_slot != 3u) {
                    rt->active_slot = (in->si_drive < 3u) ? in->si_drive : 1u;
                }
                break;

            case AM_MAPSW_CRUISE:
                if (in->sw_cruise_main == 0u && in->sw_clutch == 0u) {
                    if (in->sw_cruise_res != 0u && rt->prev_cruise_res == 0u) {
                        rt->active_slot = (uint8_t)((rt->active_slot + 1u) % AM_MAP_SLOTS);
                    } else if (in->sw_cruise_set != 0u && rt->prev_cruise_set == 0u) {
                        rt->active_slot = (uint8_t)((rt->active_slot + AM_MAP_SLOTS - 1u) % AM_MAP_SLOTS);
                    } else if (in->sw_cruise_cancel != 0u && rt->prev_cruise_cancel == 0u) {
                        rt->active_slot = cfg->default_slot < AM_MAP_SLOTS ? cfg->default_slot : 0u;
                    }
                }
                break;

            case AM_MAPSW_DEFOGGER:
                if (in->sw_defogger != 0u && rt->prev_defogger == 0u) {
                    rt->active_slot = (rt->active_slot == 0u) ? 1u : 0u;
                }
                break;

            default:
                break;
        }

        if (rt->active_slot != prev_slot) {
            rt->map_feedback_ticks = am_ms_to_ticks(1500u, hz);
        }

        if (rt->active_slot < AM_MAP_SLOTS) {
            const AtlasModMapSlot *slot = &cfg->slots[rt->active_slot];
            if (tel->boost_cap_kpa > slot->boost_cap_kpa) {
                tel->boost_cap_kpa = slot->boost_cap_kpa;
            }
            if (tel->wgdc_cap_pct > slot->wgdc_cap_pct) {
                tel->wgdc_cap_pct = slot->wgdc_cap_pct;
            }
            tel->timing_delta_deg += slot->timing_offset_deg;
            if (tel->dbw_cap_pct > slot->dbw_cap_pct) {
                tel->dbw_cap_pct = slot->dbw_cap_pct;
            }
            if (tel->active_rev_cut_rpm > slot->rev_limit_rpm) {
                tel->active_rev_cut_rpm = slot->rev_limit_rpm;
                tel->active_rev_resume_rpm = slot->rev_limit_rpm - 150.0f;
            }
            if (slot->valet_flag != 0u) {
                tel->status_flags |= AM_STAT_VALET_ACTIVE;
                if (tel->active_mode == AM_MODE_NORMAL) {
                    tel->active_mode = AM_MODE_VALET;
                }
            }
        }
    }

    tel->active_map_slot = rt->active_slot;

    if (rt->map_feedback_ticks > 0u) {
        rt->map_feedback_ticks--;
        if (cfg->feedback_mode == AM_FEEDBACK_CEL) {
            tel->status_flags |= AM_STAT_CEL_BLINK_REQ;
        } else if (cfg->feedback_mode == AM_FEEDBACK_TACH) {
            tel->tach_override_rpm = (float)(rt->active_slot + 1u) * 1000.0f;
        }
    }

    /* 3. Boost-by-Gear & Per-Gear Rev Limiter (100% kPa!) */
    if ((cfg->feature_mask & AM_FEAT_BOOST_BY_GEAR) != 0u &&
        in->gear >= 1u && in->gear <= AM_GEARS) {
        uint8_t g = (uint8_t)(in->gear - 1u);
        if (tel->boost_cap_kpa > cfg->gear_boost_cap_kpa[g]) {
            tel->boost_cap_kpa = cfg->gear_boost_cap_kpa[g];
        }
        if (tel->wgdc_cap_pct > cfg->gear_wgdc_cap_pct[g]) {
            tel->wgdc_cap_pct = cfg->gear_wgdc_cap_pct[g];
        }
        if (tel->active_rev_cut_rpm > cfg->gear_rev_limit_rpm[g]) {
            tel->active_rev_cut_rpm = cfg->gear_rev_limit_rpm[g];
            tel->active_rev_resume_rpm = cfg->gear_rev_limit_rpm[g] - 150.0f;
        }
    }

    /* 4. Wheel-Speed Accel-Rate Traction Boost Trim (100% kPa!) */
    tel->traction_boost_trim_kpa = 0.0f;
    {
        uint32_t dt_ticks = tel->tick_counter - rt->prev_tick_vss_sample;
        uint32_t win_ticks = am_ms_to_ticks(50u, hz);
        if (dt_ticks >= win_ticks) {
            float dt_s = (float)dt_ticks / (float)hz;
            float accel = (in->vss_kph - rt->prev_vss_kph) / dt_s;
            tel->accel_rate_kph_s = accel;
            rt->prev_vss_kph = in->vss_kph;
            rt->prev_tick_vss_sample = tel->tick_counter;
        }
        if ((cfg->feature_mask & AM_FEAT_TRACTION_TRIM) != 0u &&
            in->vss_kph >= 12.0f && in->throttle_pct >= 50.0f &&
            tel->accel_rate_kph_s > cfg->traction_max_accel_kph_s) {
            float excess = tel->accel_rate_kph_s - cfg->traction_max_accel_kph_s;
            tel->traction_boost_trim_kpa = am_clampf(excess * cfg->traction_gain_kpa,
                                                     0.0f, cfg->traction_max_pull_kpa);
            tel->status_flags |= AM_STAT_TRACTION_ACTIVE;
        }
    }
}
