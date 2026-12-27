package com.github.manevolent.atlas.logic.subaru;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Declarative descriptor layer for versioned SH-2E binary firmware patches, hook ownership,
 * RAM telemetry regions, and human-readable feature enable flags.
 */
public final class StiPatchCatalog {

    public enum FeatureFlag {
        FLEX_ON_MAF(
                0, 1 << 0,
                "Flex Fuel on MAF / SD Airflow",
                "Multiplies calculated airflow by ethanol factor. Leave OFF when Flex on OEM IPW is active (enabling both doubles flex fueling)."
        ),
        FLEX_ON_IPW(
                1, 1 << 1,
                "Flex Fuel on OEM Base IPW (Recommended)",
                "Keeps engine load pure for timing/VE lookups and scales OEM base pulse width directly by ethanol factor."
        ),
        FLEX_TIMING(
                2, 1 << 2,
                "Flex Fuel 16x16 Spark Adder Blend",
                "Blends embedded 16x16 spark advance table from E10 (0%) to E70+ (100%). Falls back to 0.0 deg on D10 fault."
        ),
        FLEX_BOOST(
                3, 1 << 3,
                "Flex Fuel Target Boost Cap Blend",
                "Blends target boost ceiling between E10 and E80 caps and drops target to spring-only cut boost on D11 FP safety trip."
        );

        public final int bit;
        public final int mask;
        public final String title;
        public final String description;

        FeatureFlag(int bit, int mask, String title, String description) {
            this.bit = bit;
            this.mask = mask;
            this.title = title;
            this.description = description;
        }

        public boolean isSet(int bitmask) {
            return (bitmask & mask) != 0;
        }
    }

    /** Exact bit definitions for {@code AtlasModConfig.feature_mask} (v2.1 SH-2E firmware). */
    public enum AtlasModCoreFlag {
        SPEED_DENSITY(0, "Pure Speed Density (16x16 VE)"),
        MAF_SD_HYBRID(1, "Hybrid MAF-to-SD Blend (8x8)"),
        FLEX_FUEL(2, "Flex Fuel IPW, Spark & Boost Blend"),
        FLEX_EXTENDED(3, "Extended Flex (WGDC, Crank, Tip-In & 8x8 AVCS)"),
        MAP_SWITCH(4, "4-Slot Live Multi-Map Switching"),
        VALET_PIN(5, "Immobilizer Anti-Theft PIN Lock"),
        BOOST_BY_GEAR(6, "Boost / WGDC / Rev-Limit by Gear (1st-6th)"),
        TRACTION_TRIM(7, "Longitudinal Accel-Rate Traction Trim"),
        LAUNCH_CONTROL(8, "2-Step Stationary Launch Control"),
        FLAT_FOOT_SHIFT(9, "No-Lift Flat-Foot Shifting (FFS)"),
        ROLLING_LAUNCH(10, "Rolling Anti-Lag / Roll-Race Hold"),
        AUTO_BLIP(11, "DBW Rev-Match Downshift Auto-Blip"),
        BURBLE(12, "Decel Overrun Pop & Burble"),
        ROTATIONAL_IDLE(13, "1-3-2-4 Rotational Idle (Crank-Synced)"),
        ANTI_LAG(14, "Off-Throttle Rally Anti-Lag (ALS)"),
        KNOCK_CEL(15, "Knock Flash Warning on Factory CEL"),
        FAILSAFES(16, "Multi-Sensor Failsafe Suite (FP/WB/Oil/ECT/MAP)"),
        RTT(17, "Transactional Real-Time RAM Tuning (CAN 0xB8)"),
        FP_COMP(18, "Differential Fuel Pressure sqrt(Pref/Pdiff) IPW Comp");

        public final int bit;
        public final int mask;
        public final String title;

        AtlasModCoreFlag(int bit, String title) {
            this.bit = bit;
            this.mask = 1 << bit;
            this.title = title;
        }

        public boolean isSet(int bitmask) {
            return (bitmask & mask) != 0;
        }
    }

    /** Exact bit definitions for {@code AtlasModNextGenConfig.ng_feature_mask} (v2.1 SH-2E firmware). */
    public enum AtlasModNextGenFlag {
        CAN_SENSORS(0, "Zero-Wire CAN Virtual Sensor Bus (0xFFFF1B24)"),
        CL_WOT_LAMBDA(1, "Closed-Loop WOT Wideband Lambda PID (8x8)"),
        AUTO_VE_LEARN(2, "Opt-In Auto-VE Cell Learning into RTT RAM"),
        TC_4WHEEL_SPARK(3, "4-Wheel Ackermann Slip Spark-Retard TC"),
        PER_CYL_KNOCK(4, "Crank-Synced Per-Cylinder Knock Attribution"),
        BLACKBOX(5, "On-ECU 16-Frame Auto-Freeze Black-Box"),
        GHOST_HUD(6, "Stealth Cluster & Center-Dash MFD Ghost HUD"),
        P992_PRELOAD(7, "Physics: Porsche 992 Cold Air-Pump Boost Preload"),
        ID_XTAU_FUEL(8, "Physics: ID 2D-Deadtime/SPWA + Aquino X-Tau Wall-Film"),
        TURBO_TWIN(9, "Optional Physics: Virtual Turbo Compressor Twin"),
        CYL4_LSPI_SHIELD(10, "Physics: EJ257 Cyl #4 Thermal-Soak + LSPI Shield");

