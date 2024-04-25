package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.node.*;
import com.github.manevolent.atlas.ui.Editor;

import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.behavior.ModelChangeListener;
import com.github.manevolent.atlas.ui.component.Window;

import com.github.manevolent.atlas.ui.component.toolbar.GraphToolbar;
import com.github.manevolent.atlas.ui.util.Icons;

import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.event.*;

import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;
import static java.awt.event.KeyEvent.*;
import static javax.swing.JOptionPane.QUESTION_MESSAGE;

public class GraphWindow extends Window implements ModelChangeListener, InternalFrameListener, ChangeListener {
    private JMenuBar menubar;
    private GraphToolbar toolBar;

    private final Map<GraphModule, GraphPage> pages = new LinkedHashMap<>();
    private JTabbedPane tabbedPane;
    private GraphPage activePage;

    public GraphWindow(Editor editor) {
        super(editor);
    }

    private JMenuBar initMenu() {
        JMenuBar menuBar = new JMenuBar();

        return menuBar;
    }

    @Override
    public String getTitle() {
        if (activePage != null) {
            return "Node Graph - " + activePage.getModule().getName();
        } else {
            return "Node Graph";
        }
    }


    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.DATA_VIS_3, getTextColor());
    }

    public void deleteModule() {
        GraphPage page = activePage;
        if (page == null || page.getModule() == null) {
            return;
        }

        if (JOptionPane.showConfirmDialog(getEditor(),
                "Are you sure you want to delete " + page.getModule().getName() + "?",
                "Delete Module",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }

        getProject().removeGraphModule(page.getModule());
        GraphPage removed = pages.remove(page.getModule());
        tabbedPane.remove(removed);

        getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }

    public void newModule() {
        String newModuleName = (String) JOptionPane.showInputDialog(getParent(),
                "Specify a name", "New Module",
                QUESTION_MESSAGE, null, null, "New Module");

        if (newModuleName == null || newModuleName.isBlank()) {
            return;
        }

        GraphModule module = new GraphModule();
        module.setName(newModuleName);
        getProject().addGraphModule(module);
        addModule(module);

        getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }

    private void addModule(GraphModule module) {
        GraphPage page = pages.computeIfAbsent(module, (m) -> new GraphPage(this, m));
        tabbedPane.addTab(page.getModule().getName(), Icons.get(CarbonIcons.BOX), page);
        tabbedPane.setSelectedComponent(page);
    }

    public void renameModule() {
        GraphPage page = activePage;
        if (page == null || page.getModule() == null) {
            return;
        }

        String newModuleName = (String) JOptionPane.showInputDialog(getParent(),
                "Specify a name", "Rename Module",
                QUESTION_MESSAGE, null, null, page.getModule().getName());

        if (newModuleName == null || newModuleName.isBlank()) {
            return;
        }

        page.setName(newModuleName);
        tabbedPane.setTitleAt(tabbedPane.indexOfComponent(page), newModuleName);

        getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }

    @Override
    protected void preInitComponent(JInternalFrame window) {
        window.addInternalFrameListener(this);
        window.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                GraphPage activePage = GraphWindow.this.activePage;
                if (activePage == null) {
                    return;
                }

                if (e.getKeyCode() == VK_T) {
                    activePage.newTableNode();
                } else if (e.getKeyCode() == VK_P) {
                    activePage.newParameterNode();
                } else if (e.getKeyCode() == VK_D) {
                    activePage.newDocumentationNode();
                }
            }
        });
    }

    @Override
    protected void initComponent(JInternalFrame window) {
        window.setLayout(new BorderLayout());
        window.add((toolBar = new GraphToolbar(this)).getComponent(), BorderLayout.NORTH);
        window.setJMenuBar(menubar = initMenu());

        tabbedPane = new JTabbedPane();
        tabbedPane.putClientProperty("JTabbedPane.tabClosable", false);
        tabbedPane.putClientProperty("JTabbedPane.tabIconPlacement", SwingConstants.LEADING);

        window.add(tabbedPane, BorderLayout.CENTER);

        for (GraphModule module : getProject().getGraphModules()) {
            addModule(module);
        }

        if (tabbedPane.getSelectedComponent() != null) {
            setActivePage((GraphPage) tabbedPane.getSelectedComponent());
        }

        tabbedPane.addChangeListener(this);
    }

    private void setActivePage(GraphPage page) {
        if (this.activePage != page) {
            this.activePage = page;

            if (tabbedPane.getSelectedComponent() != page) {
                tabbedPane.setSelectedComponent(page);
            }

            updateTitle();
            toolBar.update();
        }
    }

    public GraphPage getActivePage() {
        return activePage;
    }

    @Override
    public void reload() {
        updateTitle();
    }

    @Override
    public void stateChanged(ChangeEvent e) {
        setActivePage((GraphPage) tabbedPane.getSelectedComponent());
    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        pages.values().forEach(module -> module.onModelChanged(model, changeType));
        toolBar.update();
    }

    @Override
    public void internalFrameOpened(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameClosing(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameClosed(InternalFrameEvent e) {
        pages.values().forEach(GraphPage::close);
    }

    @Override
    public void internalFrameIconified(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameDeiconified(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameActivated(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameDeactivated(InternalFrameEvent e) {

    }
}
