package com.github.manevolent.atlas.ui.component.table;

import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.model.layout.TableLayoutType;
import com.github.manevolent.atlas.settings.Settings;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.behavior.ModelChangeListener;
import com.github.manevolent.atlas.ui.component.field.MemoryAddressField;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.util.*;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.event.InternalFrameAdapter;
import javax.swing.event.InternalFrameEvent;
import javax.swing.event.InternalFrameListener;
import java.awt.*;
import java.awt.Color;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;

import static com.github.manevolent.atlas.model.Axis.X;
import static com.github.manevolent.atlas.model.Axis.Y;
import static com.github.manevolent.atlas.ui.util.Fonts.bold;
import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;
import static javax.swing.JOptionPane.QUESTION_MESSAGE;

public class TableDefinitionEditor extends Window implements InternalFrameListener, ModelChangeListener {
    private final Table realTable;
    private final Map<Axis, JCheckBox> axisCheckboxes = new HashMap<>();
    private JButton swapButton;

    private Variant variant;

    private Table workingTable;
    private JPanel rootPanel;
    private TableEditor preview;
    private boolean dirty = false;

    private JButton save, open, copy, reset;

    public TableDefinitionEditor(Editor editor, Table table) {
        this(editor, table, editor.getCalibration().getVariant());
    }

    public TableDefinitionEditor(Editor editor, Table table, Variant variant) {
        super(editor);

        this.variant = variant;
        this.realTable = table;
        this.workingTable = table.copy();
    }
    
    public Project getProject() {
        return getParent().getProject();
    }

    public Table getTable() {
        return realTable;
    }

    private void setDirty(boolean dirty) {
        copy.setEnabled(!dirty);
        save.setEnabled(dirty);
        reset.setEnabled(dirty);
        open.setEnabled(getProject().getTables().contains(realTable));
        this.dirty = dirty;
    }

