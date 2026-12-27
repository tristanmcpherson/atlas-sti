package com.github.manevolent.atlas.logic.subaru;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Closed-loop 2015 USDM WRX STI Virtual Car Plant coupled directly to {@link Sh2eEmulator}
 * executing the FULL downstream OEM SH7058 pipeline on {@code AE5R100V}/{@code AE5R200V}:
 * {@code Raw ADCs -> P244 -> Engine Baro -> v2 SD/Flex/FP Hook -> OEM 650 g/s MAF Limit ->
 * OEM Engine Load -> Real 3D Timing & POL Fueling (0x000BEA18) -> Real OEM Base IPW Flex &
 * Hard 0.00 ms Fuel Cut (0x0377F8/0x0379B4) -> Real SSM2 Getters}.
 */
public final class StiCarSimulator {
    public static final double MMHG_PER_KPA = 1.0 / 0.13332237;
    public static final double PSI_PER_KPA = 0.14503774;
    public static final int HISTORY_LIMIT = 240;

    public enum Scenario {
        LOG630_WOT_PULL("Real Log-630 3rd-Gear WOT Pull (3,200 -> 6,800 RPM, 31 psi)"),
        ROTATIONAL_IDLE("Rotational Idle — EJ257 1-3-2-4 Rally Chop (50% Bypass, SH-2E)"),
        WARM_IDLE_HEATSOAK("Warm Idle & Heat-Soak (85 -> 103 °C, 950 RPM)"),
        ALTITUDE_CLIMB("Altitude Climb (Sea Level 101 kPa -> 7,000 ft 78 kPa)"),
        FLEX_TRANSITION("Flex Fuel Sweep on D10 (E10 -> E50 -> E85, Constant Load)"),
        FUEL_PUMP_SAG("Fuel Pump Failure Under 24 psi Boost (Real 0.00 ms OEM Cut)"),
        MANUAL_BENCH("Manual Live Dyno / Bench Control (Sliders)");

