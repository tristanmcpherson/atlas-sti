package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.model.*;
import com.google.gson.Gson;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalInt;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Offline 1 MiB STI images. The vehicle interface only uses the public ID descriptions. */
public final class StiRom {
    public static final int SIZE = 0x100000;
    public static final String CUSTOM_SDF3_PREFIX = "Custom Features - SDF3 - ";
    public static final String LEGACY_CUSTOM_SDF3_PREFIX = "Custom (SDF3): ";
    private static final Catalog CATALOG = readCatalog();
    private static final Map<String, String> LEGACY_TO_CURRENT_NAME = buildLegacyNameMap();

    // Plain classes keep compatibility with the Gson version bundled inside Ghidra.
    private static class Catalog {
        Map<String, Definition> tables;
        Map<String, Revision> revisions;
    }

    private static class Revision {
        int year, ecuOffset;
        String ecuId, sha256;
        boolean referenceOnly;
        Map<String, Layout> maps;
    }

    private static class Breakpoints {
        String name;
        Unit unit;
        Float scale;
        Float offset;

        float scaleValue() {
            return scale == null ? 1f : scale;
        }

        float offsetValue() {
            return offset == null ? 0f : offset;
        }
    }

    public record ExportSummary(Path path, String calibrationId, int activeBlocks, int updatedBlocks, String sha256) {}

    private static class Definition {
        String name;
        String legacyName;
        Unit unit;
        DataFormat type;
        float scale, offset;
        Float numerator;
        Integer descriptorKind;
        Breakpoints x, y;

        boolean isScalar() {
            return x == null && y == null;
        }
    }

    private static Map<String, String> buildLegacyNameMap() {
        Map<String, String> map = new LinkedHashMap<>();
        for (Definition d : CATALOG.tables.values()) {
            if (d.legacyName != null && d.name != null && !d.legacyName.equals(d.name)) {
                map.put(d.legacyName, d.name);
            }
        }
        return Map.copyOf(map);
    }

    // Each revision has its own addresses. Never apply a global displacement at runtime.
    private static class Layout {
        int descriptor, data, x, columns, y, rows;

        boolean matches(ByteBuffer image, Definition definition) {
            if (definition.isScalar()) {
                return descriptor == 0 && columns == 0 && rows == 0 && x == 0 && y == 0
                        && data > 0 && data + definition.type.getSize() <= SIZE;
            }
            int kind = definition.descriptorKind != null ? definition.descriptorKind : switch (definition.type) {
                case FLOAT -> 0;
                case UBYTE -> 4;
                case USHORT -> 8;
                default -> throw new IllegalArgumentException("Unsupported STI format");
            };
            boolean curve = definition.y == null;
            if (columns <= 0 || x <= 0 || x + 4L * columns > SIZE || data <= 0 ||
                    (curve ? rows != 0 || y != 0 : rows <= 0 || y <= 0 || y + 4L * rows > SIZE) ||
                    data + (long) columns * Math.max(1, rows) * definition.type.getSize() > SIZE ||
                    descriptor <= 0 || descriptor > SIZE - (curve ? 12 : 17)) return false;
            image.position(descriptor);
            if (image.getShort() != columns) return false;
            if (curve) {
                return image.getShort() == (kind << 8) && image.getInt() == x && image.getInt() == data;
            }
            return image.getShort() == rows && image.getInt() == x && image.getInt() == y
                    && image.getInt() == data && image.get() == kind;
        }
    }

    private StiRom() {}

    private static Catalog readCatalog() {
        var resource = StiRom.class.getResourceAsStream("/sti/catalog.json");
        if (resource == null) throw new IllegalStateException("Missing STI catalog");
        try (var reader = new InputStreamReader(resource, UTF_8)) {
            return new Gson().fromJson(reader, Catalog.class);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the STI catalog", e);
        }
    }

    public static boolean isSupported(Variant variant) {
        if (variant == null) return false;
        Revision revision = CATALOG.revisions.get(variant.getName());
        return revision != null && revision.maps != null;
    }

    public static boolean isReferenceOnly(Variant variant) {
        if (variant == null) return false;
        Revision revision = CATALOG.revisions.get(variant.getName());
        return revision != null && revision.referenceOnly;
    }

