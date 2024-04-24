package com.github.manevolent.atlas.math;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Table;
import org.checkerframework.checker.units.qual.A;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Helper class to isolate table interpolate functions.
 */
public final class TableInterpolation {

    /**
     * Interpolate a table, modifying the cells as necessary.
     *
     * @param type type of interpolation to perform (i.e. InterpolationType.LINEAR)
     * @param table table to interpolate the cells of
     * @param rows an array of selected rows
     * @param cols an array of selected columns
     */
    public static void interpolate(InterpolationType type, Table table, Calibration calibration,
                                   int[] rows, int[] cols) {
        interpolate(type.getFunction(), table, calibration, rows, cols);
    }

    public static void interpolate(InterpolationFunction func, Table table, Calibration calibration,
                                   int[] rows, int[] cols) {
        if ((rows.length == 0 || cols.length == 0)
                || (rows.length == 1 && cols.length == 1)) {
            // Nothing to do
          return;
        }

        // Create segments
        int rowIndex = 0;
        int colIndex = 0;


    }

    private interface Range {
        void interpolate(InterpolationFunction function);
    }

    private abstract static class AbstractRange implements Range {
        private final Table table;
        private final Calibration calibration;

        private AbstractRange(Table table, Calibration calibration) {
            this.table = table;
            this.calibration = calibration;
        }

        public Table getTable() {
            return table;
        }

        public Calibration getCalibration() {
            return calibration;
        }
    }

    private static final class Range1D extends AbstractRange {
        private Range1D(Table table, Calibration calibration) {
            super(table, calibration);
        }

        @Override
        public void interpolate(InterpolationFunction function) {

        }
    }

}

