"""Host tests of modules/wireless/runtime/*.ksh (wireless CarPlay add-on control scripts).

All unit commands (pfctl, ifconfig, pidin, on, mount, dmdt) and the opaque binaries are stubs; the
scripts are driven through their WCP_* path overrides. Run: python -B tests/wireless/test_wireless_runtime.py
"""
import hashlib
import os
import shutil
import stat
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


def preload_is_fatal():
    """Some hosts (msys/cygwin) abort every program when LD_PRELOAD names an unloadable file."""
    e = dict(os.environ, LD_PRELOAD="/nonexistent/mibr-wcp-test.so")
    return subprocess.run([BASH, "-c", "exit 0"], env=e, capture_output=True).returncode != 0


PRELOAD_FATAL = bool(BASH) and preload_is_fatal()


needs_preload_host = unittest.skipIf(PRELOAD_FATAL, "host shell cannot run programs under a dummy LD_PRELOAD (run on Linux/CI)")


def px(path):
    """Path as the (msys/cygwin) bash sees it; keeps drive colons out of LD_PRELOAD-like lists."""
    p = Path(path).as_posix()
    if len(p) > 2 and p[1] == ":":
        p = "/" + p[0].lower() + p[2:]
    return p

STOCK_MLAN0 = """wlan_if = "uap0"
nat pass on mlan0 all tagged WLAN -> (mlan0)
pass in quick on mlan0 proto tcp from any to (mlan0) port 22
pass in quick on $wlan_if proto tcp from any to ($wlan_if) port 22
block in quick on $wlan_if from any to ($wlan_if)
pass all
"""
MARK = "from (uap0:network) to (uap0) port = 5000"
IFC_UAP = ("uap0: flags=8843<UP,BROADCAST,RUNNING,SIMPLEX,MULTICAST> mtu 1500\n"
           "\tinet 10.173.189.1 netmask 0xffffff00\n\tieee80211: ssid TESTAP chan 9 bssid 00:11:22:33:44:55\n")


def sh_script(body):
    return "#!/bin/sh\n" + body


class Box:
    def __init__(self, tmp):
        self.tmp = tmp
        d = {n: tmp / n for n in ("root", "persist", "ota", "shm", "t", "etc", "stubs", "out", "sd", "cpm", "ramdisk")}
        d["feat"] = tmp / "mibr" / "config" / "features"
        d["feat"].mkdir(parents=True)
        for p in d.values():
            p.mkdir(exist_ok=True)
        (d["root"] / "config").mkdir()
        self.d = d
        self.write_stubs()
        self.base_env = dict(
            os.environ,
            PATH=px(d["stubs"]) + os.pathsep + os.environ["PATH"],
            WCP_ADDON_ROOT=px(d["root"]), WCP_BIN=px(RT), MIBR_ROOT=px(tmp / "mibr"),
            WCP_FEATURES=px(d["feat"]), WCP_PERSIST=px(d["persist"]), WCP_OTA=px(d["ota"]),
            WCP_SHM=px(d["shm"]), WCP_CARPLAYMAPS=px(d["cpm"]), WCP_RAMDISK=px(d["ramdisk"]), WCP_TMP=px(d["t"]), WCP_PF_ETC=px(d["etc"]),
            WCP_PFCTL=px(d["stubs"] / "pfctl"), WCP_IFCONFIG=px(d["stubs"] / "ifconfig"),
            WCP_ON=px(d["stubs"] / "on"), WCP_DMDT=px(d["stubs"] / "dmdt"),
            WCP_SHELL=BASH, WCP_NOMOUNT="1", WCP_SETTLE="0", WCP_UAP_NAP="0", WCP_KILLWAIT="3",
            WCP_PFWATCH_TICK="0", WCP_CHANSYNC_NAP="0", WCP_UAPUTL_CFG=px(d["t"] / "uaputl.cfg"),
            WCP_STOCK_BTSTACK=px(d["out"] / "btstack"), WCP_LIBBTWCP=px(d["ota"] / "libbtwcp.so"),
            WCP_BRIDGE=px(d["out"] / "mibr-wcp-alt-bridge"), WCP_DATA=px(d["persist"] / "wcp"),
            OUT=px(d["out"]), STUB=px(d["stubs"]))
        self.base_env.pop("LD_PRELOAD", None)
        self.base_env.pop("BTWCP_PRESENT", None)
        (d["etc"] / "pf.mlan0.conf").write_text(STOCK_MLAN0)
        (d["stubs"] / "nat.txt").write_text("nat pass on mlan0 all tagged WLAN -> (mlan0)\n")
        (d["stubs"] / "ifc_uap0").write_text(IFC_UAP)
        (d["stubs"] / "ifc_mlan0").write_text("mlan0: flags=8843<UP,RUNNING>\n\tstatus: active\n")
        (d["stubs"] / "pidin_names").write_text("wcp_receiver wcp_video mibr-wcp-alt-bridge\n")
        for n in ("calls", "mounts", "dmdt.calls"):
            (d["stubs"] / n).write_text("")

    def write_stubs(self):
        s = self.d["stubs"]
        def put(name, body):
            p = s / name
            p.write_text(sh_script(body))
            p.chmod(p.stat().st_mode | stat.S_IEXEC)
        put("pfctl", r'''echo "$*" >> $STUB/calls
case "$*" in
  "-s nat") cat $STUB/nat.txt ;;
  "-s rules")
     if [ -f $STUB/loaded ] && grep -q '^pass in quick on uap0 proto tcp' $STUB/loaded; then
        echo "pass in quick on uap0 proto tcp from (uap0:network) to (uap0) port = 5000 keep state"
     fi
     echo "block in quick on uap0 from any to (uap0)" ;;
  "-n -f "*) [ -f $STUB/syntax_fail ] && exit 1; exit 0 ;;
  "-f "*) [ -f $STUB/load_fail ] && exit 1; cp "$2" $STUB/loaded; echo "$2" > $STUB/loaded.src ;;
esac
exit 0
''')
        put("ifconfig", r'''case "$1" in uap0) [ -f $STUB/uap_down ] || cat $STUB/ifc_uap0 ;; mlan0) cat $STUB/ifc_mlan0 ;; esac
exit 0
''')
        put("pidin", 'cat $STUB/pidin_names\n')
        put("on", 'echo "$*" >> $STUB/on.calls\nshift\n"$@" </dev/null >/dev/null 2>&1 &\nexit 0\n')
        put("mount", 'echo "$*" >> $STUB/mounts\nexit 0\n')
        put("dmdt", 'echo "$*" >> $STUB/dmdt.calls\nexit 0\n')

    def fake_binary(self, path, name, sleep=True):
        p = Path(path)
        p.write_text(sh_script(
            '{ echo "LD_PRELOAD=$LD_PRELOAD"; echo "FEED=$WCP_ALT_FEED_PORT"; echo "ALTW=$WCP_ALT_W"; echo "ALTH=$WCP_ALT_H";\n'
            '  echo "DMDT=$WCP_VIDEO_DMDT"; echo "LOGPATH=$WCP_LOG_PATH"; echo "FPS=$WCP_FPS"; echo "W=$WCP_WIDTH";\n'
            '  echo "LLP=$LD_LIBRARY_PATH"; echo "EXTRA=$V75_TEST"; echo "ARGS=$*"; echo "DATA=$WCP_DATA"; } > $OUT/%s.env\nexec sleep 60\n' % name))
        p.chmod(p.stat().st_mode | stat.S_IEXEC)

    def install_opaque(self, bridge=False):
        o = self.d["cpm"]
        self.fake_binary(o / "wireless-receiver-exec", "receiver")
        self.fake_binary(o / "wireless-video-exec", "video")
        (o / "wcp_receiver").write_bytes(b"RECV")
        (o / "wcp_video_stock").write_bytes(b"VIDEO")
        (o / "libomonob-wireless-maps.so").write_bytes(b"MAPS")
        (o / "libv75-transport.so").write_bytes(b"TRANSPORT")
        (self.d["ota"] / "libbtwcp.so").write_bytes(b"BTWCP")
        if bridge:
            self.fake_binary(self.d["out"] / "mibr-wcp-alt-bridge", "bridge")

    def run(self, script, *args, env=None, timeout=30):
        e = dict(self.base_env)
        e.update(env or {})
        out = self.d["out"] / "run.out"
        with open(out, "w") as fh:
            p = subprocess.run([BASH, str(RT / script), *args], stdout=fh, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                               env=e, timeout=timeout)
        return p.returncode, out.read_text()

    def calls(self):
        return (self.d["stubs"] / "calls").read_text().splitlines()

    def marker(self, value=1, name="mibr-wireless.enabled"):
        (self.d["feat"] / name).write_text("%s\n" % value)

    def switch(self, value, rev=1, magic="MIBR_WIRELESS/1"):
        """The menu switch file (broker durable-switch format) as the menu writes it."""
        (self.d["feat"] / "wireless.conf").write_text("%s\nrevision=%d\nvalue=%s\n" % (magic, rev, value))

    def wait_file(self, path, n=60):
        for _ in range(n):
            if Path(path).exists() and Path(path).stat().st_size > 0:
                return True
            time.sleep(0.1)
        return False

    def pid_alive(self, pidfile):
        self.wait_file(pidfile, 30)  # background scripts publish their pid file a moment after start
        try:
            pid = Path(pidfile).read_text().split()[0]
        except (OSError, IndexError):
            return False
        return subprocess.run([BASH, "-c", "kill -0 %s" % pid], capture_output=True).returncode == 0

    def env_of(self, name):
        f = self.d["out"] / (name + ".env")
        self.assertTrue(self.wait_file(f), name + " did not start")
        return dict(l.split("=", 1) for l in f.read_text().splitlines() if "=" in l)

    assertTrue = unittest.TestCase.assertTrue


