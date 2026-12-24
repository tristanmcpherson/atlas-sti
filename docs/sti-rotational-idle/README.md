# Switchable rotational idle for the EJ257

**Atlas can simulate the rotating fuel cuts now. The factory ECU cannot run this build.** No ROM patch, vehicle write, ignition cut, anti-lag strategy, extra throttle opening or ECU switch wiring is included.

## Try it in Atlas-STI

1. Choose **Calibration → Rotational Idle (offline)**. You can start with an empty project. An exact 2013 or 2015 reference image adds a warm idle point from the ROM.
2. Leave the switch off until **READY** appears. Click **Idle switch OFF** once to turn it on. The cyan dots leave the simulated factory event alone. The orange crosses omit one simulated fuel event. The most recent event is on the right.
3. Click **Pause** and **Step one event** to inspect the order. The first requested omissions rotate through cylinders **1 → 3 → 2 → 4**. Changing the cadence starts a fresh trace with the switch off.
4. While paused with the switch on, clear **Neutral confirmed** and press **Step one event**. Check for **LOCKED**. Restore neutral and step once more. It should stay locked. Switch off, press **Resume**, wait for **READY**, then switch on again. Changes take effect on the next simulated event.
5. Reset, set engine speed equal to the idle target, wait for **READY**, then arm. The model waits without requesting skips. Raising the simulated speed 25 rpm above target starts the sequence. Once active, returning to target keeps it active. Dropping 25 rpm below target pauses the skips. A session expires after 10 seconds of simulated time, including time spent waiting.

![The Atlas-STI rotational idle dialog with a 2013 reference open](preview.png)

**Engine speed is an input.** The display makes no prediction about sound, torque, mixture, temperature, idle stability or real engine speed. A stock engine already at its target may have no excess speed for this strategy to remove. The stock idle controller's response is unknown. The example's 50 rpm margin is synthetic. All enable thresholds and timing choices are test fixtures and have no vehicle validation.

## Files and examples

**Save profile** creates a new `.ri.json` file with the full calibration label, simulated RPM, target RPM, coolant and cadence. **Open profile** checks that the label matches the open project or demo. Loading starts a fresh simulation with all test conditions checked and the switch off. These files are separate from a project or ROM. They do not establish that the associated ECU supports the feature.

**Save trace** creates a new CSV of up to the latest 1,024 events. Counts on the graph cover the run since reset. The first event in the CSV is serial 0 when the full run fits. If the first serial is higher, the file is a rolling window and can omit earlier decisions or qualification. Every row is labeled `simulation`. The `permits` bits are described in the [C reference](../../experimental/rotational-idle/README.md). A zero in `omit_fuel` means no additional request from this feature. It never overrides an existing factory cut.

Here are two files created through the Windows EXE with the public 2013 `AE5L700V` reference open. The [example profile](AE5L700V-idle.ri.json) opens only with that label. The [event CSV](AE5L700V-events.csv) can be inspected independently. With the one-in-nine pattern, serials 36, 45, 54 and 63 request cylinders 1, 3, 2 and 4 respectively.

## What the references establish

All four local images below match their [catalog](../../java/src/main/resources/sti/catalog.json) fingerprints. The profile only takes the 90 °C reference when all four idle curves agree at that exact point, the source and visible section agree byte for byte and the whole image matches the catalog. Otherwise it uses a manual fixture. No operating mode is inferred from a letter.

