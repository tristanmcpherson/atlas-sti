"""Check the saved Rev B PCB against the mechanical model. Requires sexpdata and Shapely 2."""
from collections import defaultdict
from hashlib import sha256
from math import dist, pi
import json
from pathlib import Path

import sexpdata
from shapely.affinity import rotate, translate
from shapely.geometry import LineString, Point, Polygon, box
from shapely.ops import unary_union

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "review"


def entries(obj, key):
    return [p for p in obj if isinstance(p, list) and str(p[0]) == key]


def field(obj, key):
    item, = entries(obj, key)
    return item[1:]


def polygon(obj):
    return Polygon([pt[1:] for pt in entries(field(obj, "pts"), "xy")]).buffer(0)


def main():
    pcb = sexpdata.loads((ROOT / "Atlas-Link.kicad_pcb").read_text(encoding="utf-8"))
    placements = (OUT / "placement.json").read_bytes()
    case = json.loads((ROOT.parent / "enclosure/clearances.json").read_text())
    assert sha256(placements).hexdigest() == case["placement_sha256"]
    xy = json.loads(placements)
    w, h = 41.5, 44.5
    assert field(field(pcb, "general"), "thickness") == [1.6]
    # The R1 return at J2 leaves 0.50 mm to the nearest shell anchor land.
    setback = case["usb_c"]["pcb_setback_mm"]
    assert setback == 1.2
    path = [(15.5, .2), (15.5, 0), (w, 0), (w, h), (0, h), (0, setback), (14.5, setback)]
    lines = entries(pcb, "gr_line")
    arc, = entries(pcb, "gr_arc")
    assert all(field(g, "layer") == ["Edge.Cuts"] for g in [*lines, arc])
    def endpoints(g):
        return frozenset(tuple(field(g, name)) for name in ("start", "end"))
    assert {endpoints(line) for line in lines} == set(map(frozenset, zip(path, path[1:])))
    assert endpoints(arc) == {path[0], path[-1]}
    assert dist(field(arc, "mid"), (15.207107, .907107)) < 1e-5
    silk = {t[1]: t for t in entries(pcb, "gr_text")}
    for label, side in (("LINK B.2", "F"), ("1", "F"), ("16 +", "B")):
        t = silk[label]
        assert field(t, "layer") == [side+".SilkS"]
        assert ("mirror" in str(field(t, "effects"))) == (side == "B")
    assert field(silk["1"], "at")[:2] == [36.95, 42]
    assert field(silk["16 +"], "at")[:2] == [6.75, 36.9]
    # Include DNP contacts and probe holes, which aren't in the CPL.
    locations = {}
    holes = {}
    radii = {}
    for fp in entries(pcb, "footprint"):
        ref, = [p[2] for p in entries(fp, "property") if p[1] == "Reference"]
        x, y, angle = (*field(fp, "at"), 0)[:3]
        locations[ref] = [x, round(h-y, 6), angle % 360]
        if ref in ("H1", "H2"):
            pad, = entries(fp, "pad")
            assert str(pad[2]) == "np_thru_hole" and field(pad, "at") == [0, 0]
            assert field(pad, "drill") == [3] and field(pad, "size") == [3, 3]
            holes[ref] = Point(x, y)
            ring, = [g for g in entries(fp, "fp_circle") if field(g, "layer") == ["F.CrtYd"]]
            assert field(ring, "center") == [0, 0]
            radii[ref] = dist(field(ring, "center"), field(ring, "end"))
        if ref == "C17":
            rect, = [g for g in entries(fp, "fp_rect") if field(g, "layer") == ["F.CrtYd"]]
            local = box(*field(rect, "start"), *field(rect, "end"))
            courtyard = translate(rotate(local, -angle, origin=(0, 0)), x, y)
    radial = holes["H2"].distance(courtyard)
    assert radial - radii["H2"] >= .8 and radial - 3.2 >= .8
    print(f"H2 to C17 courtyard: {radial-radii['H2']:.3f} mm from screw courtyard, "
          f"{radial-3.2:.3f} mm from full boss")
    assert locations.pop("H1") == [3.25, 22, 0]
    assert locations.pop("H2") == [38.25, 9, 0]
    assert locations == {ref: [x, y, a % 360] for ref, (x, y, a) in xy.items()}
    # The module and socket dimensions are from their KiCad library STEP bounds.
    ux, uy, ua = locations["U1"]
    jx, jy, ja = locations["J2"]
    assert (ua, ja) == (0, 180) and abs(jy+3.675-h) < 1e-6
    overhang = round(uy+12.75-h, 4)
    gap = round(ux-9-(jx+4.47), 4)
    assert overhang == 5.9 and gap >= 10
    zones = entries(pcb, "zone")
    keep, = [z for z in zones if entries(z, "keepout")]
    assert set(field(keep, "layers")) == {"F.Cu","In1.Cu","In2.Cu","B.Cu"}
    for rule in ("tracks","vias","pads","copperpour"):
        assert str(field(field(keep, "keepout"), rule)[0]) == "not_allowed"
    assert polygon(field(keep, "polygon")).covers(box(ux-9, -overhang, ux+9, 0))
    fills = {}
    board_area = w*h - 14.5*setback - (setback-1) - pi/4
    for zone in zones:
        if zone == keep:
            continue
        plane = unary_union([polygon(p) for p in entries(zone, "filled_polygon")])
        assert plane.geom_type == "Polygon" and plane.area > .9*board_area
        print(f"{field(zone, 'layer')[0]} covers {plane.area/board_area:.2%} of the routed profile")
        fills[field(zone, "layer")[0]] = (field(zone,"net")[0], plane)
    assert fills["In1.Cu"][0] == "GND" and fills["In2.Cu"][0] == "3V3"
    for ref, center in holes.items():
        plane_gap = min(plane.distance(center) - 1.5 for _, plane in fills.values())
        assert plane_gap >= .2, (ref, plane_gap)
        print(f"{ref}: 3.0 mm NPTH, minimum plane clearance {plane_gap:.4f} mm")
    traces = defaultdict(list)
    for seg in entries(pcb, "segment"):
        net = field(seg, "net")[0]
        if net in ("D+", "D-", "USB_D+", "USB_D-"):
            assert field(seg, "layer")[0] == "F.Cu"
            path = LineString([field(seg, "start"), field(seg, "end")])
            traces[net].append(path.buffer(field(seg, "width")[0]/2))
    assert len(traces) == 4
    for net, copper in traces.items():
        missing = unary_union(copper).difference(fills["In1.Cu"][1])
        assert missing.area < 1e-6, (net, missing.area, missing.bounds)
    print(f"{len(xy)} placements match CAD. Antenna overhang {overhang} mm, USB shell gap {gap} mm.")
    print("Both planes continuous. L2 ground covers the routed USB data tracks.")


if __name__ == "__main__":
    main()