class Base(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.b = Box(Path(self._td.name))
        self.b.assertTrue = self.assertTrue
        self.d = self.b.d

    def tearDown(self):
        try:
            self.b.run("mibr-wireless.ksh", "stop")
        except Exception:
            pass
        for pf in self.d["t"].glob("*.pid"):
            try:
                subprocess.run([BASH, "-c", "kill -9 %s" % pf.read_text().split()[0]], capture_output=True)
            except (OSError, IndexError):
                pass
        subprocess.run([BASH, "-c", "kill $(cat %s/*.pid 2>/dev/null) 2>/dev/null" % px(self.d["t"])], capture_output=True)
        time.sleep(0.2)
        self._td.cleanup()


class BtstackWrapper(Base):
    def setUp(self):
        super().setUp()
        d = self.d
        stock = d["out"] / "btstack"
        stock.write_text(sh_script('{ echo "ARGS=$*"; echo "LD_PRELOAD=$LD_PRELOAD"; echo "PRESENT=$BTWCP_PRESENT"; echo "TR=$V75_WCP_TRANSPORT"; } > $OUT/stock.txt\n'))
        stock.chmod(stock.stat().st_mode | stat.S_IEXEC)
        ctl = d["out"] / "ctl.ksh"
        ctl.write_text(sh_script('echo "$* PRELOAD=[$LD_PRELOAD]" > $OUT/ctl.txt\n'))
        (d["ota"] / "libbtwcp.so").write_bytes(b"BTWCP")
        self.size = stock.stat().st_size
        (d["root"] / "config" / "stock-btstack.expect").write_text("size=%d\n" % self.size)
        self.env = {"WCP_CTL": px(ctl)}
        self.b.marker(1)
        self.b.switch("on")

    def stock(self):
        f = self.d["out"] / "stock.txt"
        self.assertTrue(self.b.wait_file(f))
        return dict(l.split("=", 1) for l in f.read_text().splitlines())

    def assert_stock_only(self, why):
        rc, _ = self.b.run("mibr-wireless-btstack.ksh", "-x", "y z", env=self.env)
        s = self.stock()
        self.assertEqual((s["ARGS"], s["LD_PRELOAD"], s["PRESENT"]), ("-x y z", "", ""), why)
        time.sleep(0.3)
        self.assertFalse((self.d["out"] / "ctl.txt").exists(), why + ": runtime must not start")

    def test_feature_marker_missing_or_zero_execs_stock_without_preload(self):
        (self.d["feat"] / "wireless.conf").unlink()  # no menu switch either: nothing to reconcile
        (self.d["feat"] / "mibr-wireless.enabled").unlink()
        self.assert_stock_only("missing marker")
        (self.d["out"] / "stock.txt").unlink()
        self.b.marker(0)
        self.assert_stock_only("marker 0")

    def test_missing_interposer_execs_stock(self):
        (self.d["ota"] / "libbtwcp.so").unlink()
        self.assert_stock_only("no libbtwcp")

    def test_size_mismatch_execs_stock(self):
        (self.d["root"] / "config" / "stock-btstack.expect").write_text("size=%d\n" % (self.size + 1))
        self.assert_stock_only("size")

    def test_no_expect_file_execs_stock(self):
        (self.d["root"] / "config" / "stock-btstack.expect").unlink()
        self.assert_stock_only("no expect")

    @needs_preload_host
    def test_hash_helper_mismatch_execs_stock_and_match_arms(self):
        helper = self.d["root"] / "bin"
        helper.mkdir()
        h = helper / "sha256sum"
        real = hashlib.sha256((self.d["out"] / "btstack").read_bytes()).hexdigest()
        h.write_text(sh_script('echo "%s  $1"\n' % real))
        h.chmod(h.stat().st_mode | stat.S_IEXEC)
        (self.d["root"] / "config" / "stock-btstack.expect").write_text("sha256=%s\n" % ("0" * 64))
        self.assert_stock_only("hash mismatch")
        (self.d["root"] / "config" / "stock-btstack.expect").write_text("sha256=%s\n" % real)
        (self.d["out"] / "stock.txt").unlink()
        self.b.run("mibr-wireless-btstack.ksh", "a", env=self.env)
        self.assertIn("libbtwcp.so", self.stock()["LD_PRELOAD"])
        self.assertIn("verify=sha256", (self.d["t"] / "mibr-wireless-btstack.log").read_text())

    @needs_preload_host
    def test_armed_preloads_interposer_and_starts_runtime_with_empty_preload(self):
        self.b.run("mibr-wireless-btstack.ksh", "-x", "y z", env=self.env)
        s = self.stock()
        self.assertEqual((s["ARGS"], s["PRESENT"], s["TR"]), ("-x y z", "1", ""))
        self.assertEqual(s["LD_PRELOAD"], px(self.d["ota"] / "libbtwcp.so"))
        self.assertTrue(self.b.wait_file(self.d["out"] / "ctl.txt"))
        self.assertEqual((self.d["out"] / "ctl.txt").read_text().strip(), "start-bg PRELOAD=[]")
        self.assertIn("size-only-unverified", (self.d["t"] / "mibr-wireless-btstack.log").read_text())

    def test_switch_and_marker_disagree_reconcile_runs_before_the_decision(self):
        self.b.marker(0)  # menu switch on, applied state still off
        self.b.run("mibr-wireless-btstack.ksh", "a", env=self.env)
        self.assertTrue(self.b.wait_file(self.d["out"] / "ctl.txt"))
        self.assertEqual((self.d["out"] / "ctl.txt").read_text().strip(), "reconcile PRELOAD=[]")
        self.assertIn("reconcile wish=1 marker=0", (self.d["t"] / "mibr-wireless-btstack.log").read_text())
        # the stub did not change the marker: the decision is still stock
        self.assertEqual(self.stock()["LD_PRELOAD"], "")

    @needs_preload_host
    def test_real_reconcile_arms_on_the_same_start(self):
        (self.d["feat"] / "mibr-wireless.enabled").unlink()
        self.env = {"WCP_CTL": px(RT / "mibr-wireless.ksh")}
        (self.d["out"] / "stock.txt").unlink(missing_ok=True)
        self.b.run("mibr-wireless-btstack.ksh", "a", env=self.env)
        self.assertIn("libbtwcp.so", self.stock()["LD_PRELOAD"])
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "1")
        self.assertTrue((self.d["persist"] / "btwcp_enable").exists())

    @needs_preload_host
    def test_menu_switch_off_beats_a_leftover_marker(self):
        self.b.switch("off", rev=2)
        self.env = {"WCP_CTL": px(RT / "mibr-wireless.ksh")}
        self.b.run("mibr-wireless-btstack.ksh", "a", env=self.env)
        self.assertEqual(self.stock()["LD_PRELOAD"], "")
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "0")

    @needs_preload_host
    def test_transport_shim_only_on_explicit_request(self):
        (self.d["cpm"] / "libv75-transport.so").write_bytes(b"T")
        self.b.run("mibr-wireless-btstack.ksh", env=self.env)
        self.assertNotIn("transport", self.stock()["LD_PRELOAD"])
        (self.d["out"] / "stock.txt").unlink()
        (self.d["root"] / "config" / "use-transport").write_text("1\n")
        self.b.run("mibr-wireless-btstack.ksh", env=self.env)
        s = self.stock()
        self.assertTrue(s["LD_PRELOAD"].startswith(px(self.d["cpm"]) + "/libv75-transport.so:"))
        self.assertEqual(s["TR"], "1")


