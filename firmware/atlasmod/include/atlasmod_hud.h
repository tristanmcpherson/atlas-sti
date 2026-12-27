#ifndef ATLASMOD_HUD_H
#define ATLASMOD_HUD_H

#include "atlasmod_nextgen.h"

#define AM_HUD_MAGIC          0x47485544u /* 'GHUD' */
#define AM_HUD_TACH_MAX_RPM   8000u       /* Physical full-scale mark of 2015 VA STI cluster */

/* Center-Dash MFD Digital Boost Screen Pages (CAN 0x360 Byte 4) */
typedef enum {
    AM_HUD_PAGE_BOOST    = 0, /* Stock live boost/vacuum passthrough (zero override) */
    AM_HUD_PAGE_ETHANOL  = 1, /* Ethanol % / 10.0  (E54 -> +5.4, E85 -> +8.5) */
    AM_HUD_PAGE_LAMBDA   = 2, /* Wideband Lambda * 10.0 (0.82 -> +8.2, 1.00 -> +10.0) */
    AM_HUD_PAGE_KNOCK    = 3, /* Total Knock (FBKC + FLKC deg, e.g. -2.8 -> -2.8) */
    AM_HUD_PAGE_DIFF_FP  = 4, /* Differential Fuel Pressure psi / 10.0 (58 psi -> +5.8) */
    AM_HUD_PAGE_IAM      = 5, /* Ignition Advance Multiplier * 10.0 (1.00 -> +10.0) */
    AM_HUD_PAGE_COUNT    = 6
} AtlasModHudPage;

/* CAN 0xB8 AtlasModCanMailbox.hud_cmd encoding:
 *   bit 7 (0x80): valid command strobe
 *   bit 6 (0x40): sequence toggle bit (flip to re-send identical command)
 *   bits [3:0]  : 0..5 = select explicit page, 0x0F = cycle next page
 */
#define AM_HUD_CMD_VALID_BIT  0x80u
#define AM_HUD_CMD_TOGGLE_BIT 0x40u
#define AM_HUD_CMD_OP_MASK    0x0Fu
#define AM_HUD_CMD_NEXT_PAGE  0x0Fu

/* Atomic single-word TX command bit layouts (read by 1 kHz am_hook_can_tx without locks!) */
#define AM_HUD_TACH_ACTIVE    0x8000u /* tx_tach_cmd bit 15; bits [13:0] = 14-bit RPM */
#define AM_HUD_MFD_ACTIVE     0x0100u /* tx_mfd_cmd  bit 8;  bits [7:0]  = 0x360[4] raw u8 */
#define AM_HUD_GEAR_DIGIT_OVR 0x80u   /* tx_gear_cmd bit 7;  bits [2:0]  = digit 1..6 */
#define AM_HUD_GEAR_ARROW_OVR 0x40u   /* tx_gear_cmd bit 6;  bit 3 (0x08)= shift-up arrow */
#define AM_HUD_MIL_OVR        0x80u   /* tx_mil_cmd  bit 7;  bit 4 (0x10)= MIL lamp state */

/* Compact 32-byte Ghost HUD runtime state (placed in .bss.atlasmod_hud after blackbox) */
typedef struct {
    uint32_t magic;
    volatile uint16_t tx_tach_cmd;
    volatile uint16_t tx_mfd_cmd;
    volatile uint8_t  tx_gear_cmd;
    volatile uint8_t  tx_mil_cmd;
    uint8_t  active_page;
    uint8_t  effective_page;

    uint16_t tach_sweep_ticks;
    uint16_t gear_flash_ticks;
    uint16_t knock_alert_ticks;
    uint16_t defog_on_ticks;
    uint16_t tach_latched_u14;

    uint8_t  gear_latched_digit;
    uint8_t  arrow_wink_ticks;
    uint8_t  prev_defogger;
    uint8_t  defog_tap_ok;
    uint8_t  prev_map_slot;
    uint8_t  map_slot_inited;
    uint8_t  prev_hud_cmd;
    uint8_t  cmd_inited;
    volatile uint16_t tx_fresh_budget;
} AtlasModHudState;

void am_hud_init(const AtlasModNextGenConfig *ng_cfg, AtlasModHudState *hud);

void am_hud_tick(const AtlasModConfig *cfg,
                 const AtlasModNextGenConfig *ng_cfg,
                 const AtlasModInputs *in,
                 const AtlasModCanMailbox *can_mb,
                 const AtlasModRuntime *rt,
                 const AtlasModTelemetry *tel,
                 AtlasModHudState *hud);

/* Pure integer CAN frame mutators & 64-bit odd-parity helper (zero FPU usage in 1 kHz TX hook!) */
void am_can_set_odd_parity(uint8_t buf[8], uint8_t byte_idx, uint8_t bit_mask);
int  am_can_has_odd_parity(const uint8_t buf[8]);

void am_hud_apply_140(uint8_t buf[8], const AtlasModHudState *hud, int is_stationary_safe);
void am_hud_apply_144(uint8_t buf[8], const AtlasModHudState *hud);
void am_hud_apply_360(uint8_t buf[8], const AtlasModHudState *hud);
void am_hud_apply_361(uint8_t buf[8], const AtlasModHudState *hud);

#endif /* ATLASMOD_HUD_H */
