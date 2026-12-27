#include "atlasmod_engine.h"
#include "atlasmod_math.h"

static float read_routed_voltage(const AtlasModInputs *in, uint8_t ch, int *valid) {
    *valid = 1;
    switch (ch) {
        case AM_IN_TGV_L:   return am_sanitize(in->v_tgv_l, -1.0f);
        case AM_IN_TGV_R:   return am_sanitize(in->v_tgv_r, -1.0f);
        case AM_IN_REAR_O2: return am_sanitize(in->v_rear_o2, -1.0f);
        case AM_IN_SEC_AIR: return am_sanitize(in->v_sec_air, -1.0f);
        default:
            *valid = 0;
            return 0.0f;
    }
}

static float ethanol_blend_01(const AtlasModTelemetry *tel) {
    return am_clampf(tel->ethanol_pct * 0.01f, 0.0f, 1.0f);
}

static float ethanol_e10_e85_01(const AtlasModTelemetry *tel) {
    return am_clampf((tel->ethanol_pct - 10.0f) / 75.0f, 0.0f, 1.0f);
}

void am_core_update(const AtlasModConfig *cfg, const AtlasModInputs *in,
                    const AtlasModResolvedSensors *can_sens,
                    AtlasModRuntime *rt, AtlasModTelemetry *tel,
                    const AtlasModRttRam *rtt,
                    AtlasModResolvedSensors *out_sens) {
    int ch_ok = 0;
    int map_valid = am_is_finite(in->map_kpa) && (in->map_kpa >= 12.0f) && (in->map_kpa <= 480.0f);
    int baro_valid = am_is_finite(in->baro_kpa) && (in->baro_kpa >= 45.0f) && (in->baro_kpa <= 120.0f);
    int iat_valid = am_is_finite(in->iat_c) && (in->iat_c >= -55.0f) && (in->iat_c <= 170.0f);
    int ect_valid = am_is_finite(in->ect_c) && (in->ect_c >= -55.0f) && (in->ect_c <= 170.0f);
    float rpm = (am_is_finite(in->rpm) && in->rpm >= 0.0f) ? am_clampf(in->rpm, 0.0f, 12000.0f) : 0.0f;
    float baro_kpa = baro_valid ? am_clampf(in->baro_kpa, 55.0f, 115.0f) : 101.325f;
    float map_kpa = map_valid ? in->map_kpa : baro_kpa;
    float iat_c = iat_valid ? am_clampf(in->iat_c, -40.0f, 160.0f) : 25.0f;
    float ect_c = ect_valid ? am_clampf(in->ect_c, -40.0f, 160.0f) : 85.0f;
    uint32_t hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;

    if (out_sens != (AtlasModResolvedSensors *)0 && can_sens != (const AtlasModResolvedSensors *)0) {
        uint8_t *dst_b = (uint8_t *)out_sens;
        const uint8_t *src_b = (const uint8_t *)can_sens;
        uint32_t bi;
        for (bi = 0u; bi < (uint32_t)sizeof(*out_sens); ++bi) {
            dst_b[bi] = src_b[bi];
        }
    }

    tel->map_kpa = map_kpa;
    tel->baro_kpa = baro_kpa;

    /* 0. MAP Sensor Plausibility Check BEFORE Load / Speed Density Math (C7) */
    if (!map_valid) {
        tel->fault_flags |= AM_FAULT_MAP_SENSOR;
    } else {
        tel->fault_flags &= ~AM_FAULT_MAP_SENSOR;
    }

    /* 1. Flex Fuel Ethanol Content (CAN or Routed Analog + Latched Fault/CAN-Timeout Safety!) */
    tel->fault_flags &= ~AM_FAULT_ETHANOL_SENSOR;
    if ((cfg->feature_mask & AM_FEAT_FLEX_FUEL) != 0u) {
        if (can_sens != (const AtlasModResolvedSensors *)0 && can_sens->ethanol_from_can != 0u) {
            tel->ethanol_pct = am_clampf(can_sens->ethanol_pct, 0.0f, 100.0f);
            rt->eth_last_valid_pct = tel->ethanol_pct;
            rt->eth_last_valid_ok = 1u;
            rt->eth_source_was_can = 1u;
            tel->status_flags |= AM_STAT_FLEX_VALID;
        } else if (rt->eth_source_was_can != 0u && rt->eth_last_valid_ok != 0u) {
            /* C-03 + H4 fix: CAN ethanol dropped out (even if other CAN sensors like Oil remain valid!) ->
             * latch last-good E% (preventing -23.5% E85->E10 drop) AND raise AM_FAULT_ETHANOL_SENSOR! */
            tel->ethanol_pct = rt->eth_last_valid_pct;
            tel->fault_flags |= AM_FAULT_ETHANOL_SENSOR;
        } else {
            float v_eth = read_routed_voltage(in, cfg->in_ethanol, &ch_ok);
            if (ch_ok) {
                if (v_eth < cfg->eth_fault_lo_v || v_eth > cfg->eth_fault_hi_v) {
                    tel->fault_flags |= AM_FAULT_ETHANOL_SENSOR;
                    tel->ethanol_pct = (rt->eth_last_valid_ok != 0u)
                                     ? rt->eth_last_valid_pct
                                     : cfg->eth_fault_default_pct;
                } else {
                    float span = cfg->eth_v_max - cfg->eth_v_min;
                    float pct = (span > 1e-4f) ? ((v_eth - cfg->eth_v_min) / span) * 100.0f : 0.0f;
                    tel->ethanol_pct = am_clampf(pct, 0.0f, 100.0f);
                    rt->eth_last_valid_pct = tel->ethanol_pct;
                    rt->eth_last_valid_ok = 1u;
                    rt->eth_source_was_can = 0u;
                    tel->status_flags |= AM_STAT_FLEX_VALID;
                }
            } else {
                tel->ethanol_pct = cfg->eth_fault_default_pct;
            }
        }
    } else {
        tel->ethanol_pct = cfg->eth_fault_default_pct;
    }

    /* 2. True Differential Fuel Pressure (CAN or Analog; Absolute OR Gauge w/ Live Baro) */
    tel->fp_comp_mult = 1.0f;
    {
        int fp_source_present = 0;
        tel->fault_flags &= ~AM_FAULT_FP_SENSOR;

        if (can_sens != (const AtlasModResolvedSensors *)0 && can_sens->fp_from_can != 0u) {
            fp_source_present = 1;
            tel->rail_pressure_kpa = am_clampf(can_sens->fuel_pressure_kpa, 0.0f, 1200.0f);
            tel->diff_fp_kpa = tel->rail_pressure_kpa - map_kpa;
        } else if ((rt->can_ever_active & (1u << 2)) != 0u) {
            /* H4 fix: CAN fuel pressure was previously active and dropped out -> fault immediately! */
            fp_source_present = 1;
            tel->fault_flags |= AM_FAULT_FP_SENSOR;
            tel->rail_pressure_kpa = 0.0f;
            tel->diff_fp_kpa = 0.0f;
        } else {
            float v_fp = read_routed_voltage(in, cfg->in_fuel_pressure, &ch_ok);
            if (ch_ok) {
                fp_source_present = 1;
                if (v_fp < 0.20f || v_fp > 4.85f) {
                    tel->fault_flags |= AM_FAULT_FP_SENSOR;
                    tel->rail_pressure_kpa = 0.0f;
                    tel->diff_fp_kpa = 0.0f;
                } else {
                    float span_v = cfg->fp_v_max - cfg->fp_v_min;
                    float t = (span_v > 1e-4f) ? ((v_fp - cfg->fp_v_min) / span_v) : 0.0f;
                    float raw_kpa = cfg->fp_kpa_min + (cfg->fp_kpa_max - cfg->fp_kpa_min) * t + cfg->fp_offset_kpa;
                    float rail_abs_kpa = (cfg->fp_is_gauge != 0u) ? (raw_kpa + baro_kpa) : raw_kpa;
                    tel->rail_pressure_kpa = rail_abs_kpa;
                    tel->diff_fp_kpa = rail_abs_kpa - map_kpa;
                }
            }
        }

        if (fp_source_present && (tel->fault_flags & AM_FAULT_FP_SENSOR) == 0u &&
            (cfg->feature_mask & AM_FEAT_FP_COMP) != 0u &&
            cfg->fp_ref_diff_kpa > 100.0f &&
            tel->diff_fp_kpa > 120.0f) {
            float mult = am_sqrtf(cfg->fp_ref_diff_kpa / tel->diff_fp_kpa);
            tel->fp_comp_mult = am_clampf(mult, 0.85f, 1.25f);
            tel->status_flags |= AM_STAT_FP_COMP_ACTIVE;
        }

        if ((cfg->feature_mask & AM_FEAT_FAILSAFES) != 0u && fp_source_present) {
            uint32_t db_ticks = am_ms_to_ticks(cfg->fp_debounce_ms, hz);
            int under_load = (map_kpa >= cfg->fp_boost_gate_kpa) && (rpm >= cfg->fp_rpm_gate);
            int low_fp = ((tel->fault_flags & AM_FAULT_FP_SENSOR) != 0u) ||
                         (tel->diff_fp_kpa < cfg->fp_min_diff_kpa);
            if (under_load && low_fp) {
                rt->fp_low_ticks++;
                if (rt->fp_low_ticks >= db_ticks) {
                    tel->fault_flags |= (AM_FAULT_FP_LOW_ACTIVE | AM_FAULT_FP_LOW_LATCHED);
                }
            } else {
                rt->fp_low_ticks = 0u;
                tel->fault_flags &= ~AM_FAULT_FP_LOW_ACTIVE;
            }
        }
    }

    /* 3. Speed Density + Optional Hybrid MAF/SD (with Safe MAP-Dropout Fallback!) */
    {
        float t_charge = am_lerpf(iat_c, ect_c, cfg->sd_charge_ect_weight);
        float t_kelvin = am_clampf(t_charge + 273.15f, 220.0f, 450.0f);
        const float *ve_grid = &cfg->ve_table_pct[0][0];
        float ve_pct;
        float baro_comp;
        float maf_sd;
        /* C-02 fix: require valid connected MAF voltage (0.40..4.90V) AND >2.0 g/s;
         * stock OEM MAF lookup returns 0.92454 g/s at 0.0V (disconnected MAF!) */
        int oem_maf_ok = am_is_finite(in->maf_v) && (in->maf_v >= 0.40f) && (in->maf_v <= 4.90f) &&
                         am_is_finite(in->oem_maf_gps) && (in->oem_maf_gps > 2.0f);

        if ((cfg->feature_mask & AM_FEAT_RTT) != 0u &&
            am_rtt_is_valid(rtt) &&
            (rtt->active_mask & AM_RTT_VE_ENABLE) != 0u) {
            ve_grid = &rtt->ve_table_pct[0][0];
            tel->status_flags |= AM_STAT_RTT_ACTIVE;
        }

        tel->charge_temp_c = t_charge;
        ve_pct = am_interp_2d(cfg->ve_rpm_axis, AM_VE_RPM_BINS,
                              cfg->ve_map_kpa_axis, AM_VE_MAP_BINS,
                              ve_grid, rpm, map_kpa);
        baro_comp = 1.0f + cfg->sd_baro_ve_slope * (baro_kpa - cfg->sd_baro_ref_kpa);
        baro_comp = am_clampf(baro_comp, 0.85f, 1.15f);

        maf_sd = cfg->sd_k_const * (ve_pct * 0.01f) * baro_comp * map_kpa * rpm / t_kelvin;
        maf_sd = am_clampf(maf_sd, cfg->sd_maf_floor_gps, cfg->sd_maf_ceil_gps);
        tel->maf_sd_gps = maf_sd;

        if ((cfg->feature_mask & AM_FEAT_SPEED_DENSITY) != 0u) {
            if (!map_valid) {
                /* MAP sensor failed: fall back to valid OEM MAF, or baro-substituted limp SD (never 3.75 g/s collapse!) */
                tel->sd_blend_ratio = oem_maf_ok ? 0.0f : 1.0f;
                tel->maf_final_gps = oem_maf_ok ? am_clampf(in->oem_maf_gps, cfg->sd_maf_floor_gps, cfg->sd_maf_ceil_gps)
                                                : maf_sd;
            } else if ((cfg->feature_mask & AM_FEAT_MAF_SD_HYBRID) != 0u) {
                float w = am_interp_2d(cfg->hybrid_rpm_axis, AM_HYBRID_RPM_BINS,
                                       cfg->hybrid_map_kpa_axis, AM_HYBRID_MAP_BINS,
                                       &cfg->hybrid_sd_weight[0][0], rpm, map_kpa);
                w = am_clampf(w, 0.0f, 1.0f);
                tel->sd_blend_ratio = w;
                tel->maf_final_gps = am_lerpf(am_sanitize(in->oem_maf_gps, maf_sd), maf_sd, w);
            } else {
                tel->sd_blend_ratio = 1.0f;
                tel->maf_final_gps = maf_sd;
            }
            tel->status_flags |= AM_STAT_SD_ACTIVE;
        } else {
            tel->sd_blend_ratio = 0.0f;
            tel->maf_final_gps = am_sanitize(in->oem_maf_gps, cfg->sd_maf_floor_gps);
        }
    }

    /* 4. Multi-Sensor Failsafes (Overboost, Wideband Lean, Meth Flow, Oil Pressure, Overheat) */
    if ((cfg->feature_mask & AM_FEAT_FAILSAFES) != 0u) {
        if (map_valid && map_kpa >= cfg->map_overboost_kpa) {
            tel->fault_flags |= AM_FAULT_MAP_OVERBOOST;
        } else if (map_kpa < (cfg->map_overboost_kpa - 15.0f)) {
            tel->fault_flags &= ~AM_FAULT_MAP_OVERBOOST;
        }

        /* Wideband: check CAN fresh source FIRST; if CAN wideband was previously active and dropped out,
         * NEVER fall back to analog and ALWAYS raise AM_FAULT_CAN_TIMEOUT (H-04 fix)! */
        {
            int wb_fresh = 0;
            int wb_from_can = 0;
            float wb_lam = 0.0f;
            if (can_sens != (const AtlasModResolvedSensors *)0 && can_sens->wb_from_can != 0u && can_sens->wb_fresh != 0u) {
                wb_fresh = 1;
                wb_from_can = 1;
                wb_lam = can_sens->wb_lambda;
            } else if ((rt->can_ever_active & 1u) != 0u) {
                /* H-04 fix: established CAN wideband disappeared -> raise timeout fault & refuse analog fallback! */
                wb_fresh = 0;
                tel->fault_flags |= AM_FAULT_CAN_TIMEOUT;
            } else {
                float v_wb = read_routed_voltage(in, cfg->in_wideband, &ch_ok);
                if (ch_ok && v_wb >= 0.05f && v_wb <= 4.95f) {
                    float span = cfg->wb_v_max - cfg->wb_v_min;
                    float t = (span > 1e-4f) ? ((v_wb - cfg->wb_v_min) / span) : 0.5f;
                    wb_lam = cfg->wb_lambda_min + (cfg->wb_lambda_max - cfg->wb_lambda_min) * t;
                    if (wb_lam >= 0.60f && wb_lam <= 1.50f) {
                        wb_fresh = 1;
                    }
                }
            }
            if (out_sens != (AtlasModResolvedSensors *)0) {
                out_sens->wb_fresh = (uint8_t)wb_fresh;
                out_sens->wb_from_can = (uint8_t)wb_from_can;
                out_sens->wb_lambda = wb_lam;
            }
            if (wb_fresh) {
                uint32_t wb_ticks = am_ms_to_ticks(cfg->wb_lean_ms, hz);
                tel->wideband_lambda = wb_lam;
                if (in->oem_fuel_cut == 0u && in->oem_fuel_cut_mask == 0u &&
                    map_kpa >= cfg->wb_lean_gate_kpa && rpm >= 2500.0f &&
                    wb_lam > cfg->wb_lean_max_lambda) {
                    rt->lean_ticks++;
                    if (rt->lean_ticks >= wb_ticks) tel->fault_flags |= AM_FAULT_WB_LEAN;
                } else {
                    rt->lean_ticks = 0u;
                    tel->fault_flags &= ~AM_FAULT_WB_LEAN;
                }
            } else {
                tel->wideband_lambda = 0.0f;
                rt->lean_ticks = 0u;
                /* C-03 + H-04 fix: do NOT clear an active lean fault on CAN wideband source loss! */
                if ((tel->fault_flags & AM_FAULT_CAN_TIMEOUT) == 0u && (rt->can_ever_active & 1u) == 0u) {
                    tel->fault_flags &= ~AM_FAULT_WB_LEAN;
                }
            }
        }

        {
            float v_meth = read_routed_voltage(in, cfg->in_meth_flow, &ch_ok);
            if (ch_ok) {
                uint32_t m_ticks = am_ms_to_ticks(cfg->meth_ms, hz);
                if (map_kpa >= cfg->meth_gate_kpa && v_meth < cfg->meth_min_v) {
                    rt->meth_ticks++;
                    if (rt->meth_ticks >= m_ticks) tel->fault_flags |= AM_FAULT_METH_FLOW;
                } else {
                    rt->meth_ticks = 0u;
                    tel->fault_flags &= ~AM_FAULT_METH_FLOW;
                }
            }
        }

        /* Oil Pressure: check CAN first; if CAN oil was established and disappeared, block analog takeover
         * BEFORE reading routed analog voltage so an active low-oil protection cut can NEVER be released (H-04)! */
        {
            int oil_present = 0;
            int oil_lost_can = 0;
            float oil_kpa = 0.0f;
            if (can_sens != (const AtlasModResolvedSensors *)0 && can_sens->oil_from_can != 0u) {
                oil_present = 1;
                oil_kpa = can_sens->oil_pressure_kpa;
            } else if ((rt->can_ever_active & (1u << 3)) != 0u) {
                oil_lost_can = 1;
            } else {
                float v_oil = read_routed_voltage(in, cfg->in_oil_pressure, &ch_ok);
                if (ch_ok) {
                    float span = cfg->oil_v_max - cfg->oil_v_min;
                    float t = (span > 1e-4f) ? ((v_oil - cfg->oil_v_min) / span) : 0.0f;
                    oil_present = 1;
                    oil_kpa = am_clampf(t * cfg->oil_kpa_max, 0.0f, cfg->oil_kpa_max);
                }
            }
            if (oil_lost_can) {
                rt->oil_ticks = 0u;
                tel->oil_pressure_kpa = 0.0f;
                tel->fault_flags |= AM_FAULT_CAN_TIMEOUT;
                /* Preserve any established AM_FAULT_OIL_PRESSURE fuel cut until valid CAN oil recovers! */
            } else if (oil_present) {
                uint32_t o_ticks = am_ms_to_ticks(cfg->oil_ms, hz);
                tel->oil_pressure_kpa = oil_kpa;
                if (rpm >= cfg->oil_rpm_gate && oil_kpa < cfg->oil_min_kpa) {
                    rt->oil_ticks++;
                    if (rt->oil_ticks >= o_ticks) tel->fault_flags |= AM_FAULT_OIL_PRESSURE;
                } else {
                    rt->oil_ticks = 0u;
                    tel->fault_flags &= ~AM_FAULT_OIL_PRESSURE;
                }
            } else {
                rt->oil_ticks = 0u;
                if ((tel->fault_flags & AM_FAULT_CAN_TIMEOUT) == 0u) {
                    tel->fault_flags &= ~AM_FAULT_OIL_PRESSURE;
                } else {
                    tel->oil_pressure_kpa = 0.0f;
                }
            }
        }

        if (ect_c >= cfg->overheat_ect_c) {
            tel->fault_flags |= AM_FAULT_OVERHEAT_ECT;
        } else if (ect_c <= (cfg->overheat_ect_c - 4.0f)) {
            tel->fault_flags &= ~AM_FAULT_OVERHEAT_ECT;
        }
        if (iat_c >= cfg->overheat_iat_c) {
            tel->fault_flags |= AM_FAULT_OVERHEAT_IAT;
        } else if (iat_c <= (cfg->overheat_iat_c - 5.0f)) {
            tel->fault_flags &= ~AM_FAULT_OVERHEAT_IAT;
        }
    }

    /* 5. Knock CEL & Severe Knock Detection (using verified E39 FBKC & E41 FLKC!) */
    tel->fault_flags &= ~(AM_FAULT_KNOCK_WARN | AM_FAULT_KNOCK_SEVERE);
    if ((cfg->feature_mask & AM_FEAT_KNOCK_CEL) != 0u) {
        float fbkc = am_sanitize(in->fbkc_deg, 0.0f);
        float flkc = am_sanitize(in->flkc_deg, 0.0f);
        float iam = am_sanitize(in->iam, 1.0f);
        if (fbkc <= cfg->knock_cel_fbkc_deg ||
            flkc <= cfg->knock_cel_flkc_deg ||
            iam < cfg->knock_cel_iam_min) {
            tel->fault_flags |= AM_FAULT_KNOCK_WARN;
        }
        if (fbkc <= cfg->knock_severe_fbkc_deg ||
            iam < cfg->knock_severe_iam_min) {
            tel->fault_flags |= AM_FAULT_KNOCK_SEVERE;
        }
    }

    /* 6. Baseline Flex Fuel Multipliers & Boost Cap (Safety arbitration runs ONCE at end!) */
    if ((cfg->feature_mask & AM_FEAT_FLEX_FUEL) != 0u) {
        float e01 = ethanol_blend_01(tel);
        float e_boost = ethanol_e10_e85_01(tel);
        tel->fuel_mult = am_lerpf(cfg->eth_e0_ipw_mult, cfg->eth_e100_ipw_mult, e01) * tel->fp_comp_mult;
        tel->boost_cap_kpa = am_lerpf(cfg->eth_e10_boost_kpa, cfg->eth_e85_boost_kpa, e_boost);
    } else {
        tel->fuel_mult = tel->fp_comp_mult;
        tel->boost_cap_kpa = cfg->eth_e85_boost_kpa;
    }

    tel->wgdc_cap_pct = 100.0f;
    tel->dbw_override_pct = 0.0f;
    tel->dbw_cap_pct = 100.0f;
    tel->timing_delta_deg = 0.0f;
    tel->active_rev_cut_rpm = cfg->stock_rev_cut_rpm;
    tel->active_rev_resume_rpm = cfg->stock_rev_resume_rpm;
}

