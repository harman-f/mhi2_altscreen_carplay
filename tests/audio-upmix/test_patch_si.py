#!/usr/bin/env python3
"""Host test for the JSON patch helpers of the CarPlay UpMix installer (patch_si.awk, compare.awk).

Uses only synthetic minimal JSON in the one-line-envs layout the installer supports; no vendor file is read.
Needs a POSIX awk on PATH. Run: python3 tests/audio-upmix/test_patch_si.py
"""
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

AWK_DIR = Path(__file__).resolve().parents[2] / "modules/audio/runtime/upmix/awk"
HOOK = "/mnt/app/eso/hooks/libmhi2_audio_hook.so"
CP = "/mnt/app/eso/lib/libmibr_carplay111.so"


def doc(envs):
    return ('{\n  "children": {\n    "gal": {\n      "envs": ["A=1"]\n    },\n    "carplay": {\n'
            '      "path": "/x/dio_manager",\n      "envs": [%s],\n      "restart": true\n    }\n  }\n}\n' % envs)


def awk(args, data):
    with tempfile.TemporaryDirectory() as d:
        f = Path(d) / "si.json"
        f.write_bytes(data.encode())
        p = subprocess.run(["awk"] + args + [str(f)], capture_output=True)
        return p.returncode, p.stdout.decode()


def patch(mode, data, order="last"):
    return awk(["-v", "hook=" + HOOK, "-v", "mode=" + mode, "-v", "order=" + order, "-f", str(AWK_DIR / "patch_si.awk")], data)


def compare(old, new):
    with tempfile.TemporaryDirectory() as d:
        a, b = Path(d) / "a", Path(d) / "b"
        a.write_bytes(old.encode())
        b.write_bytes(new.encode())
        p = subprocess.run(["awk", "-f", str(AWK_DIR / "compare.awk"), str(a), str(b)], capture_output=True)
        return p.returncode


