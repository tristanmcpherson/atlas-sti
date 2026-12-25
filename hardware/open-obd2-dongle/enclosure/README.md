# Atlas-Link Rev B.2 inline enclosure

Print the [lid STL](atlas_link_revb_top.stl) and [base STL](atlas_link_revb_bottom.stl). The assembled shell is **48.0 mm wide, 23.8 mm high and 58.4 mm long**. The plug adds 16.5 mm for 74.9 mm overall. Both halves retain the Rev B assembly coordinates and filenames.

[Assembled view](atlas_link_revb_assembled.png) · [Exploded view](atlas_link_revb_exploded.png) · [Lid STEP](atlas_link_revb_top.step) · [Base STEP](atlas_link_revb_bottom.step) · [Assembly STEP](atlas_link_revb_assembly.step) · [Measured gaps](clearances.json)

## Check the purchased J1962M first

**Caliper-check the bare flange on the purchased plug before final batch printing.** Measure width, height and thickness, then check corner radii, tail reach and pin order. The STEP uses assumed dimensions and illustrative pins. None of these candidate inserts has been fit-tested in this case.

| J1962M candidate | Check before buying a batch |
|---|---|
| [Olimex CONNECTOR-OBD2 on DigiKey](https://www.digikey.com/en/products/detail/olimex-ltd/CONNECTOR-OBD2/19204356) | DigiKey 1188-CONNECTOR-OBD2-ND. Measure the insert separately from the [supplied housing](https://www.olimex.com/Products/Components/Connectors/CONNECTOR-OBD2/). |
| [Comtech C-OBD-II-16M](https://www.snapeda.com/parts/C-OBD-II-16M/Comtech%20Electronic%20Co.%2C%20LTD/view-part/) | Verify the right-angle tails can reach J1 with the nose inline. |
| [KLS L-KLS1-OBD-16MA](https://klsele.com/products/Automotive-Connectors/OBD-Automotive-Connectors/8168.html) | KLS lists KLS1-OBD-16MA. Confirm the ordering prefix and termination style. |

| Interface | Assumed plug, mm | Enclosure, mm |
|---|---|---|
| Locking flange | 44.5 × 20.5 × 1.5, R2.8 | Pocket 45.1 × 21.1 × 1.8, R3.1 |
| Throat | 40.0 wide at top, 36.4 at base, 16.4 high | 40.6 × 17.0 |
| Tails | Within 35 × 11, extending 1.3 behind flange | 35 × 11 shoulder opening |
| Back of flange to PCB edge | 1.85 | Nominal tail-to-board gap 0.55 |

Dry-fit one set. The shoulders capture the flange with 0.30 mm total axial play. Check that insertion and extraction loads reach the shoulders before they strain the solder links. Shim excess play with a thin heat-resistant insulating gasket if needed. A different flange or tail length may require changing the pocket or PCB setback.

## Print and assemble

1. **Print the shells.** Start with calibrated ASA in an enclosed printer, a 0.4 mm nozzle, 0.20 mm layers, five walls, six top and bottom layers and about 35% gyroid infill. Print the base flat and rotate the lid 180° around X with the lettering against the bed. Drop both to the bed with interiors up. Inspect the sliced USB opening, rear latch, counterbores and two-layer probe membranes. Keep supports off the mating lands. Check for first-layer spread at the small bores.
2. **Fit the hardware.** Dry-fit the four keys and rear latch. The keys have 0.30 mm lateral clearance per face. Test an insert coupon first. The lid has Ø3.50 × 5.50 mm blind pilots for M2.5 × 4 mm heat-set inserts. Install flush and square, then allow to cool. Both seats are Ø6.40 mm throughout. H2 clears the C17 courtyard by 1.00 mm.
3. **Fit the light pipes.** Cut two straight, clear Ø1.75 mm PETG or PC filament stubs to **10.0 mm**. Finish the ends flat. Seat them flush with the outer lid in the Ø1.95 mm bores. The tips end 0.40 mm above the LED envelopes. The nominal fit has 0.10 mm clearance per side. A printed bore may grip the filament, but a press fit isn't guaranteed. If loose, secure the perimeter with a small amount of compatible non-fogging adhesive. Keep adhesive off both optical faces.
4. **Check and solder J1.** Dry-fit the PCB and plug together, then remove them for soldering. With the wide row up, pin 1 is on the right when looking into the male mating face. Confirm continuity by pin number. For solder cups, use six short compliant 5–8 mm links to 4/5/6/7 on top and 14/16 underneath. Keep links clear of both shoulders. For straddle contacts, check pitch, row order, reach and the 1.6 mm board slot.
5. **Fit the optical masks** as described below. Use the B.2 board with its 1.20 mm edge relief. The B.1 board will foul this collar.
6. **Close the case.** Seat the 41.5 × 44.5 × 1.6 mm PCB on the base bosses. Align H1/H2, the flange, keys, light pipes and USB cutout. Engage the latch and install two M2.5 × 12 mm socket-head cap screws from below. The Ø5.1 × 4.6 mm recesses take Ø4.5 × 2.5 mm heads. Tighten alternately and stop if the card bends or the seam won't close. Check flange retention and plug seating with the actual cable before powering up.

## Rear port and service access

J2 remains 8.90 mm inside the rear face. The board steps back 1.20 mm beneath it for a split ASA collar 0.90 mm deep. The **14.20 × 8.60 mm R1.80** guide has a continuous 1.60 mm minimum wall for its full 8.00 mm straight length. The last 0.90 mm flares to **15.25 × 10.40 mm** with a 1.65 mm outer lip. A second hood inside the lid blocks sightlines past the connector's spring windows.

A centered **13.0 × 7.2 mm R1.0** boot clears the guide by **0.576 mm** at the corners and reaches the metal bezel. The closest non-J2 component is C6 at 5.10 mm. Both boot and tunnel clear the Ø1.95 mm bore envelopes by 23.825 mm, the Ø1.75 mm pipes by 23.925 mm and the LEDs by 24.40 mm. D9 CAN is at (7.5, 19.7) and D8 LINK at (11, 19.7) in the assembly frame. Check the actual cable for sharp corners and offset strain relief.

### Optical masks

These three pieces are separate from the ASA prints and JLCPCB BOM. Cut the DXFs at 1:1 in mm. Install after soldering and inspection. The two film pieces sit **under** J2, outside its mating cavity. They block oblique views of the board through the metal shell's spring windows.

1. Cut the [two window masks](atlas_link_revb_window_masks.dxf) from **0.05 mm opaque black insulating film**. Feed the 9.95 × 1.80 mm strip flat from the X = 0 board edge between the two pairs of metal stakes, centered at Y = 39.90. Turn the last 0.60 mm of each end up under the curved sides. Slide the 7.40 × 4.20 mm tongue beneath the strip from the rear, centered at X = 5.75, with its rear edge at Y = 43.30. Keep both pieces clear of the solder joints.
2. Cut the [bezel gasket](atlas_link_revb_gasket.dxf) from **0.20 mm opaque black elastic silicone sheet**. The blank is 12 × 6 mm with an 8.84 × 3.06 mm cutout. Stretch it around the outside of the metal shell and seat it against the inner face of the collar. Its 0.10 mm nominal gap to the PCB leaves little room for curl.
3. **Qualify one assembly before batching.** The nominal film stack clears the metal by only 0.075 mm. Check the gap on the soldered board, film retention, spring travel, full cable engagement and light leakage after repeated insertions. Stop if a film buckles, moves or contacts the springs. The CAD check can't predict solder height, film springback, vibration or ASA shrinkage.

The [rear visibility report](rear_visibility.json) records the first surface hit by each group of rays. The full assembly passed 444,080 samples across seven directions, including a straight-on view. The result depends on fitting the masks.

### Service access

Leave the three Ø1.50 mm service dimples intact. Each recess is 2.20 mm deep and retains a **0.40 mm inner membrane**. Looking down at the lid with the male plug toward you, the order from left to right is **G (TP3), EN (TP1), BOOT (TP2)**. Only pierce the floors for recovery. Removing the lid first keeps debris and the piercing tool away from the PCB. With the full bore opened, a centered Ø0.8 mm insulated probe has 0.35 mm radial clearance and clears neighboring components by 0.90 mm. Reseal or replace the lid afterward. The USB opening and shell seam remain exposed.

## Measured fit

The origin is the PCB's front-left corner on B.Cu. X runs right, +Y toward USB and +Z toward the parts. The seam is at Z = 0.80 mm and rises locally to the center of J2. Both Ø3.00 mm NPTHs give 0.25 mm radial clearance around M2.5 screws at (3.25, 22.00) and (38.25, 9.00). Boss seats and clamped faces touch intentionally.

| Minimum gaps, mm | Lid | Base | Screws and inserts | Male plug |
|---|---:|---:|---:|---:|
| U1 including antenna | 1.200 | 1.442 | 14.150 | 25.450 |
| J2 including tails and pegs | 0.260 | 0.190 | 12.970 | 37.270 |
| C17 | 1.719 | 2.348 | 3.169 | 14.451 |
| L1 | 5.800 | 8.513 | 9.811 | 17.700 |
| D1 | 1.050 | 1.320 | 4.550 | 10.974 |
| F1 | 1.050 | 1.320 | 12.550 | 4.004 |
| Male plug | 0.150 | 0.150 | 8.141 | — |

The top of U1's 3.40 mm envelope is at Z = 5.00 mm. The ceiling at 10.60 mm gives **5.60 mm vertical headroom** under a **2.60 mm roof**. The nearest surface is the rear pocket at Y = 51.60 mm, 1.20 mm behind the antenna. Keep metal, conductive filament and wiring clear of the 5.90 mm antenna overhang.

Both STLs reloaded as single watertight volumes. Each shell STEP reloaded as one valid solid and the assembly as 144 solids. OpenCascade checked 1,378 component pairs and the assembly interfaces. Blender checked 53 KiCad models against 14 surrounding meshes, allowing intentional gasket contact with J2. The assembly STEP uses simplified part envelopes. Test latch flex, heat and RF range on the first article.

## Rebuild

Run from the dongle directory with KiCad 10.0.9 and its 3D library, Python 3.13, CadQuery 2.8, trimesh 5, sexpdata, Shapely 2, Arial Bold and Blender 5.2. Set `KICAD_CLI` and `BLENDER` if the executables are outside PATH. For a nonstandard library location set `KICAD8_3DMODEL_DIR` to the installed 3D model directory.

```powershell
python -B kicad/check_export.py
python -B enclosure/revb.py
python -B kicad/check_geometry.py
python -B enclosure/render_revb.py
```

The generator reads [placement.json](../kicad/review/placement.json), validates the saved shapes and writes [clearances.json](clearances.json). The renderer uses the temporary assembly meshes and the [populated GLB](../kicad/fab/Atlas-Link.glb). Use `--preview` on the last command for reduced-size images in the temporary mesh directory.
