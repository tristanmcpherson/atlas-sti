"""Atlas-Link Rev B.2, units mm. Run with Python 3.13, CadQuery 2.8 and trimesh 5.

Keep PCB, connector and shell in the same assembly frame. -Y is the car.
Print the top inverted and the bottom as saved. See README for insert assumptions.
"""
from pathlib import Path
from itertools import combinations
from hashlib import sha256
import json
from tempfile import gettempdir
import cadquery as cq
import trimesh

HERE = Path(__file__).resolve().parent
POS = HERE.parent / "kicad/review/placement.json"
MESH = Path(gettempdir()) / "atlas_rev_b_meshes"
MESH.mkdir(exist_ok=True)
PREFIX = HERE / "atlas_link_revb_"
X, Z = 20.75, 0.8
FRONT, REAR = -5, 53.4
FLOOR, ROOF, CEILING = -10.6, 13.2, 10.6
LEFT, RIGHT, REAR_ROUND = -3.35, 44.65, .2
USB_X, USB_Z, MOUTH = 5.75, 3.37, 44.5  # J2 centre 1.73 above the Z=1.64 land
GASKET = .20
BEZEL = (8.94, 3.16, 1.28)
SETBACK, WALL = 1.2, 1.6
BAFFLE = MOUTH-SETBACK+.30  # 0.30 behind the routed board edge
APERTURE = (9.54, 3.61, 1.55)
SILL = 1.60
THROAT = (14.2, 8.6, 1.8)  # width, height, corner radius
BOOT = (13.0, 7.2, 1.0)
FLARE, LEFT_FLARE = .9, .15
BORE, PIPE, MEMBRANE = 1.95, 1.75, .4
PROBES = {"G": "TP3", "EN": "TP1", "BOOT": "TP2"}
BOLTS = [(3.25, 22), (38.25, 9)]
LED_REFS = ("D8", "D9")
COLORS = dict(shell="446584", fr4="006655", black="252732", rubber="37404A",
              gold="EFC15A", steel="B8C4D0", brass="DA9A38", ceramic="C9A17A",
              blue="1A76ED", green="14D890", lens_blue="4BCAFF",
              lens_green="52FFC2", pin="DCDCDD", copper="CF854A")


def box(x, y, z, w, d, h, radius=0, axis="Z"):
    a = cq.Workplane("XY").box(w, d, h)
    if radius:
        a = a.edges("|" + axis).fillet(radius)
    return a.translate((x, y, z)).val()


def cyl(x, y, start, end, r):
    return cq.Solid.makeCylinder(r, end-start, (x, y, start))


def compound(shapes):
    return cq.Compound.makeCompound(shapes)


def yz(x, length, pts):
    return cq.Workplane("YZ", origin=(x, 0, 0)).polyline(pts).close().extrude(length).val()


def socket(x, y):
    """M2.5 × 12 socket cap and installed insert envelope (threads omitted)."""
    recess = cq.Workplane("XY", origin=(x, y, -9)).polygon(6, 2.31).extrude(1.8).val()
    screw = cyl(x, y, -8.5, -6, 2.25).cut(recess).fuse(cyl(x, y, -6, 6, 1.25))
    insert = cyl(x, y, 1.6, 5.6, 1.75).cut(cyl(x, y, 1, 6, 1.25))
    return screw, insert


def usb_cuts():
    # Keep the throat concentric with J2. Limit the flare on the outboard
    # edge, where a symmetric 45-degree bevel would break through the wall.
    w, h, r = THROAT
    start, shoulder = MOUTH, REAR-FLARE
    tunnel = box(USB_X, (start+shoulder)/2, USB_Z, w, shoulder-start, h, r, "Y")
    mouth = box(USB_X+(FLARE-LEFT_FLARE)/2, REAR+.5, USB_Z,
                w+FLARE+LEFT_FLARE, 1, h+2*FLARE, r+FLARE, "Y")
    entry = cq.Solid.makeLoft([tunnel.faces(">Y").outerWire(),
                               mouth.faces("<Y").outerWire()], ruled=True)
    # The last 0.90 mm is a close-fitting split collar *behind* the bezel.
    # The lower lip masks the laminate without consuming cable engagement.
    w, h, r = APERTURE
    bezel = box(USB_X, MOUTH-.5, SILL+h/2, w, 1.2, h, r, "Y")
    return tunnel, entry, bezel