/* --- Per-Subsystem Hook Evaluators (Unified SI Units: kPa, deg, %, us, g/s) --- */

float am_eval_maf(const AtlasModConfig *cfg, const AtlasModInputs *in,
                  const AtlasModTelemetry *tel, const AtlasModRttRam *rtt) {
    (void)cfg; (void)in; (void)rtt;
    return am_sanitize(tel->maf_final_gps, 0.50f);
}

float am_eval_ipw(const AtlasModConfig *cfg, const AtlasModInputs *in,
                  const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                  float oem_ipw_us, float oem_lo, float oem_hi) {
    float mult = am_sanitize(tel->fuel_mult, 1.0f);
    float lo = am_sanitize(oem_lo, 0.0f);
    float hi = am_sanitize(oem_hi, 131072.0f);
    (void)in;
    if (hi < lo) hi = lo;
    /* H7 fix: shared Base IPW is cut ONLY on global fuel cut (PIN_LOCKED | FUEL_CUT_REQ);
     * single-cylinder Rotational Idle omission uses per-cylinder cut mask 0xFFFF8100/8114! */
    if ((tel->status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ)) != 0u) {
        return 0.0f;
    }
    if ((cfg->feature_mask & AM_FEAT_RTT) != 0u &&
        am_rtt_is_valid(rtt) &&
        (rtt->active_mask & AM_RTT_TRIMS_ENABLE) != 0u &&
        rtt->live_fuel_trim_mult >= 0.70f && rtt->live_fuel_trim_mult <= 1.30f) {
        mult *= rtt->live_fuel_trim_mult;
    }
    /* Preserve OEM caller bounds (M5 fix!) */
    return am_clampf(am_sanitize(oem_ipw_us, 0.0f) * mult, lo, hi);
}

