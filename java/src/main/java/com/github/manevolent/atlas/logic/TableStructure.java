package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.model.Axis;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.DataFormat;
import com.github.manevolent.atlas.model.Table;

import java.io.IOException;
import java.util.Set;

public interface TableStructure {

    /**
     * Gets the calibration for this table structure.
     * @return
     */
    Calibration getCalibration();

    /**
     * Gets the axes this table has.
     *
     * @return
     */
    Set<Axis> getAxes() throws IOException;

    /**
     * Gets the length of a particular axis.
     * @param axis axis.
     * @return
     */
    default int getAxisLength(Axis axis) throws IOException {
        return getSeries(axis).getSize();
    }

    /**
     * Gets the length of the data axis.
     * @return data axis length.
     */
    default int getDataLength() throws IOException {
        return getData().getSize();
    }

    /**
     * Gets the data format for a particular series.
     * @param axis axis.
     * @return data format for the series backing the provided axis.
     */
    DataFormat getDataFormat(Axis axis);

    /**
     * Gets the data format for the data seres.
     * @return data format for the data series.
     */
    DataFormat getDataFormat();

    /**
     * Gets a data pointer to a given axis series.
     * @param axis axis.
     * @return pointer to the axis series.
     */
    Pointer getSeries(Axis axis) throws IOException;

    /**
     * Gets a data pointer to the data series.
     * @return pointer to the data series.
     */
    Pointer getData() throws IOException;

    /**
     * Gets a data pointer to the root of the structure.
     * @return pointer to the root of the structure.
     */
    Pointer getRoot() throws IOException;

    /**
     * Creates a table instance for this structure.
     * @param calibration calibration to create the table for.
     * @return Table object
     */
    Table createTable(Calibration calibration) throws IOException;

}
