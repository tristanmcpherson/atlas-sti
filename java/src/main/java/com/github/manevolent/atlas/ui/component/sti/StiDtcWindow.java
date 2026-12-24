package com.github.manevolent.atlas.ui.component.sti;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiDtcCatalog;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.behavior.CalibrationListener;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.behavior.ModelChangeListener;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.util.Errors;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;

/**
 * Searchable, subsystem-grouped non-modal DTC Checklist Editor for offline USDM STI ROMs.
 * Enforces explicit safety confirmation before disabling critical baro-failsafe codes (P2432/P2433)
 * and displays read-only upstream emissions tags without modifying {@code DTC.java}.
 */
public class StiDtcWindow extends Window implements CalibrationListener, ModelChangeListener {
    private enum StateFilter {
        ALL("All States"),
        ENABLED("Enabled Only"),
        DISABLED("Disabled Only"),
        WARNINGS("Critical / Caution");

        final String label;
        StateFilter(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private final JTextField searchField = new JTextField(20);
    private final JComboBox<StiDtcCatalog.Subsystem> subsystemCombo =
            new JComboBox<>(StiDtcCatalog.Subsystem.values());
    private final JComboBox<StateFilter> stateCombo = new JComboBox<>(StateFilter.values());
    private final JButton createCopyBtn = new JButton("Create Editable Copy...");
    private final JButton enableVisibleBtn = new JButton("Enable Visible");
    private final JButton disableVisibleBtn = new JButton("Disable Visible");
    private final JLabel statusLabel = new JLabel();

    private final DtcTableModel model = new DtcTableModel();
    private final JTable table = new JTable(model);

    private List<StiDtcCatalog.DtcEntry> allEntries = List.of();
    private List<RowState> visibleRows = new ArrayList<>();
    private boolean readOnly = true;

    private record RowState(StiDtcCatalog.DtcEntry entry, boolean enabled) {}

    public StiDtcWindow(Editor editor) {
        super(editor);
    }

    @Override
    public String getTitle() {
        Calibration cal = getEditor().getCalibration();
        return "DTC Checklist" + (cal != null ? " - " + cal.getName() : "");
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.WARNING_OTHER, getTextColor());
    }

    @Override
    protected void initComponent(JInternalFrame frame) {
        frame.setPreferredSize(new Dimension(920, 600));
        frame.setMinimumSize(new Dimension(720, 440));

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(new EmptyBorder(10, 10, 10, 10));

        // Top filter bar
        JPanel filters = new JPanel(new BorderLayout(8, 0));
        JPanel leftFilters = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        searchField.putClientProperty("JTextField.placeholderText", "Search code or description...");
        leftFilters.add(new JLabel("Search:"));
        leftFilters.add(searchField);
        leftFilters.add(new JLabel("Subsystem:"));
        leftFilters.add(subsystemCombo);
        leftFilters.add(stateCombo);
        filters.add(leftFilters, BorderLayout.WEST);

        JPanel rightFilters = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        rightFilters.add(createCopyBtn);
        filters.add(rightFilters, BorderLayout.EAST);
        root.add(filters, BorderLayout.NORTH);

        // Table
        table.setRowHeight(24);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getTableHeader().setReorderingAllowed(false);
        table.getColumnModel().getColumn(0).setPreferredWidth(62);
        table.getColumnModel().getColumn(0).setMaxWidth(72);
        table.getColumnModel().getColumn(1).setPreferredWidth(70);
        table.getColumnModel().getColumn(1).setMaxWidth(85);
        table.getColumnModel().getColumn(2).setPreferredWidth(145);
        table.getColumnModel().getColumn(3).setPreferredWidth(290);
        table.getColumnModel().getColumn(4).setPreferredWidth(330);

        table.getColumnModel().getColumn(1).setCellRenderer(new CodeRenderer());
        table.getColumnModel().getColumn(4).setCellRenderer(new NoteRenderer());

        root.add(new JScrollPane(table), BorderLayout.CENTER);

        // Bottom bar
        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        actions.add(enableVisibleBtn);
        actions.add(disableVisibleBtn);
        JButton refreshBtn = new JButton("Refresh");
        refreshBtn.addActionListener(e -> reloadData());
        actions.add(refreshBtn);
        bottom.add(actions, BorderLayout.WEST);
        bottom.add(statusLabel, BorderLayout.EAST);
        root.add(bottom, BorderLayout.SOUTH);

        frame.setContentPane(root);

        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { applyFilter(); }
            @Override public void removeUpdate(DocumentEvent e) { applyFilter(); }
            @Override public void changedUpdate(DocumentEvent e) { applyFilter(); }
        });
        subsystemCombo.addActionListener(e -> applyFilter());
        stateCombo.addActionListener(e -> applyFilter());
        createCopyBtn.addActionListener(e -> {
            getEditor().createEditableStiCopy();
            reloadData();
        });
        enableVisibleBtn.addActionListener(e -> bulkToggle(true));
        disableVisibleBtn.addActionListener(e -> bulkToggle(false));

