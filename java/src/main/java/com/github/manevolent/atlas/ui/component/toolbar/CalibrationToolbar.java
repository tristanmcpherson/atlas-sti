package com.github.manevolent.atlas.ui.component.toolbar;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.ui.util.Layout;

import javax.swing.*;
import java.awt.*;
import java.util.Comparator;

/**
 * A toolbar that supports changing calibrations
 * @param <T> parent type
 */
public abstract class CalibrationToolbar<T> extends Toolbar<T> {

    protected CalibrationToolbar(T parent) {
        super(parent);
    }

    private JComboBox<Calibration> initCalibrationsList() {
        DefaultComboBoxModel<Calibration> model = new DefaultComboBoxModel<>();

        getCalibrations().stream()
                .sorted(Comparator.comparing(Calibration::getName))
                .forEach(model::addElement);

        JComboBox<Calibration> calibrations = new JComboBox<>(model);
        calibrations.setSelectedItem(getCalibration());

        calibrations.addItemListener(e -> {
            Calibration selected = (Calibration) e.getItem();
            Calibration decided = selected;
            if (selected != getCalibration()) {
                decided = getEditor().withWaitCursor(() -> setCalibration(selected));
            }
            if (decided != selected) {
                calibrations.setSelectedItem(decided);
            }
        });

        Layout.preferWidth(calibrations, 150);

        calibrations.setMaximumSize(new Dimension(200, Integer.MAX_VALUE));
        calibrations.setFocusable(false);
        calibrations.setToolTipText("Active calibration");

        return calibrations;
    }

    @Override
    protected void initComponent(JToolBar toolBar) {
        initLeftComponent(toolBar);

        toolBar.add(Box.createHorizontalGlue());
        toolBar.add(initCalibrationsList());
    }

    /**
     * Initializes the left side of the toolbar component
     * @param toolBar toolBar to initialize
     */
    protected abstract void initLeftComponent(JToolBar toolBar);

    /**
     * Called when the selected calibration changes.
     * @param calibration selected calibration.
     * @return calibration to set on the toolbar.
     */
    protected abstract Calibration setCalibration(Calibration calibration);

    /**
     * Gets the current calibration.
     * @return current calibration.
     */
    protected abstract Calibration getCalibration();

    /**
     * Gets the list of all available calibrations.
     * @return calibration list.
     */
    protected abstract java.util.List<Calibration> getCalibrations();

}
