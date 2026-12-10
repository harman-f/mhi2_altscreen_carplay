#!/usr/bin/env python3
"""Host test for the CarPlay UpMix installer (modules/audio/runtime/upmix/audio.ksh).

Runs check/install/status/uninstall under mksh against a mock root (MIBR_AUDIO_ROOT) with a synthetic
smartphone_integrator.json and a QNX-poor PATH (only the tools the script is allowed to call; no printf,
sed, tr, find, sort, date, tee, sha256sum). HOST-ONLY TEST / MOCK: not vehicle evidence.
Set MIBR_TEST_KSH to a pdksh/mksh binary when it is not on PATH; without one the emulated cases are skipped.
Run: python3 tests/audio-upmix/test_audio_ksh.py
"""
import hashlib
import json
import os
import shutil
import subprocess
import sys
sys.dont_write_bytecode = True
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "tools"))
from check_mu1440_target_shell import scan  # noqa: E402

UPMIX = REPO / "modules/audio/runtime/upmix"
KSH = shutil.which(os.environ.get("MIBR_TEST_KSH") or "mksh")
HOOK = "/mnt/app/eso/hooks/libmhi2_audio_hook.so"
CP = "/mnt/app/eso/lib/libmibr_carplay111.so"
# External commands the script may call (unit-side availability is documented in the compatibility contract).
TOOLS = ("cat", "cp", "mv", "rm", "rmdir", "chmod", "mkdir", "grep", "sync", "uname", "awk")
FORBIDDEN = ("printf", "sed", "tr", "find", "sort", "cut", "date", "tee", "sha256sum", "basename", "dirname")


def si_json(envs):
    return ('{\n  "children": {\n    "gal": {\n      "envs": ["A=1"]\n    },\n    "carplay": {\n'
            '      "path": "/x/dio_manager",\n      "envs": [%s],\n      "restart": true\n    }\n  }\n}\n' % envs)


def sha(b):
    return hashlib.sha256(b).hexdigest()


class StaticGate(unittest.TestCase):
    def test_target_shell_gate(self):
        self.assertEqual(scan(UPMIX / "audio.ksh"), [])


