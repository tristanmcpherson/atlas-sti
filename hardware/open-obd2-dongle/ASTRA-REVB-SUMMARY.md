# Atlas-Link Rev B.2

**The rear view now shows the shrouded USB-C receptacle with no visible PCB or light pipes.** The 13.0 × 7.2 mm boot clears the Ø1.95 mm light-pipe envelopes by 23.825 mm and the nearest non-J2 component by 5.10 mm. Both Ø6.40 mm bosses are full diameter. H2 clears C17's courtyard by 1.00 mm.

**Build one complete B.2 assembly before releasing a batch.** The B.2 collar needs the new board edge relief. The optical seal uses a [0.20 mm gasket](enclosure/atlas_link_revb_gasket.dxf) and [two 0.05 mm window masks](enclosure/atlas_link_revb_window_masks.dxf) fitted after soldering. The stacked films have just 0.075 mm nominal clearance to the metal. Verify fit, retention, spring movement and full cable seating on the actual connector. The shell remains **48.0 × 23.8 × 58.4 mm**, or 74.9 mm long including the nose.

**Caliper-check the purchased J1962M flange before final batch printing.** Candidates include [Olimex CONNECTOR-OBD2 on DigiKey](https://www.digikey.com/en/products/detail/olimex-ltd/CONNECTOR-OBD2/19204356), [Comtech C-OBD-II-16M](https://www.snapeda.com/parts/C-OBD-II-16M/Comtech%20Electronic%20Co.%2C%20LTD/view-part/) and [KLS L-KLS1-OBD-16MA](https://klsele.com/products/Automotive-Connectors/OBD-Automotive-Connectors/8168.html). KLS lists the base code without the L- prefix. None is a confirmed drop-in. Check the bare insert against the assumed 44.5 × 20.5 × 1.5 mm flange, R2.8 corners, tail orientation, reach, pin order and shoulder engagement.

![Front and rear views showing the inline J1962M plug and flared cable entry](enclosure/atlas_link_revb_assembled.png)

## Mechanical changes

| Feature | Verified result |
|---|---|
| USB-C tunnel | 14.20 × 8.60 mm, R1.80 corners. The 0.90 mm deep flare opens to 15.25 × 10.40 mm. |
| Cable insertion | A centered 13.0 × 7.2 mm boot with R1.0 corners passes through the 8.90 mm recess to J2. The minimum gap occurs at the rounded corners. |
| ASA shroud | Continuous 1.60 mm minimum wall around the 8.00 mm straight guide. The split collar extends 0.90 mm behind the bezel, with a second hood inside the lid. |
| Boot clearance | 0.576 mm minimum to the guide, 5.10 mm to C6, 23.925 mm to the installed pipes and 24.40 mm to the LED bodies. All 52 other fitted packages were checked. |
| U1 | 1.20 mm behind the antenna, 5.60 mm overhead and 2.60 mm of roof material. |
| H1 and H2 | Ø3.00 mm NPTH gives 0.25 mm radial clearance on M2.5 screws. H2's full boss clears the C17 body envelope by 1.719 mm. |
| Light pipes | Ø1.95 mm bores take Ø1.75 × 10.0 mm clear PETG or PC stubs. Both tips sit 0.40 mm above their LED envelopes. Nominal radial play is 0.10 mm. |
| G, EN and BOOT | Each Ø1.50 mm blind dimple is 2.20 mm deep with a verified 0.40 mm floor. Pierce only for recovery. |

J2 stays at the original mating plane. The local 1.20 mm PCB setback with an R1 return leaves 0.50 mm to the nearest shell anchor land. The gasket closes the clearance around the bezel. The two opaque film pieces block views through the USB4105 spring windows. Blender sampled the full rear flare at 0.05 mm pitch from seven directions. All [444,080 sightlines](enclosure/rear_visibility.json) hit the shell, optical masks or J2.

[Assembly and print instructions](enclosure/README.md) · [Clearance report](enclosure/clearances.json) · [CAD generator](enclosure/revb.py)

| Mechanical files | Downloads |
|---|---|
| Lid | [STL](enclosure/atlas_link_revb_top.stl) · [STEP](enclosure/atlas_link_revb_top.step) |
| Base | [STL](enclosure/atlas_link_revb_bottom.stl) · [STEP](enclosure/atlas_link_revb_bottom.step) |
| Assembly | [144-solid STEP](enclosure/atlas_link_revb_assembly.step) · [Assembled PNG](enclosure/atlas_link_revb_assembled.png) · [Exploded PNG](enclosure/atlas_link_revb_exploded.png) |

Both STLs reloaded as single watertight volumes. Each shell STEP reloaded as one valid solid. The generator checked 1,378 component pairs. Blender checked 53 populated KiCad models against 14 surrounding meshes, allowing only the intended J2-to-gasket contact.

<img src="enclosure/atlas_link_revb_exploded.png" alt="Exploded rear view of the lid, light pipes, inserts, PCB, plug, base and recessed screws" width="540">

## PCB and fabrication

The **41.5 × 44.5 × 1.6 mm** PCB retains F.Cu / GND / 3V3 / B.Cu. All 61 placements matched the enclosure input. The antenna overhang is 5.90 mm, with 12.03 mm horizontal separation from J2's metal shell. The filled ground plane covers the routed USB data tracks.

Five footprints moved. D8 LINK and D9 CAN sit at (11.00, 19.70) and (7.50, 19.70) in assembly coordinates. R16 and R17 follow at Y = 18.05. This moved the LEDs 22.8 mm toward J1, clear of the converter and USB routing. The USB data tracks are unchanged. C17 moved 1.30 mm away from H2 with its ground and VBAT_PROT connections rerouted. The BOM and footprint identify C17 as a **1210** Murata GRM32ER71H475KA88L.

The [top render](kicad/review/Atlas-Link.png) shows `LINK B.2` and `1` beside the J1 end pad. The [bottom render](kicad/review/Atlas-Link-bottom.png) shows `16 +` above the VBAT end pad. Both pin markers use 1.00 mm letters with 0.16 mm strokes.

| Check | Result |
|---|---|
| [ERC](kicad/review/erc.rpt) | 0 errors, 0 warnings |
| [Saved DRC](kicad/review/drc.rpt) and [refilled DRC](kicad/review/refill.rpt) | 0 violations, 0 unconnected pads, 0 schematic parity issues in each run |
| Netlist and assembly | All 222 terminals match B.1. BOM and CPL agree on 53 fitted designators and 32 ordering codes. |
| Mounting holes | Both Ø3.000 mm drills verified in the NPTH output. Minimum inner-plane clearance is 0.2005 mm at each hole. |
| H2 versus C17 | 1.450 mm courtyard to courtyard, 1.000 mm from the actual Ø6.40 mm boss to C17's courtyard |
| Firmware regression | All 12 tests passed in [test_core.py](firmware/tests/test_core.py) |

[KiCad project](kicad/Atlas-Link.kicad_pro) · [Schematic](kicad/Atlas-Link.kicad_sch) · [PDF](kicad/review/Atlas-Link.pdf) · [Board](kicad/Atlas-Link.kicad_pcb) · [Design notes](DESIGN.md)

[Gerbers and drills](kicad/fab/Atlas-Link-gerbers.zip) · [BOM](kicad/fab/bom-jlcpcb.csv) · [CPL](kicad/fab/cpl-jlcpcb.csv) · [Populated STEP](kicad/fab/Atlas-Link.step) · [GLB](kicad/fab/Atlas-Link.glb) · [Board PNG](kicad/review/Atlas-Link.png)

The ZIP contains ten Gerbers and separate plated and non-plated drills. KiCad's GLB converter still flags a short U2 silkscreen contour. That warning was isolated to the silkscreen export. The fabrication layers passed review, and the populated STEP reloaded with 140 valid solids.

<img src="kicad/review/Atlas-Link.png" alt="Populated Rev B.2 four-layer board" width="540">

The checks cover nominal CAD, electrical rules and host tests. Physical cable seating, print shrinkage, latch retention, RF performance and powered hardware still need a first article.
