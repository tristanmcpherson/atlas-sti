# Recorder architecture decision

**Use grouped read-only SSM2 for the physical link, keep the rolling clip in Atlas, and execute the high-rate experimental code in isolated emulators.**

The question was whether to place a new recorder on the running SH7058, collect solely at the diagnostic port, or divide the work. The source already included a 16-frame AtlasMod recorder, an SH-2E emulator, and a read-only USB logger. The factory code supplies four single-byte counters but the normal logger provides no phase-indexed tooth stream. A memory address or an instruction count alone cannot establish spare runtime capacity.

**GPT-6 Astra Pro review status — UNAVAILABLE.** The local browser showed a signed-out ChatGPT session. No packet was sent. A separate local code review reproduced faults in the initial sensor-range handling, active/latched bit mapping, gap handling, partial exports and short replays. The implementation and regression tests address those cases.

| Decision | Basis |
| --- | --- |
| Adopt grouped SSM2 and a rolling host clip | All four count getters were verified in both references. One response keeps counts and the other selected channels in the same transaction. No new arbitrary RAM access is required. |
| Adopt independent replay contexts | The stock lookup, the two modified in-memory SDF3 passes and the compiled recorder are separate. There is no claim that the patches coexist in the vehicle. |
| Test the crank recorder in isolation | The test program records 30° intervals, detects bad sequence and freezes after a complete cycle. Its C and machine-code tests include rollover, corruption, edge loss, controls and reduced pulses. |
| Reject cylinder power inference from RPM logs | A sampled RPM, roughness count or knock amplitude cannot recover the needed timestamps or 720° phase. The analyzer reports a relative speed response only. |
| Defer firmware deployment | The emulator does not establish interrupt latency, memory ownership, phase synchronization under electrical noise, or driver safety. A new live firmware installation was not needed to deliver offline replay or the read-only logger. |

The next physical validation would compare phase-indexed timer observations on a separate instrumented bench with an independent clock. That work remains unperformed. No controller was connected for the software verification.
