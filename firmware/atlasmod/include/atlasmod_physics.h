#ifndef ATLASMOD_PHYSICS_H
#define ATLASMOD_PHYSICS_H

#include "atlasmod_nextgen.h"

#define AM_PHYSICS_MAGIC       0x50485953u /* 'PHYS' */

/* Bit flags inside AtlasModPhysicsState.state_flags (owned exclusively by 1 kHz control loop) */
#define AM_PHYS_FLG_OIL_T_OK   (1u << 0)
#define AM_PHYS_FLG_XTAU_INIT  (1u << 1)
#define AM_PHYS_FLG_TURBO_CAP  (1u << 2)
#define AM_PHYS_FLG_LSPI_CAP   (1u << 3)

/* Reader-safe Porsche 992 Boost Preload states (H1 + H-01 fix) */
#define AM_PRELOAD_IDLE        0u
#define AM_PRELOAD_CUT_LEAD    1u /* Multi-tick fuel-cut lead waiting for positive 4-cyl OEM ack */
#define AM_PRELOAD_OPEN_DBW    2u /* Open DBW + closed WGDC + acknowledged 4-cyl fuel cut */
#define AM_PRELOAD_CUT_TRAIL   3u /* Post-exit fuel-cut drain hold with DBW forced to 0.0% */

/* Immutable 28-byte Ping-Pong Committed CAN Virtual Sensor Snapshot Bank (H-03 fix) */
typedef struct {
    uint32_t seq;              /*  0: Committed heartbeat_seq */
    uint16_t wb_x1000;         /*  4: Wideband lambda * 1000 (600..1500) */
    uint16_t eth_x100;         /*  6: Ethanol % * 100 (0..10000) */
    uint16_t fp_x10;           /*  8: Fuel pressure kPa * 10 (0..12000) */
    uint16_t oil_p_x10;        /* 10: Oil pressure kPa * 10 (0..12000) */
    int16_t  oil_t_x10;        /* 12: Oil temp C * 10 (-400..2000) */
    int16_t  steer_x20;        /* 14: Steering wheel angle in 0.05 deg units */
    uint16_t wheel_x100[4];    /* 16: FL, FR, RL, RR in 0.01 km/h units (0..350.00 km/h) */
    uint8_t  valid_mask;       /* 24: Validated AM_CAN_VALID_* mask (bits 0..6) */
    uint8_t  egt_cyl;          /* 25: 0=ok, 1..4=first cylinder >= cyl_egt_limit_c */
    uint8_t  oil_t_ok;         /* 26: 1 if oil_t_x10 valid */
    uint8_t  bank_pad;         /* 27: 7-bit CAN bridge epoch tag (0..127) -> exact 28 B */
} AtlasModCanBank;

/* Compact 120-byte Physics, Ping-Pong CAN Bank & Fuel-Cut State
 * Linked at 0xFFFF1F48..0xFFFF1FBF inside verified SH7058 FREE_RAM (<= 0xFFFF1FC0)
 * without shifting ANY existing RTT / CAN Mailbox / Telemetry / BlackBox / HUD RAM addresses!
 */