class Stage(Base):
    ENABLED = ["btwcp_enable", "wcp_cp_stage", "wcp_touch_off"]
    JARS = ["MIBR-OmonobPhone-MU1440.jar", "CarPlayWireless-SI.jar",
            "CarPlayWireless-CP.jar", "CarPlayClusterControls-MU1440.jar"]
    TOUCH = "MIBR-WcpTouch-MU1440.jar"

    def jars(self, names=None):
        (self.d["cpm"] / "jars").mkdir(exist_ok=True)
        for n in (self.JARS if names is None else names):
            (self.d["cpm"] / "jars" / n).write_bytes(b"dummy-jar\n")

    def jar_list(self):
        t = (self.d["root"] / "config" / "hmi-jars.list").read_text().splitlines()
        return [x.rsplit("/", 1)[1] for x in t if x and not x.startswith("#")]

    def test_on_sets_full_operation_flags_and_off_restores(self):
        p = self.d["persist"]
        (p / "btwcp_off").write_text("1\n")
        for f in ("wcp_cp_off", "wcp_si_off", "wcp_alt_off"):
            (p / f).write_text("1\n")
        rc, out = self.b.run("mibr-wireless.ksh", "on")
        self.assertEqual(rc, 0, out)
        self.assertIn("WIRELESS=ON touch=0 alt111=1 cluster_keys=0", out)
        self.assertIn("effective after the next unit restart", out)
        self.assertEqual(sorted(x.name for x in p.iterdir()), self.ENABLED)
        self.assertEqual((p / "wcp_cp_stage").read_text().strip(), "2")
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "1")
        self.assertEqual((self.d["feat"] / "mibr-wireless-alt111.enabled").read_text().strip(), "1")
        (p / "wcp_pfwatch_off").write_text("1\n")  # foreign flag survives
        (p / "wcp").mkdir()
        rc, out = self.b.run("mibr-wireless.ksh", "off")
        self.assertEqual(rc, 0, out)
        self.assertIn("WIRELESS=OFF", out)
        self.assertEqual(sorted(x.name for x in p.iterdir()), ["wcp", "wcp_pfwatch_off"])
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "0")
        self.assertEqual((self.d["feat"] / "mibr-wireless-alt111.enabled").read_text().strip(), "0")
        self.assertFalse((self.d["root"] / "config" / "hmi-jars.list").exists())
        self.assertEqual((self.d["stubs"] / "mounts").read_text(), "")

    def test_alt111_zero_sets_alt_off_and_no_cluster_marker(self):
        (self.d["root"] / "config" / "wireless.conf").write_text("alt111=0\n")
        rc, out = self.b.run("mibr-wireless.ksh", "on")
        self.assertEqual(rc, 0, out)
        self.assertIn("alt111=0", out)
        self.assertEqual(sorted(x.name for x in self.d["persist"].iterdir()), sorted(self.ENABLED + ["wcp_alt_off"]))
        self.assertEqual((self.d["feat"] / "mibr-wireless-alt111.enabled").read_text().strip(), "0")
        self.assertIn("wireless=on stage=A", self.b.run("mibr-wireless.ksh", "status")[1])

    def test_jar_list_order_cluster_keys_and_missing_jars(self):
        self.jars(self.JARS + [self.TOUCH])
        rc, out = self.b.run("mibr-wireless.ksh", "on")
        self.assertIn("jars=3", out)
        self.assertEqual(self.jar_list(), self.JARS[:3])  # touch=0: touch jar not listed
        (self.d["root"] / "config" / "wireless.conf").write_text("cluster_keys=1\ntouch=1\n")
        self.b.run("mibr-wireless.ksh", "on")
        self.assertEqual(self.jar_list(), [self.TOUCH] + self.JARS)
        self.assertNotIn("wcp_touch_off", [x.name for x in self.d["persist"].iterdir()])
        for line in (self.d["root"] / "config" / "hmi-jars.list").read_text().splitlines():
            if not line.startswith("#"):
                self.assertTrue(line.startswith(px(self.d["cpm"]) + "/jars/"), line)
        (self.d["cpm"] / "jars" / "CarPlayWireless-SI.jar").unlink()
        rc, out = self.b.run("mibr-wireless.ksh", "on")
        self.assertIn("jars=4", out)
        self.assertEqual(self.jar_list(), [j for j in [self.TOUCH] + self.JARS if j != "CarPlayWireless-SI.jar"])
        st = self.b.run("mibr-wireless.ksh", "status")[1]
        self.assertIn("hmi-jar=MIBR-WcpTouch-MU1440.jar present", st)
        self.assertIn("touch=1 alt111=1 cluster_keys=1", st)
        (self.d["cpm"] / "jars" / self.TOUCH).unlink()
        self.assertIn("hmi-jar=MIBR-WcpTouch-MU1440.jar MISSING", self.b.run("mibr-wireless.ksh", "status")[1])

    def test_no_jars_installed_gives_empty_list_and_a_note(self):
        rc, out = self.b.run("mibr-wireless.ksh", "on")
        self.assertEqual(rc, 0, out)
        self.assertIn("jars=0", out)
        self.assertIn("no HMI jars installed", out)
        self.assertEqual(self.jar_list(), [])

    def test_old_stage_commands_remain_aliases(self):
        p = self.d["persist"]
        self.assertIn("STAGE=A", self.b.run("mibr-wireless.ksh", "stage", "A")[1])
        self.assertEqual(sorted(x.name for x in p.iterdir()), sorted(self.ENABLED + ["wcp_alt_off"]))
        self.assertEqual((self.d["feat"] / "mibr-wireless-alt111.enabled").read_text().strip(), "0")
        self.assertIn("STAGE=A2", self.b.run("mibr-wireless.ksh", "stage", "A2")[1])
        self.assertEqual(sorted(x.name for x in p.iterdir()), self.ENABLED)
        self.assertEqual((self.d["feat"] / "mibr-wireless-alt111.enabled").read_text().strip(), "1")
        self.assertIn("STAGE=off", self.b.run("mibr-wireless.ksh", "stage", "off")[1])
        self.assertEqual(list(p.iterdir()), [])
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "0")

    def test_bad_stage_rejected_and_nothing_written(self):
        rc, out = self.b.run("mibr-wireless.ksh", "stage", "B")
        self.assertEqual(rc, 2)
        self.assertEqual(list(self.d["persist"].iterdir()), [])
        self.assertEqual(list(self.d["feat"].iterdir()), [])
        self.assertEqual(self.b.run("mibr-wireless.ksh", "bogus")[0], 2)


