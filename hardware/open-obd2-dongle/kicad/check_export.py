"""Check the saved KiCad project and create local manufacturing review files.

Run with Python 3.10+ and KiCad CLI 10. Set KICAD_CLI if it isn't in PATH.
Writes review/ and fab/. No network or ordering actions.
"""
import csv
import json
import os
import re
import shutil
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "review"
FAB = ROOT / "fab"
CLI = os.environ.get("KICAD_CLI", "kicad-cli")
BOARD = "Atlas-Link.kicad_pcb"
SCH = "Atlas-Link.kicad_sch"


def run(*args):
    subprocess.run([CLI, *args], cwd=ROOT, check=True)


def require(cond, message):
    if not cond:
        raise ValueError(message)


def audit(netlist, positions):
    doc = ET.parse(netlist)
    fitted = {c.get("ref"): c for c in doc.findall("components/comp")
              if c.find("property[@name='dnp']") is None}
    nets = {(node.get("ref"), node.get("pin")): net.get("name")
            for net in doc.findall("nets/net") for node in net.findall("node")}
    for ref, pins in {
        "U1": "GND 3V3 EN VBAT_SENSE CAN_TX CAN_RX STB - - K_TX K_RX LED_LINK USB_D- USB_D+ - - LED_CAN",
        "U2": "CAN_TX GND CAR5 CAN_RX 3V3 CAN_L CAN_H STB",
        "U3": "GND VBAT_PROT VBAT_PROT - FB5 VCC_REG BST SW5 GND",
        "U4": "SYS5 GND SW3 SYS5 FB3",
        "J1": "- - - GND GND CAN_H K_LINE - - - - - - CAN_L - VBAT",
        "Q1": "GATE VBAT_PROT FUSED",
        "D3": "CAR5 GND SYS5 - GND SYS5", "D4": "VBUS GND SYS5 - GND SYS5",
        "D6": "D- GND D+ D+ SYS5 D-", "D7": "GND 3V3 VBAT_SENSE",
        "R15": "3V3 BOOT", "R12": "3V3 STB", "R13": "3V3 CAN_TX"
    }.items():
        for i, wanted in enumerate(pins.split(), 1):
            got = nets[ref, str(i)]
            require(got.startswith("unconnected-") if wanted == "-" else got == wanted,
                    f"Check {ref}.{i} on {got}")
    for i in (15, 16, 26, 28, 29, 30):
        require(nets["U1", str(i)].startswith("unconnected-"), f"Reserved pad {i}")
    require(nets["U1", "27"] == "BOOT", "GPIO0")
    for row in "AB":
        for i, name in [(1,"GND"),(4,"VBUS"),(5,"CC1" if row=="A" else "CC2"),
                        (6,"D+"),(7,"D-"),(9,"VBUS"),(12,"GND")]:
            require(nets["J2",row+str(i)] == name, f"USB {row}{i}")
    require({"J1","R18","R19","C15","J3","TP1","TP2","TP3"}.isdisjoint(fitted), "Check DNP")
    require(doc.findtext("components/comp[@ref='J1']/footprint") == "Atlas:J1962_Edge", "J1")
    catalog = {r[0]: r for r in json.loads((ROOT.parent / "catalog.json").read_text(encoding="utf-8"))["rows"]}
    cost = 0
    refs = set()
    bom = []
    with (ROOT.parent / "bom-jlcpcb.csv").open(encoding="utf-8-sig") as f:
        for row in csv.DictReader(f):
            code = row["LCSC Part #"]
            qty = int(row["Qty"])
            group = row["Designator"].split(",")
            require(len(group) == qty <= catalog[code][4], code)
            require(catalog[code][1:3] == [row["MPN"], row["Manufacturer"]], code)
            cost += qty * catalog[code][5]
            for ref in group:
                require(ref not in refs, ref)
                refs.add(ref)
                c = fitted[ref]
                require(c.findtext("value") == row["Comment"], ref + " value")
                require(c.findtext("footprint") == "Atlas:" + row["Footprint"], ref)
                for key in ("MPN", "Manufacturer", "LCSC"):
                    val = c.findtext(f"fields/field[@name='{key}']")
                    require(val == (code if key=="LCSC" else row[key]), ref + " " + key)
            bom.append(row)
    require(refs == set(fitted) and len(refs) == 53, "BOM differs from Rev B schematic")
    with positions.open(encoding="utf-8-sig") as f:
        rows = list(csv.DictReader(f))
    require({p["Ref"] for p in rows} == refs and len(rows) == len(refs), "CPL differs from BOM")
    placement = json.loads((OUT/"placement.json").read_text(encoding="utf-8"))
    for p in rows:
        x, y, rot = (float(p[field]) for field in ("PosX", "PosY", "Rot"))
        require(p["Side"] == "top" and 0 < x < 41.5 and 0 < y < 44.5, p)
        require([x,y,rot % 360] == [*placement[p["Ref"]][:2], placement[p["Ref"]][2] % 360],
                f"CAD placement differs for {p['Ref']}")
    print(f"Checked {len(nets)} terminals, {len(refs)} fitted designators, snapshot USD {cost:.2f}")
    return bom, rows


