package com.github.manevolent.atlas.ui.util;

import com.github.manevolent.atlas.logic.DataReference;
import com.github.manevolent.atlas.logic.OS;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.logic.TableStructure;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.component.table.TableExplorer;
import com.github.manevolent.atlas.ui.dialog.BinaryInputDialog;
import com.github.manevolent.atlas.ui.dialog.MemoryAddressDialog;
import com.github.manevolent.atlas.ui.dialog.ProgressDialog;
import org.apache.commons.lang.exception.ExceptionUtils;
import org.kordamp.ikonli.fontawesome5.FontAwesomeSolid;

import javax.swing.*;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

import static com.github.manevolent.atlas.ui.util.Inputs.scaleField;
import static com.github.manevolent.atlas.ui.util.Inputs.showOptionDialog;

public class Tools {
    public static void findTable(Editor editor, Table table, Calibration calibration) {
        if (calibration == null) {
            Errors.show(editor, "Search failed", "No calibration is selected.");
            return;
        }

        Variant variant = calibration.getVariant();
        if (!table.isVariantSupported(variant)) {
            Errors.show(editor, "Search failed", "Table \"" + table.getName()
                    + "\" does not support variant \"" + variant.getName() + "\".");
            return;
        }

        OSType osType = variant.getOSType();
        if (osType == null) {
            Errors.show(editor, "Search failed", "The current variant \""
                    + variant.getName() + "\" does not have an OS specified.");
            return;
        }

        OS os = osType.getOS();

        ProgressDialog progressDialog = new ProgressDialog(editor,
                "Searching for table",
                "Searching for table " + table + " in " + editor.getCalibration() + "...",
                true);

        Series data = table.getData();

        Thread thread = editor.withWaitCursorAsync(() -> {
            TableStructure structure;
            try {
                structure = os.findTableStructures(calibration, progressDialog)
                        .stream()
                        .filter(s -> {
                            Pointer dataPointer;
                            Map<Axis, Pointer> axes = new HashMap<>();
                            try {
                                dataPointer = s.getData();
                                for (Axis axis : s.getAxes()) {
                                    axes.put(axis, s.getSeries(axis));
                                }
                            } catch (IOException e) {
                                throw new RuntimeException(e);
                            }

                            // Check the data address
                            if (data.getAddress().getOffset(variant) != dataPointer.getAddress()) {
                                return false;
                            }

                            // Check all the axes
                            if (table.getAllAxes().size() != axes.size()) {
                                return false;
                            } else {
                                return axes.keySet().stream()
                                        .allMatch(axis -> axes.get(axis).getAddress() ==
                                                table.getSeries(axis).getAddress().getOffset(variant));
                            }
                        })
                        .findFirst()
                        .orElse(null);
            } catch (Throwable ex) {
                if (ExceptionUtils.getRootCause(ex) instanceof InterruptedException) {
                    return;
                }

                Errors.show(editor, "Table search failed", "Problem searching for tables!", ex);

                return;
            } finally {
                progressDialog.dispose();
            }

            if (structure != null) {
                String axes = structure.getAxes().stream().map(axis -> {
                    try {
                        return axis.name() + ": " + structure.getSeries(axis).toString() + "\r\n";
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }).collect(Collectors.joining());

                String message = "Table found in " + calibration.getName() + ":\r\n" +
                        "Root: " + structure.getRoot().toString() + "\r\n" +
                        "Data: " + structure.getData().toString() + "\r\n" +
                        axes;

                JEditorPane jep = new JEditorPane("text/plain", message);
                jep.setEditable(false);
                jep.setBorder(null);

                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(editor, jep,
                        "Table Found - " + table.getName(),
                        JOptionPane.INFORMATION_MESSAGE));
            } else {
                Errors.show(editor, "Search failed", "Could not find table \"" + table.getName() + "\".");
            }
        });

        progressDialog.setCancelCallback(thread::interrupt);

        Jobs.fork(() -> {
            progressDialog.setVisible(true);

            if (thread.isAlive()) {
                thread.interrupt();
            }
        });
    }

