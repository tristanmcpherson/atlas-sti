package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.TableFunction;
import com.github.manevolent.atlas.logic.TablePlan;
import ghidra.app.emulator.Emulator;
import ghidra.app.emulator.EmulatorHelper;
import ghidra.app.emulator.MemoryAccessFilter;
import ghidra.pcode.emulate.EmulateExecutionState;

import ghidra.pcode.memstate.MemoryState;
import ghidra.program.model.address.Address;
import ghidra.program.model.address.AddressSpace;
import ghidra.program.model.lang.Register;
import ghidra.program.model.listing.Program;
import ghidra.program.model.pcode.FunctionPrototype;

import ghidra.util.Msg;
import ghidra.util.exception.CancelledException;
import ghidra.util.task.TaskMonitor;
import org.checkerframework.checker.units.qual.A;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static com.github.manevolent.atlas.model.Axis.X;
import static com.github.manevolent.atlas.model.Axis.Y;

/**
 * Models after the Subaru DI OS code for computing tables
 */
public class SubaruDITableFunction implements TableFunction {
    private final SubaruDIOS os;
    private final Program program;
    private final Address functionAddress;
    private final Register returnRegister;

    private final Register[] arguments;

    public SubaruDITableFunction(SubaruDIOS os, Program program, FunctionPrototype prototype, Address functionAddress) {
        this.os = os;
        this.program = program;
        this.functionAddress = functionAddress;
        this.returnRegister = prototype.getReturnStorage().getRegister();

        this.arguments = IntStream.range(0, prototype.getNumParams())
                .mapToObj(prototype::getParam)
                .map(p -> p.getStorage().getRegister())
                .toArray(Register[]::new);
    }

    @Override
    public SubaruDIOS getOS() {
        return os;
    }

    @Override
    public long getOffset() {
        return functionAddress.getOffset();
    }

    @Override
    public int getDimensions() {
        return arguments.length - 1;
    }

    protected Emulator newEmulator(long structureAddress, int... coordinates) {
        Emulator emulator = new EmulatorHelper(program).getEmulator();
        MemoryState state = emulator.getMemState();

        // Set the table struct offset
        state.setValue(arguments[0], structureAddress);

        // Set X,Y
        for (int i = 0; i < coordinates.length; i ++) {
            int coordinateValue = coordinates[i];
            state.setValue(arguments[i + 1], coordinateValue);
        }

        emulator.setExecuteAddress(functionAddress.getOffset());

        return emulator;
    }

    protected float emulate(long structureAddress, MemoryAccessFilter filter, int... coordinates) {
        int dimensions = getDimensions();
        if (coordinates.length != dimensions) {
            throw new IllegalArgumentException(String.format("%d != %d", coordinates.length, dimensions));
        }

        Emulator emulator = newEmulator(structureAddress, coordinates);

        try {
            if (filter != null) {
                emulator.addMemoryAccessFilter(filter);
            }

            // Execute
            while (emulator.getEmulateExecutionState() != EmulateExecutionState.FAULT
                    && emulator.getExecuteAddress().getOffset() != 0L) {
                try {
                    emulator.executeInstruction(true, TaskMonitor.DUMMY);
                } catch (CancelledException e) {
                    break;
                }
            }

            Register returnRegister = this.returnRegister;

            if (returnRegister == null) {
                //TODO: Assuming r10 is always return is probably a terrible idea
                returnRegister = program.getRegister("r10");
            }

            // Extract return value
            return emulator.getMemState().getValue(returnRegister);
        } finally {
            emulator.dispose();
        }
    }

    @Override
    public TablePlan inspect() {
        return new TableInspector(os.getByteOrder()).getLayout();
    }

    @Override
    public float compute(long structureAddress, int... coordinates) {
        return emulate(structureAddress, null, coordinates);
    }

    private class TableInspector extends MemoryAccessFilter {
        private static final int a_length = 3;
        private static final int b_length = 5;
        private static final int max_length = Math.max(a_length, b_length);
        private static final List<Integer> lengths = new ArrayList<>();
        static {
            lengths.add(a_length);
            lengths.add(b_length);
        }

        private static final long root = 0xA7145000L;
        private static final long dataRoot = root + 0x6400;
        private static final int dataLength = max_length * max_length;
        private static final List<Long> dataOffsets = new ArrayList<>();
        static {
            dataOffsets.add(dataRoot);
            dataOffsets.add(dataRoot + dataLength);
            dataOffsets.add(dataRoot + (dataLength * 2));
        }

