package com.github.manevolent.atlas.protocol.obdx;

import java.util.*;
import java.util.function.DoubleUnaryOperator;

/**
 * Subaru SSM2-over-CAN parameter definitions.
 *
 * <p>Standard channels ({@code 0x000008..0x000119}) use the ECU's universal SSM2 parameter table
 * sourced from RomRaider {@code logger_STD_EN_v290.xml} across 2013–2021 USDM STI ECUs.
 * Note: standard 1-byte relative boost ({@code P25}) saturates at {@code 18.43 psi} ({@code 0xFF}).
 *
 * <p>Extended RAM channels (IAM, FBKC, FLKC, Engine Load, Target Boost):
 * <ul>
 *   <li>{@code AE5L500V}, {@code AE5L700V}, {@code AE5R100V}: sourced from RomRaider {@code logger_STD_EN_v290.xml}.</li>
 *   <li>{@code AE5R200V}: derived from 112/112 unanimous SH7058 {@code mov.l} literal-pool cross-references
 *       ({@code +0x14} packed struct shift from {@code AE5R100V}); requires live ECU/bench confirmation.</li>
 * </ul>
 */
public record Ssm2Channel(
        String id,
        String csvHeader,
        String label,
        String unit,
        int address,
        int length,
        boolean extended,
        DoubleUnaryOperator scale
) {
    /** Standard SSM2 channels valid on all 2013–2021 USDM STI ECUs. */
    public static final List<Ssm2Channel> STANDARD = List.of(
            new Ssm2Channel("P8",  "rpm",            "Engine speed",              "rpm",  0x00000E, 2, false, x -> x / 4.0),
            new Ssm2Channel("P25", "boost_psi",      "Boost (relative)",          "psi",  0x000024, 1, false, x -> (x - 128.0) * 37.0 / 255.0),
            new Ssm2Channel("P7",  "map_psia",       "MAP (absolute)",            "psia", 0x00000D, 1, false, x -> x * 37.0 / 255.0),
            new Ssm2Channel("P12", "maf_g_s",        "Mass airflow",              "g/s",  0x000013, 2, false, x -> x / 100.0),
            new Ssm2Channel("P10", "timing_deg",     "Ignition timing",           "°",    0x000011, 1, false, x -> (x - 128.0) / 2.0),
            new Ssm2Channel("P23", "knock_corr_deg", "Knock correction advance",  "°",    0x000022, 1, false, x -> (x - 128.0) / 2.0),
            new Ssm2Channel("P58", "afr",            "A/F sensor #1",             "AFR",  0x000046, 1, false, x -> x * 14.7 / 128.0),
            new Ssm2Channel("P3",  "af_corr_1_pct",  "A/F correction #1 (STFT)",  "%",    0x000009, 1, false, x -> (x - 128.0) * 100.0 / 128.0),
            new Ssm2Channel("P4",  "af_learn_1_pct", "A/F learning #1 (LTFT)",    "%",    0x00000A, 1, false, x -> (x - 128.0) * 100.0 / 128.0),
            new Ssm2Channel("P36", "wgdc_pct",       "Primary WGDC",              "%",    0x000030, 1, false, x -> x * 100.0 / 255.0),
            new Ssm2Channel("P21", "ipw_ms",         "Injector #1 pulse width",   "ms",   0x000020, 1, false, x -> x * 0.256),
            new Ssm2Channel("P13", "throttle_pct",   "Throttle plate",            "%",    0x000015, 1, false, x -> x * 100.0 / 255.0),
            new Ssm2Channel("P30", "pedal_pct",      "Accelerator pedal",         "%",    0x000029, 1, false, x -> x * 100.0 / 255.0),
            new Ssm2Channel("P49", "avcs_in_l_deg",  "Intake AVCS left",          "°",    0x00003D, 1, false, x -> x - 50.0),
            new Ssm2Channel("P48", "avcs_in_r_deg",  "Intake AVCS right",         "°",    0x00003C, 1, false, x -> x - 50.0),
            new Ssm2Channel("P84", "avcs_ex_l_deg",  "Exhaust AVCS left",         "°",    0x000119, 1, false, x -> x - 50.0),
            new Ssm2Channel("P83", "avcs_ex_r_deg",  "Exhaust AVCS right",        "°",    0x000118, 1, false, x -> x - 50.0),
            new Ssm2Channel("P2",  "coolant_c",      "Coolant temp",              "°C",   0x000008, 1, false, x -> x - 40.0),
            new Ssm2Channel("P11", "iat_c",          "Intake air temp",           "°C",   0x000012, 1, false, x -> x - 40.0),
            new Ssm2Channel("P17", "battery_v",      "Battery voltage",           "V",    0x00001C, 1, false, x -> x * 0.08),
            new Ssm2Channel("P60", "gear",           "Gear",                      "",     0x00004A, 1, false, x -> x + 1.0),
            new Ssm2Channel("P9",  "speed_kph",      "Vehicle speed",             "km/h", 0x000010, 1, false, x -> x)
    );

    /** Extended RAM channel sets keyed by calibration ID. */
    private static final Map<String, List<Ssm2Channel>> EXTENDED_BY_CID = Map.of(
            "AE5L500V", extendedSet(0xFF68A5, 0xFF68A3, 0xFF68A6, 0xFF6899, 0xFF6894),
            "AE5L700V", extendedSet(0xFF68AD, 0xFF68AB, 0xFF68AE, 0xFF68A1, 0xFF689C),
            "AE5R100V", extendedSet(0xFF6BC5, 0xFF6BC3, 0xFF6BC6, 0xFF6BB9, 0xFF6BB4),
            "AE5R200V", extendedSet(0xFF6BD9, 0xFF6BD7, 0xFF6BDA, 0xFF6BCD, 0xFF6BC8)
    );

    private static final Set<Integer> STANDARD_ADDRESSES = buildAddressSet(STANDARD);
    private static final Map<String, Set<Integer>> EXTENDED_ADDRESSES_BY_CID = buildExtendedAddressSets();
    private static final Set<Integer> ALL_ALLOWED_ADDRESSES = buildAllAllowedAddresses();

    private static List<Ssm2Channel> extendedSet(int iam, int fbkc, int flkc, int load, int targetBoost) {
        return List.of(
                new Ssm2Channel("E96", "iam",              "IAM",                      "",      iam,         1, true, x -> x * 0.0625),
                new Ssm2Channel("E94", "fbkc_deg",         "Feedback knock (FBKC)",    "°",     fbkc,        1, true, x -> x * 0.3515625 - 45.0),
                new Ssm2Channel("E95", "flkc_deg",         "Fine knock learn (FLKC)",  "°",     flkc,        1, true, x -> x * 0.3515625 - 45.0),
                new Ssm2Channel("E86", "load_g_rev",       "Engine load",              "g/rev", load,        1, true, x -> x * 0.015625),
                new Ssm2Channel("E90", "target_boost_psi", "Target boost (relative)",  "psi",   targetBoost, 2, true, x -> (x - 760.0) * 0.01933677)
        );
    }

    private static Set<Integer> buildAddressSet(List<Ssm2Channel> channels) {
        Set<Integer> allowed = new HashSet<>();
        for (Ssm2Channel ch : channels) {
            for (int i = 0; i < ch.length(); i++) {
                allowed.add(ch.address() + i);
            }
        }
        return Set.copyOf(allowed);
    }

    private static Map<String, Set<Integer>> buildExtendedAddressSets() {
        Map<String, Set<Integer>> byCid = new LinkedHashMap<>();
        for (var entry : EXTENDED_BY_CID.entrySet()) {
            byCid.put(entry.getKey(), buildAddressSet(entry.getValue()));
        }
        return Map.copyOf(byCid);
    }

    private static Set<Integer> buildAllAllowedAddresses() {
        Set<Integer> allowed = new HashSet<>(STANDARD_ADDRESSES);
        for (Set<Integer> ext : EXTENDED_ADDRESSES_BY_CID.values()) {
            allowed.addAll(ext);
        }
        return Set.copyOf(allowed);
    }

    public static boolean hasExtendedRam(String calibrationId) {
        return calibrationId != null && EXTENDED_BY_CID.containsKey(calibrationId);
    }

    public static List<Ssm2Channel> extendedForCalibration(String calibrationId) {
        List<Ssm2Channel> ext = calibrationId == null ? null : EXTENDED_BY_CID.get(calibrationId);
        return ext == null ? List.of() : ext;
    }

    public static List<Ssm2Channel> forCalibration(String calibrationId) {
        List<Ssm2Channel> ext = extendedForCalibration(calibrationId);
        if (ext.isEmpty()) return STANDARD;
        List<Ssm2Channel> combined = new ArrayList<>(STANDARD.size() + ext.size());
        combined.addAll(STANDARD);
        combined.addAll(ext);
        return List.copyOf(combined);
    }

    public static boolean isAllowedAddress(int address24) {
        return isAllowedAddress(address24, null);
    }

    /**
     * Checks whether {@code address24} is permitted for read-only SSM2 polling.
     * When {@code calibrationId} is non-null, extended RAM addresses are restricted strictly
     * to that revision's verified address map.
     */
    public static boolean isAllowedAddress(int address24, String calibrationId) {
        if (address24 < 0 || address24 > 0xFFFFFF) return false;
        if (STANDARD_ADDRESSES.contains(address24)) return true;
        if (calibrationId == null || calibrationId.isBlank()) {
            return ALL_ALLOWED_ADDRESSES.contains(address24);
        }
        Set<Integer> ext = EXTENDED_ADDRESSES_BY_CID.get(calibrationId);
        return ext != null && ext.contains(address24);
    }

    public double decode(byte[] bytes, int offset) {
        int raw = 0;
        for (int i = 0; i < length; i++) {
            raw = (raw << 8) | (bytes[offset + i] & 0xFF);
        }
        return scale.applyAsDouble(raw);
    }
}