    public static void defineTableByAddress(Editor editor) {
        Calibration calibration = editor.getCalibration();
        if (calibration == null) {
            Errors.show(editor, "Search tables failed", "No calibration is selected.");
            return;
        }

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
            structure = os.findTableStructure(editor.getCalibration(), address.getOffset(variant));

            if (structure == null) {
                Errors.show(editor, "Define table failed", "No table was found at offset " +
                        address.toString(variant) + ".");
                return;
            }

            // Define a new table
            table = structure.createTable(calibration);

            // Try to see if it's already defined
            long dataOffset = table.getData().getAddress().getOffset(variant);
            Table existing = project.getTables().stream()
                    .filter(t -> t.isVariantSupported(variant))
                    .filter(t -> t.getData().getAddress().getOffset(variant) == dataOffset)
                    .findFirst().orElse(null);

            // Match table axes to make life easier for people
            List<Table> existingTables = editor.getProject().getTables().stream().filter(
                    t -> t.isVariantSupported(variant)).toList();
            matchTableAxes(existingTables, table, variant);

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
        if (calibration == null) {
            Errors.show(editor, "Search tables failed", "No calibration is selected.");
            return;
        }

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
            List<TableStructure> structures;

            try {
                structures = os.findTableStructures(calibration, progressDialog);
            } catch (Throwable ex) {
                if (ExceptionUtils.getRootCause(ex) instanceof InterruptedException) {
                    return;
                }

                Errors.show(editor, "Table search failed", "Problem searching for tables!", ex);
                return;
            }

            List<Table> tables = new ArrayList<>();
            List<Table> existingTables = editor.getProject().getTables().stream().filter(
                    table -> table.isVariantSupported(variant)).toList();

            try {
                for (int i = 0; i < structures.size(); i++) {
                    progressDialog.updateProgress("Processing tables...", (float) i / (float) structures.size());

                    TableStructure structure = structures.get(i);
                    Pointer data = structure.getData();
                    if (tables.stream().anyMatch(table -> table.getData().getAddress().getOffset(variant)
                            == data.getAddress())) {
                        // We already had this table
                        continue;
                    }

                    Table table;
                    try {
                        table = structure.createTable(calibration);
                    } catch (Exception ex) {
                        continue;
                    }

                    // Match table axes
                    matchTableAxes(existingTables, table, variant);

                    table.setup(editor.getProject());
                    tables.add(table);
                }
            } finally {
                progressDialog.dispose();
            }

            TableExplorer explorer = new TableExplorer(editor, calibration, tables, table -> {
                table.setup(editor.getProject());
                editor.getProject().getTables().add(table);
                editor.fireModelChange(Model.TABLE, ChangeType.ADDED);
            });

            editor.openWindow(explorer);
        });

        Jobs.fork(() -> {
            progressDialog.setCancelCallback(() -> {
                thread.interrupt();
                progressDialog.dispose();
            });
            progressDialog.setVisible(true);

            if (thread.isAlive()) {
                thread.interrupt();
            }
        });

    }

    public static void matchTables(Editor editor) {
        Calibration calibration = editor.getCalibration();
        if (calibration == null) {
            Errors.show(editor, "Match tables failed", "No calibration is selected.");
            return;
        }

        Variant variant = calibration.getVariant();
        OSType osType = variant.getOSType();
        if (osType == null) {
            Errors.show(editor, "Match tables failed", "The current variant \""
                    + variant.getName() + "\" does not have an OS specified.");
            return;
        }

        OS os = osType.getOS();

        List<Calibration> options = editor.getProject().getCalibrations().stream()
                .filter(c -> c.getVariant() != calibration.getVariant()).toList();

        Calibration sourceCalibration = showOptionDialog(editor,
                "Select Source Calibration", "Select a calibration to match tables from:", options);

        if (sourceCalibration == null) {
            return;
        }

        ProgressDialog progressDialog = new ProgressDialog(editor,
                "Matching tables",
                "Finding tables in " + calibration + " that match " + sourceCalibration + "...",
                true);

        Thread thread = editor.withWaitCursorAsync(() -> {
            List<TableStructure> sourceStructures;

            try {
                sourceStructures = os.findTableStructures(sourceCalibration, progressDialog);
            } catch (Throwable ex) {
                if (ExceptionUtils.getRootCause(ex) instanceof InterruptedException) {
                    return;
                }

                Errors.show(editor, "Table search failed", "Problem searching for tables in "
                        + sourceCalibration.getName() + "!", ex);
                return;
            }

            // Build a list of tables that we would like to have in the current ROM/calibration
            List<Table> candidates = editor.getProject().getTables().stream()
                    .filter(table -> !table.isVariantSupported(calibration))                // we don't support it,
                    .filter(table -> table.isVariantSupported(sourceCalibration)).toList(); // but they do

            // Map the source table structures we found to tables in the project. This builds a model of the tables
            // that not only the source calibration supports, but also maps those to a structure in the ROM that
            // we can use with the OS to find any code pointers to those structs.
            Map<TableStructure, Table> tableMappings = new HashMap<>();
            for (TableStructure sourceStructure : sourceStructures) {
                Pointer data = sourceStructure.getData();
                candidates.stream()
                        .filter(table -> table.getData().getOffset(sourceCalibration) == data.getAddress())
                        .findFirst()
                        .ifPresent(table -> tableMappings.put(sourceStructure, table));
            }

            // Find all the tables in the target ROM/calibration
            List<TableStructure> targetStructures;
            try {
                targetStructures = os.findTableStructures(calibration, progressDialog);
            } catch (Throwable ex) {
                if (ExceptionUtils.getRootCause(ex) instanceof InterruptedException) {
                    return;
                }

                Errors.show(editor, "Table search failed", "Problem searching for tables in "
                        + calibration.getName() + "!", ex);

                return;
            }

            // Find data references in the source calibration that match the source tables
            List<DataReference> sourceReferences = os.getDataReferences(sourceCalibration, progressDialog);

            Map<TableStructure, DataReference> sourceCodeMappings = new HashMap<>();
            for (TableStructure sourceStructure : tableMappings.keySet()) {
                Pointer root = sourceStructure.getRoot();
                sourceReferences.stream()
                        .filter(ref -> ref.getData().getAddress() == root.getAddress())
                        .findFirst()
                        .ifPresent(ref -> sourceCodeMappings.put(sourceStructure, ref));
            }

            // Find data references in the source calibration that match the target tables
            List<DataReference> targetReferences = os.getDataReferences(calibration, progressDialog);

            Map<TableStructure, DataReference> targetCodeMappings = new HashMap<>();
            for (TableStructure targetStructure : targetStructures) {
                Pointer root = targetStructure.getRoot();
                targetReferences.stream()
                        .filter(ref -> ref.getData().getAddress() == root.getAddress())
                        .findFirst()
                        .ifPresent(ref -> targetCodeMappings.put(targetStructure, ref));
            }

            // Now, score every data reference on the source calibration against the tables in the target
            int scored = 0;
            Map<Table, Table> matched = new LinkedHashMap<>();
            for (TableStructure sourceStructure : sourceCodeMappings.keySet()) {
                Table table = tableMappings.get(sourceStructure);
                if (table == null) {
                    continue;
                }

                progressDialog.updateProgress("Matching tables...", (float) scored / (float) sourceCodeMappings.size());

                DataReference sourceReference = sourceCodeMappings.get(sourceStructure);
                Map<TableStructure, Float> scores = new LinkedHashMap<>();
                for (TableStructure targetStructure : targetCodeMappings.keySet()) {
                    if (targetStructure.getAxes().size() != sourceStructure.getAxes().size()) {
                        continue;
                    }

                    DataReference targetReference = targetCodeMappings.get(targetStructure);

                    float score = scoreTableCodeMatch(
                            sourceCalibration, sourceReference,
                            calibration, targetReference
                    );

                    scores.put(targetStructure, score);
                }

                TableStructure matchedStructure = scores.entrySet().stream().max(Map.Entry.comparingByValue())
                        .map(Map.Entry::getKey)
                        .stream().findFirst().orElse(null);

                scored ++;

                if (matchedStructure == null) {
                    continue;
                }

                Set<Axis> tableAxes = table.getSupportedAxes();
                Set<Axis> matchedAxes = matchedStructure.getAxes();

                if (matchedAxes.containsAll(tableAxes) && tableAxes.containsAll(matchedAxes)) {
                    Table workingCopy = table.copy();
                    long dataOffset = matchedStructure.getData().getAddress();
                    workingCopy.getData().getAddress().setOffset(variant, dataOffset);

                    for (Axis axis : workingCopy.getAxes().keySet()) {
                        long axisOffset = matchedStructure.getSeries(axis).getAddress();
                        workingCopy.getSeries(axis).getAddress().setOffset(variant, axisOffset);
                    }

                    matched.put(workingCopy, table);
                }
            }

            progressDialog.dispose();

            TableExplorer explorer = new TableExplorer(editor, calibration, matched.keySet(), workingCopy -> {
                Table real = matched.get(workingCopy);
                real.apply(workingCopy);
                editor.fireModelChange(Model.TABLE, ChangeType.MODIFIED);
            });

            editor.openWindow(explorer);
        });

        Jobs.fork(() -> {
            progressDialog.setCancelCallback(() -> {
                thread.interrupt();
                progressDialog.dispose();
            });
            progressDialog.setVisible(true);

            if (thread.isAlive()) {
                thread.interrupt();
            }
        });
    }

    public static void testOperation(Editor parent, Scale scale) {
        Number data = BinaryInputDialog.show(parent, scale.getFormat());
        if (data == null) {
            return;
        }

        String hexString;

        if (data instanceof Float) {
            hexString = Integer.toHexString((int) (Float.floatToIntBits(data.floatValue()) & 0xFFFFFFFFL));
        } else {
            hexString = Integer.toHexString((int) (data.longValue() & 0xFFFFFFFFL));
        }

        hexString = hexString.toUpperCase();

        float output = scale.forward(data.floatValue());

        java.util.List<String> stages = new LinkedList<>();

        float value = data.floatValue();
        for (ScalingOperation operation : scale.getOperations()) {
            float before = value;
            value = operation.getOperation().forward(value, operation.getCoefficient());
            stages.add(String.format("    %s = <b>%.2f</b>",
                    operation.getOperation().formatString(before, operation.getCoefficient()),
                    value));
        }

        String message = "<html>" +
                "<h3>" + scale.getName() + "</h3>" +
                "Input: <code>0x" + hexString + "</code> (dec. <code><b>" + data + "</b></code>)<br/><br/>"
                + "<hr style=\"border-color:gray\"/>"
                + "<h3>Operations:</h3>" +
                "<table>" +
                stages.stream().map(s -> "<tr>" +
                        Arrays.stream(s.trim().split(" ")).map(s2 ->
                                "<td style=\"text-align:right\"><code>" + s2 + "</code></td>").collect(Collectors.joining())
                        + "</tr>"
                ).collect(Collectors.joining("")) +
                "</ul></table><br/>" +
                "Output: <code><b>" +
                String.format(scale.getValueFormat(), output) + scale.getUnit().getText()
                + "</code></b>" +
                "</html>";

        JEditorPane jep = new JEditorPane("text/html", message);
        jep.setEditable(false);
        jep.setBorder(null);

        JOptionPane.showMessageDialog(parent,
                jep,
                "Test Operations - " + scale.getName(),
                JOptionPane.INFORMATION_MESSAGE,
                Icons.get(FontAwesomeSolid.VIAL, 64));
    }

    /**
     * Saves you time by matching the undefined axes of a table you provide with a set of existing tables in your project.
     *
     * @param existingTables a list of existing tables to search for axis/series definition data in.
     * @param table the table to set up
     * @param variant the currently selected Calibration's variant
     */
    private static void matchTableAxes(List<Table> existingTables, Table table, Variant variant) {
        // Try to identify the axes scale
        for (Series series : table.getAllAxes()) {
            long offset = series.getAddress().getOffset(variant);
            existingTables.stream()
                    .flatMap(existing -> existing.getAxes().values().stream())
                    .filter(existingSeries -> existingSeries.getAddress().getOffset(variant) == offset)
                    .findFirst()
                    .ifPresent(match -> {
                        series.setScale(match.getScale());
                        series.setName(match.getName());
                        series.setParameter(match.getParameter());
                    });
        }
    }

    private static float scoreTableCodeMatch(Calibration sourceCalibration,
                                       DataReference sourceReference,
                                       Calibration targetCalibration,
                                       DataReference targetReference) throws IOException {
        int size = 200;

        byte[] sourceCode = new byte[size];
        sourceCalibration.read(sourceCode, sourceReference.getCode().getAddress(), 0, size);

        byte[] targetCode = new byte[size];
        targetCalibration.read(targetCode, targetReference.getCode().getAddress(), 0, size);

        float total = 0f;
        float sum = 0f;
        for (int i = 0; i < size; i ++) {
            float factor = 1f - ((float)i / (float)size);

            int s = sourceCode[i];
            int t = targetCode[i];

            for (int b = 0; b < 8; b ++) {
                int b_s = (s >> b) & 0x1;
                int b_t = (t >> b) & 0x1;

                if (b_s == b_t) {
                    sum += (factor / 8f);
                }
            }

            total += factor;
        }

        return sum / total;
    }
}
