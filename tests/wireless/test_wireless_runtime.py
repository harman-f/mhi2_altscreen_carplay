"""Host tests of modules/wireless/runtime/*.ksh (native wireless CarPlay module, skeleton).

All unit commands (mount, pidin, on) are stubs; the scripts are driven through their WCP_* path overrides and a
temporary tree, never against a unit. Run: python -B tests/wireless/test_wireless_runtime.py
"""
import hashlib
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

NL = chr(10)
HERE = Path(__file__).resolve().parents[2]
RT = HERE / "modules" / "wireless" / "runtime"
BASH = os.environ.get("WCP_TEST_SHELL") or shutil.which("bash")
CTL = RT / "mibr-wireless.ksh"
BTW = RT / "mibr-wireless-btstack.ksh"
SHA = shutil.which("sha256sum")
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
                        WCP_KILLWAIT="1", WCP_SHA256=px(SHA) if SHA else "",
                        WCP_STOCK_BTSTACK=px(t / "stock-btstack"),
                        WCP_DAEMON=px(t / "addon/bin/wireless-daemon"), WCP_DIOCTL=px(t / "addon/bin/wireless-dio-ctl"),
                        WCP_DIO_STOP_WAIT="3", WCP_AUTOCONF=px(t / "addon/bin/wireless-autoconf"), WCP_BDADDR_FILE=px(t / "bdaddr"),
                        WCP_AP_PAUSE="0", WCP_AP_TRIES="3")
        self.addon = t / "addon"
        self.addCleanup(lambda: self.run_ctl("stop"))

    def run_ctl(self, *args, env=None, script=CTL):
        e = dict(self.env)
        e.update(env or {})
        return subprocess.run([BASH, px(script), *args], capture_output=True, text=True, env=e, timeout=60)

    def make_payload(self, stock=b"stock-btstack-bytes"):
        """A valid payload below the addon root: stub control program, daemon, helper scripts, hook, patched btstack,
        hash files, manifest."""
        a = self.addon
        put(self.tmp / "stock-btstack", "#!/bin/sh" + NL + "echo stock" + NL, 0o755)
        (self.tmp / "stock-btstack").write_bytes(stock)
        os.chmod(self.tmp / "stock-btstack", 0o755)
        tmp, pidf = px(self.tmp), px(self.t / "mibr-wireless-dio.pid")
        ctl = ["#!/bin/sh", 'echo "$*" >> %s/dio.calls' % tmp, "echo dioctl >> %s/order.log" % tmp,
               "rc=0; [ -f %s/dio.rc ] && rc=$(cat %s/dio.rc)" % (tmp, tmp), 'case "$1" in',
               'start) [ "$rc" = 0 ] || exit "$rc"; if [ -s %s ] && kill -0 $(cat %s) 2>/dev/null; then exit 0; fi;' % (pidf, pidf),
               "  sleep 60 </dev/null >/dev/null 2>&1 & echo $! > %s; exit 0 ;;" % pidf,
               "stop) [ -s %s ] && kill $(cat %s) 2>/dev/null; rm -f %s; exit 0 ;;" % (pidf, pidf, pidf),
               "status) [ -s %s ] && kill -0 $(cat %s) 2>/dev/null && exit 0; exit 3 ;;" % (pidf, pidf), "esac", "exit 2", ""]
        put(a / "bin/wireless-dio-ctl", NL.join(ctl), 0o755)
        put(a / "bin/wireless-daemon", "#!/bin/sh" + NL + "exit 0" + NL, 0o755)
        for n in ("wireless_runtime", "wireless_dio_supervisor", "dio_owner_exec", "mdns_probe"):
            put(a / "bin" / n, "#!/bin/sh" + NL + "exit 0" + NL, 0o755)
        put(a / "bin/wireless-dio-start.sh", "#!/bin/sh" + NL + "exit 0" + NL, 0o755)
        (a / "lib").mkdir(parents=True, exist_ok=True)
        (a / "lib/libcarplay_hook.so").write_bytes(b"hook")
        put(a / "btstack/btstack.patched", "#!/bin/sh" + NL + "echo patched" + NL, 0o755)
        h = lambda p: hashlib.sha256(p.read_bytes()).hexdigest()
        put(a / "btstack/btstack.stock.sha256", h(self.tmp / "stock-btstack") + "  btstack" + NL)
        put(a / "btstack/btstack.patched.sha256", h(a / "btstack/btstack.patched") + "  btstack.patched" + NL)
        self.autoconf_stub()
        self.write_manifest()

    def write_manifest(self, skip=()):
        a = self.addon
        lines = []
        for p in sorted(a.rglob("*")):
            rel = p.relative_to(a).as_posix()
            if p.is_file() and rel != "MANIFEST.sha256" and rel not in skip:
                lines.append("%s  %s" % (hashlib.sha256(p.read_bytes()).hexdigest(), rel))
        put(a / "MANIFEST.sha256", "\n".join(lines) + "\n")

    def autoconf_stub(self):
        """Stand-in of the payload helper: records its call, answers with the exit code in autoconf.rc
        ("N" always, "N:K" for the first K calls), writes a sourceable env file (mode 0600) on success."""
        tmp = px(self.tmp)
        lines = ["#!/bin/sh",
                 'echo "$LD_LIBRARY_PATH|$*" >> %s/autoconf.calls' % tmp,
                 'echo autoconf >> %s/order.log' % tmp,
                 'n=$(cat %s/autoconf.n 2>/dev/null || echo 0); n=$((n+1)); echo $n > %s/autoconf.n' % (tmp, tmp),
                 'spec=0; [ -f %s/autoconf.rc ] && spec=$(cat %s/autoconf.rc)' % (tmp, tmp),
                 'code=${spec%:*}; case "$spec" in *:*) [ "$n" -le "${spec#*:}" ] || code=0 ;; esac',
                 '[ "$code" = 0 ] || exit "$code"',
                 'test "$1" = --output || exit 2',
                 "umask 077",
                 "ch=11; [ -f %s/autoconf.badch ] && ch=99" % tmp,
                 "{ echo \"CP_SSID='Car WLAN'\"; echo CP_PASSPHRASE=auto-pass-9; echo CP_CHANNEL=$ch",
                 "  echo CP_IP_ADDRESS=10.173.189.1; echo CP_BT_MAC=11:22:33:44:55:66; echo CP_MODEL=FromHelper; } > \"$2\"",
                 'echo "auto-pass-9 must not be logged" >&2',
                 "exit 0", ""]
        put(self.addon / "bin/wireless-autoconf", NL.join(lines), 0o755)
        self.write_manifest()

    def dio_calls(self):
        f = self.tmp / "dio.calls"
        return f.read_text().splitlines() if f.exists() else []

    def calls(self):
        f = self.tmp / "autoconf.calls"
        return f.read_text().splitlines() if f.exists() else []

    def marker(self):
        p = self.feat / "mibr-wireless.enabled"
        return p.read_text().strip() if p.exists() else None

    def sw(self, name="wireless.conf"):
        p = self.feat / name
        return p.read_text() if p.exists() else None

    def policy(self):
        return parse((self.persist / "policy.conf").read_text())

    def arm_switch(self):
        """Marker and policy on without starting anything (menu switch plus reconcile)."""
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)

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

    def test_on_sets_marker_switch_and_policy(self):
        r = self.run_ctl("on")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.marker(), "1")
        self.assertEqual(self.sw(), "MIBR_WIRELESS/1\nrevision=1\nvalue=on\n")
        pol = self.policy()
        self.assertEqual((pol["wireless_carplay"], pol["usb_carplay"], pol["auto_connect"], pol["console_keys"]), ("1", "1", "1", "1"))
        self.assertEqual((pol["touchpad_mode"], pol["cursor_speed"], pol["wifi_internet"], pol["debug_level"]), ("cursor", "2", "0", "0"))
        self.assertEqual(pol["last_used"], "")
        self.assertTrue((self.persist / "peers").is_dir())

    def test_off_resets_marker_and_switch_and_keeps_pairing(self):
        self.arm_switch()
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

    def test_boot_with_switch_on_but_no_payload_stays_stock_and_says_why(self):
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1\nrevision=1\nvalue=on\n")
        self.assertEqual(self.run_ctl("boot").returncode, 0)
        self.assertEqual(self.marker(), "1")
        for _ in range(50):
            if (self.t / "mibr-wireless.status").exists():
                break
            time.sleep(0.1)
        st = self.status()
        self.assertEqual((st["state"], st["last_error"], st["backend"], st["capabilities"]),
                         ("error", "PAYLOAD_MISSING", "native", "policy,forget,logs"))

    def test_start_is_refused_while_disabled(self):
        r = self.run_ctl("start")
        self.assertEqual(r.returncode, 0)
        self.assertIn("WIRELESS=DISABLED", r.stdout)
        self.assertFalse((self.t / "mibr-wireless.status").exists())

    def test_option_defaults_and_set_roundtrip_into_policy(self):
        self.arm_switch()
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
        self.arm_switch()
        pol = self.policy()
        self.assertEqual((pol["cursor_speed"], pol["touchpad_mode"]), ("2", "cursor"))

    def test_policy_keeps_the_daemons_last_used_and_drops_hostile_ones(self):
        self.arm_switch()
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
        self.arm_switch()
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
        self.arm_switch()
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
        self.arm_switch()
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
        self.arm_switch()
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
        self.patched = self.addon / "btstack/btstack.patched"
        self.calls = self.tmp / "calls.log"
        self.make_payload()
        self.real = self.tmp / "stock-btstack"
        put(self.real, "#!/bin/sh\necho \"stock $*\" >> \"%s\"\necho \"preload=[$LD_PRELOAD]\" >> \"%s\"\n" % (px(self.calls), px(self.calls)), 0o755)
        put(self.patched, "#!/bin/sh\necho \"patched $*\" >> \"%s\"\n" % px(self.calls), 0o755)
        self.rehash()
        self.wenv = {"WCP_STOCK_BTSTACK": px(self.real), "WCP_BTSTACK_PATCHED": px(self.patched),
                     "WCP_MARKER": px(self.feat / "mibr-wireless.enabled"), "WCP_CTL": px(self.tmp / "no-ctl"),
                     "WCP_BTDIR": px(self.addon / "btstack")}

    def rehash(self):
        h = lambda p: hashlib.sha256(p.read_bytes()).hexdigest()
        put(self.addon / "btstack/btstack.stock.sha256", h(self.real) + "\n")
        put(self.addon / "btstack/btstack.patched.sha256", h(self.patched) + "\n")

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

    def test_hash_mismatch_of_stock_or_patched_runs_stock(self):
        put(self.feat / "mibr-wireless.enabled", "1\n")
        # the unit's btstack is another build than the one the patch was made from
        self.real.write_text("#!/bin/sh\necho \"stock $*\" >> \"%s\"\n# other build\n" % px(self.calls))
        r, calls = self.run_wrapper("a")
        self.assertEqual(calls[0], "stock a")
        self.assertIn("stock-hash-mismatch", (self.t / "mibr-wireless-btstack.log").read_text())
        self.calls.unlink()
        self.rehash()
        self.patched.write_text("#!/bin/sh\necho tampered\n")
        self.patched.chmod(0o755)
        r, calls = self.run_wrapper("b")
        self.assertEqual(calls[0], "stock b")
        self.assertIn("patched-hash-mismatch", (self.t / "mibr-wireless-btstack.log").read_text())

    def test_missing_hash_files_run_stock(self):
        put(self.feat / "mibr-wireless.enabled", "1\n")
        (self.addon / "btstack/btstack.stock.sha256").unlink()
        r, calls = self.run_wrapper("a")
        self.assertEqual(calls[0], "stock a")

    def test_a_non_executable_patched_copy_is_not_used(self):
        put(self.feat / "mibr-wireless.enabled", "1\n")
        self.patched.chmod(0o644)
        if os.access(self.patched, os.X_OK):
            self.skipTest("host treats every file as executable")
        r, calls = self.run_wrapper("a")
        self.assertEqual(calls[0], "stock a")


