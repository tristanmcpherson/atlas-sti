package com.github.manevolent.atlas.logic.subaru;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Applies and inspects the v3 Quad-Hook SH-2E Full-Pipeline Patch on 2015 USDM WRX STI ROMs
 * ({@code AE5R100V} and {@code AE5R200V}):
 * <ul>
 *   <li>Hook #1 ({@code [0x004994]}): Pure-airmass Speed Density + {@code D10} Flex + {@code D11} Diff FP Safety.</li>
 *   <li>Hook #2 ({@code [0x037834]}/{@code [0x0379F0]}): Real OEM Base IPW Flex Multiplier + Hard {@code 0.00 ms} Cut.</li>
 *   <li>Hook #3 ({@code [0x047EE4]}/{@code [0x0480A0]}): Real OEM Base Timing + 16×16 Haltech 5863 Flex Spark Blend.</li>
 *   <li>Hook #4 ({@code [0x013B78]}): Real OEM Target Boost Flex Blend (20 psi E10 &rarr; 32 psi E80) + FP Safety Drop.</li>
 * </ul>
 */
public final class StiSdFlexPatch {
    public static final int ROM_SIZE = 0x100000;
    public static final int MAF_HOOK_PTR_ADDR = 0x004994;
    public static final int BOOST_HOOK_PTR_ADDR = 0x013B78;
    public static final int STOCK_MAF_LOOKUP_ADDR = 0x000BE964;
    public static final int STOCK_CLAMP_ADDR = 0x000BE6A0;
    public static final int STOCK_3D_LOOKUP_ADDR = 0x000BEA18;
    public static final int MAF_LIMIT_MAX_ADDR = 0x0C4AC8;
    public static final int RAM_OUT_BASE = 0xFFFF1F00; // Provably free SH7058 SRAM (off OEM 0xFFFFAE90..0xFFFFB110 ring buffer)
    public static final int PATCH_MAGIC = 0x53444633; // 'SDF3'

    public static final int OFF_SD_CODE = 0x0000;
    public static final int OFF_IPW_CODE = 0x02C0;
    public static final int OFF_TIMING_CODE = 0x0340;
    public static final int OFF_BOOST_CODE = 0x0440;
    public static final int OFF_CONFIG = 0x0500;
    public static final int OFF_RPM_AXIS = 0x0560;
    public static final int OFF_MAP_AXIS = 0x05A0;
    public static final int OFF_VE_TABLE = 0x05E0;
    public static final int OFF_FLEX_SPARK = 0x09E0;
    public static final int OFF_RI_CODE = 0x0DE0;
    public static final int PATCH_TOTAL_BYTES = 0x1000;
    public static final int RI_RAM_BASE = RAM_OUT_BASE + 0x40;
    public static final int RI_STREET_PERMITS = 0x1FF;

    public static final int FLAG_SD_ACTIVE         = 1 << 0;
    public static final int FLAG_FLEX_VALID        = 1 << 1;
    public static final int FLAG_FAULT_D10         = 1 << 2;
    public static final int FLAG_FAULT_D11         = 1 << 3;
    public static final int FLAG_SAFETY_FP_LOW     = 1 << 4;
    public static final int FLAG_SAFETY_FP_LATCHED = 1 << 5;
    public static final int FLAG_MAP_OVERBOOST     = 1 << 6;
    public static final int FLAG_IPW_CUT_ACTIVE    = 1 << 7;

    public static final int STOCK_MAF_V_HI = 64907;  // ~4.952 V
    public static final int STOCK_MAF_V_LO = 2884;   // ~0.220 V
    public static final float STOCK_MAF_LIMIT_GPS = 300.0f;

    public enum PatchStatus {
        UNSUPPORTED,
        NOT_INSTALLED,
        INSTALLED,
        CONFLICT
    }

    public record StatusReport(
            PatchStatus status,
            String detail,
            boolean mafHookPatched,
            boolean ipwHookPatched,
            boolean timingHookPatched,
            boolean boostHookPatched,
            boolean magicPresent,
            boolean freeSpaceBlank
    ) {}

