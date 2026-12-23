package com.github.manevolent.atlas.ui;

import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.settings.Settings;
import com.github.manevolent.atlas.ui.component.table.TableEditor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import javax.swing.*;
import javax.swing.event.ChangeEvent;
import java.awt.*;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * Swing-level regression tests exercising the actual {@link TableEditor}, {@link JTable},
 * preferred display-unit conversions, single-cell commits, and byte-exact undo/redo.
 */
class TableEditorRegressionTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void exercisesRealTableEditorForUnitsSingleCellScalarCommitIamPrecisionAndByteExactUndo() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "Requires desktop AWT for Swing JFrame/JTable");

        Path sample = Path.of(System.getenv("STI_ROM_DIR"), "AE5R100V.hex");
        Project project = StiRom.load(sample);
        Calibration stock = project.getCalibrations().getFirst();
        Calibration tuneA = StiRom.createEditableCopy(project, stock, "Tune A");
        Calibration tuneB = StiRom.createEditableCopy(project, stock, "Tune B");

        UnitClass afrClass = Unit.AFR_GASOLINE.getUnitClass();
        Unit prevTime = Settings.getPreferredUnit(UnitClass.TIME);
        Unit prevPressure = Settings.getPreferredUnit(UnitClass.PRESSURE);
        Unit prevAfr = Settings.getPreferredUnit(afrClass);

        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            Settings.setPreferredUnit(UnitClass.TIME, Unit.SECOND);
            Settings.setPreferredUnit(UnitClass.PRESSURE, Unit.PASCAL);
            Settings.setPreferredUnit(afrClass, Unit.LAMBDA);

            SwingUtilities.invokeAndWait(() -> {
                Editor editor = new Editor(project);
                try {
                    editor.setCalibration(tuneA);

                    // C2: 101% percentage scale on Injector Latency (ms with preferred SECOND) must NOT saturate to 16.38 ms!
                    Table latency = project.findTableByName("Injector latency");
                    editor.openTable(latency);
                    TableEditor latEd = editor.getActiveTableEditor(latency);
                    float origLat = latency.getCell(tuneA, 0, 0);
                    latEd.getJTable().setRowSelectionInterval(0, 0);
                    latEd.getJTable().setColumnSelectionInterval(0, 0);
                    latEd.processSelection(v -> v * 1.01f);
                    float newLat = latency.getCell(tuneA, 0, 0);
                    assertEquals(origLat * 1.01f, newLat, 0.002f, "C2: injector latency must scale by 1.01x, not saturate");

                    // C2: 101% scale on Boost Target (psi with preferred PASCAL) must NOT divide by 6894!
                    Table boost = project.findTableByName("Boost target relative to sea level");
                    byte[] origBoostBytes = boost.getData().readRawBytes(tuneA);
                    editor.openTable(boost);
                    TableEditor boostEd = editor.getActiveTableEditor(boost);
                    float origBoost = boost.getCell(tuneA, 5, 5);
                    boostEd.getJTable().setRowSelectionInterval(5, 5);
                    boostEd.getJTable().setColumnSelectionInterval(5, 5);
                    boostEd.processSelection(v -> v * 1.01f);
                    float newBoost = boost.getCell(tuneA, 5, 5);
                    assertEquals(origBoost * 1.01f, newBoost, 0.03f, "C2: boost target must scale in engineering units");

                    // H9: Undo restores EXACT original bytes (0 bytes drift!)
                    assertTrue(boostEd.getHistory().canUndo());
                    boostEd.getHistory().undo();
                    assertArrayEquals(origBoostBytes, boost.getData().readRawBytes(tuneA),
                            "H9: undo must restore exact raw ROM bytes");

                    // H9: Switching to Tune B must refuse to let Tune A's history mutate Tune B
                    boostEd.getHistory().redo();
                    byte[] tuneBBytesBefore = boost.getData().readRawBytes(tuneB);
                    boostEd.setCalibration(tuneB);
                    boostEd.getHistory().undo();
                    assertArrayEquals(tuneBBytesBefore, boost.getData().readRawBytes(tuneB),
                            "H9: Tune A undo must never mutate Tune B");

                    // C2: 101% scale on Open-Loop Fuel (AFR with preferred LAMBDA)
                    Table fuel = project.findTableByName("Primary open-loop fuel 1 (estimated AFR)");
                    editor.openTable(fuel);
                    TableEditor fuelEd = editor.getActiveTableEditor(fuel);
                    float origAfr = fuel.getCell(tuneA, 10, 10);
                    fuelEd.getJTable().setRowSelectionInterval(10, 10);
                    fuelEd.getJTable().setColumnSelectionInterval(10, 10);
                    fuelEd.processSelection(v -> v * 1.01f);
                    assertEquals(origAfr * 1.01f, fuel.getCell(tuneA, 10, 10), 0.12f,
                            "C2: fuel map must scale cleanly under LAMBDA display preference");

                    // H1: Typing 7000 into single-cell scalar Rev Limit Fuel Cut and calling editingStopped() MUST commit!
                    Table revCut = project.findTableByName("Rev limit fuel cut (on)");
                    editor.openTable(revCut);
                    TableEditor revEd = editor.getActiveTableEditor(revCut);
                    JTable revTable = revEd.getJTable();
                    revTable.setRowSelectionInterval(0, 0);
                    revTable.setColumnSelectionInterval(0, 0);
                    revTable.editCellAt(0, 0);
                    Component editorComp = revTable.getEditorComponent();
                    assertInstanceOf(JTextField.class, editorComp);
                    ((JTextField) editorComp).setText("7000");
                    revTable.editingStopped(new ChangeEvent(revTable));
                    assertEquals(7000.0f, revCut.getCell(tuneA), 0.01f,
                            "H1: single-cell scalar commit through JTable editingStopped must persist");

                    // H8: Typing 0.40 into IAM scalar (originally 0.20) MUST commit and not be skipped by integer formatting!
                    Table iamDisable = project.findTableByName("Boost control disable (IAM)");
                    editor.openTable(iamDisable);
                    TableEditor iamEd = editor.getActiveTableEditor(iamDisable);
                    JTable iamTable = iamEd.getJTable();
                    iamTable.setRowSelectionInterval(0, 0);
                    iamTable.setColumnSelectionInterval(0, 0);
                    iamTable.editCellAt(0, 0);
                    ((JTextField) iamTable.getEditorComponent()).setText("0.40");
                    iamTable.editingStopped(new ChangeEvent(iamTable));
                    assertEquals(0.40f, iamDisable.getCell(tuneA), 0.001f,
                            "H8: IAM sub-unit edit must persist");
                } catch (Throwable t) {
                    failure.set(t);
                } finally {
                    editor.dispose();
                }
            });
        } finally {
            Settings.setPreferredUnit(UnitClass.TIME, prevTime);
            Settings.setPreferredUnit(UnitClass.PRESSURE, prevPressure);
            Settings.setPreferredUnit(afrClass, prevAfr);
        }

        if (failure.get() != null) {
            throw new AssertionError("Swing TableEditor regression failed", failure.get());
        }
    }
}