class MenuSwitch(Base):
    """The menu switch (broker durable-switch file) versus the applied state (marker, flags, jar list)."""

    def sw_text(self):
        return (self.d["feat"] / "wireless.conf").read_text()

    def test_on_and_off_write_the_switch_in_broker_format_with_revision_steps(self):
        self.assertEqual(self.b.run("mibr-wireless.ksh", "on")[0], 0)
        self.assertEqual(self.sw_text(), "MIBR_WIRELESS/1\nrevision=1\nvalue=on\n")
        self.assertEqual(self.b.run("mibr-wireless.ksh", "on")[0], 0)
        self.assertEqual(self.sw_text(), "MIBR_WIRELESS/1\nrevision=1\nvalue=on\n", "no change, no new revision")
        self.assertEqual(self.b.run("mibr-wireless.ksh", "off")[0], 0)
        self.assertEqual(self.sw_text(), "MIBR_WIRELESS/1\nrevision=2\nvalue=off\n")
        self.assertIn("switch=off revision=2", self.b.run("mibr-wireless.ksh", "status")[1])

    def test_off_without_any_switch_file_creates_none(self):
        self.assertEqual(self.b.run("mibr-wireless.ksh", "off")[0], 0)
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "0")
        self.assertFalse((self.d["feat"] / "wireless.conf").exists())

    def test_reconcile_follows_the_menu_both_ways(self):
        self.b.switch("on", rev=5)
        rc, out = self.b.run("mibr-wireless.ksh", "reconcile")
        self.assertEqual(rc, 0, out)
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "1")
        self.assertTrue((self.d["persist"] / "btwcp_enable").exists())
        self.assertTrue((self.d["root"] / "config" / "hmi-jars.list").exists())
        self.assertEqual(self.sw_text(), "MIBR_WIRELESS/1\nrevision=5\nvalue=on\n", "the menu revision is kept")
        self.b.switch("off", rev=6)
        rc, out = self.b.run("mibr-wireless.ksh", "reconcile")
        self.assertEqual(rc, 0, out)
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "0")
        self.assertFalse((self.d["persist"] / "btwcp_enable").exists())
        self.assertFalse((self.d["root"] / "config" / "hmi-jars.list").exists())
        self.assertEqual(self.sw_text(), "MIBR_WIRELESS/1\nrevision=6\nvalue=off\n")

    def test_damaged_or_foreign_switch_file_reads_as_off(self):
        for text in ("garbage\n", "MIBR_WIRELESS/1\nrevision=x\nvalue=on\n", "OTHER/1\nrevision=1\nvalue=on\n",
                     "MIBR_WIRELESS/1\nrevision=1\nvalue=maybe\n"):
            (self.d["feat"] / "wireless.conf").write_text(text)
            rc, out = self.b.run("mibr-wireless.ksh", "reconcile")
            self.assertEqual(rc, 0, out)
            self.assertTrue(self.b.run("mibr-wireless.ksh", "status")[1].splitlines()[0].startswith("switch=off "), text)
            self.assertFalse((self.d["persist"] / "btwcp_enable").exists(), text)

    def test_reconcile_in_step_writes_nothing(self):
        self.b.switch("off", rev=3)
        before = sorted(p.name for p in self.d["feat"].iterdir())
        self.assertEqual(self.b.run("mibr-wireless.ksh", "reconcile")[0], 0)
        self.assertEqual(sorted(p.name for p in self.d["feat"].iterdir()), before)
        self.assertEqual(list(self.d["persist"].iterdir()), [])
        self.assertEqual((self.d["stubs"] / "mounts").read_text(), "")

    def test_boot_starts_the_runtime_only_with_the_switch_on(self):
        self.b.install_opaque(bridge=True)
        rc, out = self.b.run("mibr-wireless.ksh", "boot")
        self.assertEqual(rc, 0, out)
        time.sleep(0.5)
        self.assertEqual(list(self.d["t"].glob("*.pid")), [])
        self.assertFalse((self.d["stubs"] / "on.calls").exists() and (self.d["stubs"] / "on.calls").read_text() != "")
        self.b.switch("on", rev=1)
        rc, out = self.b.run("mibr-wireless.ksh", "boot")
        self.assertEqual(rc, 0, out)
        self.assertEqual((self.d["feat"] / "mibr-wireless.enabled").read_text().strip(), "1")
        self.assertTrue(self.b.pid_alive(self.d["t"] / "mibr-wireless-receiver.pid"), "runtime started by boot")


