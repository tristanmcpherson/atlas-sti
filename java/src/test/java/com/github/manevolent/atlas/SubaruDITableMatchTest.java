package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.*;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.model.storage.ProjectStorage;
import com.github.manevolent.atlas.model.storage.ProjectStorageType;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;
import com.github.manevolent.atlas.util.GhidraHelper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class SubaruDITableMatchTest {
    private final String projectFile;
    private final String calibrationName_source;
    private final String calibrationName_target;

    private OS a_os;
    private OS b_os;

    private List<TableExecution> a_executions;

    protected SubaruDITableMatchTest(String projectFile, String calibrationName_source, String calibrationName_target) {
        this.projectFile = projectFile;
        this.calibrationName_source = calibrationName_source;
        this.calibrationName_target = calibrationName_target;
    }

    @BeforeAll
    public void initializeGhidra() throws IOException {
        GhidraHelper.initializeGhidra();
    }

    @BeforeAll
    public void loadModel() throws IOException {
        a_os = loadSourceOS();
        b_os = loadTargetOS();

        a_executions = a_os.getExecutions(ProgressListener.DUMMY);
    }

    public Project loadProject() throws IOException {
        ProjectStorage storage = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
        return storage.load(new File(projectFile));
    }

    public Calibration loadSourceCalibration() throws IOException {
        return loadProject().getCalibrations().stream()
                .filter(c -> c.getName().equals(calibrationName_source))
                .findFirst().orElseThrow(() -> new AssertionError(calibrationName_source));
    }

    public OS loadSourceOS() throws IOException {
        return loadSourceCalibration().getOS();
    }

    public Calibration loadTargetCalibration() throws IOException {
        return loadProject().getCalibrations().stream()
                .filter(c -> c.getName().equals(calibrationName_target))
                .findFirst().orElseThrow(() -> new AssertionError(calibrationName_target));
    }

    public OS loadTargetOS() throws IOException {
        return loadTargetCalibration().getOS();
    }

    public TableExecution matchTable(long targetExecution) throws IOException {
        TableExecution b_exec = b_os.inspectCode(targetExecution);

        Table b_table = b_exec.createTable(b_os.getCalibration());
        TablePlan b_plan = b_exec.getFunction().inspect();
        TableStructure b_structure = b_plan.getStructure(b_exec);
        Map<TableExecution, Float> scores_type_1 = new LinkedHashMap<>();
        Map<TableExecution, Float> scores_type_2 = new LinkedHashMap<>();
        TableComparer comparer = a_os.createComparer();
        for (TableExecution execution : a_executions) {
            if (execution.getFunction().getDimensions() != b_exec.getFunction().getDimensions()) {
                continue;
            }

            float score_type_1 = comparer.compareTo(execution, b_exec);
            if (score_type_1 > 0.75f) {
                scores_type_1.put(execution, score_type_1);
                continue;
            }

            TablePlan a_plan;

            try {
                a_plan = execution.getFunction().inspect();
            } catch (Exception ex) {
                continue;
            }

            TableStructure a_structure = a_plan.getStructure(execution);

            if (!a_structure.getAxes().stream().allMatch(axis ->
                    a_structure.getSeriesLength(axis) == b_structure.getSeriesLength(axis))) {
                continue;
            }

            Table a_table = a_structure.createTable(a_os.getCalibration());
            float score_type_2 = a_table.compareTo(a_os.getCalibration(), b_table, b_os.getCalibration());
            scores_type_2.put(execution, score_type_2);
        }

        TableExecution matched_1 = scores_type_1.entrySet().stream().max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .stream().findFirst().orElse(null);

        if (matched_1 != null) {
            return matched_1;
        }

        TableExecution matched_2 = scores_type_2.entrySet().stream().min(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .stream().findFirst().orElse(null);

        if (matched_2 != null) {
            return matched_2;
        }

        throw new AssertionError("Failed to match table");
    }
}
