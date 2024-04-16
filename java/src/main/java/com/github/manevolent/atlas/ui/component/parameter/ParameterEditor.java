package com.github.manevolent.atlas.ui.component.parameter;

import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.ui.Editor;

import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.settings.DefaultSettingPage;
import com.github.manevolent.atlas.ui.settings.SettingPage;
import com.github.manevolent.atlas.ui.settings.SettingWindow;
import com.github.manevolent.atlas.ui.settings.field.SettingField;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.event.InternalFrameEvent;

public class ParameterEditor extends SettingWindow<MemoryParameter> {
    private SettingPage settingPage;

    public ParameterEditor(Editor editor, MemoryParameter parameter) {
        super(editor, parameter, CarbonIcons.SUMMARY_KPI, parameter.getName());
    }

    public MemoryParameter getParameter() {
        return getItem();
    }

    @Override
    protected void onApplied() {
        super.onApplied();

        MemoryParameter parameter = getParameter();
        Project project = getProject();
        if (!project.hasParameter(parameter)) {
            project.addParameter(parameter);
            getEditor().fireModelChange(Model.PARAMETER, ChangeType.ADDED);
        } else {
            getEditor().fireModelChange(Model.PARAMETER, ChangeType.MODIFIED);
        }
    }

    @Override
    public void internalFrameActivated(InternalFrameEvent e) {
        super.internalFrameActivated(e);
        getEditor().getProjectTreeTab().onItemOpened(getItem());
    }
}
