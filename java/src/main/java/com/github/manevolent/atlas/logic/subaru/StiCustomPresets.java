package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Project;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Declarative multi-table conversion presets ("wizards") for USDM STI calibrations.
 * Each preset produces a structured before/after diff preview and applies atomically with
 * automatic SH7058 12-block checksum recomputation and SDF3 custom table synchronization.
 */
public final class StiCustomPresets {

    public enum Preset {
        MAF_LESS_SPEED_DENSITY(
                "MAF-less Speed Density Setup",
                "Installs SDF3 v3 quad-hook patch (if supported & not yet installed), widens MAF voltage fault "
                        + "bounds to 0.00–5.00 V (prevents unplugged-MAF failsafe bypass), disables MAF DTCs "
                        + "(P0101–P0103), and zeroes MAF airbox Load Compensation & CL->OL throttle delay."
        ),
        OPEN_LOOP_NO_FRONT_O2(
                "Full-Time Open Loop (No Front O2)",
                "Forces full-time Open Loop (Min Active POL Enrichment = -0.01, CL->OL Delay = 0), locks "
                        + "A/F #1 & A/F #3 correction/learning limits to 0.0%, disables all 15 Front O2 DTCs "
                        + "(P0030–P219A), and preserves P2432/P2433 = 1 for retained secondary-air baro sensor."
        ),
        SINGLE_PUMP_20PSI_SAFE(
                "Single-Pump 20 psi Spring Safe Mode",
                "Zeroes Initial & Max WGDC (0% = wastegate spring pressure), forces Fuel Pump Duty Low & Medium "
                        + "to 100%, and (if SDF3 is installed) caps E10 & E80 target boost to 20.0 psi (1793 mmHg)."
        );

        public final String title;
        public final String description;

        Preset(String title, String description) {
            this.title = title;
            this.description = description;
        }
    }

    public enum PreviewStatus {
        CHANGE("Will Change"),
        NO_CHANGE("Already Set"),
        PROTECTED("Protected"),
        REQUIRES_PATCH("Installs Patch"),
        SKIPPED("Skipped");

        public final String label;

        PreviewStatus(String label) {
            this.label = label;
        }
    }

    public record PreviewEntry(
            String subsystem,
            String target,
            String beforeValue,
            String afterValue,
            PreviewStatus status
    ) {}

    public record ApplyResult(
            Preset preset,
            List<PreviewEntry> changes,
            int customTablesAfter,
            int updatedChecksumBlocks,
            boolean checksumsValid
    ) {}

    private static final String[] FRONT_O2_DTC_KEYS = {
            "dtcP0030", "dtcP0031", "dtcP0032",
            "dtcP0131", "dtcP0132", "dtcP0134",
            "dtcP014C", "dtcP014D", "dtcP015A", "dtcP015B",
            "dtcP0171", "dtcP0172", "dtcP2096", "dtcP2097", "dtcP219A"
    };

    private StiCustomPresets() {}