@unittest.skipUnless(KSH, "no mksh/pdksh (set MIBR_TEST_KSH)")
class Installer(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="audio-upmix-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.root = self.tmp / "root"
        self.bin = self.tmp / "qnx-bin"
        self.bin.mkdir()
        for t in TOOLS:
            src = shutil.which(t, path="/usr/bin:/bin") or shutil.which(t)
            self.assertTrue(src, "host lacks " + t)
            (self.bin / t).symlink_to(src)
        for t in FORBIDDEN:
            self.assertFalse((self.bin / t).exists())
        for t in ("mount", "pidin"):          # mocks: the real ones are QNX-only; keep rc 0, no output
            (self.bin / t).write_text("#!%s\nexit 0\n" % KSH)
            (self.bin / t).chmod(0o755)
        (self.bin / "sh").symlink_to(KSH)
        self.kit = self.root / "fs/sda0/mibr-audio-upmix"
        (self.kit / "bin").mkdir(parents=True)
        (self.kit / "lib").mkdir()
        shutil.copytree(UPMIX / "awk", self.kit / "awk")
        shutil.copy(UPMIX / "audio.ksh", self.kit / "audio.ksh")
        helper = self.kit / "bin/sha256sum"
        helper.write_text("#!%s\nimport hashlib, sys\nprint(hashlib.sha256(open(sys.argv[1], 'rb').read())"
                          ".hexdigest() + '  ' + sys.argv[1])\n" % sys.executable)
        helper.chmod(0o755)
        hook = b"synthetic hook, not a real shared object\n"
        (self.kit / "lib/libmhi2_audio_hook.so").write_bytes(hook)
        (self.kit / "lib/libmhi2_audio_hook.so.sha256").write_text(sha(hook) + "  libmhi2_audio_hook.so\n")
        air = b"synthetic airplay stand-in\n"
        self.write("mnt/app/eso/lib/libairplay.so", air)
        (self.kit / "config").write_text("EXP_AIRPLAY=%s\n" % sha(air))
        awk = self.root / "mnt/app/armle/usr/bin/awk"
        awk.parent.mkdir(parents=True)
        awk.symlink_to(shutil.which("awk"))
        self.si = self.root / "mnt/system/etc/eso/production/smartphone_integrator.json"
        self.hook_file = self.root / "mnt/app/eso/hooks/libmhi2_audio_hook.so"

    def write(self, rel, data):
        p = self.root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data)

    def set_si(self, envs):
        self.write("mnt/system/etc/eso/production/smartphone_integrator.json", si_json(envs).encode())
        return self.si.read_bytes()

    def run_mode(self, *args):
        env = {"PATH": str(self.bin), "HOME": str(self.tmp), "MIBR_AUDIO_ROOT": str(self.root)}
        return subprocess.run([KSH, str(self.kit / "audio.ksh")] + list(args), env=env,
                              capture_output=True, text=True, timeout=60)

    def envs(self):
        return json.loads(self.si.read_text())["children"]["carplay"]["envs"]

    def cycle(self, envs, want_after_install):
        orig = self.set_si(envs)
        r = self.run_mode("check")
        self.assertIn("CHECK_DONE precheck_rc=0", r.stdout, r.stdout + r.stderr)
        self.assertEqual(self.si.read_bytes(), orig)          # check never writes the JSON
        r = self.run_mode("install")
        self.assertIn("INSTALL_OK", r.stdout, r.stdout + r.stderr)
        self.assertEqual(self.envs(), want_after_install)     # still valid JSON
        self.assertTrue(self.hook_file.is_file())
        r = self.run_mode("status")
        self.assertIn("JSON: hook present", r.stdout)
        self.assertIn("hook file: " + sha(self.hook_file.read_bytes()), r.stdout)
        r = self.run_mode("uninstall")
        self.assertIn("UNINSTALL_OK", r.stdout, r.stdout + r.stderr)
        self.assertEqual(self.si.read_bytes(), orig)          # byte-exact restore
        self.assertFalse(self.hook_file.exists())
        r = self.run_mode("status")
        self.assertIn("JSON: hook NOT present", r.stdout)
        self.assertIn("hook file: missing", r.stdout)
        return orig

    def test_cycle_empty_envs(self):
        self.cycle("", ["LD_PRELOAD=" + HOOK])

    def test_cycle_existing_preload(self):
        self.cycle('"X=2", "LD_PRELOAD=%s"' % CP, ["X=2", "LD_PRELOAD=%s:%s" % (CP, HOOK)])

    def test_cycle_no_preload(self):
        self.cycle('"X=2"', ["LD_PRELOAD=" + HOOK, "X=2"])

    def test_uninstall_surgical_when_json_changed_after_install(self):
        self.set_si("")
        self.assertIn("INSTALL_OK", self.run_mode("install").stdout)
        edited = self.si.read_text().replace('"restart": true', '"restart": false')
        self.si.write_text(edited)
        r = self.run_mode("uninstall")
        self.assertIn("UNINSTALL_OK", r.stdout, r.stdout + r.stderr)
        self.assertIn("removing only the hook entry", r.stdout)
        self.assertEqual(self.envs(), [])
        self.assertIn('"restart": false', self.si.read_text())

    def test_airplay_hash_mismatch_aborts_without_change(self):
        orig = self.set_si("")
        self.write("mnt/app/eso/lib/libairplay.so", b"other\n")
        r = self.run_mode("install")
        self.assertNotIn("INSTALL_OK", r.stdout)
        self.assertEqual(r.returncode, 2)
        self.assertEqual(self.si.read_bytes(), orig)
        self.assertFalse(self.hook_file.exists())


if __name__ == "__main__":
    sys.exit(unittest.main(verbosity=2))