        private final ByteOrder byteOrder;

        private final AtomicInteger usedSizeOffsets = new AtomicInteger(0);
        private final AtomicInteger usedDataOffsets = new AtomicInteger(0);

        private final Map<Long, Long> offsets = new HashMap<>();
        private final Map<Long, Integer> axisLengths = new HashMap<>();
        private final Map<Long, Integer> axisDataSizes = new HashMap<>();
        private final Map<Long, Long> dataToStruct = new HashMap<>();
        private final Map<Integer, Long> lengthToStruct = new HashMap<>();
        private final Map<Long, Integer> maxReadIndex = new HashMap<>();
        private final Map<Long, Integer> reads = new HashMap<>();
        private final Map<Long, Integer> maxReadValue = new HashMap<>();

        private TableInspector(ByteOrder byteOrder) {
            this.byteOrder = byteOrder;
        }

        /**
         * Handle memory read events from the OS code and generate new pointers, etc. based on the access request.
         * @param addressSpace the address space being read
         * @param addr the address being read
         * @param len the length of memory being read
         * @param data the mutable data buffer
         */
        @Override
        protected void processRead(AddressSpace addressSpace, long addr, int len, byte[] data) {
            if (!addressSpace.isMemorySpace()) {
                return;
            }

            ByteBuffer buffer = ByteBuffer.wrap(data).order(byteOrder);

            // Table structure access
            if (addr >= root && addr + len <= root + 16) {
                if (len == 4) {
                    long dataOffset = offsets.computeIfAbsent(addr,
                            a -> dataOffsets.get(usedDataOffsets.getAndIncrement()));
                    dataToStruct.put(dataOffset, addr);
                    maxReadIndex.put(dataOffset, 0);
                    maxReadValue.put(dataOffset, 0);
                    reads.put(dataOffset, 0);
                    buffer.putInt((int) (dataOffset & 0xFFFFFFFFL));
                } else if (len == 1) {
                    int size = axisLengths.computeIfAbsent(addr,
                            a -> lengths.get(usedSizeOffsets.getAndIncrement()));
                    lengthToStruct.put(size, addr);
                    buffer.put((byte) (size & 0xFF));
                } else {
                    throw new UnsupportedOperationException();
                }
            }

            for (int i = 0; i < offsets.size(); i ++) {
                long offset = dataOffsets.get(i);
                int padding = i * dataLength;
                if (addr >= offset && addr + len <= offset + dataLength) {
                    int index = (int) ((addr - offset) / len);
                    int value;

                    if (getDimensions() == 2) {
                        value = index;
                    } else {
                        value = padding + index;
                    }

                    axisDataSizes.put(offset, Math.toIntExact(len));

                    if (len == 1) {
                        buffer.put((byte) value);
                    } else if (len == 2) {
                        buffer.putShort((short) value);
                    } else if (len == 4) {
                        buffer.putInt(value);
                    } else {
                        throw new UnsupportedOperationException();
                    }

                    Integer maxIndex = maxReadIndex.get(offset);
                    index = Math.max(maxIndex, index);
                    if (index > maxIndex) {
                        maxReadIndex.put(offset, index);
                    }

                    reads.compute(offset, (o, v) -> v + 1);

                    Integer maxValue = maxReadValue.get(offset);
                    value = Math.max(maxValue, value);
                    if (value > maxValue) {
                        maxReadValue.put(offset, value);
                    }

                    break;
                }
            }
        }

        @Override
        protected void processWrite(AddressSpace addressSpace, long l, int i, byte[] bytes) {

        }

        private TablePlan getLayout1D() {
            int result;

            int x_size_offset = -1;
            int x_data_offset = -1, data_offset = -1;
            int x_data_size = -1, data_size = -1;

            result = (int) emulate(TableInspector.root, this, 4 - 1);

            // Switch over the value the OS firmware function returned
            switch (result) {
                // Typical scenario when a=x and b=y
                case 27:
                    x_size_offset = (int) (lengthToStruct.get(a_length) - root);

                    for (Map.Entry<Long, Integer> entry : maxReadValue.entrySet()) {
                        int size = axisDataSizes.get(entry.getKey());

                        if (entry.getValue() == 27) {
                            data_offset = (int) (dataToStruct.get(entry.getKey()) - root);
                            data_size = size;
                        } else {
                            x_data_offset = (int) (dataToStruct.get(entry.getKey()) - root);
                            x_data_size = size;
                        }
                    }

                    break;
            }

            if (x_size_offset < 0 || x_data_offset < 0 || data_offset < 0 || x_data_size < 0 || data_size < 0) {
                throw new UnsupportedOperationException();
            }

            return new SubaruDITablePlan1D(os, SubaruDITableFunction.this, x_size_offset, x_data_offset, data_offset,
                    data_size, x_data_size);
        }

