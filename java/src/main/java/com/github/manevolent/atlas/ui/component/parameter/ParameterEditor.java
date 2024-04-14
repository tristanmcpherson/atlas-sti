package com.github.manevolent.atlas.ui.component.parameter;

import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.ui.Editor;

import com.github.manevolent.atlas.ui.settings.DefaultSettingPage;
import com.github.manevolent.atlas.ui.settings.SettingPage;
import com.github.manevolent.atlas.ui.settings.SettingWindow;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;

public class ParameterEditor extends SettingWindow<MemoryParameter> {
    private SettingPage settingPage;

    public ParameterEditor(Editor editor, MemoryParameter parameter) {
        super(editor, parameter);
    }

    public MemoryParameter getParameter() {
        return getItem();
    }

    @Override
    public String getTitle() {
        return getItem().getName();
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.SUMMARY_KPI);
    }

    @Override
    public void reload() {

    }

    @Override
    protected MemoryParameter createWorkingCopy(MemoryParameter object) {
        return object.copy();
    }

    @Override
    protected SettingPage getSettingPage() {
        return new DefaultSettingPage(getEditor(), CarbonIcons.SETTINGS, "Parameter Settings");
    }
}
