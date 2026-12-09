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
ROOT_FOR_SCAN = HERE / "modules"
BASH = os.environ.get("WCP_TEST_SHELL") or shutil.which("bash")
CTL = RT / "mibr-wireless.ksh"
BTW = RT / "mibr-wireless-btstack.ksh"
SIW = RT / "mibr-wireless-si.ksh"
SHA = shutil.which("sha256sum")
OPTS = {"usb": ("on", ("on", "off")), "auto": ("on", ("on", "off")), "keys": ("on", ("on", "off")),
        "padmode": ("cursor", ("cursor", "dpad")), "hookmode": ("hybrid", ("hybrid", "gate")), "speed": ("normal", ("veryslow", "slow", "normal", "fast")),
        "internet": ("off", ("on", "off")), "lteopen": ("on", ("on", "off")), "wlansim": ("off", ("on", "off")), "follow": ("on", ("on", "off")), "rearm": ("on", ("on", "off")), "altscreen": ("off", ("on", "off")), "zoom": ("off", ("on", "off")), "fps": ("30", ("30", "60")), "debug": ("off", ("off", "normal", "intense"))}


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
    SHELL = None   # beta10.3: a subclass runs the script under another shell (the unit ksh is pdksh-like)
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
                        WCP_TMP=px(self.t), WCP_SHELL=self.SHELL or BASH, WCP_ON=px(t / "no-on"), WCP_NOMOUNT="0",
                        WCP_KILLWAIT="1", WCP_SHA256=px(SHA) if SHA else "",
                        WCP_STOCK_BTSTACK=px(t / "stock-btstack"),
                        WCP_DAEMON=px(t / "addon/bin/wireless-daemon"), WCP_DIOCTL=px(t / "addon/bin/wireless-dio-ctl"),
                        WCP_DIO_STOP_WAIT="3", WCP_AUTOCONF=px(t / "addon/bin/wireless-autoconf"), WCP_BDADDR_FILE=px(t / "bdaddr"),
                        WCP_AP_PAUSE="0", WCP_AP_TRIES="3",
                        WCP_PF_ETC=px(t / "pf-etc-unused"), WCP_PFCTL=px(t / "no-pfctl"),
                        WCP_ZOOM_MARK=px(t / "zoom-marker"))
        self.addon = t / "addon"
        self.addCleanup(lambda: self.run_ctl("stop"))

    def run_ctl(self, *args, env=None, script=CTL):
        e = dict(self.env)
        e.update(env or {})
        return subprocess.run([self.SHELL or BASH, px(script), *args], capture_output=True, text=True, env=e, timeout=60)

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
        # beta10: the hybrid pair plus the gate fallback pair; every file is a manifest row, so a damaged unselected pair stops the runtime too
        for n in ("libmibr_carplay111-wl.so", "libcarplay_hook.gate.so", "libmibr_carplay111-wl.gate.so"):
            (a / "lib" / n).write_bytes(n.encode())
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
                 r"""[ -f %s/autoconf.raw ] && printf '%%s\n' 'CP_RAW=x\y\tz' >> "$2" """ % tmp,
                 '[ -f %s/autoconf.manual ] && echo "export CP_MANUAL=1" >> "$2"' % tmp,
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
            if (self.t / "mibr-wireless.status").exists() and self.status().get("state") != "starting":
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

    def test_altscreen_option_is_off_by_default_and_reaches_the_policy(self):
        self.arm_switch()
        self.assertEqual(self.policy()["wireless_altscreen"], "0")
        self.assertIn("option.altscreen=off", self.run_ctl("status").stdout)
        self.assertEqual(self.run_ctl("set", "altscreen", "on").returncode, 0)
        self.run_ctl("start")
        self.assertEqual(self.policy()["wireless_altscreen"], "1")
        self.assertIn("option.altscreen=on", self.run_ctl("status").stdout)
        self.assertEqual(self.run_ctl("set", "altscreen", "off").returncode, 0)
        self.run_ctl("start")
        self.assertEqual(self.policy()["wireless_altscreen"], "0")

    def test_altscreen_option_does_not_change_other_policy_keys(self):
        self.arm_switch()
        before = self.policy()
        self.run_ctl("set", "altscreen", "on")
        self.run_ctl("start")
        after = self.policy()
        after.pop("wireless_altscreen"); before.pop("wireless_altscreen")
        self.assertEqual(before, after)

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

    def test_policy_keeps_the_daemons_known_peers_and_drops_hostile_ones(self):
        self.arm_switch()
        put(self.persist / "policy.conf",
            "last_used=bt:AA:BB:CC:DD:EE:FF\nknown=bt:AA:BB:CC:DD:EE:FF\nknown=a b;rm -rf /\nknown=bt:01:02:03:04:05:06\nusb_carplay=0\n")
        self.run_ctl("start")
        lines = (self.persist / "policy.conf").read_text().splitlines()
        self.assertEqual([l for l in lines if l.startswith("known=")],
                         ["known=bt:AA:BB:CC:DD:EE:FF", "known=bt:01:02:03:04:05:06"])
        self.assertIn("last_used=bt:AA:BB:CC:DD:EE:FF", lines)
        self.assertEqual(self.policy()["usb_carplay"], "1")


