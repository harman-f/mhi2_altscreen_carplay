#!/usr/bin/env python3
"""Compare the listener adapters of the BT wake source with the real OEM interfaces (needs lsd.jar and javap).

Usage: verify_dsi_listener_stubs.py <lsd.jar>
Fails when an adapter lacks a method of DSIBluetoothListener / DSIPowerManagementListener (the car would throw
AbstractMethodError at the first callback) or declares one the interface does not have.
SPDX-License-Identifier: GPL-3.0-only. Written for CaneTLOTW/M.I.B._Research#194 (beta10-hybrid).
"""
import pathlib
import re
import subprocess
import sys

SRC = pathlib.Path(__file__).resolve().parents[1] / "java" / "de" / "mibr" / "hmi" / "MibrBtWakeAdapter.java"


def iface_methods(jar, cls):
    out = subprocess.run(["javap", "-classpath", jar, cls], check=True, capture_output=True, text=True).stdout
    return {m for m in re.findall(r"\b(\w+)\(", out)}


def main():
    jar = sys.argv[1]
    text = SRC.read_text(encoding="utf-8")
    bt_part, power_part = text.split("static final class Power", 1)
    bad = 0
    for cls, part in (("org.dsi.ifc.bluetooth.DSIBluetoothListener", bt_part), ("org.dsi.ifc.powermanagement.DSIPowerManagementListener", power_part)):
        want = iface_methods(jar, cls) | iface_methods(jar, "org.dsi.ifc.base.DSIListener")
        have = set(re.findall(r"public void (\w+)\(", part))
        for m in sorted(want - have):
            print("MISSING in adapter:", cls.rsplit(".", 1)[1], m); bad += 1
        for m in sorted(have - want):
            print("NOT in interface:", cls.rsplit(".", 1)[1], m); bad += 1
    print("STUBS", "OK" if not bad else "FAIL")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