    /**
     * Returns true if {@code calibration} is an immutable stock reference image (persisted via
     * {@link Calibration#isStockReference()}). Never inspects mutable user-editable calibration names.
     */
    public static boolean isStockReferenceCalibration(Calibration calibration) {
        return calibration != null && Boolean.TRUE.equals(calibration.getStockReference());
    }

    /**
     * Returns true if {@code rom} matches the cataloged reference SHA-256 for {@code calibrationId}.
     */
    public static boolean matchesReferenceDigest(String calibrationId, byte[] rom) {
        if (calibrationId == null || rom == null || rom.length != SIZE) return false;
        Revision revision = CATALOG.revisions.get(calibrationId);
        return revision != null && revision.sha256 != null && sha256(rom).equals(revision.sha256);
    }

    /**
     * Migrates pre-existing saved STI projects (e.g. saved by commit 647ea0d) in place so they
     * receive the corrected H6 load-compensation mmHg->PSI X-axis scale and H7 min-base-enrichment
     * Coolant/Load axes without losing calibration bytes.
     */
    public static void migrateProjectDefinitions(Project project) {
        if (project == null || project.getTables() == null) return;
        boolean hasSti = project.getVariants().stream().anyMatch(StiRom::isSupported);
        if (!hasSti) return;

        Scale psiFromMmhg = null;
        Scale axisCelsius = null;
        Scale axisLoad = null;
        for (Scale s : project.getScales()) {
            if (s.getUnit() == Unit.CELSIUS && s.getFormat() == DataFormat.FLOAT && s.getOperations().isEmpty()) {
                axisCelsius = s;
            } else if (s.getUnit() == Unit.G_PER_REV && s.getFormat() == DataFormat.FLOAT && s.getOperations().isEmpty()) {
                axisLoad = s;
            }
        }

        for (Table table : project.getTables()) {
            String name = table.getName();
            if (name != null) {
                String renamed = LEGACY_TO_CURRENT_NAME.get(name);
                if (renamed == null && name.startsWith(LEGACY_CUSTOM_SDF3_PREFIX)) {
                    renamed = CUSTOM_SDF3_PREFIX + name.substring(LEGACY_CUSTOM_SDF3_PREFIX.length());
                }
                if (renamed != null) {
                    table.setName(renamed);
                    if (table.getData() != null && name.equals(table.getData().getName())) {
                        table.getData().setName(renamed);
                    }
                    name = renamed;
                }
            }
            if (catalogTableName("loadCompCruise").equals(name)
                    || catalogTableName("loadCompPower").equals(name)) {
                Series x = table.getSeries(Axis.X);
                if (x != null && x.getScale() != null && x.getScale().getUnit() == Unit.PSI
                        && x.getScale().getOperations().isEmpty()) {
                    if (psiFromMmhg == null) {
                        psiFromMmhg = Scale.builder()
                                .withName("Axis Manifold pressure (psi rel)")
                                .withUnit(Unit.PSI)
                                .withFormat(DataFormat.FLOAT)
                                .withOperation(ArithmeticOperation.MULTIPLY, 0.01933677f)
                                .withOperation(ArithmeticOperation.ADD, -14.6959452f)
                                .build();
                        project.addScale(psiFromMmhg);
                    }
                    x.setScale(psiFromMmhg);
                }
            } else if (catalogTableName("minBaseEnrichCruise").equals(name)
                    || catalogTableName("minBaseEnrichPower").equals(name)) {
                Series x = table.getSeries(Axis.X);
                Series y = table.getSeries(Axis.Y);
                if (x != null && y != null && x.getUnit() == Unit.G_PER_REV && y.getUnit() == Unit.RPM) {
                    if (axisCelsius == null) {
                        axisCelsius = Scale.builder().withName("Axis CELSIUS")
                                .withUnit(Unit.CELSIUS).withFormat(DataFormat.FLOAT).build();
                        project.addScale(axisCelsius);
                    }
                    if (axisLoad == null) {
                        axisLoad = Scale.builder().withName("Axis G_PER_REV")
                                .withUnit(Unit.G_PER_REV).withFormat(DataFormat.FLOAT).build();
                        project.addScale(axisLoad);
                    }
                    x.setName("Coolant temperature");
                    x.setScale(axisCelsius);
                    y.setName("Engine load");
                    y.setScale(axisLoad);
                }
            }
        }
        for (Calibration cal : project.getCalibrations()) {
            try {
                if (cal != null && cal.hasData() && isSupported(cal.getVariant())) {
                    syncCustomPatchTables(project, cal);
                }
            } catch (IOException ignored) {
                // Keep project migration resilient if a calibration source is unreadable.
            }
        }
    }

