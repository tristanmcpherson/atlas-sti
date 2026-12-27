#include "atlasmod_engine.h"
#include "atlasmod_nextgen.h"
#include "atlasmod_physics.h"
#include "atlasmod_math.h"

static void ng_zero(void *p, uint32_t n) {
    uint8_t *b = (uint8_t *)p;
    uint32_t i;
    for (i = 0; i < n; ++i) b[i] = 0u;
}

static void ng_copy(void *dst, const void *src, uint32_t n) {
    uint8_t *d = (uint8_t *)dst;
    const volatile uint8_t *s = (const volatile uint8_t *)src;
    uint32_t i;
    for (i = 0; i < n; ++i) d[i] = s[i];
}

#if defined(__GNUC__)
#define AM_COMPILER_BARRIER() __asm__ __volatile__("" ::: "memory")
#else
#define AM_COMPILER_BARRIER() do {} while (0)
#endif

int am_can_seq_is_newer(uint32_t next_seq, uint32_t prev_seq) {
    uint32_t diff;
    if (next_seq == 0u) return 0;
    if (prev_seq == 0u) return 1;
    diff = next_seq - prev_seq;
    return (diff > 0u) && (diff <= 0x7FFFFFFFu);
}

static float ng_fabsf(float x) {
    return (x < 0.0f) ? -x : x;
}

static int nearest_bin(const float *axis, int n, float val) {
    int best = 0, i;
    float best_d = ng_fabsf(val - axis[0]);
    for (i = 1; i < n; ++i) {
        float d = ng_fabsf(val - axis[i]);
        if (d < best_d) {
            best_d = d;
            best = i;
        }
    }
    return best;
}

void am_nextgen_defaults(AtlasModNextGenConfig *ng) {
    int r, c;
    static const float kLamRpm[8]   = { 1500, 2400, 3200, 4000, 4800, 5600, 6400, 7200 };
    static const float kLamMap[8]   = { 100, 130, 160, 190, 220, 260, 300, 350 };
    static const float kSpwaPw[8]   = { 250, 450, 650, 850, 1100, 1400, 1700, 2000 };
    static const float kSpwaAdd[8]  = { 45.0f, 68.0f, 52.0f, 28.0f, 12.0f, 4.0f, 1.0f, 0.0f };
    static const float kTrbFlow[8]  = { 25, 60, 110, 170, 240, 320, 400, 490 };
    static const float kTrbSurge[8] = { 1.32f, 1.72f, 2.22f, 2.72f, 3.12f, 3.42f, 3.58f, 3.65f };
    static const float kTrbMax[8]   = { 1.85f, 2.30f, 2.72f, 3.02f, 3.22f, 3.28f, 3.18f, 2.92f };
    static const float kLspiRpm[6]  = { 1600, 2000, 2400, 2800, 3200, 3600 };
    static const float kLspiCap[6]  = { 125.0f, 148.0f, 175.0f, 208.0f, 248.0f, 420.0f };

    ng_zero(ng, (uint32_t)sizeof(*ng));
    ng->magic = AM_CAN_MAILBOX_MAGIC;
    ng->abi_version = AM_NEXTGEN_ABI;
    /* Conservative safe defaults: passive CAN sensor ingest + BlackBox ONLY.
     * Active loops (CL WOT PID, Auto-VE, 4W TC, Per-Cyl Knock) default OFF until bench-verified! */
    ng->ng_feature_mask = AM_NG_CAN_SENSORS | AM_NG_BLACKBOX;
    ng->can_timeout_ms = 200u;

    /* 1. Closed-Loop WOT Wideband PID */
    ng->cl_wot_min_map_kpa = 125.0f;
    ng->cl_wot_min_rpm = 2200.0f;
    ng->cl_wot_min_ect_c = 70.0f;
    ng->cl_wot_kp = 0.85f;
    ng->cl_wot_ki = 0.60f;
    ng->cl_wot_max_trim = 0.12f;
    ng->cl_wot_lean_cut_err = 0.09f;
    for (r = 0; r < AM_LAMBDA_RPM_BINS; ++r) {
        ng->lambda_rpm_axis[r] = kLamRpm[r];
        for (c = 0; c < AM_LAMBDA_MAP_BINS; ++c) {
            ng->lambda_map_axis[c] = kLamMap[c];
            ng->target_lambda[r][c] = (c == 0) ? 0.98f : (c == 1) ? 0.90f :
                                      (c == 2) ? 0.84f : (c == 3) ? 0.80f : 0.78f;
        }
    }

    /* 2. Opt-In Auto-VE */
    ng->autove_learn_gain = 0.08f;
    ng->autove_max_delta_pct = 15.0f;
    ng->autove_min_rpm = 1500.0f;
    ng->autove_max_dtps = 2.0f;
    ng->autove_settle_ms = 150u;

    /* 3. 4-Wheel Ackermann Spark-Retard Traction Control (2015 VA STI) */
    ng->tc_wheelbase_m = 2.650f;
    ng->tc_track_m = 1.530f;
    ng->tc_steer_ratio = 13.0f;
    ng->tc_min_vss_kph = 15.0f;
    ng->tc_min_tps_pct = 40.0f;
    ng->tc_slip_targets_pct[0] = 4.0f;
    ng->tc_slip_targets_pct[1] = 7.0f;
    ng->tc_slip_targets_pct[2] = 10.0f;
    ng->tc_slip_targets_pct[3] = 100.0f;
    ng->tc_spark_gain_deg = -2.0f;
    ng->tc_max_spark_retard = -14.0f;
    ng->tc_boost_gain_kpa = 6.0f;
    ng->tc_max_boost_pull = 60.0f;

    /* 4. OEM Crank-Synced Per-Cylinder Knock Attribution */
    ng->cyl_knock_thresh_deg = -1.4f;
    ng->cyl_knock_step_deg = -1.4f;
    ng->cyl_knock_max_deg = -6.0f;
    ng->cyl_knock_decay_deg = 0.005f;
    ng->cyl_base_trim_deg[0] = 0.0f;
    ng->cyl_base_trim_deg[1] = 0.0f;
    ng->cyl_base_trim_deg[2] = 0.0f;
    ng->cyl_base_trim_deg[3] = 0.0f;
    ng->cyl_egt_limit_c = 920.0f;
    ng->oil_temp_limit_c = 125.0f;
    ng->oil_temp_rev_limit = 5000.0f;

    /* 5. On-ECU Black-Box Flight Recorder */
    ng->bb_trigger_fbkc_deg = -3.0f;
    ng->bb_sample_div = 10u;
    ng->bb_post_frames = 4u;

    /* 6. Stealth Factory Cluster & Center-Dash MFD Ghost HUD (AM_NG_GHOST_HUD defaults OFF) */
    ng->hud_default_page = 0u;
    ng->hud_knock_alert = 1u;
    ng->hud_cel_can_flash = 1u;
    ng->hud_gear_page_flash = 1u;
    ng->hud_shift_light_rpm = 6400.0f;

    /* 7. Tier-1 Physics Suite Defaults (all 4 AM_NG_* bits default OFF; AM_NG_TURBO_TWIN strictly optional!) */
    ng->preload_sidrive_mask = 0x04u; /* Sport Sharp (S#) by default */
    ng->xtau_replace_oem_tipin = 1u;
    ng->preload_max_ms = 1200u;
    ng->preload_min_rpm = 3300.0f;
    ng->preload_min_vss_kph = 20.0f;
    ng->preload_arm_map_kpa = 145.0f;
    ng->preload_max_pedal_pct = 2.0f;
    ng->preload_dbw_initial_pct = 32.0f;
    ng->preload_wgdc_hold_pct = 68.0f;

    ng->id_dt_dp_gain_us_per_kpa = 0.95f;
    for (r = 0; r < 8; ++r) {
        ng->id_spwa_pw_axis_us[r] = kSpwaPw[r];
        ng->id_spwa_adder_us[r] = kSpwaAdd[r];
        ng->turbo_w_corr_axis_gps[r] = kTrbFlow[r];
        ng->turbo_pr_surge[r] = kTrbSurge[r];
        ng->turbo_pr_max_rpm[r] = kTrbMax[r];
    }
    ng->xtau_x_base = 0.18f;
    ng->xtau_x_cold_add = 0.22f;
    ng->xtau_x_e85_add = 0.12f;
    ng->xtau_tau_warm_s = 0.085f;
    ng->xtau_tau_cold_mult = 3.2f;
    ng->xtau_tau_e85_mult = 2.4f;
    ng->xtau_max_transient_us = 4500.0f;

    ng->turbo_max_shaft_rpm = 135000.0f;
    ng->turbo_surge_margin_pct = 8.0f;
    ng->turbo_inlet_drop_k = 0.000045f;
    ng->turbo_ic_drop_k = 0.000085f;

    ng->cyl4_heat_gain = 0.14f;
    ng->cyl4_cool_gain = 0.22f;
    ng->cyl4_soak_onset = 35.0f;
    ng->cyl4_soak_max = 85.0f;
    ng->cyl4_max_retard_deg = -2.8f;
    for (r = 0; r < 6; ++r) {
        ng->lspi_rpm_axis[r] = kLspiRpm[r];
        ng->lspi_base_map_cap_kpa[r] = kLspiCap[r];
    }
    ng->lspi_e85_bonus_kpa = 35.0f;
}