class Pf(Base):
    def snapshot(self):
        return hashlib.sha256((self.d["etc"] / "pf.mlan0.conf").read_bytes()).hexdigest()

    def test_on_inserts_rules_before_anchor_only_and_off_reloads_stock(self):
        before = self.snapshot()
        rc, out = self.b.run("mibr-wireless-pf.ksh", "on")
        self.assertEqual(rc, 0, out)
        self.assertIn("PF=ON", out)
        gen = (self.d["t"] / "mibr-wireless-pf.conf").read_text().splitlines()
        stock = STOCK_MLAN0.splitlines()
        k = next(n for n, x in enumerate(gen) if x.startswith("# mibr-wireless"))
        # default hotspot_internet=0: tag + two pass rules + tag + the block rule, nothing else changes
        self.assertEqual(gen[:k] + gen[k + 5:], stock)
        i = gen.index('block in quick on $wlan_if from any to ($wlan_if)')
        self.assertTrue(gen[i - 5].startswith("# mibr-wireless"))
        self.assertIn("port { 5000, 5001, 6030, 6031 }", gen[i - 4])
        self.assertIn("port { 5020, 6000, 6003, 6004, 6011, 6020 }", gen[i - 3])
        self.assertEqual(gen[i - 2], "# mibr-wireless: hotspot clients reach the unit only (hotspot_internet=0)")
        self.assertEqual(gen[i - 1], "block in quick on uap0 from (uap0:network) to ! (uap0:network)")
        self.assertLess(gen.index(gen[i - 1]), i)  # before the stock anchor
        for l in gen[i - 4:i - 2]:
            self.assertIn("on uap0 ", l)
            self.assertIn("from (uap0:network) to (uap0)", l)
            self.assertNotIn("7000", l)
            self.assertNotIn("5353", l)
        calls = self.b.calls()
        n_idx = calls.index("-n -f " + px(self.d["t"] / "mibr-wireless-pf.conf"))
        f_idx = calls.index("-f " + px(self.d["t"] / "mibr-wireless-pf.conf"))
        self.assertLess(n_idx, f_idx)
        self.assertEqual(self.snapshot(), before)
        self.assertEqual(self.b.run("mibr-wireless-pf.ksh", "on")[1].strip(), "PF=ALREADY_ON")
        rc, out = self.b.run("mibr-wireless-pf.ksh", "off")
        self.assertIn("PF=OFF", out)
        self.assertEqual(self.b.calls()[-1], "-f " + px(self.d["etc"] / "pf.mlan0.conf"))
        self.assertEqual((self.d["stubs"] / "loaded").read_text(), STOCK_MLAN0)
        self.assertEqual(self.snapshot(), before)

    def gen_lines(self):
        return (self.d["t"] / "mibr-wireless-pf.conf").read_text().splitlines()

    def test_hotspot_internet_switch_or_conf_removes_the_block_rule(self):
        blk = "block in quick on uap0 from (uap0:network) to ! (uap0:network)"
        self.b.run("mibr-wireless-pf.ksh", "check")
        self.assertIn(blk, self.gen_lines())
        for text, want in (("MIBR_WIRELESS_INTERNET/1\nrevision=2\nvalue=on\n", False),
                           ("MIBR_WIRELESS_INTERNET/1\nrevision=3\nvalue=off\n", True),
                           ("OTHER/1\nrevision=3\nvalue=on\n", True),  # foreign file: default (0)
                           ("MIBR_WIRELESS_INTERNET/1\nrevision=3\nvalue=maybe\n", True)):
            (self.d["feat"] / "wireless-internet.conf").write_text(text)
            self.assertEqual(self.b.run("mibr-wireless-pf.ksh", "check")[0], 0)
            gen = self.gen_lines()
            self.assertEqual(blk in gen, want, text)
            self.assertEqual(len(gen), len(STOCK_MLAN0.splitlines()) + (5 if want else 3), text)
            self.assertIn("pass in quick on uap0 proto tcp", "\n".join(gen))
        (self.d["feat"] / "wireless-internet.conf").unlink()
        (self.d["root"] / "config" / "wireless.conf").write_text("hotspot_internet=1\n")
        self.b.run("mibr-wireless-pf.ksh", "check")
        self.assertNotIn(blk, self.gen_lines())
        # the switch file wins over wireless.conf
        (self.d["feat"] / "wireless-internet.conf").write_text("MIBR_WIRELESS_INTERNET/1\nrevision=1\nvalue=off\n")
        self.b.run("mibr-wireless-pf.ksh", "check")
        self.assertIn(blk, self.gen_lines())

    def test_on_reports_the_variant_and_stays_live_ours_in_both(self):
        self.assertIn("internet=0", self.b.run("mibr-wireless-pf.ksh", "on")[1])
        self.assertEqual(self.b.run("mibr-wireless-pf.ksh", "status")[1].strip(), "PF=ON")
        self.b.run("mibr-wireless-pf.ksh", "off")
        (self.d["feat"] / "wireless-internet.conf").write_text("MIBR_WIRELESS_INTERNET/1\nrevision=1\nvalue=on\n")
        self.assertIn("internet=1", self.b.run("mibr-wireless-pf.ksh", "on")[1])
        self.assertEqual(self.b.run("mibr-wireless-pf.ksh", "status")[1].strip(), "PF=ON")

    def test_off_when_ours_not_live_does_nothing(self):
        rc, out = self.b.run("mibr-wireless-pf.ksh", "off")
        self.assertIn("PF=ALREADY_OFF", out)
        self.assertEqual([c for c in self.b.calls() if c.startswith("-f ")], [])

    def test_other_active_files_detected(self):
        for nat, fname in (("nat pass on ecm0 all tagged WLAN -> (ecm0)", "pf.ecm0.conf"),
                           ("nat pass on ppp0 all tagged WLAN -> (ppp0)\nnat pass on ecm0 all tagged WLAN -> (ecm0)", "pf.conf"),
                           ("nat pass on ppp0 all tagged WLAN -> (ppp0)\nnat pass on en0 all tagged WLAN -> (en0)", "pf.ppp0.conf")):
            (self.d["etc"] / fname).write_text(STOCK_MLAN0.replace("mlan0", "x"))
            (self.d["stubs"] / "nat.txt").write_text(nat + "\n")
            (self.d["stubs"] / "loaded").unlink() if (self.d["stubs"] / "loaded").exists() else None
            rc, out = self.b.run("mibr-wireless-pf.ksh", "on")
            self.assertIn("src=" + px(self.d["etc"] / fname), out)
            self.b.run("mibr-wireless-pf.ksh", "off")

    def test_missing_or_duplicate_anchor_fails_closed(self):
        for text in (STOCK_MLAN0.replace("block in quick", "# block in quick"),
                     STOCK_MLAN0 + 'block in quick on uap0 from any to (uap0)\n'):
            (self.d["etc"] / "pf.mlan0.conf").write_text(text)
            rc, out = self.b.run("mibr-wireless-pf.ksh", "on")
            self.assertEqual(rc, 1)
            self.assertIn("PF=ANCHOR_MISSING", out)
        self.assertEqual([c for c in self.b.calls() if c.startswith("-f ") or c.startswith("-n ")], [])

    def test_unknown_nat_and_syntax_failure_fail_closed(self):
        (self.d["stubs"] / "nat.txt").write_text("nat pass on weird0 all tagged WLAN -> (weird0)\n")
        rc, out = self.b.run("mibr-wireless-pf.ksh", "on")
        self.assertEqual((rc, "PF=UNRECOGNIZED_ACTIVE_FILE" in out), (1, True))
        (self.d["stubs"] / "nat.txt").write_text("nat pass on mlan0 all tagged WLAN -> (mlan0)\n")
        (self.d["stubs"] / "syntax_fail").write_text("1")
        rc, out = self.b.run("mibr-wireless-pf.ksh", "on")
        self.assertEqual((rc, "PF=SYNTAX_FAILED" in out), (1, True))
        self.assertEqual([c for c in self.b.calls() if c.startswith("-f ")], [])

    def test_check_never_loads(self):
        rc, out = self.b.run("mibr-wireless-pf.ksh", "check")
        self.assertEqual(rc, 0)
        self.assertEqual([c for c in self.b.calls() if c.startswith("-f ")], [])


class PfWatch(Base):
    def test_reapplies_after_oem_reload_once(self):
        self.b.marker(1)
        rc, out = self.b.run("mibr-wireless-pfwatch.ksh", env={"WCP_PFWATCH_MAXTICKS": "3"})
        self.assertEqual(rc, 0, out)
        loads = [c for c in self.b.calls() if c.startswith("-f ")]
        self.assertEqual(len(loads), 1)  # first tick re-applies, later ticks see our rule
        self.assertIn("uap0:network", (self.d["stubs"] / "loaded").read_text())
        self.assertFalse((self.d["t"] / "mibr-wireless-pfwatch.pid").exists())
        # OEM reloads the stock file again
        (self.d["stubs"] / "loaded").write_text(STOCK_MLAN0)
        self.b.run("mibr-wireless-pfwatch.ksh", env={"WCP_PFWATCH_MAXTICKS": "1"})
        self.assertEqual(len([c for c in self.b.calls() if c.startswith("-f ")]), 2)

    def test_both_pf_variants_are_recognised_as_ours(self):
        self.b.marker(1)
        for internet in ("off", "on"):
            (self.d["feat"] / "wireless-internet.conf").write_text("MIBR_WIRELESS_INTERNET/1\nrevision=1\nvalue=%s\n" % internet)
            self.b.run("mibr-wireless-pf.ksh", "off")
            self.b.run("mibr-wireless-pf.ksh", "on")
            n = len([c for c in self.b.calls() if c.startswith("-f ")])
            self.b.run("mibr-wireless-pfwatch.ksh", env={"WCP_PFWATCH_MAXTICKS": "2"})
            self.assertEqual(len([c for c in self.b.calls() if c.startswith("-f ")]), n, internet)

    def test_feature_off_or_off_switch_ends_without_touching_pf(self):
        rc, out = self.b.run("mibr-wireless-pfwatch.ksh", env={"WCP_PFWATCH_MAXTICKS": "3"})
        self.assertEqual(rc, 0)
        self.assertEqual(self.b.calls(), [])
        self.b.marker(1)
        (self.d["persist"] / "wcp_pfwatch_off").write_text("1\n")
        self.b.run("mibr-wireless-pfwatch.ksh", env={"WCP_PFWATCH_MAXTICKS": "3"})
        self.assertEqual(self.b.calls(), [])


