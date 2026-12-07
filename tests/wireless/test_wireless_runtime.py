"""Host tests of modules/wireless/runtime/*.ksh (native wireless CarPlay module, skeleton).

All unit commands (mount, pidin, on) are stubs; the scripts are driven through their WCP_* path overrides and a
temporary tree, never against a unit. Run: python -B tests/wireless/test_wireless_runtime.py
"""
import os
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

_ORIG_WRITE_TEXT = Path.write_text


def _lf_write_text(self, data, encoding=None, errors=None, newline=None):
    return _ORIG_WRITE_TEXT(self, data, encoding=encoding, errors=errors, newline="\n")


Path.write_text = _lf_write_text  # fixtures and stubs must stay LF on Windows hosts

HERE = Path(__file__).resolve().parents[2]
RT = HERE / "modules" / "wireless" / "runtime"
BASH = os.environ.get("WCP_TEST_SHELL") or shutil.which("bash")
CTL = RT / "mibr-wireless.ksh"
BTW = RT / "mibr-wireless-btstack.ksh"
OPTS = {"usb": ("on", ("on", "off")), "auto": ("on", ("on", "off")), "keys": ("on", ("on", "off")),
        "padmode": ("cursor", ("cursor", "dpad")), "speed": ("normal", ("veryslow", "slow", "normal", "fast")),
        "internet": ("off", ("on", "off")), "debug": ("off", ("off", "normal", "intense"))}


def px(path):
    """Path as the (msys/cygwin) bash sees it."""
    p = Path(path).as_posix()
    if len(p) > 2 and p[1] == ":":
        p = "/" + p[0].lower() + p[2:]
    return p


def put(path, text, mode=None):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    if mode:
        path.chmod(mode)


def parse(text):
    out = {}
    for line in text.splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            out[k] = v
    return out


@unittest.skipUnless(BASH, "no bash")
class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="mibrwl-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        t = self.tmp
        self.feat = t / "mibr/config/features"
        self.persist = t / "persist/mibr/wireless"
        self.t = t / "t"
        self.sd = t / "sd"
        self.stubs = t / "stubs"
        self.mounts = t / "mounts.log"
        for d in (self.feat, self.persist.parent, self.t, self.sd, self.stubs):
            d.mkdir(parents=True, exist_ok=True)
        # the unit's mount is a stub: it only records; the temp tree is always writable
        put(self.stubs / "mount", "#!/bin/sh\necho \"$*\" >> \"%s\"\nexit 0\n" % px(self.mounts), 0o755)
        put(self.stubs / "pidin", "#!/bin/sh\nexit 0\n", 0o755)
        self.env = dict(os.environ, PATH=px(self.stubs) + os.pathsep + os.environ["PATH"],
                        WCP_ADDON_ROOT=px(t / "addon"), WCP_BIN=px(RT), MIBR_ROOT=px(t / "mibr"),
                        WCP_FEATURES=px(self.feat), WCP_PERSIST=px(self.persist), WCP_PERSIST_MNT=px(t / "persist"),
                        WCP_TMP=px(self.t), WCP_SHELL=BASH, WCP_ON=px(t / "no-on"), WCP_NOMOUNT="0",
                        WCP_KILLWAIT="1")

    def run_ctl(self, *args, env=None, script=CTL):
        e = dict(self.env)
        e.update(env or {})
        return subprocess.run([BASH, px(script), *args], capture_output=True, text=True, env=e, timeout=60)

    def marker(self):
        p = self.feat / "mibr-wireless.enabled"
        return p.read_text().strip() if p.exists() else None

    def sw(self, name="wireless.conf"):
        p = self.feat / name
        return p.read_text() if p.exists() else None

    def policy(self):
        return parse((self.persist / "policy.conf").read_text())

    def status(self):
        return parse((self.t / "mibr-wireless.status").read_text())


