#include "atlasmod_hud.h"
#include "atlasmod_math.h"

static float hud_clamp_clean(float v, float fallback, float lo, float hi) {
    return am_clampf(am_sanitize(v, fallback), lo, hi);
}

static uint16_t clamp_tach_u14(float rpm_val) {
    float clean = hud_clamp_clean(rpm_val, 0.0f, 0.0f, (float)AM_HUD_TACH_MAX_RPM);
    return (uint16_t)((uint32_t)(clean + 0.5f) & 0x3FFFu);
}

static uint8_t encode_mfd_boost_byte(float baro_kpa, float display_psi) {
    /* Verified 2015 STI OEM MFD encoding (0x014BA6 & 0x014EA6):
     *   0x361[3] baro_raw = round((baro_mmHg - 100.0) / 3.0)
     *   MFD baro_mfd_mmHg = 100.0 + 3.0 * baro_raw
     *   0x360[4] mfd_raw  = round((baro_mfd_mmHg + display_psi * 51.71493) / 15.0)
     * Bounded to [-14.5, +15.0] psi (physical MFD peak-hold interaction remains bench-pending).
     */
    float baro_mmhg = hud_clamp_clean(baro_kpa, 101.325f, 55.0f, 115.0f) * 7.50061683f;
    float psi = hud_clamp_clean(display_psi, 0.0f, -14.5f, 15.0f);
    int baro_raw = (int)hud_clamp_clean((baro_mmhg - 100.0f) * (1.0f / 3.0f) + 0.5f, 220.0f, 0.0f, 255.0f);
    float target_mmhg = (100.0f + 3.0f * (float)baro_raw) + psi * 51.71493f;
    return (uint8_t)(int)hud_clamp_clean(target_mmhg * (1.0f / 15.0f) + 0.5f, 0.0f, 0.0f, 255.0f);
}

static void trigger_page_feedback(uint8_t gear_enable,
                                  float ethanol_pct,
                                  uint16_t t100ms,
                                  int stationary_safe,
                                  AtlasModHudState *hud) {
    if (gear_enable != 0u) {
        if (hud->active_page >= 1u && hud->active_page <= 5u) {
            hud->gear_latched_digit = hud->active_page;
            hud->gear_flash_ticks = (uint16_t)(t100ms * 12u);
            hud->arrow_wink_ticks = 0u;
        } else {
            hud->gear_flash_ticks = 0u;
            hud->arrow_wink_ticks = (uint8_t)((t100ms * 4u > 250u) ? 250u : (t100ms * 4u));
        }
    }
    if (hud->active_page == (uint8_t)AM_HUD_PAGE_ETHANOL && stationary_safe) {
        hud->tach_latched_u14 = clamp_tach_u14(ethanol_pct * 100.0f);
        hud->tach_sweep_ticks = (uint16_t)(t100ms * 15u);
    }
}

void am_hud_init(const AtlasModNextGenConfig *ng_cfg, AtlasModHudState *hud) {
    uint8_t *b = (uint8_t *)hud;
    uint32_t i;
    if (hud == (AtlasModHudState *)0) return;
    for (i = 0u; i < (uint32_t)sizeof(*hud); ++i) b[i] = 0u;
    hud->magic = AM_HUD_MAGIC;
    if (ng_cfg != (const AtlasModNextGenConfig *)0 &&
        ng_cfg->hud_default_page < (uint8_t)AM_HUD_PAGE_COUNT) {
        hud->active_page = ng_cfg->hud_default_page;
    }
    hud->effective_page = hud->active_page;
}

