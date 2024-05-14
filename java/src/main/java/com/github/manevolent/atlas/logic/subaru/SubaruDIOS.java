package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.Architecture;
import com.github.manevolent.atlas.logic.OS;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.logic.TableStructure;
import com.github.manevolent.atlas.logic.DataReference;
import com.github.manevolent.atlas.logic.machine.ImmediateOperand;
import com.github.manevolent.atlas.logic.machine.Instruction;
import com.github.manevolent.atlas.logic.machine.InstructionDecoder;
import com.github.manevolent.atlas.logic.machine.InstructionSet;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;
import com.github.manevolent.atlas.ui.util.Jobs;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public class SubaruDIOS implements OS {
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

    private final Architecture architecture;

    public SubaruDIOS(Architecture architecture) {
        this.architecture = architecture;
    }

    @Override
    public String getName() {
        return "Subaru DI - " + getArchitecture().toString();
    }

    @Override
    public Architecture getArchitecture() {
        return architecture;
    }

    @Override
    public List<TableStructure> findTableStructures(Calibration calibration, ProgressListener listener) {
        int length = calibration.getLength();
        AtomicInteger completed = new AtomicInteger();

        try {
            return Jobs.parallelize(IntStream.range(0, length - 4).boxed().parallel().flatMap(offs -> {
                if (Thread.interrupted()) {
                    throw new RuntimeException(new InterruptedException());
                }

                int num = completed.incrementAndGet();
                if (num % 2048 == 0) {
                    listener.updateProgress("Searching for tables...", (float)num /(float) length);
                }

                TableStructure structure;

                try {
                    structure = findTableStructure(calibration, calibration.getBaseAddress() + offs);
                } catch (IllegalArgumentException ex) {
                    structure = null;
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }

                if (structure != null) {
                    return Stream.of(structure);
                } else {
                    return Stream.empty();
                }
            }));
        } catch (ExecutionException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public int hashCode() {
        return super.hashCode();
    }

    @Override
    public TableStructure findTableStructure(Calibration calibration, long offset) throws IOException {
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
    public List<DataReference> getDataReferences(Calibration calibration, ProgressListener listener) {
        int length = calibration.getLength();
        AtomicInteger completed = new AtomicInteger();

        InstructionSet instructionSet = getArchitecture().getInstructionSet();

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
                        .filter(imm -> imm.getData().length == 4)
                        .map(imm -> {
                            int address = ByteBuffer.wrap(imm.getData()).order(instructionSet.getByteOrder())
                                    .asIntBuffer().get();
                            Pointer pointer = new Pointer(address, 0);
                            return new DataReference(instruction, pointer);
                        })
                        .filter(ref ->
                                calibration.getSection().intersects(ref.getData().getAddress(), 1));
            }));
        } catch (ExecutionException | InterruptedException e) {
            throw new RuntimeException(e);
        }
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