def light_seal():
    """Opaque elastic sheet on the inner face of the split ASA collar."""
    y = BAFFLE - GASKET/2
    blank = box(USB_X, y, USB_Z, 12, GASKET, 6, 2, "Y")
    w, h, r = BEZEL
    fitted = blank.cut(box(USB_X, y, USB_Z, w, 1, h, r, "Y"))
    # Free-state cutting pattern, nominal 0.05 mm stretch per side on J2.
    flat = box(0, 0, 0, 12, 6, GASKET, 2).cut(box(0, 0, 0, w-.1, h-.1, 1, r-.05))
    cq.exporters.exportDXF(cq.Workplane("XY").add(flat).section(), str(PREFIX)+"gasket.dxf")
    return fitted


def window_masks():
    """Post-solder, nonconductive black film below J2's spring windows.

    Feed the narrow strip flat between the side stakes, turn its ends up
    under the radiused shoulders, then slide the tongue in from the rear.
    """
    tongue = box(USB_X, 41.2, 1.64, 7.4, 4.2, .05)
    strip = box(USB_X, 39.9, 1.69, 8.8, 1.8, .05)
    for x in (1.375, 10.125):
        strip = strip.fuse(box(x, 39.9, 1.9775, .05, 1.8, .625))
    # Flat pattern, including 0.60 mm each end to the nominal bend lines.
    layout = cq.Workplane("XY").rect(7.4,4.2).add(
        cq.Workplane("XY", origin=(0,5,0)).rect(9.95,1.8))
    assert len(layout.vals()) == 2
    cq.exporters.exportDXF(layout, str(PREFIX)+"window_masks.dxf")
    return tongue, strip.clean()


def shape_case(points):
    # The exterior is a single rounded extrusion, split after machining both ends.
    a = (cq.Workplane("XY").box(RIGHT-LEFT, REAR-FRONT, ROOF-FLOOR)
         .edges("|Y").fillet(3.6).faces(">Y").edges().fillet(REAR_ROUND)
         .faces("<Y").edges().chamfer(0.65)
         .translate(((LEFT+RIGHT)/2, (FRONT+REAR)/2, (FLOOR+ROOF)/2)).val())
    # Raise the ceiling while keeping the original PCB, seam and plug datums.
    cavity = box(X, 25.225, (CEILING-8)/2, 42.1, 51.05, CEILING+8, 1.5, "Y")
    a = a.cut(cavity)
    # The antenna's limiting surface is the rear wall, independent of the roof.
    a = a.cut(box(31.4, 50.8, 2.5, 20.8, 1.6, 10, .8, "Y"))
    # Nominal flange 44.5 × 20.5 × 1.5. Positive shoulders on both faces.
    a = a.cut(box(X, -2.6, Z, 45.1, 1.8, 21.1, 3.1, "Y"))
    a = a.cut(box(X, -4.8, Z, 40.6, 3.5, 17.0, 1.4, "Y"))
    a = a.cut(box(X, -1, Z, 35.0, 2.0, 11.0, 1.5, "Y"))
    # Support the shroud all the way to the floor and roof for printing.
    # Its inboard edge clears both the routed R1 corner and the latch.
    end = USB_X + THROAT[0]/2 + WALL
    shroud = box((end-.5)/2, (BAFFLE+51)/2, 1.3, end+.5, 51-BAFFLE, 19)
    tunnel, entry, bezel = usb_cuts()
    a = a.fuse(shroud).cut(tunnel).cut(entry).cut(bezel)
    # Cylindrical finger scallops with a rounded lead-out on the top and bottom.
    cuts = []
    for x in (LEFT-.85, RIGHT+.85):
        for i in range(10):
            y = 12.5 + 3.2*i
            cuts.append(cyl(x, y, -8.5, 10.1, 1.45))
    a = a.cut(compound(cuts))
    for ref in LED_REFS:
        x, y, _ = points[ref]
        a = a.cut(cyl(x, y, 8, ROOF+1, BORE/2))
    for ref in PROBES.values():
        x, y, _ = points[ref]
        a = a.cut(cyl(x, y, CEILING+MEMBRANE, ROOF+1, .75))
    lettering = (cq.Workplane("XY", origin=(X, 15, ROOF-0.6))
                 .text("ATLAS-LINK", 5.3, 1, font="Arial", kind="bold", combine=False))
    a = a.cut(compound(lettering.vals()))
    # At J2 only, raise the split to the middle of the metal shell so the
    # board drops into the base and the lid can close vertically over it.
    split = (cq.Workplane("XZ", origin=(USB_X, MOUTH+.2, 0))
             .polyline([(-6.6,Z-.1),(-6.6,Z),(-5.3,USB_Z),(5.3,USB_Z),
                        (6.6,Z),(6.6,Z-.1)]).close().extrude(1.4).val())
    lower = box(X, 24, Z-10, 60, 70, 20).fuse(split)
    top, bot = a.cut(lower), a.intersect(lower)
    for x, y in BOLTS:
        bot = bot.fuse(cyl(x, y, -8.2, 0, 3.2))
        bot = bot.cut(cyl(x, y, -11, -6, 2.55)).cut(cyl(x, y, -7, 1, 1.5))
        top = top.fuse(cyl(x, y, 1.6, CEILING+.4, 3.2))
        top = top.cut(cyl(x, y, 1, 7.1, 1.75))
    # Registration keys near the nose and rear, 0.30 mm clearance per face.
    for x in (-1.72, 43.22):
        for y in (6, 37.75 if x < 0 else 45):
            bot = bot.fuse(box(x, y, 1.2, 1.0, 8, 1.6, 0.35))
            top = top.cut(box(x, y, 1.3, 1.6, 8.6, 2.0, 0.65))
    # Rear flex latch. Lead-in ramps past the seam, pawl seats under a blind shelf.
    latch = yz(15.1, 5.6, [(49.25,-8.2),(50.4,-8.2),(50.4,1.75),(51.45,2.35),
                           (51.45,2.8),(50.4,4.0),(49.25,4.0)])
    bot = bot.fuse(latch)
    top = top.cut(box(17.9, 50.95, 2.75, 6.2, 1.6, 2.4))
    # Secondary stops behind the socket's stamped spring windows. Leave
    # the shell stakes, C6 lands and the flexible gasket free of the ribs.
    hood = box(5.4, 39.3, 6.4, 11.8, 7.6, 9)
    hood = hood.cut(box(5.75, 39.9, 3, 9.7, 7.2, 4.8))
    top = top.fuse(hood)
    return top.clean(), bot.clean()


