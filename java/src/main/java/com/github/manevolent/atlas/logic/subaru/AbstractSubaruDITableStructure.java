package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.AbstractTableStructure;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.model.layout.TableLayoutType;
import com.github.manevolent.atlas.ui.Editor;
import com.google.common.collect.Sets;

import java.io.IOException;
import java.util.*;

import static com.github.manevolent.atlas.model.Axis.*;

public abstract class AbstractSubaruDITableStructure extends AbstractTableStructure {
    private static final Set<Axis> SUPPORTED_AXES_1D = Collections.unmodifiableSet(Sets.newHashSet(X));
    private static final Set<Axis> SUPPORTED_AXES_2D = Collections.unmodifiableSet(Sets.newHashSet(X, Y));
    private static final Set<Axis> SUPPORTED_AXES_3D = Collections.unmodifiableSet(Sets.newHashSet(X, Y, Z));

    private final Pointer base;
    private Header header;

    protected AbstractSubaruDITableStructure(Calibration calibration, Pointer base) {
        super(calibration);
        this.base = base;
    }

    public Pointer getBase() {
        return base;
    }

    protected abstract Header readHeader() throws IOException;

    private Header readHeaderIntl() throws IOException {
        if (header == null) {
            header = readHeader();
        }
        return header;
    }

    @Override
    public Pointer getSeries(Axis axis) throws IOException {
        switch (axis) {
            case X:
                return readHeaderIntl().getXPointer();
            case Y:
                return readHeaderIntl().getYPointer();
            case Z:
                return readHeaderIntl().getZPointer();
            default:
                throw new UnsupportedOperationException();
        }
    }

    @Override
    public Pointer getData() throws IOException {
        return readHeaderIntl().getDataPointer();
    }

    @Override
    public Set<Axis> getAxes() throws IOException {
        int dimensions = readHeaderIntl().getDimensions();
        return switch (dimensions) {
            case 0 -> Collections.emptySet();
            case 1 -> SUPPORTED_AXES_1D;
            case 2 -> SUPPORTED_AXES_2D;
            case 3 -> SUPPORTED_AXES_3D;
            default -> throw new UnsupportedOperationException();
        };
    }

    @Override
    public DataFormat getDataFormat() {
        //TODO
        return DataFormat.UBYTE;
    }

    @Override
    public DataFormat getDataFormat(Axis axis) {
        //TODO
        return DataFormat.UBYTE;
    }

    protected static class Header {
        private final int dimensions;
        private final Pointer dataPointer;
        private final Pointer xPointer;
        private final Pointer yPointer;
        private final Pointer zPointer;

        protected Header(int dimensions,
                         Pointer xPointer,
                         Pointer yPointer,
                         Pointer zPointer,
                         Pointer dataPointer) {
            this.dimensions = dimensions;
            this.dataPointer = dataPointer;
            this.xPointer = xPointer;
            this.yPointer = yPointer;
            this.zPointer = zPointer;
        }

        public int getDimensions() {
            return dimensions;
        }

        public Pointer getDataPointer() {
            return dataPointer;
        }

        public Pointer getXPointer() {
            return xPointer;
        }

        public Pointer getYPointer() {
            return yPointer;
        }

        public Pointer getZPointer() {
            return zPointer;
        }
    }

