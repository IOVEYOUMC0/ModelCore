"""Generate an optional manifest next to a local copy of the example blueprints."""
from pathlib import Path
import argparse
import json

LAMPS = ("headlight_l", "headlight_r", "glow_headlight_l", "glow_headlight_r")
PAINT = ("front_panel", "cowl", "bonnet_skin", "bonnet_lip", "bonnet_press", "tail_panel") + tuple(
    part + "_" + side for side in ("l", "r") for part in (
        "wing", "wing_top", "wing_end", "front_jamb", "sill", "rear_quarter", "rear_post",
        "quarter_front", "quarter_rear", "quarter_top", "rear_corner", "back_skirt",
        "door_panel", "door_fold", "door_stamp", "door_leading", "door_back", "window_top"))


def touring_lod(author):
    """Author-selected groups of details. Never edit a model or remove a seat locator."""
    gauges = ("clocks", "radio", "vent_", "control_", "climate_", "glove_", "map_",
              "pedal_", "shift_", "transfer_", "cup_", "parking_", "glow_clocks",
              "glow_radio", "glow_climate", "glow_switch", "glow_vent", "switch_bank")
    trim = ("seat_insert_", "seat_waterfall_", "seat_crown_", "seat_wing_", "lumbar_",
            "shoulder_", "stitch_", "headrest_stay_", "seat_pocket_", "pocket_lip_",
            "seat_buckle_", "belt_", "rear_insert_", "rear_lip_", "rear_pad_",
            "rear_cheek_", "rear_wing_", "rear_stay_", "rear_buckle_", "rear_belt_",
            "foot_mat_", "footwell_", "rear_floor_mat_", "kick_plate_", "bag_", "case_grip")
    groups = {g["uuid"]: g["name"] for g in author["groups"]}
    cabin = set()
    def collect(entries):
        for node in entries:
            if isinstance(node, dict):
                children = node.get("children", [])
                if groups.get(node["uuid"]) in ("interior", "seat_l", "seat_r"):
                    cabin.update(x for x in children if isinstance(x, str))
                collect(children)
    collect(author["outliner"])

    def select(prefixes):
        return ["uuid:" + e["uuid"] for e in author["elements"]
                if e["uuid"] in cabin and e.get("type", "cube") == "cube" and e.get("name", "").startswith(prefixes)]
    return dict(enabled=True, hysteresis=2, levels=[
        dict(distance=28, exclude=["field_gear", "engine_bay", "wiper_l", "wiper_r"],
             exclude_elements=select(gauges)),
        dict(distance=48, exclude_elements=select(trim))])


def manifest(project, effects=False, flash=False, lod=False):
    relative = "blueprints/wayfarers/trail_rover.bbmodel"
    source = project / relative
    author = json.loads(source.read_text("utf8"))
    base = json.loads(source.with_suffix(".ui.json").read_text("utf8"))
    base.pop("id", None)
    base.pop("name", None)
    base["file"] = relative

    def resolve(names):
        result = []
        for name in names:
            ids = [part["uuid"] for part in author["elements"] if part.get("name") == name]
            if len(ids) != 1:
                raise ValueError(f"Expected one cube {name}. Found {len(ids)}")
            result.append("uuid:" + ids[0])
        return result

    lamp = dict(targets=resolve(LAMPS), color="#fff4c2", mix=.86, emission=15)
    body = dict(targets=resolve(PAINT), color="#2475cd", mix=.67)
    models = {}
    if lod:
        base["geometry_lod"] = touring_lod(author)
        models["trail:range"] = {"extends": "trail:base", "id": "trail_range"}
    for key, rules in (("lit", [lamp]), ("blue", [body]), ("blue_lit", [body, lamp])):
        models["trail:" + key] = {"extends": "trail:base", "id": "trail_" + key, "material_overrides": rules}
    if effects:
        profiles = list(base["menu_viewports"])
        for mode in ("pulse", "flow", "hide", "emissive", "fault", "fade", "translucent", "outside"):
            entry = dict(id=mode, effect=mode, padding=5, ping_pong=True, color="#FF9B33" if mode == "fault" else "#50E9FF")
            if mode == "fault":
                entry["allow_flash"] = flash
            if mode == "translucent":
                entry["surface_alpha"] = 74
            profiles.append(entry)
        for name, side in (("cut", "low"), ("slice", "high")):
            profiles.append(dict(id=name, section=dict(axis="x", at=.5, keep=side), ping_pong=True, padding=5))
        models["trail:lab"] = {"extends": "trail:base", "id": "trail_lab", "native_variant": None,
                               "runtime_bones": None, "runtime_locators": None, "geometry_lod": None, "runtime_animation": None,
                               "menu_viewports": profiles}
    return dict(templates={"trail:base": base}, models=models)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("project", type=Path)
    parser.add_argument("--effects", action="store_true", help="Include the experimental Ray effect gallery")
    parser.add_argument("--flash", action="store_true", help="Enable low-frequency blinking for the fault profile")
    parser.add_argument("--lod", action="store_true", help="Add trail_range and simplify distant interiors on the optional variants")
    parser.add_argument("--output", type=Path, help="Write a separate manifest to merge by hand")
    args = parser.parse_args()
    path = args.output or args.project / "model-resources.json"
    data = manifest(args.project, args.effects, args.flash, args.lod)
    with path.open("x", encoding="utf8") as out:
        json.dump(data, out, ensure_ascii=False, indent=2)
        out.write("\n")