class TestForgetAndLogs(Base):
    def setUp(self):
        super().setUp()
        self.arm_switch()
        put(self.persist / "peers/peer-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "secret-a\n")
        put(self.persist / "peers/peer-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "secret-b\n")
        put(self.persist / "identity.bin", "secret-id\n")
        pol = (self.persist / "policy.conf").read_text().replace("last_used=", "last_used=bt:AA:BB:CC:DD:EE:FF")
        (self.persist / "policy.conf").write_text(pol + "known=bt:AA:BB:CC:DD:EE:FF\n")

    def test_forget_all_removes_peers_and_last_used_but_keeps_identity(self):
        keep = self.persist / "keepme.txt"
        put(keep, "x\n")
        r = self.run_ctl("forget")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("FORGET=OK", r.stdout)
        self.assertEqual(list((self.persist / "peers").iterdir()), [])
        self.assertTrue((self.persist / "identity.bin").exists(), "the accessory identity is not a remembered phone")
        self.assertEqual(self.policy()["last_used"], "")
        self.assertNotIn("known=", (self.persist / "policy.conf").read_text(), "forget also drops the daemon's known= peers")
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

    def test_existing_loose_peers_dir_is_tightened_on_every_start(self):
        # the hook's pairing store refuses (EACCES, status=13) a peers/ or persist dir with group/other bits
        (self.persist / "peers").mkdir(parents=True, exist_ok=True)
        if os.name == "posix":
            os.chmod(self.persist, 0o755)
            os.chmod(self.persist / "peers", 0o755)
        self.arm_switch()
        self.assertEqual(self.run_ctl("start").returncode, 0)
        if os.name == "posix":
            self.assertEqual(self.persist.stat().st_mode & 0o777, 0o700)
            self.assertEqual((self.persist / "peers").stat().st_mode & 0o777, 0o700)
            os.chmod(self.persist / "peers", 0o755)
            self.assertEqual(self.run_ctl("start").returncode, 0)
            self.assertEqual((self.persist / "peers").stat().st_mode & 0o777, 0o700)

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
        for rel in ("bin/wireless-daemon", "bin/wireless-dio-ctl", "bin/dio_owner_exec", "lib/libcarplay_hook.so", "btstack/btstack.patched",
                    "lib/libmibr_carplay111-wl.so", "lib/libcarplay_hook.gate.so", "lib/libmibr_carplay111-wl.gate.so"):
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


class TestWifiMarkerRecover(Base):
    """A daemon killed during a uaputl call leaves carplay_wifi_control.pending behind (see the runtime README)."""
    def setUp(self):
        super().setUp()
        self.marker_f = self.t / "carplay_wifi_control.pending"
        self.uaputl = self.tmp / "uaputl"
        self.env["WCP_UAPUTL"] = px(self.uaputl)

    def fake_uaputl(self, healthy):
        out = "Querying custom IE successful" if healthy else "ERR:Cannot open uap0"
        put(self.uaputl, "#!/bin/sh" + NL + 'echo "$*" >> %s/uaputl.calls' % px(self.tmp) + NL + "echo '%s'" % out + NL, 0o755)

    def dead_pid(self):
        r = subprocess.run([BASH, "-c", "sleep 0 & echo $!; wait"], capture_output=True, text=True)
        return int(r.stdout.split()[0])

    def pending(self, pid):
        put(self.marker_f, "uaputl pending, daemon pid=%d; recover HU before clearing" % pid + NL)

    def log(self):
        f = self.t / "mibr-wireless.log"
        return f.read_text() if f.exists() else ""

    def test_dead_pid_and_healthy_uaputl_clears_the_marker_on_stop(self):
        self.fake_uaputl(True)
        pid = self.dead_pid()
        self.pending(pid)
        self.assertEqual(self.run_ctl("stop").returncode, 0)
        self.assertFalse(self.marker_f.exists())
        self.assertIn("wifi marker: stale (pid %d dead), uaputl healthy, cleared" % pid, self.log())
        self.assertIn("-i uap0 sys_cfg_custom_ie", (self.tmp / "uaputl.calls").read_text())

    def test_dead_pid_and_healthy_uaputl_clears_the_marker_before_start(self):
        self.make_payload()
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)
        self.fake_uaputl(True)
        self.pending(self.dead_pid())
        self.assertEqual(self.run_ctl("start").returncode, 0)
        self.assertFalse(self.marker_f.exists())

    def test_live_pid_keeps_the_marker(self):
        self.fake_uaputl(True)
        # the pid must be one the (msys) shell itself sees, so the sleeper is started by it
        live = subprocess.Popen([BASH, "-c", "sleep 30 & echo $!; wait"], stdout=subprocess.PIPE, text=True)
        self.addCleanup(live.kill)
        live.pid = int(live.stdout.readline())
        self.addCleanup(lambda: subprocess.run([BASH, "-c", "kill %d" % live.pid]))
        self.pending(live.pid)
        self.assertEqual(self.run_ctl("stop").returncode, 0)
        self.assertTrue(self.marker_f.exists())
        self.assertIn("held by live pid %d" % live.pid, self.log())
        self.assertFalse((self.tmp / "uaputl.calls").exists())

    def test_dead_pid_but_uaputl_error_keeps_the_marker(self):
        self.fake_uaputl(False)
        self.pending(self.dead_pid())
        self.assertEqual(self.run_ctl("stop").returncode, 0)
        self.assertTrue(self.marker_f.exists())
        self.assertIn("wifi marker: stale but uaputl not healthy; kept", self.log())

    def test_no_marker_means_no_uaputl_call(self):
        self.fake_uaputl(True)
        self.assertEqual(self.run_ctl("stop").returncode, 0)
        self.assertFalse((self.tmp / "uaputl.calls").exists())


PF_AWK = RT / "mibr-wireless-pf.awk"
ANCHOR = "block in quick on $wlan_if from any to ($wlan_if)"
MARK = "MIBR-WIRELESS-PF-BEGIN"
PF_NAMES = ("pf.conf", "pf.ecm0.conf", "pf.mlan0.conf", "pf.ppp0.conf")
AWK = shutil.which("gawk") or shutil.which("awk")


def awk_keeps_cr():
    """The Git-for-Windows awk reads text-mode and drops CR; the unit's awk and POSIX awks keep it (CRLF cases skip here)."""
    if not AWK:
        return False
    with tempfile.TemporaryDirectory() as d:
        f = Path(d) / "x"
        f.write_bytes(b"a\r\nb\r\n")
        r = subprocess.run([AWK, "{ print }", str(f)], capture_output=True)
    return r.stdout == b"a\r\nb\r\n"


def stock_profile(name, eol="\n"):
    ext = {"pf.conf": "", "pf.ecm0.conf": "ext_if = \"ecm0\"", "pf.mlan0.conf": "ext_if = \"mlan0\"",
           "pf.ppp0.conf": "ext_if = \"ppp0\""}[name]
    lines = ['wlan_if    = "uap0"', ext, "set block-policy drop",
             "pass quick on $int_if all allow-opts", "# WLAN to WLAN traffic", ANCHOR,
             "pass  in quick on $wlan_if from ($wlan_if:network) to ($wlan_if:network) keep state allow-opts",
             "pass out quick on $wlan_if all keep state allow-opts", "# name=" + name]
    return eol.join(lines) + eol


def stock_profile_dns(name, eol="\n"):
    """The stock profile with the OEM data anchors (the line the LTE block goes in front of)."""
    return stock_profile(name, eol).replace("# name=", eol.join(["anchor mmi_data on ecm0 {", "anchor dns_data on ecm0 {", "}", "}"]) + eol + "# name=")


UP_MARK = "MIBR-WIRELESS-UPLINK-BEGIN"
UP_RULES = ["pass out quick on ecm0 proto { tcp, udp } from (ecm0) to any port 53 keep state",
            "pass out quick on ecm0 proto tcp from (ecm0) to any port { 80, 443 } keep state",
            "pass out quick on ecm0 proto udp from (ecm0) to any port { 3478, 41641 } keep state",
            "pass out quick on ecm0 proto udp from (ecm0) port 41641 to any keep state"]

FAKE_WPA_CLI = r"""#!/bin/sh
# wpa_cli stand-in: every output line carries the unit's timestamp prefix. State in $FAKE_NET.
N="$FAKE_NET"
echo "$*" >> "$N/wpa.calls"
[ "$1" = -i ] && shift 2
TS="00:43:45.248: "
case "$1" in
status) echo "${TS}bssid=6c:63:f8:16:2a:ce"; echo "ssid=Home"; echo "wpa_state=$(cat "$N/wpa_state" 2>/dev/null || echo DISCONNECTED)" ;;
list_networks) echo "${TS}network id / ssid / bssid / flags"; for i in $(cat "$N/networks" 2>/dev/null); do printf '%s\tHome\tany\t[CURRENT]\n' "$i"; done ;;
add_network) i=$(cat "$N/nextid" 2>/dev/null || echo 0); echo $((i+1)) > "$N/nextid"; echo "$i" >> "$N/networks"; echo "${TS}$i" ;;
remove_network) grep -vx "$2" "$N/networks" > "$N/networks.new"; mv "$N/networks.new" "$N/networks"; echo "${TS}OK" ;;
*) echo "${TS}OK" ;;
esac
exit 0
"""
FAKE_NET_IFCONFIG = r"""#!/bin/sh
echo "$*" >> "$FAKE_NET/ifconfig.calls"
a=$(cat "$FAKE_NET/$1" 2>/dev/null)
echo "$1: flags=8843<UP,BROADCAST,RUNNING,SIMPLEX,MULTICAST> mtu 1500"
echo "	address: 44:e4:ee:12:d9:24"
[ -z "$a" ] || echo "	inet $a netmask 0xffffff00 broadcast 192.168.20.255"
exit 0
"""
FAKE_NETSTAT = r"""#!/bin/sh
echo "Destination Gateway Flags Refs Use Mtu Interface"
echo "default            10.76.8.217        UG          9    67903      -  ecm0"
[ -f "$FAKE_NET/mlan0gw" ] && echo "default            $(cat "$FAKE_NET/mlan0gw")        UG          9    1      -  mlan0"
exit 0
"""
FAKE_DHCPC = r"""#!/bin/sh
echo "$*" >> "$FAKE_NET/dhcp.calls"
exec sleep 60
"""
WPA_CONF = """ctrl_interface=/var/run/wpa_supplicant
network={
\tssid="HomeNet"
\tpsk="s3cr3t-PSK-value"
\tkey_mgmt=WPA-PSK
}
network={
\tssid="OtherNet"
\tpsk="other-secret"
\tkey_mgmt=WPA-PSK
}
"""
PSK_WORDS = ("s3cr3t-PSK-value", "other-secret")


FAKE_PFCTL = r"""#!/bin/sh
S="$FAKE_PF_STATE"
echo "$*" >> "$S/calls"
if [ "$1" = -a ]; then
    AF="$S/anchor"; [ "$2" = mibr_uplink ] || AF="$S/anchor.$2"
    case "$3 $4" in
    "-s rules") cat "$AF" 2>/dev/null; exit 0 ;;
    "-nf "*) exit $(cat "$S/nrc" 2>/dev/null || echo 0) ;;
    "-f "*) cp "$4" "$AF"; exit 0 ;;
    "-F rules") rm -f "$AF"; exit 0 ;;
    esac
    exit 1
fi
case "$1 $2" in
"-s queue") cat "$S/queue" 2>/dev/null; exit 0 ;;
"-s rules") cat "$S/live" 2>/dev/null; exit 0 ;;
"-nf "*) exit $(cat "$S/nrc" 2>/dev/null || echo 0) ;;
"-f "*)
    rc=$(cat "$S/frc" 2>/dev/null || echo 0)
    [ "$rc" = 0 ] || exit "$rc"
    cp "$2" "$S/live"
    case "$2" in
    *pf.ppp0.conf|*pf.ppp0.conf.new) echo "altq on ppp0 priq bandwidth 30Mb" > "$S/queue" ;;
    *pf.ecm0.conf|*pf.ecm0.conf.new) echo "altq on ecm0 priq bandwidth 100Mb" > "$S/queue" ;;
    *pf.mlan0.conf|*pf.mlan0.conf.new) echo "altq on mlan0 priq bandwidth 150Mb" > "$S/queue" ;;
    *) echo "altq on uap0 priq bandwidth 150Mb" > "$S/queue" ;;
    esac
    exit 0 ;;
esac
exit 1
"""


@unittest.skipUnless(BASH and AWK, "no bash/awk")
class TestPacketFilter(Base):
    """Wireless allowances are LOADED into the live ruleset only (MU1440: /etc is read-only flash, PF_ETC is only the source).
    Fake pfctl (-f / -nf / -s rules / -s queue), synthetic profiles, a read-only PF_ETC."""
    EOL = "\n"

    def setUp(self):
        super().setUp()
        self.make_payload()
        self.etc = self.tmp / "ro-etc"
        self.pfs = self.tmp / "pfstate"
        self.pfs.mkdir()
        self.etc.mkdir()
        for n in PF_NAMES:  # written as bytes: the CRLF variant must stay byte-exact
            (self.etc / n).write_bytes(stock_profile(n, self.EOL).encode())
            (self.etc / n).chmod(0o444)
        self.etc.chmod(0o555)
        self.addCleanup(lambda: self.etc.chmod(0o755))
        put(self.stubs / "pfctl", FAKE_PFCTL, 0o755)
        self.set_profile("pf.conf")
        self.lte("off")  # the uap0 tests below are about the uap0 rules; the LTE anchor tests switch it on
        self.env.update(WCP_PFCTL=px(self.stubs / "pfctl"), WCP_AWK=px(Path(AWK)), WCP_PF_AWK=px(PF_AWK),
                        WCP_PF_ETC=px(self.etc), FAKE_PF_STATE=px(self.pfs), WCP_PFW_INTERVAL="1")
        self.addCleanup(self.kill_watcher)

    def lte(self, value):
        put(self.feat / "wireless-lteopen.conf", "MIBR_WIRELESS_LTEOPEN/1" + NL + "revision=1" + NL + "value=" + value + NL)

    def kill_watcher(self):
        pid = self.watcher_pid()
        if pid:
            subprocess.run([BASH, "-c", "kill -9 %d 2>/dev/null; :" % pid], capture_output=True)
        try:  # beta8: separate status-watch loop
            sw = int((self.t / "mibr-wireless-statuswatch.pid").read_text().split()[0])
            subprocess.run([BASH, "-c", "kill -9 %d 2>/dev/null; :" % sw], capture_output=True)
        except (OSError, ValueError, IndexError):
            pass

    def watcher_pid(self):
        f = self.t / "mibr-wireless-pfwatch.pid"
        try:
            return int(f.read_text().split()[0])
        except (OSError, ValueError, IndexError):
            return 0

    def pid_alive(self, pid):
        """kill -0 in the same shell family as the runtime: msys pids are not Windows pids, os.kill would answer wrongly there."""
        return subprocess.run([BASH, "-c", "kill -0 %d 2>/dev/null" % pid], capture_output=True).returncode == 0

    def wait_for(self, cond, secs=20):
        end = time.time() + secs
        while time.time() < end:
            if cond():
                return True
            time.sleep(0.2)
        return cond()

    def set_profile(self, name):
        q = {"pf.conf": "altq on uap0 priq", "pf.ppp0.conf": "altq on ppp0 priq\naltq on uap0 priq",
             "pf.ecm0.conf": "altq on ecm0 priq", "pf.mlan0.conf": "altq on mlan0 priq"}[name]
        put(self.pfs / "queue", q + NL)
        put(self.pfs / "live", stock_profile(name, self.EOL))

    def pfcalls(self):
        f = self.pfs / "calls"
        return f.read_text().splitlines() if f.exists() else []

    def loads(self):
        return [c for c in self.pfcalls() if c.startswith("-f ")]

    def stock_bytes(self):
        return {n: stock_profile(n, self.EOL).encode() for n in PF_NAMES}

    def etc_bytes(self):
        return {n: (self.etc / n).read_bytes() for n in PF_NAMES}

    def start_now(self):
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)
        r = self.run_ctl("start")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def log(self):
        f = self.t / "mibr-wireless.log"
        return f.read_text() if f.exists() else ""

    def test_apply_loads_the_transformed_live_profile_from_the_work_dir_and_writes_nothing_to_pf_etc(self):
        self.start_now()
        self.assertEqual(self.etc_bytes(), self.stock_bytes())  # PF_ETC is read-only (555/444) and untouched
        self.assertIn("pf: PF_APPLIED", self.log())
        self.assertEqual(len(self.loads()), 1)
        self.assertTrue(self.loads()[0].endswith("mibr-wireless-pf/pf.conf.new"), self.loads())
        self.assertTrue(any(c.startswith("-nf ") and c.endswith("pf.conf.new") for c in self.pfcalls()))
        text = (self.pfs / "live").read_bytes().decode()
        self.assertEqual(text.count(MARK), 1)
        self.assertLess(text.index(MARK), text.index(ANCHOR))
        self.assertEqual(text.count("pass in quick on $wlan_if"), 5)
        self.assertIn("224.0.0.251 port 5353", text)
        if self.EOL == "\r\n":
            self.assertEqual(text.count("\n"), text.count("\r\n"))
        st = self.run_ctl("status").stdout
        self.assertIn("pf=allowances", st)
        self.assertIn("pf-watch=running", st)

    def test_the_profile_that_is_live_is_the_one_loaded(self):
        self.set_profile("pf.ppp0.conf")
        self.start_now()
        self.assertEqual([c.split("/")[-1] for c in self.loads()], ["pf.ppp0.conf.new"])
        self.assertEqual(self.etc_bytes(), self.stock_bytes())

    def test_an_unclear_profile_loads_nothing_and_is_soft(self):
        put(self.pfs / "queue", "altq on ppp0 priq" + NL + "altq on ecm0 priq" + NL)
        self.start_now()
        self.assertEqual(self.loads(), [])
        self.assertIn("pf: PF_PROFILE_UNCLEAR", self.log())
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])

    def test_rules_already_live_are_not_loaded_again(self):
        self.start_now()
        self.run_ctl("start")
        self.assertEqual(len(self.loads()), 1)
        self.assertIn("pf: PF_ALREADY", self.log())

    def test_the_watcher_applies_again_after_the_system_reloaded_a_stock_profile(self):
        self.start_now()
        self.assertTrue(self.wait_for(lambda: "pf-watch: rules live" in self.log()))
        # the connection manager runs pfctl -f /etc/pf.X.conf: our rules are gone
        self.set_profile("pf.ecm0.conf")
        self.assertTrue(self.wait_for(lambda: len(self.loads()) == 2 and "pf-watch: PF_APPLIED" in self.log(), 30), self.pfcalls() + [self.log()])
        self.assertTrue(self.loads()[1].endswith("pf.ecm0.conf.new"), self.loads())
        self.assertIn("224.0.0.251", (self.pfs / "live").read_text())
        self.assertEqual(self.etc_bytes(), self.stock_bytes())

    def test_the_watcher_logs_only_state_changes(self):
        self.start_now()
        self.assertTrue(self.wait_for(lambda: "pf-watch: rules live" in self.log(), 30))
        n0 = sum(1 for c in self.pfcalls() if c == "-s rules")
        # let the watcher pass through its loop several more times (counted by its pfctl probes, not by wall time)
        self.assertTrue(self.wait_for(lambda: sum(1 for c in self.pfcalls() if c == "-s rules") >= n0 + 3, 40))
        self.assertEqual(self.log().count("pf-watch: rules live"), 1)

    def test_only_one_watcher_runs(self):
        self.start_now()
        self.assertTrue(self.wait_for(lambda: self.watcher_pid() > 0 and self.pid_alive(self.watcher_pid())))
        first = self.watcher_pid()
        self.run_ctl("start")
        self.assertEqual(self.watcher_pid(), first)
        self.assertTrue(self.pid_alive(first))

    def test_disable_stops_the_watcher_and_loads_the_stock_profile_from_pf_etc(self):
        self.start_now()
        self.assertTrue(self.wait_for(lambda: self.watcher_pid() > 0 and self.pid_alive(self.watcher_pid())))
        pid = self.watcher_pid()
        self.run_ctl("disable")
        self.assertEqual(len(self.loads()), 2)
        self.assertTrue(self.loads()[-1].endswith("ro-etc/pf.conf"), self.loads())
        self.assertNotIn("224.0.0.251", (self.pfs / "live").read_text())
        self.assertIn("pf: PF_RESTORED", self.log())
        self.assertTrue(self.wait_for(lambda: not self.pid_alive(pid)))
        self.assertEqual(self.watcher_pid(), 0)
        st = self.run_ctl("status").stdout
        self.assertIn("pf=stock", st)
        self.assertIn("pf-watch=stopped", st)
        self.assertEqual(self.etc_bytes(), self.stock_bytes())

    # ---- LTE uplink anchor (option lteopen, default on) ----
    def use_dns_profile(self, name="pf.ecm0.conf", lte="on"):
        self.lte(lte)
        self.etc.chmod(0o755)
        for n in PF_NAMES:
            (self.etc / n).chmod(0o644)
            (self.etc / n).write_bytes(stock_profile_dns(n, self.EOL).encode())
            (self.etc / n).chmod(0o444)
        self.etc.chmod(0o555)
        put(self.pfs / "queue", {"pf.conf": "altq on uap0 priq", "pf.ecm0.conf": "altq on ecm0 priq"}[name] + NL)
        put(self.pfs / "live", stock_profile_dns(name, self.EOL))

    def anchor_rules(self):
        f = self.pfs / "anchor"
        return f.read_text().splitlines() if f.exists() else []

    def test_lte_anchor_is_inserted_and_its_rules_are_loaded_by_default(self):
        self.use_dns_profile()
        self.start_now()
        live = (self.pfs / "live").read_text()
        self.assertIn('anchor "mibr_uplink"', live)
        self.assertIn("224.0.0.251", live)  # the uap0 allowances are unchanged
        self.assertLess(live.index('anchor "mibr_uplink"'), live.index("anchor dns_data"))
        self.assertEqual(self.anchor_rules(), UP_RULES)
        self.assertIn("-a mibr_uplink -f", "\n".join(self.pfcalls()))
        self.assertIn("-nf", "\n".join(c for c in self.pfcalls() if "mibr_uplink.rules" in c))
        self.assertIn("pf: PF_APPLIED", self.log())
        self.assertEqual(self.etc_bytes(), {n: stock_profile_dns(n, self.EOL).encode() for n in PF_NAMES})

    def test_lte_option_off_means_no_anchor_and_the_old_behaviour(self):
        self.use_dns_profile(lte="off")
        self.start_now()
        self.assertNotIn("mibr_uplink", (self.pfs / "live").read_text())
        self.assertIn("224.0.0.251", (self.pfs / "live").read_text())
        self.assertEqual(self.anchor_rules(), [])
        self.assertFalse(any(c.startswith("-a ") and "-f" in c for c in self.pfcalls()))

    def test_a_profile_without_the_dns_data_anchor_gets_no_reference_and_no_retry_loop(self):
        self.start_now()  # default profile of the fixture has no dns_data
        self.assertNotIn("mibr_uplink", (self.pfs / "live").read_text())
        self.assertIn("pf: PF_APPLIED", self.log())
        self.assertEqual(len(self.loads()), 1)

    def test_the_watcher_applies_again_when_only_the_anchor_rules_or_only_the_reference_are_gone(self):
        self.use_dns_profile()
        self.start_now()
        self.assertTrue(self.wait_for(lambda: "pf-watch: rules live" in self.log(), 30))
        (self.pfs / "anchor").unlink()  # anchor emptied, reference still there: only the anchor is loaded again
        self.assertTrue(self.wait_for(lambda: self.anchor_rules() == UP_RULES, 30), self.pfcalls())
        self.assertEqual(len(self.loads()), 1)
        put(self.pfs / "live", stock_profile_dns("pf.ecm0.conf", self.EOL))  # OEM profile reload
        self.assertTrue(self.wait_for(lambda: len(self.loads()) == 2 and 'anchor "mibr_uplink"' in (self.pfs / "live").read_text(), 30),
                        self.pfcalls())
        self.assertTrue(self.wait_for(lambda: self.anchor_rules() == UP_RULES, 30))

    def test_disable_flushes_the_anchor_and_loads_stock(self):
        self.use_dns_profile()
        self.start_now()
        self.lte("off")  # with the option still on, disable keeps the LTE opening (next test)
        self.run_ctl("disable")
        self.assertNotIn("mibr_uplink", (self.pfs / "live").read_text())
        self.assertIn("-a mibr_uplink -F rules", self.pfcalls())
        self.assertEqual(self.anchor_rules(), [])

    def test_the_lte_option_works_with_wireless_off_and_leaves_uap0_alone(self):
        self.use_dns_profile()
        self.assertEqual(self.run_ctl("boot").returncode, 0)
        self.assertTrue(self.wait_for(lambda: self.anchor_rules() == UP_RULES, 30), self.pfcalls() + [self.log()])
        live = (self.pfs / "live").read_text()
        self.assertIn('anchor "mibr_uplink"', live)
        self.assertNotIn("224.0.0.251", live)
        self.assertTrue(self.wait_for(lambda: self.watcher_pid() > 0 and self.pid_alive(self.watcher_pid())))
        self.assertTrue(self.wait_for(lambda: "pf-watch: rules live" in self.log(), 30))
        # the menu turns the option off: stock again and the watcher ends
        pid = self.watcher_pid()
        self.lte("off")
        self.assertTrue(self.wait_for(lambda: not self.pid_alive(pid), 30))
        self.assertNotIn("mibr_uplink", (self.pfs / "live").read_text())
        self.assertEqual(self.anchor_rules(), [])

    def test_boot_with_wireless_on_but_a_failing_start_still_opens_lte(self):
        # unit 2026-12-07: start-bg ended early (AP_DISABLED) before pf_apply, so the LTE option stayed without effect
        self.use_dns_profile()
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)  # no payload: start fails
        self.assertEqual(self.run_ctl("boot", env={"WCP_LTE_BOOT_DELAY": "1"}).returncode, 0)
        self.assertTrue(self.wait_for(lambda: self.anchor_rules() == UP_RULES, 30), self.pfcalls() + [self.log()])
        self.assertIn('anchor "mibr_uplink"', (self.pfs / "live").read_text())
        self.assertTrue(self.wait_for(lambda: self.watcher_pid() > 0 and self.pid_alive(self.watcher_pid())))

    def test_remove_for_the_uninstaller_takes_the_lte_opening_out_too(self):
        self.use_dns_profile()
        self.start_now()
        r = self.run_ctl("remove")
        self.assertIn("WIRELESS=REMOVED", r.stdout)
        self.assertNotIn("mibr_uplink", (self.pfs / "live").read_text())
        self.assertEqual(self.anchor_rules(), [])
        time.sleep(1)
        self.assertFalse(self.watcher_pid() > 0 and self.pid_alive(self.watcher_pid()))

    def test_switching_wireless_off_keeps_the_lte_opening(self):
        self.use_dns_profile()
        self.start_now()
        self.run_ctl("disable")
        live = (self.pfs / "live").read_text()
        self.assertIn('anchor "mibr_uplink"', live)
        self.assertNotIn("224.0.0.251", live)
        self.assertEqual(self.anchor_rules(), UP_RULES)
        self.assertTrue(self.wait_for(lambda: self.watcher_pid() > 0 and self.pid_alive(self.watcher_pid())))

    # ---- option wlansim (WLAN alongside the SIM) ----
    def wl_setup(self, wlansim="on", ecm="203.0.113.7", wpa="DISCONNECTED", mlan="", lte="off"):
        self.net = self.tmp / "net"
        self.net.mkdir(exist_ok=True)
        for n, v in (("ecm0", ecm), ("mlan0", mlan), ("wpa_state", wpa)):
            put(self.net / n, v + NL if v else "")
        put(self.net / "networks", "")
        put(self.stubs / "wpa_cli", FAKE_WPA_CLI, 0o755)
        put(self.stubs / "ifconfig", FAKE_NET_IFCONFIG, 0o755)
        put(self.stubs / "netstat", FAKE_NETSTAT, 0o755)
        put(self.stubs / "dhcp.client", FAKE_DHCPC, 0o755)
        put(self.tmp / "wpa_supplicant.conf", WPA_CONF)
        self.env.update(FAKE_NET=px(self.net), WCP_WPA_CLI=px(self.stubs / "wpa_cli"), WCP_IFCONFIG=px(self.stubs / "ifconfig"),
                        WCP_NETSTAT=px(self.stubs / "netstat"), WCP_DHCP_CLIENT=px(self.stubs / "dhcp.client"),
                        WCP_WPA_CONF=px(self.tmp / "wpa_supplicant.conf"))
        self.use_dns_profile(lte=lte)
        put(self.feat / "wireless-wlansim.conf", "MIBR_WIRELESS_WLANSIM/1" + NL + "revision=1" + NL + "value=" + wlansim + NL)
        self.addCleanup(self.kill_dhcp)

    def kill_dhcp(self):
        try:
            pid = int((self.t / "mibr-wireless-wlansim-dhcp.pid").read_text().split()[0])
            subprocess.run([BASH, "-c", "kill -9 %d 2>/dev/null; :" % pid], capture_output=True)
        except (OSError, ValueError, IndexError):
            pass

    def netfile(self, name, text=None):
        f = self.net / name
        if text is None:
            return f.read_text() if f.exists() else ""
        put(f, text)

    def wpa_calls(self):
        return self.netfile("wpa.calls").splitlines()

    def wl_anchor(self):
        f = self.pfs / "anchor.mibr_wlan"
        return f.read_text().splitlines() if f.exists() else []

    def wl_boot(self):
        self.assertEqual(self.run_ctl("boot").returncode, 0)
        self.assertTrue(self.wait_for(lambda: self.watcher_pid() > 0 and self.pid_alive(self.watcher_pid())))

    def test_wlansim_default_off_makes_no_calls_at_all(self):
        self.wl_setup(wlansim="off", lte="on")
        os.unlink(self.feat / "wireless-wlansim.conf")  # no switch file: the compiled default is off
        self.wl_boot()
        self.assertTrue(self.wait_for(lambda: "pf-watch: rules live" in self.log(), 30))
        time.sleep(3)
        self.assertEqual(self.wpa_calls(), [])
        self.assertEqual(self.netfile("ifconfig.calls"), "")
        self.assertEqual(self.netfile("dhcp.calls"), "")
        self.assertNotIn("mibr_wlan", (self.pfs / "live").read_text())
        self.assertNotIn("mibr_wlan", "\n".join(self.pfcalls()))

    def test_wlansim_adds_the_first_network_block_once_without_logging_the_psk(self):
        self.wl_setup()
        self.wl_boot()
        self.assertTrue(self.wait_for(lambda: any(c.endswith("select_network 0") for c in self.wpa_calls()), 30), self.wpa_calls())
        time.sleep(3)  # further ticks must not add again while our network exists
        calls = self.wpa_calls()
        self.assertEqual([c for c in calls if "add_network" in c], ["-i mlan0 add_network"])
        self.assertIn('-i mlan0 set_network 0 ssid "HomeNet"', calls)
        self.assertIn('-i mlan0 set_network 0 psk "s3cr3t-PSK-value"', calls)
        self.assertIn("-i mlan0 set_network 0 key_mgmt WPA-PSK", calls)
        self.assertIn("-i mlan0 enable_network 0", calls)
        self.assertFalse(any("OtherNet" in c or "other-secret" in c for c in calls))
        self.assertEqual((self.t / "mibr-wireless-wlansim.id").read_text().strip(), "0")  # id parsed from the timestamp-prefixed answer
        log = self.log()
        self.assertIn('wlansim: network 0 added ssid="HomeNet"', log)
        for w in PSK_WORDS:
            self.assertNotIn(w, log)
            for f in self.t.iterdir():
                if f.is_file() and f.name != "mibr-wireless-wlansim.id":
                    self.assertNotIn(w, f.read_text(errors="ignore"), f.name)
        self.assertEqual(self.netfile("dhcp.calls"), "")  # not associated yet

    def wl_adds_nothing(self, ecm, wpa):
        self.wl_setup(ecm=ecm, wpa=wpa)
        self.wl_boot()
        self.assertTrue(self.wait_for(lambda: "pf-watch: rules live" in self.log(), 30))
        time.sleep(3)
        self.assertFalse(any("add_network" in c for c in self.wpa_calls()), self.wpa_calls())

    def test_wlansim_adds_nothing_without_an_sim_address(self):
        self.wl_adds_nothing("", "DISCONNECTED")

    def test_wlansim_adds_nothing_with_the_modem_placeholder_address(self):
        self.wl_adds_nothing("10.64.64.64", "DISCONNECTED")

    def test_wlansim_adds_nothing_when_already_associated(self):
        self.wl_adds_nothing("203.0.113.7", "COMPLETED")

    def test_wlansim_starts_dhcp_once_when_associated_without_address(self):
        self.wl_setup()
        self.wl_boot()
        self.assertTrue(self.wait_for(lambda: self.netfile("networks").strip() == "0", 30))
        self.netfile("wpa_state", "COMPLETED" + NL)
        self.assertTrue(self.wait_for(lambda: self.netfile("dhcp.calls") != "", 30))
        time.sleep(3)
        self.assertEqual(self.netfile("dhcp.calls").splitlines(), ["-i mlan0 -R -n"])  # -n: the LTE resolver stays
        self.assertTrue((self.t / "mibr-wireless-wlansim-dhcp.pid").read_text().strip().isdigit())

    def test_wlansim_loads_the_route_to_anchor_with_reference_before_dns_data(self):
        self.wl_setup()
        self.wl_boot()
        self.assertTrue(self.wait_for(lambda: self.netfile("networks").strip() == "0", 30))
        self.netfile("wpa_state", "COMPLETED" + NL)
        self.netfile("mlan0", "192.168.20.68" + NL)
        self.assertTrue(self.wait_for(lambda: self.wl_anchor() != [], 30), self.pfcalls() + [self.log()])
        self.assertEqual(self.wl_anchor(), ["pass out quick on ecm0 route-to (mlan0 192.168.20.1) from (mlan0) to any keep state"])
        live = (self.pfs / "live").read_text()
        self.assertIn('anchor "mibr_wlan"', live)
        self.assertLess(live.index('anchor "mibr_wlan"'), live.index("anchor dns_data"))
        self.assertNotIn('anchor "mibr_uplink"', live)  # lteopen is off here
        self.assertIn("-a mibr_wlan -f", "\n".join(self.pfcalls()))
        self.assertTrue(any("-nf" in c and "mibr_wlan.rules" in c for c in self.pfcalls()))
        self.assertEqual(self.etc_bytes(), {n: stock_profile_dns(n, self.EOL).encode() for n in PF_NAMES})
        self.assertIn("wlansim: anchor loaded", self.log())
        # a known default route via mlan0 wins over the guess
        self.netfile("mlan0gw", "192.168.20.254" + NL)
        self.assertTrue(self.wait_for(lambda: self.wl_anchor() and "192.168.20.254" in self.wl_anchor()[0], 30), self.wl_anchor())

    def test_wlansim_coexists_with_the_lte_anchor(self):
        self.wl_setup(lte="on")
        self.wl_boot()
        self.assertTrue(self.wait_for(lambda: self.anchor_rules() == UP_RULES, 30))
        live = (self.pfs / "live").read_text()
        self.assertIn('anchor "mibr_uplink"', live)
        self.assertIn('anchor "mibr_wlan"', live)
        self.assertLess(live.index('anchor "mibr_uplink"'), live.index('anchor "mibr_wlan"'))
        self.assertLess(live.index('anchor "mibr_wlan"'), live.index("anchor dns_data"))

    def wl_connected(self):
        self.wl_boot()
        self.assertTrue(self.wait_for(lambda: self.netfile("networks").strip() == "0", 30))
        self.netfile("wpa_state", "COMPLETED" + NL)
        self.assertTrue(self.wait_for(lambda: self.netfile("dhcp.calls") != "", 30))
        self.netfile("mlan0", "192.168.20.68" + NL)
        self.assertTrue(self.wait_for(lambda: self.wl_anchor() != [], 30))
        return int((self.t / "mibr-wireless-wlansim-dhcp.pid").read_text().split()[0])

    def assert_handed_back(self, dpid):
        self.assertTrue(self.wait_for(lambda: self.netfile("networks").strip() == "", 30), self.wpa_calls())
        self.assertIn("-i mlan0 remove_network 0", self.wpa_calls())
        self.assertTrue(self.wait_for(lambda: not self.pid_alive(dpid), 30))
        self.assertTrue(self.wait_for(lambda: "wlansim: released" in self.log(), 30), self.log())  # the last step of the release
        self.assertEqual(self.wl_anchor(), [])
        self.assertFalse((self.t / "mibr-wireless-wlansim.id").exists())
        self.assertFalse((self.t / "mibr-wireless-wlansim-dhcp.pid").exists())

    def test_wlansim_hands_back_when_the_sim_address_goes(self):
        self.wl_setup()
        dpid = self.wl_connected()
        self.netfile("ecm0", "")
        self.assert_handed_back(dpid)
        self.assertFalse(any("uap0" in c or "uaputl" in c for c in self.wpa_calls()))

    def test_wlansim_hands_back_when_the_option_goes_off(self):
        self.wl_setup()
        dpid = self.wl_connected()
        r = self.run_ctl("set", "wlansim", "off")
        self.assertIn("SET=OK wlansim=off", r.stdout)
        self.assert_handed_back(dpid)
        self.assertTrue(self.wait_for(lambda: not self.pid_alive(self.watcher_pid()) if self.watcher_pid() else True, 30))
        self.assertNotIn("mibr_wlan", (self.pfs / "live").read_text())

    def test_wlansim_off_with_lteopen_on_keeps_lte_but_drops_the_wlan_reference(self):
        self.wl_setup(lte="on")
        dpid = self.wl_connected()
        self.run_ctl("set", "wlansim", "off")
        self.assert_handed_back(dpid)
        live = (self.pfs / "live").read_text()
        self.assertIn('anchor "mibr_uplink"', live)
        self.assertNotIn("mibr_wlan", live)

    def test_wlansim_hands_back_when_the_module_stops(self):
        self.wl_setup()
        dpid = self.wl_connected()
        self.run_ctl("stop")
        self.assert_handed_back(dpid)
        self.assertNotIn("mibr_wlan", (self.pfs / "live").read_text())

    def test_wlansim_set_verb_accepts_the_option(self):
        self.wl_setup(wlansim="off")
        self.assertIn("option.wlansim=off", self.run_ctl("status").stdout)
        self.assertIn("SET=OK wlansim=on", self.run_ctl("set", "wlansim", "on").stdout)
        self.assertIn("option.wlansim=on", self.run_ctl("status").stdout)
        self.assertIn("SET=USAGE", self.run_ctl("set", "wlansim", "maybe").stdout)

    def awk_run(self, text, *flags):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "p"
            f.write_text(text)
            return subprocess.run([AWK, *flags, "-f", str(PF_AWK), str(f)], capture_output=True, text=True)

    def test_awk_wlan_block_roundtrip_and_unset_output_is_unchanged(self):
        stock = stock_profile_dns("pf.ecm0.conf")
        base = self.awk_run(stock, "-v", "mode=add", "-v", "uplink=1")
        both = self.awk_run(stock, "-v", "mode=add", "-v", "uplink=1", "-v", "wlan=1")
        self.assertEqual(both.returncode, 0)
        self.assertIn('anchor "mibr_wlan"', both.stdout)
        self.assertNotIn("mibr_wlan", base.stdout)
        self.assertNotIn("MIBR-WIRELESS-WLANSIM", base.stdout)
        back = self.awk_run(both.stdout, "-v", "mode=remove", "-v", "uplink=1", "-v", "wlan=1")
        self.assertEqual((back.returncode, back.stdout), (0, stock))
        only = self.awk_run(stock, "-v", "mode=add", "-v", "wl=0", "-v", "wlan=1")
        self.assertEqual(only.returncode, 0)
        self.assertNotIn("224.0.0.251", only.stdout)
        self.assertEqual(self.awk_run(only.stdout, "-v", "mode=remove", "-v", "wl=0", "-v", "wlan=1").stdout, stock)
        self.assertEqual(self.awk_run(stock_profile("pf.ecm0.conf"), "-v", "mode=add", "-v", "wlan=1").returncode, 1)  # no dns_data
        self.assertEqual(self.awk_run(both.stdout, "-v", "mode=add", "-v", "uplink=1", "-v", "wlan=1").returncode, 1)  # markers exist
        self.assertEqual(self.awk_run(stock, "-v", "mode=remove", "-v", "wlan=1").returncode, 1)  # no block to remove

    def test_restore_follows_a_profile_that_changed_in_the_meantime(self):
        self.start_now()
        self.set_profile("pf.mlan0.conf")  # the system switched profile; the watcher applies again on that profile
        self.assertTrue(self.wait_for(lambda: len(self.loads()) == 2), self.pfcalls())
        self.run_ctl("disable")
        self.assertEqual(self.loads()[-1].split("/")[-1], "pf.mlan0.conf")
        self.assertTrue(self.loads()[-1].endswith("ro-etc/pf.mlan0.conf"), self.loads())

    def test_the_watcher_ends_by_itself_when_wireless_is_switched_off(self):
        self.start_now()
        self.assertTrue(self.wait_for(lambda: self.watcher_pid() > 0 and self.pid_alive(self.watcher_pid())))
        pid = self.watcher_pid()
        self.lte("off")  # with the LTE option on the watcher keeps running for that option alone
        put(self.feat / "mibr-wireless.enabled", "0" + NL)
        self.assertTrue(self.wait_for(lambda: not self.pid_alive(pid), 30))

    def test_disabled_and_never_applied_means_no_pfctl_call_at_all(self):
        self.assertEqual(self.run_ctl("disable").returncode, 0)
        self.assertEqual(self.run_ctl("stop").returncode, 0)
        self.assertEqual(self.pfcalls(), [])

    def test_a_syntax_failure_changes_nothing_and_still_starts_the_runtime(self):
        put(self.pfs / "nrc", "1")
        self.start_now()
        self.assertEqual(self.loads(), [])
        self.assertIn("pf: PF_SYNTAX_FAILED", self.log())
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])

    def test_a_failed_load_reloads_the_stock_profile_and_still_starts_the_runtime(self):
        put(self.pfs / "frc", "1")
        self.start_now()
        self.assertIn("pf: PF_LOAD_FAILED", self.log())
        self.assertTrue(self.loads()[-1].endswith("ro-etc/pf.conf"), self.loads())
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])

    def test_a_profile_that_does_not_match_changes_nothing(self):
        self.etc.chmod(0o755)
        p = self.etc / "pf.conf"
        p.chmod(0o644)
        p.write_bytes(p.read_bytes().replace(b"block in quick", b"block in      quick"))
        self.etc.chmod(0o555)
        self.start_now()
        self.assertEqual(self.loads(), [])
        self.assertIn("pf: PF_PATTERN_MISMATCH", self.log())

    def test_without_pfctl_the_firewall_stays_stock_and_the_runtime_starts(self):
        self.env["WCP_PFCTL"] = px(self.tmp / "nothing-here")
        self.start_now()
        self.assertIn("pf: PF_NO_PFCTL", self.log())
        # the watcher also keeps the status file true now, so it runs without pfctl; the firewall just stays stock
        self.assertGreater(self.watcher_pid(), 0)
        self.assertIn("pf=stock", self.run_ctl("status").stdout)
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])

    def test_the_hash_tool_and_manifest_do_not_treat_the_transform_as_payload(self):
        shutil.copy(PF_AWK, self.addon / "bin/mibr-wireless-pf.awk")
        self.start_now()
        self.assertNotIn("PAYLOAD_UNLISTED_FILE", self.status().get("last_error", ""))
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])