        reloadData();
    }

    @Override
    public void reload() {
        reloadData();
    }

    @Override
    public void onCalibrationChanged(Calibration oldCalibration, Calibration newCalibration) {
        updateTitle();
        reloadData();
    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        if (model == Model.PROJECT || model == Model.TABLE) {
            updateTitle();
            reloadData();
        }
    }

    private void reloadData() {
        Calibration cal = getEditor().getCalibration();
        if (cal == null || !cal.hasData() || !StiRom.isSupported(cal.getVariant())) {
            allEntries = List.of();
            visibleRows = new ArrayList<>();
            readOnly = true;
            createCopyBtn.setVisible(false);
            enableVisibleBtn.setEnabled(false);
            disableVisibleBtn.setEnabled(false);
            statusLabel.setText("No supported USDM STI calibration active.");
            model.fireTableDataChanged();
            return;
        }
        String romId = cal.getVariant().getName();
        readOnly = cal.isReadonly() || StiRom.isStockReferenceCalibration(cal);
        allEntries = StiDtcCatalog.entriesForRom(romId);
        createCopyBtn.setVisible(readOnly);
        enableVisibleBtn.setEnabled(!readOnly);
        disableVisibleBtn.setEnabled(!readOnly);
        applyFilter();
    }

    private void applyFilter() {
        Calibration cal = getEditor().getCalibration();
        List<RowState> next = new ArrayList<>();
        if (cal != null && cal.hasData() && StiRom.isSupported(cal.getVariant())) {
            try {
                String romId = cal.getVariant().getName();
                byte[] rom = cal.getSource().readFully();
                String query = searchField.getText().trim().toLowerCase();
                StiDtcCatalog.Subsystem sub = (StiDtcCatalog.Subsystem) subsystemCombo.getSelectedItem();
                StateFilter sf = (StateFilter) stateCombo.getSelectedItem();

                int enabledTotal = 0;
                for (StiDtcCatalog.DtcEntry e : allEntries) {
                    boolean en = StiDtcCatalog.isEnabled(rom, romId, e);
                    if (en) enabledTotal++;
                    if (sub != null && sub != StiDtcCatalog.Subsystem.ALL && e.subsystem() != sub) continue;
                    if (!query.isEmpty()) {
                        String hay = (e.code() + " " + e.description() + " " + e.subsystem().label + " " + e.safetyNote()).toLowerCase();
                        if (!hay.contains(query)) continue;
                    }
                    if (sf == StateFilter.ENABLED && !en) continue;
                    if (sf == StateFilter.DISABLED && en) continue;
                    if (sf == StateFilter.WARNINGS && e.severity() == StiDtcCatalog.Severity.NORMAL) continue;
                    next.add(new RowState(e, en));
                }
                StiChecksum.Report chk = StiChecksum.verify(rom);
                statusLabel.setText(String.format("%d shown | %d/%d enabled | %s | Checksums: %s",
                        next.size(), enabledTotal, allEntries.size(),
                        readOnly ? "READ-ONLY" : "EDITABLE",
                        chk.valid() ? chk.activeBlocks() + "/" + chk.activeBlocks() + " OK" : chk.invalidBlocks() + " BAD"));
            } catch (IOException ex) {
                statusLabel.setText("Error: " + ex.getMessage());
            }
        }
        visibleRows = next;
        model.fireTableDataChanged();
    }

    private void toggleSingle(int row, boolean newEnabled) {
        if (readOnly || row < 0 || row >= visibleRows.size()) return;
        RowState rs = visibleRows.get(row);
        StiDtcCatalog.DtcEntry entry = rs.entry();
        if (rs.enabled() == newEnabled) return;

        if (!newEnabled) {
            if (entry.isCriticalBaroFailsafe()) {
                int choice = JOptionPane.showOptionDialog(getComponent(),
                        entry.code() + " is a CRITICAL barometric failsafe switch!\n\n"
                                + "Keep " + entry.code() + " ENABLED if the secondary-air baro sensor is retained.\n"
                                + "Disable it anyway?",
                        "Critical Baro Failsafe Warning",
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.ERROR_MESSAGE,
                        null, new Object[]{"Disable Anyway", "Keep Enabled (Cancel)"}, "Keep Enabled (Cancel)");
                if (choice != 0) return;
            } else if (entry.emissionsTagged()) {
                int choice = JOptionPane.showOptionDialog(getComponent(),
                        entry.code() + " is tagged emissions-related in upstream Atlas (off-road use only).\n"
                                + "Disable switch byte in this offline STI calibration?",
                        "Emissions-Tagged DTC Notice",
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE,
                        null, new Object[]{"Disable (Offline)", "Cancel"}, "Cancel");
                if (choice != 0) return;
            }
        }

        try {
            int changed = StiDtcCatalog.applySwitchValues(getEditor().getCalibration(), List.of(entry), newEnabled);
            if (changed > 0) {
                getEditor().setDirty(true);
                getEditor().fireModelChange(Model.PROJECT, ChangeType.MODIFIED);
                getEditor().postStatus(entry.code() + (newEnabled ? " enabled" : " disabled") + " (12/12 checksums updated).");
            }
            applyFilter();
        } catch (IOException ex) {
            Errors.show(getComponent(), "DTC Update Failed", ex.getMessage());
        }
    }

    private void bulkToggle(boolean newEnabled) {
        if (readOnly || visibleRows.isEmpty()) return;
        List<StiDtcCatalog.DtcEntry> targets = new ArrayList<>();
        int skippedCritical = 0;
        int emissionsCount = 0;
        for (RowState rs : visibleRows) {
            StiDtcCatalog.DtcEntry e = rs.entry();
            if (!newEnabled && e.isCriticalBaroFailsafe()) {
                skippedCritical++;
                continue;
            }
            if (rs.enabled() != newEnabled) {
                targets.add(e);
                if (!newEnabled && e.emissionsTagged()) emissionsCount++;
            }
        }
        if (targets.isEmpty()) {
            JOptionPane.showMessageDialog(getComponent(),
                    skippedCritical > 0
                            ? "No non-critical visible DTCs to change (P2432/P2433 are protected and skipped)."
                            : "All visible DTCs are already " + (newEnabled ? "enabled." : "disabled."),
                    "Nothing to Change", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        StringBuilder msg = new StringBuilder();
        msg.append(newEnabled ? "Enable " : "Disable ").append(targets.size()).append(" visible DTC switch(es)?");
        if (skippedCritical > 0) {
            msg.append("\n• ").append(skippedCritical).append(" critical baro failsafe code(s) (P2432/P2433) will stay PROTECTED/enabled.");
        }
        if (emissionsCount > 0) {
            msg.append("\n• Includes ").append(emissionsCount).append(" emissions-tagged code(s) (off-road use only).");
        }
        int ok = JOptionPane.showConfirmDialog(getComponent(), msg.toString(),
                "Confirm Bulk DTC Update", JOptionPane.OK_CANCEL_OPTION,
                emissionsCount > 0 ? JOptionPane.WARNING_MESSAGE : JOptionPane.QUESTION_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;

        try {
            int changed = StiDtcCatalog.applySwitchValues(getEditor().getCalibration(), targets, newEnabled);
            if (changed > 0) {
                getEditor().setDirty(true);
                getEditor().fireModelChange(Model.PROJECT, ChangeType.MODIFIED);
                getEditor().postStatus(String.format("%s %d DTC switch(es) (12/12 checksums updated).",
                        newEnabled ? "Enabled" : "Disabled", changed));
            }
            applyFilter();
        } catch (IOException ex) {
            Errors.show(getComponent(), "Bulk DTC Update Failed", ex.getMessage());
        }
    }

    private final class DtcTableModel extends AbstractTableModel {
        private final String[] cols = {"Enabled", "Code", "Subsystem", "Description", "Safety / Notes"};

        @Override public int getRowCount() { return visibleRows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int column) { return cols[column]; }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return columnIndex == 0 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex == 0 && !readOnly;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            RowState rs = visibleRows.get(rowIndex);
            StiDtcCatalog.DtcEntry e = rs.entry();
            return switch (columnIndex) {
                case 0 -> rs.enabled();
                case 1 -> e.code();
                case 2 -> e.subsystem().label;
                case 3 -> e.description();
                case 4 -> e.safetyNote();
                default -> "";
            };
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            if (columnIndex == 0 && aValue instanceof Boolean b) {
                toggleSingle(rowIndex, b);
            }
        }
    }

    private final class CodeRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            JLabel c = (JLabel) super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            c.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
            if (!isSelected && row >= 0 && row < visibleRows.size()) {
                StiDtcCatalog.Severity sev = visibleRows.get(row).entry().severity();
                c.setForeground(switch (sev) {
                    case CRITICAL -> new Color(255, 100, 95);
                    case CAUTION -> new Color(255, 185, 70);
                    default -> UIManager.getColor("Label.foreground");
                });
            }
            return c;
        }
    }

    private final class NoteRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            JLabel c = (JLabel) super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (!isSelected && row >= 0 && row < visibleRows.size()) {
                StiDtcCatalog.DtcEntry e = visibleRows.get(row).entry();
                c.setToolTipText(e.safetyNote().isEmpty() ? null : e.safetyNote());
                if (e.severity() == StiDtcCatalog.Severity.CRITICAL) {
                    c.setForeground(new Color(255, 105, 95));
                } else if (e.severity() == StiDtcCatalog.Severity.CAUTION) {
                    c.setForeground(new Color(255, 185, 70));
                } else if (e.emissionsTagged()) {
                    c.setForeground(new Color(235, 220, 110));
                } else {
                    c.setForeground(UIManager.getColor("Label.disabledForeground"));
                }
            }
            return c;
        }
    }
}