def plug():
    # Envelope model for fit review. The wide row is the top, pin 1 at max X
    # when looking at the mating face from -Y. The flange is a purchased part.
    def trapezoid(y, length, inset):
        w, v, h = 20-inset, 18.2-inset, 8.2-inset
        return (cq.Workplane("XZ", origin=(X, y, Z))
                .polyline([(-w,h),(w,h),(v,-h),(-v,-h)]).close().extrude(length)
                .edges("|Y").fillet(2-inset*0.6).val())
    outer = trapezoid(-3.35, 18.15, 0)
    rim = outer.cut(trapezoid(-7, 16, 1.4))
    flange = box(X, -2.6, Z, 44.5, 1.5, 20.5, 2.8, "Y")
    body = rim.fuse(flange).fuse(box(X, -13.5, Z, 31, 13, 1.45, 0.3, "Y"))
    pins, tails, bridges = [], [], []
    for i in range(16):
        x = 34.75-4*(i%8)
        z = Z + (3.8 if i<8 else -3.8)
        pins.append(box(x, -13.5, z, 1.5, 13, 0.75, 0.15, "Y"))
        tails.append(box(x, -1.2, z, 1.5, 1.3, 0.8, 0.15, "Y"))
        if i+1 in (4,5,6,7,14,16):
            # Short tinned straps slope onto the correct face of the card.
            level = 1.636 if i<8 else -.036
            dz = .40 if i<8 else -.40
            bridges.append(yz(x-.46, .92,
                [(-1.7,z+dz),(-.5,z+dz),(2.9,level),(4.25,level),
                 (4.25,level+dz),(2.9,level+dz),(-.5,z+dz*2),(-1.7,z+dz*2)]))
    return body, compound(pins + tails), compound(bridges)


def mount(name, group, material, obj):
    assert obj.isValid(), name
    asm.add(obj, name=name, color=cq.Color("#" + COLORS[material]))
    path = MESH / (name + ".stl")
    obj.exportStl(str(path), tolerance=0.016, angularTolerance=0.12, relative=False)
    manifest.append(dict(part=name, group=group, material=material, file=path.name))