class ChanSync(Base):
    CFG = "# Channel=1 comment\nSSID=TESTAP\nChannel=11\nAP_MAC=00:11\nPSK=topsecret\n"

    def test_once_rewrites_only_the_channel_line(self):
        cfg = self.d["t"] / "uaputl.cfg"
        cfg.write_text(self.CFG)
        rc, out = self.b.run("mibr-wireless-chansync.ksh", "once")
        self.assertEqual((rc, out.strip()), (0, "synced 11 -> 9"))
        self.assertEqual(cfg.read_text(), self.CFG.replace("Channel=11", "Channel=9"))
        self.assertEqual(self.b.run("mibr-wireless-chansync.ksh", "once")[1].strip(), "already 9")
        self.assertNotIn("topsecret", (self.d["t"] / "mibr-wireless-chansync.log").read_text())
        self.assertEqual([p.name for p in self.d["t"].glob("uaputl.cfg*")], ["uaputl.cfg"])

    def test_no_cfg_or_no_chan_changes_nothing(self):
        self.assertEqual(self.b.run("mibr-wireless-chansync.ksh", "once")[0], 1)
        cfg = self.d["t"] / "uaputl.cfg"
        cfg.write_text(self.CFG)
        (self.d["stubs"] / "ifc_uap0").write_text("uap0: flags=<UP>\n")
        self.assertEqual(self.b.run("mibr-wireless-chansync.ksh", "once")[0], 1)
        self.assertEqual(cfg.read_text(), self.CFG)

    def test_watch_publishes_stable_after_unchanged_ticks_and_has_no_iteration_limit(self):
        self.b.marker(1)
        (self.d["t"] / "uaputl.cfg").write_text(self.CFG)
        env = {"WCP_CHAN_STABLE_TICKS": "2", "WCP_CHANSYNC_MAXTICKS": "150"}
        rc, out = self.b.run("mibr-wireless-chansync.ksh", "watch", env=env, timeout=240)
        self.assertEqual(rc, 0)
        self.assertEqual((self.d["shm"] / "wcp_chan_stable").read_text().strip(), "9")
        self.assertIn("Channel=9", (self.d["t"] / "uaputl.cfg").read_text())
        self.assertIn("settled on 9", (self.d["t"] / "mibr-wireless-chansync.log").read_text())  # ran past the old 120 ticks

    def test_watch_idle_uplink_waits_and_feature_off_ends(self):
        (self.d["stubs"] / "ifc_mlan0").write_text("mlan0: flags=<UP,RUNNING>\n")
        (self.d["t"] / "uaputl.cfg").write_text(self.CFG)
        self.b.marker(1)
        self.b.run("mibr-wireless-chansync.ksh", "watch", env={"WCP_CHAN_STABLE_TICKS": "1", "WCP_CHANSYNC_MAXTICKS": "5"})
        self.assertFalse((self.d["shm"] / "wcp_chan_stable").exists())
        self.b.marker(0)
        rc, _ = self.b.run("mibr-wireless-chansync.ksh", "watch")
        self.assertEqual(rc, 0)  # returns instead of looping forever