    public record RevisionProfile(
            String romId,
            int patchBase,
            int ipwHookPtr,
            int timingHookPtr,
            int boostHookPtr,
            int fnBaseIpw,
            int ptrLoadGrev,
            int ptrBaseIpwUs,
            int ptrOemFuelCut,
            int addrInjScaling,
            int addrMafVHi,
            int addrMafVLo,
            int descTimingPower,
            int descTimingCruise,
            int descFuelPol1,
            int descBoostTarget,
            int ptrMapMmhg,
            int ptrRpm,
            int ptrIatC,
            int ptrD10Adc,
            int ptrD11Adc,
            int ptrBaroEng,
            int ptrBaroP24,
            int addrPumpState,
            int addrBaroFailsafe,
            int fnEngineBaro,
            int fnP7,
            int fnP24,
            int fnP39,
            int fnP40,
            int fnP244,
            byte[] sdCodeBytes,
            byte[] ipwCodeBytes,
            byte[] timingCodeBytes,
            byte[] boostCodeBytes,
            byte[] riCodeBytes
    ) {}

    public record Config(
            float kSdConst,
            float fpBoostGateKpa,
            float fpMinDiffKpa,
            float fpRpmGate,
            float mapOverboostKpa,
            boolean flexOnMafEnable,
            boolean flexOnIpwEnable,
            boolean flexTimingEnable,
            boolean flexBoostEnable,
            int fpDebounceTicks,
            float mafLimitMaxGps,
            float injectorFlowScaling,
            float e10BoostCapMmhg,
            float e80BoostCapMmhg,
            float fpCutBoostMmhg
    ) {
        public static Config defaults() {
            return new Config(0.0007131426f, 135.0f, 310.0f, 2500.0f, 335.0f,
                    false, true, true, true, 3, 650.0f, 1385.3f, 1790.0f, 2415.0f, 1000.0f);
        }

        public Config withFlexOnIpw(boolean onIpw) {
            return new Config(kSdConst, fpBoostGateKpa, fpMinDiffKpa, fpRpmGate, mapOverboostKpa,
                    flexOnMafEnable, onIpw, flexTimingEnable, flexBoostEnable, fpDebounceTicks,
                    mafLimitMaxGps, injectorFlowScaling, e10BoostCapMmhg, e80BoostCapMmhg, fpCutBoostMmhg);
        }

        public Config withFeatureFlags(boolean onMaf, boolean onIpw, boolean timing, boolean boost) {
            return new Config(kSdConst, fpBoostGateKpa, fpMinDiffKpa, fpRpmGate, mapOverboostKpa,
                    onMaf, onIpw, timing, boost, fpDebounceTicks,
                    mafLimitMaxGps, injectorFlowScaling, e10BoostCapMmhg, e80BoostCapMmhg, fpCutBoostMmhg);
        }

        public int featureBitmask() {
            return (flexOnMafEnable ? 1 : 0)
                    | (flexOnIpwEnable ? 2 : 0)
                    | (flexTimingEnable ? 4 : 0)
                    | (flexBoostEnable ? 8 : 0);
        }
    }

    public record PullPoint(float tSec, float rpm, float tpsPct, float mapKpa, float baroKpa, float iatC, float afr) {}

    public record PatchedRom(
            String romId,
            byte[] image,
            RevisionProfile profile,
            Config config,
            int sdCodeBytes,
            int ipwCodeBytes,
            int timingCodeBytes,
            int boostCodeBytes,
            int riCodeBytes,
            int updatedChecksumBlocks,
            boolean checksumsValid
    ) {
        public int codeBytes() { return sdCodeBytes + ipwCodeBytes + timingCodeBytes + boostCodeBytes + riCodeBytes; }
    }

    public record RiTelemetry(
            int phase,
            boolean omitFuel,
            int nextCut,
            int cutsC1,
            int cutsC3,
            int cutsC2,
            int cutsC4
    ) {
        public String phaseName() {
            return switch (phase) {
                case 0 -> "LOCKED";
                case 1 -> "QUALIFY";
                case 2 -> "READY";
                case 3 -> "WAIT";
                case 4 -> "ACTIVE";
                default -> "UNK";
            };
        }
        public int totalCuts() { return cutsC1 + cutsC3 + cutsC2 + cutsC4; }
    }