class TestRuntime(Base):
    def setUp(self):
        super().setUp()
        self.make_payload()
        self.dio_pid = self.t / "mibr-wireless-dio.pid"

    def arm(self):
        """Marker and policy on without starting anything (the menu switch plus reconcile)."""
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)

    def wait_dio(self, n=1):
        for _ in range(100):
            if len(self.dio_calls()) >= n:
                break
            time.sleep(0.1)

    def start_now(self):
        """Marker on and a foreground start (what the detached worker runs)."""
        self.arm()
        r = self.run_ctl("start")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_enable_applies_at_once_in_the_background(self):
        r = self.run_ctl("enable")
        self.assertEqual(r.returncode, 0)
        self.assertIn("WIRELESS=ON", r.stdout)
        self.assertEqual(self.marker(), "1")
        self.assertTrue((self.persist / "policy.conf").exists())
        self.wait_dio()
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])
        self.assertIn("dio=running", self.run_ctl("status").stdout)

    def test_nothing_outside_the_module_is_created_or_touched(self):
        si = self.tmp / "si.json"
        put(si, "stock" + NL)
        self.run_ctl("enable")
        self.wait_dio()
        self.assertEqual(si.read_text(), "stock" + NL)
        for name in ("mibr-wireless.active", "mibr-wireless.env", "carplay_mdns_managed", "mibr-wireless-daemon.pid"):
            self.assertFalse((self.t / name).exists(), name)

    def test_start_order_and_call_shape(self):
        self.start_now()
        self.assertEqual((self.tmp / "order.log").read_text().split(), ["autoconf", "dioctl"])
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])
        self.assertEqual(self.calls(), ["/mnt/app/armle/usr/lib:/mnt/app/eso/lib|--output %s --install-cache" % px(self.persist / "ap.env")])
        self.assertEqual(self.status()["state"], "starting")
        self.assertEqual(self.status()["receiver_pid"], self.dio_pid.read_text().strip())
        if os.name == "posix":
            self.assertEqual(self.persist.stat().st_mode & 0o777, 0o700)
            self.assertEqual((self.persist / "ap.env").stat().st_mode & 0o777, 0o600)

    def test_autoconf_without_install_cache_when_the_cache_exists(self):
        put(self.tmp / "bdaddr", "11:22:33:44:55:66" + NL)
        self.start_now()
        self.assertEqual(self.calls(), ["/mnt/app/armle/usr/lib:/mnt/app/eso/lib|--output %s" % px(self.persist / "ap.env")])

    def test_dio_ctl_exit_codes_map_to_status(self):
        for code, err in (("78", "DIO_ADDON_MISSING"), ("1", "DIO_START_FAILED"), ("2", "DIO_START_FAILED")):
            with self.subTest(code):
                put(self.tmp / "dio.rc", code)
                self.arm()
                self.run_ctl("start")
                self.assertEqual(self.status()["last_error"], err)
                self.assertFalse(self.dio_pid.exists())

    def test_the_passphrase_never_reaches_a_log_or_the_status(self):
        self.start_now()
        for p in self.t.iterdir():
            if p.is_file():
                self.assertNotIn("auto-pass-9", p.read_text(errors="replace"), p.name)
        self.assertNotIn("auto-pass-9", self.run_ctl("status").stdout)
        self.run_ctl("collect-logs", px(self.sd / "esd/logs"), px(self.sd))
        for p in (self.sd / "esd/logs/mibr-wireless-logs").iterdir():
            self.assertNotIn("auto-pass-9", p.read_text(errors="replace"), p.name)

    def test_boot_verb_starts_only_when_the_switch_is_on(self):
        self.assertEqual(self.run_ctl("boot").returncode, 0)
        time.sleep(0.5)
        self.assertEqual(self.dio_calls(), [])
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)
        self.assertEqual(self.run_ctl("boot").returncode, 0)
        self.wait_dio()
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])

    def test_disable_stops_the_chain_and_needs_no_payload(self):
        self.start_now()
        pid = int(self.dio_pid.read_text())
        shutil.rmtree(self.addon)  # payload gone: disable must still restore stock completely
        r = self.run_ctl("disable")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.marker(), "0")
        self.assertEqual(self.status()["state"], "stopped")
        self.assertFalse(self.dio_pid.exists() and self.dio_pid.read_text().strip())
        with self.assertRaises(OSError):
            os.kill(pid, 0)

    def test_disable_with_a_good_payload_uses_dio_ctl_stop(self):
        self.start_now()
        pid = int(self.dio_pid.read_text())
        self.run_ctl("disable")
        self.assertEqual(self.dio_calls()[-1], "stop")
        with self.assertRaises(OSError):
            os.kill(pid, 0)

    def test_disable_with_a_corrupt_control_program_never_executes_it(self):
        self.start_now()
        pid = int(self.dio_pid.read_text())
        with open(self.addon / "bin/wireless-dio-ctl", "ab") as f:
            f.write(b"# tampered" + NL.encode())
        n = len(self.dio_calls())
        self.run_ctl("disable")
        self.assertEqual(len(self.dio_calls()), n, "the tampered program was not run")
        with self.assertRaises(OSError):
            os.kill(pid, 0)  # only SIGTERM to the pid of the module's own pid file
        self.assertEqual(self.marker(), "0")

    def test_corrupt_payload_fails_closed(self):
        for rel in ("bin/wireless-daemon", "bin/wireless-dio-ctl", "bin/dio_owner_exec", "lib/libcarplay_hook.so", "btstack/btstack.patched"):
            with self.subTest(rel):
                shutil.rmtree(self.addon, True)
                (self.tmp / "dio.calls").unlink(missing_ok=True)
                self.make_payload()
                with open(self.addon / rel, "ab") as f:
                    f.write(b"#x" + NL.encode())
                self.arm()
                time.sleep(0.3)
                self.run_ctl("start")
                self.assertEqual(self.status()["last_error"], "PAYLOAD_HASH_MISMATCH")
                self.assertEqual(self.dio_calls(), [])
                self.assertEqual(self.calls(), [])

    def test_missing_manifest_file_or_incomplete_manifest_fails_closed(self):
        (self.addon / "lib/libcarplay_hook.so").unlink()
        self.arm()
        self.run_ctl("start")
        self.assertEqual(self.status()["last_error"], "PAYLOAD_FILE_MISSING")
        for skip, err in (("btstack/btstack.patched", "PAYLOAD_INCOMPLETE"), ("bin/wireless-dio-ctl", "PAYLOAD_INCOMPLETE"),
                          ("bin/wireless-autoconf", "PAYLOAD_INCOMPLETE")):
            shutil.rmtree(self.addon)
            self.make_payload()
            self.write_manifest(skip=(skip,))
            self.run_ctl("start")
            self.assertEqual(self.status()["last_error"], err, skip)
        shutil.rmtree(self.addon)
        self.make_payload()
        (self.addon / "MANIFEST.sha256").unlink()
        self.run_ctl("start")
        self.assertEqual(self.status()["last_error"], "PAYLOAD_MISSING")
        self.assertEqual(self.dio_calls(), [])

    def test_manifest_path_escape_and_garbage_are_refused(self):
        for line in ("%s  ../x" % ("a" * 64), "zz  bin/wireless-daemon", "%s  /etc/passwd" % ("a" * 64)):
            with (self.addon / "MANIFEST.sha256").open("a") as f:
                f.write(line + NL)
            self.arm()
            self.run_ctl("start")
            self.assertEqual(self.status()["last_error"], "MANIFEST_BAD", line)
            self.write_manifest()
        self.assertEqual(self.dio_calls(), [])

    def test_unlisted_files_in_bin_and_lib_are_refused(self):
        for rel in ("bin/extra-tool", "lib/libaacplug.so"):
            with self.subTest(rel):
                put(self.addon / rel, "x" + NL, 0o755)
                self.arm()
                self.run_ctl("start")
                self.assertEqual(self.status()["last_error"], "PAYLOAD_UNLISTED_FILE")
                self.write_manifest()
                self.run_ctl("start")
                self.assertEqual(self.status()["state"], "starting", "listed and verified: accepted")
                self.run_ctl("stop")
                with open(self.addon / rel, "ab") as f:
                    f.write(b"tampered")
                self.run_ctl("start")
                self.assertEqual(self.status()["last_error"], "PAYLOAD_HASH_MISMATCH")
                (self.addon / rel).unlink()
                self.write_manifest()

    def test_the_modules_own_shell_scripts_are_not_payload(self):
        put(self.addon / "bin/mibr-wireless.ksh", "#!/bin/ksh" + NL, 0o755)
        self.arm()
        self.run_ctl("start")
        self.assertEqual(self.status()["state"], "starting")

    def test_autoconf_exit_codes_map_to_status_and_start_nothing(self):
        for code, err in (("76", "AP_DISABLED"), ("78", "AP_CONFIG_INVALID"), ("1", "AP_WRITE_FAILED"), ("2", "AP_CONFIG_MISSING")):
            with self.subTest(code):
                put(self.tmp / "autoconf.rc", code)
                self.arm()
                self.run_ctl("start")
                self.assertEqual(self.status()["last_error"], err)
        self.assertEqual(self.dio_calls(), [])

    def test_not_ready_is_retried_with_backoff_then_gives_up(self):
        put(self.tmp / "autoconf.rc", "75")
        self.arm()
        self.run_ctl("start")
        self.assertEqual(self.status()["last_error"], "AP_NOT_READY")
        self.assertEqual(len(self.calls()), 3)
        self.assertEqual(self.dio_calls(), [])

    def test_not_ready_then_ready_starts_the_chain(self):
        put(self.tmp / "autoconf.rc", "75:2")
        self.arm()
        self.run_ctl("start")
        self.assertEqual(len(self.calls()), 3)
        self.assertEqual(self.status()["state"], "starting")
        self.assertEqual(self.dio_calls()[-1], "start --addon-dir %s" % px(self.addon))

    def test_empty_ap_env_fails_closed(self):
        put(self.addon / "bin/wireless-autoconf", "#!/bin/sh" + NL + "exit 0" + NL, 0o755)
        self.write_manifest()
        self.arm()
        self.run_ctl("start")
        self.assertEqual(self.status()["last_error"], "AP_CONFIG_INVALID")
        self.assertEqual(self.dio_calls(), [])

    def test_selftest_verifies_and_has_no_side_effects(self):
        self.run_ctl("enable")
        self.wait_dio()
        self.run_ctl("stop")
        before = sorted(p.relative_to(self.tmp).as_posix() for p in self.tmp.rglob("*"))
        r = self.run_ctl("selftest")
        self.assertIn("ok payload manifest and hashes", r.stdout)
        self.assertIn("ok stock btstack matches", r.stdout)
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(before, sorted(p.relative_to(self.tmp).as_posix() for p in self.tmp.rglob("*")))
        with open(self.addon / "bin/wireless-daemon", "ab") as f:
            f.write(b"#" + NL.encode())
        r = self.run_ctl("selftest")
        self.assertEqual(r.returncode, 1)
        self.assertIn("FAIL payload: PAYLOAD_HASH_MISMATCH", r.stdout)

    def test_selftest_flags_a_stock_btstack_of_another_build(self):
        (self.tmp / "stock-btstack").write_bytes(b"another build")
        r = self.run_ctl("selftest")
        self.assertEqual(r.returncode, 1)
        self.assertIn("FAIL stock btstack", r.stdout)

    def test_selftest_without_payload_passes_as_stock(self):
        shutil.rmtree(self.addon)
        r = self.run_ctl("selftest")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("payload not installed", r.stdout)

    def test_pairing_state_survives_disable_enable(self):
        put(self.persist / "identity.bin", "id" + NL)
        put(self.persist / ("peers/peer-" + "a" * 40), "p" + NL)
        self.start_now()
        self.run_ctl("disable")
        self.run_ctl("enable")
        self.wait_dio(1)
        self.assertEqual((self.persist / "identity.bin").read_text(), "id" + NL)
        self.assertEqual((self.persist / ("peers/peer-" + "a" * 40)).read_text(), "p" + NL)


class TestScriptHygiene(unittest.TestCase):
    def test_scripts_use_no_external_printf_or_gnu_only_calls(self):
        for script in (CTL, BTW):
            text = script.read_text(encoding="utf-8").replace("\n", " ")
            for banned in ("printf ", " sed ", " tr ", " sha256sum ", "$(sha256sum", "date +", "readlink", "xargs", "mktemp"):
                self.assertNotIn(banned, text, "%s uses %s" % (script.name, banned.strip()))

    def test_scripts_start_with_the_target_shebang(self):
        for script in (CTL, BTW):
            self.assertTrue(script.read_text(encoding="utf-8").startswith("#!/bin/ksh\n"))


if __name__ == "__main__":
    unittest.main()