@unittest.skipUnless(awk_keeps_cr(), "this awk drops CR")
class TestPacketFilterCrlf(TestPacketFilter):
    EOL = "\r\n"


@unittest.skipUnless(AWK, "no awk")
class TestPfTransform(unittest.TestCase):
    def run_awk(self, mode, data, *extra):
        with tempfile.TemporaryDirectory() as d:  # a file argument, like the runtime: stdin would be text-mode on Windows hosts
            f = Path(d) / "profile"
            f.write_bytes(data)
            r = subprocess.run([AWK, "-v", "mode=" + mode, *extra, "-f", str(PF_AWK), str(f)], capture_output=True)
        return r.returncode, r.stdout

    def test_uplink_block_goes_in_front_of_the_first_dns_data_anchor_and_removes_cleanly(self):
        for eol in ("\n", "\r\n") if awk_keeps_cr() else ("\n",):
            stock = stock_profile_dns("pf.ecm0.conf", eol).encode()
            rc, patched = self.run_awk("add", stock, "-v", "uplink=1")
            self.assertEqual(rc, 0)
            lines = patched.decode().splitlines()
            i = lines.index("anchor dns_data on ecm0 {")
            self.assertEqual(lines[i - 3][2:], "MIBR-WIRELESS-UPLINK-BEGIN (LTE uplink anchor for the mibr_uplink rules)")
            self.assertEqual(lines[i - 2], 'anchor "mibr_uplink"')
            self.assertEqual(lines[i - 1], "# MIBR-WIRELESS-UPLINK-END")
            self.assertEqual(patched.count(MARK.encode()), 1)  # the uap0 block is still there
            self.assertEqual(patched.count(b"\n"), stock.count(b"\n") + 7 + 3)
            rc, back = self.run_awk("remove", patched, "-v", "uplink=1")
            self.assertEqual((rc, back), (0, stock))

    def test_without_uplink_the_output_is_unchanged_even_with_a_dns_data_anchor(self):
        stock = stock_profile_dns("pf.ecm0.conf").encode()
        rc, plain = self.run_awk("add", stock)
        self.assertEqual(rc, 0)
        self.assertNotIn(UP_MARK.encode(), plain)
        self.assertNotIn(b"mibr_uplink", plain)
        self.assertEqual(self.run_awk("add", stock, "-v", "uplink=0")[1], plain)
        self.assertEqual(self.run_awk("remove", plain)[1], stock)

    def test_uplink_needs_a_dns_data_anchor_and_no_marker_or_exit_1(self):
        no_dns = stock_profile("pf.conf").encode()
        self.assertEqual(self.run_awk("add", no_dns, "-v", "uplink=1")[0], 1)
        self.assertEqual(self.run_awk("add", no_dns)[0], 0)
        stock = stock_profile_dns("pf.conf").encode()
        patched = self.run_awk("add", stock, "-v", "uplink=1")[1]
        self.assertEqual(self.run_awk("add", patched, "-v", "uplink=1")[0], 1)
        self.assertEqual(self.run_awk("remove", patched.replace(b"MIBR-WIRELESS-UPLINK-END", b"x"), "-v", "uplink=1")[0], 1)
        # a profile without the uplink block is no "remove uplink" candidate
        plain = self.run_awk("add", stock)[1]
        self.assertEqual(self.run_awk("remove", plain, "-v", "uplink=1")[0], 1)
        # a second dns_data anchor does not get a second block
        twice = stock + b"anchor dns_data on mlan0 {\n}\n"
        self.assertEqual(self.run_awk("add", twice, "-v", "uplink=1")[1].count(b'anchor "mibr_uplink"'), 1)

    def test_uplink_only_mode_leaves_the_uap0_block_out(self):
        stock = stock_profile_dns("pf.ecm0.conf").encode()
        rc, patched = self.run_awk("add", stock, "-v", "uplink=1", "-v", "wl=0")
        self.assertEqual(rc, 0)
        self.assertNotIn(MARK.encode(), patched)
        self.assertEqual(patched.count(b'anchor "mibr_uplink"'), 1)
        # and even a profile without the uap0 stock rule is fine then
        self.assertEqual(self.run_awk("add", stock.replace(ANCHOR.encode(), b"# gone"), "-v", "uplink=1", "-v", "wl=0")[0], 0)
        self.assertEqual(self.run_awk("remove", patched, "-v", "uplink=1", "-v", "wl=0")[1], stock)

    def test_roundtrip_is_byte_exact_for_lf_and_crlf(self):
        for eol in ("\n", "\r\n") if awk_keeps_cr() else ("\n",):
            stock = stock_profile("pf.conf", eol).encode()
            rc, patched = self.run_awk("add", stock)
            self.assertEqual(rc, 0)
            self.assertEqual(patched.count(MARK.encode()), 1)
            self.assertEqual(patched.count(b"\n"), stock.count(b"\n") + 7)
            rc, back = self.run_awk("remove", patched)
            self.assertEqual((rc, back), (0, stock))

    def test_exactly_one_anchor_and_no_marker_or_exit_1(self):
        stock = stock_profile("pf.conf").encode()
        self.assertEqual(self.run_awk("add", stock.replace(ANCHOR.encode(), b"# gone"))[0], 1)
        self.assertEqual(self.run_awk("add", stock + ANCHOR.encode() + b"\n")[0], 1)
        patched = self.run_awk("add", stock)[1]
        self.assertEqual(self.run_awk("add", patched)[0], 1)
        self.assertEqual(self.run_awk("add", b"")[0], 1)

    def test_remove_needs_exactly_one_wellformed_block(self):
        stock = stock_profile("pf.conf").encode()
        patched = self.run_awk("add", stock)[1]
        self.assertEqual(self.run_awk("remove", stock)[0], 1)
        self.assertEqual(self.run_awk("remove", patched.replace(b"MIBR-WIRELESS-PF-END", b"x"))[0], 1)
        self.assertEqual(self.run_awk("remove", patched + patched)[0], 1)

    def test_the_inserted_rules_are_inbound_on_the_wlan_macro_only(self):
        patched = self.run_awk("add", stock_profile("pf.conf").encode())[1].decode()
        block = patched[patched.index(MARK):patched.index("# MIBR-WIRELESS-PF-END")].splitlines()[1:]
        self.assertEqual(len(block), 5)
        for line in block:
            self.assertTrue(line.startswith("pass in quick on $wlan_if "), line)
            self.assertIn("allow-opts", line)