void am_nextgen_init(AtlasModNextGenState *ng, AtlasModBlackBox *bb) {
    ng_zero(ng, (uint32_t)sizeof(*ng));
    ng->magic = AM_CAN_MAILBOX_MAGIC;
    ng->abi_version = AM_NEXTGEN_ABI;
    ng->cl_wot_mult = 1.0f;
    ng->target_lambda = 1.0f;

    if (bb != (AtlasModBlackBox *)0) {
        ng_zero(bb, (uint32_t)sizeof(*bb));
        bb->magic = AM_BLACKBOX_MAGIC;
    }
}

/* Stage 1 (PRE-CORE): Validate CAN heartbeat & populate coherent single-generation virtual sensors (H4 + H7 fix!) */
/* Populate a single immutable 28-byte CAN sensor bank from staging mailbox (H-03 + M-07 fix!) */
static void build_can_bank(const AtlasModNextGenConfig *ng_cfg,
                           const AtlasModCanMailbox *can_mb,
                           uint32_t seq_val,
                           AtlasModCanBank *bank) {
    uint32_t raw_mask = (seq_val > 0u) ? can_mb->valid_mask : 0u;
    uint8_t clean_mask = 0u;
    int i;

    ng_zero(bank, (uint32_t)sizeof(*bank));
    bank->seq = seq_val;

    if ((raw_mask & AM_CAN_VALID_WIDEBAND) != 0u &&
        am_is_finite(can_mb->wideband_lambda) &&
        can_mb->wideband_lambda >= 0.60f && can_mb->wideband_lambda <= 1.50f) {
        bank->wb_x1000 = (uint16_t)(can_mb->wideband_lambda * 1000.0f + 0.5f);
        clean_mask |= (uint8_t)AM_CAN_VALID_WIDEBAND;
    }
    if ((raw_mask & AM_CAN_VALID_ETHANOL) != 0u &&
        am_is_finite(can_mb->ethanol_pct) &&
        can_mb->ethanol_pct >= 0.0f && can_mb->ethanol_pct <= 100.0f) {
        bank->eth_x100 = (uint16_t)(can_mb->ethanol_pct * 100.0f + 0.5f);
        clean_mask |= (uint8_t)AM_CAN_VALID_ETHANOL;
    }
    if ((raw_mask & AM_CAN_VALID_FUEL_P) != 0u &&
        am_is_finite(can_mb->fuel_pressure_kpa) &&
        can_mb->fuel_pressure_kpa >= 0.0f && can_mb->fuel_pressure_kpa <= 1200.0f) {
        bank->fp_x10 = (uint16_t)(can_mb->fuel_pressure_kpa * 10.0f + 0.5f);
        clean_mask |= (uint8_t)AM_CAN_VALID_FUEL_P;
    }
    if ((raw_mask & AM_CAN_VALID_OIL) != 0u &&
        am_is_finite(can_mb->oil_pressure_kpa) &&
        can_mb->oil_pressure_kpa >= 0.0f && can_mb->oil_pressure_kpa <= 1200.0f) {
        bank->oil_p_x10 = (uint16_t)(can_mb->oil_pressure_kpa * 10.0f + 0.5f);
        clean_mask |= (uint8_t)AM_CAN_VALID_OIL;
        if (am_is_finite(can_mb->oil_temp_c) &&
            can_mb->oil_temp_c >= -40.0f && can_mb->oil_temp_c <= 200.0f) {
            float ot = can_mb->oil_temp_c * 10.0f;
            bank->oil_t_x10 = (int16_t)((ot >= 0.0f) ? (ot + 0.5f) : (ot - 0.5f));
            bank->oil_t_ok = 1u;
        }
    }
    if ((raw_mask & AM_CAN_VALID_EGT) != 0u) {
        clean_mask |= (uint8_t)AM_CAN_VALID_EGT;
        for (i = 0; i < 4; ++i) {
            if (am_is_finite(can_mb->egt_c[i]) && can_mb->egt_c[i] >= ng_cfg->cyl_egt_limit_c) {
                bank->egt_cyl = (uint8_t)(i + 1);
                break;
            }
        }
    }
    if ((raw_mask & AM_CAN_VALID_WHEELS) != 0u) {
        /* M-07 fix: 0.0 km/h stopped wheels are a valid CAN sensor measurement ([-0.5..350.0] km/h)!
         * Minimum speed >= 5.0 km/h is enforced exclusively inside 4-Wheel TC slip calculation! */
        int all_ok = 1;
        for (i = 0; i < 4; ++i) {
            if (!am_is_finite(can_mb->wheel_kph[i]) ||
                can_mb->wheel_kph[i] < -0.5f || can_mb->wheel_kph[i] > 350.0f) {
                all_ok = 0;
                break;
            }
        }
        if (all_ok) {
            for (i = 0; i < 4; ++i) {
                float wk = (can_mb->wheel_kph[i] > 0.0f) ? can_mb->wheel_kph[i] : 0.0f;
                bank->wheel_x100[i] = (uint16_t)(wk * 100.0f + 0.5f);
            }
            clean_mask |= (uint8_t)AM_CAN_VALID_WHEELS;
        }
    }
    if ((raw_mask & AM_CAN_VALID_STEER) != 0u &&
        am_is_finite(can_mb->steer_angle_deg) &&
        can_mb->steer_angle_deg >= -1080.0f && can_mb->steer_angle_deg <= 1080.0f) {
        float st = can_mb->steer_angle_deg * 20.0f;
        bank->steer_x20 = (int16_t)((st >= 0.0f) ? (st + 0.5f) : (st - 0.5f));
        clean_mask |= (uint8_t)AM_CAN_VALID_STEER;
    }
    bank->valid_mask = clean_mask;
}

