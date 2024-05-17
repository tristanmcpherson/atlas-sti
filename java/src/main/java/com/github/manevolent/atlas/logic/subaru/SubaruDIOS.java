package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.ghidra.AtlasCodeBlock;
import com.github.manevolent.atlas.ghidra.AtlasMemoryBlock;
import com.github.manevolent.atlas.logic.OS;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.logic.TableStructure;
import com.github.manevolent.atlas.logic.DataReference;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.MemorySection;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;
import db.Transaction;
import ghidra.app.plugin.processors.sleigh.SleighLanguageProvider;
import ghidra.framework.store.LockException;
import ghidra.program.database.ProgramDB;
import ghidra.program.model.address.AddressOverflowException;
import ghidra.program.model.address.AddressSpace;
import ghidra.program.model.address.GenericAddressSpace;
import ghidra.program.model.lang.Language;
import ghidra.program.model.lang.LanguageID;
import ghidra.program.model.listing.Program;
import ghidra.program.model.mem.MemBuffer;
import ghidra.program.model.mem.MemoryAccessException;
import ghidra.program.model.mem.MemoryBlock;
import ghidra.program.model.mem.MemoryConflictException;
import ghidra.util.exception.CancelledException;
import ghidra.util.task.TaskMonitor;

import java.io.EOFException;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;

public class SubaruDIOS implements OS {
    private static final LanguageID languageId = new LanguageID("v850e3:LE:32:default");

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

    public SubaruDIOS() {
    }

    @Override
    public String getName() {
        return "Subaru DI - " + getLanguage().getLanguageID();
    }

    @Override
    public Language getLanguage() {
        return SleighLanguageProvider.getSleighLanguageProvider().getLanguage(languageId);
    }

    @Override
    public Program getProgram(Calibration calibration) throws IOException {
        ProgramDB program = new ProgramDB(calibration.getName(),
                getLanguage(),
                getLanguage().getDefaultCompilerSpec(),
                calibration);

        AddressSpace addressSpace = program.getAddressFactory().getAddressSpace("ram");
        MemoryBlock block;

        try (Transaction trans = program.openTransaction("new block")) {
            try {
                block = program.getMemory().createInitializedBlock(
                        calibration.getName(),
                        addressSpace.getAddress(calibration.getBaseAddress()),
                        (long) calibration.getLength(),
                        (byte) 0x00,
                        TaskMonitor.DUMMY,
                        false);
            } catch (LockException | MemoryConflictException | AddressOverflowException | CancelledException e) {
                throw new RuntimeException(e);
            }

            try {
                block.putBytes(block.getStart(), calibration.readFully());
            } catch (MemoryAccessException e) {
                throw new RuntimeException(e);
            }
        }

        return program;
    }

    @Override
    public TableStructure guessTableStructure(Calibration calibration, long offset) throws IOException {
        for (TablePlan plan : plans) {
            TableStructure structure = plan.createFromCode(calibration, offset);

            try {
                if (structure instanceof AbstractSubaruDITableStructure dit) {
                    dit.readHeader();
                }

                return structure;
            } catch (IllegalArgumentException | EOFException ex) {
                // Ignore
            }
        }

        return null;
    }

    @Override
    public List<DataReference> getDataReferences(Calibration calibration, ProgressListener listener)
            throws IOException {
        /*int length = calibration.getLength();
        AtomicInteger completed = new AtomicInteger();
        Program program = getProgram(calibration);

        try {
            return Jobs.parallelize(IntStream.range(0, length - 4).boxed().parallel().flatMap(offs -> {
                if (Thread.interrupted()) {
                    throw new RuntimeException(new InterruptedException());
                }

                int num = completed.incrementAndGet();
                if (num % 2048 == 0) {
                    listener.updateProgress("Searching for data references...", (float)num /(float) length);
                }

                InstructionDecoder decoder = instructionSet.newDecoder(calibration, offs);

                Instruction instruction;
                try {
                    instruction = decoder.read();
                } catch (Exception e) {
                    return Stream.empty();
                }

                if (instruction == null) {
                    return Stream.empty();
                }

                return instruction.getOperands().stream()
                        .filter(operand -> operand instanceof ImmediateOperand)
                        .map(operand -> (ImmediateOperand) operand)
                        .map(imm -> {
                            int address = imm.getData();
                            Pointer pointer = new Pointer(address, 0);
                            return new DataReference(instruction, pointer);
                        })
                        .filter(ref ->
                                calibration.getSection().intersects(ref.getData().getAddress(), 1));
            }));
        } catch (ExecutionException | InterruptedException e) {
            throw new RuntimeException(e);
        }*/
        throw new UnsupportedEncodingException();
    }

    /*@Override
    public TableStructure inspectReference(Calibration calibration, DataReference reference) throws IOException {
        InstructionSet instructionSet = getArchitecture().getInstructionSet();
        Emulator emulator = instructionSet.newDecoder(calibration, reference.getCode().getAddress()).emulate();
        while (true) {
            emulator.step();
        }
    }*/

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
