package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.EmulatedTable;
import com.github.manevolent.atlas.logic.Pointer;
import ghidra.app.emulator.Emulator;
import ghidra.app.emulator.EmulatorHelper;
import ghidra.pcode.emulate.EmulateExecutionState;
import ghidra.pcode.emulate.InstructionDecodeException;
import ghidra.pcode.emulate.UnimplementedCallOtherException;
import ghidra.pcode.error.LowlevelError;
import ghidra.pcode.memstate.MemoryState;
import ghidra.program.model.address.Address;
import ghidra.program.model.lang.Register;
import ghidra.program.model.listing.Parameter;
import ghidra.program.model.listing.Program;
import ghidra.program.model.pcode.FunctionPrototype;
import ghidra.program.model.pcode.HighFunction;
import ghidra.util.exception.CancelledException;
import ghidra.util.task.TaskMonitor;

import java.util.List;
import java.util.stream.IntStream;

public class SubaruDIEmulatedTable implements EmulatedTable {
    private final Program program;
    private final HighFunction function;
    private final FunctionPrototype prototype;
    private final Address functionAddress;
    private final Address tableAddress;

    private final List<Register> dimensionMap;

    public SubaruDIEmulatedTable(Program program,
                                 HighFunction function,
                                 FunctionPrototype prototype,
                                 Address functionAddress, Address tableAddress) {
        this.program = program;
        this.function = function;
        this.prototype = prototype;
        this.functionAddress = functionAddress;
        this.tableAddress = tableAddress;
        this.dimensionMap = computeArguments();
    }

    private List<Register> computeArguments() {
        return IntStream.range(0, prototype.getNumParams())
                .mapToObj(prototype::getParam)
                .map(p -> p.getStorage().getRegister())
                .toList();
    }

    @Override
    public Address getTableAddress() {
        return tableAddress;
    }

    @Override
    public int getNumDimensions() {
        return dimensionMap.size() - 1;
    }

    @Override
    public float emulate(int... coordinates) {
        Emulator emulator = new EmulatorHelper(program).getEmulator();
        MemoryState state = emulator.getMemState();

        // Set the table struct offset
        state.setValue(dimensionMap.getFirst(), getTableAddress().getOffsetAsBigInteger());

        // Set X,Y
        for (int i = 0; i < coordinates.length; i ++) {
            int coordinateValue = coordinates[i];
            state.setValue(dimensionMap.get(i + 1), coordinateValue);
        }

        emulator.setExecuteAddress(functionAddress.getOffset());

        while (true) {
            try {
                emulator.executeInstruction(true, TaskMonitor.DUMMY);
            } catch (LowlevelError e) {
                if (emulator.getExecuteAddress().getOffset() == 0L) {
                    break;
                }

                throw e;
            } catch (CancelledException e) {
                break;
            }
        }

        // Extract return value
        Register returnRegister = prototype.getReturnStorage().getRegister();
        long returnValue = state.getValue(returnRegister);
        return returnValue;
    }
}
