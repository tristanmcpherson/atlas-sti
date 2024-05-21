package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.*;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.OSType;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;
import com.github.manevolent.atlas.ui.util.Jobs;
import ghidra.app.decompiler.DecompInterface;
import ghidra.app.decompiler.DecompileResults;

import ghidra.program.disassemble.Disassembler;
import ghidra.program.model.address.Address;
import ghidra.program.model.data.PointerDataType;

import ghidra.program.model.lang.OperandType;

import ghidra.program.model.listing.Function;
import ghidra.program.model.listing.Instruction;
import ghidra.program.model.listing.Program;

import ghidra.program.model.pcode.FunctionPrototype;
import ghidra.program.model.pcode.HighFunction;
import ghidra.program.model.pcode.HighSymbol;
import ghidra.program.model.scalar.Scalar;
import ghidra.program.model.symbol.RefType;
import ghidra.util.UndefinedFunction;

import ghidra.util.task.TaskMonitor;

import java.io.IOException;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public class SubaruDIOS extends AbstractGhidraOS {
    private static final String languageId = "v850e3:LE:32:default";

    private static final List<TablePlan> plans = Arrays.asList(
            /**
             * The table data header is laid out quite logically, with the sizes first and then the pointers after
             * This is the most common type
             *
             * EXAMPLE (1D)
             *         00141648 10              ??         10h
             *         00141649 00              ??         00h
             *         0014164a 00              ??         00h
             *         0014164b 00              ??         00h
             *         0014164c 4c 7f 0a 00     addr
             *         00141650 7c 77 0a 00     addr
             */
        new TablePlan(0x00, SubaruDITableStructureA::new),

            /**
             * Table data is backwards to the 'A' variant. Typical in waste-gate logic.
             *
             * Pointers:
             *      The first pointer is the data pointer to the table
             *      The second pointer is the X axis
             *
             * Header (size):
             *      The first number is the X axis size
             *
             * EXAMPLE (1D):
             *         001469b0 70 91 02 00     addr
             *         001469b4 a8 09 03 00     addr
             *         001469b8 10              ??         10h
             *         001469b9 00              ??         00h
             *         001469ba 00              ??         00h
             *         001469bb 00              ??         00h
             */
        new TablePlan(0x00, SubaruDITableStructureB1::new),

            /**
             * Table data is backwards to the 'A' variant. Typical in waste-gate logic.
             *
             * Pointers:
             *      The first pointer is the data pointer to the table
             *      The second pointer is the Y axis
             *      The third pointer is the X axis
             *
             * Header (size):
             *      The first header number is the Y axis size
             *      The second number is the X axis size
             *
             * EXAMPLE (2D):
             *         00146940 70 c9 02 00     addr
             *         00146944 38 ae 02 00     addr
             *         00146948 5c ae 02 00     addr
             *         0014694c 12              ??         12h
             *         0014694d 1e              ??         1Eh
             *         0014694e 00              ??         00h
             *         0014694f 00              ??         00h
             */
        new TablePlan(0x00, SubaruDITableStructureB2::new)

    );

    public SubaruDIOS(Calibration calibration) throws IOException {
        super(calibration, languageId);
    }

    @Override
    public OSType getType() {
        return OSType.SUBARU_DI_RH850;
    }

    @Override
    public TableFunction createFunction(long offset) throws IOException {
        Program program = getProgram();
        Disassembler disassembler = newDisassembler();

        Address codeAddress = program.getAddressFactory().getDefaultAddressSpace().getAddressInThisSpaceOnly(offset);
        Function function = findNextFunction(program, disassembler, codeAddress);
        if (function == null) {
            return null;
        }

        DecompInterface decomp = new DecompInterface();
        decomp.openProgram(program);
        DecompileResults results = decomp.decompileFunction(function, 60, TaskMonitor.DUMMY);
        if (!results.decompileCompleted()) {
            throw new IllegalArgumentException(Long.toHexString(offset) + ":" +
                    " decompile incomplete (err=" + results.getErrorMessage() + ")");
        }

        HighFunction highFunction = results.getHighFunction();
        FunctionPrototype prototype = highFunction.getFunctionPrototype();

        // Qualify the function
        if (prototype.getNumParams() != 2 && prototype.getNumParams() != 3) {
            // Failed to qualify: table can't be 1D or 2D
            throw new IllegalArgumentException(Long.toHexString(offset) + ": " + prototype.getNumParams() + " arguments");
        }

        HighSymbol param_1 = prototype.getParam(0);
        if (!(param_1.getDataType() instanceof PointerDataType)) {
            // Failed to qualify: table functions always start with a pointer as their first argument (to the table struct)
            throw new IllegalArgumentException(Long.toHexString(offset) + ": param_1 is not a pointer");
        }

        if (highFunction.getGlobalSymbolMap().getSymbols().hasNext()) {
            // Table functions always seem to avoid any constants
            throw new IllegalArgumentException(Long.toHexString(offset) + ": references global symbol(s)");
        }

        return new SubaruDITableFunction(program, prototype, function.getEntryPoint());
    }

    @Override
    public TableStructure inspectTableStructure(long offset) throws IOException {
        return null;
    }

    @Override
    public List<DataReference> getDataReferences(ProgressListener listener)
            throws IOException {
        Program program = getProgram();

        int length = getCalibration().getLength();
        AtomicInteger completed = new AtomicInteger();
        ThreadLocal<Disassembler> disassemblerLocal = new ThreadLocal<>();

        try {
            return Jobs.parallelize(IntStream.range(0, length - 4).boxed().flatMap(offs -> {
                if (Thread.interrupted()) {
                    throw new RuntimeException(new InterruptedException());
                }

                int num = completed.incrementAndGet();
                if (num % 2048 == 0) {
                    listener.updateProgress("Searching for data references...", (float)num /(float) length);
                }

                Address address = program.getAddressFactory().getDefaultAddressSpace().getAddressInThisSpaceOnly(offs);

                Instruction instruction;

                Disassembler disassembler;
                disassembler = disassemblerLocal.get();
                if (disassembler == null) {
                    disassembler = newDisassembler();
                    disassemblerLocal.set(disassembler);
                }

                disassembler.resetDisassemblerContext();
                instruction = disassembleOne(disassembler, address);

                if (instruction == null) {
                    return Stream.empty();
                }

                if (!instruction.getMnemonicString().equals("mov")) {
                    return Stream.empty();
                }

                int type = instruction.getOperandType(0);
                if (type != OperandType.SCALAR) {
                    return Stream.empty();
                }

                Scalar scalar = instruction.getScalar(0);
                long offset = scalar.getUnsignedValue();

                if (getCalibration().getSection().contains(offset)) {
                    return Stream.empty();
                }

                DataReference dataReference = new DataReference(
                        new Pointer(instruction.getAddress().getOffset(), instruction.getLength()),
                        new Pointer(offset, 1));

                return Stream.of(dataReference);
            }));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private Function findNextFunction(Program program, Disassembler disassembler, Address address) {
        disassembler.resetDisassemblerContext();

        Instruction instruction;
        Address function = null;

        while (true) {
            instruction = disassembleOne(disassembler, address);
            if (instruction == null) break;

            if (instruction.getFlowType() == RefType.UNCONDITIONAL_CALL) {
                function = instruction.getFlows()[0];
                break;
            }

            address = instruction.getDefaultFallThrough();
            if (address == null) {
                break;
            }
        }

        if (function == null) {
            return null;
        }

        return new UndefinedFunction(program, function);
    }

    private static class TablePlan {
        // The offset from the code pointer that the table header (sizes) live at
        private final int codeOffset;

        // A function to call to make a table structure from this plan
        private final BiFunction<Calibration, Pointer, TableStructure> constructor;

        private TablePlan(int codeOffset,
                          BiFunction<Calibration, Pointer, TableStructure> constructor) {
            this.codeOffset = codeOffset;

            this.constructor = constructor;
        }

        public TableStructure createFromCode(Calibration calibration, long offset) {
            return constructor.apply(calibration, new Pointer(this.codeOffset + offset, 4));
        }
    }
}