float am_eval_timing(const AtlasModConfig *cfg, const AtlasModInputs *in,
                     const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                     float oem_timing_deg) {
    float delta = am_sanitize(tel->timing_delta_deg, 0.0f);
    float base = am_sanitize(oem_timing_deg, 10.0f);
    if ((cfg->feature_mask & AM_FEAT_FLEX_FUEL) != 0u) {
        const float *spk_grid = &cfg->flex_spark_delta_deg[0][0];
        float e_blend = ethanol_e10_e85_01(tel);
        float spk_add;
        if ((cfg->feature_mask & AM_FEAT_RTT) != 0u &&
            am_rtt_is_valid(rtt) &&
            (rtt->active_mask & AM_RTT_FLEX_SPK_ENABLE) != 0u) {
            spk_grid = &rtt->flex_spark_delta_deg[0][0];
        }
        spk_add = am_interp_2d(cfg->flex_rpm_axis, AM_FLEX_RPM_BINS,
                               cfg->flex_load_axis, AM_FLEX_LOAD_BINS,
                               spk_grid, in->rpm, in->load_grev);
        delta += spk_add * e_blend;
    }
    if ((cfg->feature_mask & AM_FEAT_RTT) != 0u &&
        am_rtt_is_valid(rtt) &&
        (rtt->active_mask & AM_RTT_TRIMS_ENABLE) != 0u) {
        delta += am_clampf(rtt->live_timing_trim_deg, -15.0f, 10.0f);
    }
    if ((tel->status_flags & AM_STAT_TIMING_RETARD_CUT) != 0u) {
        return am_clampf(base + delta, -25.0f, 5.0f);
    }
    return am_clampf(base + delta, -25.0f, 55.0f);
}