@unittest.skipUnless(shutil.which("awk"), "awk not available")
class PatchSi(unittest.TestCase):
    def test_add_to_existing_preload_colon_merge_and_roundtrip(self):
        base = doc('"X=2", "LD_PRELOAD=%s", "Y=3"' % CP)
        rc, new = patch("add", base)
        self.assertEqual(rc, 0)
        self.assertIn('"LD_PRELOAD=%s:%s"' % (CP, HOOK), new)
        self.assertEqual(compare(base, new), 0)
        rc, back = patch("remove", new)
        self.assertEqual(rc, 0)
        self.assertEqual(back, base)

    def test_add_without_preload_creates_entry_and_removes_it(self):
        base = doc('"X=2"')
        rc, new = patch("add", base)
        self.assertEqual(rc, 0)
        self.assertIn('"LD_PRELOAD=%s", ' % HOOK, new)
        self.assertEqual(compare(base, new), 0)
        rc, back = patch("remove", new)
        self.assertEqual(rc, 0)
        self.assertEqual(back, base)

    def test_order_first(self):
        rc, new = patch("add", doc('"LD_PRELOAD=%s"' % CP), "first")
        self.assertEqual(rc, 0)
        self.assertIn("LD_PRELOAD=%s:%s" % (HOOK, CP), new)

    def test_idempotent_add_and_remove_noop(self):
        base = doc('"LD_PRELOAD=%s"' % CP)
        rc, new = patch("add", base)
        rc2, _ = patch("add", new)
        self.assertEqual(rc2, 4)
        rc3, _ = patch("remove", base)
        self.assertEqual(rc3, 4)

    def test_only_entry_removed_when_it_is_the_whole_value(self):
        base = doc('"X=2", "LD_PRELOAD=%s"' % HOOK)
        rc, back = patch("remove", base)
        self.assertEqual(rc, 0)
        self.assertNotIn(HOOK, back)
        self.assertEqual(compare(base, back), 0)

    def carplay_envs(self, text):
        return json.loads(text)["children"]["carplay"]["envs"]

    def test_empty_envs_array_gives_valid_json(self):
        base = doc("")
        rc, new = patch("add", base)
        self.assertEqual(rc, 0)
        self.assertIn('"envs": ["LD_PRELOAD=%s"]' % HOOK, new)
        self.assertEqual(self.carplay_envs(new), ["LD_PRELOAD=" + HOOK])
        self.assertEqual(compare(base, new), 0)
        rc, back = patch("remove", new)
        self.assertEqual(rc, 0)
        self.assertEqual(back, base)
        self.assertEqual(self.carplay_envs(back), [])

    def test_empty_envs_array_with_inner_space_gives_valid_json(self):
        rc, new = patch("add", doc(" "))
        self.assertEqual(rc, 0)
        self.assertEqual(self.carplay_envs(new), ["LD_PRELOAD=" + HOOK])

    def test_single_existing_preload_json_valid_both_orders(self):
        base = doc('"LD_PRELOAD=%s"' % CP)
        for order, want in (("last", "%s:%s" % (CP, HOOK)), ("first", "%s:%s" % (HOOK, CP))):
            rc, new = patch("add", base, order)
            self.assertEqual(rc, 0)
            self.assertEqual(self.carplay_envs(new), ["LD_PRELOAD=" + want])
            self.assertEqual(compare(base, new), 0)
            rc, back = patch("remove", new)
            self.assertEqual(rc, 0)
            self.assertEqual(back, base)

    def test_multi_element_json_valid_and_roundtrip(self):
        for envs in ('"X=2", "Y=3"', '"X=2", "LD_PRELOAD=%s", "Y=3"' % CP):
            base = doc(envs)
            rc, new = patch("add", base)
            self.assertEqual(rc, 0)
            got = self.carplay_envs(new)
            self.assertEqual(len(got), len(self.carplay_envs(base)) + (0 if "LD_PRELOAD" in envs else 1))
            self.assertTrue(any(HOOK in e for e in got))
            self.assertEqual(compare(base, new), 0)
            rc, back = patch("remove", new)
            self.assertEqual(rc, 0)
            self.assertEqual(back, base)
            self.assertEqual(self.carplay_envs(back), self.carplay_envs(base))

    def test_uninstall_removes_sole_hook_element_to_empty_array(self):
        base = doc('"LD_PRELOAD=%s"' % HOOK)
        rc, back = patch("remove", base)
        self.assertEqual(rc, 0)
        self.assertIn('"envs": []', back)
        self.assertEqual(self.carplay_envs(back), [])
        self.assertEqual(compare(base, back), 0)

    def test_uninstall_removes_first_and_last_element_cleanly(self):
        for envs, want in (('"LD_PRELOAD=%s", "X=2"' % HOOK, ["X=2"]),
                           ('"X=2", "LD_PRELOAD=%s"' % HOOK, ["X=2"])):
            rc, back = patch("remove", doc(envs))
            self.assertEqual(rc, 0)
            self.assertEqual(self.carplay_envs(back), want)

    def test_unknown_layouts_fail_closed(self):
        rc, _ = patch("add", '{"children": {"gal": {"envs": []}}}\n')
        self.assertEqual(rc, 3)                       # no carplay envs
        multi = doc('"X=1"').replace('"envs": ["X=1"]', '"envs": [\n "X=1"\n ]')
        rc, _ = patch("add", multi)
        self.assertEqual(rc, 5)                       # multi-line envs: not supported

    def test_compare_rejects_more_than_one_changed_line_and_bracket_damage(self):
        base = doc('"X=2"')
        two = base.replace('"A=1"', '"A=2"').replace('"X=2"', '"X=3"')
        self.assertEqual(compare(base, two), 1)
        broken = base.replace('"X=2"]', '"X=2"')
        self.assertEqual(compare(base, broken), 1)


if __name__ == "__main__":
    sys.exit(unittest.main(verbosity=2))
