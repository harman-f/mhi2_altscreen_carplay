#!/usr/bin/env python3
"""Byte-order gate for the datapool/event/target ids used by the de.mibr.* classes.

The pre-beta10.3 OEM overrides were built through a converter that byte-swapped every CONSTANT_Integer, so ids copied from
that output (for example -461171456 instead of 1410020) looked plausible but never matched the unit. This gate takes the
set of every Integer constant of the exact OEM jar and fails if a de.mibr.* class carries a large int constant that is NOT
in that set while its byte-swapped value IS (= a swapped OEM id). Everything else is only counted.

usage: oem_id_gate.py --oem OEM.jar --mibr MIBR.jar [--allowlist ids.json]   (ids.json: {"de/mibr/hmi/X": {"<value>": "reason"}})
exit 0 PASS, 1 swapped id found, 2 input error
"""
import argparse, json, struct, sys, zipfile

import oem_const_gate as g

LARGE = 65536


def swap(v):
    r = int.from_bytes((v & 0xFFFFFFFF).to_bytes(4, "big"), "little")
    return r - (1 << 32) if r >= 1 << 31 else r


def class_ints(path, prefix=None):
    out = {}
    with zipfile.ZipFile(path) as z:
        for n in z.namelist():
            if n.endswith(".class") and (prefix is None or n.startswith(prefix)):
                cp, _ = g.parse_class(z.read(n))
                out[n[:-6]] = {v for (k, v) in cp if k == "i"}
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--oem", required=True)
    ap.add_argument("--mibr", required=True)
    ap.add_argument("--allowlist")
    a = ap.parse_args()
    try:
        al = json.load(open(a.allowlist)) if a.allowlist else {}
        oem = set()
        for s in class_ints(a.oem).values():
            oem |= s
        mibr = class_ints(a.mibr, "de/mibr/")
    except (OSError, ValueError, zipfile.BadZipFile) as e:
        print("oem-id-gate: ERROR: %s" % e, file=sys.stderr)
        return 2
    bad, other = [], 0
    for cls, vals in sorted(mibr.items()):
        for v in sorted(vals):
            if abs(v) < LARGE or v in oem:
                continue
            if swap(v) in oem:
                if str(v) in al.get(cls, {}):
                    continue
                bad.append((cls, v, swap(v)))
            else:
                other += 1
    for cls, v, s in bad:
        print("  SWAPPED_ID %s %d (OEM has %d)" % (cls, v, s))
    print("oem-id-gate: %d de.mibr classes, %d swapped id(s), %d other large constants not in the OEM id set (counted only)" % (len(mibr), len(bad), other))
    print("oem-id-gate: %s" % ("FAIL" if bad else "PASS"))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