    public static List<PreviewEntry> preview(byte[] rom, String romId, Preset preset) throws IOException {
        if (rom == null || rom.length != StiRom.SIZE) {
            throw new IOException("Expected a 1,048,576-byte STI ROM.");
        }
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        List<PreviewEntry> entries = new ArrayList<>();

        switch (preset) {
            case MAF_LESS_SPEED_DENSITY -> {
                if (StiRom.isAtlasModV21Patched(rom, romId)) {
                    entries.add(new PreviewEntry("SH-2E Patch", "AtlasMod v2.1 Speed Density Suite",
                            "Installed (v2.1)", "Keep AtlasMod v2.1 installed (95 native tables preserved)",
                            PreviewStatus.NO_CHANGE));
                } else {
                    StiSdFlexPatch.StatusReport st = StiSdFlexPatch.inspectStatus(rom, romId);
                    if (st.status() == StiSdFlexPatch.PatchStatus.NOT_INSTALLED) {
                        entries.add(new PreviewEntry("SH-2E Patch", "SDF3 v3 Quad-Hook Patch",
                                "Not installed", "Install (4 hooks + 12 custom tables)", PreviewStatus.REQUIRES_PATCH));
                    } else if (st.status() == StiSdFlexPatch.PatchStatus.INSTALLED) {
                        entries.add(new PreviewEntry("SH-2E Patch", "SDF3 v3 Quad-Hook Patch",
                                "Installed", "Keep installed (preserve VE/Spark/Config)", PreviewStatus.NO_CHANGE));
                    } else {
                        entries.add(new PreviewEntry("SH-2E Patch", "SDF3 v3 Quad-Hook Patch",
                                st.status().name(), "Skipped (" + st.detail() + ")", PreviewStatus.SKIPPED));
                    }
                }
                addUshortPreview(entries, buf, "Sensors", romId, "mafSensorFaultHigh", 5f / 65536f, "V", 65535);
                addUshortPreview(entries, buf, "Sensors", romId, "mafSensorFaultLow", 5f / 65536f, "V", 0);
                for (String k : new String[]{"dtcP0101", "dtcP0102", "dtcP0103"}) {
                    addUbytePreview(entries, rom, "DTCs - MAF", romId, k, 0);
                }
                addArrayFillPreview(entries, rom, "Fueling", romId, "loadCompCruise", 128, "All 0.0%");
                addArrayFillPreview(entries, rom, "Fueling", romId, "loadCompPower", 128, "All 0.0%");
                addArrayFillPreview(entries, rom, "Fueling", romId, "clOlThrottle", 0, "All 0.0%");
            }
            case OPEN_LOOP_NO_FRONT_O2 -> {
                addFloatPreview(entries, buf, "Open Loop", romId, "minActivePolEnrich", 1f, "ratio", -0.01f);
                addUshortPreview(entries, buf, "Closed Loop", romId, "clToOlDelay", 1f, "ticks", 0);
                for (String k : new String[]{"af1CorrMin", "af1CorrMax", "af1LearnMin", "af1LearnMax",
                        "af3CorrMin", "af3CorrMax", "af3LearnMin", "af3LearnMax"}) {
                    addFloatPreview(entries, buf, "Closed Loop", romId, k, 100f, "%", 0.0f);
                }
                int enabledFrontO2 = 0;
                for (String k : FRONT_O2_DTC_KEYS) {
                    int addr = StiRom.catalogTableAddress(romId, k);
                    if (addr > 0 && (rom[addr] & 0xFF) != 0) enabledFrontO2++;
                }
                entries.add(new PreviewEntry(
                        "DTCs - Front O2",
                        "Front O2 DTCs (15 switches: P0030–P219A)",
                        enabledFrontO2 + " enabled",
                        "0 enabled (all 15 disabled)",
                        enabledFrontO2 > 0 ? PreviewStatus.CHANGE : PreviewStatus.NO_CHANGE
                ));
                int p2432 = byteAt(rom, romId, "dtcP2432");
                int p2433 = byteAt(rom, romId, "dtcP2433");
                boolean bothProtected = p2432 == 1 && p2433 == 1;
                entries.add(new PreviewEntry(
                        "Safety",
                        "Retained Baro DTCs (P2432, P2433)",
                        String.format("P2432=%d, P2433=%d", p2432, p2433),
                        "1, 1 (Enabled — baro failsafe protected)",
                        bothProtected ? PreviewStatus.PROTECTED : PreviewStatus.CHANGE
                ));
            }
            case SINGLE_PUMP_20PSI_SAFE -> {
                addUshortFillPreview(entries, buf, "Boost", romId, "wgStart", 0, "All 0.0% (spring only)");
                addUshortFillPreview(entries, buf, "Boost", romId, "wgMax", 0, "All 0.0% (spring only)");
                addFloatPreview(entries, buf, "Fuel Pump", romId, "fuelPumpDutyLow", 1f, "%", 100.0f);
                addFloatPreview(entries, buf, "Fuel Pump", romId, "fuelPumpDutyMedium", 1f, "%", 100.0f);
                if (StiRom.isAtlasModV21Patched(rom, romId)) {
                    int cfgBase = "AE5R200V".equals(romId)
                            ? StiRttSession.RomProfile.AE5R200V.cfgBase
                            : StiRttSession.RomProfile.AE5R100V.cfgBase;
                    float e10Kpa = buf.getFloat(cfgBase + 1552);
                    float e85Kpa = buf.getFloat(cfgBase + 1556);
                    boolean same = Math.abs(e10Kpa - 239.2f) < 0.5f && Math.abs(e85Kpa - 239.2f) < 0.5f;
                    entries.add(new PreviewEntry(
                            "AtlasMod v2.1",
                            "E10 / E85 Boost Caps (abs)",
                            String.format("%.1f / %.1f kPa", e10Kpa, e85Kpa),
                            "239.2 / 239.2 kPa (20.0 psi rel @ sea level)",
                            same ? PreviewStatus.NO_CHANGE : PreviewStatus.CHANGE
                    ));
                } else if (StiSdFlexPatch.isPatched(rom, romId)) {
                    StiSdFlexPatch.Config cfg = StiSdFlexPatch.readConfig(rom, romId);
                    float e10Psi = cfg.e10BoostCapMmhg() * 0.01933677f - 14.6959452f;
                    float e80Psi = cfg.e80BoostCapMmhg() * 0.01933677f - 14.6959452f;
                    boolean same = Math.abs(cfg.e10BoostCapMmhg() - 1793.0f) < 0.5f
                            && Math.abs(cfg.e80BoostCapMmhg() - 1793.0f) < 0.5f;
                    entries.add(new PreviewEntry(
                            "SDF3 Patch",
                            "E10 / E80 Boost Caps",
                            String.format("%.1f / %.1f psi", e10Psi, e80Psi),
                            "20.0 / 20.0 psi (1793 mmHg)",
                            same ? PreviewStatus.NO_CHANGE : PreviewStatus.CHANGE
                    ));
                } else {
                    entries.add(new PreviewEntry(
                            "SDF3 Patch",
                            "E10 / E80 Boost Caps",
                            "SDF3 not installed",
                            "Skipped (optional)",
                            PreviewStatus.SKIPPED
                    ));
                }
            }
        }
        return entries;
    }