def board(points):
    pcb = (cq.Workplane("XY").moveTo(0,0).lineTo(41.5,0).lineTo(41.5,MOUTH)
           .lineTo(15.5,MOUTH).lineTo(15.5,MOUTH-SETBACK+1)
           .radiusArc((14.5,MOUTH-SETBACK),1)
           .lineTo(0,MOUTH-SETBACK).close().extrude(1.6).val())
    for x, y in BOLTS:
        pcb = pcb.cut(cyl(x, y, -1, 3, 1.5))
    eyes = (22.75, 18.75, 15.63, 10.75, 13.87, 6.75)
    pcb = pcb.cut(compound([cyl(x,5.8,-1,3,.4) for x in eyes]))
    mount("PCB", "pcb", "fr4", pcb)
    pads = [box(6.75+4*i, 2.6, z, 2.2, 4.5, .036)
            for i in range(8) for z in (1.618, -.018)]
    pads += [cyl(x,5.8,z,z+.036,.675).cut(cyl(x,5.8,-1,3,.4))
             for x in eyes for z in (1.6,-.036)]
    mount("J1", "pcb", "gold", compound(pads))
    test = [cyl(*points[k][:2],1.6,1.636,.7) for k in ("TP1","TP2","TP3")]
    kx,ky,angle = points["J3"]
    assert angle == 90
    test += [cyl(kx,ky+dy,1.6,1.636,.7) for dy in range(-5,6,2)]
    mount("TestPoints", "pcb", "gold", compound(test))
    x, y, _ = points["U1"]
    mount("U1", "pcb", "fr4", box(x, y, 2.05, 18, 25.5, .9, .3))
    mount("Shield", "pcb", "steel", box(x, y-3, 3.65, 16.3, 18.3, 2.3, .48))
    # Display the antenna as a schematic meander, not a copper pattern for fab.
    rf = [(24.5,44.5),(24.5,49.2),(26.4,49.2),(26.4,46.1),(28.6,46.1),
          (28.6,49.2),(30.8,49.2),(30.8,46.1),(33,46.1),(33,49.2),
          (35.2,49.2),(35.2,46.1),(38,46.1),(38,49.2)]
    tracks = [box((x+x1)/2,(y+y1)/2,2.52,abs(x1-x)+.48,abs(y1-y)+.48,.04)
              for (x,y),(x1,y1) in zip(rf,rf[1:])]
    mount("Antenna", "pcb", "gold", tracks[0].fuse(*tracks[1:]).clean())
    x, y, _ = points["J2"]
    w, h, r = BEZEL
    usb = box(x, y, USB_Z, w, 7.35, h, r, "Y")
    mouth = box(x, y+.8, USB_Z, 8.36, 7, 2.67, 1.29, "Y")
    mount("J2", "pcb", "steel", usb.cut(mouth))
    mount("Tongue", "pcb", "black", box(x, y+.18, USB_Z, 6.7, 5.76, .66, .2, "Y"))
    # KiCad USB4105 front 1.2 mm is shell only. Retain the full tail and
    # stake envelope aft of that section, including the -120 option.
    back = MOUTH-7.78
    # Keep the low stake and rear pin envelopes, with the space between
    # stake pairs open beneath the metal can for the optical masks.
    tails = box(x, (38.8+back)/2, 2.675, 8.94, 38.8-back, 4.55)
    for sx in (1.43, 10.07):
        tails = tails.fuse(box(sx, 41.9, 1.9, .3, 1.8, 3))
    envelopes = {"U1": box(*points["U1"][:2], 3.3, 18, 25.5, 3.4),
                 "J2": usb.fuse(tails)}
    bodies = {"L1": (7.0, 6.6, 3.2), "L2": (3.2, 2.5, 1.3), "D1": (5.4, 3.7, 2.5),
              "F1": (4.8, 3.5, 1.8), "U2": (3.9, 4.9, 1.75), "U3": (3.9, 4.9, 1.75),
              "D6": (1.6, 2.9, 1.45), "D2": (2.5, 1.25, 1.1),
              "D3": (1.25, 2, 1), "D4": (1.25, 2, 1)}
    for ref, (x, y, rot) in points.items():
        if ref in ("U1","J1","J2","J3","R18","R19","C15") or ref.startswith(("TP","H")):
            continue
        if ref in ("C1","C6","C17"):
            size = (3.2, 2.5, 2.5)
        elif ref in ("C5","C7","C9","C18"):
            size = (2.0, 1.25, 1.25)
        elif ref in ("D8","D9"):
            size = (1.6, .8, 1.2)
        elif ref.startswith(("R","C")):
            size = (1.6, .8, .8)
        else:
            size = bodies.get(ref, (1.5, 2.9, 1.3))
        w,d,h = size
        body = box(x,y,1.6+h/2,w,d,h,.085).rotate((x,y,0),(x,y,1),rot)
        color = {"D8":"green", "D9":"blue", "F1":"ceramic"}.get(ref)
        mount(ref, "pcb", color or ("ceramic" if ref[0]=="C" else "black"), body)
        envelopes[ref] = body
    return pcb, envelopes


