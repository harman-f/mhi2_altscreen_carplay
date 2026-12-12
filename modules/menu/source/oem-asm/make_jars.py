#!/usr/bin/env python3
"""Re-derive MIBR-Most20FPS.jar and MIBR-NavIgnore.jar against the exact OEM classes (the old jars carry byte-swapped integer constants).

  Most20FPS : the OEM class ChangeDataRateSequence with the one real change (data rate 10 -> 20), made by OemAsmPatch.java (set "most20").
  NavIgnore : the vehicle-tested classes with every byte-swapped CONSTANT_Integer repaired in place (oem_id_repair.py); the real
              patch (code removals in 7 methods) is left untouched and listed in navignore-allowlist.json for the constant gate.
Entry order, manifest and timestamps are fixed, so the output is reproducible.
usage: make_jars.py OEM_JAR OLD_NAVIGNORE_JAR OLD_MOST20_JAR M20_CLASS_DIR OUT_DIR
"""
import hashlib, os, sys, zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import oem_id_repair as r

M20 = "de/vw/mib/asl/internal/mostkombi/streamsink/usecases/ChangeDataRateSequence.class"
DATE = (2026, 12, 10, 0, 0, 0)


def write(path, entries):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in entries:
            zi = zipfile.ZipInfo(name, DATE)
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            z.writestr(zi, data)


def main():
    oem, nav_old, m20_old, m20_dir, out = sys.argv[1:6]
    os.makedirs(out, exist_ok=True)
    zo = zipfile.ZipFile(oem)
    # Most20FPS
    zm = zipfile.ZipFile(m20_old)
    entries = []
    for n in zm.namelist():
        entries.append((n, open(os.path.join(m20_dir, M20), "rb").read() if n == M20 else zm.read(n)))
    p = os.path.join(out, "MIBR-Most20FPS.jar"); write(p, entries)
    print("Most20FPS", hashlib.sha256(open(p, "rb").read()).hexdigest())
    # NavIgnore
    zn = zipfile.ZipFile(nav_old)
    entries = []
    for n in zn.namelist():
        b = zn.read(n)
        if n.endswith(".class"):
            b, log = r.repair(b, zo.read(n))
            print("  ", n, "swapped", sum(1 for a, c in log if c is not None), "not-in-OEM", [a for a, c in log if c is None])
        entries.append((n, b))
    p = os.path.join(out, "MIBR-NavIgnore.jar"); write(p, entries)
    print("NavIgnore", hashlib.sha256(open(p, "rb").read()).hexdigest())


if __name__ == "__main__":
    main()
