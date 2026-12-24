package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.Sh2eEmulator;
import com.github.manevolent.atlas.logic.subaru.StiCarSimulator;
import com.github.manevolent.atlas.logic.subaru.StiSdFlexPatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class Sh2eEmulatorTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void fullPipelineV2PatchPassesAllScenariosWithIsrStressAndRealOemFuelCut() throws IOException {
        Path romDir = Path.of(System.getenv("STI_ROM_DIR"));
        for (String romId : List.of("AE5R100V", "AE5R200V")) {
            byte[] stock = Files.readAllBytes(romDir.resolve(romId + ".hex"));
            StiCarSimulator sim = new StiCarSimulator(stock, romId, StiSdFlexPatch.Config.defaults());
            assertTrue(sim.patchedRom().checksumsValid(), romId + " checksums must be valid");
            assertEquals(652, sim.patchedRom().sdCodeBytes(), romId);
            assertEquals(72, sim.patchedRom().ipwCodeBytes(), romId);
            assertEquals(236, sim.patchedRom().timingCodeBytes(), romId);
            assertEquals(168, sim.patchedRom().boostCodeBytes(), romId);
            assertEquals(432, sim.patchedRom().riCodeBytes(), romId);

            // 1. Real Log-630 WOT pull -> unclipped >450 g/s SD MAF, ID1700x IPW, zero false cuts, ISR stress
            sim.setScenario(StiCarSimulator.Scenario.LOG630_WOT_PULL);
            double peakSdMaf = 0.0, peakIpw = 0.0;
            for (int i = 0; i < 100; i++) {
                StiCarSimulator.Frame f = sim.step();
                assertEquals(0, f.abiClobberCount(), romId);
                assertEquals(StiSdFlexPatch.PATCH_MAGIC, f.ecu().magic());
                assertEquals(0, f.oemFuelCutByte(), "Healthy pull must not false-trip OEM cut");
                peakSdMaf = Math.max(peakSdMaf, f.ecu().sdMafGps());
                peakIpw = Math.max(peakIpw, f.oemFinalIpwMs());
            }
            assertTrue(peakSdMaf > 450.0 && peakSdMaf < 520.0, romId + " peak SD MAF=" + peakSdMaf);
            assertTrue(peakIpw > 10.0 && peakIpw < 18.0, romId + " peak ID1700x IPW=" + peakIpw);
            assertTrue(sim.latest().totalIsrPreemptions() > 500, romId + " ISR stress must execute");
            assertTrue(sim.latest().maxStackSdBytes() <= 32, romId + " SD stack=" + sim.latest().maxStackSdBytes());
            assertTrue(sim.latest().maxStackIpwBytes() <= 8, romId + " IPW stack=" + sim.latest().maxStackIpwBytes());

            // 2. Flex Sweep E10 -> E85: OEM Load stays constant while IPW scales +40% AND Flex Timing adds >10 deg!
            sim.setScenario(StiCarSimulator.Scenario.FLEX_TRANSITION);
            StiCarSimulator.Frame fStart = sim.step();
            StiCarSimulator.Frame fEnd = fStart;
            for (int i = 0; i < 160; i++) fEnd = sim.step();
            assertEquals(fStart.oemLoadGRev(), fEnd.oemLoadGRev(), 0.01, romId + " Load must not drift with ethanol!");
            assertTrue(fEnd.oemBaseIpwMs() / fStart.oemBaseIpwMs() > 1.40, romId + " Base IPW must scale with E%");
            assertEquals(0.0f, fStart.ecu().flexTimingAdderDeg(), 0.05f, romId + " E10 must add 0 deg flex timing");
            assertTrue(fEnd.ecu().flexTimingAdderDeg() > 10.0f, romId + " E85 must add >10 deg Haltech 5863 flex timing");

            // 3. Altitude Climb + P2257 760 mmHg lock
            sim.setScenario(StiCarSimulator.Scenario.ALTITUDE_CLIMB);
            for (int i = 0; i < 80; i++) sim.step();
            assertTrue(sim.latest().ecuEngineBaroKpa() < 98.5);
            sim.setFaults(new StiCarSimulator.FaultControls(true, false, false, false, false));
            assertEquals(101.325, sim.step().ecuEngineBaroKpa(), 0.05);

            // 4. D10 Unplug -> safe E10 fallback
            sim.setFaults(new StiCarSimulator.FaultControls(false, false, true, false, false));
            StiCarSimulator.Frame d10Fault = sim.step();
            assertTrue(d10Fault.ecu().faultD10());
            assertEquals(10.0f, d10Fault.ecu().ethanolPct(), 0.01f);

            // 5. Fuel Pump Sag Under Boost -> REAL OEM Base/Final IPW drops to 0.00 ms + OEM Cut Byte = 1!
            sim.setFaults(StiCarSimulator.FaultControls.none());
            sim.setScenario(StiCarSimulator.Scenario.FUEL_PUMP_SAG);
            boolean tripped = false;
            for (int i = 0; i < 90; i++) {
                StiCarSimulator.Frame f = sim.step();
                if (f.oemFuelCutByte() == 1) {
                    tripped = true;
                    assertEquals(0.0, f.oemBaseIpwMs(), 0.0001, romId + " Base IPW must drop to 0.00 ms on cut");
                    assertEquals(0.0, f.oemFinalIpwMs(), 0.0001, romId + " Final IPW must drop to 0.00 ms on cut");
                    assertTrue(f.ecu().ipwCutActive());
                    break;
                }
            }
            assertTrue(tripped, romId + " fuel pump sag under boost must trigger real OEM fuel cut");

            // 6. D9 Baro Unplug -> preserved P2432 fault locks baro to 760 mmHg
            sim.setFaults(new StiCarSimulator.FaultControls(false, true, false, false, false));
            StiCarSimulator.Frame d9Fault = sim.step();
            assertEquals(2, d9Fault.ecuP244FaultCode());
            assertEquals(101.325, d9Fault.ecuEngineBaroKpa(), 0.05);

            // 7. Rotational Idle (Real SH-2E Closed-Loop 50% Bypass 1-3-2-4 Governor + 300-tick stability + disarm & auto-recovery!)
            sim.setFaults(StiCarSimulator.FaultControls.none());
            sim.setScenario(StiCarSimulator.Scenario.ROTATIONAL_IDLE);
            sim.setRiControls(StiCarSimulator.RiControls.defaults());
            double minRpm = 9999.0, maxRpm = 0.0;
            for (int i = 0; i < 300; i++) {
                StiCarSimulator.Frame f = sim.step();
                if (i >= 40) {
                    minRpm = Math.min(minRpm, f.plantRpm());
                    maxRpm = Math.max(maxRpm, f.plantRpm());
                }
            }
            StiSdFlexPatch.RiTelemetry ri = sim.latest().ri();
            assertTrue(ri.totalCuts() >= 80, romId + " RI must sustain steady closed-loop cuts: " + ri.totalCuts());
            assertTrue(minRpm >= 975.0 && maxRpm <= 1175.0,
                    romId + " RI RPM must stay governed without runaway/stall: " + minRpm + ".." + maxRpm);
            int minC = Math.min(Math.min(ri.cutsC1(), ri.cutsC3()), Math.min(ri.cutsC2(), ri.cutsC4()));
            int maxC = Math.max(Math.max(ri.cutsC1(), ri.cutsC3()), Math.max(ri.cutsC2(), ri.cutsC4()));
            assertTrue(maxC - minC <= 1, romId + " RI must rotate evenly across 1-3-2-4: " + ri);
            assertEquals(0, sim.latest().abiClobberCount(), romId);
            // Tap pedal -> instant disarm to LOCKED (0) with no cut!
            sim.setRiControls(new StiCarSimulator.RiControls(true, 1, 1050.0, true, false));
            StiCarSimulator.Frame disarmed = sim.step();
            assertEquals(0, disarmed.ri().phase(), romId + " pedal tap must immediately lock RI");
            assertFalse(disarmed.ri().omitFuel(), romId);
            // Release pedal -> auto re-qualifies (15 events) and resumes chopping cleanly!
            sim.setRiControls(StiCarSimulator.RiControls.defaults());
            int cutsBeforeRecovery = disarmed.ri().totalCuts();
            for (int i = 0; i < 60; i++) sim.step();
            assertTrue(sim.latest().ri().totalCuts() > cutsBeforeRecovery + 5,
                    romId + " RI must auto re-qualify and resume chopping after pedal release");
        }
    }

    @Test
    void safetyTrapsCatchFlashWritesAndNanStores() {
        byte[] dummy = new byte[Sh2eEmulator.ROM_SIZE];
        Sh2eEmulator emu = new Sh2eEmulator(dummy, true);
        assertThrows(Sh2eEmulator.EmuFault.class, () -> emu.writeU32(0x001000, 0xDEADBEEF));
        assertThrows(Sh2eEmulator.EmuFault.class, () -> emu.writeF32(0xFFFFB000, Float.NaN));
    }
}
