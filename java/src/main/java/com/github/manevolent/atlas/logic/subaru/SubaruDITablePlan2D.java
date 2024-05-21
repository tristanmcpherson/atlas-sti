package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.model.*;

import java.io.IOException;
import java.util.*;

import static com.github.manevolent.atlas.model.Axis.X;
import static com.github.manevolent.atlas.model.Axis.Y;

public class SubaruDITablePlan2D {
/*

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
    }*/
}