    public static ApplyResult apply(Project project, Calibration calibration, Preset preset) throws IOException {
        if (project == null || calibration == null || !calibration.hasData()
                || !StiRom.isSupported(calibration.getVariant())) {
            throw new IOException("Select a supported STI calibration first.");
        }
        if (calibration.isReadonly() || StiRom.isStockReferenceCalibration(calibration)) {
            throw new IOException("Active calibration is read-only. Create an editable tuning copy first.");
        }

        String romId = calibration.getVariant().getName();
        byte[] current = calibration.getSource().readFully();
        List<PreviewEntry> changes = preview(current, romId, preset);
        byte[] work = current.clone();

        switch (preset) {
            case MAF_LESS_SPEED_DENSITY -> {
                if (!StiRom.isAtlasModV21Patched(work, romId)) {
                    StiSdFlexPatch.StatusReport st = StiSdFlexPatch.inspectStatus(work, romId);
                    if (st.status() == StiSdFlexPatch.PatchStatus.NOT_INSTALLED) {
                        work = StiSdFlexPatch.apply(work, romId, StiSdFlexPatch.Config.defaults()).image();
                    }
                }
                ByteBuffer buf = ByteBuffer.wrap(work).order(ByteOrder.BIG_ENDIAN);
                writeUshort(buf, romId, "mafSensorFaultHigh", 65535);
                writeUshort(buf, romId, "mafSensorFaultLow", 0);
                for (String k : new String[]{"dtcP0101", "dtcP0102", "dtcP0103"}) {
                    writeUbyte(work, romId, k, 0);
                }
                fillUbyte(work, romId, "loadCompCruise", 128);  // 128 * 0.390625 - 50.0 = 0.0%
                fillUbyte(work, romId, "loadCompPower", 128);
                fillUbyte(work, romId, "clOlThrottle", 0);
            }
            case OPEN_LOOP_NO_FRONT_O2 -> {
                ByteBuffer buf = ByteBuffer.wrap(work).order(ByteOrder.BIG_ENDIAN);
                writeFloat(buf, romId, "minActivePolEnrich", -0.01f);
                writeUshort(buf, romId, "clToOlDelay", 0);
                for (String k : new String[]{"af1CorrMin", "af1CorrMax", "af1LearnMin", "af1LearnMax",
                        "af3CorrMin", "af3CorrMax", "af3LearnMin", "af3LearnMax"}) {
                    writeFloat(buf, romId, k, 0.0f);
                }
                for (String k : FRONT_O2_DTC_KEYS) {
                    writeUbyte(work, romId, k, 0);
                }
                // Always keep retained baro failsafe active
                writeUbyte(work, romId, "dtcP2432", 1);
                writeUbyte(work, romId, "dtcP2433", 1);
            }
            case SINGLE_PUMP_20PSI_SAFE -> {
                ByteBuffer buf = ByteBuffer.wrap(work).order(ByteOrder.BIG_ENDIAN);
                fillUshort(buf, romId, "wgStart", 0);
                fillUshort(buf, romId, "wgMax", 0);
                writeFloat(buf, romId, "fuelPumpDutyLow", 100.0f);
                writeFloat(buf, romId, "fuelPumpDutyMedium", 100.0f);
                if (StiRom.isAtlasModV21Patched(work, romId)) {
                    int cfgBase = "AE5R200V".equals(romId)
                            ? StiRttSession.RomProfile.AE5R200V.cfgBase
                            : StiRttSession.RomProfile.AE5R100V.cfgBase;
                    buf.putFloat(cfgBase + 1552, 239.2f);
                    buf.putFloat(cfgBase + 1556, 239.2f);
                } else if (StiSdFlexPatch.isPatched(work, romId)) {
                    int cfgOff = StiSdFlexPatch.profile(romId).patchBase() + StiSdFlexPatch.OFF_CONFIG;
                    buf.putFloat(cfgOff + 0x40, 1793.0f);
                    buf.putFloat(cfgOff + 0x44, 1793.0f);
                }
            }
        }

        StiChecksum.UpdateResult chk = StiChecksum.update(work);
        calibration.updateSource(chk.image());
        int customTables = StiRom.syncCustomPatchTables(project, calibration);
        return new ApplyResult(preset, changes, customTables, chk.updatedBlocks(), chk.report().valid());
    }

