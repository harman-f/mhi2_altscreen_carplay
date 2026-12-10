#!/usr/bin/env python3
"""Host tests of the UpMix performance patches (modules/audio/source/upmix/upmix_perf_patch.py).

Builds the pinned LuKa sources twice with tests/audio-upmix/upmix_perf_harness.c: unpatched (reference) and patched
(through prepare_upmix.py), then checks
  (a) OFF: output == input stereo delayed by the 1024-frame latency (bit-exact, 6ch layout L R 0 0 0 0) and
      scene_engine_push is never called;
  (b) normal -> off -> normal mid-stream: no non-finite engine state, no step larger than the input's own, bypass
      window exact, engine runs again after the wake;
  (c) normal / intense output bit-identical to the unpatched build on the host (scalar lane path);
  plus the patch anchors and the ARM-only guards.
Needs gcc, git and network for the pinned fetch (skipped when the fetch is impossible). Run: python3 -B -I tests/audio-upmix/test_upmix_perf.py
"""
import array
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOD = ROOT / "modules/audio/source/upmix"
HARNESS = ROOT / "tests/audio-upmix/upmix_perf_harness.c"
SRCS = ["stereo_upmix", "soundcheck", "scene_engine_math", "scene_clusters", "scene_engine", "scene_mask", "scene_mask_worker"]
WORK = Path(tempfile.mkdtemp(prefix="upmix-perf-"))


def build(tree, exe):
    cmd = ["gcc", "-std=gnu99", "-O2", "-ffp-contract=off", "-Wno-unused-function", "-I%s/tests/mocks" % tree, "-I%s/hook" % tree,
           "-I%s/hook/audio" % tree, "-I%s/hook/framework" % tree, "-Wl,--wrap=scene_engine_push", str(HARNESS)]
    cmd += ["%s/hook/audio/%s.c" % (tree, n) for n in SRCS] + ["-lpthread", "-lm", "-o", str(exe)]
    subprocess.run(cmd, check=True, capture_output=True)


def setUpModule():
    global REF, NEW, SKIP
    SKIP = None
    if not shutil.which("gcc") or not shutil.which("git"):
        SKIP = "gcc/git missing"
        return
    up = WORK / "up"
    p = subprocess.run(["bash", str(ROOT / "tools/fetch_audio_upmix_upstream.sh"), str(up)], capture_output=True)
    if p.returncode:
        SKIP = "pinned upstream not fetchable"
        return
    gen = WORK / "gen"
    subprocess.run([sys.executable, "-B", "-I", str(MOD / "prepare_upmix.py"), str(up), str(gen)], check=True, capture_output=True)
    REF, NEW = WORK / "h_ref", WORK / "h_new"
    build(up, REF)
    build(gen / "upstream", NEW)


def tearDownModule():
    shutil.rmtree(WORK, ignore_errors=True)


def run(exe, *args):
    return subprocess.run([str(exe)] + [str(a) for a in args], check=True, capture_output=True, text=True).stdout


def pcm(path):
    a = array.array("h")
    a.frombytes(Path(path).read_bytes())
    return a


class Perf(unittest.TestCase):
    def setUp(self):
        if SKIP:
            self.skipTest(SKIP)

    def test_off_is_exact_stereo_and_engine_not_called(self):
        # the unpatched reference at level OFF (engine running) is the exact definition of the layout and the delay
        ref, new = WORK / "off_ref.raw", WORK / "off_new.raw"
        self.assertIn("pushes=0", run(NEW, "dump", 0, 10, new))
        self.assertNotIn("pushes=0", run(REF, "dump", 0, 10, ref))
        a, b = pcm(ref), pcm(new)
        self.assertEqual(len(a), len(b))
        self.assertEqual(max(abs(x - y) for x, y in zip(a, b)), 0)          # <= 1 LSB demanded, bit-exact delivered
        # and against the input itself: the first 1024 frames are the primed silence, then L R delayed by 1024
        for i in range(1024, 48000):
            self.assertEqual(list(b[6 * i + 2:6 * i + 6]), [0, 0, 0, 0])

    def test_switch_normal_off_normal(self):
        out = run(NEW, "switch")
        v = {k: int(x) for k, x in re.findall(r"(\w+)=(-?\d+)", out)}
        self.assertEqual(v["nonfinite_fifo"], 0)
        self.assertEqual(v["bypass_exact"], 1)
        self.assertEqual(v["pushes_during_bypass"], 0)                       # engine not called in the OFF window
        self.assertGreater(v["pushes_normal"], 0)
        self.assertGreater(v["pushes_wake"], 0)                              # engine is back after the wake
        self.assertLessEqual(v["maxjump"], v["input_maxjump"])               # no click above the signal's own steps
        ref = {k: int(x) for k, x in re.findall(r"(\w+)=(-?\d+)", run(REF, "switch"))}
        self.assertGreater(ref["pushes_during_bypass"], 0)                   # the unpatched pin computes all the time
        self.assertEqual(ref["maxjump"], v["maxjump"])

    def test_normal_and_intense_unchanged_on_host(self):
        for level in (1, 2):
            ref, new = WORK / ("r%d.raw" % level), WORK / ("n%d.raw" % level)
            run(REF, "dump", level, 10, ref)
            run(NEW, "dump", level, 10, new)
            a, b = pcm(ref), pcm(new)
            self.assertEqual(len(a), 480000 * 6)
            self.assertEqual(max(abs(x - y) for x, y in zip(a, b)), 0)

    def test_patch_anchors_and_arm_guards(self):
        sys.path.insert(0, str(MOD))
        import upmix_perf_patch as pp
        src = (WORK / "gen/upstream/hook/audio/scene_simd.h").read_text()
        self.assertIn("vrecpeq_f32", src)
        self.assertIn("SCENE_SIMD_EXACT_DIV", src)
        st = (WORK / "gen/upstream/hook/audio/stereo_upmix.c").read_text()
        self.assertIn("#if defined(__arm__)", st)
        self.assertIn("luka-dev/mib2q-carplay-rgi", st)
        with self.assertRaises(ValueError):
            pp.patch_stereo("int x;")
        self.assertIn("-fno-math-errno", (ROOT / "tools/build_audio_upmix.sh").read_text())


if __name__ == "__main__":
    sys.exit(unittest.main(verbosity=2))