        private TablePlan getLayout2D() {
            int result;

            int x_size_offset = -1, y_size_offset = -1;
            int x_data_offset = -1, y_data_offset = -1, data_offset = -1;
            int x_data_size = -1, y_data_size = -1, data_size = -1;

            result = (int) emulate(TableInspector.root, this, 0, 4 - 1);

            int a_size_offset = (int) (lengthToStruct.get(a_length) - root);
            int b_size_offset = (int) (lengthToStruct.get(b_length) - root);

            // Switch over the value the OS firmware function returned
            switch (result) {
                case 3: // X-axis was long enough to supply this value
                    // Typical scenario when a=y and b=x
                    x_size_offset = a_size_offset;
                    y_size_offset = b_size_offset;
                    break;
                case 2: // Ran over the X-axis
                    // a=x and b=y
                    x_size_offset = b_size_offset;
                    y_size_offset = a_size_offset;
                    break;
                default:
                    throw new UnsupportedOperationException(Integer.toString(result));
            }

            int[] counts = this.reads.values().stream().sorted().mapToInt(x -> x).toArray();

            if (Arrays.equals(counts, new int[] { 1, 2, 5 })) {
                for (Map.Entry<Long, Integer> read : this.reads.entrySet()) {
                    int offset = (int) (dataToStruct.get(read.getKey()) - root);
                    int size = axisDataSizes.get(read.getKey());
                    switch (read.getValue()) {
                        case 1:
                            x_data_offset = offset;
                            x_data_size = size;
                            break;
                        case 2:
                            data_offset = offset;
                            data_size = size;
                            break;
                        case 5:
                            y_data_offset = offset;
                            y_data_size = size;
                            break;
                    }
                }
            } else if (Arrays.equals(counts, new int[] { 4, 4, 6 })) {
                for (Map.Entry<Long, Integer> read : this.maxReadValue.entrySet()) {
                    int offset = (int) (dataToStruct.get(read.getKey()) - root);
                    int size = axisDataSizes.get(read.getKey());
                    switch (read.getValue()) {
                        case 2:
                            x_data_offset = offset;
                            x_data_size = size;
                            break;
                        case 4:
                            y_data_offset = offset;
                            y_data_size = size;
                            break;
                        case 8:
                            data_offset = offset;
                            data_size = size;
                            break;
                    }
                }
            } else if (Arrays.equals(counts, new int[] { 4, 5, 6 })) {
                for (Map.Entry<Long, Integer> read : this.maxReadValue.entrySet()) {
                    int offset = (int) (dataToStruct.get(read.getKey()) - root);
                    int size = axisDataSizes.get(read.getKey());
                    switch (read.getValue()) {
                        case 2:
                            y_data_offset = offset;
                            y_data_size = size;
                            break;
                        case 4:
                            x_data_offset = offset;
                            x_data_size = size;
                            break;
                        case 5:
                            data_offset = offset;
                            data_size = size;
                            break;
                    }
                }
            } else {
                throw new UnsupportedOperationException(Arrays.toString(counts));
            }

            if (x_size_offset < 0 || y_size_offset < 0 || x_data_offset < 0 || y_data_offset < 0 || data_offset < 0) {
                throw new UnsupportedOperationException();
            }

            return new SubaruDITablePlan2D(os, SubaruDITableFunction.this,
                    x_size_offset, y_size_offset, x_data_offset, y_data_offset, data_offset,
                    data_size, x_data_size, y_data_size);
        }

        /**
         * Fire emulation of the table in a manner that proves its axis cardinality. This emulation will record the
         * memory access to this helper class. We can store the state of the memory access in fields and retrieve it to
         * discern not only the table structure layout, but also data formats and such.
         * @return TableLayout modeling the struct offsets for this function.
         */
        public TablePlan getLayout() {
            switch (getDimensions()) {
                case 1:
                    return getLayout1D();
                case 2:
                    return getLayout2D();
                default:
                    throw new UnsupportedOperationException(getDimensions() + " dimensions");
            }
        }
    }
}