    private static int byteAt(byte[] rom, String romId, String key) {
        int addr = StiRom.catalogTableAddress(romId, key);
        return (addr > 0 && addr < rom.length) ? (rom[addr] & 0xFF) : -1;
    }

    private static void addUshortPreview(List<PreviewEntry> out, ByteBuffer buf, String subsystem,
                                         String romId, String key, float scale, String unit, int newRaw) {
        int addr = StiRom.catalogTableAddress(romId, key);
        if (addr <= 0) return;
        int curRaw = buf.getShort(addr) & 0xFFFF;
        String name = StiRom.catalogTableLegacyName(key);
        out.add(new PreviewEntry(
                subsystem,
                name != null ? name : key,
                String.format("%.3f %s (raw %d)", curRaw * scale, unit, curRaw),
                String.format("%.3f %s (raw %d)", newRaw * scale, unit, newRaw),
                curRaw == newRaw ? PreviewStatus.NO_CHANGE : PreviewStatus.CHANGE
        ));
    }

    private static void addUbytePreview(List<PreviewEntry> out, byte[] rom, String subsystem,
                                        String romId, String key, int newRaw) {
        int addr = StiRom.catalogTableAddress(romId, key);
        if (addr <= 0) return;
        int curRaw = rom[addr] & 0xFF;
        String name = StiRom.catalogTableLegacyName(key);
        out.add(new PreviewEntry(
                subsystem,
                name != null ? name : key,
                curRaw == 0 ? "0 (Disabled)" : curRaw + " (Enabled)",
                newRaw == 0 ? "0 (Disabled)" : newRaw + " (Enabled)",
                curRaw == newRaw ? PreviewStatus.NO_CHANGE : PreviewStatus.CHANGE
        ));
    }