SI_STOCK = b"#!/bin/sh\necho \"stock-si $*\" >> \"$CALLS\"\n"


class SiBase(Base):
    """A payload with the SI part: stock SI stub (the unit's), launcher stubs, patched SI copies, adapter, hook, hashes."""

    def setUp(self):
        super().setUp()
        self.calls_f = self.tmp / "si.calls"
        self.make_payload()
        self.stock_si = self.tmp / "stock-si"
        (self.tmp / "stock-si").write_bytes(b"#!/bin/sh\necho \"stock-si $*\" >> \"%s\"\n" % px(self.calls_f).encode())
        os.chmod(self.stock_si, 0o755)
        si = self.addon / "si"
        for name, rel in (("rearm", "si_startup"), ("norearm", "si_startup_norearm")):
            put(si / rel, "#!/bin/sh\necho \"startup-%s $*\" >> \"%s\"\n" % (name, px(self.calls_f)), 0o755)
        put(si / "smartphone_integrator", "#!/bin/sh\necho patched-rearm\n", 0o755)
        put(si / "norearm/smartphone_integrator", "#!/bin/sh\necho patched-norearm\n", 0o755)
        (si / "libsi_adapter.so").write_bytes(b"adapter")
        put(si / "si.stock.sha256", hashlib.sha256(self.stock_si.read_bytes()).hexdigest() + "  smartphone_integrator" + NL)
        self.write_manifest()
        self.wenv = {"WCP_STOCK_SI": px(self.stock_si), "WCP_STOCK_BTSTACK": px(self.tmp / "stock-btstack")}
        self.env.update(self.wenv)

    def run_si(self, *args):
        r = self.run_ctl(*args, script=SIW)
        return r, (self.calls_f.read_text().splitlines() if self.calls_f.exists() else [])

    def mark(self, v="1\n"):
        put(self.feat / "mibr-wireless.enabled", v)


