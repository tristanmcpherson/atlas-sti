/* GNU sh-elf-run test-only process entry, with no board or ROM dependencies.
 * TRAPA #2 exits the GNU simulator with status in r5.
 */
    .bss
    .align 4
    .space 16384
test_stack_end:
    .text
    .align 2
    .global sim_entry
sim_entry:
    mov.l .Lstack,r15
    mov.l .Ltest,r0
    jsr @r0
    nop
    mov r0,r5
    trapa #2
    nop
    .align 2
.Lstack:
    .long test_stack_end
.Ltest:
    .long _test_main
