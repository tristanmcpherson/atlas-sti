package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.model.*;
import com.google.gson.Gson;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Offline 1 MiB STI images. The vehicle interface only uses the public ID descriptions. */
public final class StiRom {
    private static final int SIZE = 0x100000;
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

    public static String describe(String id) {
        Revision revision = CATALOG.revisions.get(id);
        if (revision == null) return "Unknown ID";
        String model = revision.year + " USDM STI" + (id.endsWith("W") ? " Type RA" : "");
        if (revision.maps == null) return model + " / ID only";
        return model + " / " + (revision.referenceOnly ? "reference file only" : "offline definition");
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
     * finite cells, and monotonic axes). When {@code allowModifiedReference} is true, edited
     * tuning copies of reference-only revisions are structurally validated without requiring the
     * stock SHA-256.
     */
    public static String validateImage(byte[] rom, String expectedId, boolean allowModifiedReference) throws IOException {
        Project checked = buildProject(rom, expectedId, allowModifiedReference);
        return checked.getCalibrations().getFirst().getVariant().getName();
    }

    /**
     * Creates an editable copy of an STI calibration inside {@code project}, keeping the source
     * calibration intact (and read-only if it was stock).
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
        editable.setConfidential(true);
        editable.updateSource(copy);
        project.addCalibration(editable);
        return editable;
    }

    /**
     * Validates an STI calibration, recalculates all SH7058 checksum blocks at {@code 0x0FFB80},
     * re-verifies every block, and writes a flash-ready 1,048,576-byte raw binary image.
     */
    public static ExportSummary exportBin(Calibration calibration, Path destination) throws IOException {
        if (calibration == null || !isSupported(calibration.getVariant())) {
            throw new IOException("Active calibration is not a supported STI ROM.");
        }
        byte[] raw = calibration.getSource().readFully();
        String id = validateImage(raw, calibration.getVariant().getName(), true);
        StiChecksum.UpdateResult updated = StiChecksum.update(raw);
        if (!updated.report().valid()) {
            throw new IOException("Checksum verification failed; export aborted.");
        }
        Files.write(destination, updated.image());
        return new ExportSummary(
                destination,
                id,
                updated.report().activeBlocks(),
                updated.updatedBlocks(),
                sha256(updated.image()));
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
        Calibration calibration = Calibration.builder().withName(revision.year + " USDM STI " + id
                        + (revision.referenceOnly ? " (reference only)" : ""))
                .withVariant(variant).withSection(section).withReadOnly(true).build();
        calibration.setConfidential(true);
        calibration.updateSource(rom);

        // No live connection type or DI OS. Atlas stores the private image in the project folder.
        Project.Builder project = Project.builder().withSection(section).withVariant(variant)
                .withCalibration(calibration);
        Map<Unit, Scale> axes = new LinkedHashMap<>();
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
                Scale axisScale = axes.computeIfAbsent(b.unit, unit -> {
                    Scale s = Scale.builder().withName("Axis " + unit.name()).withUnit(unit)
                            .withFormat(DataFormat.FLOAT).build();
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
            for (float cell : table.getData().getAll(calibration)) {
                if (!Float.isFinite(cell)) throw new IOException("Nonfinite data in " + table.getName() + ".");
            }
            for (Series axis : table.getAllAxes()) {
                float previous = Float.NEGATIVE_INFINITY;
                for (int i = 0; i < axis.getLength(); i++) {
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
