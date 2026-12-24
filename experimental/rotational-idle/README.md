# Rotational idle event model

This is a portable C99 model for **offline testing only**. It returns one simulated fuel omission request per eligible event. It has no ECU interface, hardware addresses, ROM patch, spark changes, throttle control or anti-lag logic. Thresholds are synthetic test values. A trace cannot establish how an engine would respond.

## Run the tests

From this directory in PowerShell with Clang installed, build into a temporary directory.

```powershell
$out = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
clang -std=c99 -O2 -Wall -Wextra -Werror -pedantic ri.c test_ri.c -o "$out/test_ri.exe"
& "$out/test_ri.exe"
clang -std=c99 -O2 -Wall -Wextra -Werror -pedantic ri.c trace.c -o "$out/trace.exe"
0..41 | ForEach-Object {
    "$($_ * 25) $_ $(@(1,3,2,4)[$_ % 4]) $([int]($_ -ge 31)) 1023 925 900 85"
} | & "$out/trace.exe" 5
```

The example qualifies through event 29, becomes ready at 30, and activates at 31. The first two omissions are event 36 on cylinder 1 and event 41 on cylinder 3. All event numbers start at zero.

## Input and output

Use one process per trace. The cadence argument is 5, 9 or 13. Other integer cadences keep the model locked. Each input line contains eight decimal integers separated by spaces.

```text
nowMs eventSerial cylinder switch permits rpm targetRpm coolantC
```

Time is in milliseconds, both speeds are in revolutions per minute and coolant temperature is in degrees Celsius. Time and serial are unsigned 32-bit counters. All other fields are signed 32-bit integers. Malformed lines stop the runner with exit code 2. Validly encoded events each return one line with the phase and a single 0 or 1. A 1 applies only to that event. The core itself uses no files, clock, dynamic allocation or global state.

The permit mask must be exactly 1023. From bit 0 through bit 9 the inputs mean running, synchronized, fresh data, no fault, stationary, neutral confirmed, idle recognized, pedal released, factory fueling allowed for this event, and brake applied. All inputs are supplied by the test harness. The mask in the example asserts these conditions by construction.

## State transitions

- The first event can start on any cylinder. Subsequent events must advance one serial number and one slot in the repeating 1, 3, 2, 4 order, with 10–80 ms between events. The counters wrap modulo 2³². Rejected events still become the last observed event.
- The switch must be 0 or 1. Target RPM must be 650–1200, coolant 75–100 °C, and RPM between 100 below target and 300 above it, inclusive. Any invalid input returns `LOCKED 0`.
- Valid switch-off events enter `QUALIFY` for 750 ms before `READY`. Switching on too early locks the model. Switching on from ready starts a 10-second window that includes all time in `WAIT` and `ACTIVE`. Expiry locks before the next decision. A held switch cannot rearm.
- At 25 RPM above target the model enters `ACTIVE`. At 25 RPM below target it returns to `WAIT`. Each entry to active counts from the first active event. After passing through at least N−1 events, the next matching cylinder receives a single omission request.
- The requested cylinder advances in firing order and survives pauses, faults and rearming. All supported cadences equal 1 modulo 4, so continuous operation advances to the next cylinder every N events. A naive fixed interval of four events would always target the same cylinder.

The [native tests](test_ri.c) exercise input boundaries, sequence gaps, counter wrap, timeout before a due omission, all starting phases, switch-off recovery, fairness across interruptions and deterministic irregular traces.

## Check Atlas and the simulator builds

After building the native trace program above, run the Java comparison from the same PowerShell session with JDK 21 available. Set `STI_ROM_DIR` to the folder containing the reference images to include the optional reference checks. Gradle also needs its dependencies available.

```powershell
$env:ATLAS_IDLE_TRACE = "$out/trace.exe"
$env:STI_ROM_DIR = 'C:\path\to\ROMs'
Push-Location ../../java
try {
    .\gradlew.bat test --tests '*RotationalIdleTest' --rerun-tasks
} finally {
    Pop-Location
}
```

The [JUnit test](../../java/src/test/java/com/github/manevolent/atlas/RotationalIdleTest.java) sends 40,000 events per cadence to the trace program and checks its phase and omission flag against the Java implementation. The native test is skipped if the runner path is missing.

On Linux with GNU sh-elf-gcc, binutils, sh-elf-run, Newlib and coreutils available, run `bash tests/run-superh.sh`. It builds in a temporary directory and executes the host assertions and independent checks on big-endian SH-2 and SH-2E instruction simulators. The deliberate failure must return 43. The generic simulator startup code and ELF test programs have no Subaru integration.

See the [Windows walkthrough](../../docs/sti-rotational-idle/README.md) for the simulation controls and validation limits.
