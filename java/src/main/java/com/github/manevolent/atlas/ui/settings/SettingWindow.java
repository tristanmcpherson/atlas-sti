package com.github.manevolent.atlas.ui.settings;

import com.github.manevolent.atlas.model.Variant;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.settings.field.FieldChangeListener;
import com.github.manevolent.atlas.ui.settings.field.SettingField;
import com.github.manevolent.atlas.ui.util.Icons;
import com.github.manevolent.atlas.ui.util.Inputs;
import com.github.manevolent.atlas.ui.util.Layout;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.event.InternalFrameEvent;
import javax.swing.event.InternalFrameListener;
import java.awt.*;

import static javax.swing.JOptionPane.WARNING_MESSAGE;

public abstract class SettingWindow<T extends SettingObject> extends Window
        implements InternalFrameListener, FieldChangeListener {
    private final Ikon icon;
    private final String title;

    private final T real;
    private final T workingCopy;

    private JButton apply;

    private SettingPage settingPage;
    private Variant variant;

    protected SettingWindow(Editor editor, Variant variant, T object, Ikon icon, String title) {
        super(editor);

        this.variant = variant;
        this.icon = icon;
        this.title = title;

        this.real = object;
        this.workingCopy = createWorkingCopy(object);
    }

    @Override
    public String getTitle() {
        return title + (getSettingPage().isDirty() ? "*" : "");
    }

    @Override
    public Icon getIcon() {
        return Icons.get(icon);
    }

    public T getItem() {
        return real;
    }

    public T getWorkingCopy() {
        return workingCopy;
    }

    @Override
    protected void preInitComponent(JInternalFrame frame) {
        super.preInitComponent(frame);

        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addInternalFrameListener(this);
    }

    /**
     * Creates a working copy for the supplied object.
     * @param object object to create a working copy for.
     * @return working copy instance.
     */
    protected T createWorkingCopy(T object) {
        return object.createWorkingCopy();
    }

    /**
     * Creates a new setting page for the window's content area.
     * @return new setting page instance.
     */
    protected SettingPage createSettingPage() {
        return new DefaultSettingPage(getParent(), CarbonIcons.SETTINGS, "Settings",
                getWorkingCopy().createFields(getProject(), getVariant()));
    }

    private Variant getVariant() {
        return variant;
    }

    /**
     * Get the setting page associated with this window, or creates one if one does not exist.
     * @return setting page instance.
     */
    public SettingPage getSettingPage() {
        if (settingPage == null) {
            settingPage = createSettingPage();
            settingPage.addChangeListener(this);
        }

        return settingPage;
    }

    private JComponent initSettings() {
        return getSettingPage().getContent();
    }

    private JComponent initFooter() {
        JPanel footer = new JPanel(new GridLayout(1, 2));

        JPanel buttonRow = new JPanel(new FlowLayout(FlowLayout.RIGHT));

        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Color.GRAY.darker()),
                BorderFactory.createEmptyBorder(5, 5, 5, 5)
        ));

        JButton ok;
        buttonRow.add(Inputs.nofocus(Inputs.button("Close", this::cancel)));
        buttonRow.add(apply = Inputs.nofocus(Inputs.button("Save", this::apply)));
        apply.setEnabled(getSettingPage().isDirty());

        getComponent().getRootPane().setDefaultButton(apply);

        footer.add(buttonRow);

        return footer;
    }

    protected void onApplied() {
        updateTitle();
        getEditor().setDirty(true);
        apply.setEnabled(settingPage.isDirty());
    }

    private void apply() {
        getSettingPage().apply();
        real.applyWorkingCopy(workingCopy);
        onApplied();
    }

    private void cancel() {
        if (getSettingPage().isDirty()) {
            String message = "You have unsaved changes to your settings " +
                    "that will be lost. Save changes before closing?";

            focus();

            int answer = JOptionPane.showConfirmDialog(getParent(),
                    message,
                    "Unsaved changes",
                    JOptionPane.YES_NO_CANCEL_OPTION,
                    WARNING_MESSAGE
            );

            switch (answer) {
                case JOptionPane.CANCEL_OPTION:
                    return;
                case JOptionPane.YES_OPTION:
                    apply();
                case JOptionPane.NO_OPTION:
                    break;
            }
        }

        dispose();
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

    @Override
    public void onFieldChanged(SettingField field) {
        apply.setEnabled(getSettingPage().isDirty());
    }

    @Override
    public void internalFrameActivated(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameClosed(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameClosing(InternalFrameEvent e) {
        cancel();
    }

    @Override
    public void internalFrameDeactivated(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameDeiconified(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameIconified(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameOpened(InternalFrameEvent e) {

    }
}
