"""Render the generated shell around the actual populated board.

Run with Python after check_export.py and revb.py. Set BLENDER to the
executable path if needed. Use --preview to render into the temp folder.
"""

import json
from collections import Counter
from math import radians
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
MESHES = Path(tempfile.gettempdir()) / "atlas_rev_b_meshes"
BOARD = HERE.parent / "kicad" / "Atlas-Link.kicad_pcb"
GLB = BOARD.parent / "fab" / "Atlas-Link.glb"
PREVIEW = "--preview" in sys.argv


def launch():
    MESHES.mkdir(exist_ok=True)
    env = os.environ.copy()
    if not GLB.exists() or GLB.stat().st_mtime < BOARD.stat().st_mtime:
        raise RuntimeError("Regenerate the populated board with kicad/check_export.py")
    env.setdefault("OPTIX_CACHE_PATH", str(MESHES))
    env.setdefault("BLENDER_USER_RESOURCES", str(MESHES / "blender"))
    subprocess.run([
        env.get("BLENDER", "blender"), "--background", "--factory-startup",
        "--python-exit-code", "1", "--python", __file__, "--", *sys.argv[1:],
    ], env=env, check=True)


if __name__ == "__main__" and "bpy" not in sys.modules:
    launch()
    sys.exit()

import bpy
from mathutils import Matrix, Vector
from mathutils.bvhtree import BVHTree


def rgb(value):
    return tuple((byte / 255) ** 2.2 for byte in bytes.fromhex(value)) + (1,)


def surface(name, tint, roughness=.38, metal=0, glow=0, grain=False, alpha=1):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    graph = mat.node_tree
    bsdf = graph.nodes.get("Principled BSDF")
    bsdf.inputs["Base Color"].default_value = rgb(tint)
    bsdf.inputs["Roughness"].default_value = roughness
    bsdf.inputs["Metallic"].default_value = metal
    bsdf.inputs["Alpha"].default_value = alpha
    if glow:
        bsdf.inputs["Emission Color"].default_value = rgb(tint)
        bsdf.inputs["Emission Strength"].default_value = glow
    if grain:
        coords = graph.nodes.new("ShaderNodeTexCoord")
        noise = graph.nodes.new("ShaderNodeTexNoise")
        noise.inputs["Scale"].default_value = 9
        noise.inputs["Detail"].default_value = 2
        bump = graph.nodes.new("ShaderNodeBump")
        bump.inputs["Strength"].default_value = .25
        bump.inputs["Distance"].default_value = .024
        graph.links.new(coords.outputs["Object"], noise.inputs["Vector"])
        graph.links.new(noise.outputs["Fac"], bump.inputs["Height"])
        graph.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
    return mat


def palette():
    return {
        "shell": surface("Glacier ASA", "65889b", .43, grain=True),
        "base": surface("Petrol ASA", "19394b", .42, grain=True),
        "fr4": surface("Laminate", "103834"),
        "mask": surface("Solder resist", "046052", alpha=.52),
        "track": surface("Masked traces", "278e76", .32),
        "ink": surface("Silkscreen", "faf7e6"),
        "gold": surface("ENIG", "ffc252", .31, .82),
        "black": surface("Epoxy", "262d36", .48),
        "rubber": surface("Plug", "233143", .34, grain=True),
        "steel": surface("Nickel", "ccd4de", .29, .76),
        "bolt": surface("Socket cap", "485769", .28, .75),
        "brass": surface("Insert", "f5ab40", .31, .83),
        "ceramic": surface("Ceramic", "976246"),
        "green": surface("Link LED", "0cd886", .22, glow=.34),
        "blue": surface("CAN LED", "1275fb", .22, glow=.34),
        "lens_green": surface("Link guide", "049d54", .2, glow=.45),
        "lens_blue": surface("CAN guide", "003cc4", .2, glow=.45),
        "pin": surface("Contact", "f7ce76", .24, .83),
        "copper": surface("Bridge", "cb7e36", .3, .67),
        "stage": surface("Seamless paper", "e3e9ee", .84),
    }