        public final int bit;
        public final int mask;
        public final String title;

        AtlasModNextGenFlag(int bit, String title) {
            this.bit = bit;
            this.mask = 1 << bit;
            this.title = title;
        }

        public boolean isSet(int bitmask) {
            return (bitmask & mask) != 0;
        }
    }

    public record PatchDescriptor(
            String id,
            String name,
            String version,
            String summary,
            List<String> supportedRevisions
    ) {}

    public record HookState(
            String name,
            String purpose,
            int ptrAddr,
            int stockTarget,
            int patchedTarget,
            int currentTarget,
            int codeOffset,
            int codeBytes,
            String state
    ) {}

    public record PatchInspection(
            PatchDescriptor descriptor,
            StiSdFlexPatch.StatusReport status,
            int flashBase,
            int flashTotalBytes,
            int ramBase,
            int featureBitmask,
            List<HookState> hooks,
            List<String> sideEffects,
            int riOffset,
            int riBytes
    ) {
        public boolean hasDoubleFlexWarning() {
            return FeatureFlag.FLEX_ON_MAF.isSet(featureBitmask)
                    && FeatureFlag.FLEX_ON_IPW.isSet(featureBitmask);
        }
    }

    public static final PatchDescriptor SDF3 = new PatchDescriptor(
            "SDF3",
            "SDF3 Quad-Hook: Speed Density, Flex Fuel, D11 FP Safety & Boost Blend",
            "v3",
            "Installs 4 surgical literal-pool pointer hooks plus 4 KiB of SH-2E code/data in blank flash "
                    + "without overwriting any stock code instructions. Embeds the 16x16 VE table, 16x16 Flex Spark "
                    + "adder, config scalars, and the Rotational Idle 1-3-2-4 scheduler slot (+0x0DE0..0x0FFF).",
            List.of("AE5R100V", "AE5R200V")
    );

    public static final List<PatchDescriptor> ALL_PATCHES = List.of(SDF3);

    private StiPatchCatalog() {}