void am_can_commit_b8_snapshot(const AtlasModNextGenConfig *ng_cfg,
                               const AtlasModCanMailbox *can_mb,
                               AtlasModPhysicsState *phys,
                               uint32_t committed_seq) {
    uint8_t cur_idx, next_idx;
    uint32_t wseq;
    int own_seqlock = 0;
    if (ng_cfg == (const AtlasModNextGenConfig *)0 ||
        can_mb == (const AtlasModCanMailbox *)0 ||
        phys == (AtlasModPhysicsState *)0) {
        return;
    }
    if (phys->magic != AM_PHYSICS_MAGIC) {
        am_phys_init(phys);
    }
    wseq = *(const volatile uint32_t *)&phys->can_write_seq;
    if ((wseq & 1u) == 0u) {
        *(volatile uint32_t *)&phys->can_write_seq = (wseq | 1u);
        own_seqlock = 1;
        AM_COMPILER_BARRIER();
    }
    /* H-03 fix: stage complete generation into INACTIVE ping-pong bank (preserving 7-bit bridge epoch),
     * then publish via 1-byte flip! */
    cur_idx = (uint8_t)(*(const volatile uint8_t *)&phys->can_published_bank & 1u);
    next_idx = (uint8_t)((cur_idx ^ 1u) & 1u);
    {
        uint8_t cur_ep = (uint8_t)(phys->can_banks[cur_idx].bank_pad & 0x7Fu);
        build_can_bank(ng_cfg, can_mb, committed_seq, &phys->can_banks[next_idx]);
        phys->can_banks[next_idx].bank_pad = cur_ep;
    }
    AM_COMPILER_BARRIER();
    *(volatile uint8_t *)&phys->can_published_bank = next_idx;
    *(volatile uint8_t *)&phys->can_b8_valid = 1u;
    *(volatile uint8_t *)&phys->can_b8_mode = 1u;
    AM_COMPILER_BARRIER();
    if (own_seqlock) {
        *(volatile uint32_t *)&phys->can_write_seq = ((wseq | 1u) + 1u);
    }
}