class TestSiWrapper(SiBase):
    def test_off_or_damaged_marker_runs_the_stock_program_with_the_original_arguments(self):
        for value in (None, "0\n", "", "yes\n"):
            if value is not None:
                self.mark(value)
            r, calls = self.run_si("-sm-name", "smartphone_integrator", "a b")
            self.assertEqual(calls, ["stock-si -sm-name smartphone_integrator a b"], (value, calls))
            self.calls_f.unlink()

    def test_armed_runs_the_rearm_launcher_with_the_original_arguments(self):
        self.mark()
        r, calls = self.run_si("-sm-name", "smartphone_integrator", "-sm-id", "353", "x y")
        self.assertEqual(calls, ["startup-rearm -sm-name smartphone_integrator -sm-id 353 x y"])
        self.assertEqual((self.t / "mibr-wireless-si.mode").read_text().strip(), "armed rearm")

    def test_policy_key_selects_the_norearm_variant(self):
        self.mark()
        put(self.persist / "policy.conf", "usb_carplay=1\nsi_usb_rearm=0\n")
        r, calls = self.run_si("a")
        self.assertEqual(calls, ["startup-norearm a"])
        self.assertEqual(self.run_si("--decide")[0].stdout.strip(), "armed norearm")
        put(self.persist / "policy.conf", "si_usb_rearm=1\n")
        self.assertEqual(self.run_si("--decide")[0].stdout.strip(), "armed rearm")
        put(self.persist / "policy.conf", "si_usb_rearm=garbage\n")
        self.assertEqual(self.run_si("--decide")[0].stdout.strip(), "armed rearm")

    def test_decide_prints_and_starts_nothing(self):
        r, calls = self.run_si("--decide")
        self.assertEqual((r.stdout.strip(), calls), ("stock feature-off", []))
        self.mark()
        r, calls = self.run_si("--decide")
        self.assertEqual((r.stdout.strip(), calls), ("armed rearm", []))

    def _stock_with(self, why, *args):
        r, calls = self.run_si("--decide")
        self.assertEqual(r.stdout.strip(), "stock " + why)
        self.calls_f.unlink() if self.calls_f.exists() else None
        r, calls = self.run_si("q")
        self.assertEqual(calls, ["stock-si q"], why)
        self.assertIn(why, (self.t / "mibr-wireless-si.log").read_text())

    def test_every_doubt_runs_stock(self):
        self.mark()
        si = self.addon / "si"
        # the unit's SI is another build
        self.stock_si.write_bytes(self.stock_si.read_bytes() + b"# other build\n")
        self._stock_with("stock-hash-mismatch")
        self.stock_si.write_bytes(self.stock_si.read_bytes()[:-len(b"# other build\n")])
        self.assertEqual(self.run_si("--decide")[0].stdout.strip(), "armed rearm")
        # each shipped part tampered with, one after the other
        for rel, why in (("smartphone_integrator", "patched-si-hash-mismatch"), ("si_startup", "si-startup-hash-mismatch"),
                         ("libsi_adapter.so", "si-adapter-hash-mismatch")):
            orig = (si / rel).read_bytes()
            (si / rel).write_bytes(orig + b"\n# tampered\n")
            os.chmod(si / rel, 0o755)
            self._stock_with(why)
            (si / rel).write_bytes(orig)
        orig = (self.addon / "lib/libcarplay_hook.so").read_bytes()
        (self.addon / "lib/libcarplay_hook.so").write_bytes(orig + b"x")
        self._stock_with("hook-hash-mismatch")
        (self.addon / "lib/libcarplay_hook.so").write_bytes(orig)
        self.assertEqual(self.run_si("--decide")[0].stdout.strip(), "armed rearm")
        # the norearm variant is checked on its own
        put(self.persist / "policy.conf", "si_usb_rearm=0\n")
        (si / "norearm/smartphone_integrator").write_bytes(b"#!/bin/sh\necho changed\n")
        os.chmod(si / "norearm/smartphone_integrator", 0o755)
        self._stock_with("patched-si-hash-mismatch")

    def test_missing_parts_hashes_or_tools_run_stock(self):
        self.mark()
        si = self.addon / "si"
        (si / "si.stock.sha256").rename(si / "x")
        self._stock_with("stock-hash-mismatch")
        (si / "x").rename(si / "si.stock.sha256")
        (si / "libsi_adapter.so").rename(si / "y")
        self._stock_with("si-payload-missing")
        (si / "y").rename(si / "libsi_adapter.so")
        man = (self.addon / "MANIFEST.sha256").read_text()
        # entry missing / listed twice
        put(self.addon / "MANIFEST.sha256", "".join(l + NL for l in man.splitlines() if " si/si_startup" not in l or "norearm" in l))
        self._stock_with("si-startup-hash-mismatch")
        put(self.addon / "MANIFEST.sha256", man + [l for l in man.splitlines() if l.endswith(" si/si_startup")][0] + NL)
        self._stock_with("si-startup-hash-mismatch")
        put(self.addon / "MANIFEST.sha256", man)
        self.assertEqual(self.run_si("--decide")[0].stdout.strip(), "armed rearm")
        r = self.run_ctl("--decide", env={"WCP_SHA256": px(self.tmp / "no-sha")}, script=SIW)
        self.assertEqual(r.stdout.strip(), "stock no-hash-tool")
        r = self.run_ctl("--decide", env={"WCP_STOCK_SI": px(self.tmp / "no-si")}, script=SIW)
        self.assertEqual(r.stdout.strip(), "stock stock-si-missing")

    def test_the_stock_program_is_never_modified(self):
        self.mark()
        before = hashlib.sha256(self.stock_si.read_bytes()).hexdigest()
        self.run_si("a")
        self.run_ctl("enable")
        self.run_ctl("disable")
        self.assertEqual(hashlib.sha256(self.stock_si.read_bytes()).hexdigest(), before)