def board(mats):
    """Load copper, mask, silk and each STEP device in the common mm frame."""
    bpy.ops.import_scene.gltf(filepath=str(GLB))
    result = []
    for obj in list(bpy.context.selected_objects):
        if obj.type != "MESH":
            continue
        ref = obj.parent.name if obj.parent else ""
        # KiCad's mask faces are at -0.050 and 1.560. Center their span
        # on the nominal 1.60 mm assembly midplane.
        transform = offset(0, 0, .045) @ Matrix.Scale(1000, 4) @ obj.matrix_world
        obj.parent = None
        obj.matrix_world = transform
        kind = obj.data.name.split(".")[0]
        if not kind.startswith("Atlas-Link_"):
            obj["designator"] = ref
        if kind == "Atlas-Link_PCB":
            w, h, _ = obj.dimensions
            if abs(w - 41.5) > .01 or abs(h - 44.5) > .01:
                raise ValueError(f"Board and case do not match, got {w} × {h}")
        for slot in obj.material_slots:
            color = slot.material.diffuse_color
            r, g, b = color[:3]
            if kind.startswith("Atlas-Link_"):
                key = {"PCB": "fr4", "silkscreen": "ink", "via": "gold",
                       "pad": "gold", "copper": "track", "soldermask": "mask"}[
                           kind.removeprefix("Atlas-Link_")]
            elif ref in ("D8", "D9") and g > r:
                key = "green" if ref == "D8" else "blue"
            elif r > .6 and b < .35:
                key = "gold"
            elif r > .28 or (ref == "U1" and r > .08):
                key = "steel"
            elif ref.startswith("C"):
                key = "ceramic"
            else:
                key = "black"
            slot.material = mats[key]
        result.append(("pcb", obj))
    required = {"Atlas-Link_PCB", "Atlas-Link_pad", "ESP32-S3-WROOM-1"}
    names = {o.data.name for _, o in result}
    if missing := required - names:
        raise ValueError(f"Missing PCB geometry in GLB: {missing}")
    # Render-only device marking on the plain shield supplied by the STEP library.
    radio = next(o for _, o in result if o.data.name == "ESP32-S3-WROOM-1")
    z = max((radio.matrix_world @ Vector(p)).z for p in radio.bound_box)
    bpy.ops.object.text_add(location=(31.25, 34.6, z + .008))
    mark = bpy.context.object
    mark.data.body = "ESP32-S3\nWROOM-1"
    mark.data.align_x = "CENTER"
    mark.data.align_y = "CENTER"
    mark.data.size = 2.15
    mark.data.materials.append(mats["bolt"])
    bpy.context.view_layer.update()
    result.append(("pcb", mark))
    return result


def assembly(mats):
    parts = board(mats)
    for item in json.loads((MESHES / "manifest.json").read_text()):
        group = item["group"]
        if group == "pcb":
            continue
        bpy.ops.wm.stl_import(filepath=str(MESHES / item["file"]))
        obj = bpy.context.object
        obj.name = item["part"]
        color = {"bottom": "base", "screw": "bolt"}.get(group, item["material"])
        obj.data.materials.append(mats[color])
        if group == "top":
            obj.data.materials.append(mats["base"])
            engraving = max(v.co.z for v in obj.data.vertices) - .6
            for polygon in obj.data.polygons:
                if abs(polygon.center.z - engraving) < .001 and polygon.normal.z > .99:
                    polygon.material_index = 1
        if group in {"top", "bottom", "plug", "screw", "insert"}:
            bevel = obj.modifiers.new("Catchlights", "BEVEL")
            bevel.width = .09 if group in ("top", "bottom") else .05
            bevel.segments = 3
            bevel.harden_normals = True
            bevel.use_clamp_overlap = True
            obj.modifiers.new("Weighted normals", "WEIGHTED_NORMAL")
        parts.append((group, obj))
    return parts


