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
WLAN_MAIN_PATH = "de/vw/mib/asl/internal/connectivity/StateWLANMain.java"
NETWORKING_PATH = "de/vw/mib/asl/internal/connectivity/TargetASLNetworking.java"
EVENT_DISPATCHER_PATH = "de/vw/mib/event/internal/dispatcher/SystemEventDispatcherImpl.java"
PHONE_SETTER_PATH = "de/vw/mib/asl/internal/phone/TargetASLPhoneSetter.java"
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


def patch_wlan_main(text, anchors=None):
    """Optional input (profiles with a wlan_main section): the stock WLAN menu keeps the client role with a SIM
    when the wlansim option is on. Each anchor must occur exactly "expected_count" times (default 1); a bare
    isSimOrSurfstickInserted() call outside the anchors would stay ungated silently, so the call count is checked too."""
    anchors = anchors or load_anchors()
    if "wlan_main" not in anchors:
        raise ValueError("WLAN_MAIN_NOT_DEFINED_FOR_PROFILE")
    spec = anchors["wlan_main"]
    expected = spec.get("expected_count", 1)
    for marker in spec["already_patched_markers"]:
        if marker in text:
            raise ValueError("WLAN_MAIN_ALREADY_PATCHED")
    for edit in spec["edits"]:
        count = text.count(edit["old"])
        if count != expected:
            raise ValueError(edit["label"] + "_ANCHOR_COUNT=" + str(count) + " (expected " + str(expected) + ")")
        text = text.replace(edit["old"], edit["new"])
    if text.count("isSimOrSurfstickInserted()") != expected:
        raise ValueError("WLAN_MAIN_SIM_CALL_COUNT=" + str(text.count("isSimOrSurfstickInserted()")))
    return text


def patch_popup_input(text, section, label, anchors=None):
    """Optional inputs of the popup filter (profiles with a networking / event_dispatcher section): every edit anchor must
    occur exactly "expected_count" times (default 1), the patched text must carry the gate call, and the original
    already-patched markers must be absent."""
    anchors = anchors or load_anchors()
    if section not in anchors:
        raise ValueError(label + "_NOT_DEFINED_FOR_PROFILE")
    spec = anchors[section]
    expected = spec.get("expected_count", 1)
    for marker in spec["already_patched_markers"]:
        if marker in text:
            raise ValueError(label + "_ALREADY_PATCHED")
    for edit in spec["edits"]:
        count = text.count(edit["old"])
        if count != expected:
            raise ValueError(edit["label"] + "_ANCHOR_COUNT=" + str(count) + " (expected " + str(expected) + ")")
        text = text.replace(edit["old"], edit["new"])
    for marker in spec["already_patched_markers"]:
        if text.count(marker) < expected:
            raise ValueError(label + "_PATCH_RESULT_INVALID")
    return text


def patch_networking(text, anchors=None):
    """TargetASLNetworking: internet access popup gate (ask|allow|deny) at the sender."""
    return patch_popup_input(text, "networking", "NETWORKING", anchors)


def patch_event_dispatcher(text, anchors=None):
    """SystemEventDispatcherImpl: drop the three SIM/NAD popup HMI events (popup filter)."""
    return patch_popup_input(text, "event_dispatcher", "EVENT_DISPATCHER", anchors)


def patch_phone_setter(text, anchors=None):
    """TargetASLPhoneSetter: keep the SIM voice mode when CarPlay / Android Auto connects (sim_mode_on_carplay = keep; popup filter beta10.2)."""
    return patch_popup_input(text, "phone_setter", "PHONE_SETTER", anchors)


def cfr_throw_idiom(text):
    """CFR (r2 decompile) writes `throw new NoClassDefFoundError().initCause(e);`, which javac rejects because initCause returns
    Throwable. The decompiled source stays as delivered; the build applies the same cast the other private inputs carry."""
    return text.replace("throw new NoClassDefFoundError().initCause(", "throw (Error)new NoClassDefFoundError().initCause(")