    private void createSaveRow(JPanel entryPanel, int row) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));

        panel.add(reset = Inputs.nofocus(Inputs.button(CarbonIcons.RESET, "Reset", "Reset entered values", () -> {
            if (JOptionPane.showConfirmDialog(getComponent(),
                    "Are you sure you want to reset " +
                    workingTable.getName() + "?",
                    "Reset",
                    JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
                return;
            }

            workingTable.apply(realTable);
            workingTable.setup(getProject());

            setDirty(false);
            Log.ui().log(Level.INFO, "Reset table definition back to project copy.");
            reinitialize();
            updateTitle();
        })));

        panel.add(save = Inputs.nofocus(Inputs.button(CarbonIcons.SAVE, "Save", "Save entered values", this::save)));

        panel.add(copy = Inputs.nofocus(Inputs.button(CarbonIcons.COPY, "Copy", "Copy this definition into a new table", () -> {
            String newTableName = (String) JOptionPane.showInputDialog(getParent(), "Specify a name",
                    "Copy Table",
                    QUESTION_MESSAGE, null, null, workingTable.getName());
            if (newTableName == null || newTableName.isBlank()) {
                return;
            }
            Table newTable = workingTable.copy();
            newTable.setName(newTableName);
            getParent().openTableDefinition(newTable);
        })));

        panel.add(open = Inputs.nofocus(Inputs.button(CarbonIcons.OPEN_PANEL_TOP, "Open", "Open table and edit cells",
                () -> {
                    getParent().openTable(realTable);
                })));

        boolean isProjectTable = getProject().getTables().contains(realTable);
        if (!isProjectTable) {
            setDirty(true);
            updateTitle();
        }

        save.setEnabled(dirty);
        reset.setEnabled(dirty);
        copy.setEnabled(isProjectTable);
        open.setEnabled(isProjectTable);

        entryPanel.add(panel,
                Layout.gridBagConstraints(
                        GridBagConstraints.SOUTHEAST, GridBagConstraints.NONE,
                        1, row, // pos
                        2, 1, // size
                        1, 1 // weight
                ));
    }

    private void save() {
        realTable.apply(workingTable);
        realTable.setup(getProject());

        getParent().setDirty(true);

        // Make sure the table is a part of the project
        if (!getProject().hasTable(realTable)) {
            getProject().addTable(realTable);
            Log.ui().log(Level.INFO, "Added new table definition of \"" + workingTable.getName()
                    + "\" to project.");
        }

        setDirty(false);
        updateTitle();
        Log.ui().log(Level.INFO, "Saved working table definition of \"" + workingTable.getName()
                + "\" to project.");

        // Reload any active editor
        TableEditor editor = getParent().getActiveTableEditor(realTable);
        if (editor != null) {
            editor.reload();
        }

        // Reload various menus across the editor
        getParent().updateWindowTitles();
        getParent().getProjectTreeTab().update();
        getParent().getProjectTreeTab().onItemOpened(realTable);
    }

    private JPanel createTablePanel() {
        JPanel panel = Inputs.createEntryPanel();

        panel.add(Layout.emptyBorder(0, 0, 5, 0,
                        Labels.boldText("Table")),
                Layout.gridBagTop(2));

        Inputs.createEntryRow(
                panel, 1,
                "Name", "The name of this table",
                Inputs.textField(workingTable.getName(), (newName) -> {
                    if (!workingTable.getName().equals(newName)) {
                        workingTable.setName(newName);
                        definitionUpdated();
                    }
                })
        );

        createSaveRow(panel, 2);

        return panel;
    }

    private JPanel createSeriesPanel(Axis axis) {
        Series series;
        if (axis != null) {
            series = workingTable.getSeries(axis);
        } else {
            series = workingTable.getData();
        }

        JPanel panel = Inputs.createEntryPanel();

        EnumSet<MemoryType> allowedMemoryTypes = axis != null ? EnumSet.of(MemoryType.CODE)
                : EnumSet.of(MemoryType.CODE, MemoryType.EEPROM);

        MemoryAddressField memoryAddressField = Inputs.memoryAddressField(
                getProject(),
                variant,
                series != null ? series.getAddress() : null,
                allowedMemoryTypes,
                (newAddress) -> {
            Series s = axis != null ? workingTable.getSeries(axis) : workingTable.getData();
            s.setAddress(newAddress);
            definitionUpdated();
        });

        JTextField nameField = Inputs.textField(series != null ? series.getName() : null, (newName) -> {
            Series s = axis != null ? workingTable.getSeries(axis) : workingTable.getData();
            if (s.getName() == null || !s.getName().equals(newName)) {
                s.setName(newName);
                definitionUpdated();
            }
        });

        JComboBox<Scale> scaleField = Inputs.scaleField(
                getProject(),
                series != null ? series.getScale() : null,
                "The data scale and format for this series",
                (newScale) -> {
                    Series s = axis != null ? workingTable.getSeries(axis) : workingTable.getData();

                    Scale oldScale = s.getScale();
                    s.setScale(newScale);

                    // Shortcut to set the name of a series
                    if (newScale.getName() != null && !newScale.getName().isBlank() &&
                            (nameField.getText() == null || nameField.getText().isBlank())) {
                        nameField.setText(newScale.getName());
                    } else if (oldScale != null && nameField.getText().equals(oldScale.getName())) {
                        nameField.setText(newScale.getName());
                    }

                    // Reinitialize so the parameter field can refresh
                    definitionUpdated();
                    reinitialize();
                }
        );

        boolean enabled;
        JSpinner memoryLengthField;
        JComboBox<TableLayoutType> layoutField;
        JComboBox<MemoryParameter> parameterField;
        
        if (axis != null) {
            memoryLengthField = Inputs.memoryLengthField(
                    series,
                    (newLength) -> {
                        Series currentSeries = workingTable.getSeries(axis);
                        if (currentSeries != null) {
                            currentSeries.setLength(newLength);
                            workingTable.updateLength();
                            definitionUpdated();
                        }
                    }
            );

            parameterField = Inputs.comboBox(
                    "The parameter associated with this data series",
                    getProject().getParameters((Scale) scaleField.getSelectedItem()),
                    series != null ? series.getParameter() : null,
                    true,
                    (value) -> {
                        Series currentSeries = workingTable.getSeries(axis);
                        if (currentSeries != null) {
                            currentSeries.setParameter(value);
                            definitionUpdated();
                        }
                    });

            JCheckBox checkBox = Inputs.checkbox(axis.name() + " axis",
                    workingTable.hasAxis(axis),
                    checked -> {
                        if (checked && !workingTable.hasAxis(axis)) {
                            // Try to automatically pick a scale if one isn't picked
                            Scale scale = (Scale) scaleField.getSelectedItem();
                            if (scale == null) {
                                scale = scaleField.getItemAt(0);
                            }

                            Series newSeries = Series.builder()
                                    .withName(nameField.getText())
                                    .withScale(scale)
                                    .withAddress(memoryAddressField.getDataAddress())
                                    .withLength((int) memoryLengthField.getValue())
                                    .build();

                            workingTable.setAxis(axis, newSeries);
                            scaleField.setSelectedItem(scale);
                        } else {
                            workingTable.removeAxis(axis);
                        }

                        workingTable.updateLength();

                        if (axis == Y) {
                            axisCheckboxes.get(X).setEnabled(!checked);
                            swapButton.setEnabled(checked);
                        } else if (axis == X) {
                            axisCheckboxes.get(Y).setEnabled(checked);
                            swapButton.setEnabled(workingTable.hasAxis(Y));
                        }

                        nameField.setEnabled(checked);
                        memoryAddressField.setEnabled(checked);
                        scaleField.setEnabled(checked);
                        memoryLengthField.setEnabled(checked);
                        parameterField.setEnabled(checked);

                        definitionUpdated();
                    });

            if (axis == X) {
                checkBox.setEnabled(!workingTable.hasAxis(Y));
            } else if (axis == Y) {
                checkBox.setEnabled(workingTable.hasAxis(X));
                swapButton.setEnabled(workingTable.hasAxis(Y));
            }

            checkBox.setFocusable(false);
            axisCheckboxes.put(axis, checkBox);

            if (axis == Y) {
                JPanel innerPanel = new JPanel(new BorderLayout());
                innerPanel.add(bold(checkBox), BorderLayout.WEST);
                innerPanel.add(swapButton, BorderLayout.EAST);
                panel.add(innerPanel, Layout.gridBagTop(2));
            } else {
                Layout.preferHeight(checkBox, swapButton);
                panel.add(Layout.emptyBorder(0, 0, 1, 0, bold(checkBox)), Layout.gridBagTop(2));
            }

            enabled = checkBox.isSelected();
            
            layoutField = null;
        } else {
            layoutField = Inputs.enumField("The memory layout of this table",
                    TableLayoutType.class, 
                    workingTable.getLayoutType(),
                    (v) -> {
                        workingTable.setLayoutType(v);
                        workingTable.setup(getProject());
                        definitionUpdated();
                    });

            parameterField = null;
            memoryLengthField = null;
            enabled = true;
            
            panel.add(Layout.emptyBorder(0, 0, 1, 0, Layout.preferHeight(Labels.boldText("Data series"), swapButton)),
                    Layout.gridBagTop(2));
        }

        nameField.setEnabled(enabled);
        memoryAddressField.setEnabled(enabled);
        scaleField.setEnabled(enabled);
        if (memoryLengthField != null) {
            memoryLengthField.setEnabled(enabled);
        }
        if (parameterField != null) {
            parameterField.setEnabled(enabled);
        }

        int row = 1;

        Inputs.createEntryRow(panel, row++,
                "Name", axis != null ? "The name of this axis" : "The name of this series",
                nameField);

        Inputs.createEntryRow(panel, row++,
                "Address",
                "The data address for this series",
                memoryAddressField);

        if (memoryLengthField != null) {
            Inputs.createEntryRow(panel, row++,
                    "Length",
                    "The length of this axis",
                    memoryLengthField);
        }

        Inputs.createEntryRow(panel, row++,
                "Format",
                axis != null ? "The format of the data in this axis" : "The format of the data in this series",
                scaleField);

        if (parameterField != null) {
            Inputs.createEntryRow(panel, row++,
                    "Parameter",
                    "The parameter associated with this axis",
                    parameterField);
        }

        if (layoutField != null) {
            Inputs.createEntryRow(panel, row++,
                    "Layout",
                    "The memory layout of this table",
                    layoutField);
        }

        return panel;
    }

    private void swapAxes() {
        Series x = workingTable.getSeries(X);
        Series y = workingTable.getSeries(Y);

        if (x == null || y == null) {
            return;
        }

        workingTable.setAxis(X, y);
        workingTable.setAxis(Y, x);
        setDirty(true);

        reinitialize();
    }

    private void updatePreview() {
        if (preview == null) {
            return;
        }

        preview.reload();
    }

    private void definitionUpdated() {
        setDirty(true);
        updateTitle();

        try {
            updatePreview();
        } catch (Exception ex) {
            Log.ui().log(Level.WARNING, "Problem updating table preview for table \"" +
                    getTable().getName() + "\"", ex);
        }
    }

    @Override
    protected void preInitComponent(JInternalFrame window) {
        window.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        window.addInternalFrameListener(this);
    }

    @Override
    protected void initComponent(JInternalFrame window) {
        updateTitle();

        if (rootPanel != null) {
            window.remove(rootPanel);
        }

        Color borderColor = Color.GRAY.darker();
        rootPanel = Layout.matteBorder(1, 0, 0, 0, borderColor, new JPanel(new GridBagLayout()));

        swapButton = Inputs.button(CarbonIcons.ARROWS_HORIZONTAL, null, "Swap axes", this::swapAxes);

        JPanel seriesPanel = Layout.matteBorder(0, 0, 1, 0, borderColor, new JPanel());
        seriesPanel.setLayout(new BoxLayout(seriesPanel, BoxLayout.X_AXIS));

        seriesPanel.add(createTablePanel());
        seriesPanel.add(Separators.vertical());
        seriesPanel.add(createTableDataPanel());
        seriesPanel.add(Separators.vertical());
        seriesPanel.add(createSeriesPanel(X));
        seriesPanel.add(Separators.vertical());
        seriesPanel.add(createSeriesPanel(Y));

        rootPanel.add(seriesPanel, Layout.gridBagConstraints(
            GridBagConstraints.NORTHWEST,
            GridBagConstraints.HORIZONTAL,
            0, 0,
            1, 0
        ));

        preview = new TableEditor(getParent(), workingTable, true);
        rootPanel.add(preview.getComponent().getContentPane(),
                Layout.gridBagConstraints(
                        GridBagConstraints.CENTER,
                        GridBagConstraints.BOTH,
                        0, 1,
                        1, 1
                ));

        window.add(rootPanel);
    }

    private Component createTableDataPanel() {
        return createSeriesPanel(null); // null implies table data series
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.CHART_CUSTOM, getTextColor());
    }

    @Override
    public void reload() {
        if (!dirty) {
            workingTable = realTable.copy();
        }

        reinitialize();
        updatePreview();
        updateTitle();
    }

    @Override
    public String getTitle() {
        return "Define Table - " + workingTable.getName() + (dirty ? "*" : "");
    }

    @Override
    public void internalFrameOpened(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameClosing(InternalFrameEvent e) {
        if (dirty) {
            focus();

            boolean isProjectTable = getProject().hasTable(realTable);

            String message = isProjectTable ?
                "You have unsaved changes to " + workingTable.getName() + " that will be lost. Save before closing?" :
                    "You haven't saved the new table " + workingTable.getName() + " yet. Save before closing?";

            int answer = JOptionPane.showConfirmDialog(getParent(),
                    message,
                    "Unsaved changes",
                    JOptionPane.YES_NO_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE
            );

            switch (answer) {
                case JOptionPane.YES_OPTION:
                    save();
                case JOptionPane.NO_OPTION:
                    getComponent().dispose();
                    break;
                case JOptionPane.CANCEL_OPTION:
                    return;
            }
        } else {
            getComponent().dispose();
        }
    }

    @Override
    public void internalFrameClosed(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameIconified(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameDeiconified(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameActivated(InternalFrameEvent e) {
        if (Settings.AUTO_SELECT_ITEM.get()) {
            getEditor().getProjectTreeTab().onItemOpened(getTable());
        }
    }

    @Override
    public void internalFrameDeactivated(InternalFrameEvent e) {

    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        if (model == Model.PARAMETER || model == Model.FORMAT) {
            reload();
        }
    }
}