void am_nextgen_ingest_can_coherent(const AtlasModConfig *cfg,
                                    const AtlasModNextGenConfig *ng_cfg,
                                    const AtlasModCanMailbox *can_mb,
                                    AtlasModNextGenState *ng,
                                    AtlasModPhysicsState *phys,
                                    AtlasModResolvedSensors *sens) {
    uint32_t hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;
    uint32_t can_alive = 0u;
    AtlasModPhysicsState stack_phys;
    AtlasModPhysicsState *lp = phys;
    AtlasModCanBank snap;

    ng_zero(&snap, (uint32_t)sizeof(snap));
    if (lp == (AtlasModPhysicsState *)0) {
        am_phys_init(&stack_phys);
        lp = &stack_phys;
    } else if (lp->magic != AM_PHYSICS_MAGIC) {
        am_phys_init(lp);
    }

    ng_zero(sens, (uint32_t)sizeof(*sens));
    ng->magic = AM_CAN_MAILBOX_MAGIC;
    ng->abi_version = AM_NEXTGEN_ABI;

    if ((ng_cfg->ng_feature_mask & AM_NG_CAN_SENSORS) != 0u &&
        can_mb != (const AtlasModCanMailbox *)0) {
        uint32_t timeout_ticks = am_ms_to_ticks(ng_cfg->can_timeout_ms, hz);
        uint8_t b8_mode = *(const volatile uint8_t *)&lp->can_b8_mode;

        if (b8_mode != 0u) {
            /* H-03A + H-03B ABA-Free Seqlock-Verified Ping-Pong Committed Bank Path:
             *  - Verifies 32-bit monotonic `can_write_seq` AND `can_published_bank` across the entire 28-byte
             *    stack copy (with 1 bounded retry), defeating 2-publication ABA bank wrap!
             *  - Requires strictly forward `am_can_seq_is_newer(snap.seq, ng->prev_can_seq)` progression!
             *  - On persistent writer contention across both attempts, fails closed (`can_alive = 0`, preserving
             *    active oil/lean/ethanol protection)! */
            int copied_ok = 0;
            int invalidated = 0;
            int attempt;
            for (attempt = 0; attempt < 2; ++attempt) {
                uint32_t g1 = *(const volatile uint32_t *)&lp->can_write_seq;
                uint8_t b8_valid1, idx1, idx2, b8_valid2;
                uint32_t mb_magic1, mb_magic2, g2;
                AM_COMPILER_BARRIER();
                b8_valid1 = *(const volatile uint8_t *)&lp->can_b8_valid;
                mb_magic1 = *(const volatile uint32_t *)&can_mb->magic;
                if (b8_valid1 == 0u || mb_magic1 != AM_CAN_MAILBOX_MAGIC) {
                    AM_COMPILER_BARRIER();
                    g2 = *(const volatile uint32_t *)&lp->can_write_seq;
                    if ((g1 & 1u) == 0u && g2 == g1) {
                        invalidated = 1;
                        break;
                    }
                    continue;
                }
                idx1 = (uint8_t)(*(const volatile uint8_t *)&lp->can_published_bank & 1u);
                ng_copy(&snap, &lp->can_banks[idx1], (uint32_t)sizeof(snap));
                AM_COMPILER_BARRIER();
                idx2 = (uint8_t)(*(const volatile uint8_t *)&lp->can_published_bank & 1u);
                b8_valid2 = *(const volatile uint8_t *)&lp->can_b8_valid;
                mb_magic2 = *(const volatile uint32_t *)&can_mb->magic;
                g2 = *(const volatile uint32_t *)&lp->can_write_seq;
                if (idx2 == idx1 && g2 == g1 && b8_valid2 != 0u && mb_magic2 == AM_CAN_MAILBOX_MAGIC) {
                    copied_ok = 1;
                    break;
                }
                if ((g2 & 1u) == 0u && (b8_valid2 == 0u || mb_magic2 != AM_CAN_MAILBOX_MAGIC)) {
                    invalidated = 1;
                    break;
                }
            }
            if (invalidated) {
                ng->can_seq_inited = 0u;
                can_alive = 0u;
            } else if (!copied_ok) {
                /* Continuous multi-publication preemption across both attempts: fail closed (never use torn snap!) */
                ng_zero(&snap, (uint32_t)sizeof(snap));
                if (ng->can_seq_inited != 0u && ng->can_age_ticks < 0xFFFFu) {
                    ng->can_age_ticks++;
                }
                can_alive = 0u;
            } else {
                uint8_t want_init = (uint8_t)(((snap.bank_pad & 0x7Fu) << 1) | 1u);
                if (ng->can_seq_inited != want_init) {
                    /* First commit of a fresh boot or new bridge epoch:
                     *  - Seed prev_can_seq and require one subsequent advancing commit before marking CAN live!
                     *  - H-03A.2 fix: if post-flush wideband freshness lockout is active from a prior epoch
                     *    (including a mid-tick restart during the final flush tick!), rebase wb_lockout_seq to
                     *    this new epoch's seed sequence so the 2nd advancing commit unlocks immediately! */
                    if (lp->wb_need_fresh_seq != 0u) {
                        lp->wb_need_fresh_seq = want_init;
                        lp->wb_lockout_seq = snap.seq;
                    }
                    ng->prev_can_seq = snap.seq;
                    ng->can_age_ticks = timeout_ticks + 1u;
                    ng->can_seq_inited = want_init;
                    can_alive = 0u;
                } else if (am_can_seq_is_newer(snap.seq, ng->prev_can_seq)) {
                    ng->prev_can_seq = snap.seq;
                    ng->can_age_ticks = 0u;
                    can_alive = snap.valid_mask;
                } else if (snap.seq == ng->prev_can_seq) {
                    if (ng->can_age_ticks < 0xFFFFu) ng->can_age_ticks++;
                    if (ng->can_age_ticks <= timeout_ticks) {
                        can_alive = snap.valid_mask;
                    }
                } else {
                    /* Backward/older sequence number: reject as stale! */
                    if (ng->can_age_ticks < 0xFFFFu) ng->can_age_ticks++;
                    can_alive = 0u;
                }
            }
        } else {
            /* Direct-RAM / Host C99 Seqlock Path (when am_hook_can_b8 has not taken ownership) */
            uint32_t wseq1 = *(const volatile uint32_t *)&lp->can_write_seq;
            uint8_t cur_idx = (uint8_t)(lp->can_published_bank & 1u);
            if ((wseq1 & 1u) != 0u) {
                if (ng->can_seq_inited != 0u) {
                    if (ng->can_age_ticks < 0xFFFFu) ng->can_age_ticks++;
                    if (ng->can_age_ticks <= timeout_ticks) {
                        ng_copy(&snap, &lp->can_banks[cur_idx], (uint32_t)sizeof(snap));
                        can_alive = snap.valid_mask;
                    }
                }
            } else {
                uint32_t mb_magic1 = *(const volatile uint32_t *)&can_mb->magic;
                uint32_t mb_seq = *(const volatile uint32_t *)&can_mb->heartbeat_seq;
                if (mb_magic1 != AM_CAN_MAILBOX_MAGIC) {
                    uint32_t wseq_chk = *(const volatile uint32_t *)&lp->can_write_seq;
                    if (wseq_chk == wseq1) {
                        ng->can_seq_inited = 0u;
                        lp->can_banks[cur_idx].valid_mask = 0u;
                    } else if (ng->can_seq_inited != 0u && ng->can_age_ticks < 0xFFFFu) {
                        ng->can_age_ticks++;
                        if (ng->can_age_ticks <= timeout_ticks) {
                            ng_copy(&snap, &lp->can_banks[cur_idx], (uint32_t)sizeof(snap));
                            can_alive = snap.valid_mask;
                        }
                    }
                } else if (ng->can_seq_inited == 0u) {
                    uint32_t mb_magic2 = *(const volatile uint32_t *)&can_mb->magic;
                    uint32_t wseq2 = *(const volatile uint32_t *)&lp->can_write_seq;
                    if (wseq2 == wseq1 && mb_magic2 == AM_CAN_MAILBOX_MAGIC) {
                        ng->prev_can_seq = mb_seq;
                        ng->can_age_ticks = timeout_ticks + 1u;
                        ng->can_seq_inited = 1u;
                        lp->can_banks[cur_idx].valid_mask = 0u;
                    }
                } else if (am_can_seq_is_newer(mb_seq, ng->prev_can_seq)) {
                    AtlasModCanBank cand;
                    uint32_t mb_magic2, wseq2;
                    build_can_bank(ng_cfg, can_mb, mb_seq, &cand);
                    mb_magic2 = *(const volatile uint32_t *)&can_mb->magic;
                    wseq2 = *(const volatile uint32_t *)&lp->can_write_seq;
                    if (wseq2 == wseq1 && mb_magic2 == AM_CAN_MAILBOX_MAGIC) {
                        uint8_t next_idx = (uint8_t)((cur_idx ^ 1u) & 1u);
                        ng_copy(&lp->can_banks[next_idx], &cand, (uint32_t)sizeof(cand));
                        lp->can_published_bank = next_idx;
                        ng_copy(&snap, &cand, (uint32_t)sizeof(snap));
                        ng->prev_can_seq = mb_seq;
                        ng->can_age_ticks = 0u;
                        can_alive = snap.valid_mask;
                    } else if (mb_magic2 != AM_CAN_MAILBOX_MAGIC && wseq2 == wseq1) {
                        ng->can_seq_inited = 0u;
                        lp->can_banks[cur_idx].valid_mask = 0u;
                    } else if (ng->can_age_ticks < 0xFFFFu) {
                        ng->can_age_ticks++;
                        if (ng->can_age_ticks <= timeout_ticks) {
                            ng_copy(&snap, &lp->can_banks[cur_idx], (uint32_t)sizeof(snap));
                            can_alive = snap.valid_mask;
                        }
                    }
                } else {
                    uint32_t mb_magic2 = *(const volatile uint32_t *)&can_mb->magic;
                    uint32_t wseq2 = *(const volatile uint32_t *)&lp->can_write_seq;
                    if (mb_magic2 != AM_CAN_MAILBOX_MAGIC && wseq2 == wseq1) {
                        ng->can_seq_inited = 0u;
                        lp->can_banks[cur_idx].valid_mask = 0u;
                    } else {
                        if (ng->can_age_ticks < 0xFFFFu) ng->can_age_ticks++;
                        if (ng->can_age_ticks <= timeout_ticks) {
                            if (phys == (AtlasModPhysicsState *)0) {
                                build_can_bank(ng_cfg, can_mb, mb_seq, &snap);
                            } else {
                                ng_copy(&snap, &lp->can_banks[cur_idx], (uint32_t)sizeof(snap));
                            }
                            can_alive = snap.valid_mask;
                        }
                    }
                }
            }
        }
    } else {
        ng->can_seq_inited = 0u;
    }

    ng->can_active_mask = can_alive;
    sens->can_active_mask = can_alive;

    /* Unpack exclusively from stack-local verified `snap` (zero post-check shared-SRAM reads!) */
    if ((can_alive & AM_CAN_VALID_WIDEBAND) != 0u) {
        sens->wb_lambda = (float)snap.wb_x1000 * 0.001f;
        sens->wb_fresh = 1u;
        sens->wb_from_can = 1u;
    }
    if ((can_alive & AM_CAN_VALID_ETHANOL) != 0u) {
        sens->ethanol_pct = (float)snap.eth_x100 * 0.01f;
        sens->ethanol_from_can = 1u;
    }
    if ((can_alive & AM_CAN_VALID_FUEL_P) != 0u) {
        sens->fuel_pressure_kpa = (float)snap.fp_x10 * 0.1f;
        sens->fp_from_can = 1u;
    }
    if ((can_alive & AM_CAN_VALID_OIL) != 0u) {
        sens->oil_pressure_kpa = (float)snap.oil_p_x10 * 0.1f;
        sens->oil_from_can = 1u;
        if (snap.oil_t_ok != 0u) {
            sens->oil_temp_c = (float)snap.oil_t_x10 * 0.1f;
            sens->oil_temp_valid = 1u;
        }
    }
    if ((can_alive & AM_CAN_VALID_EGT) != 0u) {
        sens->egt_overtemp_cyl = snap.egt_cyl;
    }
    if ((can_alive & AM_CAN_VALID_WHEELS) != 0u) {
        int wi_i;
        for (wi_i = 0; wi_i < 4; ++wi_i) {
            sens->wheel_kph[wi_i] = (float)snap.wheel_x100[wi_i] * 0.01f;
        }
    }
    if ((can_alive & AM_CAN_VALID_STEER) != 0u) {
        sens->steer_angle_deg = (float)snap.steer_x20 * 0.05f;
    }
}