| USDM STI reference | Idle targets A–D at 90 °C | How the layout was checked |
|---|---|---|
| 2013 AE5L500V | 700 rpm | [Exact public definition](https://github.com/TD-D/SubaruDefs/blob/0b0c0c42acea0d89ffd8b50378ae13ae32b5b43d/ECUFlash/subaru%20standard/Impreza%20STi/AE5L500V.xml#L508-L519) |
| 2013 AE5L700V | 700 rpm | [Exact public definition](https://github.com/TD-D/SubaruDefs/blob/0b0c0c42acea0d89ffd8b50378ae13ae32b5b43d/ECUFlash/subaru%20standard/Impreza%20STi/AE5L700V.xml#L527-L538) |
| 2015 AE5R100V | 700 rpm | [Exact public definition](https://github.com/TD-D/SubaruDefs/blob/0b0c0c42acea0d89ffd8b50378ae13ae32b5b43d/ECUFlash/subaru%20standard/Impreza%20STi/AE5R100V.xml#L539-L550) |
| 2015 AE5R200V | 700 rpm | [Exact comparison image only](../../java/src/main/resources/sti/SOURCES.md) |

The [per-cylinder ignition trim definitions](https://github.com/TD-D/SubaruDefs/blob/0b0c0c42acea0d89ffd8b50378ae13ae32b5b43d/ECUFlash/subaru%20standard/Bases/32BITBASE.xml#L4268-L4291) describe static corrections. The public definitions reviewed do not expose a switchable event scheduler. Their absence cannot rule out undocumented firmware functionality. [Haltech’s EJ25 notes](https://support.haltech.com/portal/en/kb/articles/ej25-engine) support the firing order. Its [rotational idle documentation](https://support.haltech.com/portal/en/kb/articles/rotational-idle-elite) describes the general idea. Neither establishes a Subaru firmware interface. [rusEFI](https://github.com/rusefi/rusefi/blob/dc8290f22959f8bdddfbd4485795803f87daf3a4/firmware/controllers/engine_cycle/rotational_idle.cpp) is a standalone ECU comparison.

## What would make it work on the car

1. **Identify the 2013 ECU.** Record the actual calibration ID and whether the tune is stock. A 2015 label or community image cannot identify the 2013 ECU. The spare's own part number and revision are also unknown.
2. **Establish the actual firmware interface.** An implementation must identify the intended cylinder before fuel scheduling, respect existing factory inhibits and verify the switch, pedal, neutral, vehicle motion, brake, synchronization, temperature, fault and data-validity signals for that revision. The current desktop logger cannot supply these guarantees. A calculated gear or the pulse width of injector 1 cannot prove them.
3. **Verify without an engine first.** Use a correctly identified spare, documented power and I/O, crank and cam simulation, dummy loads and measured outputs. Compare all four event streams with a known baseline and check reset, signal loss, timeouts and fault behavior. A bare ECU and an OBD interface alone cannot demonstrate this. The 2015 spare cannot establish 2013 compatibility.
4. **Keep the real deployment separate.** A qualified calibrator still needs to verify idle recovery, drivability, diagnostics and engine and exhaust behavior under controlled conditions. This build supplies no flashable output or recovery method for rotational idle. The separate [editor workflow](../../STI-2013.md) has a known problem with stale saves and exports. The simulator bypasses those paths.

For a possible commercial alternative, [R.Spec](https://rspectune.com/) advertises a Subaru rotational idle beta by quote. Its [portal](https://rspectune.com/portal/) says custom patches use an existing open-source ROM read and can include EcuFlash definitions. Support for the above IDs, fuel-only operation independent of anti-lag and price are unconfirmed. No files were submitted and no purchase was made.

A useful question for a supplier is “Can you confirm switchable, injection-only rotational idle on a USDM 2013 STI EJ257 with calibration ID ____? I need it to work independently of anti-lag, with normal throttle and spark control, default-off behavior, factory diagnostic and protection functions retained, and definitions for any settings you supply. What validation, rollback support and total price are included?”

## Verification and design decision

The [Java model](../../java/src/main/java/com/github/manevolent/atlas/logic/subaru/RotationalIdle.java) runs inside Atlas. The [freestanding C model](../../experimental/rotational-idle/ri.c) can be tested independently. Both evaluate one event at a time. Choosing fuel skips keeps the request free of ignition and throttle commands. Cadences of 5, 9 and 13 each advance by one slot through the four-cylinder firing order. A fixed gap of four would repeatedly select one cylinder.

- 39 focused Java checks passed with no skips, including the existing 29 checks and 10 new ones. The [comparison test](../../java/src/test/java/com/github/manevolent/atlas/RotationalIdleTest.java) matched Java and C phases and skip decisions for 120,000 events.
- Clang, Clang with address and undefined behavior sanitizers, GCC and the GNU SH-2 and SH-2E instruction simulators each passed 1,050,089 event checks. Each SuperH simulator also passed 2,410 independent events and a forced-failure check. [Renesas identifies the SH7058 as an SH-2E device](https://resource.renesas.com/lib/eng/e_learnig/superh_e_learning/03/contents.html). This only verifies CPU behavior. No ECU peripheral timing was measured.
- The Windows package opened the simulator from the Calibration menu, ran the switch, fault and rearm checks and saved and reopened a test profile without changing the reference image. The source-level dialog test also opened with an empty project, all four references and a 2021 full-length ID.
- The external GPT-6 Astra Pro architecture review was unavailable because the session was signed out. Independent local definition audits and cross-implementation tests supported the choice to keep the model offline. No external review request was submitted.

The [native test instructions](../../experimental/rotational-idle/README.md) include the standalone and cross-implementation checks.
