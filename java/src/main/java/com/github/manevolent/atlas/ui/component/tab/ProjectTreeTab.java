package com.github.manevolent.atlas.ui.component.tab;

import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.logic.subaru.StiSdFlexPatch;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.model.node.GraphModule;
import com.github.manevolent.atlas.ui.behavior.CalibrationListener;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.component.popupmenu.tree.ProjectTreePopupMenu;

import com.github.manevolent.atlas.ui.util.Icons;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.util.Inputs;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.tree.*;
import java.awt.*;
import java.io.IOException;
import java.util.*;
import java.util.List;
import java.util.logging.Level;
import java.util.regex.Pattern;

import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;

public class ProjectTreeTab extends TreeTab implements CalibrationListener {
    private static final String PARAMETERS_FOLDER_PREFIX = "Parameters - ";
    private static final String GRAPHS_FOLDER_PREFIX = "Graphs - ";
    private static final String FORMATS_FOLDER_PREFIX = "Formats - ";

    /** Logical tuning-workflow progression for top-level Project Tree folders. */
    private static final Map<String, Integer> TOP_FOLDER_RANK = buildRankMap(
            "AtlasMod v2.1",
            "Custom Features",
            "Sensors & Scaling",
            "Fueling",
            "Ignition",
            "Boost & Wastegate",
            "AVCS",
            "Throttle & SI-Drive",
            "Idle",
            "Limits & Safety"
    );

    private static final Map<String, Integer> SYSTEM_TAIL_FOLDER_RANK = Map.of(
            "DTCs", 80,
            "Parameters", 90,
            "Graphs", 91,
            "Formats", 92
    );

    /** Logical sub-folder progression keyed by "TopFolder - SubFolder" to avoid cross-category collisions. */
    private static final Map<String, Integer> SUBFOLDER_RANK = buildRankMap(
            // AtlasMod v2.1
            "AtlasMod v2.1 - Speed Density & Hybrid",
            "AtlasMod v2.1 - Flex Fuel",
            "AtlasMod v2.1 - Closed-Loop WOT & Auto-VE",
            "AtlasMod v2.1 - Physics Suite",
            "AtlasMod v2.1 - Motorsport & Traction",
            "AtlasMod v2.1 - Protections & Ghost HUD",
            // Custom Features
            "Custom Features - SDF3",
            // Sensors & Scaling
            "Sensors & Scaling - MAP Sensor",
            "Sensors & Scaling - MAF Sensor",
            "Sensors & Scaling - Temperature",
            // Fueling
            "Fueling - Injectors & Pump",
            "Fueling - Open Loop",
            "Fueling - Load & Enrichment",
            "Fueling - Closed Loop",
            "Fueling - Cranking",
            // Ignition
            "Ignition - Base & Knock Advance",
            "Ignition - Per-Cylinder Trims",
            "Ignition - Compensations",
            "Ignition - Idle & Dwell",
            // Boost & Wastegate
            "Boost & Wastegate - Boost Targets",
            "Boost & Wastegate - Wastegate Duty",
            "Boost & Wastegate - Turbo Dynamics",
            "Boost & Wastegate - Compensations",
            // AVCS
            "AVCS - Intake Cam",
            "AVCS - Exhaust Cam",
            // Throttle & SI-Drive
            "Throttle & SI-Drive - SI-Drive Torque",
            "Throttle & SI-Drive - DBW Throttle Targets",
            // Limits & Safety
            "Limits & Safety - Rev Limits",
            "Limits & Safety - Boost & Knock Safety",
            "Limits & Safety - Airflow, Load & Torque",
            // DTCs
            "DTCs - Secondary Air & Baro",
            "DTCs - TGV",
            "DTCs - Front O2 & Fuel Trim",
            "DTCs - Rear O2 & Catalyst",
            "DTCs - MAF",
            "DTCs - MAP",
            "DTCs - Fuel Pump"
    );

    public enum DimensionFilter {
        ALL("All Types"),
        MAPS_3D("3D Maps"),
        CURVES_2D("2D Curves"),
        SCALARS("Scalars");

        public final String label;

        DimensionFilter(String label) {
            this.label = label;
        }

        public boolean accepts(Table table) {
            int dims = table.getDimensions();
            return switch (this) {
                case ALL -> true;
                case MAPS_3D -> dims >= 2;
                case CURVES_2D -> dims == 1;
                case SCALARS -> dims == 0;
            };
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private ProjectTreePopupMenu popupMenu;
    private JComboBox<DimensionFilter> dimensionFilterCombo;
    private JCheckBox modifiedOnlyCheck;
    private JCheckBox showFormatsCheck;
    private JCheckBox showDtcsCheck;
    private boolean defaultsAppliedForProject;
    private Project lastProject;

    private final Map<Table, Boolean> modifiedCache = new IdentityHashMap<>();
    private final Map<Calibration, byte[]> initialCalibrationSnapshots = new IdentityHashMap<>();
    private Calibration cachedActiveCal;
    private boolean activeCalCacheValid;
    private boolean activeCalHasAtlasMod;
    private boolean activeCalHasSdf3;

    public ProjectTreeTab(Editor form, JTabbedPane tabbedPane) {
        super(form, tabbedPane);
    }

    private static Map<String, Integer> buildRankMap(String... ordered) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < ordered.length; i++) {
            map.put(ordered[i], i);
        }
        return Collections.unmodifiableMap(map);
    }