typedef struct {
    uint32_t magic;                /*   0: AM_PHYSICS_MAGIC ('PHYS') */

    /* H-03: Lock-Free Ping-Pong Double-Buffered Committed CAN Sensor Banks (2 x 28 B = 56 B) */
    AtlasModCanBank can_banks[2];  /*   4..59: Active immutable bank + inactive writer staging bank */

    /* 1. Porsche 992 Cold Air-Pump Dynamic Boost Preload (8 B) */
    uint16_t preload_ticks_rem;    /*  60: Remaining ticks of overrun air-pump preload */
    uint8_t  preload_armed;        /*  62: 1 after boost + pedal threshold satisfied */
    uint8_t  preload_active;       /*  63: 1 while preload sequence active */
    float    preload_dbw_pct;      /*  64: Commanded decaying DBW air-pump throttle (0..45%) */

    /* 2. ID 2D-Deadtime / SPWA + C.F. Aquino Ethanol X-Tau Wall-Film Observer (12 B) */
    float    xtau_film_mass;       /*  68: Port wall fuel puddle mass (us * s) */
    float    xtau_mult;            /*  72: Dimensionless transient wall-film multiplier (u_cmd / q_d) */
    float    id_last_adder_us;     /*  76: Last applied non-linear SPWA + 2D dDT(V, dP) adder (us) */

    /* 3. Optional Virtual Turbocharger Compressor-Map Digital Twin (12 B) */
    float    turbo_w_corr_gps;     /*  80: SAE-corrected compressor mass airflow (g/s) */
    float    turbo_est_rpm;        /*  84: Estimated turbo shaft speed (RPM) */
    float    turbo_cap_kpa;        /*  88: Dynamic surge + shaft-overspeed safe MAP ceiling (kPa) */

    /* 4. EJ257 Cylinder #4 Thermal-Soak Integrator + LSPI Lugging Shield (8 B) */
    float    cyl4_soak_idx;        /*  92: Integrated Cyl #4 chamber thermal soak energy index */
    float    lspi_cap_kpa;         /*  96: Residence-time / gear / RON safe low-RPM MAP ceiling (kPa) */

    /* 5. Writer Seqlock, Fuel-Cut Ack & Post-Flush Wideband Gate (20 B -> 120 B total) */
    uint32_t can_write_seq;        /* 100: Odd during CAN 0xB8 mailbox mutation, even when idle */
    uint32_t wb_lockout_seq;       /* 104: Wideband CAN seq observed during cut/flush; must advance after */
    uint8_t  state_flags;          /* 108: AM_PHYS_FLG_* bitmask (1 kHz loop only) */
    uint8_t  fcut_latched_mask;    /* 109: Coherent 4-bit AtlasMod cut mask latched on c1 query */
    uint8_t  preload_phase;        /* 110: AM_PRELOAD_* acknowledged DBW/fuel-cut handshake state */
    uint8_t  oem_cyl_cut_seen;     /* 111: 4-bit OEM per-cylinder cut mask observed in 0x044E44 */
    uint8_t  fcut_ack_active;      /* 112: 1 only after all 4 c1..c4 queries acknowledged 0x0F cut */
    uint8_t  fcut_visited_mask;    /* 113: Bitmask of c1..c4 callbacks visited in current arbitration pass */
    uint8_t  wb_need_fresh_seq;    /* 114: 0=clear, else ((epoch & 0x7F) << 1) | 1 post-flush wideband lockout tag */
    uint8_t  delay_sub_ticks;      /* 115: 10 ms stride decimation counter for ~40 ms Auto-VE FIFO */
    uint8_t  can_published_bank;   /* 116: Atomic 0/1 index of immutable committed can_banks[] slot */
    uint8_t  can_b8_mode;          /* 117: Sticky 1 once CAN 0xB8 touches mailbox (blocks raw fallback) */
    uint8_t  can_b8_valid;         /* 118: 1 while committed B8 bank is valid; 0 after invalid magic */
    uint8_t  preload_drain_active; /* 119: 1 on preload exit drain tick (forces ALL DBW overrides to 0%) */
} AtlasModPhysicsState;

/* Centralized sensor plausibility gate shared by Preload & Motorsport DBW modes (H-02) */
int am_inputs_plausible_dbw(const AtlasModInputs *in);

/* Strictly forward 32-bit sequence progression (RFC 1982 half-ring: 1 <= (next - prev) <= 0x7FFFFFFFu).
 * Rejects 0, duplicates, and backward/older sequence numbers while supporting clean 32-bit wraparound (H-03A)! */
int am_can_seq_is_newer(uint32_t next_seq, uint32_t prev_seq);

/* Commit a complete CAN sensor generation snapshot inside am_hook_can_b8 seqlock (H-03) */
void am_can_commit_b8_snapshot(const AtlasModNextGenConfig *ng_cfg,
                               const AtlasModCanMailbox *can_mb,
                               AtlasModPhysicsState *phys,
                               uint32_t committed_seq);

void am_phys_init(AtlasModPhysicsState *phys);