class TestSwitchAndPolicy(Base):
    def test_default_is_off_and_nothing_is_written(self):
        r = self.run_ctl("status")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("wireless=off", r.stdout)
        self.assertIn("backend=native capabilities=policy,forget,logs", r.stdout)
        self.assertEqual(list(self.feat.iterdir()), [])
        self.assertFalse(self.persist.exists())

    def test_on_sets_marker_switch_and_policy_and_never_starts_anything(self):
        r = self.run_ctl("on")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.marker(), "1")
        self.assertEqual(self.sw(), "MIBR_WIRELESS/1\nrevision=1\nvalue=on\n")
        pol = self.policy()
        self.assertEqual((pol["wireless_carplay"], pol["usb_carplay"], pol["auto_connect"], pol["console_keys"]), ("1", "1", "1", "1"))
        self.assertEqual((pol["touchpad_mode"], pol["cursor_speed"], pol["wifi_internet"], pol["debug_level"]), ("cursor", "2", "0", "0"))
        self.assertEqual(pol["last_used"], "")
        self.assertTrue((self.persist / "peers").is_dir())
        self.assertFalse((self.t / "mibr-wireless.status").exists(), "on only applies state; start-bg runs at boot")

    def test_off_resets_marker_and_switch_and_keeps_pairing(self):
        self.run_ctl("on")
        put(self.persist / "peers/phone", "secret\n")
        r = self.run_ctl("off")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.marker(), "0")
        self.assertIn("value=off", self.sw())
        self.assertEqual(parse(self.sw())["revision"], "2")
        self.assertTrue((self.persist / "peers/phone").exists(), "off does not forget the phone")
        self.assertEqual(self.status()["state"], "stopped")

    def test_reconcile_follows_the_menu_switch(self):
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1\nrevision=4\nvalue=on\n")
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)
        self.assertEqual(self.marker(), "1")
        self.assertTrue((self.persist / "policy.conf").exists())
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1\nrevision=5\nvalue=off\n")
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)
        self.assertEqual(self.marker(), "0")

    def test_damaged_or_foreign_switch_file_reads_as_off(self):
        for body in ("garbage\n", "MIBR_OTHER/1\nrevision=1\nvalue=on\n", "MIBR_WIRELESS/1\nrevision=x\nvalue=on\n", ""):
            put(self.feat / "wireless.conf", body)
            r = self.run_ctl("reconcile")
            self.assertEqual(r.returncode, 0, (body, r.stdout))
            self.assertIn(self.marker(), (None, "0"), body)

    def test_boot_with_switch_off_changes_nothing_and_starts_nothing(self):
        r = self.run_ctl("boot")
        self.assertEqual(r.returncode, 0)
        self.assertIn(self.marker(), (None, "0"))
        self.assertFalse((self.t / "mibr-wireless.status").exists())
        self.assertFalse(self.persist.exists())

    def test_boot_with_switch_on_applies_and_runs_the_skeleton(self):
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1\nrevision=1\nvalue=on\n")
        self.assertEqual(self.run_ctl("boot").returncode, 0)
        self.assertEqual(self.marker(), "1")
        # the skeleton reports honestly that no runtime exists yet
        for _ in range(50):
            if (self.t / "mibr-wireless.status").exists():
                break
            time.sleep(0.1)
        st = self.status()
        self.assertEqual((st["state"], st["last_error"], st["backend"], st["capabilities"]),
                         ("error", "RUNTIME_NOT_IMPLEMENTED", "native", "policy,forget,logs"))

    def test_start_is_refused_while_disabled(self):
        r = self.run_ctl("start")
        self.assertEqual(r.returncode, 0)
        self.assertIn("WIRELESS=DISABLED", r.stdout)
        self.assertFalse((self.t / "mibr-wireless.status").exists())

    def test_option_defaults_and_set_roundtrip_into_policy(self):
        self.run_ctl("on")
        for name, (default, allowed) in OPTS.items():
            for value in allowed:
                r = self.run_ctl("set", name, value)
                self.assertEqual(r.returncode, 0, (name, value, r.stdout))
                self.assertIn("SET=OK %s=%s" % (name, value), r.stdout)
            self.assertEqual(parse(self.sw("wireless-%s.conf" % name))["value"], allowed[-1])
        self.run_ctl("set", "padmode", "dpad")
        self.run_ctl("set", "speed", "veryslow")
        self.run_ctl("set", "debug", "intense")
        self.run_ctl("set", "usb", "off")
        self.run_ctl("set", "internet", "on")
        self.run_ctl("start")
        pol = self.policy()
        self.assertEqual((pol["touchpad_mode"], pol["cursor_speed"], pol["debug_level"], pol["usb_carplay"], pol["wifi_internet"]),
                         ("dpad", "0", "2", "0", "1"))
        self.run_ctl("set", "speed", "fast")
        self.run_ctl("start")
        self.assertEqual(self.policy()["cursor_speed"], "3")

    def test_set_refuses_unknown_options_and_values_without_writing(self):
        for args in (("nosuch", "on"), ("usb", "maybe"), ("speed", "on"), ("padmode", "on"), ("debug", "loud"), ("usb", ""), ("", "on"), ("usb",)):
            r = self.run_ctl("set", *args)
            self.assertEqual(r.returncode, 2, (args, r.stdout))
            self.assertIn("SET=USAGE", r.stdout)
        self.assertEqual(list(self.feat.iterdir()), [])

    def test_set_writes_the_broker_format_with_incrementing_revision(self):
        self.run_ctl("set", "keys", "off")
        self.assertEqual(self.sw("wireless-keys.conf"), "MIBR_WIRELESS_KEYS/1\nrevision=1\nvalue=off\n")
        self.run_ctl("set", "keys", "on")
        self.assertEqual(self.sw("wireless-keys.conf"), "MIBR_WIRELESS_KEYS/1\nrevision=2\nvalue=on\n")
        self.run_ctl("set", "keys", "on")
        self.assertEqual(parse(self.sw("wireless-keys.conf"))["revision"], "2", "no change, no new revision")

    def test_foreign_values_in_option_files_fall_back_to_defaults(self):
        put(self.feat / "wireless-speed.conf", "MIBR_WIRELESS_SPEED/1\nrevision=1\nvalue=warp\n")
        put(self.feat / "wireless-padmode.conf", "MIBR_WIRELESS_USB/1\nrevision=1\nvalue=dpad\n")
        self.run_ctl("on")
        pol = self.policy()
        self.assertEqual((pol["cursor_speed"], pol["touchpad_mode"]), ("2", "cursor"))

    def test_policy_keeps_the_daemons_last_used_and_drops_hostile_ones(self):
        self.run_ctl("on")
        put(self.persist / "policy.conf", "last_used=bt:AA:BB:cd-34\nusb_carplay=0\n")
        self.run_ctl("start")
        self.assertEqual(self.policy()["last_used"], "bt:AA:BB:cd-34")
        self.assertEqual(self.policy()["usb_carplay"], "1", "options come from the menu files, not from the old policy")
        put(self.persist / "policy.conf", "last_used=a b;rm -rf /\n")
        self.run_ctl("start")
        self.assertEqual(self.policy()["last_used"], "")