        public final String label;
        Scenario(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public record RiControls(
            boolean switchOn,
            int cadence,
            double targetRpm,
            boolean tapPedalDisarm,
            boolean overheat112
    ) {
        public static RiControls defaults() {
            return new RiControls(true, 1, 1050.0, false, false);
        }
    }

    public record FaultControls(
            boolean p2257Active,
            boolean d9BaroUnplugged,
            boolean d10FlexUnplugged,
            boolean d11PumpSag,
            boolean d11SensorUnplugged
    ) {
        public static FaultControls none() {
            return new FaultControls(false, false, false, false, false);
        }
    }

    public record ManualInputs(
            double rpm,
            double mapKpa,
            double iatC,
            double ambientBaroKpa,
            double ethanolPct,
            double baseDiffFpPsi
    ) {
        public static ManualInputs defaults() {
            return new ManualInputs(3500.0, 180.0, 30.0, 99.5, 78.0, 58.0);
        }
    }

    public record Frame(
            int tick,
            double timeSec,
            double plantRpm,
            double plantMapKpa,
            double plantAmbientBaroKpa,
            double plantIatC,
            double plantEctC,
            double plantTpsPct,
            double plantEthanolPct,
            double plantRailKpaAbs,
            StiSdFlexPatch.Telemetry ecu,
            double ecuP244Kpa,
            double ecuEngineBaroKpa,
            int ecuP244FaultCode,
            boolean baroLocked760,
            // Real downstream OEM SH-2E outputs!
            double oemLoadGRev,
            double oemBaseTimingDeg,
            double oemTargetAfr,
            double oemTargetBoostPsi,
            double oemBaseIpwMs,
            double oemFinalIpwMs,
            double oemIdcPct,
            int oemFuelCutByte,
            int ssmP7MapKpa,
            int ssmP24BaroKpa,
            int ssmP39D11Raw,
            int ssmP40D10Raw,
            int ssmP244SecAirKpa,
            double estWheelHp,
            boolean safetyCutApplied,
            StiSdFlexPatch.RiTelemetry ri,
            int riCylinder,
            int sh2eStepsThisTick,
            long sh2eTotalSteps,
            int maxStackSdBytes,
            int maxStackIpwBytes,
            long totalIsrPreemptions,
            int abiClobberCount
    ) {}

    private final StiSdFlexPatch.PatchedRom patchedRom;
    private final Sh2eEmulator emu;
    private final StiSdFlexPatch.RevisionProfile prof;
    private final float mafLimitMax;
    private final List<StiSdFlexPatch.PullPoint> pullTrace;
    private final Deque<Frame> history = new ArrayDeque<>(HISTORY_LIMIT + 4);

    private Scenario scenario = Scenario.LOG630_WOT_PULL;
    private FaultControls faults = FaultControls.none();
    private ManualInputs manual = ManualInputs.defaults();
    private RiControls riControls = RiControls.defaults();
    private static final int[] FIRING_ORDER = {1, 3, 2, 4};
    private double riRpmState = 960.0;
    private double riMapState = 35.0;
    private int tick;
    private int abiClobberCount;
    private int maxStackSdBytes;
    private int maxStackIpwBytes;
    private long totalIsrPreemptions;
    private boolean safetyCutLatchedInPlant;

    public StiCarSimulator(byte[] stockRom, String romId, StiSdFlexPatch.Config config) throws IOException {
        this.patchedRom = StiSdFlexPatch.apply(stockRom, romId, config);
        this.prof = patchedRom.profile();
        this.emu = new Sh2eEmulator(patchedRom.image(), true);
        this.mafLimitMax = ByteBuffer.wrap(patchedRom.image()).order(ByteOrder.BIG_ENDIAN)
                .getFloat(StiSdFlexPatch.MAF_LIMIT_MAX_ADDR);
        this.pullTrace = StiSdFlexPatch.log630Pull();
        reset();
    }

    public StiSdFlexPatch.PatchedRom patchedRom() { return patchedRom; }
    public Scenario scenario() { return scenario; }
    public FaultControls faults() { return faults; }
    public ManualInputs manual() { return manual; }
    public List<Frame> history() { return List.copyOf(history); }
    public Frame latest() { return history.peekLast(); }

    public void setScenario(Scenario scenario) {
        if (this.scenario != scenario) {
            this.scenario = scenario;
            reset();
        }
    }

    public void setFaults(FaultControls faults) { this.faults = faults; }
    public void setManual(ManualInputs manual) { this.manual = manual; }
    public RiControls riControls() { return riControls; }
    public void setRiControls(RiControls riControls) { this.riControls = riControls; }

    public void clearFpLatch() {
        int cur = emu.readU32(StiSdFlexPatch.RAM_OUT_BASE + 0x20);
        emu.writeU32(StiSdFlexPatch.RAM_OUT_BASE + 0x20, cur & ~StiSdFlexPatch.FLAG_SAFETY_FP_LATCHED);
        emu.writeU32(StiSdFlexPatch.RAM_OUT_BASE + 0x24, 0);
        emu.writeU8(prof.ptrOemFuelCut(), 0);
        safetyCutLatchedInPlant = false;
    }

    public void reset() {
        emu.resetCpu();
        emu.resetRam();
        history.clear();
        tick = 0;
        abiClobberCount = 0;
        maxStackSdBytes = 0;
        maxStackIpwBytes = 0;
        totalIsrPreemptions = 0;
        safetyCutLatchedInPlant = false;
        riRpmState = 960.0;
        riMapState = 35.0;
        emu.writeF32(0xFFFF2230, (float) (99.5 * MMHG_PER_KPA));
        emu.writeF32(0xFFFF4130, 13.9f);
        emu.writeU16(0xFFFF2F94, 500);
        emu.writeU8(prof.addrPumpState(), 0);
        emu.writeU8(prof.addrBaroFailsafe(), 0);
    }

    public Frame step() {
        double t = tick * 0.05;
        double rpm, mapKpa, ambBaroKpa, iatC, ectC, tpsPct, ethanolPct, baseDiffFpKpa;

        switch (scenario) {
            case LOG630_WOT_PULL -> {
                double cycleT = t % 6.0;
                if (cycleT < 1.0) {
                    rpm = 2800.0 + 400.0 * cycleT;
                    mapKpa = 95.0 + 32.0 * cycleT;
                    ambBaroKpa = 99.5;
                    iatC = 24.0;
                    tpsPct = 35.0 + 55.0 * cycleT;
                } else if (cycleT < 4.9) {
                    StiSdFlexPatch.PullPoint pt = samplePull(cycleT - 1.0);
                    rpm = pt.rpm();
                    mapKpa = pt.mapKpa();
                    ambBaroKpa = pt.baroKpa();
                    iatC = pt.iatC();
                    tpsPct = pt.tpsPct();
                } else {
                    double u = (cycleT - 4.9) / 1.1;
                    rpm = 6750.0 - 3950.0 * u;
                    mapKpa = Math.max(32.0, 305.0 - 270.0 * Math.min(1.0, u * 2.2));
                    ambBaroKpa = 99.5;
                    iatC = 33.0 - 5.0 * u;
                    tpsPct = 0.0;
                }
                ectC = 90.0;
                ethanolPct = 78.0;
                baseDiffFpKpa = 400.0;
            }
            case ROTATIONAL_IDLE -> {
                rpm = riRpmState;
                mapKpa = riMapState;
                ambBaroKpa = 99.5;
                iatC = 32.0;
                ectC = riControls.overheat112() ? 112.0 : 103.0; // Real hot EJ257 idle!
                tpsPct = riMapState > 50.0 ? 22.0 : 2.5;
                ethanolPct = 78.0;
                baseDiffFpKpa = 400.0;
            }
            case WARM_IDLE_HEATSOAK -> {
                rpm = 950.0 + 18.0 * Math.sin(t * 2.1);
                mapKpa = 34.5 + 1.2 * Math.cos(t * 1.7);
                ambBaroKpa = 99.5;
                iatC = 28.0 + Math.min(22.0, t * 1.6);
                ectC = 85.0 + Math.min(18.0, t * 1.4);
                tpsPct = 2.4;
                ethanolPct = 76.0;
                baseDiffFpKpa = 400.0;
            }
            case ALTITUDE_CLIMB -> {
                double prog = 0.5 - 0.5 * Math.cos(Math.min(Math.PI, t * 0.28));
                ambBaroKpa = 101.3 - 23.1 * prog;
                rpm = 3200.0 + 180.0 * Math.sin(t * 0.7);
                mapKpa = ambBaroKpa + 35.0;
                iatC = 25.0 - 6.0 * prog;
                ectC = 92.0;
                tpsPct = 38.0;
                ethanolPct = 75.0;
                baseDiffFpKpa = 400.0;
            }
            case FLEX_TRANSITION -> {
                // Hold steady 5000 RPM / 260 kPa while sweeping E10 -> E85 so user sees constant OEM Load & rising OEM IPW!
                double prog = (t % 10.0) / 10.0;
                ethanolPct = 10.0 + 75.0 * (prog < 0.8 ? prog / 0.8 : 1.0);
                rpm = 5000.0;
                mapKpa = 260.0;
                ambBaroKpa = 99.5;
                iatC = 30.0;
                ectC = 90.0;
                tpsPct = 95.0;
                baseDiffFpKpa = 400.0;
            }
            case FUEL_PUMP_SAG -> {
                double cyc = t % 8.0;
                ambBaroKpa = 99.5;
                ectC = 91.0;
                ethanolPct = 78.0;
                if (cyc < 1.5) {
                    rpm = 3000.0 + 1200.0 * (cyc / 1.5);
                    mapKpa = 105.0 + 161.0 * (cyc / 1.5);
                    tpsPct = 95.0;
                    baseDiffFpKpa = 400.0;
                    iatC = 27.0;
                } else if (cyc < 5.0) {
                    rpm = 4200.0 + 1600.0 * ((cyc - 1.5) / 3.5);
                    mapKpa = 266.0;
                    tpsPct = 98.0;
                    double sag = cyc < 2.2 ? 0.0 : Math.min(1.0, (cyc - 2.2) / 0.6);
                    baseDiffFpKpa = 400.0 - 195.0 * sag;
                    iatC = 30.0 + 4.0 * sag;
                } else {
                    rpm = 3200.0;
                    mapKpa = 45.0;
                    tpsPct = 0.0;
                    baseDiffFpKpa = 400.0;
                    iatC = 29.0;
                }
            }
            default -> {
                rpm = manual.rpm();
                mapKpa = manual.mapKpa();
                ambBaroKpa = manual.ambientBaroKpa();
                iatC = manual.iatC();
                ectC = 90.0;
                tpsPct = mapKpa > 120.0 ? 90.0 : mapKpa > 60.0 ? 30.0 : 3.0;
                ethanolPct = manual.ethanolPct();
                baseDiffFpKpa = manual.baseDiffFpPsi() / PSI_PER_KPA;
            }
        }

        return evaluate(t, rpm, mapKpa, ambBaroKpa, iatC, ectC, tpsPct, ethanolPct, baseDiffFpKpa);
    }

    /** Open-loop inputs for replay. A simulated cut must never rewrite the recorded pressure trace. */
    public Frame stepRecorded(double timeSec, double rpm, double mapKpa, double baroKpa, double iatC,
                              double ectC, double tpsPct, double ethanolPct, double differentialKpa) {
        if (scenario != Scenario.MANUAL_BENCH || !faults.equals(FaultControls.none()))
            throw new IllegalStateException("Replay needs an isolated manual simulator without plant faults.");
        return evaluate(timeSec, rpm, mapKpa, baroKpa, iatC, ectC, tpsPct, ethanolPct, differentialKpa);
    }

    private Frame evaluate(double t, double rpm, double mapKpa, double ambBaroKpa, double iatC,
                           double ectC, double tpsPct, double ethanolPct, double baseDiffFpKpa) {
        // Real closed-loop ECU fuel cut reaction in virtual car (driven by real OEM 0xFFFF8068/807C!)
        boolean cutApplied = false;
        if (scenario != Scenario.MANUAL_BENCH && safetyCutLatchedInPlant && mapKpa > 135.0) {
            mapKpa = 115.0;
            tpsPct = 15.0;
            cutApplied = true;
        }

        double effDiffFpKpa = baseDiffFpKpa - (faults.d11PumpSag() ? (28.0 / PSI_PER_KPA) : 0.0);
        double railKpaAbs = Math.max(101.3, mapKpa + effDiffFpKpa);

        double vD9 = faults.d9BaroUnplugged() ? 0.02 : (ambBaroKpa * MMHG_PER_KPA - 300.0) / 165.0;
        int adcD9 = voltsToAdc16(vD9);
        double vD10 = faults.d10FlexUnplugged() ? 0.04 : 0.50 + (ethanolPct / 25.0);
        double vD11 = faults.d11SensorUnplugged() ? 0.04 : 0.50 + (railKpaAbs - 101.3) / 172.425;

        emu.writeU16(0xFFFF402E, adcD9);
        emu.writeU16(0xFFFF410C, adcD9);
        emu.writeF32(prof.ptrMapMmhg(), (float) (mapKpa * MMHG_PER_KPA));
        emu.writeF32(prof.ptrRpm(), (float) rpm);
        emu.writeF32(prof.ptrIatC(), (float) iatC);
        emu.writeF32(0xFFFF4144, (float) ectC);
        emu.writeU16(prof.ptrD10Adc(), voltsToAdc16(vD10));
        emu.writeU16(prof.ptrD11Adc(), voltsToAdc16(vD11));
        emu.writeF32(0xFFFF4130, 13.9f);
        emu.writeU16(0xFFFF2F94, 500);
        emu.writeU8(prof.addrPumpState(), 0);

        int stepsTick = 0;

        // 1) Stock P244 ADC HAL + fault detector
        stepsTick += execChecked(0x005600, 0).steps();
        Sh2eEmulator.CallReport p244Rep = execChecked(0x005642, 0);
        stepsTick += p244Rep.steps();
        int p244FaultCode = p244Rep.r0();
        double ecuP244Kpa = emu.readF32(0xFFFF4108) / MMHG_PER_KPA;

        // 2) Stock Engine-Control Baro updater (with P2432/P2433 or P2257 760 mmHg lock)
        boolean baroFailsafeActive = (p244FaultCode != 0) || faults.p2257Active();
        emu.writeU8(prof.addrBaroFailsafe(), baroFailsafeActive ? 1 : 0);
        for (int b = 0; b < 8; b++) stepsTick += execChecked(prof.fnEngineBaro(), 0).steps();
        float engBaroMmhg = emu.readF32(0xFFFF2230);
        emu.writeF32(prof.ptrBaroEng(), engBaroMmhg);
        emu.writeF32(prof.ptrBaroP24(), engBaroMmhg);
        double ecuEngBaroKpa = engBaroMmhg / MMHG_PER_KPA;

        // 3) Hook #1: Real 0x004938 MAF -> v2 SH-2E SD/Flex/FP patch (with periodic ISR red-zone stress!)
        int isrStride = (tick % 10 == 0) ? 4 : 0;
        Sh2eEmulator.CallReport sdRep = execChecked(0x004938, isrStride);
        stepsTick += sdRep.steps();
        maxStackSdBytes = Math.max(maxStackSdBytes, sdRep.maxStackDepthBytes());
        totalIsrPreemptions += sdRep.isrPreemptionsTested();
        StiSdFlexPatch.Telemetry telem = StiSdFlexPatch.readTelemetry(emu);

        // 4) Real OEM MAF Limit (0x0C4AC8 -> 650 g/s) & Engine Load (0xFFFF66A4 / 0xFFFF66B8)
        double mafClamped = Math.min(telem.mafOutGps(), mafLimitMax);
        double oemLoadGRev = rpm > 100.0 ? (mafClamped * 60.0 / rpm) : 0.0;
        emu.writeF32(prof.ptrLoadGrev(), (float) oemLoadGRev);

        // 5) Hook #3 (Real OEM Base Timing + 16x16 Haltech 5863 Flex Spark Blend) &
        //    Hook #4 (Real OEM Target Boost Flex Blend + FP Safety Boost Drop) & POL Fueling
        int timHookEntry = emu.readU32(prof.timingHookPtr());
        emu.setR(4, prof.descTimingPower());
        emu.setFr(4, (float) oemLoadGRev);
        emu.setFr(5, (float) rpm);
        Sh2eEmulator.CallReport timRep = execChecked(timHookEntry, isrStride > 0 ? 4 : 0);
        stepsTick += timRep.steps();
        totalIsrPreemptions += timRep.isrPreemptionsTested();
        double oemBaseTimingDeg = timRep.fr0();

        int bstHookEntry = emu.readU32(prof.boostHookPtr());
        emu.setR(4, prof.descBoostTarget());
        emu.setFr(4, (float) (tpsPct > 60.0 ? 380.0 : 120.0 + tpsPct * 4.0));
        emu.setFr(5, (float) rpm);
        Sh2eEmulator.CallReport bstRep = execChecked(bstHookEntry, isrStride > 0 ? 4 : 0);
        stepsTick += bstRep.steps();
        totalIsrPreemptions += bstRep.isrPreemptionsTested();
        double oemTargetBoostPsi = (bstRep.fr0() / MMHG_PER_KPA - ecuEngBaroKpa) * PSI_PER_KPA;

        emu.setR(4, prof.descFuelPol1());
        emu.setFr(4, (float) oemLoadGRev);
        emu.setFr(5, (float) rpm);
        Sh2eEmulator.CallReport polRep = execChecked(StiSdFlexPatch.STOCK_3D_LOOKUP_ADDR, 0);
        stepsTick += polRep.steps();
        double polEnrich = Math.max(1.0, 1.0 + Math.max(0.0, polRep.fr0()));
        double oemTargetAfr = 14.7 / polEnrich;

        // 6) Hook #2: Real OEM Base IPW (0x0377F8 / 0x0379B4 -> [0x037834]/[0x0379F0])
        //    Applies live Flex multiplier to Base IPW AND drives real 0.00 ms cut + OEM cut flag!
        Sh2eEmulator.CallReport ipwRep = execChecked(prof.fnBaseIpw(), isrStride > 0 ? 1 : 0);
        stepsTick += ipwRep.steps();
        maxStackIpwBytes = Math.max(maxStackIpwBytes, ipwRep.maxStackDepthBytes());
        totalIsrPreemptions += ipwRep.isrPreemptionsTested();

        double oemBaseIpwMs = emu.readF32(prof.ptrBaseIpwUs()) / 1000.0;
        int oemFuelCutByte = emu.readU8(prof.ptrOemFuelCut());
        double oemFinalIpwMs = (oemFuelCutByte != 0 || oemBaseIpwMs <= 0.0) ? 0.0 : (oemBaseIpwMs * polEnrich + 0.92);
        double cycleMs = 120000.0 / Math.max(rpm, 300.0);
        double oemIdcPct = Math.min(120.0, (oemFinalIpwMs / cycleMs) * 100.0);

        // Refresh telemetry flags after IPW hook updated FLAG_IPW_CUT_ACTIVE
        telem = StiSdFlexPatch.readTelemetry(emu);
        if (oemFuelCutByte != 0) safetyCutLatchedInPlant = true;
        else if (mapKpa < 110.0) safetyCutLatchedInPlant = false;

        // 7) Hook #5: Real SH-2E Rotational Idle 1-3-2-4 Firing-Event Scheduler (OFF_RI_CODE)
        int riCyl = FIRING_ORDER[tick % 4];
        int prevRiPhase = emu.readU32(StiSdFlexPatch.RI_RAM_BASE + 0x14);
        boolean riPermitsOk = (scenario == Scenario.ROTATIONAL_IDLE && !riControls.tapPedalDisarm());
        // Automatic 15-event re-qualification (LOCKED -> QUALIFY -> READY) before engaging switch ON!
        int riSw = (scenario == Scenario.ROTATIONAL_IDLE && riControls.switchOn() && prevRiPhase >= 2) ? 1 : 0;
        int riPermits = riPermitsOk
                ? StiSdFlexPatch.RI_STREET_PERMITS
                : (StiSdFlexPatch.RI_STREET_PERMITS & ~0x80); // Pedal pressed / not idling
        emu.writeU32(StiSdFlexPatch.RI_RAM_BASE + 0x00, riSw);
        emu.writeU32(StiSdFlexPatch.RI_RAM_BASE + 0x04, riPermits);
        emu.writeU32(StiSdFlexPatch.RI_RAM_BASE + 0x08, riCyl);
        emu.writeU32(StiSdFlexPatch.RI_RAM_BASE + 0x0C, riControls.cadence());
        emu.writeF32(StiSdFlexPatch.RI_RAM_BASE + 0x10, (float) riControls.targetRpm());
        Sh2eEmulator.CallReport riRep = execChecked(prof.patchBase() + StiSdFlexPatch.OFF_RI_CODE, isrStride > 0 ? 1 : 0);
        stepsTick += riRep.steps();
        totalIsrPreemptions += riRep.isrPreemptionsTested();
        StiSdFlexPatch.RiTelemetry riTelem = StiSdFlexPatch.readRiTelemetry(emu);

        // Apply realistic EJ257 crank-inertia, friction/pumping drag & DBW bypass torque physics!
        if (scenario == Scenario.ROTATIONAL_IDLE) {
            if (riTelem.omitFuel()) {
                oemFinalIpwMs = 0.0; // Omitted cylinder injection -> 0.00 ms!
            }
            if (riTelem.phase() == 3 || riTelem.phase() == 4) { // WAIT / ACTIVE: DBW bypass open
                double targetBypassMap = switch (riControls.cadence()) {
                    case 1 -> 70.0;  // Full Haltech 4290=500 (50% DBW bypass -> closed-loop rally chop!)
                    case 3 -> 55.0;  // Medium bypass for 1-in-3 chop
                    case 5 -> 45.0;  // Light bypass for 1-in-5 chop
                    case 9 -> 40.5;  // Gentle bypass for 1-in-9
                    default -> 38.5; // Subtle bypass for 1-in-13
                };
                riMapState += (targetBypassMap - riMapState) * 0.28;
                double drag = 17.5 + 0.022 * (riRpmState - 800.0);
                double torque = riTelem.omitFuel() ? 0.0 : (riMapState / 35.0) * 18.8;
                riRpmState = Math.max(650.0, riRpmState + torque - drag);
            } else {
                riMapState += ((riControls.tapPedalDisarm() ? 68.0 : 35.0) - riMapState) * 0.25;
                riRpmState += ((riControls.tapPedalDisarm() ? 1850.0 : 950.0) - riRpmState) * 0.22;
            }
        }

        // 8) Real OEM SSM2 PID Getters
        int ssmP7 = execChecked(prof.fnP7(), 0).r0();
        int ssmP24 = execChecked(prof.fnP24(), 0).r0();
        int ssmP39 = execChecked(prof.fnP39(), 0).r0();
        int ssmP40 = execChecked(prof.fnP40(), 0).r0();
        int ssmP244 = execChecked(prof.fnP244(), 0).r0();

        double estWhp = oemFuelCutByte != 0 ? 0.0 : Math.max(0.0, telem.sdMafGps() * 1.15 - (rpm * 0.0045));

        Frame frame = new Frame(
                tick, t, rpm, mapKpa, ambBaroKpa, iatC, ectC, tpsPct, ethanolPct, railKpaAbs,
                telem, ecuP244Kpa, ecuEngBaroKpa, p244FaultCode, baroFailsafeActive,
                oemLoadGRev, oemBaseTimingDeg, oemTargetAfr, oemTargetBoostPsi, oemBaseIpwMs, oemFinalIpwMs, oemIdcPct, oemFuelCutByte,
                ssmP7, ssmP24, ssmP39, ssmP40, ssmP244, estWhp,
                cutApplied || oemFuelCutByte != 0 || riTelem.omitFuel(),
                riTelem, riCyl,
                stepsTick, emu.totalSteps(), maxStackSdBytes, maxStackIpwBytes, totalIsrPreemptions, abiClobberCount
        );
        if (history.size() >= HISTORY_LIMIT) history.removeFirst();
        history.addLast(frame);
        tick++;
        return frame;
    }

    private Sh2eEmulator.CallReport execChecked(int pc, int isrStride) {
        Sh2eEmulator.CallReport rep = emu.call(pc, 50_000, true, isrStride);
        if (!rep.clobberedRegs().isEmpty()) abiClobberCount++;
        return rep;
    }

    private StiSdFlexPatch.PullPoint samplePull(double tSec) {
        if (pullTrace.isEmpty()) return new StiSdFlexPatch.PullPoint(0f, 3500f, 95f, 200f, 99.5f, 26f, 11.2f);
        if (tSec <= pullTrace.get(0).tSec()) return pullTrace.get(0);
        StiSdFlexPatch.PullPoint last = pullTrace.get(pullTrace.size() - 1);
        if (tSec >= last.tSec()) return last;
        for (int i = 0; i < pullTrace.size() - 1; i++) {
            StiSdFlexPatch.PullPoint a = pullTrace.get(i);
            StiSdFlexPatch.PullPoint b = pullTrace.get(i + 1);
            if (tSec >= a.tSec() && tSec <= b.tSec()) {
                float u = (float) ((tSec - a.tSec()) / Math.max(1e-4, b.tSec() - a.tSec()));
                return new StiSdFlexPatch.PullPoint(
                        (float) tSec,
                        a.rpm() + (b.rpm() - a.rpm()) * u,
                        a.tpsPct() + (b.tpsPct() - a.tpsPct()) * u,
                        a.mapKpa() + (b.mapKpa() - a.mapKpa()) * u,
                        a.baroKpa() + (b.baroKpa() - a.baroKpa()) * u,
                        a.iatC() + (b.iatC() - a.iatC()) * u,
                        a.afr() + (b.afr() - a.afr()) * u
                );
            }
        }
        return last;
    }

    public static int voltsToAdc16(double volts) {
        return Math.max(0, Math.min(65535, (int) Math.round(volts * 65536.0 / 5.0)));
    }
}