class TestSiMode(SiBase):
    """The runtime follows the wrapper: SI armed = no standalone dio_manager, rgi sink helper, status words."""

    def setUp(self):
        super().setUp()
        self.rgi_calls = self.tmp / "rgi.calls"
        self.rgi = self.tmp / "mibr-rgi"
        self.rgi_env = self.tmp / "rgi.env"
        put(self.rgi, "#!/bin/sh\necho \"$*\" >> \"%s\"\necho \"LD_LIBRARY_PATH=$LD_LIBRARY_PATH\" > \"%s\"\nexec sleep 60\n" % (px(self.rgi_calls), px(self.rgi_env)), 0o755)
        self.env.update(WCP_RGI=px(self.rgi), WCP_RGI_ENABLE=px(self.feat / "rgi.on"), WCP_SI_WRAPPER=px(SIW))

    def start(self):
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)
        r = self.run_ctl("start")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def log(self):
        return (self.t / "mibr-wireless.log").read_text()

    def test_armed_starts_the_chain_in_si_mode(self):
        self.start()
        self.assertEqual(self.dio_calls(), ["start --si --addon-dir %s" % px(self.addon)])
        self.assertIn("si mode: armed", self.log())
        st = self.run_ctl("status").stdout
        self.assertIn("si=armed variant=rearm", st)
        self.assertEqual(self.policy()["si_usb_rearm"], "1")

    def test_zoom_marker_follows_altscreen_and_zoom_and_the_runtime(self):
        marker = self.tmp / "zoom-marker"
        self.start()
        self.assertFalse(marker.exists(), "defaults: no marker")
        self.run_ctl("stop")
        self.run_ctl("set", "zoom", "on")
        self.run_ctl("start")
        self.assertFalse(marker.exists(), "zoom alone (altscreen off) never arms")
        self.run_ctl("stop")
        self.run_ctl("set", "altscreen", "on")
        self.run_ctl("start")
        self.assertTrue(marker.exists())
        self.assertEqual(self.policy()["wireless_zoom"], "1")
        self.run_ctl("stop")
        self.assertFalse(marker.exists(), "stop removes the marker this script created")

    def test_zoom_marker_of_somebody_else_is_never_removed(self):
        marker = self.tmp / "zoom-marker"
        put(marker, "")
        self.run_ctl("set", "altscreen", "on")
        self.run_ctl("set", "zoom", "on")
        self.start()
        self.run_ctl("stop")
        self.assertTrue(marker.exists())

    def test_fps_defaults_to_30_validates_and_is_written_for_the_hook_only_while_running(self):
        env = self.tmp / "hook.env"
        self.env["WCP_HOOK_ENV"] = px(env)
        self.assertIn("option.fps=30", self.run_ctl("status").stdout)
        self.assertEqual(self.run_ctl("set", "fps", "45").returncode, 2)
        self.assertEqual(self.run_ctl("set", "fps", "60").returncode, 0)
        self.assertFalse(env.exists(), "set alone never creates the hook file")
        self.start()
        self.assertEqual(env.read_text().splitlines()[-1], "CP_WIRELESS_FPS=60")
        self.run_ctl("set", "fps", "30")
        self.assertEqual(env.read_text().splitlines()[-1], "CP_WIRELESS_FPS=30", "a running runtime takes the change at once")
        self.assertIn("option.fps=30", self.run_ctl("status").stdout)
        self.run_ctl("stop")
        self.assertFalse(env.exists(), "stop removes the file this script created")

    def test_altscreen_on_adds_cp_wireless_alt_to_the_hook_file_only_while_running(self):
        env = self.tmp / "hook.env"
        self.env["WCP_HOOK_ENV"] = px(env)
        # default (altscreen off): the hook file never carries CP_WIRELESS_ALT (experimental stream stays off)
        self.start()
        self.assertNotIn("CP_WIRELESS_ALT", env.read_text())
        # a running runtime takes the request at once, and withdraws it again
        self.assertEqual(self.run_ctl("set", "altscreen", "on").returncode, 0)
        lines = env.read_text().splitlines()
        self.assertIn("CP_WIRELESS_ALT=1", lines)
        self.assertIn("CP_WIRELESS_FPS=30", lines)
        self.assertEqual([l for l in lines if l.startswith("CP_WIRELESS_ALT")], ["CP_WIRELESS_ALT=1"])
        self.run_ctl("set", "altscreen", "off")
        self.assertNotIn("CP_WIRELESS_ALT", env.read_text())
        self.assertIn("CP_WIRELESS_FPS=30", env.read_text())
        # an fps change keeps the request
        self.run_ctl("set", "altscreen", "on")
        self.run_ctl("set", "fps", "60")
        self.assertIn("CP_WIRELESS_ALT=1", env.read_text())
        self.assertIn("CP_WIRELESS_FPS=60", env.read_text())
        self.run_ctl("stop")
        self.assertFalse(env.exists(), "stop removes the file this script created")

    def test_altscreen_on_before_start_is_rendered_at_start_and_never_without_the_request(self):
        env = self.tmp / "hook.env"
        self.env["WCP_HOOK_ENV"] = px(env)
        self.run_ctl("set", "altscreen", "on")
        self.assertFalse(env.exists(), "set alone never creates the hook file")
        self.start()
        self.assertIn("CP_WIRELESS_ALT=1", env.read_text().splitlines())
        self.run_ctl("stop")
        self.assertFalse(env.exists())

    def test_altscreen_never_touches_a_hook_file_of_somebody_else(self):
        env = self.tmp / "hook.env"
        self.env["WCP_HOOK_ENV"] = px(env)
        put(env, "CP_MDNS_MANAGED=1" + NL)
        self.run_ctl("set", "altscreen", "on")
        self.start()
        self.run_ctl("set", "altscreen", "off")
        self.run_ctl("stop")
        self.assertEqual(env.read_text(), "CP_MDNS_MANAGED=1" + NL)

    def test_fps_hook_file_of_somebody_else_is_never_touched(self):
        env = self.tmp / "hook.env"
        self.env["WCP_HOOK_ENV"] = px(env)
        put(env, "CP_MDNS_MANAGED=1" + NL)
        self.run_ctl("set", "fps", "60")
        self.start()
        self.run_ctl("set", "fps", "30")
        self.run_ctl("stop")
        self.assertEqual(env.read_text(), "CP_MDNS_MANAGED=1" + NL)

    def test_fps_never_changes_the_policy_file(self):
        self.start()
        before = self.policy()
        self.run_ctl("set", "fps", "60")
        self.assertEqual(self.policy(), before)

    def test_the_norearm_option_reaches_the_policy_and_the_mode(self):
        self.assertEqual(self.run_ctl("set", "rearm", "off").returncode, 0)
        self.start()
        self.assertEqual(self.policy()["si_usb_rearm"], "0")
        self.assertIn("si=armed variant=norearm", self.run_ctl("status").stdout)

    def test_a_stock_decision_keeps_the_standalone_chain(self):
        self.stock_si.write_bytes(self.stock_si.read_bytes() + b"# other\n")
        self.start()
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])
        self.assertIn("si=stock reason=stock-hash-mismatch", self.run_ctl("status").stdout)

    def test_a_missing_wrapper_means_standalone(self):
        self.env["WCP_SI_WRAPPER"] = px(self.tmp / "no-wrapper")
        self.start()
        self.assertEqual(self.dio_calls(), ["start --addon-dir %s" % px(self.addon)])
        self.assertIn("si=stock reason=no-wrapper", self.run_ctl("status").stdout)

    def test_unlisted_si_files_fail_the_payload_closed(self):
        put(self.addon / "si/extra", "x")
        put(self.addon / "si/norearm/extra", "x")
        self.start()
        self.assertEqual(self.dio_calls(), [])
        self.assertEqual(self.status()["last_error"], "PAYLOAD_UNLISTED_FILE")

    def test_selftest_checks_the_stock_si(self):
        r = self.run_ctl("selftest")
        self.assertIn("ok stock smartphone_integrator matches si.stock.sha256", r.stdout)
        self.assertEqual(r.returncode, 0, r.stdout)
        self.stock_si.write_bytes(b"other")
        r = self.run_ctl("selftest")
        self.assertEqual(r.returncode, 1)
        self.assertIn("FAIL stock smartphone_integrator does not match", r.stdout)

    def test_no_si_payload_is_reported_as_standalone(self):
        import shutil as _sh
        _sh.rmtree(self.addon / "si")
        self.write_manifest()
        r = self.run_ctl("selftest")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("no SI payload", r.stdout)

    def wait_rgi(self):
        for _ in range(60):
            if self.rgi_calls.exists():
                break
            time.sleep(0.1)

    def test_rgi_sink_helper_starts_when_the_kit_is_enabled_and_stops_with_the_runtime(self):
        put(self.feat / "rgi.on", "")
        self.start()
        self.wait_rgi()
        self.assertEqual(self.rgi_calls.read_text().split(), ["--sink"])
        pid = int((self.t / "mibr-wireless-rgi.pid").read_text())
        self.assertIn("rgi-sink=running pid=%d" % pid, self.run_ctl("status").stdout)
        self.run_ctl("stop")
        self.assertFalse((self.t / "mibr-wireless-rgi.pid").exists())
        for _ in range(30):
            if not Path("/proc/%d" % pid).exists():
                break
            time.sleep(0.1)
        else:
            if os.name == "posix" and Path("/proc").exists():
                self.fail("sink helper still running")
        self.assertIn("rgi-sink=stopped", self.run_ctl("status").stdout)

    def test_rgi_sink_helper_gets_the_unit_library_path_without_an_inherited_one(self):
        # SSH / broker environment: no LD_LIBRARY_PATH; libiap2client.so.1 lives in /mnt/app/armle/usr/lib
        put(self.feat / "rgi.on", "")
        self.env.pop("LD_LIBRARY_PATH", None)
        self.start()
        self.wait_rgi()
        for _ in range(30):
            if self.rgi_env.exists() and self.rgi_env.read_text().strip():
                break
            time.sleep(0.1)
        val = self.rgi_env.read_text().strip()
        self.assertIn("/mnt/app/armle/usr/lib", val.split("=", 1)[1].split(":"))
        self.assertTrue(val.startswith("LD_LIBRARY_PATH=/mnt/app/root/lib-target:"), val)
        self.run_ctl("stop")

    def test_rgi_sink_helper_keeps_an_inherited_library_path_behind_the_unit_one(self):
        put(self.feat / "rgi.on", "")
        self.env["LD_LIBRARY_PATH"] = "/x/lib"
        self.start()
        self.wait_rgi()
        for _ in range(30):
            if self.rgi_env.exists() and self.rgi_env.read_text().strip():
                break
            time.sleep(0.1)
        self.assertTrue(self.rgi_env.read_text().strip().endswith(":/x/lib"), self.rgi_env.read_text())
        self.run_ctl("stop")

    def fake_on(self):
        # QNX "on -d CMD...": returns at once, the command runs detached
        on = self.tmp / "on"
        self.on_calls = self.tmp / "on.calls"
        script = ("#!/bin/sh", 'echo "$*" >> "%s"' % px(self.on_calls), "shift", '"$@" </dev/null >/dev/null 2>&1 &', "exit 0", "")
        put(on, "\n".join(script), 0o755)
        self.env["WCP_ON"] = px(on)

    def test_rgi_sink_helper_is_launched_detached_with_on_d_and_names_its_own_pid(self):
        put(self.feat / "rgi.on", "")
        self.fake_on()
        self.start()
        self.wait_rgi()
        calls = [c for c in self.on_calls.read_text().splitlines() if c.endswith("rgi-run")]
        self.assertEqual(len(calls), 1, calls)
        self.assertTrue(calls[0].startswith("-d "), calls)
        self.assertEqual(self.rgi_calls.read_text().split(), ["--sink"])
        pid = int((self.t / "mibr-wireless-rgi.pid").read_text())
        self.assertIn("rgi-sink=running pid=%d" % pid, self.run_ctl("status").stdout)
        self.assertIn("rgi sink: started pid=%d" % pid, self.log())
        self.run_ctl("stop")

    def test_rgi_sink_failed_launch_is_logged(self):
        put(self.feat / "rgi.on", "")
        put(self.rgi, "#!/bin/sh\nexit 1\n", 0o755)   # helper dies at once, like the beta5 car run
        self.start()
        self.assertIn("rgi sink: start failed", self.log())

    def test_the_watcher_restarts_a_dead_rgi_helper_while_the_chain_lives_and_not_after_stop(self):
        put(self.feat / "rgi.on", "")
        self.env.update(WCP_PFW_INTERVAL="1", WCP_STATUS_INTERVAL="1", WCP_RGI_RESPAWN_MIN="1")
        self.start()
        self.wait_rgi()
        pidf = self.t / "mibr-wireless-rgi.pid"
        pid1 = int(pidf.read_text())
        holder = subprocess.Popen([BASH, "-c", "sleep 120 & echo $!; wait"], stdout=subprocess.PIPE, text=True)
        self.addCleanup(holder.kill)
        put(self.t / "mibr-wireless-dio.pid", "%d\n" % int(holder.stdout.readline()))
        subprocess.run([BASH, "-c", "kill -9 %d" % pid1], capture_output=True)
        def respawned():
            try:
                p = int(pidf.read_text())
            except (OSError, ValueError):
                return False
            return p != pid1 and Path("/proc/%d" % p).exists() if os.name == "posix" and Path("/proc").exists() else p != pid1
        self.assertTrue(self.wait_for(respawned, 40), self.log())
        self.assertIn("helper not running while the chain lives, restarting", self.log())
        self.run_ctl("stop")
        self.assertFalse(pidf.exists())
        time.sleep(3)
        self.assertFalse(pidf.exists())

    def wait_for(self, cond, secs=20):
        end = time.time() + secs
        while time.time() < end:
            if cond():
                return True
            time.sleep(0.2)
        return cond()

    def test_rgi_sink_helper_is_not_started_without_the_kit_or_the_binary(self):
        self.start()
        self.assertFalse(self.rgi_calls.exists())
        self.assertIn("rgi sink: not started", self.log())
        put(self.feat / "rgi.on", "")
        self.rgi.unlink()
        self.run_ctl("stop")
        self.start()
        self.assertIn("rgi sink: not started", self.log())

    def test_rgi_sink_helper_runs_once_and_foreign_helpers_are_left_alone(self):
        put(self.feat / "rgi.on", "")
        self.start()
        self.wait_rgi()
        self.run_ctl("start")
        time.sleep(0.5)
        self.assertEqual(self.rgi_calls.read_text().split(), ["--sink"])
        self.assertIn("rgi sink: already running", self.log())
        # a pid file this module did not write for a live process of another name is not signalled
        self.run_ctl("stop")
        victim = subprocess.Popen(["sleep", "30"])
        self.addCleanup(victim.kill)
        put(self.t / "mibr-wireless-rgi.pid", "%d\n" % victim.pid)
        # the process table answers with the real image name: it is not mibr-rgi, so it is not ours to stop
        put(self.stubs / "pidin", "#!/bin/sh\necho \"  $2 1 /usr/bin/sleep\"\nexit 0\n", 0o755)
        self.run_ctl("stop")
        time.sleep(0.3)
        self.assertIsNone(victim.poll())