    /**
     * Returns the catalog display name for a table key (e.g. {@code "mafSensorFaultLow"}), or null.
     */
    public static String catalogTableName(String key) {
        Definition d = CATALOG.tables.get(key);
        return d != null ? d.name : null;
    }

    /**
     * Returns the legacy flat display name for a catalog table key before folder organization, or null.
     */
    public static String catalogTableLegacyName(String key) {
        Definition d = CATALOG.tables.get(key);
        if (d == null) return null;
        return d.legacyName != null ? d.legacyName : d.name;
    }

    /**
     * Returns all catalog keys matching DTC switches ({@code dtcP*}) present in {@code romId}.
     */
    public static java.util.List<String> catalogDtcKeys(String romId) {
        Revision rev = CATALOG.revisions.get(romId);
        if (rev == null || rev.maps == null) return java.util.List.of();
        return rev.maps.keySet().stream().filter(k -> k.startsWith("dtcP")).toList();
    }

    /**
     * Returns the data address of {@code key} in {@code romId}, or {@code -1} if undefined.
     */
    public static int catalogTableAddress(String romId, String key) {
        Revision rev = CATALOG.revisions.get(romId);
        if (rev == null || rev.maps == null) return -1;
        Layout layout = rev.maps.get(key);
        return layout != null ? layout.data : -1;
    }

    /**
     * Returns the number of cells (elements) for {@code key} in {@code romId}, or {@code 0} if undefined.
     */
    public static int catalogTableLength(String romId, String key) {
        Revision rev = CATALOG.revisions.get(romId);
        Definition def = CATALOG.tables.get(key);
        if (rev == null || rev.maps == null || def == null) return 0;
        Layout layout = rev.maps.get(key);
        if (layout == null) return 0;
        if (def.isScalar()) return 1;
        return Math.max(1, layout.columns) * Math.max(1, layout.rows);
    }

