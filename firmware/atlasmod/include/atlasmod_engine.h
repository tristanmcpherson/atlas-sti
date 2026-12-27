#ifndef ATLASMOD_ENGINE_H
#define ATLASMOD_ENGINE_H

#include "atlasmod_config.h"

void am_init(const AtlasModConfig *cfg, AtlasModRuntime *rt,
             AtlasModTelemetry *tel, AtlasModRttRam *rtt);
void am_config_defaults(AtlasModConfig *cfg);

/* Main deterministic tick (core-only wrapper; SH-2E uses am_tick_full with NextGen) */
void am_tick(const AtlasModConfig *cfg, const AtlasModInputs *in,
             AtlasModRuntime *rt, AtlasModTelemetry *tel,
             const AtlasModRttRam *rtt);

/* Per-subsystem hook evaluators — ALL pressures in kPa (SH-2E HAL converts OEM mmHg at boundary) */
float am_eval_maf(const AtlasModConfig *cfg, const AtlasModInputs *in,
                  const AtlasModTelemetry *tel, const AtlasModRttRam *rtt);
float am_eval_ipw(const AtlasModConfig *cfg, const AtlasModInputs *in,
                  const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                  float oem_ipw_us, float oem_lo, float oem_hi);
float am_eval_timing(const AtlasModConfig *cfg, const AtlasModInputs *in,
                     const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                     float oem_timing_deg);
float am_eval_boost_kpa(const AtlasModConfig *cfg, const AtlasModInputs *in,
                        const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                        float oem_boost_kpa);
float am_eval_wgdc(const AtlasModConfig *cfg, const AtlasModInputs *in,
                   const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                   float oem_wgdc_pct, int is_max_table);
float am_eval_pol_fuel(const AtlasModConfig *cfg, const AtlasModInputs *in,
                       const AtlasModTelemetry *tel, const AtlasModRttRam *rtt,
                       float oem_pol_val);
float am_eval_crank_fuel(const AtlasModConfig *cfg, const AtlasModTelemetry *tel,
                         float oem_crank_us);
float am_eval_tipin(const AtlasModConfig *cfg, const AtlasModTelemetry *tel,
                    float oem_tipin_ms);
float am_eval_dbw(const AtlasModConfig *cfg, const AtlasModInputs *in,
                  const AtlasModTelemetry *tel, float oem_dbw_pct);
float am_eval_avcs(const AtlasModConfig *cfg, const AtlasModInputs *in,
                   const AtlasModTelemetry *tel, float oem_deg, int is_exhaust);

/* Internal module entrypoints */
void am_core_update(const AtlasModConfig *cfg, const AtlasModInputs *in,
                    const AtlasModResolvedSensors *can_sens,
                    AtlasModRuntime *rt, AtlasModTelemetry *tel,
                    const AtlasModRttRam *rtt,
                    AtlasModResolvedSensors *out_sens);
void am_mapswitch_update(const AtlasModConfig *cfg, const AtlasModInputs *in,
                         AtlasModRuntime *rt, AtlasModTelemetry *tel);
void am_motorsport_update(const AtlasModConfig *cfg, const AtlasModInputs *in,
                          AtlasModRuntime *rt, AtlasModTelemetry *tel);
void am_safety_arbitrate(const AtlasModConfig *cfg, const AtlasModResolvedSensors *sens,
                         AtlasModRuntime *rt, AtlasModTelemetry *tel);

/* Transactional CRC32 RTT helpers */
uint32_t am_rtt_compute_crc32(const AtlasModRttRam *rtt);
int  am_rtt_validate_tables(const AtlasModRttRam *rtt, uint32_t mask);
void am_rtt_init_shadow(const AtlasModConfig *cfg, AtlasModRttRam *rtt);
int  am_rtt_is_valid(const AtlasModRttRam *rtt);
int  am_rtt_commit(AtlasModRttRam *rtt, uint32_t expected_rev, uint32_t new_mask, uint32_t expected_crc);
void am_rtt_disarm(AtlasModRttRam *rtt);

#endif /* ATLASMOD_ENGINE_H */
