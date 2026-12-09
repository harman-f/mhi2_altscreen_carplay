"""Gate: the Google Maps API key must never be part of the repository or the package, and no script may print the key file.

The key lives on the SD card (/fs/sda0/mibr/google_maps_api_key); the Street View installer only checks that the file exists
and is not empty. This test scans every tracked file for Google API key shaped strings and for commands that read the key
file into a log or onto the console."""
import re
import subprocess
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
KEY_SHAPE = re.compile(rb"AIza[0-9A-Za-z_\-]{30,}")
KEYFILE = b"google_maps_api_key"
READERS = re.compile(rb"(cat|print\s+-r\s+--|echo|read|source|\.)\s+[^\n;|&]*google_maps_api_key|<\s*[^\n;|&]*google_maps_api_key|google_maps_api_key[^\n]*\|\s*(tee|cat|awk|sed)")


def tracked():
    out = subprocess.run(["git", "ls-files", "-z"], cwd=REPO, capture_output=True, check=True).stdout
    for name in out.split(b"\0"):
        if name:
            p = REPO / name.decode("utf-8")
            if p.is_file() and p.stat().st_size < 30_000_000:
                yield p


class NoGoogleKey(unittest.TestCase):
    def test_no_key_shaped_string_in_any_tracked_file(self):
        hits = [str(p.relative_to(REPO)) for p in tracked() if KEY_SHAPE.search(p.read_bytes())]
        self.assertEqual(hits, [])

    def test_no_script_reads_the_key_file_content(self):
        hits = []
        for p in tracked():
            if p.suffix not in (".ksh", ".sh", ".py", ".java", ".c"):
                continue
            if "/tests/" in p.as_posix() or p.name.startswith("test_"):
                continue  # test fixtures write a fake key file; the gate is for shipped scripts
            data = p.read_bytes()
            if KEYFILE not in data:
                continue
            for n, line in enumerate(data.split(b"\n"), 1):
                if KEYFILE in line and READERS.search(line) and b"[ -s" not in line and b"[ -f" not in line and b"test -s" not in line:
                    hits.append("%s:%d" % (p.relative_to(REPO), n))
        self.assertEqual(hits, [], "a script appears to read the key file content")


if __name__ == "__main__":
    unittest.main()
