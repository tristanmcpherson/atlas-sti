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
                    Table latency = project.findTableByName(StiRom.catalogTableName("injectorLatency"));
                    editor.openTable(latency);
                    TableEditor latEd = editor.getActiveTableEditor(latency);
                    float origLat = latency.getCell(tuneA, 0, 0);
                    latEd.getJTable().setRowSelectionInterval(0, 0);
                    latEd.getJTable().setColumnSelectionInterval(0, 0);
                    latEd.processSelection(v -> v * 1.01f);
                    float newLat = latency.getCell(tuneA, 0, 0);
                    assertEquals(origLat * 1.01f, newLat, 0.002f, "C2: injector latency must scale by 1.01x, not saturate");

                    // C2: 101% scale on Boost Target (psi with preferred PASCAL) must NOT divide by 6894!
                    Table boost = project.findTableByName(StiRom.catalogTableName("boost"));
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

                    // H9: Switching to Tune B clears Tune A's history so Tune A undo can never mutate Tune B
                    boostEd.getHistory().redo();
                    byte[] tuneBBytesBefore = boost.getData().readRawBytes(tuneB);
                    boostEd.setCalibration(tuneB);
                    assertFalse(boostEd.getHistory().canUndo(),
                            "H9: Switching calibration must clear previous calibration's undo history");
                    assertArrayEquals(tuneBBytesBefore, boost.getData().readRawBytes(tuneB),
                            "H9: Tune A undo must never mutate Tune B");

                    // C2: 101% scale on Open-Loop Fuel (AFR with preferred LAMBDA)
                    Table fuel = project.findTableByName(StiRom.catalogTableName("fuel1"));
                    editor.openTable(fuel);
                    TableEditor fuelEd = editor.getActiveTableEditor(fuel);
                    float origAfr = fuel.getCell(tuneA, 10, 10);
                    fuelEd.getJTable().setRowSelectionInterval(10, 10);
                    fuelEd.getJTable().setColumnSelectionInterval(10, 10);
                    fuelEd.processSelection(v -> v * 1.01f);
                    assertEquals(origAfr * 1.01f, fuel.getCell(tuneA, 10, 10), 0.12f,
                            "C2: fuel map must scale cleanly under LAMBDA display preference");

                    // H1: Typing 7000 into single-cell scalar Rev Limit Fuel Cut and calling editingStopped() MUST commit!
                    Table revCut = project.findTableByName(StiRom.catalogTableName("revLimitCut"));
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
                    Table iamDisable = project.findTableByName(StiRom.catalogTableName("boostDisableIam"));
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

                    // R1 (Critical): Undo must mark project dirty AND refuse to write into a redirected table address!
                    editor.setDirty(false);
                    assertTrue(iamEd.getHistory().canUndo());
                    iamEd.getHistory().undo();
                    assertEquals(0.20f, iamDisable.getCell(tuneA), 0.001f);
                    assertTrue(editor.isDirty(), "Undo must mark project dirty so closing prompts to save");

                    // Redirect revCut's MemoryAddress to iamDisable's address; revEd undo MUST NOT overwrite iamDisable!
                    MemoryAddress origRevAddr = revCut.getData().getAddress().copy();
                    revCut.getData().setAddress(iamDisable.getData().getAddress().copy());
                    assertTrue(revEd.getHistory().canUndo());
                    revEd.getHistory().undo();
                    assertEquals(0.20f, iamDisable.getCell(tuneA), 0.001f,
                            "R1: Undo must NEVER write rev-limit raw bytes into a redirected scalar address!");
                    revCut.getData().setAddress(origRevAddr);

                    // Locale.GERMANY formatting must never throw NumberFormatException in formatValue
                    java.util.Locale prevLocale = java.util.Locale.getDefault();
                    try {
                        java.util.Locale.setDefault(java.util.Locale.GERMANY);
                        assertEquals("0.20", iamEd.formatValue(0.20f, Unit.NONE));
                    } finally {
                        java.util.Locale.setDefault(prevLocale);
                    }

                    // UX Redesign verification: logical tuning-workflow order (8 top-level folders by default with
                    // Raw DTC Switches & Formats hidden on STI), 2-level sub-folders, live Modified & Dimension filters,
                    // multi-token search, compact TableEditor titles, and non-modal Patch & Feature Manager / DTC windows.
                    assertEquals("Boost target relative to sea level (Tune B)", boostEd.getTitle());
                    var treeTab = editor.getProjectTreeTab();
                    javax.swing.tree.TreeNode root = (javax.swing.tree.TreeNode) treeTab.getTree().getModel().getRoot();
                    assertEquals(8, root.getChildCount(),
                            "Expected 8 workflow-ordered top-level tuning folders (Raw DTC Switches & Formats hidden by default on STI)");
                    assertEquals("Sensors & Scaling", root.getChildAt(0).toString());
                    assertEquals("Fueling", root.getChildAt(1).toString());
                    assertEquals("Ignition", root.getChildAt(2).toString());
                    assertEquals("Boost & Wastegate", root.getChildAt(3).toString());
                    assertEquals("AVCS", root.getChildAt(4).toString());
                    assertEquals("Throttle & SI-Drive", root.getChildAt(5).toString());
                    assertEquals("Idle", root.getChildAt(6).toString());
                    assertEquals("Limits & Safety", root.getChildAt(7).toString());

                    // Verify sub-folder progression inside Boost & Wastegate
                    javax.swing.tree.TreeNode boostFolder = root.getChildAt(3);
                    assertEquals(4, boostFolder.getChildCount());
                    assertEquals("Boost Targets", boostFolder.getChildAt(0).toString());
                    assertEquals("Wastegate Duty", boostFolder.getChildAt(1).toString());
                    assertEquals("Turbo Dynamics", boostFolder.getChildAt(2).toString());
                    assertEquals("Compensations", boostFolder.getChildAt(3).toString());

                    // Revealing Raw DTC Switches adds DTCs cleanly at the tail
                    treeTab.getShowDtcsCheck().doClick();
                    root = (javax.swing.tree.TreeNode) treeTab.getTree().getModel().getRoot();
                    assertEquals(9, root.getChildCount());
                    assertEquals("DTCs", root.getChildAt(8).toString());
                    treeTab.getShowDtcsCheck().doClick();

                    // Modified filter isolates ONLY the 4 tables edited on Tune A
                    // (latency, boost, fuel, and revCut; iamDisable was undone back to stock)
                    editor.setCalibration(tuneA);
                    assertTrue(treeTab.isTableModified(latency));
                    assertTrue(treeTab.isTableModified(boost));
                    assertTrue(treeTab.isTableModified(fuel));
                    assertTrue(treeTab.isTableModified(revCut));
                    assertFalse(treeTab.isTableModified(iamDisable));
                    treeTab.getModifiedOnlyCheck().doClick();
                    assertEquals(4, treeTab.getItems().size(), "Modified filter must show only the 4 modified tables on Tune A");
                    treeTab.getModifiedOnlyCheck().doClick();

                    // Dimension filter isolates scalars cleanly
                    treeTab.getDimensionFilterCombo().setSelectedItem(
                            com.github.manevolent.atlas.ui.component.tab.ProjectTreeTab.DimensionFilter.SCALARS);
                    assertTrue(treeTab.getItems().stream().allMatch(i -> i instanceof Table t && t.getDimensions() == 0));
                    treeTab.getDimensionFilterCombo().setSelectedItem(
                            com.github.manevolent.atlas.ui.component.tab.ProjectTreeTab.DimensionFilter.ALL);

                    // Multi-token search matches across folder path + leaf + unit metadata
                    treeTab.getSearchField().setText("boost target psi");
                    root = (javax.swing.tree.TreeNode) treeTab.getTree().getModel().getRoot();
                    assertEquals(1, root.getChildCount());
                    assertEquals("Boost & Wastegate", root.getChildAt(0).toString());
                    treeTab.getSearchField().setText("");
                    root = (javax.swing.tree.TreeNode) treeTab.getTree().getModel().getRoot();
                    assertEquals(8, root.getChildCount());

                    var patchWin = editor.openStiPatchManager(0);
                    assertNotNull(patchWin);
                    patchWin.selectTab(1);
                    patchWin.selectTab(2);
                    assertTrue(patchWin.getComponent().isVisible());

                    editor.openDTCs();
                    assertFalse(editor.getOpenWindows(com.github.manevolent.atlas.ui.component.sti.StiDtcWindow.class).isEmpty(),
                            "STI calibration must open non-modal StiDtcWindow");
                } catch (Throwable t) {
                    failure.set(t);
                } finally {
                    // The application windowClosed handler exits the JVM. This test owns
                    // only its editor, not the Gradle worker or the remaining test classes.
                    for (var listener : editor.getWindowListeners()) editor.removeWindowListener(listener);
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