def validate(part, obj):
    assert len(obj.Solids()) == 1 and obj.isValid(), part
    stem = str(PREFIX) + part
    obj.exportStep(stem + ".step")
    step = cq.importers.importStep(stem + ".step").val()
    assert len(step.Solids()) == 1 and step.isValid(), part
    assert abs(step.Volume()-obj.Volume()) < .01, part
    obj.exportStl(stem + ".stl", tolerance=.012, angularTolerance=.10, relative=False)
    mesh = trimesh.load_mesh(stem + ".stl")
    assert mesh.is_volume and mesh.is_watertight and mesh.body_count == 1, part
    assert abs(mesh.volume / obj.Volume() - 1) < .001, part
    return dict(valid=True, watertight=True, volume_mm3=round(step.Volume(),2),
                facets=len(mesh.faces), size_mm=mesh.extents.round(3).tolist())


def clear(label, a, b, minimum=0):
    gap = a.distance(b)
    if gap < 1e-6:
        overlap = a.intersect(b).Volume()
        assert abs(overlap) < 1e-5, (label, overlap)
    assert gap + 1e-5 >= minimum, (label, gap, minimum)
    return round(gap, 3)


def check_fit(report, top, bot, boxes, lenses, points):
    distances = report["minimum_distance_mm"]
    shells = compound([top, bot])
    # A full section from outside the entry to the plane of J2's face
    # covers every position on a straight insertion, including the corners.
    w, h, r = BOOT
    sweep = box(USB_X, MOUTH+6, USB_Z, w, 12, h, r, "Y")
    tunnel, entry, bezel = usb_cuts()
    bore_space = compound([cyl(*points[k][:2], 3.2, ROOF, BORE/2) for k in LED_REFS])
    indicators = compound([boxes[k] for k in LED_REFS])
    components = {k:clear(f"boot / {k}", sweep, part, 1.5)
                  for k,part in boxes.items() if k != "J2"}
    distances["boot_to_components"] = min(components.values())
    distances["boot_to_pipes"] = clear("boot / filament", sweep, lenses, 3)
    distances["boot_to_bores"] = clear("boot / full bore", sweep, bore_space, 3)
    distances["boot_to_leds"] = clear("boot / LEDs", sweep, indicators, 3)
    passage = compound([tunnel, entry])
    for label, obj in (("leds", indicators), ("pipes", lenses), ("bores", bore_space)):
        distances["tunnel_to_"+label] = clear("tunnel / "+label, passage, obj, 3)
    # Measure transverse clearance separately from the axial stop at J2.
    # The centred boot can run right up to the bezel and baffle face.
    guide = shells.intersect(box(USB_X, MOUTH+5, USB_Z, 26, 10, 20))
    distances["overmold"] = clear("cable / guide", sweep, guide, .5)
    clear("cable / complete shells", sweep, shells)
    # Verify continuous plastic from the connector to the flared entry,
    # including the collar behind J2 and the strip beside the outer lip.
    w, h, r = THROAT
    wall = WALL
    shoulder = REAR-FLARE
    depth = shoulder-MOUTH
    assert depth >= wall
    ring = box(USB_X, shoulder-depth/2, USB_Z, w+2*wall, depth, h+2*wall, r+wall, "Y")
    rim = ring.cut(tunnel)
    assert rim.cut(top).cut(bot).Volume() < 1e-5
    collar = box(USB_X, (BAFFLE+MOUTH)/2, USB_Z,
                 w, MOUTH-BAFFLE, h, r, "Y").cut(bezel)
    assert collar.cut(top).cut(bot).Volume() < 1e-5
    distances["collar_to_J2"] = clear("collar / J2", collar, boxes["J2"], .15)
    lip = entry.BoundingBox().xmin - (LEFT+REAR_ROUND)
    assert lip >= wall
    side = box(LEFT+REAR_ROUND+wall/2, (REAR+MOUTH)/2, USB_Z,
               wall, REAR-MOUTH, h+2*FLARE)
    assert side.cut(top).cut(bot).Volume() < 1e-5
    report["usb_c"] = dict(status="PASS", boot_mm=BOOT[:2], boot_radius_mm=BOOT[2],
        throat_mm=THROAT[:2], throat_radius_mm=r, recess_mm=round(REAR-MOUTH, 3),
        entry_mm=[round(w+FLARE+LEFT_FLARE, 3), round(h+2*FLARE, 3)],
        flare_depth_mm=FLARE, min_boot_clearance_mm=distances["overmold"],
        verified_rim_mm=wall, outer_left_lip_mm=round(lip, 3), straight_web_mm=round(depth, 3),
        shroud_aperture_mm=APERTURE[:2], shroud_aperture_radius_mm=APERTURE[2],
        collar_depth_mm=round(MOUTH-BAFFLE, 3), pcb_setback_mm=SETBACK,
        nearest_component=min(components, key=components.get),
        non_j2_packages_checked=len(components), boot_component_gaps_mm=components)
    u1 = boxes["U1"]
    bounds = u1.BoundingBox()
    roof = box(bounds.center.x, bounds.center.y, (CEILING+ROOF)/2,
               bounds.xlen, bounds.ylen, ROOF-CEILING)
    assert roof.cut(top).Volume() < 1e-5 and ROOF-CEILING >= 1.6
    report["u1_mm"] = dict(vertical=clear("U1 / roof", u1, roof, 1.15),
                           roof_thickness=round(ROOF-CEILING, 3),
                           nearest_shell=clear("U1 / shells", u1, shells, 1.15))
    # Cached OCC triangulations add their deflection to BoundingBox(). Read
    # the combined extents from the two saved print meshes in assembly space.
    b = trimesh.util.concatenate([trimesh.load_mesh(str(PREFIX)+part+".stl")
                                  for part in ("top", "bottom")]).extents
    assert max(abs(b - [RIGHT-LEFT, REAR-FRONT, ROOF-FLOOR])) < .001
    report["shell_mm"] = dict(zip(("width", "length", "height"), b.round(3).tolist()))


