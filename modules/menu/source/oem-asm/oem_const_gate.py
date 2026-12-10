#!/usr/bin/env python3
"""OEM constant gate.

Compares, for every class that exists with the same name in the OEM jar and in
the MIBR jar, the multiset of int/long constants used by each method
(ldc / ldc_w / ldc2_w of Integer/Long, sipush, bipush).  A changed multiset in a
method present on both sides is a deviation.  New / missing methods and
class-level constant-pool differences are only reported.

Pure standard library, own minimal classfile parser (no javap / JDK needed).

Exit codes: 0 = PASS, 1 = deviation(s) not covered by the allowlist,
2 = usage / input / allowlist error.
"""
import argparse
import json
import struct
import sys
import zipfile
from collections import Counter

# ---------------------------------------------------------------- classfile

# opcode -> total length (incl. opcode) for fixed-length instructions
_LEN = {}
for _op in range(0x00, 0x10):
    _LEN[_op] = 1          # nop .. dconst_1
_LEN[0x10] = 2             # bipush
_LEN[0x11] = 3             # sipush
_LEN[0x12] = 2             # ldc
_LEN[0x13] = 3             # ldc_w
_LEN[0x14] = 3             # ldc2_w
for _op in range(0x15, 0x1A):
    _LEN[_op] = 2          # iload..aload
for _op in range(0x1A, 0x36):
    _LEN[_op] = 1
for _op in range(0x36, 0x3B):
    _LEN[_op] = 2          # istore..astore
for _op in range(0x3B, 0x84):
    _LEN[_op] = 1
_LEN[0x84] = 3             # iinc
for _op in range(0x85, 0x99):
    _LEN[_op] = 1
for _op in range(0x99, 0xA9):
    _LEN[_op] = 3          # if*, goto, jsr
_LEN[0xA9] = 2             # ret
for _op in range(0xAC, 0xB2):
    _LEN[_op] = 1          # ireturn..return
for _op in range(0xB2, 0xB9):
    _LEN[_op] = 3          # get/put field/static, invoke virtual/special/static
_LEN[0xB9] = 5             # invokeinterface
_LEN[0xBA] = 5             # invokedynamic
_LEN[0xBB] = 3             # new
_LEN[0xBC] = 2             # newarray
_LEN[0xBD] = 3             # anewarray
_LEN[0xBE] = 1
_LEN[0xBF] = 1
_LEN[0xC0] = 3             # checkcast
_LEN[0xC1] = 3             # instanceof
_LEN[0xC2] = 1
_LEN[0xC3] = 1
_LEN[0xC5] = 4             # multianewarray
_LEN[0xC6] = 3             # ifnull
_LEN[0xC7] = 3             # ifnonnull
_LEN[0xC8] = 5             # goto_w
_LEN[0xC9] = 5             # jsr_w


class ClassParseError(Exception):
    pass


def _s8(b):
    return b - 256 if b > 127 else b


