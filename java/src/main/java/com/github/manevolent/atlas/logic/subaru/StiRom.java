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
    private static final Catalog CATALOG = readCatalog();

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
            if ("Engine load compensation (cruise)".equals(name)
                    || "Engine load compensation (non-cruise)".equals(name)) {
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
            } else if ("Min primary base enrichment 1 (cruise)".equals(name)
                    || "Min primary base enrichment 1 (non-cruise)".equals(name)) {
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
                .withVariant(variant).withSection(section).withReadOnly(true).build();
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
            Scale.Builder scale = Scale.builder().withName(d.name).withUnit(d.unit).withFormat(d.type);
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
