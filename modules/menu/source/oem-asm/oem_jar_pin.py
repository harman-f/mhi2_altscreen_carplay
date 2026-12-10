#!/usr/bin/env python3
"""Content pin of an OEM class jar: sha256 over the sorted lines "<class name> <sha256 of the class bytes>".

A jar sha is not reproducible (zip order and timestamps); the per-class content is. Prints the pin; with --expect it fails on a mismatch.
"""
import argparse, hashlib, sys, zipfile


def pin(path):
    lines = []
    with zipfile.ZipFile(path) as z:
        for n in sorted(z.namelist()):
            if n.endswith(".class"):
                lines.append(n + " " + hashlib.sha256(z.read(n)).hexdigest())
    return hashlib.sha256(("\n".join(lines) + "\n").encode()).hexdigest(), len(lines)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("jar")
    ap.add_argument("--expect")
    a = ap.parse_args()
    p, n = pin(a.jar)
    print("OEM_CLASSES_PIN=%s classes=%d" % (p, n))
    if a.expect and a.expect != p:
        print("OEM_CLASSES_PIN_MISMATCH expected %s" % a.expect, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