    public record Telemetry(
            int magic,
            int tickCount,
            float ethanolPct,
            float flexFuelMult,
            float railKpaAbs,
            float fpDiffKpa,
            float sdVePct,
            float sdMafGps,
            int statusFlags,
            int fpLowTicks,
            float mapKpa,
            float iatC,
            float flexTimingAdderDeg,
            float flexTargetBoostKpa,
            float mafOutGps
    ) {
        public boolean sdActive() { return (statusFlags & FLAG_SD_ACTIVE) != 0; }
        public boolean flexValid() { return (statusFlags & FLAG_FLEX_VALID) != 0; }
        public boolean faultD10() { return (statusFlags & FLAG_FAULT_D10) != 0; }
        public boolean faultD11() { return (statusFlags & FLAG_FAULT_D11) != 0; }
        public boolean safetyFpLow() { return (statusFlags & FLAG_SAFETY_FP_LOW) != 0; }
        public boolean safetyFpLatched() { return (statusFlags & FLAG_SAFETY_FP_LATCHED) != 0; }
        public boolean overboost() { return (statusFlags & FLAG_MAP_OVERBOOST) != 0; }
        public boolean ipwCutActive() { return (statusFlags & FLAG_IPW_CUT_ACTIVE) != 0; }
    }

    private static final String RESOURCE_PATH = "/sti/sd-flex-patch.json";
    private static Bundle cachedBundle;

    private record Bundle(
            String source,
            float[] rpmAxis,
            float[] mapAxisKpa,
            float[][] vePct,
            float[][] flexSparkDeg,
            List<PullPoint> log630Pull,
            Map<String, RevisionProfile> revisions
    ) {}

    private StiSdFlexPatch() {}

    private static synchronized Bundle bundle() {
        if (cachedBundle != null) return cachedBundle;
        try (InputStream in = StiSdFlexPatch.class.getResourceAsStream(RESOURCE_PATH)) {
            if (in == null) throw new IllegalStateException("Missing resource " + RESOURCE_PATH);
            JsonObject root = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), JsonObject.class);
            float[] rpmAxis = readFloatArray(root.getAsJsonArray("rpmAxis"));
            float[] mapAxis = readFloatArray(root.getAsJsonArray("mapAxisKpa"));
            float[][] vePct = readFloatGrid(root.getAsJsonArray("vePct"));
            float[][] flexSpark = readFloatGrid(root.getAsJsonArray("flexSparkDeg"));