def build():
    placement = POS.read_bytes()
    points = json.loads(placement)
    assert points["U1"][:2] == [31.25,37.65] and points["J2"][:2] == [5.75,40.825]
    top, bot = shape_case(points)
    mount("Top","top","shell",top)
    mount("Bottom","bottom","shell",bot)
    plug_body, pins, bridges = plug()
    mount("OBD","plug","rubber",plug_body)
    mount("Pins","plug","pin",pins)
    mount("Bridges","plug","copper",bridges)
    hardware = []
    for i, (x, y) in enumerate(BOLTS):
        screw, insert = socket(x,y)
        mount(f"Screw{i}", "screw", "steel", screw)
        mount(f"Insert{i}", "insert", "brass", insert)
        hardware += [screw,insert]
    pipes = []
    for name,ref in zip(("green","blue"), LED_REFS):
        x, y, _ = points[ref]
        pipe = cyl(x, y, 3.2, ROOF, PIPE/2)
        mount("Lens_"+name, "lens", "lens_"+name, pipe)
        pipes.append(pipe)
    pcb, boxes = board(points)
    seal = light_seal()
    mount("Gasket", "gasket", "black", seal)
    tongue, strip = window_masks()
    mount("WindowTongue", "film", "black", tongue)
    mount("WindowStrip", "film", "black", strip)
    (MESH / "manifest.json").write_text(json.dumps(manifest,indent=2))
    print("Meshes ready", MESH, flush=True)
    report = {"placement_sha256":sha256(placement).hexdigest(),
              "top":validate("top",top), "bottom":validate("bottom",bot)}
    bolts = compound(hardware)
    connector = compound([plug_body,pins])
    lenses = compound(pipes)
    report["minimum_distance_mm"] = distances = {}
    # Intentional metal contact. The sheet overlaps solid ASA around the
    # entire aperture and occupies only the space behind the collar.
    clear("gasket / J2", seal, boxes["J2"])
    clear("gasket / shroud", seal, compound([top,bot]))
    distances["gasket_to_PCB"] = clear("gasket / PCB", seal, pcb, .10)
    aperture = usb_cuts()[2]
    assert aperture.intersect(box(USB_X, BAFFLE-.05, USB_Z, 14, .1, 7)).cut(
        seal).cut(boxes["J2"]).Volume() < 1e-6
    report["gasket_mm"] = dict(thickness=GASKET, outer=[12,6,2],
                               cutout=[8.84,3.06,1.23], installed=BEZEL)
    masks = compound([tongue,strip])
    clear("film layers", tongue, strip)
    clear("window masks / case", masks, compound([top,bot,seal]))
    distances["window_masks_to_J2"] = clear("window masks / metal", masks, boxes["J2"], .07)
    distances["window_masks_to_PCB"] = clear("window masks / board", masks, pcb, .01)
    report["window_masks_mm"] = dict(thickness=.05, tongue=[7.4,4.2], strip=[9.95,1.8],
                                     fold_from_each_end=.60)
    for name, part in {"PCB":pcb,"OBD":connector,"hardware":bolts,"pipes":lenses,
                       "bridges":bridges,
                       **boxes}.items():
        others = {"bottom":bot,"top":top}
        if name != "hardware":
            others["hardware"] = bolts
        if name != "OBD":
            others["OBD"] = connector
        if name != "pipes":
            others["pipes"] = lenses
        if name in boxes or name=="PCB":
            others["bridges"] = bridges
        distances[name] = {k:clear(name+" / "+k,part,v,
                             .15 if name == "J2" and k == "bottom" else
                             .25 if name in boxes else 0) for k,v in others.items()}
    distances["seam"] = clear("shells",top,bot)
    distances["screw_to_PCB"] = clear("screw",compound(hardware[::2]),pcb,.25)
    distances["screw_to_insert"] = clear("thread",compound(hardware[::2]),
                                         compound(hardware[1::2]))
    probes = compound([cyl(*points[k][:2],1.636,ROOF+1,.4) for k in PROBES.values()])
    floors = {}
    for label, ref in PROBES.items():
        floor = top.intersect(cyl(*points[ref][:2], 8, ROOF+1, .75))
        assert len(floor.Solids()) == 1 and abs(floor.BoundingBox().zlen-.4) < 1e-5
        assert abs(floor.Volume()-cyl(0,0,0,.4,.75).Volume()) < 1e-5
        floors[label] = round(floor.BoundingBox().zlen, 3)
    report["service_membranes_mm"] = floors
    opened = top.cut(compound([cyl(*points[k][:2], 8, ROOF+1, .75) for k in PROBES.values()]))
    distances["probe_to_opened_cover"] = clear("probe after piercing",probes,opened,.3)
    report["light_pipes_mm"] = dict(bore=BORE, filament=PIPE, length=ROOF-3.2,
                                    centers={k:points[k][:2] for k in LED_REFS})
    distances["H2_boss_to_C17"] = clear("H2 boss / C17",
        cyl(*BOLTS[1], 1.6, CEILING, 3.2), boxes["C17"], .8)
    distances["probe_to_components"] = clear("probe",probes,compound(list(boxes.values())),.25)
    pairs = list(combinations(boxes.items(),2))
    for (i,a),(j,b) in pairs:
        clear(i+" / "+j,a,b)
    report["package_pairs_checked"] = len(pairs)
    check_fit(report, top, bot, boxes, lenses, points)
    report["end_to_end_mm"] = REAR + 21.5
    asm.export(str(PREFIX)+"assembly.step")
    saved = cq.importers.importStep(str(PREFIX)+"assembly.step").val()
    assert saved.isValid() and len(saved.Solids()) == len(asm.toCompound().Solids())
    report["assembly_solids"] = len(saved.Solids())
    assert placement == POS.read_bytes(), "Component placement changed during CAD export"
    print(json.dumps(report,indent=2))
    (HERE / "clearances.json").write_text(json.dumps(report,indent=2)+"\n")


if __name__ == "__main__":
    asm = cq.Assembly(name="Atlas-Link_RevB2")
    manifest = []
    build()