@unittest.skipIf(PRELOAD_FATAL, "host shell cannot run programs under a dummy LD_PRELOAD (run on Linux/CI)")
class Control(Base):
    def prepare(self, stage):
        self.b.install_opaque(bridge=(stage == "A2"))
        self.b.run("mibr-wireless.ksh", "stage", stage)

    def test_disabled_does_nothing(self):
        rc, out = self.b.run("mibr-wireless.ksh", "start")
        self.assertIn("WIRELESS=DISABLED", out)
        self.assertEqual(self.b.calls(), [])
        self.assertEqual(list(self.d["t"].glob("*.pid")), [])
        self.assertIn("WIRELESS=DISABLED", self.b.run("mibr-wireless.ksh", "start-bg")[1])
        self.assertEqual((self.d["stubs"] / "on.calls").exists(), False)

    def test_stage_a_start_and_stop_cleanup(self):
        self.prepare("A")
        decoy = subprocess.Popen([BASH, "-c", "exec sleep 60"])
        try:
            rc, out = self.b.run("mibr-wireless.ksh", "start")
            self.assertIn("WIRELESS=STARTED stage=A", out, out)
            r = self.b.env_of("receiver")
            v = self.b.env_of("video")
            self.assertEqual(r["LD_PRELOAD"], "")  # the vendor launcher requires an empty preload and sets its own
            self.assertEqual((r["FEED"], r["ALTW"]), ("", ""))  # stage A: no alt feed
            self.assertEqual((v["DMDT"], v["LD_PRELOAD"]), ("1", ""))
            self.assertEqual(r["FPS"], "30")
            self.assertEqual(r["W"], "1264")
            self.assertTrue(r["LOGPATH"].endswith("mibr-wireless-receiver.log"))
            self.assertEqual(r["DATA"], px(self.d["persist"]) + "/wcp")
            scope = self.d["ramdisk"] / ".v75-native-0123"
            scope.mkdir()
            (scope / "state").write_text("x")
            keep = self.d["ramdisk"] / "other-file"
            keep.write_text("x")
            self.assertTrue((self.d["shm"] / "wcp_receiver").exists() and (self.d["shm"] / "wcp_video").exists())
            self.assertFalse((self.d["out"] / "bridge.env").exists())
            self.assertIn("uap0:network", (self.d["stubs"] / "loaded").read_text())
            for n in ("receiver", "video", "chansync", "pfwatch"):
                self.assertTrue(self.b.pid_alive(self.d["t"] / ("mibr-wireless-%s.pid" % n)), n)
            self.assertIn("receiver=running", self.b.run("mibr-wireless.ksh", "status")[1])
            self.assertIn("WIRELESS=ALREADY_RUNNING", self.b.run("mibr-wireless.ksh", "start")[1])
            pids = [(self.d["t"] / ("mibr-wireless-%s.pid" % n)).read_text().split()[0] for n in ("receiver", "video", "chansync", "pfwatch")]
            rc, out = self.b.run("mibr-wireless.ksh", "stop")
            self.assertIn("WIRELESS=STOPPED", out)
            for pid in pids:
                self.assertNotEqual(subprocess.run([BASH, "-c", "kill -0 %s" % pid], capture_output=True).returncode, 0, pid)
            self.assertEqual(list(self.d["t"].glob("*.pid")), [])
            self.assertEqual(list(self.d["shm"].iterdir()), [])
            self.assertEqual([x.name for x in self.d["ramdisk"].iterdir()], ["other-file"])
            self.assertEqual((self.d["stubs"] / "loaded").read_text(), STOCK_MLAN0)  # stock pf back
            self.assertIn("sc 0 0", (self.d["stubs"] / "dmdt.calls").read_text())
            self.assertIsNone(decoy.poll(), "a foreign process must never be signalled")
        finally:
            decoy.kill()

    def test_stage_a2_starts_bridge_and_alt_feed_with_profile_geometry(self):
        self.prepare("A2")
        (self.d["root"] / "config" / "wireless.conf").write_text("WCP_ALT_W=800\nWCP_ALT_H=480\nBOGUS=1\nWCP_WIDTH=abc\n")
        (self.d["root"] / "config" / "receiver.env").write_text("V75_TEST=yes\nPATH=/evil\nWCP_X=a b\n")
        rc, out = self.b.run("mibr-wireless.ksh", "start")
        self.assertIn("WIRELESS=STARTED stage=A2", out, out)
        r = self.b.env_of("receiver")
        self.assertEqual((r["FEED"], r["ALTW"], r["ALTH"], r["W"], r["EXTRA"]), ("9997", "800", "480", "1264", "yes"))
        self.assertEqual(self.b.env_of("bridge")["ARGS"], "--in-port 9997 --out-port 19822 --state-prefix %s/mibr-wcp-alt111 --log %s/mibr-wcp-alt-bridge.log" % (px(self.d["t"]), px(self.d["t"])))
        self.assertTrue(self.b.pid_alive(self.d["t"] / "mibr-wireless-bridge.pid"))
        self.assertFalse((self.d["persist"] / "wcp_alt_off").exists())
        self.b.run("mibr-wireless.ksh", "stop")
        self.assertFalse(self.b.pid_alive(self.d["t"] / "mibr-wireless-bridge.pid"))

    def test_uap0_timeout_starts_nothing_and_missing_opaque_refuses(self):
        self.prepare("A")
        (self.d["stubs"] / "uap_down").write_text("1")
        # the default wait is 300 s; shorten through the config file
        (self.d["root"] / "config" / "wireless.conf").write_text("UAP_WAIT=1\n")
        rc, out = self.b.run("mibr-wireless.ksh", "start", env={"WCP_UAP_NAP": "1"})
        self.assertIn("WIRELESS=UAP0_TIMEOUT", out)
        self.assertFalse((self.d["out"] / "receiver.env").exists())
        self.assertEqual([c for c in self.b.calls() if c.startswith("-f ")], [])
        (self.d["cpm"] / "wcp_receiver").unlink()
        (self.d["stubs"] / "uap_down").unlink()
        self.assertIn("WIRELESS=MISSING wcp_receiver", self.b.run("mibr-wireless.ksh", "start")[1])

    def test_stage_off_stops_running_runtime(self):
        self.prepare("A")
        self.b.run("mibr-wireless.ksh", "start")
        self.b.env_of("receiver")
        pid = (self.d["t"] / "mibr-wireless-receiver.pid").read_text().split()[0]
        self.assertIn("STAGE=off", self.b.run("mibr-wireless.ksh", "stage", "off")[1])
        self.assertNotEqual(subprocess.run([BASH, "-c", "kill -0 %s" % pid], capture_output=True).returncode, 0)
        self.assertEqual((self.d["stubs"] / "loaded").read_text(), STOCK_MLAN0)

    def test_selftest_and_collect_logs(self):
        self.prepare("A")
        (self.d["root"] / "config" / "stock-btstack.expect").write_text("size=1\n")
        rc, out = self.b.run("mibr-wireless.ksh", "selftest")
        self.assertIn("SELFTEST=PASS", out, out)
        (self.d["t"] / "uaputl.cfg").write_text("PSK=topsecret\n")
        (self.d["t"] / "mibr-wireless.log").write_text("hello\n")
        rc, out = self.b.run("mibr-wireless.ksh", "collect-logs", px(self.d["sd"]))
        self.assertIn("COLLECT=OK", out, out)
        c = self.d["sd"] / "mibr-wireless-logs"
        self.assertTrue((c / "status.txt").exists() and (c / "pf-rules.txt").exists() and (c / "mibr-wireless.log").exists())
        for f in c.iterdir():
            self.assertNotIn("topsecret", f.read_text())
        (self.d["cpm"] / "wcp_video_stock").unlink()
        self.assertIn("SELFTEST=FAIL", self.b.run("mibr-wireless.ksh", "selftest")[1])


