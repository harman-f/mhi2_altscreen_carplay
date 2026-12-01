#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Private build inputs of the optional wireless module (HOST ONLY).

The wireless module ships third-party runtime files that this repository does not contain: receiver and video
launchers, preload libraries, HMI jars, the Bluetooth interposer and the expected-state file of the stock btstack.
They reach the package the same way the OEM-derived HMI jars do: as private build inputs, verified against a lock
file that lives next to them (never in this repository) and copied into the package as opaque bytes.

Input directory layout (``--wireless-dir`` of build_modular.py, ``MIBR_WIRELESS_INPUT_DIR`` of
build_hmi_and_package.sh):

    <dir>/WIRELESS_INPUTS.lock.json      the lock (schema below), pinned by its own SHA-256 where a pin is given
    <dir>/files/<name>                   one file per entry of the lock, flat, no symlinks, nothing unlisted

Lock schema 1::

    {
      "schema": 1,
      "module": "wireless",
      "profile": "skoda-mu1440-p4526",
      "files": {"<name>": {"sha256": "<64 hex>", "size": <bytes>}, ...},
      "connectivity_json": {"stock_sha256": "<64 hex>", "patched_sha256": "<64 hex>"[, "mode": "644"]}
    }

``<name>`` is one of the fixed names in OPAQUE below (the table is the public contract: names, unit targets and modes;
it carries no hashes). ``stock_sha256`` is the measured stock state of the unit's connectivity.json and
``patched_sha256`` is what the committed transform (profile integration/connectivity-btstack.awk) makes of it;
``make-lock`` computes both from a stock copy. ``mode`` is optional: without it the installer keeps the file mode
the unit has.

Without the directory the module is simply not built (build_modular logs WIRELESS_MODULE=SKIPPED and the package is
complete without it). With the directory every problem is a hard error: a half-valid input set never yields a package.

    wireless_inputs.py make-lock --dir DIR --stock-connectivity FILE   write DIR/WIRELESS_INPUTS.lock.json
    wireless_inputs.py check --dir DIR [--lock-sha256 HEX]             verify DIR against its lock