/* Pre-arbitration physics stage: P992 Preload, Optional Turbo Twin, EJ257 Cyl #4 + LSPI Shield */
void am_phys_control(const AtlasModConfig *cfg,
                     const AtlasModNextGenConfig *ng_cfg,
                     const AtlasModInputs *in,
                     AtlasModTelemetry *tel,
                     AtlasModNextGenState *ng,
                     AtlasModPhysicsState *phys);

/* Post-arbitration safety invariant + Aquino X-Tau observer using final effective fuel-cut state (H5) */
void am_phys_post_arbitrate(const AtlasModConfig *cfg,
                            const AtlasModNextGenConfig *ng_cfg,
                            const AtlasModInputs *in,
                            AtlasModTelemetry *tel,
                            AtlasModPhysicsState *phys);

/* Base IPW stage (multiplicative Flex + FP slope + CL-WOT + RTT + Aquino X-Tau wall-film ratio) */
float am_phys_eval_base_ipw(const AtlasModConfig *cfg,
                            const AtlasModNextGenConfig *ng_cfg,
                            const AtlasModInputs *in,
                            const AtlasModTelemetry *tel,
                            const AtlasModRttRam *rtt,
                            const AtlasModPhysicsState *phys,
                            float oem_ipw_us,
                            float oem_lo,
                            float oem_hi);

/* Final post-multiplier per-cylinder IPW stage (unscaled us SPWA + 2D dDT(V_batt, dP - dP_ref), M3 fix!) */
float am_phys_eval_final_ipw(const AtlasModConfig *cfg,
                             const AtlasModNextGenConfig *ng_cfg,
                             const AtlasModInputs *in,
                             const AtlasModTelemetry *tel,
                             AtlasModPhysicsState *phys,
                             float eff_pw_us,
                             float oem_lo,
                             float oem_hi);

/* Combined single-call helper for host C99 unit tests */
float am_phys_eval_ipw(const AtlasModConfig *cfg,
                       const AtlasModNextGenConfig *ng_cfg,
                       const AtlasModInputs *in,
                       const AtlasModTelemetry *tel,
                       const AtlasModRttRam *rtt,
                       AtlasModPhysicsState *phys,
                       float oem_ipw_us,
                       float oem_lo,
                       float oem_hi);

float am_phys_eval_tipin(const AtlasModConfig *cfg,
                         const AtlasModNextGenConfig *ng_cfg,
                         const AtlasModTelemetry *tel,
                         float oem_tipin_ms);

float am_phys_eval_wgdc(const AtlasModConfig *cfg,
                        const AtlasModNextGenConfig *ng_cfg,
                        const AtlasModInputs *in,
                        const AtlasModTelemetry *tel,
                        const AtlasModRttRam *rtt,
                        float oem_wgdc_pct,
                        int is_max_table);

void am_nextgen_ingest_can_coherent(const AtlasModConfig *cfg,
                                    const AtlasModNextGenConfig *ng_cfg,
                                    const AtlasModCanMailbox *can_mb,
                                    AtlasModNextGenState *ng,
                                    AtlasModPhysicsState *phys,
                                    AtlasModResolvedSensors *sens);

void am_nextgen_control_coherent(const AtlasModConfig *cfg,
                                 const AtlasModNextGenConfig *ng_cfg,
                                 const AtlasModInputs *in,
                                 const AtlasModCanMailbox *can_mb,
                                 const AtlasModResolvedSensors *sens,
                                 AtlasModPhysicsState *phys,
                                 AtlasModTelemetry *tel,
                                 AtlasModRttRam *rtt,
                                 AtlasModNextGenState *ng);

void am_tick_full_phys(const AtlasModConfig *cfg,
                       const AtlasModNextGenConfig *ng_cfg,
                       const AtlasModInputs *in,
                       const AtlasModCanMailbox *can_mb,
                       AtlasModRuntime *rt,
                       AtlasModTelemetry *tel,
                       AtlasModRttRam *rtt,
                       AtlasModNextGenState *ng,
                       AtlasModBlackBox *bb,
                       AtlasModPhysicsState *phys);

#endif /* ATLASMOD_PHYSICS_H */