class TestForgetAndLogs(Base):
    def setUp(self):
        super().setUp()
        self.run_ctl("on")
        put(self.persist / "peers/peer-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "secret-a\n")
        put(self.persist / "peers/peer-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "secret-b\n")
        put(self.persist / "identity.bin", "secret-id\n")
        pol = (self.persist / "policy.conf").read_text().replace("last_used=", "last_used=bt:AA:BB:CC:DD:EE:FF")
        (self.persist / "policy.conf").write_text(pol)

    def test_forget_all_removes_peers_and_last_used_but_keeps_identity(self):
        keep = self.persist / "keepme.txt"
        put(keep, "x\n")
        r = self.run_ctl("forget")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("FORGET=OK", r.stdout)
        self.assertEqual(list((self.persist / "peers").iterdir()), [])
        self.assertTrue((self.persist / "identity.bin").exists(), "the accessory identity is not a remembered phone")
        self.assertEqual(self.policy()["last_used"], "")
        self.assertEqual(self.policy()["usb_carplay"], "1", "the rest of the policy is untouched")
        self.assertTrue(keep.exists())
        self.assertEqual(self.run_ctl("forget").returncode, 0, "idempotent")

    def test_forget_one_peer_keeps_the_others(self):
        r = self.run_ctl("forget", "peer-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertFalse((self.persist / "peers/peer-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb").exists())
        self.assertTrue((self.persist / "peers/peer-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").exists())
        self.assertEqual(self.policy()["last_used"], "", "the daemon re-picks the most recent remaining phone")
        self.run_ctl("forget", "peer-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
        self.assertEqual(self.policy()["last_used"], "")
        self.assertEqual(list((self.persist / "peers").iterdir()), [])

    def test_forget_refuses_hostile_peer_names(self):
        for bad in ("../identity.bin", "a/b", "..", ".", "a b", "x;y", "peer-xyz", "AB12", "peer-" + "A" * 40):
            r = self.run_ctl("forget", bad)
            self.assertEqual(r.returncode, 2, bad)
        self.assertTrue((self.persist / "identity.bin").exists())
        self.assertTrue((self.persist / "peers/peer-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").exists())

    def test_forget_leaves_foreign_files_in_peers_alone_and_reset_identity_is_explicit(self):
        put(self.persist / "peers/other.txt", "x\n")
        self.run_ctl("forget")
        self.assertTrue((self.persist / "peers/other.txt").exists())
        self.assertTrue((self.persist / "identity.bin").exists())
        put(self.persist / "peers/peer-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "again\n")
        r = self.run_ctl("reset-identity")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("RESET_IDENTITY=OK", r.stdout)
        self.assertFalse((self.persist / "identity.bin").exists())
        self.assertFalse((self.persist / "peers/peer-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").exists())

    def test_persist_dir_is_created_private(self):
        shutil.rmtree(self.persist)
        self.run_ctl("start")
        if os.name == "posix":
            self.assertEqual(self.persist.stat().st_mode & 0o777, 0o700)

    def test_forget_without_any_state_succeeds(self):
        shutil.rmtree(self.persist)
        self.assertEqual(self.run_ctl("forget").returncode, 0)

    def test_disconnect_without_a_session_is_a_clean_failure(self):
        r = self.run_ctl("disconnect")
        self.assertEqual(r.returncode, 1)
        self.assertIn("DISCONNECT=NOT_RUNNING", r.stdout)

    def test_collect_logs_copies_logs_and_policy_but_never_keys(self):
        put(self.t / "mibr-wireless.log", "log line\n")
        self.run_ctl("start")
        r = self.run_ctl("collect-logs", px(self.sd / "esd/logs"), px(self.sd))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        out = self.sd / "esd/logs/mibr-wireless-logs"
        self.assertIn("COLLECT=OK", r.stdout)
        names = sorted(p.name for p in out.iterdir())
        self.assertIn("mibr-wireless.log", names)
        self.assertIn("status.txt", names)
        self.assertIn("policy.conf.txt", names)
        self.assertIn("mibr-wireless.status", names)
        blob = "".join(p.read_text() for p in out.iterdir())
        self.assertNotIn("secret-a", blob)
        self.assertNotIn("secret-b", blob)
        self.assertNotIn("secret-id", blob)
        self.assertNotIn("peers", names)
        self.assertNotIn("identity.bin", names)

    def test_collect_logs_needs_a_destination(self):
        r = self.run_ctl("collect-logs")
        self.assertEqual(r.returncode, 2)
        self.assertIn("COLLECT=USAGE", r.stdout)


class TestStatusFile(Base):
    def test_status_file_has_the_menu_contract(self):
        self.run_ctl("on")
        self.run_ctl("start")
        st = self.status()
        for key in ("state", "phase", "phone", "channel", "receiver_pid", "backend", "capabilities", "last_error"):
            self.assertIn(key, st)
        self.assertEqual(st["backend"], "native")
        # only what is implemented is advertised
        caps = st["capabilities"].split(",")
        self.assertEqual(sorted(caps), ["forget", "logs", "policy"])
        for not_yet in ("disconnect", "keys", "touchpad", "cursor_speed", "hotspot_internet"):
            self.assertNotIn(not_yet, caps)
        self.assertFalse(list(self.t.glob("mibr-wireless.status.tmp.*")), "no temp file is left behind")

    def test_stop_writes_stopped(self):
        self.run_ctl("on")
        self.run_ctl("start")
        self.assertEqual(self.run_ctl("stop").returncode, 0)
        self.assertEqual(self.status()["state"], "stopped")

    def test_usage(self):
        r = self.run_ctl("bogus")
        self.assertEqual(r.returncode, 2)
        self.assertIn("usage:", r.stdout)


class TestBtstackWrapper(Base):
    def setUp(self):
        super().setUp()
        self.real = self.tmp / "real-btstack"
        self.patched = self.tmp / "btstack-wireless"
        self.calls = self.tmp / "calls.log"
        put(self.real, "#!/bin/sh\necho \"stock $*\" >> \"%s\"\necho \"preload=[$LD_PRELOAD]\" >> \"%s\"\n" % (px(self.calls), px(self.calls)), 0o755)
        put(self.patched, "#!/bin/sh\necho \"patched $*\" >> \"%s\"\n" % px(self.calls), 0o755)
        self.wenv = {"WCP_STOCK_BTSTACK": px(self.real), "WCP_BTSTACK_PATCHED": px(self.patched),
                     "WCP_MARKER": px(self.feat / "mibr-wireless.enabled"), "WCP_CTL": px(self.tmp / "no-ctl")}

    def run_wrapper(self, *args):
        r = self.run_ctl(*args, env=self.wenv, script=BTW)
        return r, (self.calls.read_text().splitlines() if self.calls.exists() else [])

    def test_marker_off_or_missing_runs_the_stock_program_with_the_original_arguments(self):
        for value in (None, "0\n", "", "yes\n"):
            if value is not None:
                put(self.feat / "mibr-wireless.enabled", value)
            r, calls = self.run_wrapper("-x", "y z")
            self.assertEqual(calls[0], "stock -x y z", (value, calls))
            self.calls.unlink()

    def test_armed_without_the_patched_copy_still_runs_stock(self):
        put(self.feat / "mibr-wireless.enabled", "1\n")
        self.patched.unlink()
        r, calls = self.run_wrapper("a")
        self.assertEqual(calls[0], "stock a")
        self.assertIn("patched-btstack-missing", (self.t / "mibr-wireless-btstack.log").read_text())

    def test_armed_with_the_patched_copy_runs_it(self):
        put(self.feat / "mibr-wireless.enabled", "1\n")
        r, calls = self.run_wrapper("a", "b")
        self.assertEqual(calls, ["patched a b"])

    def test_a_non_executable_patched_copy_is_not_used(self):
        put(self.feat / "mibr-wireless.enabled", "1\n")
        self.patched.chmod(0o644)
        if os.access(self.patched, os.X_OK):
            self.skipTest("host treats every file as executable")
        r, calls = self.run_wrapper("a")
        self.assertEqual(calls[0], "stock a")


class TestScriptHygiene(unittest.TestCase):
    def test_scripts_use_no_external_printf_or_gnu_only_calls(self):
        for script in (CTL, BTW):
            text = script.read_text(encoding="utf-8").replace("\n", " ")
            for banned in ("printf ", " sed ", " tr ", "sha256sum", "date +", "readlink", "xargs", "mktemp"):
                self.assertNotIn(banned, text, "%s uses %s" % (script.name, banned.strip()))

    def test_scripts_start_with_the_target_shebang(self):
        for script in (CTL, BTW):
            self.assertTrue(script.read_text(encoding="utf-8").startswith("#!/bin/ksh\n"))


if __name__ == "__main__":
    unittest.main()