void am_hud_tick(const AtlasModConfig *cfg,
                 const AtlasModNextGenConfig *ng_cfg,
                 const AtlasModInputs *in,
                 const AtlasModCanMailbox *can_mb,
                 const AtlasModRuntime *rt,
                 const AtlasModTelemetry *tel,
                 AtlasModHudState *hud) {
    uint32_t hz;
    uint16_t t100ms;
    uint8_t sw_defog, sw_clutch, eff_page;
    int rpm_valid, vss_valid, pedal_valid, stationary_safe, defog_conflict;
    uint16_t next_tach_cmd = 0u, next_mfd_cmd = 0u;
    uint8_t next_gear_cmd = 0u, next_mil_cmd = 0u;
    float rpm, pedal, fbkc;

    if (hud == (AtlasModHudState *)0 || cfg == (const AtlasModConfig *)0 ||
        ng_cfg == (const AtlasModNextGenConfig *)0 || in == (const AtlasModInputs *)0 ||
        tel == (const AtlasModTelemetry *)0) {
        return;
    }

    if (hud->magic != AM_HUD_MAGIC) {
        am_hud_init(ng_cfg, hud);
    }

    if ((ng_cfg->ng_feature_mask & AM_NG_GHOST_HUD) == 0u) {
        hud->tx_fresh_budget = 0u;
        hud->tx_tach_cmd = 0u;
        hud->tx_mfd_cmd = 0u;
        hud->tx_gear_cmd = 0u;
        hud->tx_mil_cmd = 0u;
        hud->tach_sweep_ticks = 0u;
        hud->gear_flash_ticks = 0u;
        hud->knock_alert_ticks = 0u;
        hud->arrow_wink_ticks = 0u;
        return;
    }

    hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;
    t100ms = (uint16_t)am_ms_to_ticks(100u, hz);
    if (t100ms < 2u) t100ms = 2u;

    sw_defog = (rt != (const AtlasModRuntime *)0) ? rt->sw_defog_settled : (uint8_t)(in->sw_defogger != 0u);
    sw_clutch = (rt != (const AtlasModRuntime *)0) ? rt->sw_clutch_settled : (uint8_t)(in->sw_clutch != 0u);

    /* M1 fix: require valid finite RPM, VSS, and Pedal BEFORE considering neutral/clutch exception! */
    vss_valid = am_is_finite(in->vss_kph) && (in->vss_kph >= -1.0f && in->vss_kph < 0.5f);
    pedal_valid = am_is_finite(in->pedal_pct) && (in->pedal_pct >= -1.0f && in->pedal_pct < 3.0f);
    rpm_valid = am_is_finite(in->rpm) && (in->rpm >= -1.0f && in->rpm <= 12000.0f);
    stationary_safe = vss_valid && pedal_valid && rpm_valid &&
                      (in->rpm < 400.0f || in->sw_neutral == 1u || sw_clutch == 1u);

    rpm = rpm_valid ? in->rpm : 0.0f;
    pedal = am_is_finite(in->pedal_pct) ? in->pedal_pct : 0.0f;
    fbkc = am_sanitize(in->fbkc_deg, 0.0f);

    /* 1. CAN 0xB8 live page selector (M3 fix: works on clean zero-SRAM ECU without external bridge magic!) */
    if (can_mb != (const AtlasModCanMailbox *)0) {
        uint8_t cmd = can_mb->hud_cmd;
        if (hud->cmd_inited == 0u) {
            /* Zero-SRAM boot has cmd == 0; if an operator command arrived before tick 1, accept it only if magic==0 */
            hud->cmd_inited = 1u;
            if (can_mb->magic != 0u) {
                hud->prev_hud_cmd = cmd;
            }
        }
        if (cmd != hud->prev_hud_cmd) {
            hud->prev_hud_cmd = cmd;
            if ((cmd & AM_HUD_CMD_VALID_BIT) != 0u) {
                uint8_t op = (uint8_t)(cmd & AM_HUD_CMD_OP_MASK);
                if (op == AM_HUD_CMD_NEXT_PAGE) {
                    op = (uint8_t)((hud->active_page + 1u) % (uint8_t)AM_HUD_PAGE_COUNT);
                }
                if (op < (uint8_t)AM_HUD_PAGE_COUNT) {
                    hud->active_page = op;
                    trigger_page_feedback(ng_cfg->hud_gear_page_flash, tel->ethanol_pct,
                                          t100ms, stationary_safe, hud);
                }
            }
        }
    }

    /* 2. Quick Rear-Defogger Tap (ON -> OFF within ~40..650 ms) */
    defog_conflict = (((cfg->feature_mask & AM_FEAT_MAP_SWITCH) != 0u) &&
                      (cfg->map_switch_source == AM_MAPSW_DEFOGGER)) ||
                     (in->sw_brake != 0u && in->sw_cruise_set != 0u) ||
                     (tel->active_mode == AM_MODE_ALS) ||
                     (tel->active_mode == AM_MODE_ROTATIONAL_IDLE) ||
                     (tel->active_mode == AM_MODE_ROLLING_LAUNCH);

    if (sw_defog != 0u) {
        if (hud->prev_defogger == 0u) {
            hud->defog_on_ticks = 1u;
            hud->defog_tap_ok = defog_conflict ? 0u : 1u;
        } else {
            if (defog_conflict) hud->defog_tap_ok = 0u;
            if (hud->defog_on_ticks < 0xFFFFu) hud->defog_on_ticks++;
        }
    } else if (hud->prev_defogger != 0u) {
        uint16_t min_t = (uint16_t)((t100ms * 2u) / 5u);
        uint16_t max_t = (uint16_t)((t100ms * 13u) >> 1);
        if (min_t < 1u) min_t = 1u;
        if (hud->defog_tap_ok != 0u && !defog_conflict &&
            hud->defog_on_ticks >= min_t && hud->defog_on_ticks <= max_t) {
            hud->active_page = (uint8_t)((hud->active_page + 1u) % (uint8_t)AM_HUD_PAGE_COUNT);
            trigger_page_feedback(ng_cfg->hud_gear_page_flash, tel->ethanol_pct,
                                  t100ms, stationary_safe, hud);
        }
        hud->defog_on_ticks = 0u;
        hud->defog_tap_ok = 0u;
    }
    hud->prev_defogger = sw_defog;

    /* 3. Map-Slot Change & Live Launch-RPM / Map-Switch Tach Sweep Latching */
    if (hud->map_slot_inited == 0u) {
        hud->prev_map_slot = tel->active_map_slot;
        hud->map_slot_inited = 1u;
    } else if (tel->active_map_slot != hud->prev_map_slot && tel->active_map_slot < AM_MAP_SLOTS) {
        hud->prev_map_slot = tel->active_map_slot;
        if (ng_cfg->hud_gear_page_flash != 0u) {
            hud->gear_latched_digit = (uint8_t)(tel->active_map_slot + 1u);
            hud->gear_flash_ticks = (uint16_t)(t100ms * 12u);
        }
        if (stationary_safe) {
            hud->tach_latched_u14 = (uint16_t)((uint16_t)(tel->active_map_slot + 1u) * 1000u);
            hud->tach_sweep_ticks = (uint16_t)(t100ms * 15u);
        }
    }

    if (tel->tach_override_rpm > 0.0f && stationary_safe) {
        hud->tach_latched_u14 = clamp_tach_u14(tel->tach_override_rpm);
        hud->tach_sweep_ticks = (uint16_t)(t100ms * 15u);
    }

    if (!stationary_safe) {
        hud->tach_sweep_ticks = 0u;
    } else if (hud->tach_sweep_ticks > 0u) {
        next_tach_cmd = (uint16_t)(AM_HUD_TACH_ACTIVE | (hud->tach_latched_u14 & 0x3FFFu));
        hud->tach_sweep_ticks--;
    }

    /* 4. Center-Dash MFD Page Value & Automatic Knock-Alert Popup */
    if (ng_cfg->hud_knock_alert != 0u &&
        (((tel->fault_flags & (AM_FAULT_KNOCK_WARN | AM_FAULT_KNOCK_SEVERE)) != 0u) || (fbkc <= -1.4f))) {
        hud->knock_alert_ticks = (uint16_t)(t100ms * 20u);
    } else if (hud->knock_alert_ticks > 0u) {
        hud->knock_alert_ticks--;
    }

    eff_page = (hud->knock_alert_ticks > 0u) ? (uint8_t)AM_HUD_PAGE_KNOCK : hud->active_page;
    if (eff_page >= (uint8_t)AM_HUD_PAGE_COUNT) eff_page = (uint8_t)AM_HUD_PAGE_BOOST;
    hud->effective_page = eff_page;

    if (eff_page != (uint8_t)AM_HUD_PAGE_BOOST) {
        float psi = 0.0f;
        if (eff_page == (uint8_t)AM_HUD_PAGE_ETHANOL) {
            psi = tel->ethanol_pct * 0.1f;
        } else if (eff_page == (uint8_t)AM_HUD_PAGE_LAMBDA) {
            if (tel->wideband_lambda >= 0.50f) psi = tel->wideband_lambda * 10.0f;
        } else if (eff_page == (uint8_t)AM_HUD_PAGE_KNOCK) {
            psi = hud_clamp_clean(fbkc + am_sanitize(in->flkc_deg, 0.0f), 0.0f, -14.5f, 0.0f);
        } else if (eff_page == (uint8_t)AM_HUD_PAGE_DIFF_FP) {
            if (tel->diff_fp_kpa > 0.0f) psi = tel->diff_fp_kpa * 0.01450377f;
        } else if (eff_page == (uint8_t)AM_HUD_PAGE_IAM) {
            psi = hud_clamp_clean(in->iam, 0.0f, 0.0f, 1.0f) * 10.0f;
        }
        next_mfd_cmd = (uint16_t)(AM_HUD_MFD_ACTIVE | (uint16_t)encode_mfd_boost_byte(tel->baro_kpa, psi));
    }

    /* 5. Tach-Center Gear Digit Flash & Programmable Shift-Up Arrow (CAN 0x361[0])
     *    H3 fix: 100 ms half-period (5 Hz) gives 2 frames ON / 2 frames OFF on 20 Hz 0x361 (zero aliasing!) */
    if (hud->gear_flash_ticks > 0u) {
        if (hud->gear_latched_digit >= 1u && hud->gear_latched_digit <= 6u) {
            next_gear_cmd |= (uint8_t)(AM_HUD_GEAR_DIGIT_OVR | hud->gear_latched_digit);
        }
        hud->gear_flash_ticks--;
    }

    if (am_is_finite(ng_cfg->hud_shift_light_rpm) && ng_cfg->hud_shift_light_rpm >= 3000.0f &&
        rpm >= ng_cfg->hud_shift_light_rpm && pedal >= 50.0f) {
        uint8_t arrow_on = 1u;
        if (rpm >= (ng_cfg->hud_shift_light_rpm + 250.0f)) {
            arrow_on = (uint8_t)(((tel->tick_counter / (uint32_t)t100ms) & 1u) != 0u);
        }
        if (arrow_on != 0u) {
            next_gear_cmd |= (uint8_t)(AM_HUD_GEAR_ARROW_OVR | 0x08u);
        }
        hud->arrow_wink_ticks = 0u;
    } else if (hud->arrow_wink_ticks > 0u) {
        next_gear_cmd |= (uint8_t)(AM_HUD_GEAR_ARROW_OVR | 0x08u);
        hud->arrow_wink_ticks--;
    }

    /* 6. Additive MIL Knock / Failsafe Flash (CAN 0x144[6] bit 4) — H2 fix: OEM assertion is dominant! */
    if (ng_cfg->hud_cel_can_flash != 0u && (tel->status_flags & AM_STAT_CEL_BLINK_REQ) != 0u &&
        tel->cel_blink_state != 0u) {
        next_mil_cmd = (uint8_t)(AM_HUD_MIL_OVR | 0x10u);
    }

    hud->tx_tach_cmd = next_tach_cmd;
    hud->tx_mfd_cmd  = next_mfd_cmd;
    hud->tx_gear_cmd = next_gear_cmd;
    hud->tx_mil_cmd  = next_mil_cmd;
    /* M2 fix: bounded producer freshness budget (expires automatically if MAF producer stops!) */
    hud->tx_fresh_budget = 60u;
}