FAKE_UAPUTL = """#!/bin/sh
d="$FAKE_UAP"
echo "$*" >> "$d/calls"
[ "$1" = -i ] && shift 2
case "$1" in
sys_config) echo "BSS status = $(cat $d/bss)"; echo "Primary channel = $(cat $d/chan)"; exit 0 ;;
sys_cfg_channel) [ "$(cat $d/bss)" = stopped ] || { echo busy; exit 1; }; echo "$2" > "$d/chan"; exit 0 ;;
bss_start) echo started > "$d/bss"; exit 0 ;;
bss_stop) echo stopped > "$d/bss"; exit 0 ;;
esac
echo "Querying custom IE successful"
exit 0
"""
FAKE_IFCONFIG = """#!/bin/sh
cat "$FAKE_UAP/ifconfig.$1" 2>/dev/null
exit 0
"""
CLIENT_ON = "mlan0: flags=8843<UP>\n\tstatus: active\n\tssid Home\n\tbssid 6c:63:f8:16:2a:ce chan %d\n"
CLIENT_OFF = "mlan0: flags=8843<UP>\n\tstatus: no carrier\n"


class TestUapFollow(Base):
    """Option "follow": uap0 follows the channel of the mlan0 client. Fake uaputl (state in files) and ifconfig."""
    def setUp(self):
        super().setUp()
        self.make_payload()
        self.fu = self.tmp / "fakeuap"
        self.fu.mkdir()
        self.uap(bss="stopped", chan=11)
        self.client(None)
        put(self.stubs / "uaputl", FAKE_UAPUTL, 0o755)
        put(self.stubs / "ifconfig", FAKE_IFCONFIG, 0o755)
        self.env.update(WCP_UAPUTL=px(self.stubs / "uaputl"), WCP_IFCONFIG=px(self.stubs / "ifconfig"),
                        FAKE_UAP=px(self.fu), WCP_PFW_INTERVAL="1", WCP_AWK=px(Path(AWK)))
        self.addCleanup(self.kill_watcher)

    def kill_watcher(self):
        for name in ("mibr-wireless-statuswatch.pid", "mibr-wireless-pfwatch.pid"):
            try:
                pid = int((self.t / name).read_text().split()[0])
            except (OSError, ValueError, IndexError):
                continue
            subprocess.run([BASH, "-c", "kill -9 %d 2>/dev/null; :" % pid], capture_output=True)

    def uap(self, bss=None, chan=None):
        if bss:
            put(self.fu / "bss", bss + NL)
        if chan:
            put(self.fu / "chan", "%d" % chan + NL)

    def client(self, chan):
        put(self.fu / "ifconfig.mlan0", CLIENT_OFF if chan is None else CLIENT_ON % chan)

    def uap_state(self):
        return ((self.fu / "bss").read_text().strip(), (self.fu / "chan").read_text().strip())

    def writes(self):
        f = self.fu / "calls"
        calls = f.read_text().splitlines() if f.exists() else []
        return [c.replace("-i uap0 ", "") for c in calls if "sys_config" not in c]

    def ap_env(self):
        return (self.persist / "ap.env").read_text()

    def log(self):
        f = self.t / "mibr-wireless.log"
        return f.read_text() if f.exists() else ""

    def start_now(self):
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)
        r = self.run_ctl("start")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def wait_for(self, cond, secs=20):
        end = time.time() + secs
        while time.time() < end:
            if cond():
                return True
            time.sleep(0.2)
        return cond()

    def test_active_client_moves_a_stopped_bss_to_its_channel_and_tells_the_phone(self):
        self.client(6)
        self.start_now()
        self.assertEqual(self.writes(), ["sys_cfg_channel 6", "bss_start"])
        self.assertEqual(self.uap_state(), ("started", "6"))
        self.assertIn("CP_CHANNEL=6" + NL, self.ap_env())
        self.assertNotIn("CP_CHANNEL=11", self.ap_env())
        self.assertIn("CP_PASSPHRASE=auto-pass-9" + NL, self.ap_env())
        self.assertNotIn("auto-pass-9", self.log())
        self.assertIn("uap-follow=changed", self.run_ctl("status").stdout)
        self.assertEqual(self.policy()["wifi_follow_client"], "1")

    def test_a_running_bss_on_another_channel_is_stopped_moved_and_started(self):
        self.uap(bss="started", chan=11)
        self.client(6)
        self.start_now()
        self.assertEqual(self.writes(), ["bss_stop", "sys_cfg_channel 6", "bss_start"])
        self.assertEqual(self.uap_state(), ("started", "6"))

    def test_a_correct_uap_is_not_touched(self):
        self.uap(bss="started", chan=6)
        self.client(6)
        self.start_now()
        self.assertEqual(self.writes(), [])
        self.assertIn("CP_CHANNEL=6" + NL, self.ap_env())

    def test_without_a_client_the_bss_is_started_on_the_configured_channel(self):
        self.start_now()
        self.assertEqual(self.writes(), ["bss_start"])
        self.assertEqual(self.uap_state(), ("started", "11"))
        self.assertIn("CP_CHANNEL=11" + NL, self.ap_env())

    def test_without_a_client_a_wrong_channel_is_set_to_the_configured_one(self):
        self.uap(bss="started", chan=6)
        self.start_now()
        self.assertEqual(self.writes(), ["bss_stop", "sys_cfg_channel 11", "bss_start"])

    def test_option_off_changes_nothing(self):
        self.client(6)
        self.assertEqual(self.run_ctl("set", "follow", "off").returncode, 0)
        self.start_now()
        self.assertEqual(self.writes(), [])
        self.assertEqual(self.uap_state(), ("stopped", "11"))
        self.assertIn("CP_CHANNEL=11" + NL, self.ap_env())
        self.assertEqual(self.policy()["wifi_follow_client"], "0")
        self.assertIn("uap-follow=untouched", self.run_ctl("status").stdout)

    def test_stop_puts_the_previous_uap_state_back(self):
        self.client(6)
        self.start_now()
        self.assertEqual(self.uap_state(), ("started", "6"))
        self.run_ctl("stop")
        self.assertEqual(self.uap_state(), ("stopped", "11"))
        self.assertFalse((self.t / "mibr-wireless-uap.saved").exists())
        self.assertIn("uap-follow=untouched", self.run_ctl("status").stdout)

    def test_off_restores_a_started_bss_on_its_old_channel(self):
        self.uap(bss="started", chan=11)
        self.client(6)
        self.start_now()
        self.assertEqual(self.run_ctl("off").returncode, 0)
        self.assertEqual(self.uap_state(), ("started", "11"))

    def test_stop_without_a_change_makes_no_uaputl_call(self):
        self.run_ctl("stop")
        self.assertEqual(self.writes(), [])

    def test_a_5ghz_client_leaves_the_uap_alone_and_says_so(self):
        self.client(36)
        self.start_now()
        self.assertEqual(self.writes(), [])
        self.assertIn("5 GHz", self.log())
        self.assertIn("CP_CHANNEL=11" + NL, self.ap_env())

    def test_cp_manual_disables_the_feature(self):
        put(self.tmp / "autoconf.manual", "1" + NL)
        self.client(6)
        self.start_now()
        self.assertEqual(self.writes(), [])
        self.assertIn("CP_CHANNEL=11" + NL, self.ap_env())

    def test_ap_env_lines_survive_unchanged_and_private(self):
        put(self.tmp / "autoconf.raw", "1" + NL)
        self.client(6)
        self.start_now()
        env = self.ap_env()
        self.assertIn("CP_RAW=x\\y\\tz" + NL, env)
        self.assertIn("CP_SSID='Car WLAN'" + NL, env)
        if os.name == "posix":
            self.assertEqual((self.persist / "ap.env").stat().st_mode & 0o777, 0o600)

    def test_a_pending_wifi_marker_defers_the_change(self):
        self.client(6)
        holder = subprocess.Popen([BASH, "-c", "sleep 60 & echo $!; wait"], stdout=subprocess.PIPE, text=True)
        self.addCleanup(holder.kill)
        pid = int(holder.stdout.readline())
        put(self.t / "carplay_wifi_control.pending", "uaputl pending, daemon pid=%d; recover HU before clearing" % pid + NL)
        self.start_now()
        self.assertEqual(self.writes(), [])
        self.assertIn("wifi control marker present", self.log())

    def test_the_watcher_follows_a_client_that_appears_later_and_restarts_the_chain(self):
        self.start_now()
        self.assertEqual(self.uap_state(), ("started", "11"))
        n = len(self.dio_calls())
        self.client(6)
        self.assertTrue(self.wait_for(lambda: self.uap_state() == ("started", "6") and "CP_CHANNEL=6" in self.ap_env()), self.log())
        self.assertTrue(self.wait_for(lambda: len(self.dio_calls()) >= n + 2), self.dio_calls())
        self.assertEqual(self.dio_calls()[n][:4], "stop")
        self.assertEqual(self.dio_calls()[n + 1][:5], "start")

    def test_the_watcher_changes_nothing_while_a_session_is_connected(self):
        self.start_now()
        n = len(self.dio_calls())
        # the status file follows the chain log (status_sync): a streaming generation means connected
        with open(self.t / "mibr-wireless-dio.log", "a", encoding="utf-8", newline="") as f:
            f.write("[wireless-recovery] generation 1: Streaming" + NL)
        self.client(6)
        time.sleep(3.5)
        self.assertEqual(self.uap_state(), ("started", "11"))
        self.assertEqual(len(self.dio_calls()), n)
        self.assertIn("CP_CHANNEL=11", self.ap_env())