    /**
     * Synchronizes native Atlas {@link Table} definitions for the {@code SDF3} v3 custom patch
     * (16x16 Speed Density VE, 16x16 Flex Spark Adder, and 10 config scalars) inside {@code project}.
     * Adds missing custom tables when any calibration in {@code project} (or {@code calibration})
     * has {@code SDF3} installed; removes them cleanly if none do.
     *
     * @return number of custom {@code SDF3} tables present in {@code project} after sync.
     */
    public static int syncCustomPatchTables(Project project, Calibration calibration) throws IOException {
        if (project == null) return 0;
        Variant variant = calibration != null ? calibration.getVariant() : null;
        MemorySection section = calibration != null ? calibration.getSection() : null;
        if (variant == null && !project.getVariants().isEmpty()) {
            variant = project.getVariants().getFirst();
        }
        if (section == null && !project.getSections().isEmpty()) {
            section = project.getSections().getFirst();
        }
        if (variant == null || section == null || !StiSdFlexPatch.supports(variant.getName())) {
            return 0;
        }

        String romId = variant.getName();
        boolean anyPatched = false;
        if (calibration != null && calibration.hasData()) {
            byte[] bytes = calibration.getSource().readFully();
            if (StiSdFlexPatch.isPatched(bytes, romId)) anyPatched = true;
        }
        if (!anyPatched) {
            for (Calibration c : project.getCalibrations()) {
                if (c != null && c.hasData() && c.getVariant() != null
                        && romId.equals(c.getVariant().getName())
                        && StiSdFlexPatch.isPatched(c.getSource().readFully(), romId)) {
                    anyPatched = true;
                    break;
                }
            }
        }

        if (!anyPatched) {
            java.util.List<Table> toRemove = project.getTables().stream()
                    .filter(t -> t.getName() != null && (t.getName().startsWith(CUSTOM_SDF3_PREFIX)
                            || t.getName().startsWith(LEGACY_CUSTOM_SDF3_PREFIX)))
                    .toList();
            for (Table t : toRemove) {
                project.removeTable(t);
            }
            return 0;
        }

        StiSdFlexPatch.RevisionProfile prof = StiSdFlexPatch.profile(romId);
        int base = prof.patchBase();
        int cfg = base + StiSdFlexPatch.OFF_CONFIG;

        Scale axisMapKpa = findOrAddScale(project, "Axis Custom SDF3 MAP (kPa)", Unit.KPA, DataFormat.FLOAT, 1f, 0f);
        Scale axisRpm = findOrAddScale(project, "Axis Custom SDF3 RPM", Unit.RPM, DataFormat.FLOAT, 1f, 0f);
        Scale psiFromMmhg = findOrAddScale(project, "Custom SDF3 Boost (psi rel)",
                Unit.PSI, DataFormat.FLOAT, 0.01933677f, -14.6959452f);

        ensureCustom3dTable(project, section, variant,
                CUSTOM_SDF3_PREFIX + "Speed Density VE (16x16)",
                findOrAddScale(project, "Custom SDF3 VE (%)", Unit.PERCENT, DataFormat.FLOAT, 1f, 0f),
                base + StiSdFlexPatch.OFF_VE_TABLE,
                "Manifold pressure", axisMapKpa, base + StiSdFlexPatch.OFF_MAP_AXIS, 16,
                "Engine speed", axisRpm, base + StiSdFlexPatch.OFF_RPM_AXIS, 16);

        ensureCustom3dTable(project, section, variant,
                CUSTOM_SDF3_PREFIX + "Flex Fuel Spark Adder (16x16)",
                findOrAddScale(project, "Custom SDF3 Spark Adder (deg)", Unit.DEGREES, DataFormat.FLOAT, 1f, 0f),
                base + StiSdFlexPatch.OFF_FLEX_SPARK,
                "Manifold pressure", axisMapKpa, base + StiSdFlexPatch.OFF_MAP_AXIS, 16,
                "Engine speed", axisRpm, base + StiSdFlexPatch.OFF_RPM_AXIS, 16);

        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "SD Airflow Constant (k_sd)",
                findOrAddScale(project, "Custom SDF3 Raw Float", Unit.NONE, DataFormat.FLOAT, 1f, 0f),
                cfg + 0x18);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "D11 FP Safety Boost Gate",
                findOrAddScale(project, "Custom SDF3 Pressure (kPa)", Unit.KPA, DataFormat.FLOAT, 1f, 0f),
                cfg + 0x1C);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "D11 Min Diff Fuel Pressure",
                findOrAddScale(project, "Custom SDF3 Pressure (kPa)", Unit.KPA, DataFormat.FLOAT, 1f, 0f),
                cfg + 0x20);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "D11 FP Safety Min RPM",
                findOrAddScale(project, "Custom SDF3 RPM", Unit.RPM, DataFormat.FLOAT, 1f, 0f),
                cfg + 0x24);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "Overboost Fuel Cut",
                findOrAddScale(project, "Custom SDF3 Pressure (kPa)", Unit.KPA, DataFormat.FLOAT, 1f, 0f),
                cfg + 0x28);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "Feature Enable Bitmask",
                findOrAddScale(project, "Custom SDF3 Bitmask", Unit.NONE, DataFormat.UINT, 1f, 0f),
                cfg + 0x2C);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "D11 FP Debounce Ticks",
                findOrAddScale(project, "Custom SDF3 Ticks", Unit.NONE, DataFormat.UINT, 1f, 0f),
                cfg + 0x30);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "E10 Pump-Gas Boost Cap",
                psiFromMmhg,
                cfg + 0x40);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "E80 Flex Boost Cap",
                psiFromMmhg,
                cfg + 0x44);
        ensureCustomScalar(project, section, variant,
                CUSTOM_SDF3_PREFIX + "D11 FP Cut Target Boost",
                psiFromMmhg,
                cfg + 0x48);

        return (int) project.getTables().stream()
                .filter(t -> t.getName() != null && t.getName().startsWith(CUSTOM_SDF3_PREFIX))
                .count();
    }

    private static Scale findOrAddScale(Project project, String name, Unit unit, DataFormat format,
                                        float mult, float add) {
        for (Scale s : project.getScales()) {
            if (name.equals(s.getName()) && s.getUnit() == unit && s.getFormat() == format) {
                return s;
            }
        }
        Scale.Builder sb = Scale.builder().withName(name).withUnit(unit).withFormat(format);
        if (mult != 1f) sb.withOperation(ArithmeticOperation.MULTIPLY, mult);
        if (add != 0f) sb.withOperation(ArithmeticOperation.ADD, add);
        Scale created = sb.build();
        project.addScale(created);
        return created;
    }

    private static boolean hasTableNamed(Project project, String name) {
        return project.getTables().stream().anyMatch(t -> name.equals(t.getName()));
    }

    private static void ensureCustomScalar(Project project, MemorySection section, Variant variant,
                                           String name, Scale scale, int dataAddr) {
        if (hasTableNamed(project, name)) return;
        Table table = Table.builder()
                .withName(name)
                .withData(Series.builder().withName(name).withScale(scale).withAddress(section, variant, dataAddr))
                .build();
        project.addTable(table);
    }

    private static void ensureCustom3dTable(Project project, MemorySection section, Variant variant,
                                            String name, Scale dataScale, int dataAddr,
                                            String xName, Scale xScale, int xAddr, int cols,
                                            String yName, Scale yScale, int yAddr, int rows) {
        if (hasTableNamed(project, name)) return;
        Table table = Table.builder()
                .withName(name)
                .withData(Series.builder().withName(name).withScale(dataScale).withAddress(section, variant, dataAddr))
                .withAxis(Axis.X, Series.builder().withName(xName).withScale(xScale).withLength(cols)
                        .withAddress(section, variant, xAddr))
                .withAxis(Axis.Y, Series.builder().withName(yName).withScale(yScale).withLength(rows)
                        .withAddress(section, variant, yAddr))
                .build();
        project.addTable(table);
    }

    public static String describe(String id) {
        Revision revision = CATALOG.revisions.get(id);
        if (revision == null) return "Unknown ID";
        String model = revision.year + " USDM STI" + (id.endsWith("W") ? " Type RA" : "");
        if (revision.maps == null) return model + " / ID only";
        return model + " / " + (revision.referenceOnly ? "reference file only" : "offline definition");
    }

    /**
     * Returns the shared warm idle target (RPM) for an unmodified 2013/2015 USDM STI reference
     * image whose SHA-256 matches the catalog entry, or empty otherwise.
     */
    public static OptionalInt warmIdleReference(Calibration calibration) throws IOException {
        if (calibration == null || !calibration.hasData() || !isSupported(calibration.getVariant())) {
            return OptionalInt.empty();
        }
        Revision revision = CATALOG.revisions.get(calibration.getVariant().getName());
        if (revision == null || (revision.year != 2013 && revision.year != 2015) || revision.maps == null) {
            return OptionalInt.empty();
        }
        byte[] raw = calibration.getSource().readFully();
        if (raw.length != SIZE || !sha256(raw).equals(revision.sha256)) {
            return OptionalInt.empty();
        }
        Layout idleA = revision.maps.get("idleA");
        Layout idleB = revision.maps.get("idleB");
        Definition defA = CATALOG.tables.get("idleA");
        if (idleA == null || idleB == null || defA == null || idleA.columns <= 0) {
            return OptionalInt.empty();
        }
        ByteBuffer buf = ByteBuffer.wrap(raw);
        int warmIdx = idleA.columns - 1;
        for (int i = 0; i < idleA.columns; i++) {
            float ect = buf.getFloat(idleA.x + i * 4);
            if (ect >= 80f) {
                warmIdx = i;
                break;
            }
        }
        int rpmA = Math.round((buf.getShort(idleA.data + warmIdx * 2) & 0xFFFF) * defA.scale + defA.offset);
        int rpmB = Math.round((buf.getShort(idleB.data + warmIdx * 2) & 0xFFFF) * defA.scale + defA.offset);
        return rpmA == rpmB ? OptionalInt.of(rpmA) : OptionalInt.empty();
    }

    /**
     * Extracts the full NUL-terminated ASCII calibration ID at {@code 0x2004..0x2014}
     * (handles both 8-char 2013–2018 IDs and 11-char 2019–2021 IDs like {@code AE5Z800A00G}).
     */
    public static String extractCalibrationId(byte[] rom) {
        if (rom == null || rom.length < 0x2014) return "";
        int end = 0x2004;
        while (end < 0x2014 && rom[end] != 0) {
            int b = rom[end] & 0xFF;
            if (b < 0x20 || b > 0x7E) return "";
            end++;
        }
        if (end == 0x2004) return "";
        return new String(rom, 0x2004, end - 0x2004, US_ASCII).strip();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Project load(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            return read(input);
        }
    }

    public static Project read(InputStream input) throws IOException {
        byte[] rom = input.readNBytes(SIZE + 1);
        return buildProject(rom, null, false);
    }

    /**
     * Validates a 1 MiB STI ROM image against the catalog (calibration ID, ECU ID, descriptors,
     * finite raw and scaled cells, positive inverse-scaled domains, and monotonic axes).
     * When {@code allowModifiedReference} is true, derived tuning copies of reference-only
     * revisions are structurally validated without requiring the stock SHA-256.
     */
    public static String validateImage(byte[] rom, String expectedId, boolean allowModifiedReference) throws IOException {
        Project checked = buildProject(rom, expectedId, allowModifiedReference);
        return checked.getCalibrations().getFirst().getVariant().getName();
    }

    /**
     * Creates an editable derived copy of an STI calibration inside {@code project}, keeping the
     * source calibration intact (and stock read-only).
     */
    public static Calibration createEditableCopy(Project project, Calibration source, String name) throws IOException {
        if (project == null || source == null || !isSupported(source.getVariant())) {
            throw new IOException("Select a supported STI calibration before creating an editable copy.");
        }
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new IOException("Enter a name for the editable tuning calibration.");
        }
        byte[] copy = source.getSource().readFully().clone();
        validateImage(copy, source.getVariant().getName(), true);
        Calibration editable = Calibration.builder()
                .withName(trimmed)
                .withVariant(source.getVariant())
                .withSection(source.getSection())
                .withReadOnly(false)
                .build();
        editable.setStockReference(false);
        editable.setConfidential(true);
        editable.updateSource(copy);
        project.addCalibration(editable);
        return editable;
    }

    /**
     * Validates an STI calibration, recalculates all 12 SH7058 checksum blocks at {@code 0x0FFB80},
     * verifies the complete checksum table layout, writes via a sibling temp file with readback
     * verification, and publishes without overwriting an existing destination.
     */
    public static ExportSummary exportBin(Calibration calibration, Path destination) throws IOException {
        return exportBin(calibration, destination, false);
    }

    /**
     * Same as {@link #exportBin(Calibration, Path)}, with an explicit {@code allowOverwrite} policy.
     * Refuses to overwrite an existing file when {@code allowOverwrite} is false, and publishes
     * through a sibling temporary file + readback SHA-256 verification before renaming.
     */
    public static ExportSummary exportBin(Calibration calibration, Path destination, boolean allowOverwrite) throws IOException {
        if (calibration == null || !isSupported(calibration.getVariant())) {
            throw new IOException("Active calibration is not a supported STI ROM.");
        }
        if (destination == null) {
            throw new IOException("Destination path is required.");
        }
        Path normalized = destination.toAbsolutePath().normalize();
        if (!allowOverwrite && Files.exists(normalized)) {
            throw new FileAlreadyExistsException(normalized.toString());
        }
        byte[] raw = calibration.getSource().readFully();
        boolean stockRef = isStockReferenceCalibration(calibration);
        String id = validateImage(raw, calibration.getVariant().getName(), !stockRef);
        if (stockRef && !matchesReferenceDigest(id, raw)) {
            throw new IOException("Stock reference image digest mismatch; export aborted.");
        }
        StiChecksum.UpdateResult updated = StiChecksum.update(raw);
        if (!updated.report().valid()) {
            throw new IOException("Checksum verification failed; export aborted.");
        }
        byte[] image = updated.image();
        String expectedSha = sha256(image);

        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tempFile = Files.createTempFile(parent != null ? parent : Path.of("."), ".sti-export-", ".tmp");
        try {
            Files.write(tempFile, image, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            byte[] readback = Files.readAllBytes(tempFile);
            if (readback.length != SIZE || !sha256(readback).equals(expectedSha)) {
                throw new IOException("Export readback verification failed; destination untouched.");
            }
            if (!allowOverwrite) {
                if (Files.exists(normalized)) {
                    throw new FileAlreadyExistsException(normalized.toString());
                }
                Files.move(tempFile, normalized);
            } else {
                try {
                    Files.move(tempFile, normalized, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tempFile, normalized, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } finally {
            Files.deleteIfExists(tempFile);
        }

        return new ExportSummary(
                normalized,
                id,
                updated.report().activeBlocks(),
                updated.updatedBlocks(),
                expectedSha);
    }

    private static Project buildProject(byte[] rom, String expectedId, boolean allowModifiedReference) throws IOException {
        if (rom.length != SIZE) {
            throw new IOException("Expected a raw 1,048,576-byte STI ROM (.bin or binary .hex).");
        }
        // Some later CIDs are 11 characters. An 8-character prefix must not select a layout.
        int end = 0x2004;
        while (end < 0x2014 && rom[end] != 0) end++;
        String id = new String(rom, 0x2004, end - 0x2004, US_ASCII);
        if (expectedId != null && !id.equals(expectedId)) {
            throw new IOException("Project calibration ID does not match the saved STI image.");
        }
        Revision revision = CATALOG.revisions.get(id);
        if (revision == null) {
            throw new IOException("Unknown full STI calibration ID " + id.replaceAll("[^A-Za-z0-9]", "?")
                    + ". No maps loaded.");
        }
        if (revision.maps == null) {
            throw new IOException(id + " is known for identification only. No verified layout for this revision.");
        }
        byte[] expectedEcu = HexFormat.of().parseHex(revision.ecuId);
        if (!Arrays.equals(rom, revision.ecuOffset, revision.ecuOffset + expectedEcu.length,
                expectedEcu, 0, expectedEcu.length)) {
            throw new IOException("The ECU ID does not match calibration " + id + ".");
        }
        if (revision.referenceOnly && !allowModifiedReference && !sha256(rom).equals(revision.sha256)) {
            throw new IOException(id + " has a comparison layout for one exact reference image only."
                    + " This file differs. No maps loaded.");
        }

        MemorySection section = MemorySection.builder().withName("EJ257 SH7058 ROM")
                .withType(MemoryType.CODE).withByteOrder(MemoryByteOrder.BIG_ENDIAN)
                .withBaseAddress(0).withLength(SIZE).build();
        Variant variant = Variant.builder().withName(id).build();
        boolean exactReference = sha256(rom).equals(revision.sha256);
        String labelSuffix = revision.referenceOnly ? " (reference only)"
                : (exactReference ? "" : " (modified import)");
        Calibration calibration = Calibration.builder().withName(revision.year + " USDM STI " + id + labelSuffix)
                .withVariant(variant).withSection(section).withReadOnly(exactReference).build();
        calibration.setStockReference(exactReference);
        calibration.setConfidential(true);
        calibration.updateSource(rom);

        // No live connection type or DI OS. Atlas stores the private image in the project folder.
        Project.Builder project = Project.builder().withSection(section).withVariant(variant)
                .withCalibration(calibration);
        Map<String, Scale> axes = new LinkedHashMap<>();
        ByteBuffer image = ByteBuffer.wrap(rom);
        for (var entry : revision.maps.entrySet()) {
            Definition d = CATALOG.tables.get(entry.getKey());
            Layout layout = entry.getValue();
            if (d == null || !layout.matches(image, d)) {
                throw new IOException("Unexpected table layout for " + entry.getKey() + " in " + id + ".");
            }
            String scaleLabel = d.legacyName != null ? d.legacyName : d.name;
            Scale.Builder scale = Scale.builder().withName(scaleLabel).withUnit(d.unit).withFormat(d.type);
            if (d.scale != 1) scale.withOperation(ArithmeticOperation.MULTIPLY, d.scale);
            if (d.offset != 0) scale.withOperation(ArithmeticOperation.ADD, d.offset);
            if (d.numerator != null) scale.withOperation(ArithmeticOperation.INVERSE_DIVIDE, d.numerator);
            Scale dataScale = scale.build();
            project.withScales(dataScale);
            Table.Builder table = Table.builder().withName(d.name).withData(Series.builder()
                    .withName(d.name).withScale(dataScale)
                    .withAddress(section, variant, layout.data));
            for (Axis axis : new Axis[]{Axis.X, Axis.Y}) {
                Breakpoints b = axis == Axis.X ? d.x : d.y;
                if (b == null) continue;
                float axisScaleFactor = b.scaleValue();
                float axisOffsetValue = b.offsetValue();
                String axisKey = b.unit.name() + "|" + axisScaleFactor + "|" + axisOffsetValue;
                Scale axisScale = axes.computeIfAbsent(axisKey, key -> {
                    String scaleName = (axisScaleFactor == 1f && axisOffsetValue == 0f)
                            ? "Axis " + b.unit.name()
                            : "Axis " + b.name;
                    Scale.Builder sb = Scale.builder().withName(scaleName).withUnit(b.unit)
                            .withFormat(DataFormat.FLOAT);
                    if (axisScaleFactor != 1f) sb.withOperation(ArithmeticOperation.MULTIPLY, axisScaleFactor);
                    if (axisOffsetValue != 0f) sb.withOperation(ArithmeticOperation.ADD, axisOffsetValue);
                    Scale s = sb.build();
                    project.withScales(s);
                    return s;
                });
                table.withAxis(axis, Series.builder().withName(b.name).withScale(axisScale)
                        .withLength(axis == Axis.X ? layout.columns : layout.rows)
                        .withAddress(section, variant, axis == Axis.X ? layout.x : layout.y));
            }
            project.withTable(table);
        }
        Project result = project.build();
        syncCustomPatchTables(result, calibration);
        for (Table table : result.getTables()) {
            Series dataSeries = table.getData();
            boolean hasInverse = dataSeries.getScale().getOperations().stream()
                    .anyMatch(op -> op.getOperation() == ArithmeticOperation.INVERSE_DIVIDE);
            for (int i = 0; i < dataSeries.getLength(); i++) {
                float rawVal = dataSeries.getAddress().read(calibration, i, dataSeries.getFormat());
                if (!Float.isFinite(rawVal)) {
                    throw new IOException("Nonfinite raw data in " + table.getName() + ".");
                }
                if (hasInverse && dataSeries.getFormat() == DataFormat.FLOAT && rawVal <= 0f) {
                    throw new IOException("Non-positive raw float in inverse-scaled " + table.getName() + ".");
                }
                float cell = dataSeries.get(calibration, i);
                if (!Float.isFinite(cell) || (hasInverse && cell <= 0f)) {
                    throw new IOException("Nonfinite or invalid data in " + table.getName() + ".");
                }
            }
            for (Series axis : table.getAllAxes()) {
                float previous = Float.NEGATIVE_INFINITY;
                for (int i = 0; i < axis.getLength(); i++) {
                    float rawAxis = axis.getAddress().read(calibration, i, axis.getFormat());
                    if (!Float.isFinite(rawAxis)) {
                        throw new IOException("Nonfinite raw " + axis.getName() + " axis in " + table.getName() + ".");
                    }
                    float value = axis.get(calibration, i);
                    if (!Float.isFinite(value) || value <= previous) {
                        throw new IOException("Invalid " + axis.getName() + " axis in " + table.getName()
                                + ". Check that this is a complete ROM with the original table layout.");
                    }
                    previous = value;
                }
            }
        }
        return result;
    }
}