    @Override
    public String getTitle() {
        return "Project Tree";
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.TREE_VIEW, getTextColor());
    }

    @Override
    protected String getTreePath(TreeTab.Item item) {
        if (item instanceof Scale scale) {
            String name = scale.getTreeName();
            return name.startsWith(FORMATS_FOLDER_PREFIX) ? name : FORMATS_FOLDER_PREFIX + name;
        } else if (item instanceof MemoryParameter parameter) {
            String name = parameter.getTreeName();
            return name.startsWith(PARAMETERS_FOLDER_PREFIX) ? name : PARAMETERS_FOLDER_PREFIX + name;
        } else if (item instanceof GraphModule graph) {
            String name = graph.getTreeName();
            return name.startsWith(GRAPHS_FOLDER_PREFIX) ? name : GRAPHS_FOLDER_PREFIX + name;
        }
        return item.getTreeName();
    }

    @Override
    protected Comparator<TreeTab.Item> getItemComparator() {
        return (a, b) -> {
            String pathA = getTreePath(a);
            String pathB = getTreePath(b);
            String[] segsA = splitSegments(pathA);
            String[] segsB = splitSegments(pathB);

            // 1. Top-level workflow folder rank
            int topRankA = topFolderRank(segsA[0]);
            int topRankB = topFolderRank(segsB[0]);
            if (topRankA != topRankB) {
                return Integer.compare(topRankA, topRankB);
            }
            int topCmp = segsA[0].compareToIgnoreCase(segsB[0]);
            if (topCmp != 0) {
                return topCmp;
            }

            // 2. Intermediate sub-folder rank (if present)
            int folderDepthA = segsA.length - 1;
            int folderDepthB = segsB.length - 1;
            int minFolders = Math.min(folderDepthA, folderDepthB);
            for (int i = 1; i < minFolders; i++) {
                int subRankA = SUBFOLDER_RANK.getOrDefault(segsA[0] + " - " + segsA[i], 500);
                int subRankB = SUBFOLDER_RANK.getOrDefault(segsB[0] + " - " + segsB[i], 500);
                if (subRankA != subRankB) {
                    return Integer.compare(subRankA, subRankB);
                }
                int subCmp = segsA[i].compareToIgnoreCase(segsB[i]);
                if (subCmp != 0) {
                    return subCmp;
                }
            }
            if (folderDepthA != folderDepthB) {
                // Put sub-folders above direct leaves in the same folder
                return Integer.compare(folderDepthB, folderDepthA);
            }

            // 3. Item type ordinal (Tables -> Parameters -> Graphs -> Formats)
            int ordCmp = Integer.compare(a.getTreeOrdinal(), b.getTreeOrdinal());
            if (ordCmp != 0) {
                return ordCmp;
            }

            // 4. Within a table folder: 3D Maps -> 2D Curves -> Scalars, then tuning leaf priority
            if (a instanceof Table ta && b instanceof Table tb) {
                int dimCmp = Integer.compare(tb.getDimensions(), ta.getDimensions());
                if (dimCmp != 0) {
                    return dimCmp;
                }
            }

            String leafA = segsA[segsA.length - 1];
            String leafB = segsB[segsB.length - 1];
            int prioCmp = Integer.compare(leafPriority(leafA), leafPriority(leafB));
            if (prioCmp != 0) {
                return prioCmp;
            }
            int stemCmp = normalizedLeafKey(leafA).compareToIgnoreCase(normalizedLeafKey(leafB));
            if (stemCmp != 0) {
                return stemCmp;
            }
            return leafA.compareToIgnoreCase(leafB);
        };
    }

    private static String[] splitSegments(String path) {
        String[] raw = path.split(" - ");
        for (int i = 0; i < raw.length; i++) {
            raw[i] = raw[i].trim();
        }
        return raw;
    }

    private static int topFolderRank(String folder) {
        Integer rank = TOP_FOLDER_RANK.get(folder);
        if (rank != null) return rank;
        Integer tail = SYSTEM_TAIL_FOLDER_RANK.get(folder);
        if (tail != null) return tail;
        return 50; // User-defined custom folders appear after tuning categories and before DTCs/Formats
    }

    private static int leafPriority(String leaf) {
        String lower = leaf.toLowerCase(Locale.ROOT);
        if (lower.startsWith("primary ignition timing")) return 0;
        if (lower.startsWith("maximum knock correction")) return 1;
        if (lower.startsWith("reference ignition timing")) return 2;
        if (lower.startsWith("si-drive sport sharp")) return 0;
        if (lower.startsWith("si-drive sport ")) return 1;
        if (lower.startsWith("si-drive intelligent")) return 2;
        if (lower.startsWith("base torque request")) return 3;
        if (lower.startsWith("initial wastegate duty")) return 0;
        if (lower.startsWith("maximum wastegate duty")) return 1;
        if (lower.contains("feature enable bitmask") || lower.contains("enable bitmask")) return 0;
        return 10;
    }

    /** Orders `(non-cruise)` ahead of `(cruise)` and `(on)`/`(enable)`/`(min)` ahead of `(resume)`/`(disable)`/`(max)`. */
    private static String normalizedLeafKey(String leaf) {
        return leaf.replace("(non-cruise)", "(0-non-cruise)")
                .replace(", non-cruise)", ", 0-non-cruise)")
                .replace("(cruise)", "(1-cruise)")
                .replace(", cruise)", ", 1-cruise)")
                .replace("(on)", "(0-on)")
                .replace("(resume)", "(1-resume)")
                .replace("(enable)", "(0-enable)")
                .replace("(disable)", "(1-disable)")
                .replace("(min", "(0-min")
                .replace("(max", "(1-max");
    }

    @Override
    protected String getSearchMetadata(TreeTab.Item item) {
        if (item instanceof Table table) {
            int dims = table.getDimensions();
            String dimTag = dims >= 2 ? "3d map" : (dims == 1 ? "2d curve" : "scalar 1d");
            Series data = table.getData();
            String unitText = "";
            if (data != null && data.getUnit() != null) {
                Unit pref = data.getUnit().getPreferredUnit();
                unitText = data.getUnit().getText() + " " + (pref != null ? pref.getText() : "");
            }
            return dimTag + " " + unitText;
        }
        return "";
    }

    @Override
    protected String getLeafBadgeText(TreeTab.Item item) {
        if (!(item instanceof Table table) || !table.hasData()) {
            return null;
        }
        ensureActiveCalibrationCache();
        Calibration active = cachedActiveCal;
        String name = table.getName();
        if (name != null) {
            if (name.startsWith(StiRom.CUSTOM_ATLASMOD_PREFIX) && !activeCalHasAtlasMod) {
                return "unpatched";
            }
            if (name.startsWith(StiRom.CUSTOM_SDF3_PREFIX) && !activeCalHasSdf3) {
                return "unpatched";
            }
        }

        Series data = table.getData();
        Unit unit = data.getUnit();
        Unit prefUnit = unit != null ? unit.getPreferredUnit() : null;
        String unitText = prefUnit != null ? prefUnit.getText() : (unit != null ? unit.getText() : "");
        int dims = table.getDimensions();

        if (dims >= 2) {
            Series x = table.getSeries(Axis.X);
            Series y = table.getSeries(Axis.Y);
            int cols = x != null ? x.getLength() : 1;
            int rows = y != null ? y.getLength() : 1;
            return cols + "\u00D7" + rows + (unitText.isEmpty() ? "" : " \u00B7 " + unitText);
        } else if (dims == 1) {
            Series x = table.getSeries(Axis.X);
            int pts = x != null ? x.getLength() : data.getLength();
            return pts + " pt" + (unitText.isEmpty() ? "" : " \u00B7 " + unitText);
        } else if (active != null && active.hasData() && table.isVariantSupported(active)) {
            try {
                float rawVal = data.get(active, 0);
                if (!Float.isFinite(rawVal)) {
                    return null;
                }
                if (data.getFormat() == DataFormat.UINT && unit == Unit.NONE
                        && name != null && name.toLowerCase(Locale.ROOT).contains("bitmask")) {
                    return String.format(Locale.ROOT, "[0x%X]", Math.round(rawVal));
                }
                float prefVal = data.getPreferred(active, 0);
                String formatted = formatCompactScalarBadge(data, active, prefVal);
                return "[" + formatted + (unitText.isEmpty() ? "" : " " + unitText) + "]";
            } catch (IOException | RuntimeException ignored) {
                return unitText.isEmpty() ? "scalar" : unitText;
            }
        }
        return unitText.isEmpty() ? "scalar" : unitText;
    }

    private static String formatCompactScalarBadge(Series data, Calibration active, float prefVal) throws IOException {
        float abs = Math.abs(prefVal);
        if (abs > 0f && abs < 0.1f) {
            return stripTrailingZeros(String.format(Locale.ROOT, "%.5g", prefVal));
        }
        if (abs >= 100f && Math.abs(prefVal - Math.round(prefVal)) < 0.005f) {
            return Long.toString(Math.round(prefVal));
        }
        String formatted = data.formatPreferred(active, 0);
        if (formatted.endsWith(".00") && abs >= 10f) {
            return formatted.substring(0, formatted.length() - 3);
        }
        return formatted;
    }

    private static String stripTrailingZeros(String num) {
        if (!num.contains(".") || num.contains("e") || num.contains("E")) {
            return num;
        }
        String trimmed = num.replaceAll("0+$", "").replaceAll("\\.$", "");
        return trimmed.isEmpty() ? "0" : trimmed;
    }

    @Override
    protected boolean isItemModified(TreeTab.Item item) {
        if (!(item instanceof Table table)) {
            return false;
        }
        return isTableModified(table);
    }

    public boolean isTableModified(Table table) {
        if (table == null || !table.hasData()) return false;
        ensureActiveCalibrationCache();
        Calibration active = cachedActiveCal;
        Project project = getProject();
        if (active == null || project == null || !active.hasData() || StiRom.isStockReferenceCalibration(active)) {
            return false;
        }
        Boolean cached = modifiedCache.get(table);
        if (cached != null) {
            return cached;
        }
        Calibration baseline = findBaselineCalibration(project, active);
        if (baseline == null || baseline == active || !baseline.hasData()
                || !table.isVariantSupported(active) || !table.isVariantSupported(baseline)) {
            byte[] snap = initialCalibrationSnapshots.get(active);
            if (snap != null && table.isVariantSupported(active)) {
                boolean diffSnap = isTableDifferentFromSnapshot(table, active, snap);
                modifiedCache.put(table, diffSnap);
                return diffSnap;
            }
            modifiedCache.put(table, Boolean.FALSE);
            return false;
        }
        boolean diff = false;
        try {
            diff = !Arrays.equals(table.getData().readRawBytes(active), table.getData().readRawBytes(baseline));
            if (!diff) {
                for (Series axis : table.getAllAxes()) {
                    if (!Arrays.equals(axis.readRawBytes(active), axis.readRawBytes(baseline))) {
                        diff = true;
                        break;
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            diff = false;
        }
        modifiedCache.put(table, diff);
        return diff;
    }

    private static Calibration findBaselineCalibration(Project project, Calibration active) {
        Variant activeVar = active.getVariant();
        for (Calibration c : project.getCalibrations()) {
            if (c != null && c != active && StiRom.isStockReferenceCalibration(c)
                    && Objects.equals(c.getVariant(), activeVar)) {
                return c;
            }
        }
        for (Calibration c : project.getCalibrations()) {
            if (c != null && c != active && Objects.equals(c.getVariant(), activeVar)) {
                return c;
            }
        }
        return null;
    }

    private static boolean isTableDifferentFromSnapshot(Table table, Calibration active, byte[] snapshot) {
        try {
            if (seriesDiffersFromSnapshot(table.getData(), active, snapshot)) {
                return true;
            }
            for (Series axis : table.getAllAxes()) {
                if (seriesDiffersFromSnapshot(axis, active, snapshot)) {
                    return true;
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return false;
    }

    private static boolean seriesDiffersFromSnapshot(Series s, Calibration active, byte[] snapshot) throws IOException {
        Long offsetObj = s.getOffset(active);
        if (offsetObj == null) return false;
        int off = offsetObj.intValue();
        byte[] cur = s.readRawBytes(active);
        if (off < 0 || off + cur.length > snapshot.length) return false;
        for (int i = 0; i < cur.length; i++) {
            if (cur[i] != snapshot[off + i]) return true;
        }
        return false;
    }

    private void ensureActiveCalibrationCache() {
        Calibration current = getEditor().getCalibration();
        if (activeCalCacheValid && current == cachedActiveCal) {
            return;
        }
        cachedActiveCal = current;
        modifiedCache.clear();
        activeCalHasAtlasMod = false;
        activeCalHasSdf3 = false;
        if (current != null && current.hasData() && current.getVariant() != null) {
            try {
                byte[] rom = current.getSource().readFully();
                initialCalibrationSnapshots.computeIfAbsent(current, k -> rom.clone());
                String romId = current.getVariant().getName();
                activeCalHasAtlasMod = StiRom.isAtlasModV21Patched(rom, romId);
                activeCalHasSdf3 = StiSdFlexPatch.supports(romId) && StiSdFlexPatch.isPatched(rom, romId);
            } catch (IOException ignored) {
            }
        }
        activeCalCacheValid = true;
    }

    private void invalidateCalibrationCache() {
        activeCalCacheValid = false;
        modifiedCache.clear();
    }

    /** Called by {@link Editor#setDirty(boolean)} whenever table cells or undo/redo mutate calibration bytes. */
    public void onCalibrationDataModified() {
        invalidateCalibrationCache();
        if (modifiedOnlyCheck != null && modifiedOnlyCheck.isSelected()) {
            update();
        } else if (getTree() != null) {
            getTree().treeDidChange();
            getTree().repaint();
        }
    }

    @Override
    public List<TreeTab.Item> getItems() {
        syncFilterDefaults();
        ensureActiveCalibrationCache();
        List<TreeTab.Item> items = new ArrayList<>();
        boolean includeDtcs = showDtcsCheck != null && showDtcsCheck.isSelected();
        boolean includeFormats = showFormatsCheck != null && showFormatsCheck.isSelected();
        boolean onlyModified = modifiedOnlyCheck != null && modifiedOnlyCheck.isSelected();
        DimensionFilter dimFilter = dimensionFilterCombo != null
                ? (DimensionFilter) dimensionFilterCombo.getSelectedItem()
                : DimensionFilter.ALL;
        if (dimFilter == null) dimFilter = DimensionFilter.ALL;

        for (Table table : getProject().getTables()) {
            if (!includeDtcs && table.getName() != null && table.getName().startsWith("DTCs - ")) {
                continue;
            }
            if (!dimFilter.accepts(table)) {
                continue;
            }
            if (onlyModified && !isTableModified(table)) {
                continue;
            }
            items.add(table);
        }
        if (!onlyModified && dimFilter == DimensionFilter.ALL) {
            items.addAll(getProject().getParameters());
            if (includeFormats) {
                items.addAll(getProject().getScales());
            }
            items.addAll(getProject().getGraphModules());
        }
        return items;
    }

    private void syncFilterDefaults() {
        Project current = getProject();
        if (current != lastProject) {
            lastProject = current;
            defaultsAppliedForProject = false;
            initialCalibrationSnapshots.clear();
            invalidateCalibrationCache();
        }
        if (defaultsAppliedForProject || current == null || showFormatsCheck == null || showDtcsCheck == null) {
            return;
        }
        boolean isSti = current.getVariants().stream().anyMatch(StiRom::isSupported);
        showFormatsCheck.setSelected(!isSti);
        showDtcsCheck.setSelected(!isSti);
        defaultsAppliedForProject = true;
    }

    public JCheckBox getShowDtcsCheck() {
        return showDtcsCheck;
    }

    public JCheckBox getShowFormatsCheck() {
        return showFormatsCheck;
    }

    public JCheckBox getModifiedOnlyCheck() {
        return modifiedOnlyCheck;
    }

    public JComboBox<DimensionFilter> getDimensionFilterCombo() {
        return dimensionFilterCombo;
    }

    @Override
    public void openItem(TreeTab.Item item) {
        if (item instanceof Table table) {
            getEditor().openTable(table);
        } else if (item instanceof MemoryParameter parameter) {
            getEditor().openParameter(parameter);
        } else if (item instanceof Scale scale) {
            getEditor().openScale(scale);
        } else if (item instanceof GraphModule module) {
            getEditor().openGraph(module);
        }
    }

    @Override
    protected void preInitComponent(JPanel component) {
        super.preInitComponent(component);
    }

    @Override
    protected void initComponent(JPanel panel) {
        super.initComponent(panel);

        popupMenu = new ProjectTreePopupMenu(this);

        JPanel headerPanel = new JPanel(new BorderLayout(0, 2));
        headerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, new java.awt.Color(60, 64, 72)),
                BorderFactory.createEmptyBorder(4, 5, 4, 5)));

        // Top row: Dimension filter + Modified toggle (West) | Expand/Collapse buttons (East)
        JPanel topRow = new JPanel(new BorderLayout(4, 0));
        topRow.setOpaque(false);

        JPanel primaryFilters = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        primaryFilters.setOpaque(false);
        dimensionFilterCombo = new JComboBox<>(DimensionFilter.values());
        dimensionFilterCombo.setToolTipText("Filter Project Tree by table dimensionality (3D Maps, 2D Curves, or Scalars)");
        dimensionFilterCombo.setFocusable(false);
        dimensionFilterCombo.addActionListener(e -> update());

        modifiedOnlyCheck = new JCheckBox("Modified", false);
        modifiedOnlyCheck.setToolTipText("Show only tables modified relative to the stock/reference calibration");
        modifiedOnlyCheck.setFocusable(false);
        modifiedOnlyCheck.addActionListener(e -> update());

        primaryFilters.add(dimensionFilterCombo);
        primaryFilters.add(modifiedOnlyCheck);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        actions.setOpaque(false);
        JButton expandBtn = new JButton(Icons.get(CarbonIcons.EXPAND_ALL, getTextColor()));
        expandBtn.setToolTipText("Expand all folders");
        expandBtn.setFocusable(false);
        expandBtn.setMargin(new Insets(2, 4, 2, 4));
        expandBtn.addActionListener(e -> expandAll());

        JButton collapseBtn = new JButton(Icons.get(CarbonIcons.COLLAPSE_ALL, getTextColor()));
        collapseBtn.setToolTipText("Collapse all folders");
        collapseBtn.setFocusable(false);
        collapseBtn.setMargin(new Insets(2, 4, 2, 4));
        collapseBtn.addActionListener(e -> collapseAll());

        actions.add(expandBtn);
        actions.add(collapseBtn);

        topRow.add(primaryFilters, BorderLayout.WEST);
        topRow.add(actions, BorderLayout.EAST);

        // Bottom row: Secondary section toggles (DTCs & Formats)
        JPanel bottomRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        bottomRow.setOpaque(false);
        JLabel showLabel = new JLabel("Show:");
        showLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        showLabel.setFont(showLabel.getFont().deriveFont(11f));

        showDtcsCheck = new JCheckBox("Raw DTC Switches", false);
        showDtcsCheck.setFont(showDtcsCheck.getFont().deriveFont(11f));
        showDtcsCheck.setFocusable(false);
        showDtcsCheck.setToolTipText("Show raw DTC switch folders in the tree (dedicated editor: Calibration > DTC Checklist Editor...)");
        showDtcsCheck.addActionListener(e -> update());

        showFormatsCheck = new JCheckBox("Formats", false);
        showFormatsCheck.setFont(showFormatsCheck.getFont().deriveFont(11f));
        showFormatsCheck.setFocusable(false);
        showFormatsCheck.setToolTipText("Show underlying Scale/Format definitions under Formats");
        showFormatsCheck.addActionListener(e -> update());

        bottomRow.add(showLabel);
        bottomRow.add(showDtcsCheck);
        bottomRow.add(showFormatsCheck);

        headerPanel.add(topRow, BorderLayout.NORTH);
        headerPanel.add(bottomRow, BorderLayout.SOUTH);
        panel.add(headerPanel, BorderLayout.NORTH);

        syncFilterDefaults();
        update();
    }

    @Override
    protected JPopupMenu getPopupMenu(TreeNode node) {
        popupMenu.update();
        return popupMenu.getComponent();
    }

    public void renameFolder(TreeNode node) {
        if (node == null) {
            return;
        }

        List<Item> items = getItemsUnder(node);
        if (items.isEmpty()) {
            return;
        }

        String oldFolderName = getSelectedFolderName();
        String folderName = (String) Inputs.showRenameDialog(getEditor(),
                "Specify a new name", "Rename Folder", oldFolderName);

        if (folderName == null || folderName.isBlank()) {
            return;
        }

        items.forEach(item -> {
            if (item instanceof Table table) {
                String newName = table.getName().replaceFirst("^" + Pattern.quote(oldFolderName), folderName);
                table.setName(newName);
                getEditor().fireModelChange(Model.TABLE, ChangeType.MODIFIED);
            } else if (item instanceof MemoryParameter parameter) {
                String strippedOld = stripVirtualPrefix(oldFolderName, PARAMETERS_FOLDER_PREFIX);
                String strippedNew = stripVirtualPrefix(folderName, PARAMETERS_FOLDER_PREFIX);
                if (!strippedOld.equals("Parameters")) {
                    String newName = parameter.getName().replaceFirst("^" + Pattern.quote(strippedOld), strippedNew);
                    parameter.setName(newName);
                    getEditor().fireModelChange(Model.PARAMETER, ChangeType.MODIFIED);
                }
            } else if (item instanceof Scale scale) {
                String strippedOld = stripVirtualPrefix(oldFolderName, FORMATS_FOLDER_PREFIX);
                String strippedNew = stripVirtualPrefix(folderName, FORMATS_FOLDER_PREFIX);
                if (!strippedOld.equals("Formats")) {
                    String newName = scale.getName().replaceFirst("^" + Pattern.quote(strippedOld), strippedNew);
                    scale.setName(newName);
                    getEditor().fireModelChange(Model.FORMAT, ChangeType.MODIFIED);
                }
            } else if (item instanceof GraphModule module) {
                String strippedOld = stripVirtualPrefix(oldFolderName, GRAPHS_FOLDER_PREFIX);
                String strippedNew = stripVirtualPrefix(folderName, GRAPHS_FOLDER_PREFIX);
                if (!strippedOld.equals("Graphs")) {
                    String newName = module.getName().replaceFirst("^" + Pattern.quote(strippedOld), strippedNew);
                    module.setName(newName);
                    getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
                }
            }
        });
    }

    private static String stripVirtualPrefix(String folder, String prefix) {
        return folder.startsWith(prefix) ? folder.substring(prefix.length()) : folder;
    }

    public void renameItem(Item item) {
        if (item == null) {
            return;
        }

        String type;
        String oldName;

        if (item instanceof Table table) {
            type = "Table";
            oldName = table.getName();
        } else if (item instanceof MemoryParameter parameter) {
            type = "Parameter";
            oldName = parameter.getName();
        } else if (item instanceof Scale scale) {
            type = "Format";
            oldName = scale.getName();
        } else if (item instanceof GraphModule graphModule) {
            type = "Graph";
            oldName = graphModule.getName();
        } else {
            return;
        }

        String newName = (String) Inputs.showRenameDialog(getEditor(),
                "Specify a new name", "Rename " + type, oldName);

        if (newName == null || newName.isBlank() || oldName.equals(newName)) {
            return;
        }

        if (item instanceof Table table) {
            table.setName(newName);
            getEditor().fireModelChange(Model.TABLE, ChangeType.MODIFIED);
        } else if (item instanceof MemoryParameter parameter) {
            parameter.setName(newName);
            getEditor().fireModelChange(Model.PARAMETER, ChangeType.MODIFIED);
        } else if (item instanceof Scale scale) {
            scale.setName(newName);
            getEditor().fireModelChange(Model.FORMAT, ChangeType.MODIFIED);
        } else if (item instanceof GraphModule graphModule) {
            graphModule.setName(newName);
            getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
        }
    }

    public void deleteFolder(TreeNode node) {
        if (node == null || node instanceof TreeTab.LeafNode<?>) {
            return;
        }

        List<Item> items = getItemsUnder(node);
        if (items.isEmpty()) {
            return;
        }

        List<Window> openedWindows = new ArrayList<>();

        getItemsUnder(Table.class, node).stream()
                .flatMap(table -> getParent().getOpenWindows(table).stream())
                .forEach(openedWindows::add);

        getItemsUnder(MemoryParameter.class, node).stream()
                .flatMap(parameter -> getParent().getOpenWindows(parameter).stream())
                .forEach(openedWindows::add);

        if (!openedWindows.stream().allMatch(Window::close)) {
            return;
        }

        if (JOptionPane.showConfirmDialog(getParent(),
                "Are you sure you want to delete " + items.size() + " items(s)?",
                "Delete Folder",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return;
        }

        items.forEach(item -> {
            if (item instanceof Table table) {
                getParent().getProject().removeTable(table);
                Log.ui().log(Level.INFO, "Removed " + table.getName());
                getEditor().fireModelChange(Model.TABLE, ChangeType.REMOVED);
            } else if (item instanceof MemoryParameter parameter) {
                getParent().getProject().removeParameter(parameter);
                Log.ui().log(Level.INFO, "Removed " + parameter.getName());
                getEditor().fireModelChange(Model.PARAMETER, ChangeType.REMOVED);
            } else if (item instanceof Scale scale) {
                getParent().getProject().removeScale(scale);
                Log.ui().log(Level.INFO, "Removed " + scale.getName());
                getEditor().fireModelChange(Model.FORMAT, ChangeType.REMOVED);
            }
        });
    }

    public void define(TreePath selPath) {
        if (selPath == null) {
            return;
        }

        Object last = selPath.getLastPathComponent();
        if (last instanceof TreeTab.LeafNode<?> leafNode) {
            define(leafNode.getItem());
        }
    }

    public void define(Item item) {
        if (item instanceof Table table) {
            getParent().openTableDefinition(table);
        } else if (item instanceof MemoryParameter parameter) {
            getParent().openParameter(parameter);
        } else if (item instanceof Scale scale) {
            getParent().openScale(scale);
        } else if (item instanceof GraphModule module) {
            getParent().openGraph(module);
        }
    }

    public void defineCopy(TreePath selPath) {
        if (selPath == null) {
            return;
        }

        Object last = selPath.getLastPathComponent();
        if (last instanceof TreeTab.LeafNode<?> leafNode) {
            defineCopy(leafNode);
        }
    }

    public void defineCopy(LeafNode<?> leafNode) {
        Item item = leafNode.getItem();
        String type;
        String name;

        if (item instanceof Table table) {
            item = table.copy();
            type = "Table";
            name = table.getName();
        } else if (item instanceof MemoryParameter parameter) {
            item = parameter.copy();
            type = "Parameter";
            name = parameter.getName();
        } else if (item instanceof Scale scale) {
            item = scale.copy();
            type = "Format";
            name = scale.getName();
        } else {
            return;
        }

        String newName = (String) Inputs.showRenameDialog(getEditor(),
                "Specify a name", "Copy " + type, name + " (Copy)");

        if (newName == null || newName.isBlank()) {
            return;
        }

        if (item instanceof Table table) {
            table.setName(newName);
        } else if (item instanceof MemoryParameter parameter) {
            parameter.setName(newName);
        } else if (item instanceof Scale scale) {
            scale.setName(newName);
        }

        define(item);
    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        super.onModelChanged(model, changeType);
        invalidateCalibrationCache();

        if (model == Model.PROJECT) {
            syncFilterDefaults();
            update();
        } else if (model == Model.TABLE || model == Model.PARAMETER || model == Model.FORMAT || model == Model.GRAPH) {
            update();
        }
    }

    private String getSelectedFolderName() {
        TreeNode node = (TreeNode) getTree().getLastSelectedPathComponent();
        List<String> nodeNames = new ArrayList<>();
        while (node != null) {
            if (node == getTree().getModel().getRoot()) {
                break;
            }

            if (node instanceof DefaultMutableTreeNode) {
                nodeNames.addFirst(node.toString());
            }

            node = node.getParent();
        }

        return String.join(" - ", nodeNames);
    }

    public <T extends Item> T newItem(Class<T> type) {
        String name;
        String typeName;

        if (type.equals(Table.class)) {
            typeName = "Table";
        } else if (type.equals(MemoryParameter.class)) {
            typeName = "Parameter";
        } else if (type.equals(Scale.class)) {
            typeName = "Format";
        } else if (type.equals(GraphModule.class)) {
            typeName = "Graph";
        } else {
            throw new UnsupportedOperationException(type.getName());
        }

        name = "New " + typeName;
        String folderName = getSelectedFolderName();
        if (type.equals(MemoryParameter.class)) {
            folderName = stripVirtualPrefix(folderName, PARAMETERS_FOLDER_PREFIX);
            if (folderName.equals("Parameters")) folderName = "";
        } else if (type.equals(Scale.class)) {
            folderName = stripVirtualPrefix(folderName, FORMATS_FOLDER_PREFIX);
            if (folderName.equals("Formats")) folderName = "";
        } else if (type.equals(GraphModule.class)) {
            folderName = stripVirtualPrefix(folderName, GRAPHS_FOLDER_PREFIX);
            if (folderName.equals("Graphs")) folderName = "";
        }
        if (!folderName.isEmpty()) {
            name = folderName + " - " + name;
        }

        name = (String) Inputs.showRenameDialog(getEditor(), "Specify a name", "New " + typeName, name);

        if (name == null || name.isBlank()) {
            return null;
        }

        Item item;
        if (type.equals(Table.class)) {
            Table table = Table.builder()
                    .withName(name)
                    .withData(Series.builder()
                            .withAddress(getEditor().getDefaultMemoryAddress(MemoryType.CODE))
                            .withLength(1)
                            .withScale(Scale.getNone(DataFormat.UBYTE)))
                    .build();

            table.setup(getProject());

            item = table;
        } else if (type.equals(MemoryParameter.class)) {
            MemoryAddress address = getEditor().getDefaultMemoryAddress(MemoryType.CODE);
            item = MemoryParameter.builder()
                    .withName(name)
                    .withAddress(address)
                    .withScale(Scale.getNone(DataFormat.UBYTE))
                    .build();
        } else if (type.equals(Scale.class)) {
            Scale newScale = new Scale();
            newScale.setUnit(Unit.NONE);
            newScale.setFormat(DataFormat.UBYTE);
            newScale.setOperations(new ArrayList<>());
            newScale.setName(name);

            item = newScale;
        } else if (type.equals(GraphModule.class)) {
            GraphModule newGraph = new GraphModule();
            newGraph.setName(name);

            item = newGraph;

            getProject().addGraphModule(newGraph);
            getEditor().fireModelChange(Model.GRAPH, ChangeType.ADDED);
        } else {
            throw new UnsupportedOperationException(type.getName());
        }

        define(item);

        //noinspection unchecked
        return (T) item;
    }

    public void deleteItem(Item selectedItem) {
        String name;
        String typeName;
        if (selectedItem instanceof Table table) {
            typeName = "Table";
            name = table.getName();
        } else if (selectedItem instanceof MemoryParameter parameter) {
            typeName = "Parameter";
            name = parameter.getName();
        } else if (selectedItem instanceof Scale scale) {
            typeName = "Format";
            name = scale.getName();
        } else if (selectedItem instanceof GraphModule graph) {
            typeName = "Graph";
            name = graph.getName();
        } else {
            return;
        }

        if (JOptionPane.showConfirmDialog(getParent(),
                "Are you sure you want to delete " + name + "?",
                "Delete " + typeName,
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return;
        }

        if (selectedItem instanceof Table table) {
            getProject().removeTable(table);
            getEditor().fireModelChange(Model.TABLE, ChangeType.REMOVED);
        } else if (selectedItem instanceof MemoryParameter parameter) {
            getProject().removeParameter(parameter);
            getEditor().fireModelChange(Model.PARAMETER, ChangeType.REMOVED);
        } else if (selectedItem instanceof Scale scale) {
            getProject().removeScale(scale);
            getEditor().fireModelChange(Model.FORMAT, ChangeType.REMOVED);
        } else if (selectedItem instanceof GraphModule module) {
            getProject().removeGraphModule(module);
            getEditor().fireModelChange(Model.GRAPH, ChangeType.REMOVED);
        }
    }

    @Override
    public void onCalibrationChanged(Calibration oldCalibration, Calibration newCalibration) {
        invalidateCalibrationCache();
        update();
    }
}