def check_interface(fab):
    # Check the plotted lands, not just the nominal library footprint. Pins
    # 6 and 14 are separate even though their top/bottom lands share an XY.
    for side, first in (("F",1), ("B",9)):
        cu = (fab/f"Atlas-Link-{side}_Cu.gbr").read_text()
        aperture = re.search(r"%ADD(\d+)R,2\.200000X4\.500000\*%", cu)
        require(aperture, f"Missing J1 land on {side}")
        lands = {}
        tool = pin = None
        for line in cu.splitlines():
            if re.fullmatch(r"D\d+\*",line):
                tool = line[1:-1]
            if line.startswith(("%TO.P,", "%TD")):
                match = re.match(r"%TO.P,J1,(\d+)\*", line)
                pin = int(match[1]) if match else None
            if pin and tool == aperture[1] and line.endswith("D03*"):
                lands[pin] = line
        require(lands == {first+i: f"X{34750000-i*4000000}Y2600000D03*" for i in range(8)},
                f"J1 pin order, pitch or registration on {side}")
    for kind, diameter, coords in (
        ("PTH","0.800",[(x,5.8) for x in (6.75,10.75,13.87,15.63,18.75,22.75)]),
        ("NPTH","3.000",[(3.25,22.0),(38.25,9.0)]),
    ):
        data = (fab/f"Atlas-Link-{kind}.drl").read_text()
        tool = re.search(r"^(T\d+)C"+re.escape(diameter)+r"$",data,re.M)
        require(tool, f"Missing {diameter} mm drill")
        section = data.split("\n"+tool[1]+"\n")[1]
        require(section.splitlines()[:len(coords)] == [f"X{x}Y{y}" for x,y in coords],
                f"Check {kind} drill coordinates")


