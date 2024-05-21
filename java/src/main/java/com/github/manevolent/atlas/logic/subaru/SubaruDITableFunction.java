package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.TableFunction;
import ghidra.app.emulator.Emulator;
import ghidra.app.emulator.EmulatorHelper;
import ghidra.pcode.emulate.EmulateExecutionState;
import ghidra.pcode.error.LowlevelError;
import ghidra.pcode.memstate.MemoryState;
import ghidra.program.model.address.Address;
import ghidra.program.model.lang.Register;
import ghidra.program.model.listing.Program;
import ghidra.program.model.pcode.FunctionPrototype;
import ghidra.program.model.pcode.HighFunction;
import ghidra.util.exception.CancelledException;
import ghidra.util.task.TaskMonitor;

import java.util.List;
import java.util.stream.IntStream;

/**
 * Models after the Subaru DI OS code for computing tables
 */
public class SubaruDITableFunction implements TableFunction {
    private final Program program;
    private final FunctionPrototype prototype;
    private final Address functionAddress;
    private final Register returnRegister;

    private final Register[] arguments;

    public SubaruDITableFunction(Program program, FunctionPrototype prototype, Address functionAddress) {
        this.program = program;
        this.prototype = prototype;
        this.functionAddress = functionAddress;
        this.returnRegister = prototype.getReturnStorage().getRegister();

        this.arguments = IntStream.range(0, prototype.getNumParams())
                .mapToObj(prototype::getParam)
                .map(p -> p.getStorage().getRegister())
                .toArray(Register[]::new);
    }

    @Override
    public Address getEntryPoint() {
        return functionAddress;
    }

    @Override
    public int getDimensions() {
        return arguments.length - 1;
    }

    @Override
    public float compute(Address structureAddress, int... coordinates) {
        if (coordinates.length != arguments.length + 1) {
            throw new IllegalArgumentException(String.format("%d != %d",
                    coordinates.length, arguments.length));
        } else if (structureAddress == null) {
            throw new NullPointerException("structureAddress");
        }

        Emulator emulator = new EmulatorHelper(program).getEmulator();
        MemoryState state = emulator.getMemState();

        // Set the table struct offset
        state.setValue(arguments[0], structureAddress.getOffsetAsBigInteger());

        // Set X,Y
        for (int i = 0; i < coordinates.length; i ++) {
            int coordinateValue = coordinates[i];
            state.setValue(arguments[i + 1], coordinateValue);
        }

        emulator.setExecuteAddress(functionAddress.getOffset());

        // Execute
        while (emulator.getEmulateExecutionState() != EmulateExecutionState.FAULT
                && emulator.getExecuteAddress().getOffset() != 0L) {
            try {
                emulator.executeInstruction(true, TaskMonitor.DUMMY);
            } catch (LowlevelError e) {
                throw e;
            } catch (CancelledException e) {
                break;
            }
        }

        // Extract return value
        return state.getValue(returnRegister);
    }
}