def patch_phone_battery_binding(text, anchors=None):
    """Optional input (profiles that define a phone_battery_binding section only)."""
    anchors = anchors or load_anchors()
    if "phone_battery_binding" not in anchors:
        raise ValueError("PHONE_BATTERY_NOT_DEFINED_FOR_PROFILE")
    return cfr_throw_idiom(apply_anchor_set(text, anchors["phone_battery_binding"], "PHONE_BATTERY_BINDING_ALREADY_PATCHED"))


def patch_phone_battery_support(text, anchors=None):
    """Optional input (profiles that define a phone_battery_support section only)."""
    anchors = anchors or load_anchors()
    if "phone_battery_support" not in anchors:
        raise ValueError("PHONE_BATTERY_NOT_DEFINED_FOR_PROFILE")
    return cfr_throw_idiom(apply_anchor_set(text, anchors["phone_battery_support"], "PHONE_BATTERY_SUPPORT_ALREADY_PATCHED"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--activator", required=True, type=Path,
                        help="local source for the target CIO Activator")
    parser.add_argument("--widget-factory", required=True, type=Path,
                        help="local source for the target WidgetFactoryImpl")
    parser.add_argument("--fuel-warning", type=Path, default=None,
                        help="optional local source for PoiTargetFuelWarning (fuel-popup gate)")
    parser.add_argument("--wlan-main", type=Path, default=None,
                        help="optional local source for StateWLANMain (wlansim gate, stock WLAN menu)")
    parser.add_argument("--networking", type=Path, default=None,
                        help="optional local source for TargetASLNetworking (popup filter: internet access popup)")
    parser.add_argument("--event-dispatcher", type=Path, default=None,
                        help="optional local source for SystemEventDispatcherImpl (popup filter: SIM/NAD popup events)")
    parser.add_argument("--phone-setter", type=Path, default=None,
                        help="optional local source for TargetASLPhoneSetter (popup filter: sim_mode_on_carplay)")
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
        wlan = None
        if args.wlan_main is not None:
            wlan = patch_wlan_main(args.wlan_main.read_text(encoding="utf-8").replace("\r\n", "\n"), anchors)
        net = None
        if args.networking is not None:
            net = patch_networking(args.networking.read_text(encoding="utf-8").replace("\r\n", "\n"), anchors)
        disp = None
        if args.event_dispatcher is not None:
            disp = patch_event_dispatcher(args.event_dispatcher.read_text(encoding="utf-8").replace("\r\n", "\n"), anchors)
        setter = None
        if args.phone_setter is not None:
            setter = patch_phone_setter(args.phone_setter.read_text(encoding="utf-8").replace("\r\n", "\n"), anchors)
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
        if wlan is not None:
            wl_path = args.out_dir / WLAN_MAIN_PATH
            wl_path.parent.mkdir(parents=True, exist_ok=True)
            wl_path.write_text(wlan, encoding="utf-8", newline="\n")
        for patched, rel in ((net, NETWORKING_PATH), (disp, EVENT_DISPATCHER_PATH), (setter, PHONE_SETTER_PATH)):
            if patched is not None:
                o_path = args.out_dir / rel
                o_path.parent.mkdir(parents=True, exist_ok=True)
                o_path.write_text(patched, encoding="utf-8", newline="\n")
        for rel, patched in extra:
            e_path = args.out_dir / rel
            e_path.parent.mkdir(parents=True, exist_ok=True)
            e_path.write_text(patched, encoding="utf-8", newline="\n")
        print(anchors.get("pass_label", "OEM_SOURCE_PATCH") + "=PASS inputs=" + str(2 + (fuel is not None) + (wlan is not None) + (net is not None) + (disp is not None) + (setter is not None) + len(extra)) + " outputs=private-build-only")
        return 0
    except (OSError, UnicodeError, ValueError) as error:
        raise SystemExit(str(error))


if __name__ == "__main__":
    raise SystemExit(main())