void am_nextgen_ingest_can(const AtlasModConfig *cfg,
                           const AtlasModNextGenConfig *ng_cfg,
                           const AtlasModCanMailbox *can_mb,
                           AtlasModNextGenState *ng,
                           AtlasModResolvedSensors *sens) {
    am_nextgen_ingest_can_coherent(cfg, ng_cfg, can_mb, ng, (AtlasModPhysicsState *)0, sens);
}

/* Stage 2 (PRE-FINAL-ARBITRATION): CL WOT PID, Opt-In Auto-VE, 4W TC, OEM Per-Cyl Knock */
void am_nextgen_control_coherent(const AtlasModConfig *cfg,
                                 const AtlasModNextGenConfig *ng_cfg,
                                 const AtlasModInputs *in,
                                 const AtlasModCanMailbox *can_mb,
                                 const AtlasModResolvedSensors *sens,
                                 AtlasModPhysicsState *phys,
                                 AtlasModTelemetry *tel,
                                 AtlasModRttRam *rtt,
                                 AtlasModNextGenState *ng) {
    uint32_t hz = (cfg->tick_hz > 0u) ? cfg->tick_hz : 100u;
    float dt_s = 1.0f / (float)hz;
    float rpm = am_clampf(am_sanitize(in->rpm, 0.0f), 0.0f, 12000.0f);
    float map_kpa = am_clampf(tel->map_kpa, 5.0f, 550.0f);
    uint32_t can_alive = (sens != (const AtlasModResolvedSensors *)0) ? sens->can_active_mask : 0u;
    int i;

    /* Oil Temp & Per-Cylinder EGT fault flags (final ceilings applied by am_safety_arbitrate!) */
    ng->oil_overtemp = 0u;
    ng->egt_overtemp_cyl = 0u;
    tel->fault_flags &= ~(AM_FAULT_OIL_OVERTEMP | AM_FAULT_EGT_OVERTEMP);
    if (sens != (const AtlasModResolvedSensors *)0 && sens->oil_temp_valid != 0u &&
        sens->oil_temp_c >= ng_cfg->oil_temp_limit_c) {
        ng->oil_overtemp = 1u;
        tel->fault_flags |= AM_FAULT_OIL_OVERTEMP;
        if (tel->active_rev_cut_rpm > ng_cfg->oil_temp_rev_limit) {
            tel->active_rev_cut_rpm = ng_cfg->oil_temp_rev_limit;
            tel->active_rev_resume_rpm = ng_cfg->oil_temp_rev_limit - 150.0f;
        }
    }
    if (sens != (const AtlasModResolvedSensors *)0 && sens->egt_overtemp_cyl != 0u) {
        ng->egt_overtemp_cyl = sens->egt_overtemp_cyl;
        tel->fault_flags |= AM_FAULT_EGT_OVERTEMP;
        tel->fuel_mult *= 1.06f;
    }

    /* Push current (rpm, map) into ~40 ms time-strided exhaust transport-delay FIFO (M-06 fix:
     * 4 slots x 10 ms/slot = ~40 ms on BOTH 100 Hz host AND 1,000 Hz SH-2E target!) */
    float delayed_rpm;
    float delayed_map;
    {
        uint32_t stride = am_ms_to_ticks(10u, hz);
        if (stride < 1u) stride = 1u;
        if (stride > 250u) stride = 250u;
        if (ng->delay_rpm[0] == 0.0f && ng->delay_map[0] == 0.0f) {
            for (i = 0; i < AM_AUTOVE_DELAY_TICKS; ++i) {
                ng->delay_rpm[i] = rpm;
                ng->delay_map[i] = map_kpa;
            }
        }
        delayed_rpm = ng->delay_rpm[ng->delay_idx % AM_AUTOVE_DELAY_TICKS];
        delayed_map = ng->delay_map[ng->delay_idx % AM_AUTOVE_DELAY_TICKS];
        if (phys == (AtlasModPhysicsState *)0) {
            ng->delay_rpm[ng->delay_idx] = rpm;
            ng->delay_map[ng->delay_idx] = map_kpa;
            ng->delay_idx = (uint8_t)((ng->delay_idx + 1u) % AM_AUTOVE_DELAY_TICKS);
        } else {
            phys->delay_sub_ticks++;
            if (phys->delay_sub_ticks >= (uint8_t)stride) {
                phys->delay_sub_ticks = 0u;
                ng->delay_rpm[ng->delay_idx] = rpm;
                ng->delay_map[ng->delay_idx] = map_kpa;
                ng->delay_idx = (uint8_t)((ng->delay_idx + 1u) % AM_AUTOVE_DELAY_TICKS);
            }
        }
    }

    /* =====================================================================
     * FEATURE 2: Closed-Loop WOT Wideband PID + Opt-In Auto-VE (C6 + H-05 + H-06 + H-07 FIXED!)
     * ===================================================================== */
    ng->cl_wot_active = 0u;
    ng->autove_active = 0u;
    {
        int wb_fresh = (sens != (const AtlasModResolvedSensors *)0 && sens->wb_fresh != 0u);
        int wb_from_can = (sens != (const AtlasModResolvedSensors *)0 && sens->wb_from_can != 0u);
        float wb_lam = wb_fresh ? sens->wb_lambda : 0.0f;
        /* H-05 + H-07 fix: ONLY actual fuel interruption (4-cyl OEM cut, partial OEM cut, PIN lock,
         * fuel-cut request, open-DBW preload, or RI single-cyl omit) triggers exhaust-flush lockout!
         * Timing-retard alone (AM_STAT_TIMING_RETARD_CUT / ALS) continues injecting fuel and MUST NOT
         * reset wideband lean protection! */
        int any_real_fuel_cut = (in->oem_fuel_cut != 0u) ||
                                (in->oem_fuel_cut_mask != 0u) ||
                                (in->eff_fuel_cut_mask != 0u) ||
                                ((tel->status_flags & (AM_STAT_PIN_LOCKED | AM_STAT_FUEL_CUT_REQ |
                                                       AM_STAT_PRELOAD_ACTIVE)) != 0u) ||
                                (tel->ri_omit_active != 0u);
        int in_flush = 0;
        int wait_fresh_wb = 0;

        if (any_real_fuel_cut) {
            uint32_t flush_ticks = am_ms_to_ticks(100u, hz);
            if (flush_ticks < (uint32_t)(AM_AUTOVE_DELAY_TICKS + 4u)) {
                flush_ticks = (uint32_t)(AM_AUTOVE_DELAY_TICKS + 4u);
            }
            if (flush_ticks > 250u) flush_ticks = 250u;
            ng->post_cut_lockout_ticks = (uint8_t)flush_ticks;
            in_flush = 1;
            if (phys != (AtlasModPhysicsState *)0 && wb_from_can) {
                phys->wb_need_fresh_seq = (ng->can_seq_inited != 0u) ? ng->can_seq_inited : 1u;
                phys->wb_lockout_seq = ng->prev_can_seq;
            }
            tel->fault_flags &= ~AM_FAULT_WB_LEAN;
        } else if (ng->post_cut_lockout_ticks > 0u) {
            /* H-06 fix: evaluate lockout BEFORE decrementing so all 100 full fueled ticks stay locked out,
             * and record every CAN seq seen during flush so only a POST-flush sample can re-enable control! */
            in_flush = 1;
            ng->post_cut_lockout_ticks--;
            if (phys != (AtlasModPhysicsState *)0 && wb_from_can) {
                phys->wb_need_fresh_seq = (ng->can_seq_inited != 0u) ? ng->can_seq_inited : 1u;
                phys->wb_lockout_seq = ng->prev_can_seq;
            }
            tel->fault_flags &= ~AM_FAULT_WB_LEAN;
        } else if (phys != (AtlasModPhysicsState *)0 && phys->wb_need_fresh_seq != 0u) {
            if (wb_fresh && !wb_from_can) {
                phys->wb_need_fresh_seq = 0u;
            } else if (wb_fresh && wb_from_can &&
                       (ng->can_seq_inited != phys->wb_need_fresh_seq ||
                        am_can_seq_is_newer(ng->prev_can_seq, phys->wb_lockout_seq))) {
                phys->wb_need_fresh_seq = 0u;
            } else {
                wait_fresh_wb = 1;
                tel->fault_flags &= ~AM_FAULT_WB_LEAN;
            }
        }

        if ((ng_cfg->ng_feature_mask & AM_NG_CL_WOT_LAMBDA) != 0u && wb_fresh &&
            !any_real_fuel_cut && !in_flush && !wait_fresh_wb &&
            (tel->status_flags & AM_STAT_TIMING_RETARD_CUT) == 0u &&
            map_kpa >= ng_cfg->cl_wot_min_map_kpa &&
            rpm >= ng_cfg->cl_wot_min_rpm &&
            am_is_finite(in->ect_c) && in->ect_c >= ng_cfg->cl_wot_min_ect_c &&
            tel->active_mode == AM_MODE_NORMAL &&
            (tel->fault_flags & (AM_FAULT_MAP_SENSOR | AM_FAULT_FP_LOW_ACTIVE)) == 0u) {
            float tgt = am_interp_2d(ng_cfg->lambda_rpm_axis, AM_LAMBDA_RPM_BINS,
                                     ng_cfg->lambda_map_axis, AM_LAMBDA_MAP_BINS,
                                     &ng_cfg->target_lambda[0][0], rpm, map_kpa);
            float err = wb_lam - tgt;
            float trim;

            ng->target_lambda = tgt;
            ng->measured_lambda = wb_lam;
            ng->lambda_err = err;
            ng->cl_wot_active = 1u;

            ng->cl_wot_integrator = am_clampf(
                ng->cl_wot_integrator + (err / tgt) * ng_cfg->cl_wot_ki * dt_s,
                -ng_cfg->cl_wot_max_trim, ng_cfg->cl_wot_max_trim);
            trim = am_clampf((err / tgt) * ng_cfg->cl_wot_kp + ng->cl_wot_integrator,
                             -ng_cfg->cl_wot_max_trim, ng_cfg->cl_wot_max_trim);
            ng->cl_wot_mult = 1.0f + trim;
            tel->fuel_mult *= ng->cl_wot_mult;

            /* Severe lean safety override (with clean recovery when err drops!) */
            if (err >= ng_cfg->cl_wot_lean_cut_err) {
                tel->fault_flags |= AM_FAULT_WB_LEAN;
            }

            /* Opt-In Auto-VE:
             *  - Requires AM_NG_AUTO_VE_LEARN AND explicit operator AM_RTT_AUTOVE_ARMED + AM_RTT_VE_ENABLE!
             *  - NEVER re-asserts AM_RTT_VE_ENABLE after operator disarm!
             *  - Inhibited on ANY active fault (including AM_FAULT_WB_LEAN)!
             *  - Requires steady TPS, steady RPM (|dRPM| <= 60), steady MAP (|dMAP| <= 5 kPa)!
             *  - Attributes lambda to transport-delayed (delayed_rpm, delayed_map)! */
            if ((ng_cfg->ng_feature_mask & AM_NG_AUTO_VE_LEARN) != 0u &&
                rtt != (AtlasModRttRam *)0 && am_rtt_is_valid(rtt) &&
                (rtt->active_mask & (AM_RTT_VE_ENABLE | AM_RTT_AUTOVE_ARMED)) ==
                    (AM_RTT_VE_ENABLE | AM_RTT_AUTOVE_ARMED) &&
                tel->fault_flags == 0u &&
                rpm >= ng_cfg->autove_min_rpm &&
                delayed_rpm >= ng_cfg->autove_min_rpm &&
                delayed_map >= ng_cfg->cl_wot_min_map_kpa) {
                float dtps = ng_fabsf(in->throttle_pct - ng->prev_tps_pct);
                float drpm = ng_fabsf(rpm - ng->prev_rpm);
                float dmap = ng_fabsf(map_kpa - ng->prev_map_kpa);
                uint32_t settle = am_ms_to_ticks(ng_cfg->autove_settle_ms, hz);
                if (dtps <= ng_cfg->autove_max_dtps && drpm <= 60.0f && dmap <= 5.0f) {
                    ng->autove_steady_ticks++;
                    if (ng->autove_steady_ticks >= settle) {
                        int r_idx = nearest_bin(cfg->ve_rpm_axis, AM_VE_RPM_BINS, delayed_rpm);
                        int c_idx = nearest_bin(cfg->ve_map_kpa_axis, AM_VE_MAP_BINS, delayed_map);
                        float flash_ve = cfg->ve_table_pct[r_idx][c_idx];
                        float cur_ve = rtt->ve_table_pct[r_idx][c_idx];
                        float ratio = am_clampf(wb_lam / tgt, 0.85f, 1.15f);
                        float target_ve = cur_ve * ratio;
                        float next_ve = cur_ve + (target_ve - cur_ve) * ng_cfg->autove_learn_gain;
                        float lo_ve = flash_ve * (1.0f - ng_cfg->autove_max_delta_pct * 0.01f);
                        float hi_ve = flash_ve * (1.0f + ng_cfg->autove_max_delta_pct * 0.01f);
                        next_ve = am_clampf(next_ve, lo_ve, hi_ve);
                        if (am_is_finite(next_ve)) {
                            rtt->ve_table_pct[r_idx][c_idx] = next_ve;
                            rtt->revision_counter++;
                            ng->autove_active = 1u;
                            ng->autove_updates++;
                            ng->autove_last_row = (uint8_t)r_idx;
                            ng->autove_last_col = (uint8_t)c_idx;
                            ng->autove_last_ve_pct = next_ve;
                            ng->cl_wot_integrator *= (1.0f - ng_cfg->autove_learn_gain);
                            /* Reset settle counter so we wait another transport-delay window before next update */
                            ng->autove_steady_ticks = 0u;
                        }
                    }
                } else {
                    ng->autove_steady_ticks = 0u;
                }
            } else {
                ng->autove_steady_ticks = 0u;
            }
        } else {
            ng->cl_wot_integrator *= 0.90f;
            ng->cl_wot_mult = 1.0f;
            ng->autove_steady_ticks = 0u;
        }
    }
    ng->prev_tps_pct = in->throttle_pct;
    ng->prev_rpm = rpm;
    ng->prev_map_kpa = map_kpa;

    /* =====================================================================
     * FEATURE 3: 4-Wheel Ackermann Traction Control (M1 plausibility + hysteresis!)
     * ===================================================================== */
    ng->tc_spark_retard_deg = 0.0f;
    ng->tc_boost_pull_kpa = 0.0f;
    ng->wheel_slip_raw_pct = 0.0f;
    ng->wheel_slip_corr_pct = 0.0f;
    if ((ng_cfg->ng_feature_mask & AM_NG_TC_4WHEEL_SPARK) != 0u &&
        (can_alive & AM_CAN_VALID_WHEELS) != 0u &&
        can_mb != (const AtlasModCanMailbox *)0 &&
        in->vss_kph >= ng_cfg->tc_min_vss_kph &&
        in->throttle_pct >= ng_cfg->tc_min_tps_pct) {
        float w[4];
        float w_min = 999.0f, w_max = 0.0f;
        int wheels_plausible = 1;
        float vss = am_clampf(in->vss_kph, 1.0f, 350.0f);

        /* M-10 fix: consume wheel speeds & steering angle from stack-local generation-matched `sens`
         * so an intervening CAN publication between ingestion and TC NEVER mixes two generations! */
        for (i = 0; i < 4; ++i) {
            float wi = (sens != (const AtlasModResolvedSensors *)0)
                     ? sens->wheel_kph[i]
                     : can_mb->wheel_kph[i];
            if (!am_is_finite(wi) || wi < 5.0f || wi > 350.0f) {
                wheels_plausible = 0;
                break;
            }
            w[i] = wi;
            /* Per-wheel plausibility vs independent OEM VSS: reject broken/dropped sensor
             * (e.g. [80, 80, 80, 6] when VSS = 80 kph fails 0.55x..1.65x plausibility!) */
            if (w[i] < (vss * 0.55f) || w[i] > (vss * 1.65f)) {
                wheels_plausible = 0;
                break;
            }
            if (w[i] < w_min) w_min = w[i];
            if (w[i] > w_max) w_max = w[i];
        }

        if (wheels_plausible) {
            float ackermann_pct = 0.0f;
            uint8_t tc_idx = (can_mb->tc_mode_override >= 1u && can_mb->tc_mode_override <= 4u)
                           ? (uint8_t)(can_mb->tc_mode_override - 1u)
                           : (in->si_drive < 3u ? in->si_drive : 1u);
            float raw_slip = ((w_max - w_min) / w_min) * 100.0f;
            float true_slip;
            float tgt_slip = ng_cfg->tc_slip_targets_pct[tc_idx];
            float thresh_on = tgt_slip;
            float thresh_off = (tgt_slip > 1.0f) ? (tgt_slip - 1.0f) : 0.0f;
            float steer_deg = (sens != (const AtlasModResolvedSensors *)0)
                            ? sens->steer_angle_deg
                            : can_mb->steer_angle_deg;

            if ((can_alive & AM_CAN_VALID_STEER) != 0u &&
                am_is_finite(steer_deg) &&
                ng_cfg->tc_steer_ratio > 1.0f && ng_cfg->tc_wheelbase_m > 0.5f) {
                float road_rad = (ng_fabsf(steer_deg) / ng_cfg->tc_steer_ratio) * 0.01745329f;
                ackermann_pct = (ng_cfg->tc_track_m / ng_cfg->tc_wheelbase_m) * road_rad * 100.0f;
                ackermann_pct = am_clampf(ackermann_pct, 0.0f, 18.0f);
            }

            true_slip = raw_slip - ackermann_pct;
            if (true_slip < 0.0f) true_slip = 0.0f;

            ng->tc_mode_idx = tc_idx;
            ng->tc_slip_target_pct = tgt_slip;
            ng->wheel_slip_raw_pct = raw_slip;
            ng->wheel_slip_corr_pct = true_slip;

            if (tgt_slip < 90.0f &&
                ((ng->tc_active == 0u && true_slip > thresh_on) ||
                 (ng->tc_active != 0u && true_slip > thresh_off))) {
                float excess = (true_slip > tgt_slip) ? (true_slip - tgt_slip) : 0.5f;
                float spk_pull = am_clampf(excess * ng_cfg->tc_spark_gain_deg,
                                           ng_cfg->tc_max_spark_retard, 0.0f);
                ng->tc_spark_retard_deg = spk_pull;
                tel->timing_delta_deg += spk_pull;
                ng->tc_active = 1u;
                tel->status_flags |= AM_STAT_TRACTION_ACTIVE;

                if (excess > 4.0f) {
                    float bst_pull = am_clampf((excess - 4.0f) * ng_cfg->tc_boost_gain_kpa,
                                               0.0f, ng_cfg->tc_max_boost_pull);
                    ng->tc_boost_pull_kpa = bst_pull;
                    tel->traction_boost_trim_kpa += bst_pull;
                }
            } else {
                ng->tc_active = 0u;
            }
        } else {
            ng->tc_active = 0u;
        }
    } else {
        ng->tc_active = 0u;
    }

    /* =====================================================================
     * FEATURE 4: OEM Crank-Synced Per-Cylinder Knock Attribution (H6 FIXED!)
     * Reads verified factory E165..E168 Knock Sum Cylinder 1..4 counters!
     * ===================================================================== */
    if ((ng_cfg->ng_feature_mask & AM_NG_PER_CYL_KNOCK) != 0u) {
        if (ng->knock_sum_inited == 0u) {
            for (i = 0; i < 4; ++i) {
                ng->prev_knock_sum[i] = in->knock_sum_cyl[i];
            }
            ng->knock_sum_inited = 1u;
        } else {
            int any_cyl_knocked = 0;
            float fbkc = am_sanitize(in->fbkc_deg, 0.0f);
            for (i = 0; i < 4; ++i) {
                uint8_t cur = in->knock_sum_cyl[i];
                uint8_t delta = (uint8_t)(cur - ng->prev_knock_sum[i]); /* wrap-safe u8 delta */
                ng->prev_knock_sum[i] = cur;
                if (delta > 0u) {
                    any_cyl_knocked = 1;
                    ng->last_knock_cyl = (uint8_t)(i + 1);
                    ng->cyl_knock_count[i] += (uint32_t)delta;
                    ng->cyl_flkc_deg[i] = am_clampf(
                        ng->cyl_flkc_deg[i] + ng_cfg->cyl_knock_step_deg * (float)delta,
                        ng_cfg->cyl_knock_max_deg, 0.0f);
                }
            }
            if (!any_cyl_knocked && fbkc >= -0.1f && rpm >= 1500.0f) {
                float decay_step = ng_cfg->cyl_knock_decay_deg * (100.0f / (float)hz);
                for (i = 0; i < 4; ++i) {
                    if (ng->cyl_flkc_deg[i] < 0.0f) {
                        ng->cyl_flkc_deg[i] += decay_step;
                        if (ng->cyl_flkc_deg[i] > 0.0f) ng->cyl_flkc_deg[i] = 0.0f;
                    }
                }
            }
        }
    }
}