float am_eval_boost_kpa(const AtlasModConfig *cfg, const AtlasModInputs *in,
                        const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                        float oem_boost_kpa) {
    float target = am_sanitize(oem_boost_kpa, 101.3f);
    (void)in;
    if ((cfg->feature_mask & AM_FEAT_RTT) != 0u &&
        am_rtt_is_valid(rtt) &&
        (rtt->active_mask & AM_RTT_TRIMS_ENABLE) != 0u) {
        target += am_clampf(rtt->live_boost_trim_kpa, -100.0f, 55.0f);
    }
    target -= tel->traction_boost_trim_kpa;
    if (target > tel->boost_cap_kpa) {
        target = tel->boost_cap_kpa;
    }
    /* Preserve legitimate sub-100 kPa stock targets like 535 mmHg = 71.3 kPa (C3 fix!) */
    return am_clampf(target, 20.0f, 420.0f);
}

float am_eval_wgdc(const AtlasModConfig *cfg, const AtlasModInputs *in,
                   const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                   float oem_wgdc_pct, int is_max_table) {
    float wgdc = am_sanitize(oem_wgdc_pct, 0.0f);
    (void)in; (void)is_max_table;
    if ((cfg->feature_mask & AM_FEAT_FLEX_EXTENDED) != 0u &&
        (cfg->feature_mask & AM_FEAT_FLEX_FUEL) != 0u) {
        wgdc += cfg->eth_e85_wgdc_add_pct * ethanol_e10_e85_01(tel);
    }
    if ((cfg->feature_mask & AM_FEAT_RTT) != 0u &&
        am_rtt_is_valid(rtt) &&
        (rtt->active_mask & AM_RTT_TRIMS_ENABLE) != 0u) {
        wgdc += am_clampf(rtt->live_wgdc_trim_pct, -50.0f, 30.0f);
    }
    if ((tel->status_flags & AM_STAT_LC_ACTIVE) != 0u && tel->wgdc_cap_pct > 0.0f) {
        if (wgdc < cfg->lc_wgdc_hold_pct) wgdc = cfg->lc_wgdc_hold_pct;
    } else if ((tel->status_flags & AM_STAT_ROLLING_ACTIVE) != 0u && tel->wgdc_cap_pct > 0.0f) {
        if (wgdc < cfg->rolling_wgdc_hold_pct) wgdc = cfg->rolling_wgdc_hold_pct;
    }
    if (wgdc > tel->wgdc_cap_pct) {
        wgdc = tel->wgdc_cap_pct;
    }
    return am_clampf(wgdc, 0.0f, 100.0f);
}