"""
import argparse
import hashlib
import json
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]

MODULE = "wireless"
PROFILE_ID = "skoda-mu1440-p4526"
LOCK_NAME = "WIRELESS_INPUTS.lock.json"
SCHEMA = 1
APP = "/mnt/app/root/mibr"
ADDON = APP + "/addons/wireless"
CPM = "/mnt/app/carplaymaps"
CONNECTIVITY = "/mnt/system/etc/eso/production/connectivity.json"
CONNECTIVITY_TRANSFORM = "integration/connectivity-btstack.awk"

# name -> (unit target, mode, required). Mode and target are policy, not data of the lock.
OPAQUE = {
    "wireless-receiver-exec": (CPM + "/wireless-receiver-exec", "755", True),
    "wireless-video-exec": (CPM + "/wireless-video-exec", "755", True),
    "wcp_video_stock": (CPM + "/wcp_video_stock", "755", True),
    "wcp_receiver": (CPM + "/wcp_receiver", "755", True),
    "wcp_video_tap": (CPM + "/wcp_video_tap", "755", False),
    "libomonob-wireless-maps.so": (CPM + "/libomonob-wireless-maps.so", "644", True),
    "libv75-transport.so": (CPM + "/libv75-transport.so", "644", True),
    "libv75-wireless-video-tap.so": (CPM + "/libv75-wireless-video-tap.so", "644", False),
    "libbtwcp.so": ("/mnt/ota/libbtwcp.so", "644", True),
    "MIBR-WcpTouch-MU1440.jar": (CPM + "/jars/MIBR-WcpTouch-MU1440.jar", "644", False),
    "CarPlayWireless-SI.jar": (CPM + "/jars/CarPlayWireless-SI.jar", "644", False),
    "CarPlayWireless-CP.jar": (CPM + "/jars/CarPlayWireless-CP.jar", "644", False),
    "MIBR-OmonobPhone-MU1440.jar": (CPM + "/jars/MIBR-OmonobPhone-MU1440.jar", "644", False),
    "CarPlayClusterControls-MU1440.jar": (CPM + "/jars/CarPlayClusterControls-MU1440.jar", "644", False),
    # private input that is configuration of the module itself (expected state of the stock btstack)
    "stock-btstack.expect": (ADDON + "/config/stock-btstack.expect", "644", True),
}
# The project's own scripts of the module (modules/wireless/runtime) and the bridge from the QNX build.
OWN_SCRIPTS = ("mibr-wireless.ksh", "mibr-wireless-btstack.ksh", "mibr-wireless-pf.ksh",
               "mibr-wireless-pfwatch.ksh", "mibr-wireless-chansync.ksh")
BRIDGE = "mibr-wcp-alt-bridge"
BRIDGE_NATIVE = "bin/wireless/" + BRIDGE


class WirelessInputError(Exception):
    pass


def sha(data):
    return hashlib.sha256(data).hexdigest()


def _is_hex(value):
    return isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value)


def load(directory, lock_sha256=None):
    """Verify DIRECTORY against its lock; return {"files": {name: bytes}, "connectivity": {...}, "lock_sha256": hex}."""
    d = Path(directory)
    lock_path = d / LOCK_NAME
    if not d.is_dir():
        raise WirelessInputError("wireless input directory not found")
    if not lock_path.is_file() or lock_path.is_symlink():
        raise WirelessInputError("%s missing in the wireless input directory" % LOCK_NAME)
    raw = lock_path.read_bytes()
    if lock_sha256 is not None and sha(raw) != lock_sha256:
        raise WirelessInputError("wireless lock does not match its pinned SHA-256")
    try:
        lock = json.loads(raw.decode("utf-8"))
    except (ValueError, UnicodeDecodeError) as exc:
        raise WirelessInputError("wireless lock is not valid JSON: %s" % exc) from exc
    if not isinstance(lock, dict) or lock.get("schema") != SCHEMA or lock.get("module") != MODULE:
        raise WirelessInputError("wireless lock: schema/module mismatch")
    if lock.get("profile") != PROFILE_ID:
        raise WirelessInputError("wireless lock is not for profile %s" % PROFILE_ID)
    entries = lock.get("files")
    if not isinstance(entries, dict) or not entries:
        raise WirelessInputError("wireless lock lists no files")
    unknown = sorted(set(entries) - set(OPAQUE))
    if unknown:
        raise WirelessInputError("wireless lock names unknown files: " + ", ".join(unknown))
    absent = sorted(n for n, spec in OPAQUE.items() if spec[2] and n not in entries)
    if absent:
        raise WirelessInputError("wireless lock lacks required files: " + ", ".join(absent))
    fdir = d / "files"
    present = {p.name for p in fdir.iterdir()} if fdir.is_dir() else set()
    if present - set(entries):
        raise WirelessInputError("wireless input has unlisted files: " + ", ".join(sorted(present - set(entries))))
    files = {}
    for name in sorted(entries):
        row = entries[name]
        p = fdir / name
        if not isinstance(row, dict) or not _is_hex(row.get("sha256")) or not isinstance(row.get("size"), int):
            raise WirelessInputError("wireless lock row malformed: " + name)
        if p.is_symlink() or not p.is_file():
            raise WirelessInputError("wireless input file missing or not a regular file: " + name)
        data = p.read_bytes()
        if len(data) != row["size"] or sha(data) != row["sha256"]:
            raise WirelessInputError("wireless input file differs from its lock row: " + name)
        files[name] = data
    cj = lock.get("connectivity_json")
    if (not isinstance(cj, dict) or not _is_hex(cj.get("stock_sha256")) or not _is_hex(cj.get("patched_sha256"))
            or cj.get("mode") not in (None, "644", "444", "755")):
        raise WirelessInputError("wireless lock: connectivity_json stock/patched hashes malformed")
    if cj["stock_sha256"] == cj["patched_sha256"]:
        raise WirelessInputError("wireless lock: stock and patched connectivity hashes are equal")
    return {"files": files,
            "connectivity": {"stock_sha256": cj["stock_sha256"], "patched_sha256": cj["patched_sha256"],
                             "mode": cj.get("mode")},
            "lock_sha256": sha(raw)}


def run_transform(awk_file, stock):
    """The committed transform applied to STOCK bytes with the host's awk; refuses on a non-zero exit."""
    awk = shutil.which("gawk") or shutil.which("awk")
    if awk is None:
        raise WirelessInputError("awk not found")
    r = subprocess.run([awk, "-f", str(awk_file)], input=stock, capture_output=True)
    if r.returncode != 0:
        raise WirelessInputError("the connectivity transform refused the stock file (exit %d)" % r.returncode)
    return r.stdout


def make_lock(directory, stock_connectivity, repo=ROOT):
    d = Path(directory)
    fdir = d / "files"
    if not fdir.is_dir():
        raise WirelessInputError("no files/ directory in " + str(d))
    entries = {}
    for p in sorted(fdir.iterdir()):
        if p.is_symlink() or not p.is_file():
            raise WirelessInputError("not a regular file: " + p.name)
        data = p.read_bytes()
        entries[p.name] = {"sha256": sha(data), "size": len(data)}
    stock = Path(stock_connectivity).read_bytes()
    patched = run_transform(Path(repo) / "modules/profiles" / PROFILE_ID / CONNECTIVITY_TRANSFORM, stock)
    lock = {"schema": SCHEMA, "module": MODULE, "profile": PROFILE_ID, "files": entries,
            "connectivity_json": {"stock_sha256": sha(stock), "patched_sha256": sha(patched)}}
    (d / LOCK_NAME).write_text(json.dumps(lock, indent=2, sort_keys=True) + "\n", encoding="utf-8", newline="\n")
    load(d)  # the freshly written lock must verify
    return lock


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    m = sub.add_parser("make-lock")
    m.add_argument("--dir", type=Path, required=True)
    m.add_argument("--stock-connectivity", type=Path, required=True)
    c = sub.add_parser("check")
    c.add_argument("--dir", type=Path, required=True)
    c.add_argument("--lock-sha256")
    a = ap.parse_args(argv)
    try:
        if a.cmd == "make-lock":
            make_lock(a.dir, a.stock_connectivity)
            print("WIRELESS_LOCK=WRITTEN")
        else:
            got = load(a.dir, a.lock_sha256)
            print("WIRELESS_INPUTS=OK files=%d lock_sha256=%s" % (len(got["files"]), got["lock_sha256"]))
    except WirelessInputError as exc:
        print("WIRELESS_INPUTS=FAIL " + str(exc), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
