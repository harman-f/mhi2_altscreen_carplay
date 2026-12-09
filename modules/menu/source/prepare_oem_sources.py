#!/usr/bin/env python3
"""Patch two (optionally three) caller-supplied OEM source files in a private build directory.

The inputs are not distributed. Each patch is guarded by exact unique anchors,
read as data from modules/profiles/<id>/hmi/oem-anchors.json; source drift fails
closed instead of producing a partial replacement.
"""
import argparse
import json
from pathlib import Path


def replace_once(text, old, new, label):
    count = text.count(old)
    if count != 1:
        raise ValueError(label + "_ANCHOR_COUNT=" + str(count))
    return text.replace(old, new, 1)


DEFAULT_PROFILE = "skoda-mu1440-p4526"
PROFILES_DIR = Path(__file__).resolve().parents[2] / "profiles"
FUEL_WARNING_PATH = "de/vw/mib/asl/internal/navigation/poi/onboard/fuelwarning/PoiTargetFuelWarning.java"
PHONE_BATTERY_BINDING_PATH = "de/vw/mib/bap/mqbab2/telephone/functions/carplay/TelephoneBindingFactoryCarPlay.java"
PHONE_BATTERY_SUPPORT_PATH = "de/vw/mib/bap/mqbab2/telephone/functions/carplay/MobileServiceSupportCarPlay.java"
_CACHE = {}


def load_anchors(profile=DEFAULT_PROFILE, profiles_dir=None):
    """Anchor set (data) of one profile: modules/profiles/<id>/hmi/oem-anchors.json.

    A profile may reuse another profile's anchors with "anchors_from".
    """
    base = Path(profiles_dir) if profiles_dir else PROFILES_DIR
    key = (str(base), profile)
    if key in _CACHE:
        return _CACHE[key]
    seen = []
    name = profile
    while True:
        if name in seen or "/" in name or "\\" in name or name.startswith("."):
            raise ValueError("PROFILE_ANCHORS_INVALID=" + name)
        seen.append(name)
        path = base / name / "hmi" / "oem-anchors.json"
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            raise ValueError("PROFILE_ANCHORS_MISSING=" + name)
        if "anchors_from" not in data:
            break
        name = data["anchors_from"]
    _CACHE[key] = data
    return data


def apply_anchor_set(text, spec, already_patched_label):
    """Apply guarded exact-anchor edits; every anchor must occur exactly once."""
    for marker in spec["already_patched_markers"]:
        if marker in text:
            raise ValueError(already_patched_label)
    for edit in spec["edits"]:
        text = replace_once(text, edit["old"], edit["new"], edit["label"])
    return text


def patch_activator(text, anchors=None):
    anchors = anchors or load_anchors()
    return apply_anchor_set(text, anchors["activator"], "ACTIVATOR_ALREADY_PATCHED")


def patch_widget_factory(text, anchors=None):
    anchors = anchors or load_anchors()
    return apply_anchor_set(text, anchors["widget_factory"], "WIDGET_FACTORY_ALREADY_PATCHED")


def patch_fuel_warning(text, anchors=None):
    """Optional third input (profiles that define a fuel_warning section only)."""
    anchors = anchors or load_anchors()
    if "fuel_warning" not in anchors:
        raise ValueError("FUEL_WARNING_NOT_DEFINED_FOR_PROFILE")
    return apply_anchor_set(text, anchors["fuel_warning"], "FUEL_WARNING_ALREADY_PATCHED")


def patch_phone_battery_binding(text, anchors=None):
    """Optional input (profiles that define a phone_battery_binding section only)."""
    anchors = anchors or load_anchors()
    if "phone_battery_binding" not in anchors:
        raise ValueError("PHONE_BATTERY_NOT_DEFINED_FOR_PROFILE")
    return apply_anchor_set(text, anchors["phone_battery_binding"], "PHONE_BATTERY_BINDING_ALREADY_PATCHED")


def patch_phone_battery_support(text, anchors=None):
    """Optional input (profiles that define a phone_battery_support section only)."""
    anchors = anchors or load_anchors()
    if "phone_battery_support" not in anchors:
        raise ValueError("PHONE_BATTERY_NOT_DEFINED_FOR_PROFILE")
    return apply_anchor_set(text, anchors["phone_battery_support"], "PHONE_BATTERY_SUPPORT_ALREADY_PATCHED")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--activator", required=True, type=Path,
                        help="local source for the target CIO Activator")
    parser.add_argument("--widget-factory", required=True, type=Path,
                        help="local source for the target WidgetFactoryImpl")
    parser.add_argument("--fuel-warning", type=Path, default=None,
                        help="optional local source for PoiTargetFuelWarning (fuel-popup gate)")
    parser.add_argument("--phone-battery-binding", type=Path, default=None,
                        help="optional local source for TelephoneBindingFactoryCarPlay (phone battery stage)")
    parser.add_argument("--phone-battery-support", type=Path, default=None,
                        help="optional local source for MobileServiceSupportCarPlay (phone battery support flag)")
    parser.add_argument("--out-dir", required=True, type=Path,
                        help="private generated-source directory")
    parser.add_argument("--profile", default=DEFAULT_PROFILE,
                        help="profile id whose hmi/oem-anchors.json is applied")
    args = parser.parse_args()
    try:
        anchors = load_anchors(args.profile)
        activator = args.activator.read_text(encoding="utf-8").replace("\r\n", "\n")
        widget = args.widget_factory.read_text(encoding="utf-8").replace("\r\n", "\n")
        activator = patch_activator(activator, anchors)
        widget = patch_widget_factory(widget, anchors)
        fuel = None
        if args.fuel_warning is not None:
            fuel = patch_fuel_warning(args.fuel_warning.read_text(encoding="utf-8").replace("\r\n", "\n"), anchors)
        extra = []
        for given, patcher, rel in ((args.phone_battery_binding, patch_phone_battery_binding, PHONE_BATTERY_BINDING_PATH),
                                    (args.phone_battery_support, patch_phone_battery_support, PHONE_BATTERY_SUPPORT_PATH)):
            if given is not None:
                extra.append((rel, patcher(given.read_text(encoding="utf-8").replace("\r\n", "\n"), anchors)))
        a_path = args.out_dir / "de/vw/mib/cio/internal/Activator.java"
        w_path = args.out_dir / "generated/de/vw/mib/global/view/internal/WidgetFactoryImpl.java"
        a_path.parent.mkdir(parents=True, exist_ok=True)
        w_path.parent.mkdir(parents=True, exist_ok=True)
        a_path.write_text(activator, encoding="utf-8", newline="\n")
        w_path.write_text(widget, encoding="utf-8", newline="\n")
        if fuel is not None:
            f_path = args.out_dir / FUEL_WARNING_PATH
            f_path.parent.mkdir(parents=True, exist_ok=True)
            f_path.write_text(fuel, encoding="utf-8", newline="\n")
        for rel, patched in extra:
            e_path = args.out_dir / rel
            e_path.parent.mkdir(parents=True, exist_ok=True)
            e_path.write_text(patched, encoding="utf-8", newline="\n")
        print(anchors.get("pass_label", "OEM_SOURCE_PATCH") + "=PASS inputs=" + str(2 + (fuel is not None) + len(extra)) + " outputs=private-build-only")
        return 0
    except (OSError, UnicodeError, ValueError) as error:
        raise SystemExit(str(error))


if __name__ == "__main__":
    raise SystemExit(main())