float am_eval_pol_fuel(const AtlasModConfig *cfg, const AtlasModInputs *in,
                       const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                       float oem_pol_val) {
    float val = am_sanitize(oem_pol_val, 1.0f);
    (void)in; (void)rtt;
    if ((cfg->feature_mask & AM_FEAT_MAP_SWITCH) != 0u &&
        tel->active_map_slot < AM_MAP_SLOTS) {
        val *= cfg->slots[tel->active_map_slot].pol_fuel_mult;
    }
    if ((cfg->feature_mask & AM_FEAT_FLEX_EXTENDED) != 0u &&
        (cfg->feature_mask & AM_FEAT_FLEX_FUEL) != 0u) {
        val *= am_lerpf(1.0f, cfg->eth_e85_pol_mult, ethanol_e10_e85_01(tel));
    }
    return val;
}

float am_eval_crank_fuel(const AtlasModConfig *cfg, const AtlasModTelemetry *tel,
                         float oem_crank_us) {
    float base = am_sanitize(oem_crank_us, 0.0f);
    if ((cfg->feature_mask & AM_FEAT_FLEX_EXTENDED) != 0u &&
        (cfg->feature_mask & AM_FEAT_FLEX_FUEL) != 0u) {
        float m = am_lerpf(1.0f, cfg->eth_e85_crank_mult, ethanol_e10_e85_01(tel));
        return base * m;
    }
    return base;
}