    @Override
    public String toString() {
        Header header;
        try {
            header = readHeaderIntl();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        switch (header.dimensions) {
            case 1:
                return base.toString() + " "
                        + header.xPointer.getSize()
                        + " x=" + header.xPointer
                        + " data=" + header.dataPointer;
            case 2:
                return base.toString() + " "
                        + header.xPointer.getSize() + "x" + header.yPointer.getSize()
                        + " x=" + header.xPointer
                        + " y=" + header.yPointer
                        + " data=" + header.dataPointer;
            case 3:
                return base.toString() + " "
                        + header.xPointer.getSize() + "x" + header.yPointer.getSize() + "x" + header.zPointer.getSize()
                        + " x=" + header.xPointer
                        + " y=" + header.yPointer
                        + " z=" + header.zPointer
                        + " data=" + header.dataPointer;
            default:
                throw new UnsupportedOperationException();
        }
    }

    @Override
    public Table createTable(Calibration calibration) throws IOException {
        Header header = readHeaderIntl();

        Table.Builder table = Table.builder()
                .withName("Table " + base.toString())
                .withLayoutType(TableLayoutType.STANDARD);

        switch (header.dimensions) {
            case 1:
                table.withAxis(X, guessSeries(calibration, header.getXPointer()));
                break;
            case 2:
                table.withAxis(X, guessSeries(calibration, header.getXPointer()));
                table.withAxis(Y, guessSeries(calibration, header.getYPointer()));
                break;
            case 3:
                table.withAxis(X, guessSeries(calibration, header.getXPointer()));
                table.withAxis(Y, guessSeries(calibration, header.getYPointer()));
                table.withAxis(Z, guessSeries(calibration, header.getZPointer()));
                break;
            default:
                throw new UnsupportedOperationException();
        }

        table.withData(guessData(table, calibration, header.getDataPointer()));

        return table.build();
    }

    private Series guessSeries(Calibration calibration, Pointer pointer) throws IOException {
        for (DataFormat format : Arrays.stream(DataFormat.values())
                .sorted(Comparator.comparingInt(f -> f.isSigned() ? 1 : 0)).toList()) {
            Series series = new Series();
            series.setScale(Scale.getNone(format));
            series.setAddress(pointer.toAddress(calibration));
            series.setLength(pointer.getSize());

            float[] values = series.getAll(calibration);
            float lastValue = 0, value;
            boolean good = true;
            int direction = -1;
            for (int i = 0; i < values.length; i ++) {
                value = values[i];
                if (direction < 0 && i > 0 && value != lastValue) {
                    if (value > lastValue) {
                        direction = 1;
                    } else {
                        direction = 0;
                    }
                }

                if (direction >= 0 && (direction == 1 ? lastValue > value : lastValue < value)) {
                    good = false;
                    break;
                }
                lastValue = value;
            }

            if (good) {
                return series;
            }
        }

        throw new IllegalArgumentException("Failed to guess format of pointer " + pointer.toString()
                + " on table " + toString());
    }


    private Series guessData(Table.Builder builder, Calibration calibration, Pointer pointer)
            throws IOException {
        class Weight {
            DataFormat format;
            float variance_rms;
        }
        List<Weight> weights = new ArrayList<>();

        for (DataFormat format : Arrays.stream(DataFormat.values())
                .sorted(Comparator.comparingInt(f -> f.isSigned() ? 1 : 0)).toList()) {
            if (format == DataFormat.FLOAT) {
                continue;
            }

            float min = format.getMin();
            float max = format.getMax();

            Series dataSeries = new Series();
            dataSeries.setScale(Scale.getNone(format));
            dataSeries.setAddress(pointer.toAddress(calibration));
            dataSeries.setLength(pointer.getSize());

            builder.withData(dataSeries);
            Table test = builder.build();

            Map<Axis, Integer> coordinates = new LinkedHashMap<>();
            Set<Axis> axes = test.getAxes().keySet();
            for (Axis axis : axes) {
                coordinates.put(axis, 0);
            }

            float sum = 0f, last, value, diff;
            int num = 0;
            for (Axis axis : axes) {
                Series series = test.getSeries(axis);
                Axis other = axis == X ? Y : X;
                int otherSize = axes.contains(other) ? test.getSeries(other).getLength() : 1;
                for (int i = 0; i < otherSize; i ++) {
                    last = 0f;
                    coordinates.put(other, i);
                    for (int j = 0; j < series.getLength(); j ++) {
                        coordinates.put(axis, j);
                        value = test.getCell(calibration, coordinates);
                        value = (value - min) / (max - min);
                        if (j > 0) {
                            diff = (float) Math.pow(value - last, 2);
                            sum += diff;
                            num++;
                        }
                        last = value;
                    }
                }
            }

            float rms = (float) Math.sqrt(sum / num);

            if (format.isSigned()) {
                rms += 0.00001f;
            }

            Weight weight = new Weight();
            weight.format = format;
            weight.variance_rms = rms;
            weights.add(weight);
        }

        Weight picked = weights.stream().min(Comparator.comparingDouble(w -> w.variance_rms)).orElse(null);

        Series dataSeries = new Series();
        dataSeries.setScale(Scale.getNone(picked.format));
        dataSeries.setAddress(pointer.toAddress(calibration));
        dataSeries.setLength(pointer.getSize());

        return dataSeries;
    }
}
