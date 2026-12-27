# Atlas-STI flight recorder

Open **Diagnostics → Flight Recorder & Crank Balance** or start the standalone **Atlas Flight Recorder** launcher. You can inspect recordings and compare crank response with no ROM loaded. For factory code execution, use an exact 1 MiB stock reference for AE5R100V or AE5R200V. An edited ROM with the same calibration ID fails the catalog digest check.

## Try it

1. Open a Haltech NSP raw CSV or an Atlas SSM2 CSV. The **Examples** menu also includes a generated engine sweep. Click an event on the right, drag across a plot, use the wheel to zoom or step with the arrow keys. **Fit** resets the time range. **Save clip** retains the visible interval.
2. With a raw Haltech log open, click **Native detail** at an event. This rereads up to eight seconds on either side at the original timestamps and verifies the original file digest. The regular overview samples at 50 ms and can miss peaks. Native rows can still repeat measurements from slower channels. **Source info** shows input assumptions, units and current values.
3. Select **Replay here** at a running sample. Pass A uses SDF3 defaults. Pass B models a pressure drop, a short feedback correction presented only to the recorder, or 10% ethanol for the entire pass. The chart starts at the trigger when one exists. Select **Inspect 536-byte capture** to see the recorder memory in chronological order. A fault can occur between stored frames.
4. **Save interactive report** creates a local HTML file with an input clip, model CSV and the exact BBOX bytes. It includes log measurements and their source filename. It contains neither the ROM nor a connection to Atlas. A browser can open it offline. Treat the clip's source digest as reported metadata unless you also verify the original file.
5. Go to **Crank balance** and switch between Control and Weaker #4. Try **Factory RPM**, **Factory windows** and **48-cycle buffer**. Switch the ROM selector to run the same inputs on the other revision. **Open pair** accepts separate reference and run files, either two edge CSVs or two frozen .cring images. SSM2 and Haltech engine-speed logs have no crank edges. The crank demo stays independent of the recording.

## Read-only cylinder capture

In the full editor use **Diagnostics → OBDX Pro VX - USB Diagnostics → Protocol → 2015 Cylinder watch**. The **2015 STI demo** uses no port. Only **Record CSV** during a physical session enables automatic clips. Neither the standalone recorder nor the demo opens a physical port.

The actual calibration ID must be AE5R100V or AE5R200V. The fixed 16-byte SSM2 data request includes RPM, absolute MAP, barometer, throttle, air and coolant temperatures, MAF, IPW, timing, AFR and all four roughness counters. Both DVI and ELM paths require a coherent grouped reply. No fallback to staggered reads is permitted for this mode. See the [address evidence](rom-evidence/README.md).

The first observed increase in a counter starts a clip with up to 5 seconds before it and 3 seconds after it. The host uses monotonic request time. A gap over 250 ms ends a segment. The first value after a gap establishes a new baseline. Counts can reset or saturate at 255. Neither a flat count nor a raw knock sensor amplitude establishes cylinder health. The recorder rearms after a quiet second. Stopping early preserves a partial clip. A slow disk can exhaust the four-clip queue. Check status and keep the CSV.

## What runs where

| Result | Calculation and limits |
| --- | --- |
| Recording | Observations from the selected file. Haltech ID 224 is the selected ECU MAP, which may include prediction. ID 285 reports secondary fuel. RPM and load bookmarks are descriptive. The lambda comparison does not adjust for sensor delay. |
| SH-2E replay | The reference lookup calls the unmodified 3D function at 0x0BEA18 at A's modeled load. Two additional isolated images run the selected factory and SDF3 routines with the same recorded input times. The host models ADCs, load and scheduling. Base injector pulse precedes enrichment and dead time. Avoid comparing it directly with final recorded injector on-time. |
| Model timing | Replay uses 10 ms steps with zero-order hold for up to 2.6 seconds before and 1.8 seconds after the cursor. A stopped engine, missing required samples, an invalid sensor model or a gap above 250 ms can shorten or reject the replay. The post-event interval must cover the requested ramp or pulse. These times do not measure the actual ECU loop. |
| Missing inputs | The panel lists assumptions when entire channels are absent. Defaults are 25 °C IAT, 90 °C coolant, 101.3 kPa barometer, 50% throttle, E10 and 400 kPa injector differential. The model interprets secondary fuel percentage as ethanol percentage. |
| [AtlasMod BBOX](../../../firmware/atlasmod/tools/recorder/README.md) | The compiled C recorder runs in another address space. It receives B's mapped low pressure, latch and overboost bits, B−A timing delta, feedback correction and lambda. Absent correction, lambda, mode and slip use zero. The 16-frame binary does not store timebase, origin or integrity metadata. Imported BBOX timing assumes a 100 Hz input clock. |
| [Crank response](../../../docs/sti-balance/README.md) | The host compares speed changes over matched cycles. Phase is supplied relative to cylinder 1 firing TDC. A phase mistake can give a clean result for the wrong cylinder. The response metric is in basis points of cycle speed. It cannot measure torque, horsepower or compression. |
| Factory crank paths | The emulator runs the 36-2-2-2 decoder, rolling 180° speed, 90° sector speed and early roughness calculations. The two displayed rises are positive differences from two and four events back. These are intermediate values. The comparison uses separate host arithmetic. |
| [48-cycle recorder](../../../firmware/atlasmod/tools/crank_recorder/README.md) | A separate 320-byte bench program captures 24 intervals per cycle. The final ring holds 48 complete cycles. Its 2,328-byte state and 20-byte stack refer to an isolated image. Firmware coexistence and on-car execution time are unverified. |

The pressure cut is a property of the experimental SDF3 code. These replays do not establish a factory protection feature, engine condition or calibration safety. No recorder installation, programming session or vehicle command is part of offline replay.

## Build and reproduce

Use a Windows JDK 21 with JAVA_HOME set. From the repository root, choose a fresh output folder.

~~~powershell
.\tools\sti\flight\build.ps1 -Destination C:\Temp\AtlasReview
~~~

Use -Offline when Gradle dependencies are cached. Reference images and personal logs are excluded. The recorder looks for References\AE5R100V.hex and References\AE5R200V.hex beside its executable, then STI_ROM_DIR. It reads .flight and .bbox examples from a sibling Examples directory. **Load ROM** works independently of those paths.

The main Atlas entry accepts --flight-recorder followed by an optional recording path. For a standalone batch report, use the recorder launcher with --report, the recording, a reference image, a fresh HTML output path, and an optional elapsed timestamp in ms. Without a time, the recorder selects the capture trigger, peak MAP or first bookmark. Batch mode uses the default 180 kPa simulated pressure drop.

~~~powershell
$env:STI_ROM_DIR = 'C:\path\to\stock-references'
Push-Location java
try {
    .\gradlew.bat test --rerun-tasks
} finally { Pop-Location }
python -B tools/sti/flight/rom-evidence/verify.py $env:STI_ROM_DIR .
~~~

See the [native idle trace](../../../experimental/rotational-idle/README.md) for the optional parity fixture. The recorder and crank bench links above cover reproducible SH-2E builds. The [decision record](decision.md) explains the separation between vehicle capture and emulation.