float am_eval_tipin(const AtlasModConfig *cfg, const AtlasModTelemetry *tel,
                    float oem_tipin_ms) {
    float base = am_sanitize(oem_tipin_ms, 0.0f);
    if ((cfg->feature_mask & AM_FEAT_FLEX_EXTENDED) != 0u &&
        (cfg->feature_mask & AM_FEAT_FLEX_FUEL) != 0u) {
        float m = am_lerpf(1.0f, cfg->eth_e85_tipin_mult, ethanol_e10_e85_01(tel));
        return base * m;
    }
    return base;
}

float am_eval_dbw(const AtlasModConfig *cfg, const AtlasModInputs *in,
                  const AtlasModTelemetry *tel, float oem_dbw_pct) {
    float out = am_sanitize(oem_dbw_pct, 0.0f);
    (void)cfg; (void)in;
    if (tel->dbw_override_pct > out) {
        out = tel->dbw_override_pct;
    }
    if (out > tel->dbw_cap_pct) {
        out = tel->dbw_cap_pct;
    }
    return am_clampf(out, 0.0f, 100.0f);
}

float am_eval_avcs(const AtlasModConfig *cfg, const AtlasModInputs *in,
                   const AtlasModTelemetry *tel, float oem_deg, int is_exhaust) {
    float base = am_sanitize(oem_deg, 0.0f);
    if ((cfg->feature_mask & AM_FEAT_FLEX_EXTENDED) != 0u &&
        (cfg->feature_mask & AM_FEAT_FLEX_FUEL) != 0u) {
        const float *grid = is_exhaust ? &cfg->flex_avcs_ex_delta_deg[0][0]
                                       : &cfg->flex_avcs_in_delta_deg[0][0];
        float e = ethanol_e10_e85_01(tel);
        float d = am_interp_2d(cfg->avcs_rpm_axis, AM_AVCS_RPM_BINS,
                               cfg->avcs_load_axis, AM_AVCS_LOAD_BINS,
                               grid, in->rpm, in->load_grev);
        return am_clampf(base + d * e, 0.0f, 50.0f);
    }
    return base;
}
