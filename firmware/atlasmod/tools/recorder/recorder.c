/*
 * SH-2E test adapter only. Never linked into AtlasMod vehicle firmware.
 * The caller supplies an already evaluated tick. No sensor inference, control
 * loop, vehicle addresses, ECU communications or OEM code are part of this.
 */
#include <stddef.h>
#include "atlasmod_nextgen.h"

typedef struct {
    uint32_t tick;
    float rpm;
    float map_kpa;
    float lambda;
    float timing_delta_deg;
    float diff_fp_kpa;
    float fbkc_deg;
    uint32_t fault_flags;
    float slip_pct;
    uint8_t active_mode;
    uint8_t clear;
    uint8_t reserved[2];
} RecorderInput;

typedef struct {
    AtlasModNextGenConfig cfg;
    AtlasModNextGenState state;
    AtlasModCanMailbox mailbox;
    AtlasModInputs inputs;
    AtlasModTelemetry telemetry;
} Scratch;

/* Guard the wire format independently of both host-language decoders. */
#define CHECK(name, expr) typedef char name[(expr) ? 1 : -1]
#define OFFSET(type, field, off) CHECK(type ## _ ## field, offsetof(type, field) == (off))
CHECK(abi, AM_NEXTGEN_ABI == 0x00020100u);
CHECK(input_size, sizeof(RecorderInput) == 40);
CHECK(scratch_size, sizeof(Scratch) <= 2048);
CHECK(box_size, sizeof(AtlasModBlackBox) == 536);
CHECK(frame_size, sizeof(AtlasModBlackBoxFrame) == 32);
OFFSET(AtlasModBlackBox, magic, 0);
OFFSET(AtlasModBlackBox, frozen, 4);
OFFSET(AtlasModBlackBox, trigger_reason, 8);
OFFSET(AtlasModBlackBox, trigger_tick, 12);
OFFSET(AtlasModBlackBox, write_idx, 16);
OFFSET(AtlasModBlackBox, post_remaining, 20);
OFFSET(AtlasModBlackBox, frames, 24);
OFFSET(AtlasModBlackBoxFrame, tick, 0);
OFFSET(AtlasModBlackBoxFrame, rpm, 4);
OFFSET(AtlasModBlackBoxFrame, map_kpa, 8);
OFFSET(AtlasModBlackBoxFrame, lambda, 12);
OFFSET(AtlasModBlackBoxFrame, timing_delta_deg, 16);
OFFSET(AtlasModBlackBoxFrame, diff_fp_kpa, 20);
OFFSET(AtlasModBlackBoxFrame, fbkc_deg, 24);
OFFSET(AtlasModBlackBoxFrame, faults_lo, 28);
OFFSET(AtlasModBlackBoxFrame, active_mode, 30);
OFFSET(AtlasModBlackBoxFrame, slip_pct_x2, 31);

/* A new session begins in the emulator's zero-initialized RAM. */
__attribute__((section(".entry")))
uint32_t recorder_tick(const RecorderInput *cmd, AtlasModBlackBox *box, Scratch *s, uint32_t reset) {
    if (reset) {
        am_nextgen_defaults(&s->cfg);
        am_nextgen_init(&s->state, box);
        s->mailbox.magic = AM_CAN_MAILBOX_MAGIC;
    }
    s->inputs.rpm = cmd->rpm;
    s->inputs.fbkc_deg = cmd->fbkc_deg;
    s->telemetry.tick_counter = cmd->tick;
    s->telemetry.map_kpa = cmd->map_kpa;
    s->telemetry.wideband_lambda = cmd->lambda;
    s->telemetry.timing_delta_deg = cmd->timing_delta_deg;
    s->telemetry.diff_fp_kpa = cmd->diff_fp_kpa;
    s->telemetry.fault_flags = cmd->fault_flags;
    s->telemetry.active_mode = cmd->active_mode;
    s->mailbox.bb_clear_cmd = cmd->clear;
    s->state.wheel_slip_corr_pct = cmd->slip_pct;
    am_nextgen_blackbox(&s->cfg, &s->inputs, &s->mailbox, &s->telemetry, &s->state, box);
    return box->frozen;
}
