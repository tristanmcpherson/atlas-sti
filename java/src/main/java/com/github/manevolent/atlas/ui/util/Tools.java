package com.github.manevolent.atlas.ui.util;

import com.github.manevolent.atlas.logic.OS;
import com.github.manevolent.atlas.logic.TableStructure;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.dialog.MemoryAddressDialog;
import com.github.manevolent.atlas.ui.dialog.ProgressDialog;
import org.apache.commons.lang.exception.ExceptionUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

public class Tools {
    public static void defineTableByAddress(Editor editor) {
        Calibration calibration = editor.getCalibration();
        Variant variant = calibration.getVariant();
        OSType osType = variant.getOSType();
        if (osType == null) {
            Errors.show(editor, "Define table failed", "The current variant \""
                    + variant.getName() + "\" does not have an OS specified.");
            return;
        }

        OS os = osType.getOS();

        MemoryAddress address = MemoryAddressDialog.show(editor, EnumSet.of(MemoryType.CODE), null);

        if (address == null) {
            return;
        }

        Project project = editor.getProject();
        TableStructure structure;
        Table table;
        try {
            // Try to find the table's metadata
            structure = os.findTable(editor.getCalibration(), address.getOffset(variant));

            // Define a new table
            table = structure.createTable(calibration);

            // Try to see if it's already defined
            long dataOffset = table.getData().getAddress().getOffset(variant);
            Table existing = project.getTables().stream()
                    .filter(t -> t.getData().getAddress().getOffset(variant) == dataOffset)
                    .findFirst().orElse(null);

            if (existing != null) {
                table = existing;
            } else {
                table.setup(project);
            }
        } catch (Exception e) {
            Errors.show(editor, "Find table failed", "Problem reading table!", e);
            return;
        }

        editor.openTableDefinition(table);
    }

    public static void findTables(Editor editor) {
        Calibration calibration = editor.getCalibration();
        Variant variant = calibration.getVariant();
        OSType osType = variant.getOSType();
        if (osType == null) {
            Errors.show(editor, "Search tables failed", "The current variant \""
                    + variant.getName() + "\" does not have an OS specified.");
            return;
        }

        OS os = osType.getOS();

        ProgressDialog progressDialog = new ProgressDialog(editor,
                "Finding tables",
                "Searching for tables in \"" + editor.getCalibration() + "\" calibration...",
                true);

        Thread thread = editor.withWaitCursorAsync(() -> {
            List<TableStructure> tables;
            try {
                tables = os.findTables(calibration, progressDialog).toList();
            } catch (Throwable ex) {
                if (ExceptionUtils.getRootCause(ex) instanceof InterruptedException) {
                    return;
                }

                Errors.show(editor, "Table search failed", "Problem searching for tables!", ex);
            } finally {
                progressDialog.dispose();
            }
        });

        progressDialog.setCancelCallback(thread::interrupt);

        Job.fork(() -> {
            progressDialog.setVisible(true);

            if (thread.isAlive()) {
                thread.interrupt();
            }
        });

    }

    public static void matchTables(Editor editor) {

    }
}
