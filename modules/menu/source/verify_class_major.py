#!/usr/bin/env python3
"""Fail unless every class in a target JAR has the expected class-file major."""

import argparse
import struct
import sys
import zipfile


def verify(path: str, expected_major: int, allow=None) -> int:
    """allow: {class file name: set of accepted majors} for patched OEM classes that keep the OEM class major."""
    allow = allow or {}
    checked = 0
    with zipfile.ZipFile(path) as archive:
        for name in archive.namelist():
            if not name.endswith(".class"):
                continue
            data = archive.read(name)
            if len(data) < 8 or data[:4] != b"\xca\xfe\xba\xbe":
                raise ValueError(f"invalid class file: {name}")
            major = struct.unpack_from(">H", data, 6)[0]
            if major != expected_major and major not in allow.get(name, ()):
                raise ValueError(f"{name}: class major {major}, expected {expected_major}")
            checked += 1
    if checked == 0:
        raise ValueError("JAR contains no class files")
    return checked


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("jar")
    parser.add_argument("--major", type=int, default=46)
    parser.add_argument("--allow", action="append", default=[], help="CLASS.class=MAJOR[,MAJOR]")
    args = parser.parse_args()
    try:
        allow = {}
        for item in args.allow:
            name, _, majors = item.partition("=")
            allow[name] = {int(m) for m in majors.split(",")}
        count = verify(args.jar, args.major, allow)
    except (OSError, ValueError, zipfile.BadZipFile) as exc:
        print(f"CLASS_MAJOR_CHECK_FAIL: {exc}", file=sys.stderr)
        return 1
    print(f"CLASS_MAJOR_CHECK_PASS major={args.major} classes={count}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
