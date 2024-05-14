package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.logic.machine.Register;

/**
 * See CHAPTER 2 REGISTER SET
 */
public enum V850ERegister implements Register {

    r0, // Always holds 0.
    r1, // Used as working register for address generation.
    r2, // Address/data variable registers (when the real-time OS does not use r2)
    sp, //r3 - Used for stack frame generation when function is called.
    gp, //r4 - Used to access global variable in data area.
    r5, // Used as register for pointing start address of text area

    // Address/data variable registers
    r6,
    r7,
    r8,
    r9,
    r10,
    r11,
    r12,
    r13,
    r14,
    r15,
    r16,
    r17,
    r18,
    r19,
    r20,
    r21,
    r22,
    r23,
    r24,
    r25,
    r26,
    r27,
    r28,
    r29,
    ep, // r30 - Used as base pointer for address generation when memory is accessed.
    lp;  // r31 - Used when compiler calls function

    @Override
    public String getName() {
        return name();
    }
}