    public static PatchInspection inspectSdf3(byte[] rom, String romId) {
        StiSdFlexPatch.StatusReport report = StiSdFlexPatch.inspectStatus(rom, romId);
        if (rom == null || rom.length != StiSdFlexPatch.ROM_SIZE || !StiSdFlexPatch.supports(romId)) {
            return new PatchInspection(
                    SDF3, report, 0, StiSdFlexPatch.PATCH_TOTAL_BYTES, StiSdFlexPatch.RAM_OUT_BASE,
                    0, List.of(),
                    List.of("Supported on 2015 USDM STI (AE5R100V / AE5R200V) only."),
                    StiSdFlexPatch.OFF_RI_CODE, 0
            );
        }

        StiSdFlexPatch.RevisionProfile p = StiSdFlexPatch.profile(romId);
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        int base = p.patchBase();

        List<HookState> hooks = new ArrayList<>();
        hooks.add(hookState(
                "Hook #1: SD / Flex / FP",
                "Speed Density airflow (16x16 VE), D10 Flex decode, D11 diff FP safety & overboost",
                StiSdFlexPatch.MAF_HOOK_PTR_ADDR,
                StiSdFlexPatch.STOCK_MAF_LOOKUP_ADDR,
                base + StiSdFlexPatch.OFF_SD_CODE,
                buf.getInt(StiSdFlexPatch.MAF_HOOK_PTR_ADDR),
                StiSdFlexPatch.OFF_SD_CODE,
                p.sdCodeBytes().length
        ));
        hooks.add(hookState(
                "Hook #2: Base IPW",
                "OEM base IPW Flex multiplier + hard 0.00 ms fuel cut on safety trip",
                p.ipwHookPtr(),
                StiSdFlexPatch.STOCK_CLAMP_ADDR,
                base + StiSdFlexPatch.OFF_IPW_CODE,
                buf.getInt(p.ipwHookPtr()),
                StiSdFlexPatch.OFF_IPW_CODE,
                p.ipwCodeBytes().length
        ));
        hooks.add(hookState(
                "Hook #3: Base Timing",
                "OEM base timing + 16x16 Flex Spark adder blend (0.0 deg fallback on fault)",
                p.timingHookPtr(),
                StiSdFlexPatch.STOCK_3D_LOOKUP_ADDR,
                base + StiSdFlexPatch.OFF_TIMING_CODE,
                buf.getInt(p.timingHookPtr()),
                StiSdFlexPatch.OFF_TIMING_CODE,
                p.timingCodeBytes().length
        ));
        hooks.add(hookState(
                "Hook #4: Target Boost",
                "OEM target boost Flex ceiling blend (E10->E80) + D11 FP cut target drop",
                p.boostHookPtr(),
                StiSdFlexPatch.STOCK_3D_LOOKUP_ADDR,
                base + StiSdFlexPatch.OFF_BOOST_CODE,
                buf.getInt(p.boostHookPtr()),
                StiSdFlexPatch.OFF_BOOST_CODE,
                p.boostCodeBytes().length
        ));
        hooks.add(new HookState(
                "Slot: Rotational Idle",
                "Embedded 1-3-2-4 SH-2E rotational idle scheduler (shares SDF3 4 KiB region)",
                0,
                0,
                base + StiSdFlexPatch.OFF_RI_CODE,
                report.magicPresent() ? base + StiSdFlexPatch.OFF_RI_CODE : 0,
                StiSdFlexPatch.OFF_RI_CODE,
                p.riCodeBytes().length,
                report.magicPresent() ? "EMBEDDED" : "NOT_INSTALLED"
        ));

        int bitmask = 0;
        if (StiSdFlexPatch.isPatched(rom, romId)) {
            bitmask = buf.getInt(base + StiSdFlexPatch.OFF_CONFIG + 0x2C);
        }

        List<String> sideEffects = List.of(
                String.format("MAF limit max @ 0x%06X -> %.0f g/s (stock %.0f g/s)",
                        StiSdFlexPatch.MAF_LIMIT_MAX_ADDR,
                        buf.getFloat(StiSdFlexPatch.MAF_LIMIT_MAX_ADDR),
                        StiSdFlexPatch.STOCK_MAF_LIMIT_GPS),
                String.format("MAF voltage fault bounds @ 0x%06X / 0x%06X -> %.2f–%.2f V (disables unplugged-MAF failsafe)",
                        p.addrMafVLo(), p.addrMafVHi(),
                        (buf.getShort(p.addrMafVLo()) & 0xFFFF) * (5.0 / 65536.0),
                        (buf.getShort(p.addrMafVHi()) & 0xFFFF) * (5.0 / 65536.0)),
                String.format("Injector flow scaling @ 0x%06X -> %.1f cc/min",
                        p.addrInjScaling(), buf.getFloat(p.addrInjScaling())),
                String.format("Live telemetry RAM @ 0x%08X (RI slot @ 0x%08X)",
                        StiSdFlexPatch.RAM_OUT_BASE, StiSdFlexPatch.RI_RAM_BASE)
        );

        return new PatchInspection(
                SDF3, report, base, StiSdFlexPatch.PATCH_TOTAL_BYTES, StiSdFlexPatch.RAM_OUT_BASE,
                bitmask, hooks, sideEffects, StiSdFlexPatch.OFF_RI_CODE, p.riCodeBytes().length
        );
    }

    private static HookState hookState(String name, String purpose, int ptrAddr,
                                       int stockTarget, int patchedTarget, int currentTarget,
                                       int codeOffset, int codeBytes) {
        String state;
        if (currentTarget == patchedTarget) {
            state = "PATCHED";
        } else if (currentTarget == stockTarget) {
            state = "STOCK";
        } else {
            state = "MODIFIED";
        }
        return new HookState(name, purpose, ptrAddr, stockTarget, patchedTarget, currentTarget,
                codeOffset, codeBytes, state);
    }

    public static String formatBitmask(int bitmask) {
        return String.format("0x%02X (%d)", bitmask & 0xFF, bitmask);
    }

    public static String stockFeatureTableKey(int index) {
        return switch (index) {
            case 0 -> "mafSensorFaultLow";
            case 1 -> "mafSensorFaultHigh";
            case 2 -> "injectorFlowScaling";
            case 3 -> "revLimitCut";
            case 4 -> "fuelPumpDutyLow";
            case 5 -> "fuelPumpDutyMedium";
            case 6 -> "clToOlDelay";
            case 7 -> "minActivePolEnrich";
            default -> throw new IllegalArgumentException("Unknown stock feature index: " + index);
        };
    }

    public static List<String> stockFeatureKeys() {
        return List.of(
                "mafSensorFaultLow",
                "mafSensorFaultHigh",
                "injectorFlowScaling",
                "revLimitCut",
                "fuelPumpDutyLow",
                "fuelPumpDutyMedium",
                "clToOlDelay",
                "minActivePolEnrich"
        );
    }
}
