OUTPUT_FORMAT("elf32-sh")
OUTPUT_ARCH(sh)

MEMORY
{
    /* Verified contiguous 0xFF Flash caves on AE5R200V */
    CODE_CAVE (rx)  : ORIGIN = 0x000B6504, LENGTH = 20220  /* 0x0B6504..0x0BB400 (19.7 KiB) */
    CAL_CAVE  (r)   : ORIGIN = 0x000F0938, LENGTH = 32712  /* 0x0F0938..0x0F8900 (31.9 KiB) */

    /* Provably unreferenced SH7058 SRAM (identical layout on AE5R100V & AE5R200V) */
    FREE_RAM  (rw)  : ORIGIN = 0xFFFF1300, LENGTH = 3264
}

SECTIONS
{
    .atlasmod_config : {
        KEEP(*(.atlasmod_config))
        . = ALIGN(4);
        KEEP(*(.atlasmod_ng_config))
        . = ALIGN(4);
        *(.text.am_nextgen_*)
        *(.text.latch_can_generation*)
        *(.text.am_eval_cyl_timing*)
        *(.text.am_phys_*)
        *(.text.phys_*)
        *(.text.am_hud_*)
        *(.text.am_can_*)
        *(.text.trigger_page_feedback*)
        *(.text.encode_mfd_boost_byte*)
        *(.text.clamp_tach_u14*)
        *(.rodata)
        *(.rodata.*)
        . = ALIGN(4);
    } > CAL_CAVE

    .text : {
        KEEP(*(.atlasmod_header))
        *(.text*)
        . = ALIGN(4);
    } > CODE_CAVE

    .bss.atlasmod_free_ram (NOLOAD) : {
        __am_ram_start = .;
        __am_rtt_start = .;
        KEEP(*(.bss.atlasmod_rtt))
        . = ALIGN(4);
        __am_rtt_end = .;

        __am_can_start = .;
        KEEP(*(.bss.atlasmod_can))
        . = ALIGN(4);
        __am_can_end = .;

        __am_nextgen_start = .;
        KEEP(*(.bss.atlasmod_nextgen))
        . = ALIGN(4);
        __am_nextgen_end = .;

        __am_runtime_start = .;
        KEEP(*(.bss.atlasmod_runtime))
        . = ALIGN(4);
        __am_runtime_end = .;

        __am_telemetry_start = .;
        KEEP(*(.bss.atlasmod_telemetry))
        . = ALIGN(4);
        __am_telemetry_end = .;

        __am_blackbox_start = .;
        KEEP(*(.bss.atlasmod_blackbox))
        . = ALIGN(4);
        __am_blackbox_end = .;

        __am_hud_start = .;
        KEEP(*(.bss.atlasmod_hud))
        . = ALIGN(4);
        __am_hud_end = .;

        __am_physics_start = .;
        KEEP(*(.bss.atlasmod_physics))
        . = ALIGN(4);
        __am_physics_end = .;
        __am_ram_end = .;
    } > FREE_RAM

    /DISCARD/ : {
        *(.comment)
        *(.eh_frame*)
        *(.note*)
    }
}
