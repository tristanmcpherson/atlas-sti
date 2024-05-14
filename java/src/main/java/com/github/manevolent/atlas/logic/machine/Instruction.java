package com.github.manevolent.atlas.logic.machine;

import com.github.manevolent.atlas.logic.Pointer;

import java.util.ArrayList;
import java.util.List;

public class Instruction {
    private Pointer location;
    private InstructionSet instructionSet;
    private Opcode opcode;
    private List<Operand> operands = new ArrayList<>();

    public Instruction() {

    }

    public Instruction(Pointer location, InstructionDescriptor descriptor) {
        this.location = location;
    }

    public InstructionSet getInstructionSet() {
        return instructionSet;
    }

    public void setInstructionSet(InstructionSet instructionSet) {
        this.instructionSet = instructionSet;
    }

    public Opcode getOpcode() {
        return opcode;
    }

    public void setOpcode(Opcode opcode) {
        this.opcode = opcode;
    }

    public Pointer getLocation() {
        return location;
    }

    public void setLocation(Pointer location) {
        this.location = location;
    }

    public List<Operand> getOperands() {
        return operands;
    }

    public void setOperands(List<Operand> operands) {
        this.operands = operands;
    }

    public void addOperand(Operand operand) {
        this.operands.add(operand);
    }
}
