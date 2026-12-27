/* Test image only. No entry vectors or mapped hardware. */
ENTRY(_recorder_tick)
SECTIONS
{
    .text 0x10000 : {
        KEEP(*(.entry))
        *(.text .text.*)
        *(.rodata .rodata.*)
    }
    .unexpected : { *(.data .data.* .bss .bss.* COMMON) }
    /DISCARD/ : { *(.comment .note* .eh_frame*) }
    ASSERT(_recorder_tick == 0x10000, "bad recorder entry point")
    ASSERT(SIZEOF(.unexpected) == 0, "recorder requires zero global state")
    ASSERT(SIZEOF(.text) <= 8192, "recorder image too large")
}