    private static void addFloatPreview(List<PreviewEntry> out, ByteBuffer buf, String subsystem,
                                        String romId, String key, float dispScale, String unit, float newRaw) {
        int addr = StiRom.catalogTableAddress(romId, key);
        if (addr <= 0) return;
        float curRaw = buf.getFloat(addr);
        String name = StiRom.catalogTableLegacyName(key);
        boolean same = Math.abs(curRaw - newRaw) < 1e-4f;
        out.add(new PreviewEntry(
                subsystem,
                name != null ? name : key,
                String.format("%.2f %s", curRaw * dispScale, unit),
                String.format("%.2f %s", newRaw * dispScale, unit),
                same ? PreviewStatus.NO_CHANGE : PreviewStatus.CHANGE
        ));
    }

    private static void addArrayFillPreview(List<PreviewEntry> out, byte[] rom, String subsystem,
                                            String romId, String key, int targetRaw, String targetLabel) {
        int addr = StiRom.catalogTableAddress(romId, key);
        int len = StiRom.catalogTableLength(romId, key);
        if (addr <= 0 || len <= 0) return;
        int diffCount = 0;
        for (int i = 0; i < len; i++) {
            if ((rom[addr + i] & 0xFF) != (targetRaw & 0xFF)) diffCount++;
        }
        String name = StiRom.catalogTableLegacyName(key);
        out.add(new PreviewEntry(
                subsystem,
                name != null ? name : key,
                diffCount == 0 ? targetLabel : diffCount + "/" + len + " cells differ",
                targetLabel,
                diffCount == 0 ? PreviewStatus.NO_CHANGE : PreviewStatus.CHANGE
        ));
    }

    private static void addUshortFillPreview(List<PreviewEntry> out, ByteBuffer buf, String subsystem,
                                             String romId, String key, int targetRaw, String targetLabel) {
        int addr = StiRom.catalogTableAddress(romId, key);
        int len = StiRom.catalogTableLength(romId, key);
        if (addr <= 0 || len <= 0) return;
        int diffCount = 0;
        for (int i = 0; i < len; i++) {
            if ((buf.getShort(addr + i * 2) & 0xFFFF) != (targetRaw & 0xFFFF)) diffCount++;
        }
        String name = StiRom.catalogTableLegacyName(key);
        out.add(new PreviewEntry(
                subsystem,
                name != null ? name : key,
                diffCount == 0 ? targetLabel : diffCount + "/" + len + " cells differ",
                targetLabel,
                diffCount == 0 ? PreviewStatus.NO_CHANGE : PreviewStatus.CHANGE
        ));
    }

    private static void writeUshort(ByteBuffer buf, String romId, String key, int val) {
        int addr = StiRom.catalogTableAddress(romId, key);
        if (addr > 0) buf.putShort(addr, (short) (val & 0xFFFF));
    }

    private static void writeUbyte(byte[] rom, String romId, String key, int val) {
        int addr = StiRom.catalogTableAddress(romId, key);
        if (addr > 0) rom[addr] = (byte) (val & 0xFF);
    }

    private static void writeFloat(ByteBuffer buf, String romId, String key, float val) {
        int addr = StiRom.catalogTableAddress(romId, key);
        if (addr > 0) buf.putFloat(addr, val);
    }

    private static void fillUbyte(byte[] rom, String romId, String key, int val) {
        int addr = StiRom.catalogTableAddress(romId, key);
        int len = StiRom.catalogTableLength(romId, key);
        if (addr > 0 && len > 0) {
            java.util.Arrays.fill(rom, addr, addr + len, (byte) (val & 0xFF));
        }
    }

    private static void fillUshort(ByteBuffer buf, String romId, String key, int val) {
        int addr = StiRom.catalogTableAddress(romId, key);
        int len = StiRom.catalogTableLength(romId, key);
        if (addr > 0 && len > 0) {
            for (int i = 0; i < len; i++) {
                buf.putShort(addr + i * 2, (short) (val & 0xFFFF));
            }
        }
    }
}