def offset(x, y, z):
    return Matrix.Translation((x, y, z))


def check_assembly(parts):
    """Check actual imported component triangles against the fitted shell parts."""
    def tree(obj):
        coords = [obj.matrix_world @ v.co for v in obj.data.vertices]
        return BVHTree.FromPolygons(coords, [p.vertices[:] for p in obj.data.polygons])

    fixtures = {obj.name: tree(obj) for group, obj in parts if group != "pcb"}
    fitted = {obj["designator"]: tree(obj) for _, obj in parts if "designator" in obj}
    if len(fitted) != 53:
        raise ValueError(f"Expected 53 fitted STEP models, got {list(fitted)}")
    collisions = [(ref, name) for ref, component in fitted.items()
                  for name, fixture in fixtures.items()
                  if (ref, name) != ("J2", "Gasket") and component.overlap(fixture)]
    if collisions:
        raise ValueError(f"Component intersects enclosure geometry: {collisions}")
    print(f"PASS: {len(fitted)} STEP models × {len(fixtures)} meshes, J2 contacts gasket by design")


def check_port(parts):
    """Trace the exported assembly before adding cameras, lights or bevels."""
    vertices, faces, owners = [], [], []
    for group, obj in parts:
        if obj.type != "MESH":
            continue
        start = len(vertices)
        vertices.extend(obj.matrix_world @ v.co for v in obj.data.vertices)
        faces.extend([start+i for i in p.vertices] for p in obj.data.polygons)
        name = obj.get("designator", obj.data.name.split(".")[0] if group == "pcb" else obj.name)
        owners.extend([name]*len(obj.data.polygons))
    tree = BVHTree.FromPolygons(vertices, faces)
    # Scan the full flare at 0.05 mm pitch, including the bezel perimeter.
    views = [(0,0), (.14,-.145), (-.14,-.145), (.4,0), (-.4,0), (0,.3), (0,-.3)]
    result = []
    for dx,dz in views:
        direction = Vector((dx,-1,dz))
        hits = Counter()
        for i in range(305):
            for j in range(208):
                start = Vector((-1.5+(i+.5)*.05, 53.401, 3.37-5.2+(j+.5)*.05))
                _, _, face, _ = tree.ray_cast(start,direction)
                name = owners[face] if face is not None else "open"
                hits[name] += 1
                if name in ("Top", "Bottom", "J2", "Gasket", "WindowTongue", "WindowStrip"):
                    continue
                x, _, z = start + direction*(start.y-44.5)
                raise ValueError(f"Rear view {(dx,dz)} sees {name} at {x:.3f}, {z:.3f}")
        assert hits["J2"] and hits["Gasket"]
        result.append(dict(direction=[dx,-1,dz], first_hits=hits))
    print(f"PASS: {len(views)*305*208} USB sightlines, no PCB, light pipes or other packages")
    if not PREVIEW:
        (HERE/"rear_visibility.json").write_text(json.dumps(result, indent=2)+"\n")


def arrange(parts, exploded):
    # Both views keep X right, +Y toward USB and +Z toward the lid in CAD.
    if exploded:
        shifts = {
            "top": (0, 0, 76), "lens": (0, 0, 36), "insert": (0, 0, 27),
            "pcb": (0, 0, 0), "plug": (0, -20, 0), "gasket": (0, 10, 0),
            "film": (0, 4, -10),
            "bottom": (0, 0, -62), "screw": (0, 0, -133),
        }
        for group, obj in parts:
            shift = {"Insert1": (0, 0, 13), "Screw0": (0, 0, -110),
                     "WindowStrip": (0, 4, -6)}.get(obj.name, shifts[group])
            obj.matrix_world = offset(*shift) @ obj.matrix_world
        return Vector((-.93, 1, 1.04)), -142
    for _, obj in parts:
        # Two angles in one shot, with each connector facing the camera once.
        center = offset(-20.75, -16, 0) @ obj.matrix_world
        rear = obj.copy()
        bpy.context.collection.objects.link(rear)
        obj.matrix_world = offset(-37, 6, 0) @ Matrix.Rotation(radians(-39), 4, "Z") @ center
        rear.matrix_world = (offset(39, -22, 12) @ Matrix.Rotation(radians(-21), 4, "X")
                             @ Matrix.Rotation(radians(172), 4, "Z") @ center)
    return Vector((0, -1, .56)), -15


