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
    private JComboBox<Calibration> calibrations;

    private boolean updating;

    protected CalibrationToolbar(T parent) {
        super(parent);
    }

    private DefaultComboBoxModel<Calibration> initModel() {
        DefaultComboBoxModel<Calibration> model = new DefaultComboBoxModel<>();

        getCalibrations().stream()
                .sorted(Comparator.comparing(Calibration::getName))
                .forEach(model::addElement);

        return model;
    }

    private JComboBox<Calibration> initCalibrationsList() {
        calibrations = new JComboBox<>(initModel());
        calibrations.setSelectedItem(getCalibration());

        calibrations.addItemListener(e -> onSelected((Calibration) e.getItem()));

        Layout.preferWidth(calibrations, 150);

        calibrations.setMaximumSize(new Dimension(200, Integer.MAX_VALUE));
        calibrations.setFocusable(false);
        calibrations.setToolTipText("Active calibration");

        return calibrations;
    }

    private void onSelected(Calibration selected) {
        if (updating) {
            return;
        }

        Calibration decided = selected;
        if (selected != getCalibration()) {
            decided = getEditor().withWaitCursor(() -> setCalibration(selected));
        }
        if (decided != selected) {
            calibrations.setSelectedItem(decided);
        }
    }

    @Override
    protected void initComponent(JToolBar toolBar) {
        initLeftComponent(toolBar);

        toolBar.add(Box.createHorizontalGlue());
        toolBar.add(initCalibrationsList());
    }

    public void update() {
        if (calibrations == null) {
            return;
        }

        Object selected = calibrations.getSelectedItem();

        try {
            updating = true;
            calibrations.setModel(initModel());
        } finally {
            updating = false;
        }

        if (calibrations.getSelectedItem() != selected) {
             calibrations.setSelectedItem(selected);
        }

        SwingUtilities.invokeLater(() -> {
            calibrations.revalidate();
            calibrations.repaint();
        });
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