            List<PullPoint> pull = new ArrayList<>();
            for (var el : root.getAsJsonArray("log630Pull")) {
                JsonObject p = el.getAsJsonObject();
                pull.add(new PullPoint(
                        p.get("t").getAsFloat(), p.get("rpm").getAsFloat(), p.get("tps").getAsFloat(),
                        p.get("map_kpa").getAsFloat(), p.get("baro_kpa").getAsFloat(),
                        p.get("iat_c").getAsFloat(), p.get("afr").getAsFloat()
                ));
            }
            Map<String, RevisionProfile> revs = new LinkedHashMap<>();
            JsonObject revsObj = root.getAsJsonObject("revisions");
            for (String id : revsObj.keySet()) {
                JsonObject r = revsObj.getAsJsonObject(id);
                revs.put(id, new RevisionProfile(
                        id,
                        r.get("patch_base").getAsInt(),
                        r.get("ipw_hook_ptr").getAsInt(),
                        r.get("timing_hook_ptr").getAsInt(),
                        r.get("boost_hook_ptr").getAsInt(),
                        r.get("fn_base_ipw").getAsInt(),
                        r.get("ptr_load_grev").getAsInt(),
                        r.get("ptr_base_ipw_us").getAsInt(),
                        r.get("ptr_oem_fuel_cut").getAsInt(),
                        r.get("addr_inj_scaling").getAsInt(),
                        r.has("addr_maf_v_hi") ? r.get("addr_maf_v_hi").getAsInt() : ("AE5R200V".equals(id) ? 0x0DFA38 : 0x0DF89C),
                        r.has("addr_maf_v_lo") ? r.get("addr_maf_v_lo").getAsInt() : ("AE5R200V".equals(id) ? 0x0DFA3A : 0x0DF89E),
                        r.get("desc_timing_power").getAsInt(),
                        r.get("desc_timing_cruise").getAsInt(),
                        r.get("desc_fuel_pol1").getAsInt(),
                        r.get("desc_boost_target").getAsInt(),
                        r.get("ptr_map_mmhg").getAsInt(),
                        r.get("ptr_rpm").getAsInt(),
                        r.get("ptr_iat_c").getAsInt(),
                        r.get("ptr_d10_adc").getAsInt(),
                        r.get("ptr_d11_adc").getAsInt(),
                        r.get("ptr_baro_eng").getAsInt(),
                        r.get("ptr_baro_p24").getAsInt(),
                        r.get("addr_pump_state").getAsInt(),
                        r.get("addr_baro_failsafe").getAsInt(),
                        r.get("fn_engine_baro").getAsInt(),
                        r.get("fn_p7").getAsInt(),
                        r.get("fn_p24").getAsInt(),
                        r.get("fn_p39").getAsInt(),
                        r.get("fn_p40").getAsInt(),
                        r.get("fn_p244").getAsInt(),
                        hexToBytes(r.get("sdCodeHex").getAsString()),
                        hexToBytes(r.get("ipwCodeHex").getAsString()),
                        hexToBytes(r.get("timingCodeHex").getAsString()),
                        hexToBytes(r.get("boostCodeHex").getAsString()),
                        hexToBytes(r.get("riCodeHex").getAsString())
                ));
            }
            cachedBundle = new Bundle(root.get("source").getAsString(), rpmAxis, mapAxis, vePct, flexSpark,
                    List.copyOf(pull), Map.copyOf(revs));
            return cachedBundle;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load " + RESOURCE_PATH, e);
        }
    }

    public static boolean supports(String romId) {
        return romId != null && bundle().revisions().containsKey(romId);
    }

    public static RevisionProfile profile(String romId) {
        RevisionProfile p = bundle().revisions().get(romId);
        if (p == null) throw new IllegalArgumentException("Unsupported 2015 STI ROM revision: " + romId);
        return p;
    }

    public static String seedSource() { return bundle().source(); }
    public static float[] defaultRpmAxis() { return bundle().rpmAxis().clone(); }
    public static float[] defaultMapAxisKpa() { return bundle().mapAxisKpa().clone(); }
    public static List<PullPoint> log630Pull() { return bundle().log630Pull(); }

    public static float[][] defaultVePct() { return copyGrid(bundle().vePct()); }
    public static float[][] defaultFlexSparkDeg() { return copyGrid(bundle().flexSparkDeg()); }

    private static boolean hasSdf3HooksAndMagic(byte[] rom, RevisionProfile p) {
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        return buf.getInt(MAF_HOOK_PTR_ADDR) == (p.patchBase() + OFF_SD_CODE)
                && buf.getInt(p.ipwHookPtr()) == (p.patchBase() + OFF_IPW_CODE)
                && buf.getInt(p.timingHookPtr()) == (p.patchBase() + OFF_TIMING_CODE)
                && buf.getInt(p.boostHookPtr()) == (p.patchBase() + OFF_BOOST_CODE)
                && buf.getInt(p.patchBase() + OFF_CONFIG + 0x3C) == PATCH_MAGIC;
    }

    public static boolean isPatched(byte[] rom, String romId) {
        if (rom == null || rom.length != ROM_SIZE || !supports(romId)) return false;
        RevisionProfile p = profile(romId);
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        // H-10 fix: require relocated safe RAM_OUT_BASE (0xFFFF1F00), rejecting legacy 0xFFFFB000 collisions!
        return hasSdf3HooksAndMagic(rom, p)
                && buf.getInt(p.patchBase() + OFF_CONFIG + 0x14) == RAM_OUT_BASE;
    }

    public static StatusReport inspectStatus(byte[] rom, String romId) {
        if (rom == null || rom.length != ROM_SIZE || !supports(romId)) {
            return new StatusReport(PatchStatus.UNSUPPORTED,
                    "SDF3 SH-2E patch supports 2015 USDM STI (AE5R100V / AE5R200V) only.",
                    false, false, false, false, false, false);
        }
        RevisionProfile p = profile(romId);
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        int mafPtr = buf.getInt(MAF_HOOK_PTR_ADDR);
        int ipwPtr = buf.getInt(p.ipwHookPtr());
        int timPtr = buf.getInt(p.timingHookPtr());
        int bstPtr = buf.getInt(p.boostHookPtr());

        boolean mafPatched = mafPtr == (p.patchBase() + OFF_SD_CODE);
        boolean ipwPatched = ipwPtr == (p.patchBase() + OFF_IPW_CODE);
        boolean timPatched = timPtr == (p.patchBase() + OFF_TIMING_CODE);
        boolean bstPatched = bstPtr == (p.patchBase() + OFF_BOOST_CODE);
        boolean magicOk = buf.getInt(p.patchBase() + OFF_CONFIG + 0x3C) == PATCH_MAGIC;

        boolean blank = true;
        for (int i = 0; i < PATCH_TOTAL_BYTES; i++) {
            if ((rom[p.patchBase() + i] & 0xFF) != 0xFF) {
                blank = false;
                break;
            }
        }

        if (mafPatched && ipwPatched && timPatched && bstPatched && magicOk) {
            int ramOutBase = buf.getInt(p.patchBase() + OFF_CONFIG + 0x14);
            if (ramOutBase != RAM_OUT_BASE) {
                return new StatusReport(PatchStatus.CONFLICT,
                        String.format("Legacy SDF3 RAM base 0x%08X collides with OEM ring buffer (expected 0x%08X); re-apply or revert.",
                                ramOutBase, RAM_OUT_BASE),
                        true, true, true, true, true, false);
            }
            return new StatusReport(PatchStatus.INSTALLED,
                    String.format("Installed (SDF3 v3 quad-hook @ 0x%06X, RAM 0x%08X)", p.patchBase(), ramOutBase),
                    true, true, true, true, true, false);
        }

        boolean allStock = mafPtr == STOCK_MAF_LOOKUP_ADDR
                && ipwPtr == STOCK_CLAMP_ADDR
                && timPtr == STOCK_3D_LOOKUP_ADDR
                && bstPtr == STOCK_3D_LOOKUP_ADDR;
        if (allStock && blank) {
            return new StatusReport(PatchStatus.NOT_INSTALLED,
                    String.format("Not installed (stock hooks & blank 0x%06X..0x%06X ready)",
                            p.patchBase(), p.patchBase() + PATCH_TOTAL_BYTES),
                    false, false, false, false, false, true);
        }

        return new StatusReport(PatchStatus.CONFLICT,
                String.format("Conflict: hooks=[%s,%s,%s,%s] magic=%s freeSpaceBlank=%s",
                        mafPatched, ipwPatched, timPatched, bstPatched, magicOk, blank),
                mafPatched, ipwPatched, timPatched, bstPatched, magicOk, blank);
    }

    public static Config readConfig(byte[] rom, String romId) throws IOException {
        if (!isPatched(rom, romId)) {
            throw new IOException("SDF3 patch is not installed in " + romId);
        }
        RevisionProfile p = profile(romId);
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        int c = p.patchBase() + OFF_CONFIG;
        int flexMode = buf.getInt(c + 0x2C);
        return new Config(
                buf.getFloat(c + 0x18),
                buf.getFloat(c + 0x1C),
                buf.getFloat(c + 0x20),
                buf.getFloat(c + 0x24),
                buf.getFloat(c + 0x28),
                (flexMode & 1) != 0,
                (flexMode & 2) != 0,
                (flexMode & 4) != 0,
                (flexMode & 8) != 0,
                buf.getInt(c + 0x30),
                buf.getFloat(MAF_LIMIT_MAX_ADDR),
                buf.getFloat(p.addrInjScaling()),
                buf.getFloat(c + 0x40),
                buf.getFloat(c + 0x44),
                buf.getFloat(c + 0x48)
        );
    }

    /**
     * Updates ONLY the SDF3 configuration block, MAF limit, and injector flow scaling on an already
     * patched ROM without overwriting user-tuned 16x16 Speed Density VE or Flex Spark tables.
     */
    public static StiChecksum.UpdateResult updateConfig(byte[] patchedRom, String romId, Config config) throws IOException {
        if (patchedRom == null || patchedRom.length != ROM_SIZE) {
            throw new IOException("Expected a 1,048,576-byte SH7058 ROM image.");
        }
        if (!isPatched(patchedRom, romId)) {
            throw new IOException("SDF3 patch is not installed in " + romId);
        }
        if (config == null) {
            throw new IOException("SDF3 configuration is required.");
        }
        RevisionProfile prof = profile(romId);
        byte[] out = patchedRom.clone();
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);
        int cfgOff = prof.patchBase() + OFF_CONFIG;
        buf.putFloat(cfgOff + 0x18, config.kSdConst());
        buf.putFloat(cfgOff + 0x1C, config.fpBoostGateKpa());
        buf.putFloat(cfgOff + 0x20, config.fpMinDiffKpa());
        buf.putFloat(cfgOff + 0x24, config.fpRpmGate());
        buf.putFloat(cfgOff + 0x28, config.mapOverboostKpa());
        buf.putInt(cfgOff + 0x2C, config.featureBitmask());
        buf.putInt(cfgOff + 0x30, config.fpDebounceTicks());
        buf.putFloat(cfgOff + 0x40, config.e10BoostCapMmhg());
        buf.putFloat(cfgOff + 0x44, config.e80BoostCapMmhg());
        buf.putFloat(cfgOff + 0x48, config.fpCutBoostMmhg());
        buf.putFloat(MAF_LIMIT_MAX_ADDR, config.mafLimitMaxGps());
        buf.putFloat(prof.addrInjScaling(), config.injectorFlowScaling());
        return StiChecksum.update(out);
    }

    /**
     * Cleanly reverts an installed SDF3 v3 quad-hook patch back to stock literal-pool pointers,
     * re-blanks the 4 KiB free-flash region to {@code 0xFF}, restores stock MAF limit and voltage
     * fault bounds, and updates all 12/12 SH7058 ROM checksums.
     */
    public static StiChecksum.UpdateResult revert(byte[] patchedRom, String romId) throws IOException {
        if (patchedRom == null || patchedRom.length != ROM_SIZE) {
            throw new IOException("Expected a 1,048,576-byte SH7058 ROM image.");
        }
        RevisionProfile prof = profile(romId);
        StatusReport status = inspectStatus(patchedRom, romId);
        if (status.status() != PatchStatus.INSTALLED && !hasSdf3HooksAndMagic(patchedRom, prof)) {
            throw new IOException("Cannot revert SDF3 patch: " + status.detail());
        }
        byte[] out = patchedRom.clone();
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);

        buf.putInt(MAF_HOOK_PTR_ADDR, STOCK_MAF_LOOKUP_ADDR);
        buf.putInt(prof.ipwHookPtr(), STOCK_CLAMP_ADDR);
        buf.putInt(prof.timingHookPtr(), STOCK_3D_LOOKUP_ADDR);
        buf.putInt(prof.boostHookPtr(), STOCK_3D_LOOKUP_ADDR);
        java.util.Arrays.fill(out, prof.patchBase(), prof.patchBase() + PATCH_TOTAL_BYTES, (byte) 0xFF);
        buf.putFloat(MAF_LIMIT_MAX_ADDR, STOCK_MAF_LIMIT_GPS);
        buf.putShort(prof.addrMafVHi(), (short) STOCK_MAF_V_HI);
        buf.putShort(prof.addrMafVLo(), (short) STOCK_MAF_V_LO);

        return StiChecksum.update(out);
    }

    public static PatchedRom apply(byte[] stockRom, String romId, Config config) throws IOException {
        return apply(stockRom, romId, config, defaultVePct(), defaultFlexSparkDeg());
    }

    public static PatchedRom apply(byte[] stockRom, String romId, Config config,
                                   float[][] veGridPct, float[][] flexSparkDeg) throws IOException {
        if (stockRom == null || stockRom.length != ROM_SIZE) {
            throw new IOException("Expected a 1,048,576-byte SH7058 ROM image.");
        }
        RevisionProfile prof = profile(romId);
        Config cfg = config != null ? config : Config.defaults();
        byte[] out = stockRom.clone();
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);

        boolean alreadyPatched = isPatched(stockRom, romId) || hasSdf3HooksAndMagic(stockRom, prof);
        if (!alreadyPatched) {
            for (int i = 0; i < PATCH_TOTAL_BYTES; i++) {
                if ((stockRom[prof.patchBase() + i] & 0xFF) != 0xFF) {
                    throw new IOException(String.format(
                            "Free-flash target 0x%06X..0x%06X is not blank 0xFF (offset +0x%X = 0x%02X).",
                            prof.patchBase(), prof.patchBase() + PATCH_TOTAL_BYTES, i, stockRom[prof.patchBase() + i] & 0xFF));
                }
            }
            if (buf.getInt(MAF_HOOK_PTR_ADDR) != STOCK_MAF_LOOKUP_ADDR) throw new IOException("Unexpected MAF hook ptr");
            if (buf.getInt(prof.ipwHookPtr()) != STOCK_CLAMP_ADDR) throw new IOException("Unexpected IPW hook ptr");
            if (buf.getInt(prof.timingHookPtr()) != STOCK_3D_LOOKUP_ADDR) throw new IOException("Unexpected Timing hook ptr");
            if (buf.getInt(prof.boostHookPtr()) != STOCK_3D_LOOKUP_ADDR) throw new IOException("Unexpected Boost hook ptr");
        }

        System.arraycopy(prof.sdCodeBytes(), 0, out, prof.patchBase() + OFF_SD_CODE, prof.sdCodeBytes().length);
        System.arraycopy(prof.ipwCodeBytes(), 0, out, prof.patchBase() + OFF_IPW_CODE, prof.ipwCodeBytes().length);
        System.arraycopy(prof.timingCodeBytes(), 0, out, prof.patchBase() + OFF_TIMING_CODE, prof.timingCodeBytes().length);
        System.arraycopy(prof.boostCodeBytes(), 0, out, prof.patchBase() + OFF_BOOST_CODE, prof.boostCodeBytes().length);
        System.arraycopy(prof.riCodeBytes(), 0, out, prof.patchBase() + OFF_RI_CODE, prof.riCodeBytes().length);

        int flexMode = cfg.featureBitmask();
        int cfgOff = prof.patchBase() + OFF_CONFIG;
        buf.putInt(cfgOff + 0x00, prof.ptrMapMmhg());
        buf.putInt(cfgOff + 0x04, prof.ptrRpm());
        buf.putInt(cfgOff + 0x08, prof.ptrIatC());
        buf.putInt(cfgOff + 0x0C, prof.ptrD10Adc());
        buf.putInt(cfgOff + 0x10, prof.ptrD11Adc());
        buf.putInt(cfgOff + 0x14, RAM_OUT_BASE);
        buf.putFloat(cfgOff + 0x18, cfg.kSdConst());
        buf.putFloat(cfgOff + 0x1C, cfg.fpBoostGateKpa());
        buf.putFloat(cfgOff + 0x20, cfg.fpMinDiffKpa());
        buf.putFloat(cfgOff + 0x24, cfg.fpRpmGate());
        buf.putFloat(cfgOff + 0x28, cfg.mapOverboostKpa());
        buf.putInt(cfgOff + 0x2C, flexMode);
        buf.putInt(cfgOff + 0x30, cfg.fpDebounceTicks());
        buf.putInt(cfgOff + 0x34, prof.ptrOemFuelCut());
        buf.putInt(cfgOff + 0x38, 16);
        buf.putInt(cfgOff + 0x3C, PATCH_MAGIC);
        buf.putFloat(cfgOff + 0x40, cfg.e10BoostCapMmhg());
        buf.putFloat(cfgOff + 0x44, cfg.e80BoostCapMmhg());
        buf.putFloat(cfgOff + 0x48, cfg.fpCutBoostMmhg());

        float[] rpmAxis = bundle().rpmAxis();
        float[] mapAxis = bundle().mapAxisKpa();
        for (int i = 0; i < 16; i++) buf.putFloat(prof.patchBase() + OFF_RPM_AXIS + i * 4, rpmAxis[i]);
        for (int i = 0; i < 16; i++) buf.putFloat(prof.patchBase() + OFF_MAP_AXIS + i * 4, mapAxis[i]);
        writeGrid(buf, prof.patchBase() + OFF_VE_TABLE, veGridPct, 20.0f, 175.0f, "VE");
        writeGrid(buf, prof.patchBase() + OFF_FLEX_SPARK, flexSparkDeg, -20.0f, 25.0f, "FlexSpark");

        buf.putInt(MAF_HOOK_PTR_ADDR, prof.patchBase() + OFF_SD_CODE);
        buf.putInt(prof.ipwHookPtr(), prof.patchBase() + OFF_IPW_CODE);
        buf.putInt(prof.timingHookPtr(), prof.patchBase() + OFF_TIMING_CODE);
        buf.putInt(prof.boostHookPtr(), prof.patchBase() + OFF_BOOST_CODE);
        buf.putFloat(MAF_LIMIT_MAX_ADDR, cfg.mafLimitMaxGps());
        buf.putFloat(prof.addrInjScaling(), cfg.injectorFlowScaling());
        // Disable unplugged-MAF voltage failsafe (0x00495A) so Speed Density runs cleanly with no MAF sensor
        buf.putShort(prof.addrMafVHi(), (short) 65535);
        buf.putShort(prof.addrMafVLo(), (short) 0);

        StiChecksum.UpdateResult chk = StiChecksum.update(out);
        return new PatchedRom(romId, chk.image(), prof, cfg,
                prof.sdCodeBytes().length, prof.ipwCodeBytes().length,
                prof.timingCodeBytes().length, prof.boostCodeBytes().length,
                prof.riCodeBytes().length,
                chk.updatedBlocks(), chk.report().valid());
    }

    public static RiTelemetry readRiTelemetry(Sh2eEmulator emu) {
        return new RiTelemetry(
                emu.readU32(RI_RAM_BASE + 0x14),
                emu.readU32(RI_RAM_BASE + 0x24) != 0,
                emu.readU32(RI_RAM_BASE + 0x1C),
                emu.readU32(RI_RAM_BASE + 0x28),
                emu.readU32(RI_RAM_BASE + 0x2C),
                emu.readU32(RI_RAM_BASE + 0x30),
                emu.readU32(RI_RAM_BASE + 0x34)
        );
    }

    public static Telemetry readTelemetry(Sh2eEmulator emu) {
        return new Telemetry(
                emu.readU32(RAM_OUT_BASE + 0x00),
                emu.readU32(RAM_OUT_BASE + 0x04),
                emu.readF32(RAM_OUT_BASE + 0x08),
                emu.readF32(RAM_OUT_BASE + 0x0C),
                emu.readF32(RAM_OUT_BASE + 0x10),
                emu.readF32(RAM_OUT_BASE + 0x14),
                emu.readF32(RAM_OUT_BASE + 0x18),
                emu.readF32(RAM_OUT_BASE + 0x1C),
                emu.readU32(RAM_OUT_BASE + 0x20),
                emu.readU32(RAM_OUT_BASE + 0x24),
                emu.readF32(RAM_OUT_BASE + 0x28),
                emu.readF32(RAM_OUT_BASE + 0x2C),
                emu.readF32(RAM_OUT_BASE + 0x30),
                emu.readF32(RAM_OUT_BASE + 0x34),
                emu.readF32(0xFFFF40B4)
        );
    }

    private static void writeGrid(ByteBuffer buf, int baseOff, float[][] grid, float minVal, float maxVal, String name) throws IOException {
        if (grid == null || grid.length != 16) {
            throw new IOException("Expected 16x16 grid for " + name);
        }
        for (int r = 0; r < 16; r++) {
            if (grid[r] == null || grid[r].length != 16) {
                throw new IOException("Expected 16 columns in row " + r + " for " + name);
            }
            for (int c = 0; c < 16; c++) {
                float v = grid[r][c];
                if (!Float.isFinite(v) || v < minVal || v > maxVal) {
                    throw new IOException(String.format("Invalid %s[%d][%d]=%s (expected %.1f..%.1f)", name, r, c, v, minVal, maxVal));
                }
                buf.putFloat(baseOff + (r * 16 + c) * 4, v);
            }
        }
    }

    private static float[][] copyGrid(float[][] src) {
        float[][] copy = new float[src.length][];
        for (int i = 0; i < src.length; i++) copy[i] = src[i].clone();
        return copy;
    }

    private static float[][] readFloatGrid(JsonArray rows) {
        float[][] grid = new float[rows.size()][];
        for (int i = 0; i < rows.size(); i++) grid[i] = readFloatArray(rows.get(i).getAsJsonArray());
        return grid;
    }

    private static float[] readFloatArray(JsonArray arr) {
        float[] out = new float[arr.size()];
        for (int i = 0; i < arr.size(); i++) out[i] = arr.get(i).getAsFloat();
        return out;
    }

    private static byte[] hexToBytes(String hex) {
        int n = hex.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return out;
    }
}