int am_can_has_odd_parity(const uint8_t buf[8]) {
    uint8_t x = (uint8_t)(buf[0] ^ buf[1] ^ buf[2] ^ buf[3] ^ buf[4] ^ buf[5] ^ buf[6] ^ buf[7]);
    x ^= (uint8_t)(x >> 4);
    x ^= (uint8_t)(x >> 2);
    x ^= (uint8_t)(x >> 1);
    return (int)(x & 1u);
}

void am_can_set_odd_parity(uint8_t buf[8], uint8_t byte_idx, uint8_t bit_mask) {
    /* L3 fix: enforce 8-byte frame bounds & single-bit mask */
    if (buf == (uint8_t *)0 || byte_idx >= 8u || bit_mask == 0u || (bit_mask & (uint8_t)(bit_mask - 1u)) != 0u) {
        return;
    }
    buf[byte_idx] = (uint8_t)(buf[byte_idx] & (uint8_t)(~bit_mask));
    if (!am_can_has_odd_parity(buf)) {
        buf[byte_idx] = (uint8_t)(buf[byte_idx] | bit_mask);
    }
}

void am_hud_apply_140(uint8_t buf[8], const AtlasModHudState *hud, int is_stationary_safe) {
    uint16_t cmd, rpm_u14;
    if (buf == (uint8_t *)0 || hud == (const AtlasModHudState *)0 || !is_stationary_safe) return;
    cmd = hud->tx_tach_cmd;
    if ((cmd & AM_HUD_TACH_ACTIVE) == 0u) return;
    rpm_u14 = (uint16_t)(cmd & 0x3FFFu);
    if (rpm_u14 > AM_HUD_TACH_MAX_RPM) rpm_u14 = AM_HUD_TACH_MAX_RPM;
    buf[2] = (uint8_t)(rpm_u14 & 0xFFu);
    buf[3] = (uint8_t)((buf[3] & 0xC0u) | ((rpm_u14 >> 8) & 0x3Fu));
    am_can_set_odd_parity(buf, 7u, 0x80u);
}

