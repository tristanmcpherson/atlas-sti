package com.github.manevolent.atlas.ui.component.format;

import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.Scale;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.settings.SettingPage;
import com.github.manevolent.atlas.ui.settings.SettingWindow;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.event.InternalFrameEvent;

public class FormatEditor extends SettingWindow<Scale> {
    private SettingPage settingPage;

    public FormatEditor(Editor editor, Scale parameter) {
        super(editor, parameter, CarbonIcons.SUMMARY_KPI, parameter.getName());
    }

    public Scale getFormat() {
        return getItem();
    }

    @Override
    protected void onApplied() {
        super.onApplied();

        Scale scale = getFormat();
        Project project = getProject();
        if (!project.hasScale(scale)) {
            project.addScale(scale);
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