class TestStatusSync(Base):
    """The payload daemon only logs; the watcher turns its session lines into the status file the menu reads."""
    def setUp(self):
        super().setUp()
        self.make_payload()
        self.env.update(WCP_AWK=px(Path(AWK)), WCP_PFW_INTERVAL="1", WCP_STATUS_INTERVAL="1")
        self.addCleanup(self.kill_watcher)
        self.diolog = self.t / "mibr-wireless-dio.log"

    def kill_watcher(self):
        # beta8: the status writer is its own detached loop (statuswatch pid file) next to the pf-watch loop
        for name in ("mibr-wireless-statuswatch.pid", "mibr-wireless-pfwatch.pid"):
            f = self.t / name
            try:
                pid = int(f.read_text().split()[0])
            except (OSError, ValueError, IndexError):
                continue
            subprocess.run([BASH, "-c", "kill -9 %d 2>/dev/null; :" % pid], capture_output=True)

    def start_now(self):
        put(self.feat / "wireless.conf", "MIBR_WIRELESS/1" + NL + "revision=1" + NL + "value=on" + NL)
        self.assertEqual(self.run_ctl("reconcile").returncode, 0)
        r = self.run_ctl("start")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def log_add(self, *lines):
        with open(self.diolog, "a", encoding="utf-8", newline="") as f:
            f.write("".join(l + NL for l in lines))

    def wait_state(self, state, secs=15):
        end = time.time() + secs
        while time.time() < end:
            try:
                if self.status()["state"] == state:
                    return True
            except OSError:
                pass
            time.sleep(0.2)
        return False

    def test_streaming_generation_becomes_connected_with_phone_and_channel(self):
        self.start_now()
        self.assertEqual(self.status()["state"], "starting")
        put(self.persist / "wireless_peer_names.conf", "bt:17:68:25:CC:C3:F8	Mathias iPhone" + NL)
        self.log_add("[iap2] replying 0x5703 WiFi config (ch=6)",
                     "[bridge] disconnecting BT RFCOMM gen=1 peer=bt:17:68:25:CC:C3:F8 (Wi-Fi iAPChannel authenticated + Streaming)",
                     "[wireless-recovery] generation 5: Streaming")
        self.assertTrue(self.wait_state("connected"), self.status())
        st = self.status()
        self.assertEqual((st["phase"], st["phone"], st["channel"]), ("streaming", "Mathias iPhone", "6"))
        self.assertEqual(st["receiver_pid"], (self.t / "mibr-wireless-dio.pid").read_text().strip())

    def test_altscreen_status_file_is_a_second_witness_for_streaming(self):
        # beta10.1: the hybrid chain may log no "generation N: Streaming" line; a fresh library status with command_ready=1 and
        # config_valid=1 then means connected/streaming. A file that is not rewritten between two ticks does not count.
        g2 = self.t / "g2.status"
        self.env["WCP_G2_STATUS"] = px(g2)
        self.start_now()
        self.assertEqual(self.status()["state"], "starting")
        put(g2, "gen2=1" + NL + "control_session=7" + NL + "command_ready=1" + NL + "config_valid=1" + NL)
        self.assertTrue(self.wait_state("connected"), self.status())
        self.assertEqual(self.status()["phase"], "streaming")
        # stale: no rewrite any more -> back to the log evidence (none -> starting)
        self.assertTrue(self.wait_state("starting", 20), self.status())

    def test_status_follows_the_log_without_any_awk(self):
        # beta5 car: file stayed starting/bluetooth while the log held "generation 3: Streaming"; no dependency on awk now
        self.env["WCP_AWK"] = px(self.tmp / "no-awk")
        self.start_now()
        self.log_add("[iap-tunnel] authenticated gen=0x40000001; subscribing NowPlaying/Telephony/Power (RGD/PASCD via hook)",
                     "[wireless-recovery] generation 3: Streaming",
                     "[bridge] disconnecting BT RFCOMM gen=3 peer=bt:17:68:25:CC:C3:F8 (Wi-Fi iAPChannel authenticated + Streaming)")
        self.assertTrue(self.wait_state("connected"), self.status())
        self.assertEqual(self.status()["phase"], "streaming")
        self.assertIn("status: starting -> connected (streaming)", (self.t / "mibr-wireless.log").read_text())

    def test_status_real_car_log_of_2026_12_09_and_no_fallback_after_rfcomm_disconnect(self):
        # beta10 car test: these exact dio-log lines were written while the file stayed starting/bluetooth
        self.start_now()
        self.log_add('[bridge] RFCOMM connected gen=1 peer=Some("bt:17:68:25:CC:C3:F8")',
                     "[iap2] replying 0x5703 WiFi config (ch=11)",
                     "[bridge] iAP2 marker received from RFCOMM",
                     "[wireless-recovery] generation 3: Streaming",
                     "[bridge] disconnecting BT RFCOMM gen=3 peer=bt:17:68:25:CC:C3:F8 (Wi-Fi iAPChannel authenticated + Streaming)",
                     "[bridge] RFCOMM disconnected gen=3")
        self.assertTrue(self.wait_state("connected"), self.status())
        st = self.status()
        self.assertEqual(st["phase"], "streaming")
        self.assertEqual(st.get("channel"), "11")
        self.assertNotIn("17:68:25:CC:C3:F8", str(st))   # the full address never reaches the status file
        time.sleep(3)
        self.assertEqual(self.status()["state"], "connected")

    def test_status_survives_a_broken_awk_binary(self):
        bad = self.tmp / "bad-awk"
        put(bad, "#!/bin/sh\nexit 2\n", 0o755)
        self.env["WCP_AWK"] = px(bad)
        self.start_now()
        self.log_add("[wireless-recovery] generation 3: Streaming")
        self.assertTrue(self.wait_state("connected"), self.status())

    def test_unnamed_phone_shows_only_the_last_address_bytes(self):
        self.start_now()
        self.log_add("[bridge] disconnecting BT RFCOMM gen=1 peer=bt:17:68:25:CC:C3:F8 (x)",
                     "[wireless-recovery] generation 1: Streaming")
        self.assertTrue(self.wait_state("connected"))
        self.assertEqual(self.status()["phone"], "iPhone ..C3:F8")

    def test_session_end_goes_back_to_ready_and_stages_map(self):
        self.start_now()
        self.log_add("[wifi-ie] uap0 BSS started; WMM/TX power attempted and wireless ready")
        self.assertTrue(self.wait_state("ready"))
        self.log_add("[iap-tunnel] authenticated gen=0x40000001; subscribing")
        self.assertTrue(self.wait_state("starting"))
        self.assertEqual(self.status()["phase"], "iap2")
        self.log_add("[wireless-recovery] generation 2: Streaming")
        self.assertTrue(self.wait_state("connected"))
        self.log_add("[wireless-recovery] generation 2: Ended")
        self.assertTrue(self.wait_state("ready"))
        st = self.status()
        self.assertEqual((st["phone"], st["channel"]), ("", ""))

    def test_file_stays_fresh_and_a_dead_chain_is_an_error_that_recovers(self):
        self.start_now()
        f = self.t / "mibr-wireless.status"
        m0 = f.stat().st_mtime
        time.sleep(2.5)
        self.assertGreater(f.stat().st_mtime, m0)
        (self.t / "mibr-wireless-dio.pid").write_text("999999" + NL)
        self.assertTrue(self.wait_state("error"))
        self.assertEqual(self.status()["last_error"], "DIO_STOPPED")
        sp = subprocess.Popen([BASH, "-c", "sleep 30"])
        self.addCleanup(sp.kill)
        (self.t / "mibr-wireless-dio.pid").write_text("%d" % sp.pid + NL)
        self.assertTrue(self.wait_state("starting"))

    def test_stopped_is_final_and_an_old_run_log_is_not_read(self):
        self.t.mkdir(parents=True, exist_ok=True)
        self.log_add("[wireless-recovery] generation 9: Streaming")
        self.start_now()
        time.sleep(2.5)
        self.assertEqual(self.status()["state"], "starting")
        self.assertTrue((self.t / "mibr-wireless-dio.log.prev").exists())
        self.assertEqual(self.run_ctl("stop").returncode, 0)
        time.sleep(2.5)
        self.assertEqual(self.status()["state"], "stopped")


class TestScriptHygiene(unittest.TestCase):
    def test_scripts_use_no_external_printf_or_gnu_only_calls(self):
        for script in (CTL, BTW, SIW):
            text = script.read_text(encoding="utf-8").replace("\n", " ")
            for banned in ("printf ", " sed ", " tr ", " sha256sum ", "$(sha256sum", "date +", "readlink", "xargs", "mktemp"):
                self.assertNotIn(banned, text, "%s uses %s" % (script.name, banned.strip()))

    def test_scripts_start_with_the_target_shebang(self):
        for script in (CTL, BTW, SIW):
            self.assertTrue(script.read_text(encoding="utf-8").startswith("#!/bin/ksh\n"))


class TestBeta9WatchLoopAndSiChain(Base):
    def test_no_background_sleep_with_wait_anywhere(self):
        # car 2026-12: "sleep N & _sp=$!; wait $_sp" hung the status-watch loop on QNX (SIGSUSPEND, no child)
        text = CTL.read_text(encoding="utf-8")
        self.assertNotIn('sleep "$SW_INT" &', text)
        for n, line in enumerate(text.splitlines(), 1):
            code = line.split("#", 1)[0]
            self.assertFalse(code.strip().startswith("wait ") or "; wait " in code or "&& wait " in code, "wait in line %d: %s" % (n, line))
        self.assertIn('sleep "$SW_INT"\n', text)

    def test_status_watch_logs_state_changes_and_a_heartbeat(self):
        self.make_payload()
        self.arm_switch()
        self.env.update(WCP_STATUS_INTERVAL="1", WCP_PFW_INTERVAL="1")
        put(self.t / "mibr-wireless.status", "state=starting" + NL + "phase=bluetooth" + NL)
        e = dict(self.env)
        p = subprocess.Popen([BASH, px(CTL), "status-watch"], env=e, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            log = self.t / "mibr-wireless.log"
            end = time.time() + 15
            while time.time() < end and not (log.exists() and "status-watch: state=" in log.read_text()):
                time.sleep(0.3)
            self.assertIn("status-watch: running", log.read_text())
            self.assertIn("status-watch: state=", log.read_text())
        finally:
            p.kill()

    PIDIN_LIST = ("     pid tid name               prio STATE       Blocked\n"
                  "  6635660   1 apps/dio_manager    10r SIGSUSPEND\n"
                  "  6635660   2 apps/dio_manager    10r RECEIVE     1\n")
    PIDIN_MEM_HOOK = ("     pid tid name               prio STATE       code  data        stack\n"
                      "6635660   1 apps/dio_manager    10r SIGSUSPEND  12K  400K(8M)   16K(4M)\n"
                      "    ldqnx.so.2  @b0300000    1M   20K\n"
                      "    libcarplay_hook.so @b0500000   44K  4K\n")
    PIDIN_MEM_PLAIN = PIDIN_MEM_HOOK.replace("    libcarplay_hook.so @b0500000   44K  4K\n", "")

    def pidin_stub(self, listing, mem):
        """Captured-style pidin: 'pidin -p dio_manager' lists the process, 'pidin -p <pid> mem' the mappings (mem None = unusable)."""
        put(self.tmp / "pidin.list", listing)
        put(self.tmp / "pidin.mem", mem or "")
        put(self.stubs / "pidin", '#!/bin/sh\nif [ "$3" = mem ]; then cat "%s/pidin.mem"; else cat "%s/pidin.list"; fi\nexit 0\n'
            % (px(self.tmp), px(self.tmp)), 0o755)

    def si_env(self, mode):
        wrap = self.tmp / "si-wrap.ksh"
        put(wrap, '#!/bin/sh\necho "%s"\n' % mode, 0o755)
        self.env.update(WCP_SI_WRAPPER=px(wrap))

    def test_dio_running_in_si_mode_looks_for_the_hook_in_the_child_memory_map(self):
        self.make_payload()
        put(self.t / "mibr-wireless-dio.pid", "3666046" + NL)  # dead pid, as on the car
        self.si_env("armed rearm")
        self.pidin_stub("", None)
        self.assertIn("dio=stopped", self.run_ctl("status").stdout)   # no dio_manager at all
        self.pidin_stub(self.PIDIN_LIST, self.PIDIN_MEM_PLAIN)
        self.assertIn("dio=stopped", self.run_ctl("status").stdout)   # a foreign dio_manager without the hook
        self.pidin_stub(self.PIDIN_LIST, self.PIDIN_MEM_HOOK)
        self.assertIn("dio=running", self.run_ctl("status").stdout)   # the wireless child
        self.pidin_stub(self.PIDIN_LIST, None)
        self.assertIn("dio=running", self.run_ctl("status").stdout)   # mem unavailable: a living dio_manager counts
        self.si_env("stock no")                                       # stock mode: the stale pid file alone is stopped
        self.assertIn("dio=stopped", self.run_ctl("status").stdout)

# beta10.3 (F3): the suite above runs under bash, where "|" in ${v%%|*} is a literal. On the unit (pdksh-like ksh) it is an alternation and
# emptied every variable of status_sync, so the file said starting/bluetooth during a streaming session and the follow guard never fired.
# The status and follow tests therefore run once more under every ksh flavour that is installed (mksh, ksh/ksh93); a missing shell skips.
def _under(shell_name, base):
    path = shutil.which(shell_name)
    cls = type("%s_%s" % (base.__name__, shell_name), (base,), {"SHELL": path})
    return unittest.skipUnless(path, "%s not installed" % shell_name)(cls)


TestStatusSyncMksh = _under("mksh", TestStatusSync)
TestStatusSyncKsh = _under("ksh", TestStatusSync)
TestUapFollowMksh = _under("mksh", TestUapFollow)
TestUapFollowKsh = _under("ksh", TestUapFollow)


class TestNoUnquotedPipePattern(unittest.TestCase):
    def test_no_pipe_inside_a_parameter_expansion_pattern(self):
        # the same class of bug anywhere in the shipped shell scripts: an unquoted | in ${v%|#...pattern}
        import re
        bad = []
        for f in sorted(ROOT_FOR_SCAN.rglob("*.ksh")) + sorted(ROOT_FOR_SCAN.rglob("*.sh")):
            text = f.read_text(encoding="utf-8", errors="replace")
            for n, line in enumerate(text.splitlines(), 1):
                for m in re.finditer(r'\$\{[A-Za-z_0-9]+(?:%%?|##?)([^}]*)\}', line):
                    pat = m.group(1)
                    if "|" in re.sub(r"\"[^\"]*\"|'[^']*'", "", pat):
                        bad.append("%s:%d: %s" % (f.name, n, m.group(0)))
        self.assertEqual(bad, [])


if __name__ == "__main__":
    unittest.main()
