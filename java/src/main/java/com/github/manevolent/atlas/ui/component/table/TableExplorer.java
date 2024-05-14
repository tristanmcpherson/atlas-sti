package com.github.manevolent.atlas.ui.component.table;

import com.github.manevolent.atlas.logic.TableStructure;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Series;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.ZeroDividerSplitPane;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.util.Errors;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;

import javax.swing.event.ListSelectionEvent;
import javax.swing.event.ListSelectionListener;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableModel;

import java.awt.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static com.github.manevolent.atlas.model.Axis.X;
import static com.github.manevolent.atlas.model.Axis.Y;
import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;

public class TableExplorer extends Window implements ListSelectionListener {
    private final Calibration calibration;
    private final List<Table> tables = new ArrayList<>();

    private JPanel rootPanel;
    private JPanel contentPanel;
    private JTable listComponent;

    private int selectedIndex = -1;

    public TableExplorer(Editor editor, Calibration calibration, List<Table> tables) {
        super(editor);

        this.calibration = calibration;
        this.tables.addAll(tables);
    }

    private Object[] getColumns() {
        return new String[] { "Name", "X", "Y", "Status" };
    }

    private TableModel generateTableModel() throws IOException {
        Object[] columns = getColumns();
        Object[][] data = new String[tables.size()][columns.length];

        for (int i = 0; i < tables.size(); i ++) {
            Table table = tables.get(i);
            data[i][0] = table.getName();

            Series x = table.getSeries(X);
            if (x != null) {
                data[i][1] = x.getLength() + " (" + x.getAddress().toString(calibration.getVariant()) + ")";
            }

            Series y = table.getSeries(Y);
            if (y != null) {
                data[i][2] = y.getLength() + " (" + y.getAddress().toString(calibration.getVariant())  + ")";
            }
        }

        return new DefaultTableModel(data, columns);
    }


    @Override
    protected void initComponent(JInternalFrame frame) {
        listComponent = new JTable() {
            @Override
            public boolean isCellEditable(int row, int cols)
            {
                return false;
            }
        };

        listComponent.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        listComponent.setBorder(BorderFactory.createEmptyBorder());
        listComponent.getTableHeader().setReorderingAllowed(false);
        listComponent.getTableHeader().setResizingAllowed(false);
        listComponent.setColumnSelectionAllowed(false);
        listComponent.setRowSelectionAllowed(true);
        listComponent.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        listComponent.getSelectionModel().addListSelectionListener(this);

        //listComponent.setComponentPopupMenu(new TableEditorPopupMenu(this).getComponent());

        try {
            listComponent.setModel(generateTableModel());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        JScrollPane scrollPaneLeft = new JScrollPane(listComponent,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPaneLeft.setBorder(BorderFactory.createEmptyBorder());

        contentPanel = new JPanel(new BorderLayout());
        JScrollPane scrollPaneRight = new JScrollPane(contentPanel,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPaneRight.setBorder(BorderFactory.createEmptyBorder());

        JSplitPane splitPane = new ZeroDividerSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                scrollPaneLeft, scrollPaneRight);

        if (rootPanel == null) {
            rootPanel = new JPanel(new BorderLayout());
        } else {
            rootPanel.removeAll();
        }

        rootPanel.add(splitPane, BorderLayout.CENTER);

        frame.add(rootPanel);
    }

    @Override
    protected void postInitComponent(JInternalFrame component) {
        super.postInitComponent(component);

        setSelectedIndex(0);
    }

    @Override
    public String getTitle() {
        return "Table Explorer (" + calibration.getName() + ")";
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.SEARCH, getTextColor());
    }

    @Override
    public void reload() {
        // Do nothing
    }

    @Override
    public void valueChanged(ListSelectionEvent e) {
        if (e.getValueIsAdjusting()) {
            return;
        }

        setSelectedIndex(listComponent.getSelectedRow());
    }

    private void setSelectedIndex(int index) {
        if (this.selectedIndex != index) {
            this.selectedIndex = index;

            if (listComponent.getSelectedRow() != index) {
                listComponent.setRowSelectionInterval(index, index);
                listComponent.scrollRectToVisible(listComponent.getCellRect(index, 0, true));
            }

            getEditor().withWaitCursor(() -> {
                Table table = tables.get(this.selectedIndex);

                TableDefinitionEditor definitionEditor;
                try {
                    definitionEditor = new TableDefinitionEditor(getEditor(), table, calibration.getVariant(), true);
                } catch (Exception ex) {
                    Errors.show(getParent(), "Open Table Failed", "Failed to open table!", ex);
                    return;
                }

                SwingUtilities.invokeLater(() -> {
                    contentPanel.removeAll();
                    contentPanel.add(definitionEditor.getComponent().getContentPane(), BorderLayout.CENTER);
                });
            });
        }
    }
}