void am_nextgen_control(const AtlasModConfig *cfg,
                        const AtlasModNextGenConfig *ng_cfg,
                        const AtlasModInputs *in,
                        const AtlasModCanMailbox *can_mb,
                        const AtlasModResolvedSensors *sens,
                        AtlasModTelemetry *tel,
                        AtlasModRttRam *rtt,
                        AtlasModNextGenState *ng) {
    am_nextgen_control_coherent(cfg, ng_cfg, in, can_mb, sens, (AtlasModPhysicsState *)0, tel, rtt, ng);
}

/* Stage 3 (POST-ARBITRATION): Fixed-Cadence Auto-Freeze Black-Box (M4 FIXED!) */
void am_nextgen_blackbox(const AtlasModNextGenConfig *ng_cfg,
                         const AtlasModInputs *in,
                         const AtlasModCanMailbox *can_mb,
                         const AtlasModTelemetry *tel,
                         AtlasModNextGenState *ng,
                         AtlasModBlackBox *bb) {
    uint8_t clear_now = 0u;
    if ((ng_cfg->ng_feature_mask & AM_NG_BLACKBOX) == 0u || bb == (AtlasModBlackBox *)0) {
        return;
    }
    if (bb->magic != AM_BLACKBOX_MAGIC) {
        ng_zero(bb, (uint32_t)sizeof(*bb));
        bb->magic = AM_BLACKBOX_MAGIC;
    }
    if (can_mb != (const AtlasModCanMailbox *)0 && can_mb->magic == AM_CAN_MAILBOX_MAGIC) {
        clear_now = (can_mb->bb_clear_cmd != 0u) ? 1u : 0u;
    }
    /* Edge-consume bb_clear_cmd (0 -> 1) so stale command never repeatedly unfreezes! */
    if (clear_now != 0u && ng->prev_bb_clear_cmd == 0u) {
        bb->frozen = 0u;
        bb->trigger_reason = AM_BB_TRIG_NONE;
        bb->post_remaining = 0u;
    }
    ng->prev_bb_clear_cmd = clear_now;

    if (bb->frozen == 0u) {
        uint32_t div = (ng_cfg->bb_sample_div > 0u) ? ng_cfg->bb_sample_div : 10u;
        uint32_t trig = AM_BB_TRIG_NONE;

        if ((tel->fault_flags & AM_FAULT_FP_LOW_ACTIVE) != 0u) trig = AM_BB_TRIG_FP_LOW;
        else if ((tel->fault_flags & AM_FAULT_MAP_SENSOR) != 0u) trig = AM_BB_TRIG_MAP_FAULT;
        else if ((tel->fault_flags & AM_FAULT_WB_LEAN) != 0u) trig = AM_BB_TRIG_WB_LEAN;
        else if ((tel->fault_flags & AM_FAULT_MAP_OVERBOOST) != 0u) trig = AM_BB_TRIG_OVERBOOST;
        else if ((tel->fault_flags & AM_FAULT_EGT_OVERTEMP) != 0u) trig = AM_BB_TRIG_EGT_HIGH;
        else if ((tel->fault_flags & AM_FAULT_OIL_PRESSURE) != 0u) trig = AM_BB_TRIG_OIL_LOW;
        else if (am_sanitize(in->fbkc_deg, 0.0f) <= ng_cfg->bb_trigger_fbkc_deg) trig = AM_BB_TRIG_KNOCK;

        if (trig != AM_BB_TRIG_NONE && bb->trigger_reason == AM_BB_TRIG_NONE) {
            bb->trigger_reason = trig;
            bb->trigger_tick = tel->tick_counter;
            bb->post_remaining = ng_cfg->bb_post_frames;
        }

        /* Keep fixed sample cadence so persistent triggers never accelerate capture timebase! */
        if ((tel->tick_counter % div) == 0u) {
            AtlasModBlackBoxFrame *f = &bb->frames[bb->write_idx % AM_BLACKBOX_FRAMES];
            f->tick = tel->tick_counter;
            f->rpm = am_clampf(am_sanitize(in->rpm, 0.0f), 0.0f, 12000.0f);
            f->map_kpa = tel->map_kpa;
            f->lambda = tel->wideband_lambda;
            f->timing_delta_deg = tel->timing_delta_deg;
            f->diff_fp_kpa = tel->diff_fp_kpa;
            f->fbkc_deg = am_sanitize(in->fbkc_deg, 0.0f);
            f->faults_lo = (uint16_t)(tel->fault_flags & 0xFFFFu);
            f->active_mode = tel->active_mode;
            f->slip_pct_x2 = (uint8_t)am_clampf(ng->wheel_slip_corr_pct * 2.0f, 0.0f, 255.0f);
            bb->write_idx = (bb->write_idx + 1u) % AM_BLACKBOX_FRAMES;

            if (bb->trigger_reason != AM_BB_TRIG_NONE) {
                if (bb->post_remaining == 0u) {
                    bb->frozen = 1u;
                } else {
                    bb->post_remaining--;
                }
            }
        }
    }
}

float am_eval_cyl_timing(const AtlasModNextGenConfig *ng_cfg,
                         const AtlasModNextGenState *ng,
                         int cyl_idx_0_3,
                         float oem_cyl_deg) {
    float base = am_sanitize(oem_cyl_deg, 0.0f);
    float delta = 0.0f;
    if (cyl_idx_0_3 < 0 || cyl_idx_0_3 > 3 || ng_cfg == (const AtlasModNextGenConfig *)0 ||
        ng == (const AtlasModNextGenState *)0) {
        return base;
    }
    if ((ng_cfg->ng_feature_mask & AM_NG_PER_CYL_KNOCK) != 0u) {
        delta += ng_cfg->cyl_base_trim_deg[cyl_idx_0_3] + ng->cyl_flkc_deg[cyl_idx_0_3];
    }
    if (cyl_idx_0_3 == 3 && (ng_cfg->ng_feature_mask & AM_NG_CYL4_LSPI_SHIELD) != 0u) {
        float soak_deg = am_clampf((float)ng->cyl4_soak_trim_x100 * 0.01f, -8.0f, 0.0f);
        delta += soak_deg;
    }
    if (delta == 0.0f) return base;
    return am_clampf(base + delta, -12.0f, 12.0f);
}