class MenuContract(Base):
    """What the menu page relies on: status file, switch files, set/disconnect/forget verbs, SD log collection."""
    JARS = Stage.JARS
    TOUCH = Stage.TOUCH

    def status(self):
        f = self.d["t"] / "mibr-wireless.status"
        return dict(l.split("=", 1) for l in f.read_text().splitlines()) if f.exists() else {}

    def opt(self, name, value, rev=1):
        magic = {"wireless-alt111": "MIBR_WIRELESS_ALT111/1", "wireless-touch": "MIBR_WIRELESS_TOUCH/1",
                 "wireless-keys": "MIBR_WIRELESS_KEYS/1", "wireless-hotspot": "MIBR_WIRELESS_HOTSPOT/1",
                 "wireless-internet": "MIBR_WIRELESS_INTERNET/1"}[name]
        (self.d["feat"] / (name + ".conf")).write_text("%s\nrevision=%d\nvalue=%s\n" % (magic, rev, value))

    def test_status_file_lifecycle_fields_and_capabilities(self):
        self.b.install_opaque(bridge=True)
        self.b.run("mibr-wireless.ksh", "on")
        self.assertEqual(self.status(), {})
        rc, out = self.b.run("mibr-wireless.ksh", "start")
        self.assertIn("WIRELESS=STARTED", out, out)
        st = self.status()
        self.assertEqual(list(st), ["state", "channel", "receiver_pid", "backend", "capabilities", "last_error"])
        self.assertEqual((st["state"], st["backend"], st["last_error"]), ("ready", "omonob", ""))
        self.assertTrue(st["receiver_pid"].isdigit())
        self.assertNotIn("forget", st["capabilities"].split(","))
        for cap in ("auto", "memory", "disconnect", "alt111", "touch", "cluster_keys", "hotspot_auto", "hotspot_internet", "logs"):
            self.assertIn(cap, st["capabilities"].split(","))
        self.assertFalse(list(self.d["t"].glob("mibr-wireless.status.tmp*")))
        self.b.run("mibr-wireless.ksh", "stop")
        st = self.status()
        self.assertEqual((st["state"], st["receiver_pid"]), ("stopped", ""))
        self.assertIn("status.state=stopped", self.b.run("mibr-wireless.ksh", "status")[1])

    def test_chansync_tick_flips_ready_connected_and_reports_a_dead_receiver(self):
        self.b.install_opaque(bridge=True)
        self.b.run("mibr-wireless.ksh", "on")
        self.b.run("mibr-wireless.ksh", "start")
        env = {"WCP_CHANSYNC_MAXTICKS": "1"}
        (self.d["shm"] / "wcp_cp_session").write_text("1\n")
        self.b.run("mibr-wireless-chansync.ksh", "watch", env=env)  # single instance already runs: use a stopped one
        # the running chansync (started by start) ticks too; wait for it
        for _ in range(50):
            if self.status().get("state") == "connected":
                break
            time.sleep(0.1)
        st = self.status()
        self.assertEqual(st["state"], "connected", st)
        self.assertEqual(st["channel"], "9")  # live uap0 channel of the stub
        (self.d["shm"] / "wcp_cp_session").unlink()
        for _ in range(50):
            if self.status().get("state") == "ready":
                break
            time.sleep(0.1)
        self.assertEqual(self.status()["state"], "ready")
        pid = (self.d["t"] / "mibr-wireless-receiver.pid").read_text().split()[0]
        subprocess.run([BASH, "-c", "kill -9 %s" % pid], capture_output=True)
        for _ in range(80):
            if self.status().get("state") == "error":
                break
            time.sleep(0.1)
        st = self.status()
        self.assertEqual((st["state"], st["last_error"], st["receiver_pid"]), ("error", "RECEIVER_EXITED", ""))

    def test_start_failures_publish_error_codes(self):
        self.b.install_opaque(bridge=True)
        self.b.run("mibr-wireless.ksh", "on")
        (self.d["cpm"] / "wcp_receiver").unlink()
        self.assertIn("WIRELESS=MISSING", self.b.run("mibr-wireless.ksh", "start")[1])
        st = self.status()
        self.assertEqual((st["state"], st["last_error"]), ("error", "MISSING_wcp_receiver"))
        (self.d["cpm"] / "wcp_receiver").write_bytes(b"RECV")
        (self.d["stubs"] / "uap_down").write_text("1")
        (self.d["root"] / "config" / "wireless.conf").write_text("UAP_WAIT=1\n")
        self.b.run("mibr-wireless.ksh", "start", env={"WCP_UAP_NAP": "1"})
        self.assertEqual((self.status()["state"], self.status()["last_error"]), ("error", "UAP0_TIMEOUT"))
        # a fresh start clears the old error
        (self.d["stubs"] / "uap_down").unlink()
        self.b.run("mibr-wireless.ksh", "start")
        self.assertEqual((self.status()["state"], self.status()["last_error"]), ("ready", ""))

    def test_switch_files_win_over_wireless_conf_and_reconcile_follows_them(self):
        self.b.install_opaque(bridge=True)
        (self.d["cpm"] / "jars").mkdir()
        for n in self.JARS + [self.TOUCH]:
            (self.d["cpm"] / "jars" / n).write_bytes(b"x\n")
        (self.d["root"] / "config" / "wireless.conf").write_text("touch=1\nalt111=0\ncluster_keys=1\n")
        self.b.switch("on", rev=1)
        self.b.run("mibr-wireless.ksh", "reconcile")
        names = lambda: [x.rsplit("/", 1)[1] for x in (self.d["root"] / "config" / "hmi-jars.list").read_text().splitlines() if x and x[0] != "#"]
        self.assertIn(self.TOUCH, names())
        self.assertIn("CarPlayClusterControls-MU1440.jar", names())
        self.assertFalse((self.d["feat"] / "mibr-wireless-alt111.enabled").read_text().strip() == "1")
        # the menu overrides every option
        self.opt("wireless-touch", "off"); self.opt("wireless-keys", "off"); self.opt("wireless-alt111", "on")
        self.b.run("mibr-wireless.ksh", "reconcile")
        self.assertNotIn(self.TOUCH, names())
        self.assertNotIn("CarPlayClusterControls-MU1440.jar", names())
        self.assertEqual((self.d["feat"] / "mibr-wireless-alt111.enabled").read_text().strip(), "1")
        self.assertTrue((self.d["persist"] / "wcp_touch_off").exists())
        self.assertFalse((self.d["persist"] / "wcp_alt_off").exists())
        # in step: a second reconcile writes nothing
        before = (self.d["root"] / "config" / "hmi-jars.list").stat().st_mtime_ns
        self.b.run("mibr-wireless.ksh", "reconcile")
        self.assertEqual((self.d["root"] / "config" / "hmi-jars.list").stat().st_mtime_ns, before)

    def test_hotspot_flag_follows_the_switch(self):
        self.b.switch("on", rev=1)
        self.b.run("mibr-wireless.ksh", "reconcile")
        self.assertFalse((self.d["persist"] / "wcp_hs_off").exists())  # default: hotspot is switched on automatically
        self.opt("wireless-hotspot", "off")
        self.b.run("mibr-wireless.ksh", "reconcile")
        self.assertTrue((self.d["persist"] / "wcp_hs_off").exists())
        self.opt("wireless-hotspot", "on", rev=2)
        self.b.run("mibr-wireless.ksh", "reconcile")
        self.assertFalse((self.d["persist"] / "wcp_hs_off").exists())
        self.opt("wireless-hotspot", "off", rev=3)
        self.b.run("mibr-wireless.ksh", "reconcile")
        self.b.switch("off", rev=2)
        self.b.run("mibr-wireless.ksh", "reconcile")
        self.assertFalse((self.d["persist"] / "wcp_hs_off").exists(), "off removes the flag again")

    def test_set_verb_writes_broker_format_with_revisions_and_rejects_unknown(self):
        for key, f, magic, default in (("alt111", "wireless-alt111.conf", "MIBR_WIRELESS_ALT111/1", "on"),
                                       ("touch", "wireless-touch.conf", "MIBR_WIRELESS_TOUCH/1", "off"),
                                       ("cluster_keys", "wireless-keys.conf", "MIBR_WIRELESS_KEYS/1", "off"),
                                       ("hotspot_auto", "wireless-hotspot.conf", "MIBR_WIRELESS_HOTSPOT/1", "on"),
                                       ("hotspot_internet", "wireless-internet.conf", "MIBR_WIRELESS_INTERNET/1", "off")):
            other = "off" if default == "on" else "on"
            rc, out = self.b.run("mibr-wireless.ksh", "set", key, default)  # same as the default, no file yet: still written
            self.assertEqual((rc, (self.d["feat"] / f).read_text()), (0, "%s\nrevision=1\nvalue=%s\n" % (magic, default)), out)
            self.assertEqual(self.b.run("mibr-wireless.ksh", "set", key, other)[0], 0)
            self.assertEqual((self.d["feat"] / f).read_text(), "%s\nrevision=2\nvalue=%s\n" % (magic, other))
        self.assertEqual(self.b.run("mibr-wireless.ksh", "set", "bogus", "on")[0], 2)
        self.assertEqual(self.b.run("mibr-wireless.ksh", "set", "touch", "maybe")[0], 2)
        self.assertFalse((self.d["feat"] / "wireless.conf").exists(), "the main switch is not touched")

    def test_disconnect_and_forget_verbs(self):
        rc, out = self.b.run("mibr-wireless.ksh", "disconnect")
        self.assertEqual((rc, out.strip()), (1, "DISCONNECT=NOT_RUNNING"))
        rc, out = self.b.run("mibr-wireless.ksh", "forget")
        self.assertEqual((rc, out.strip()), (3, "FORGET=UNSUPPORTED backend=omonob"))

    def test_collect_logs_below_an_sd_mount_creates_the_directory_and_restores_ro(self):
        sdroot = self.d["sd"]
        (self.d["t"] / "mibr-wireless.log").write_text("hello\n")
        dest = sdroot / "esd" / "carplay-test" / "logs"
        rc, out = self.b.run("mibr-wireless.ksh", "collect-logs", px(dest), px(sdroot))
        self.assertIn("COLLECT=OK", out, out)
        self.assertEqual((dest / "mibr-wireless-logs" / "mibr-wireless.log").read_text(), "hello\n")
        self.assertEqual(self.b.run("mibr-wireless.ksh", "collect-logs")[0], 2)


if __name__ == "__main__":
    if not BASH:
        raise SystemExit("bash required")
    unittest.main()