def aim(obj, target):
    obj.rotation_euler = (Vector(target) - obj.location).to_track_quat("-Z", "Y").to_euler()


def softbox(position, target, size, power, color):
    bpy.ops.object.light_add(type="AREA", location=position)
    lamp = bpy.context.object
    lamp.data.shape = "DISK"
    lamp.data.size = size
    lamp.data.energy = power
    lamp.data.color = color
    aim(lamp, target)


def studio(scene, mats, direction, floor):
    bpy.context.view_layer.update()
    points = [obj.matrix_world @ Vector(corner) for obj in scene.objects
              if obj.type == "MESH" for corner in obj.bound_box]
    center = sum(points, Vector()) / len(points)
    bpy.ops.object.camera_add(location=center + direction.normalized() * 360)
    cam = scene.camera = bpy.context.object
    aim(cam, center)
    cam.data.type = "ORTHO"
    cam.data.clip_end = 2000
    bpy.context.view_layer.update()
    inverse = cam.matrix_world.inverted()
    screen = [inverse @ pt for pt in points]
    x0, x1 = min(pt.x for pt in screen), max(pt.x for pt in screen)
    y0, y1 = min(pt.y for pt in screen), max(pt.y for pt in screen)
    cam.location = cam.matrix_world @ Vector(((x0+x1)/2, (y0+y1)/2, 0))
    aspect = scene.render.resolution_x / scene.render.resolution_y
    cam.data.ortho_scale = max(x1-x0, (y1-y0)*aspect) * 1.074 / min(aspect, 1)
    bpy.ops.mesh.primitive_plane_add(size=2000, location=(0, 0, floor))
    bpy.context.object.data.materials.append(mats["stage"])
    center = Vector((0, 0, 0))
    softbox((-100, -125, 154), center, 95, 545000, (1, .94, .86))
    softbox((116, -53, 72), center, 125, 247000, (.8, .92, 1))
    softbox((40, 98, 150), center, 86, 585000, (.85, .94, 1))
    scene.world.use_nodes = True
    scene.world.node_tree.nodes["Background"].inputs["Color"].default_value = (.53, .58, .67, 1)


def render(exploded):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene
    scene.world = bpy.data.worlds.new("Studio")
    scene.render.engine = "CYCLES"
    prefs = bpy.context.preferences.addons["cycles"].preferences
    if any(dev.type == "OPTIX" for dev in prefs.get_devices_for_type("OPTIX")):
        prefs.compute_device_type = "OPTIX"
        for dev in prefs.devices:
            dev.use = dev.type == "OPTIX"
        scene.cycles.device = "GPU"
    scene.cycles.samples = 8 if PREVIEW else 64
    scene.cycles.use_denoising = True
    scene.cycles.max_bounces = 5
    scene.view_settings.view_transform = "AgX"
    scene.view_settings.look = "AgX - Medium High Contrast"
    scene.render.resolution_x, scene.render.resolution_y = (
        (2100, 3600) if exploded else (3600, 1700))
    scene.render.resolution_percentage = 30 if PREVIEW else 100
    mats = palette()
    parts = assembly(mats)
    if not exploded:
        check_assembly(parts)
        check_port(parts)
    studio(scene, mats, *arrange(parts, exploded))
    name = "exploded" if exploded else "assembled"
    scene.render.filepath = str((MESHES if PREVIEW else HERE) / f"atlas_link_revb_{name}.png")
    bpy.ops.render.render(write_still=True)


if __name__ == "__main__":
    render(False)
    render(True)
