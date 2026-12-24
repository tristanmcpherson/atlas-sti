package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.DTC;
import com.github.manevolent.atlas.model.DTCSystem;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline STI DTC switch catalog providing subsystem grouping, critical safety metadata
 * (e.g. P2432/P2433 baro failsafe), and read-only emissions-tag visibility derived from {@link DTC}.
 * Does not modify {@link DTC} or upstream {@code AbstractSupportedDTC}.
 */
public final class StiDtcCatalog {
    private static final Pattern CODE_PATTERN = Pattern.compile("\\((P[0-9A-F]{4})\\)");

    public enum Subsystem {
        ALL("All Subsystems"),
        MAF("MAF Sensor"),
        MAP("MAP Sensor"),
        FUEL_PUMP("Fuel Pump"),
        FRONT_O2("Front O2 & Fuel Trim"),
        REAR_O2("Rear O2 & Catalyst"),
        TGV("TGV"),
        SECONDARY_AIR("Secondary Air & Baro");

        public final String label;

        Subsystem(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public enum Severity {
        NORMAL,
        CAUTION,
        CRITICAL
    }

    public record DtcEntry(
            String key,
            String code,
            String description,
            Subsystem subsystem,
            Severity severity,
            String safetyNote,
            boolean emissionsTagged
    ) {
        public boolean isCriticalBaroFailsafe() {
            return severity == Severity.CRITICAL;
        }
    }

    private static final Set<String> CRITICAL_BARO_FAILSAFE = Set.of("P2432", "P2433");
    private static final Map<String, String> CAUTION_NOTES = Map.of(
            "P2257", "Active P2257 locks ECU baro reading to 760 mmHg (sea level).",
            "P0107", "MAP sensor circuit low — critical for Speed Density fueling and boost control.",
            "P0108", "MAP sensor circuit high — critical for Speed Density fueling and boost control.",
            "P0230", "Fuel pump primary circuit fault — keep enabled to detect pump failures."
    );

    private static final Map<String, Subsystem> SUBSYSTEM_BY_KEY = Map.ofEntries(
            Map.entry("dtcP0101", Subsystem.MAF),
            Map.entry("dtcP0102", Subsystem.MAF),
            Map.entry("dtcP0103", Subsystem.MAF),
            Map.entry("dtcP0107", Subsystem.MAP),
            Map.entry("dtcP0108", Subsystem.MAP),
            Map.entry("dtcP0230", Subsystem.FUEL_PUMP),
            Map.entry("dtcP0030", Subsystem.FRONT_O2),
            Map.entry("dtcP0031", Subsystem.FRONT_O2),
            Map.entry("dtcP0032", Subsystem.FRONT_O2),
            Map.entry("dtcP0131", Subsystem.FRONT_O2),
            Map.entry("dtcP0132", Subsystem.FRONT_O2),
            Map.entry("dtcP0134", Subsystem.FRONT_O2),
            Map.entry("dtcP014C", Subsystem.FRONT_O2),
            Map.entry("dtcP014D", Subsystem.FRONT_O2),
            Map.entry("dtcP015A", Subsystem.FRONT_O2),
            Map.entry("dtcP015B", Subsystem.FRONT_O2),
            Map.entry("dtcP0171", Subsystem.FRONT_O2),
            Map.entry("dtcP0172", Subsystem.FRONT_O2),
            Map.entry("dtcP2096", Subsystem.FRONT_O2),
            Map.entry("dtcP2097", Subsystem.FRONT_O2),
            Map.entry("dtcP219A", Subsystem.FRONT_O2),
            Map.entry("dtcP0037", Subsystem.REAR_O2),
            Map.entry("dtcP0038", Subsystem.REAR_O2),
            Map.entry("dtcP0137", Subsystem.REAR_O2),
            Map.entry("dtcP0138", Subsystem.REAR_O2),
            Map.entry("dtcP0140", Subsystem.REAR_O2),
            Map.entry("dtcP0141", Subsystem.REAR_O2),
            Map.entry("dtcP0420", Subsystem.REAR_O2),
            Map.entry("dtcP2004", Subsystem.TGV),
            Map.entry("dtcP2005", Subsystem.TGV),
            Map.entry("dtcP2006", Subsystem.TGV),
            Map.entry("dtcP2007", Subsystem.TGV),
            Map.entry("dtcP2008", Subsystem.TGV),
            Map.entry("dtcP2009", Subsystem.TGV),
            Map.entry("dtcP2011", Subsystem.TGV),
            Map.entry("dtcP2012", Subsystem.TGV),
            Map.entry("dtcP2016", Subsystem.TGV),
            Map.entry("dtcP2017", Subsystem.TGV),
            Map.entry("dtcP2021", Subsystem.TGV),
            Map.entry("dtcP2022", Subsystem.TGV),
            Map.entry("dtcP0410", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP0411", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP0413", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP0414", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP0416", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP0417", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP1410", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2257", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2258", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2431", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2432", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2433", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2440", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2441", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2442", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2443", Subsystem.SECONDARY_AIR),
            Map.entry("dtcP2444", Subsystem.SECONDARY_AIR)
    );

    private StiDtcCatalog() {}

    public static List<DtcEntry> entriesForRom(String romId) {
        List<DtcEntry> out = new ArrayList<>();
        for (String key : StiRom.catalogDtcKeys(romId)) {
            String legacy = StiRom.catalogTableLegacyName(key);
            if (legacy == null) continue;
            String code = key.substring(3);
            Matcher m = CODE_PATTERN.matcher(legacy);
            if (m.find()) {
                code = m.group(1);
            }
            String desc = legacy.replaceFirst("^DTC\\s*\\([^)]+\\)\\s*", "").trim();
            Subsystem sub = SUBSYSTEM_BY_KEY.getOrDefault(key, Subsystem.SECONDARY_AIR);

            Severity severity = Severity.NORMAL;
            String note = "";
            if (CRITICAL_BARO_FAILSAFE.contains(code)) {
                severity = Severity.CRITICAL;
                note = "CRITICAL: Keep ENABLED if secondary-air baro sensor is retained (baro failsafe).";
            } else if (CAUTION_NOTES.containsKey(code)) {
                severity = Severity.CAUTION;
                note = CAUTION_NOTES.get(code);
            }

            boolean emissionsTagged = isUpstreamEmissionsTagged(code);
            if (emissionsTagged) {
                note = note.isEmpty() ? "Emissions-tagged (off-road use only)"
                        : note + " | Emissions-tagged";
            }

            out.add(new DtcEntry(key, code, desc, sub, severity, note, emissionsTagged));
        }
        out.sort(Comparator.comparing((DtcEntry e) -> e.subsystem().ordinal())
                .thenComparing(DtcEntry::code));
        return out;
    }

    private static boolean isUpstreamEmissionsTagged(String code) {
        if (code == null || code.length() != 5 || code.charAt(0) != 'P') {
            return false;
        }
        try {
            int numeric = Integer.parseInt(code.substring(1), 16);
            DTC dtc = DTC.getDTC(DTCSystem.POWERTRAIN, numeric);
            return dtc != null && dtc.isEmissionsRelated();
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    public static boolean isEnabled(byte[] rom, String romId, DtcEntry entry) {
        int addr = StiRom.catalogTableAddress(romId, entry.key());
        return addr > 0 && addr < rom.length && (rom[addr] & 0xFF) != 0;
    }

    public static int applySwitchValues(Calibration calibration, Collection<DtcEntry> entries, boolean enabled)
            throws IOException {
        if (calibration == null || !calibration.hasData() || !StiRom.isSupported(calibration.getVariant())) {
            throw new IOException("Select a supported STI calibration first.");
        }
        if (calibration.isReadonly() || StiRom.isStockReferenceCalibration(calibration)) {
            throw new IOException("Active calibration is read-only. Create an editable tuning copy first.");
        }
        String romId = calibration.getVariant().getName();
        byte[] work = calibration.getSource().readFully().clone();
        byte val = (byte) (enabled ? 1 : 0);
        int changed = 0;
        for (DtcEntry entry : entries) {
            int addr = StiRom.catalogTableAddress(romId, entry.key());
            if (addr > 0 && addr < work.length) {
                boolean current = (work[addr] & 0xFF) != 0;
                if (current != enabled) {
                    work[addr] = val;
                    changed++;
                }
            }
        }
        if (changed > 0) {
            StiChecksum.UpdateResult updated = StiChecksum.update(work);
            calibration.updateSource(updated.image());
        }
        return changed;
    }
}
