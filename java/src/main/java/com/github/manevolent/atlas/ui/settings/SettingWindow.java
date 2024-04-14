package com.github.manevolent.atlas.ui.settings;

import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.util.Inputs;
import com.github.manevolent.atlas.ui.util.Layout;

import javax.swing.*;
import java.awt.*;

public abstract class SettingWindow<T> extends Window {
    private final T real, workingCopy;

    private JButton apply;

    protected SettingWindow(Editor editor, T object) {
        super(editor);

        this.real = object;
        this.workingCopy = createWorkingCopy(object);
    }

    public T getItem() {
        return real;
    }

    public T getWorkingCopy() {
        return workingCopy;
    }

    protected abstract T createWorkingCopy(T object);

    protected abstract SettingPage getSettingPage();

    private JComponent initSettings() {
        return getSettingPage().getContent();
    }

    private JComponent initFooter() {
        JPanel footer = new JPanel(new GridLayout(1, 2));

        JPanel buttonRow = new JPanel(new FlowLayout(FlowLayout.RIGHT));

        Layout.emptyBorder(5, 5, 5, 5, footer);

        JButton ok;
        buttonRow.add(Inputs.nofocus(Inputs.button("Cancel", this::cancel)));
        buttonRow.add(apply = Inputs.nofocus(Inputs.button("Apply", this::apply)));

        getComponent().getRootPane().setDefaultButton(apply);

        footer.add(buttonRow);

        return footer;
    }

    private void apply() {

    }

    private void cancel() {
        getComponent().doDefaultCloseAction();
    }

    private void ok() {

    }

    @Override
    protected void initComponent(JInternalFrame frame) {
        JPanel contentPanel = new JPanel(new BorderLayout());

        contentPanel.add(initSettings(), BorderLayout.CENTER);
        contentPanel.add(initFooter(), BorderLayout.SOUTH);

        frame.setContentPane(contentPanel);
    }

    @Override
    public void reload() {

    }

}