def parse_class(data):
    """Return (cp_consts, methods) where cp_consts is a Counter of
    ('i'|'l', value) from the constant pool and methods maps
    (name, desc) -> Counter of ('i'|'l', value) from the bytecode."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        raise ClassParseError("bad magic")
    pos = 8
    n = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    cp = [None] * n
    i = 1
    while i < n:
        tag = data[pos]
        pos += 1
        if tag == 1:
            ln = struct.unpack_from(">H", data, pos)[0]
            cp[i] = ("utf8", data[pos + 2:pos + 2 + ln].decode("utf-8", "replace"))
            pos += 2 + ln
        elif tag == 3:
            cp[i] = ("i", struct.unpack_from(">i", data, pos)[0])
            pos += 4
        elif tag == 4:
            cp[i] = ("f", None)
            pos += 4
        elif tag == 5:
            cp[i] = ("l", struct.unpack_from(">q", data, pos)[0])
            pos += 8
            i += 1
        elif tag == 6:
            cp[i] = ("d", None)
            pos += 8
            i += 1
        elif tag in (7, 8, 16, 19, 20):
            cp[i] = ("ref", None)
            pos += 2
        elif tag in (9, 10, 11, 12, 17, 18):
            cp[i] = ("ref", None)
            pos += 4
        elif tag == 15:
            cp[i] = ("ref", None)
            pos += 3
        else:
            raise ClassParseError("bad cp tag %d at %d" % (tag, i))
        i += 1

    cp_consts = Counter()
    for e in cp:
        if e and e[0] in ("i", "l"):
            cp_consts[e] += 1

    pos += 6                                    # access, this, super
    ic = struct.unpack_from(">H", data, pos)[0]
    pos += 2 + 2 * ic

    def skip_attrs(p):
        ac = struct.unpack_from(">H", data, p)[0]
        p += 2
        for _ in range(ac):
            ln = struct.unpack_from(">I", data, p + 2)[0]
            p += 6 + ln
        return p

    fc = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    for _ in range(fc):
        pos = skip_attrs(pos + 6)

    mc = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    methods = {}
    for _ in range(mc):
        name = cp[struct.unpack_from(">H", data, pos + 2)[0]][1]
        desc = cp[struct.unpack_from(">H", data, pos + 4)[0]][1]
        pos += 6
        ac = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        consts = Counter()
        for _ in range(ac):
            an = cp[struct.unpack_from(">H", data, pos)[0]][1]
            ln = struct.unpack_from(">I", data, pos + 2)[0]
            body = pos + 6
            if an == "Code":
                clen = struct.unpack_from(">I", data, body + 4)[0]
                _scan_code(data, body + 8, body + 8 + clen, cp, consts)
            pos = body + ln
        methods[(name, desc)] = consts
    return cp_consts, methods


def _scan_code(d, start, end, cp, out):
    p = start
    while p < end:
        op = d[p]
        if op == 0x10:                                      # bipush
            out[("i", _s8(d[p + 1]))] += 1
            p += 2
        elif op == 0x11:                                    # sipush
            out[("i", struct.unpack_from(">h", d, p + 1)[0])] += 1
            p += 3
        elif op in (0x12, 0x13, 0x14):                      # ldc, ldc_w, ldc2_w
            if op == 0x12:
                idx = d[p + 1]
                p += 2
            else:
                idx = struct.unpack_from(">H", d, p + 1)[0]
                p += 3
            e = cp[idx]
            if e and e[0] in ("i", "l"):
                out[e] += 1
        elif op == 0xAA:                                    # tableswitch
            q = start + ((p - start + 4) & ~3)
            lo, hi = struct.unpack_from(">ii", d, q + 4)
            p = q + 12 + 4 * (hi - lo + 1)
        elif op == 0xAB:                                    # lookupswitch
            q = start + ((p - start + 4) & ~3)
            npairs = struct.unpack_from(">i", d, q + 4)[0]
            p = q + 8 + 8 * npairs
        elif op == 0xC4:                                    # wide
            p += 6 if d[p + 1] == 0x84 else 4
        elif op in _LEN:
            p += _LEN[op]
        else:
            raise ClassParseError("unknown opcode 0x%02x" % op)


# ---------------------------------------------------------------- comparison

def fmt_counter(c):
    return sorted(v for (_, v), n in c.items() for _ in range(n))


def diff_counters(oem, mibr):
    added = mibr - oem          # in MIBR, not (enough) in OEM
    removed = oem - mibr
    return fmt_counter(added), fmt_counter(removed)


def load_classes(path):
    out = {}
    with zipfile.ZipFile(path) as z:
        for n in z.namelist():
            if n.endswith(".class"):
                out[n[:-6]] = z.read(n)
    return out


def load_allowlist(path):
    if not path:
        return {}
    with open(path, encoding="utf-8") as f:
        al = json.load(f)
    for cls, ent in al.items():
        if not isinstance(ent, dict):
            raise ValueError("allowlist %s: entry must be an object" % cls)
        for key, val in ent.items():
            if key == "reason":
                continue
            if not isinstance(val, dict) or not str(val.get("reason", "")).strip():
                raise ValueError("allowlist %s / %s: 'reason' is mandatory" % (cls, key))
    return al


def allowed(al, cls, mkey, added, removed):
    ent = al.get(cls)
    if not ent:
        return False
    if "*" in ent:
        return True
    m = ent.get(mkey)
    if not m:
        return False
    if m.get("*"):
        return True
    return sorted(m.get("added", [])) == added and sorted(m.get("removed", [])) == removed


def run_gate(oem_jar, mibr_jar, allowlist=None):
    oem = load_classes(oem_jar)
    mibr = load_classes(mibr_jar)
    al = allowlist or {}
    report = {"oem": oem_jar, "mibr": mibr_jar, "classes_checked": 0,
              "deviations": [], "allowlisted": [], "info": []}
    for cls in sorted(mibr):
        if cls not in oem:
            continue
        report["classes_checked"] += 1
        try:
            ocp, om = parse_class(oem[cls])
            mcp, mm = parse_class(mibr[cls])
        except (ClassParseError, struct.error, IndexError) as e:
            report["deviations"].append({"class": cls, "method": None,
                                         "error": "parse error: %s" % e})
            continue
        a, r = diff_counters(ocp, mcp)
        if a or r:
            report["info"].append({"class": cls, "kind": "constant-pool", "added": a, "removed": r})
        for key in sorted(set(om) | set(mm)):
            mkey = "%s%s" % key
            if key not in mm:
                report["info"].append({"class": cls, "method": mkey, "kind": "method-missing-in-mibr"})
                continue
            if key not in om:
                report["info"].append({"class": cls, "method": mkey, "kind": "method-new-in-mibr"})
                continue
            a, r = diff_counters(om[key], mm[key])
            if not a and not r:
                continue
            item = {"class": cls, "method": mkey, "added": a, "removed": r}
            if allowed(al, cls, mkey, a, r):
                report["allowlisted"].append(item)
            else:
                report["deviations"].append(item)
    report["result"] = "FAIL" if report["deviations"] else "PASS"
    return report


def main(argv=None):
    ap = argparse.ArgumentParser(description="OEM int/long constant gate")
    ap.add_argument("--oem", required=True, help="OEM reference jar (e.g. MU1440-lsd.jar)")
    ap.add_argument("--mibr", required=True, help="MIBR jar to check")
    ap.add_argument("--allowlist", help="allowlist JSON")
    ap.add_argument("--report", help="write JSON report here")
    args = ap.parse_args(argv)
    try:
        al = load_allowlist(args.allowlist)
        rep = run_gate(args.oem, args.mibr, al)
    except (OSError, ValueError, zipfile.BadZipFile) as e:
        print("oem-const-gate: ERROR: %s" % e, file=sys.stderr)
        return 2
    if args.report:
        with open(args.report, "w", encoding="utf-8") as f:
            json.dump(rep, f, indent=2)
    print("oem-const-gate: %d same-name classes checked, %d deviation(s), %d allowlisted, %d info"
          % (rep["classes_checked"], len(rep["deviations"]), len(rep["allowlisted"]), len(rep["info"])))
    for d in rep["deviations"]:
        if d.get("error"):
            print("  DEVIATION %s: %s" % (d["class"], d["error"]))
        else:
            print("  DEVIATION %s.%s  added(MIBR)=%s removed(OEM)=%s"
                  % (d["class"], d["method"], d["added"], d["removed"]))
    print("oem-const-gate: " + rep["result"])
    return 1 if rep["deviations"] else 0


if __name__ == "__main__":
    sys.exit(main())
