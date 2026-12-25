# Atlas-Link Rev B — Slim Inline OBD-II Dongle Specification (PCB + 3D-Printable ASA Shell)

## Why Rev B Exists (Critique of Rev A)
Rev A (`46 × 36 mm`, vertical 2×8 `J1` header and `J2` USB-C on the same edge) forced a bulky, T-shaped `62 × 49 × 24 mm` mushroom case with wide external M3 ears. That form factor is unacceptable for a real under-dash STI OBD-II dongle.

## Hard Form-Factor Requirements (OBDLink MX+ / MeatPi WiCAN Inline Stick)
Design **Rev B** as a **sleek, inline, pocketable OBD-II dongle** whose body matches the SAE J1962M plug's own `44.5 × 20.5 mm` cross-section:

1. **Outer Enclosure Envelope (STRICT):**
   - **Width:** `<= 48.0 mm` (NO wide side screw ears!)
   - **Thickness (Height):** `<= 23.0 mm` (clean low-profile capsule matching the `20.5 mm` J1962 plug!)
   - **Body Length (behind J1962M plug flange):** `~48–58 mm` (plus the `~16.5 mm` protruding J1962M male nose).
   - **Orientation:** **100% INLINE** — J1962M male plug on the **Front (`-Y`)** nose; USB-C, status LEDs, and ESP32-S3 PCB antenna on the **Rear (`+Y`)** end.

2. **Rev B Slim Inline 4-Layer PCB (`kicad/`):**
   - **Keep ALL proven Rev A electrical circuits & live-verified JLCPCB parts** (`ESP32-S3-WROOM-1-N16R8`, `TCAN1042HVDRQ1`, `LMR36520ADDAR`, `TLV62569DBVR`, 2× `LM66100QDCKRQ1`, `LP2309LT1G`, `SMBJ18CA`, `NUP2105LT1G`, `USBLC6-2SC6`, `USB4105-GF-A-120`, `VBAT_SENSE` divider, DNP split CAN termination, K-line expansion pads, strapping-pin safety!).
   - **PCB Width:** **`<= 41.5 mm`** (fits cleanly inside the `<= 48 mm` inline shell with `>= 2.2 mm` ASA walls and zero side protrusions!).
   - **PCB Length:** **`~42–48 mm`** (plus the `5.9 mm` ESP32-S3 PCB antenna overhang off the rear `+Y` edge, with 100% copper-free keepout on all 4 layers!).
   - **Front (`-Y`) OBD-II Interface (DELETE the tall vertical `J1` header!):**
     - Replace `J1` with **low-profile inline front-edge J1962M straddle/solder pads** centered along the `-Y` board edge at exact **SAE J1962 `4.00 mm` pin pitch** (`Pins 1–8` on `F.Cu`, `Pins 9–16` on `B.Cu`, `28.00 mm` span from pin 1 to pin 8, with generous `2.2 × 4.5 mm` pads + plated edge-solder / wire-tie vias on active pins: `4/5` GND, `6` CANH, `7` K-Line, `14` CANL, `16` +12V).
     - Works directly with both **straddle-mount J1962M plugs** AND **inline `SparkFun PRT-09911` (1.5 mm flange solder-cup plug)** via short straight 5–8 mm inline jumper bridges with ZERO vertical height penalty!
   - **Rear (`+Y`) User Edge (Opposite the OBD-II Plug!):**
     - **`U1` (`ESP32-S3-WROOM-1-N16R8`)** placed toward the rear (`+Y`) with its **PCB antenna overhanging cleanly off the `+Y` edge** (e.g. offset slightly right or left if needed so `J2` USB-C sits cleanly next to it on the `+Y` rear edge WITHOUT violating the antenna copper/metal keepout! Respect Espressif's `>= 10–15 mm` horizontal clearance from USB-C metal shell to the PCB antenna!).
     - **`J2` (`USB4105` USB-C)** flush on the rear `+Y` edge (or rear side edge if needed to maximize antenna clearance—document the exact antenna-to-USB-C clearance in `DESIGN.md`!).
     - **`D8` (Green Link) & `D9` (Blue CAN)** LEDs near the rear edge for clean light-pipe visibility while plugged into the car.
     - **2× (or 4×) internal PCB mounting notches / `Ø 2.7 mm` M2.5 holes** cleanly placed away from RF keepout and high-voltage traces so the slim inline enclosure locks the PCB with zero rattle and zero wide external ears!

3. **3D-Printable Inline ASA/ABS Shell (`enclosure/`):**
   - Use CadQuery / Fusion 360 / KiCad 3D STEP export to design a **sleek, modern, automotive-grade 2-piece inline clamshell** (`<= 48 × 23 mm` cross-section, smooth chamfers/fillets, tactile grip serrations on the sides, `ATLAS-LINK` debossed text, clean rear USB-C port bezel, dual LED light-pipe windows, rear BOOT/RST pinhole access if feasible).
   - **Front Nose:** Captures the standard **1.5 mm J1962M locking flange** internally so 100% of plug-in/pull-out load transfers directly into the ASA shell, not the PCB solder pads.
   - **Fastening (Inside `<= 48 × 23 mm` Envelope!):** **2× M2.5 heat-set inserts + M2.5 SHCS** (recessed cleanly inside the body envelope, NOT external side ears!) + interlocking front lip/snap alignment rails so both halves lock rock-solid in automotive heat/vibration.
   - **Voron ASA/ABS Printability:** Flat exterior split faces for clean support-free (or minimal support) printing at `0.2 mm` layer height, `0.25–0.35 mm` clearances.
   - **Mechanical Clearance Verification:** Explicitly check 3D bounding-box / interference clearance between PCB components (`U1`, `J2`, `L1`, `D1`, `F1`), J1962M plug, M2.5 screws, and both shell halves!

## Deliverables (in `F:\Git\atlas-sti\hardware\open-obd2-dongle\`)
1. Updated **Rev B KiCad Project (`kicad/`)**: schematic + 4-layer slim inline PCB (`0` ERC errors/warnings, `0` DRC violations, `0` unconnected pads, `0` schematic-to-PCB parity issues), updated Gerbers, BOM, CPL, and PCB render (`kicad/review/Atlas-Link.png`).
2. Updated **`DESIGN.md`**, **`bom-jlcpcb.csv`**, and **`enclosure/README.md`** documenting the Rev B inline geometry, exact antenna-to-USB-C clearance, and Voron print/assembly instructions.
3. Watertight 3D-printable **`enclosure/atlas_link_revb_top.stl`**, **`enclosure/atlas_link_revb_bottom.stl`**, **`.step`** solids + full assembly STEP, and **high-resolution, clearly lit 3D Exploded View (`enclosure/atlas_link_revb_exploded.png`) and Assembled View (`enclosure/atlas_link_revb_assembled.png`)** showing both the Rev B PCB and sleek inline case clearly (no dark-on-dark muddiness, zero overlapping labels!).
4. Verify firmware `test_core.py` (`12/12`) still passes and write a concise summary to `ASTRA-REVB-SUMMARY.md`. Do NOT commit or push to git yet—I will review and critique every deliverable first.