void am_hud_apply_144(uint8_t buf[8], const AtlasModHudState *hud) {
    uint8_t cmd;
    if (buf == (uint8_t *)0 || hud == (const AtlasModHudState *)0) return;
    cmd = hud->tx_mil_cmd;
    /* H2 fix: additive OR-only assertion; NEVER clears an OEM-asserted warning bit! */
    if ((cmd & (uint8_t)(AM_HUD_MIL_OVR | 0x10u)) == (uint8_t)(AM_HUD_MIL_OVR | 0x10u)) {
        if ((buf[6] & 0x10u) == 0u) {
            buf[6] = (uint8_t)(buf[6] | 0x10u);
            am_can_set_odd_parity(buf, 1u, 0x01u);
        }
    }
}

void am_hud_apply_360(uint8_t buf[8], const AtlasModHudState *hud) {
    uint16_t cmd;
    if (buf == (uint8_t *)0 || hud == (const AtlasModHudState *)0) return;
    cmd = hud->tx_mfd_cmd;
    if ((cmd & AM_HUD_MFD_ACTIVE) != 0u) {
        buf[4] = (uint8_t)(cmd & 0xFFu);
    }
}

void am_hud_apply_361(uint8_t buf[8], const AtlasModHudState *hud) {
    uint8_t cmd;
    int modified = 0;
    if (buf == (uint8_t *)0 || hud == (const AtlasModHudState *)0) return;
    cmd = hud->tx_gear_cmd;
    if ((cmd & AM_HUD_GEAR_DIGIT_OVR) != 0u) {
        uint8_t digit = (uint8_t)(cmd & 0x07u);
        if (digit >= 1u && digit <= 6u) {
            buf[0] = (uint8_t)((buf[0] & (uint8_t)(~0x07u)) | digit);
            modified = 1;
        }
    }
    /* H2 fix: additive OR-only shift arrow; NEVER clears an OEM-asserted shift arrow! */
    if ((cmd & (uint8_t)(AM_HUD_GEAR_ARROW_OVR | 0x08u)) == (uint8_t)(AM_HUD_GEAR_ARROW_OVR | 0x08u)) {
        if ((buf[0] & 0x08u) == 0u) {
            buf[0] = (uint8_t)(buf[0] | 0x08u);
            modified = 1;
        }
    }
    if (modified) {
        am_can_set_odd_parity(buf, 1u, 0x10u);
    }
}
