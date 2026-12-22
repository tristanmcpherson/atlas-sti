package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.model.*;
import com.google.gson.Gson;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Offline, full-image import for the USDM SH7058 STI. See /sti2013/ for definition sources. */
public final class Sti2013Rom {
    private static final int SIZE = 0x100000;

    private enum Revision {
        AE5L500V(0xDAD80, "8A12784007"),
        AE5L700V(0xDAD98, "8A12787107");

        final int idAddress;
        final byte[] ecuId;

        Revision(int idAddress, String ecuId) {
            this.idAddress = idAddress;
            this.ecuId = HexFormat.of().parseHex(ecuId);
        }

        int address(int addr500, int addr700) {
            return switch (this) {
                case AE5L500V -> addr500;
                case AE5L700V -> addr700;
            };
        }
    }

    // Ghidra also bundles Gson 2.9, so these must deserialize without Java record support.
    private static class Breakpoints {
        String name;
        Unit unit;
        int count, addr500, addr700;
    }

    private static class Definition {
        String name;
        Unit unit;
        DataFormat type;
        float scale, offset;
        Float numerator;
        int addr500, addr700;
        int descriptor500, descriptor700;
        Breakpoints x, y;

        // Check the ECU's own table header as well as the ROM IDs. A modified ROM
        // can keep the same IDs while moving a table or changing its dimensions.
        boolean matches(ByteBuffer image, Revision revision) {
            int kind = switch (type) {
                case FLOAT -> 0;
                case UBYTE -> 4;
                case USHORT -> 8;
                default -> throw new IllegalStateException("Unsupported STI format " + type);
            };
            image.position(revision.address(descriptor500, descriptor700));
            if (image.getShort() != x.count) return false;
            if (y == null) {
                return image.getShort() == (kind << 8)
                        && image.getInt() == revision.address(x.addr500, x.addr700)
                        && image.getInt() == revision.address(addr500, addr700);
            }
            return image.getShort() == y.count
                    && image.getInt() == revision.address(x.addr500, x.addr700)
                    && image.getInt() == revision.address(y.addr500, y.addr700)
                    && image.getInt() == revision.address(addr500, addr700)
                    && image.get() == kind;
        }
    }

    private Sti2013Rom() {}

    public static boolean isSupported(Variant variant) {
        return variant != null && supportsCalibration(variant.getName());
    }

    public static boolean supportsCalibration(String id) {
        return Arrays.stream(Revision.values()).anyMatch(r -> r.name().equals(id));
    }

    public static Project load(Path file) throws IOException {
        byte[] rom;
        try (var input = Files.newInputStream(file)) {
            rom = input.readNBytes(SIZE + 1);
        }
        if (rom.length != SIZE) {
            throw new IOException("Expected a raw 1,048,576-byte STI ROM (.bin or binary .hex).");
        }
        String id = new String(rom, 0x2004, 8, US_ASCII);
        Revision revision;
        try {
            revision = Revision.valueOf(id);
        } catch (IllegalArgumentException e) {
            throw new IOException("Unsupported calibration " + id.replaceAll("[^A-Za-z0-9]", "?")
                    + ". Expected AE5L500V or AE5L700V.");
        }
        if (!Arrays.equals(rom, revision.idAddress, revision.idAddress + revision.ecuId.length,
                revision.ecuId, 0, revision.ecuId.length)) {
            throw new IOException("The ECU ID does not match calibration " + id + ".");
        }

        MemorySection section = MemorySection.builder().withName("EJ257 SH7058 ROM")
                .withType(MemoryType.CODE).withByteOrder(MemoryByteOrder.BIG_ENDIAN)
                .withBaseAddress(0).withLength(SIZE).build();
        Variant variant = Variant.builder().withName(id).build();
        Calibration calibration = Calibration.builder().withName("2013 USDM STI " + id)
                .withVariant(variant).withSection(section).withReadOnly(true).build();
        calibration.setConfidential(true);
        calibration.updateSource(rom);

        // No live connection type or DI OS. Atlas stores the private image in the project folder.
        Project.Builder project = Project.builder().withSection(section).withVariant(variant)
                .withCalibration(calibration);
        Map<Unit, Scale> axes = new LinkedHashMap<>();
        var resource = Sti2013Rom.class.getResourceAsStream("/sti2013/maps.json");
        if (resource == null) {
            throw new IOException("Missing STI map definitions.");
        }
        try (var reader = new InputStreamReader(resource, UTF_8)) {
            ByteBuffer image = ByteBuffer.wrap(rom);
            for (Definition d : new Gson().fromJson(reader, Definition[].class)) {
                if (!d.matches(image, revision)) {
                    throw new IOException("Unexpected table layout for " + d.name + " in " + id + ".");
                }
                Scale.Builder scale = Scale.builder().withName(d.name).withUnit(d.unit).withFormat(d.type);
                if (d.scale != 1) scale.withOperation(ArithmeticOperation.MULTIPLY, d.scale);
                if (d.offset != 0) scale.withOperation(ArithmeticOperation.ADD, d.offset);
                if (d.numerator != null) scale.withOperation(ArithmeticOperation.INVERSE_DIVIDE, d.numerator);
                Scale dataScale = scale.build();
                project.withScales(dataScale);
                Table.Builder table = Table.builder().withName(d.name).withData(Series.builder()
                        .withName(d.name).withScale(dataScale)
                        .withAddress(section, variant, revision.address(d.addr500, d.addr700)));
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
                            .withLength(b.count).withAddress(section, variant, revision.address(b.addr500, b.addr700)));
                }
                project.withTable(table);
            }
        }
        Project result = project.build();
        for (Table table : result.getTables()) {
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