def main():
    OUT.mkdir(exist_ok=True)
    FAB.mkdir(exist_ok=True)
    run("version")
    # The retained footprints use the older KiCad model directory variable.
    if "KICAD8_3DMODEL_DIR" not in os.environ:
        models = Path(shutil.which(CLI)).resolve().parents[1] / "share/kicad/3dmodels"
        if models.is_dir():
            os.environ["KICAD8_3DMODEL_DIR"] = str(models)
    run("sch","erc","--exit-code-violations","-o",OUT/"erc.rpt",SCH)
    for name, extra in [("drc", []), ("refill", ["--refill-zones"])]:
        run("pcb","drc","--schematic-parity","--exit-code-violations",*extra,"-o",OUT/(name+".rpt"),BOARD)
    with tempfile.TemporaryDirectory() as td:
        tmp = Path(td)
        run("sch","export","netlist","--format","kicadxml","-o",tmp/"nets.xml",SCH)
        run("pcb","export","pos","--format","csv","--units","mm","--use-drill-file-origin",
            "--exclude-dnp","-o",tmp/"pos.csv",BOARD)
        bom, rows = audit(tmp/"nets.xml",tmp/"pos.csv")
        fab = tmp/"gerbers"
        fab.mkdir()
        layers = "F.Cu,In1.Cu,In2.Cu,B.Cu,F.Mask,B.Mask,F.Silkscreen,B.Silkscreen,F.Paste,Edge.Cuts"
        run("pcb","export","gerbers","--check-zones","--use-drill-file-origin","--no-protel-ext",
            "-l",layers,"-o",str(fab)+os.sep,BOARD)
        run("pcb","export","drill","--drill-origin","plot","--excellon-separate-th",
            "--excellon-oval-format","route","-o",str(fab)+os.sep,BOARD)
        gerbers = sorted(fab.glob("*.gbr"))
        drills = sorted(fab.glob("*.drl"))
        require(len(gerbers)==10 and len(drills)==2, "Unexpected output layer count")
        for item in gerbers:
            data = item.read_bytes()
            require(b"M02*" in data and b"D0" in data, item)
            if "In1" in item.name or "In2" in item.name:
                require(b"G36*" in data and len(data)>10000, "Missing inner plane")
            if "F_Paste" in item.name:
                for ref in (b"J1", b"R18", b"R19", b"C15"):
                    require(b"TO.C,"+ref+b"*" not in data, "Paste on DNP termination")
            if "Edge_Cuts" in item.name:
                require(all(command in data for command in (
                    b"X41500000Y44500000D01*", b"X0Y0D01*", b"X0Y43300000D02*",
                    b"X14500000Y43300000D01*", b"X15500000Y44300000D02*",
                    b"X14500000Y43300000I-1000000J0D01*")), "Outline or USB relief")
        check_interface(fab)
        shutil.copytree(fab, FAB/"gerbers", dirs_exist_ok=True)
        with zipfile.ZipFile(OUT/"Atlas-Link-gerbers.zip","w",zipfile.ZIP_DEFLATED) as z:
            for item in gerbers+drills:
                z.write(item,item.name)
        shutil.copyfile(OUT/"Atlas-Link-gerbers.zip", FAB/"Atlas-Link-gerbers.zip")
        with (FAB/"bom-jlcpcb.csv").open("w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=list(bom[0]))
            w.writeheader()
            w.writerows(bom)
        with (OUT/"cpl-jlcpcb.csv").open("w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["Designator","Mid X","Mid Y","Layer","Rotation"])
            for p in rows:
                w.writerow([p["Ref"],p["PosX"],p["PosY"],"Top",float(p["Rot"])%360])
        shutil.copyfile(OUT/"cpl-jlcpcb.csv", FAB/"cpl-jlcpcb.csv")
    run("sch","export","pdf","-o",OUT/"Atlas-Link.pdf",SCH)
    for fmt in ("step", "glb"):
        detail = ["--include-tracks", "--include-pads", "--include-silkscreen",
                  "--include-soldermask"] if fmt == "glb" else []
        run("pcb","export",fmt,"--force","--no-dnp","--drill-origin","--cut-vias-in-body",
            *detail,"-o",FAB/("Atlas-Link."+fmt),BOARD)
    run("pcb","render","--width","2304","--height","2696","--quality","high",
        "--side","top","--background","transparent","--zoom","0.80","--pan","0,-0.88,0",
        "-o",OUT/"Atlas-Link.png",BOARD)
    run("pcb","render","--width","1100","--height","1280","--quality","high",
        "--side","bottom","--zoom","0.80","--pan","0,-0.88,0",
        "-o",OUT/"Atlas-Link-bottom.png",BOARD)


if __name__ == "__main__":
    main()
