"""Installer tests for the optional wireless module (profile payload rows + connectivity.json variant).

Everything is synthetic: dummy vendor files, a synthetic connectivity.json (never OEM bytes) and the repository's own
transform and lsd.sh block. The module rides on the regular mibr-install.ksh flow (check / apply / uninstall / rollback)."""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_mibr_install as base  # noqa: E402
from test_mibr_install import PROFILE, REPO, Base, sh  # noqa: E402

CONN_STOCK = (b'{\n  "services": [\n    {\n      "name": "btstack",\n      "exec": "/eso/bin/apps/btstack",\n'
              b'      "args": []\n    },\n    {\n      "name": "other",\n      "exec": "/eso/bin/apps/other"\n    }\n  ]\n}\n')
CJ_REL = "etc/eso/production/connectivity.json"
AWK_REL = "integration/connectivity-btstack.awk"
WRAPPER = "/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless-btstack.ksh"
ROOT = "/mnt/app/root/mibr"
EXECS = ("wireless-receiver-exec", "wireless-video-exec", "wcp_video_stock", "wcp_receiver")
LIBS = ("libomonob-wireless-maps.so", "libv75-transport.so")
JARS = ("CarPlayWireless-SI.jar", "CarPlayWireless-CP.jar")
SHELLS = [s for s in ("sh", "ksh", "mksh") if shutil.which(s)]


def run_awk(awk_file, data):
    r = subprocess.run(["awk", "-f", str(awk_file)], input=data, capture_output=True)
    return r.returncode, r.stdout


@unittest.skipUnless(shutil.which("awk"), "awk not available")
class WirelessBase(Base):
    with_wireless = True

    def build_unit(self):
        super().build_unit()
        self.wr(self.system / CJ_REL, CONN_STOCK)
        (self.unit / "ota").mkdir()

    def env(self, extra=None):
        e = super().env(extra)
        e["MIBR_OTA"] = str(self.unit / "ota")
        return e

    def build_package(self, extra=None):
        awk_path = REPO / "modules/profiles" / PROFILE / AWK_REL
        awk = awk_path.read_bytes()
        rc, patched = run_awk(awk_path, CONN_STOCK)
        assert rc == 0, rc
        self.cj_patched = patched
        root = "profiles/%s/" % PROFILE
        self.opaque = {n: ("opaque-" + n + "\n").encode() for n in EXECS + LIBS + JARS}
        self.opaque["libbtwcp.so"] = b"opaque-libbtwcp\n"
        own = {
            "mibr-wireless-btstack.ksh": b"#!/bin/ksh\nexit 0\n",
            "mibr-wireless.ksh": b"#!/bin/ksh\nexit 0\n",
            "mibr-wcp-alt-bridge": b"\x7fELF-dummy-bridge\n",
        }
        rows_c = []
        data = b"binary-v1\n"
        rows_c.append("%s 0755 %s/bin/alt-tool common/carplay/bin/alt-tool" % (sh(data), ROOT))
        rows_c.append("%s 0755 %s/scripts/boot-guard.ksh common/broker/scripts/boot-guard.ksh"
                      % (sh(b"#!/bin/ksh\nexit 0\n"), ROOT))
        rows_c.append("%s 0644 %s/config/menu/layout.conf common/menu/config/mibr-menu.conf"
                      % (sh(b"menu-default\n"), ROOT))
        files = {"installer/config/payload.manifest": ("# sha256 mode target source\n" + "\n".join(rows_c) + "\n").encode()}
        if self.with_wireless:
            rows = []
            for n, d in own.items():
                src = root + "wireless/bin/" + n
                files[src] = d
                rows.append("%s 0755 %s/addons/wireless/bin/%s %s" % (sh(d), ROOT, n, src))
            for n, d in self.opaque.items():
                src = root + "wireless/opaque/" + n
                files[src] = d
                if n == "libbtwcp.so":
                    tgt = "/mnt/ota/libbtwcp.so"
                    mode = "0644"
                elif n.endswith(".jar"):
                    tgt = "/mnt/app/carplaymaps/jars/" + n
                    mode = "0644"
                else:
                    tgt = "/mnt/app/carplaymaps/" + n
                    mode = "0755" if n in EXECS else "0644"
                rows.append("%s %s %s %s" % (sh(d), mode, tgt, src))
            expect = b"expect-lines\n"
            files[root + "wireless/config/stock-btstack.expect"] = expect
            rows.append("%s 0644 %s/addons/wireless/config/stock-btstack.expect %swireless/config/stock-btstack.expect"
                        % (sh(expect), ROOT, root))
            files[root + "payload.manifest"] = ("# sha256 mode target source\n" + "\n".join(rows) + "\n").encode()
            files[root + AWK_REL] = awk
            startup = ("/mnt/system/etc/boot/startup.sh %s %s %sintegration/si.awk %s 755\n"
                       % (sh(base.STARTUP_STOCK), sh(base.STARTUP_STOCK + b"# patched-by-test\n"), root, sh(base.AWK)))
            cj = ("/mnt/system/%s %s %s %s%s %s 644\n"
                  % (CJ_REL, sh(CONN_STOCK), sh(patched), root, AWK_REL, sh(awk)))
            files[root + "integration/variants.list"] = (startup + cj).encode()
        else:
            files[root + "payload.manifest"] = b"# sha256 mode target source\n"
        files.update(extra or {})
        super().build_package(files)

    def cj(self):
        return (self.system / CJ_REL).read_bytes()

    def cpm(self):
        return self.app / "carplaymaps"

    def ota_file(self):
        return self.unit / "ota/libbtwcp.so"


class TestWirelessModule(WirelessBase):
    def test_check_reports_module_and_writes_nothing(self):
        before = self.unit_tree()
        r = self.run_inst("--check")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("CHECK_OK", r.stdout)
        self.assertIn("connectivity.json", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_apply_installs_module(self):
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.cj(), self.cj_patched)
        self.assertIn(WRAPPER.encode(), self.cj())
        self.assertNotIn(b'"/eso/bin/apps/btstack"', self.cj())
        for n in EXECS:
            p = self.cpm() / n
            self.assertEqual(p.read_bytes(), self.opaque[n])
            self.assertTrue(os.access(p, os.X_OK), n)
        for n in LIBS:
            self.assertEqual((self.cpm() / n).read_bytes(), self.opaque[n])
            self.assertFalse(os.access(self.cpm() / n, os.X_OK), n)
        for n in JARS:
            self.assertEqual((self.cpm() / "jars" / n).read_bytes(), self.opaque[n])
        self.assertEqual(self.ota_file().read_bytes(), self.opaque["libbtwcp.so"])
        add = self.new / "addons/wireless"
        self.assertTrue(os.access(add / "bin/mibr-wireless-btstack.ksh", os.X_OK))
        self.assertEqual((add / "config/stock-btstack.expect").read_bytes(), b"expect-lines\n")
        # the lsd.sh block now carries the gate; there is no second wireless block
        lsd = self.lsd().decode()
        self.assertEqual(lsd.count("# MIBR-RUNTIME BEGIN"), 1)
        self.assertIn("MIBRW_ON", lsd)
        self.assertNotIn("MIBR-WIRELESS", lsd)
        # an install never switches the module on
        self.assertFalse((self.new / "config/features/mibr-wireless.enabled").exists())
        self.assertFalse((self.new / "config/features/wireless.conf").exists())
        # backups of every replaced stock file are on the SD, none on flash
        bk = next(self.bkroot.glob("p*/oem"))
        self.assertEqual((bk / "pre/mnt/system" / CJ_REL).read_bytes(), CONN_STOCK)
        self.assertEqual((bk / "pre/mnt/app/eso/hmi/lsd/lsd.sh").read_bytes(), base.LSD_STOCK)
        self.assertFalse((self.new / "backup").exists())
        r2 = self.apply()
        self.assertEqual(r2.returncode, 0, r2.stdout)
        st = self.run_inst(script="mibr-status.ksh")
        self.assertEqual(st.returncode, 0, st.stdout)
        self.assertIn("drift=0", st.stdout)

    def test_uninstall_is_byte_identical(self):
        pre = self.unit_tree()
        self.assertEqual(self.apply().returncode, 0)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.cj(), CONN_STOCK)
        self.assertEqual(self.lsd(), base.LSD_STOCK)
        self.assertEqual(self.startup(), base.STARTUP_STOCK)
        self.assertFalse(self.cpm().exists(), "carplaymaps was created by the install and must go")
        self.assertFalse(self.ota_file().exists())
        self.assertFalse((self.new / "addons").exists())
        r = self.run_inst("--uninstall", "--purge")
        self.assertEqual(r.returncode, 0)
        post = self.unit_tree()
        self.assertEqual(pre, {k: v for k, v in post.items() if k in pre})

    def test_uninstall_keeps_preexisting_empty_carplaymaps(self):
        self.cpm().mkdir()
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertTrue(self.cpm().is_dir())
        self.assertEqual([p.name for p in self.cpm().iterdir()], ["jars"] if (self.cpm() / "jars").exists() else [])

    def test_rollback_is_byte_identical(self):
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout)
        iid = next((self.new / "version").glob("install-p*.receipt")).name[len("install-"):-len(".receipt")]
        r = self.run_inst("--rollback", iid)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.cj(), CONN_STOCK)
        self.assertEqual(self.lsd(), base.LSD_STOCK)
        self.assertEqual(self.startup(), base.STARTUP_STOCK)
        self.assertFalse(self.ota_file().exists())
        self.assertFalse(self.cpm().exists())
        self.assertEqual(self.apply().returncode, 0, "reapply after rollback")

    def test_upgrade_rollback_reapply_uninstall_is_stock(self):
        """package without the module -> package with it -> --rollback -> --apply -> --uninstall: stock again
        (the rollback must put the first install's lsd ownership receipt back)."""
        pre = self.unit_tree()
        self.with_wireless = False
        self.build_package()
        self.assertEqual(self.apply().returncode, 0)
        a_id = next((self.new / "version").glob("install-p*.receipt")).name[len("install-"):-len(".receipt")]
        self.with_wireless = True
        self.build_package()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        b_id = [p.name[len("install-"):-len(".receipt")] for p in (self.new / "version").glob("install-p*.receipt")
                if a_id not in p.name][0]
        self.assertEqual(self.run_inst("--rollback", b_id).returncode, 0)
        self.assertEqual(self.cj(), CONN_STOCK)
        self.assertEqual(self.apply().returncode, 0)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.cj(), CONN_STOCK)
        self.assertEqual(self.lsd(), base.LSD_STOCK)
        self.assertFalse(self.cpm().exists())
        self.assertFalse(self.ota_file().exists())
        post = self.unit_tree()
        self.assertEqual({k: v for k, v in pre.items() if v[0] == "f"}, {k: v for k, v in post.items() if k in pre and v[0] == "f"})

    def test_foreign_file_in_carplaymaps_blocks(self):
        self.wr(self.cpm() / "somebody-elses.bin", b"x\n")
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("foreign file in /mnt/app/carplaymaps", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_foreign_file_with_our_name_blocks(self):
        self.wr(self.cpm() / "wcp_receiver", b"someone else's receiver\n", 0o755)
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("foreign file", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_foreign_ota_file_blocks(self):
        self.wr(self.ota_file(), b"foreign libbtwcp with other bytes\n")
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("libbtwcp.so", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_connectivity_json_unknown_state_blocks(self):
        self.wr(self.system / CJ_REL, CONN_STOCK + b'"exec": "/eso/bin/apps/btstack"\n')
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_transform_refuses_anything_but_exactly_one_match(self):
        awk = REPO / "modules/profiles" / PROFILE / AWK_REL
        self.assertEqual(run_awk(awk, CONN_STOCK)[0], 0)
        self.assertNotEqual(run_awk(awk, b'{"exec": "/eso/other"}\n')[0], 0)
        self.assertNotEqual(run_awk(awk, CONN_STOCK + b'"exec": "/eso/bin/apps/btstack"\n')[0], 0)
        self.assertNotEqual(run_awk(awk, b'{"name": "/eso/bin/apps/btstack"}\n')[0], 0)
        rc, out = run_awk(awk, CONN_STOCK)
        self.assertEqual(out.count(b"\n"), CONN_STOCK.count(b"\n"))

    def test_foreign_change_of_connectivity_json_blocks_uninstall(self):
        self.assertEqual(self.apply().returncode, 0)
        self.wr(self.system / CJ_REL, b"changed later\n")
        before = self.unit_tree()
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_package_without_module_over_module_install_blocks(self):
        self.assertEqual(self.apply().returncode, 0)
        self.with_wireless = False
        self.build_package()
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("this package does not ship it", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_interrupted_apply_rerun_ends_in_same_state(self):
        ref = self.apply()
        self.assertEqual(ref.returncode, 0)
        refcj = self.cj()
        for point in ("after_payload", "variants_mid", "after_variants", "after_receipts", "before_lsd_write"):
            shutil.rmtree(self.unit, True)
            shutil.rmtree(self.sd, True)
            self.sd.mkdir()
            self.build_unit()
            r = self.apply(env={"MIBR_INSTALL_FAIL_AT": point})
            self.assertEqual(r.returncode, 99, (point, r.stdout))
            r = self.apply()
            self.assertEqual(r.returncode, 0, (point, r.stdout))
            self.assertEqual(self.cj(), refcj, point)
            self.assertEqual(self.lsd().count(b"# MIBR-RUNTIME BEGIN"), 1, point)
            self.assertEqual(self.run_inst("--uninstall").returncode, 0, point)
            self.assertEqual(self.cj(), CONN_STOCK, point)
            self.assertFalse(self.cpm().exists(), point)


class TestModuleAbsent(WirelessBase):
    with_wireless = False

    def test_base_package_leaves_wireless_places_alone(self):
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.cj(), CONN_STOCK)
        self.assertFalse(self.cpm().exists())
        self.assertFalse(self.ota_file().exists())
        self.assertFalse((self.new / "addons").exists())
        self.assertIn("MIBRW_ON", self.lsd().decode())
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertEqual(self.lsd(), base.LSD_STOCK)


class TestLsdGate(unittest.TestCase):
    """The wireless gate inside the MIBR-RUNTIME block: marker 0/1 and MIBR_LOAD 0/1 under every available shell."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="mibrgate-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.block = (REPO / "installer/config/lsd-block.txt").read_text()
        (self.tmp / "config/features").mkdir(parents=True)
        (self.tmp / "addons/wireless/config").mkdir(parents=True)
        (self.tmp / "state/boot").mkdir(parents=True)
        self.j1 = self.tmp / "j1.jar"
        self.j2 = self.tmp / "j2.jar"
        self.j1.write_text("x")
        self.j2.write_text("x")

    def marker(self, value):
        p = self.tmp / "config/features/mibr-wireless.enabled"
        if value is None:
            if p.exists():
                p.unlink()
        else:
            p.write_text(value)

    def jarlist(self, text):
        (self.tmp / "addons/wireless/config/hmi-jars.list").write_text(text)

    def run_gate(self, shell, disabled=False):
        d = self.tmp / "state/boot/disabled"
        if disabled:
            d.write_text("1\n")
        elif d.exists():
            d.unlink()
        s = self.tmp / "gate.sh"
        text = self.block.replace("/mnt/app/root/mibr", str(self.tmp))
        s.write_text("#!/bin/sh\nBOOTCLASSPATH='stock'\nVMOPTIONS=''\nBASE_DIR=/x\n" + text
                     + "\necho \"BCP=[$BOOTCLASSPATH]\"\necho \"LOAD=$MIBR_LOAD\"\n")
        r = subprocess.run([shell, str(s)], capture_output=True, text=True, timeout=30)
        self.assertEqual(r.returncode, 0, (shell, r.stdout, r.stderr))
        lines = r.stdout.splitlines()
        return [l for l in lines if l.startswith("BCP=")][0], [l for l in lines if l.startswith("LOAD=")][0]

    def test_gate_matrix(self):
        self.jarlist("# generated\n%s\n\n%s\n/nonexistent/x.jar\n" % (self.j1, self.j2))
        for shell in SHELLS:
            with self.subTest(shell=shell):
                for value, expect in (("1\n", True), ("1", True), ("0\n", False), ("", False), ("yes\n", False), (None, False)):
                    self.marker(value)
                    bcp, load = self.run_gate(shell)
                    self.assertEqual("-Xbootclasspath/p:%s" % self.j1 in bcp, expect, (shell, value, bcp))
                    self.assertEqual("-Xbootclasspath/p:%s" % self.j2 in bcp, expect, (shell, value, bcp))
                    self.assertNotIn("nonexistent", bcp)
                    self.assertEqual(load, "LOAD=1")
                    if expect:
                        self.assertLess(bcp.index(str(self.j1)), bcp.index(str(self.j2)))
                # boot guard says no (kill switch): MIBR_LOAD=0, nothing of MIBR or of the module is loaded
                self.marker("1\n")
                bcp, load = self.run_gate(shell, disabled=True)
                self.assertEqual(load, "LOAD=0")
                self.assertNotIn("Xbootclasspath", bcp)

    def test_gate_without_list_or_with_only_comments_is_harmless(self):
        self.marker("1\n")
        for shell in SHELLS:
            with self.subTest(shell=shell):
                lst = self.tmp / "addons/wireless/config/hmi-jars.list"
                if lst.exists():
                    lst.unlink()
                bcp, load = self.run_gate(shell)
                self.assertNotIn(str(self.tmp), bcp)
                self.jarlist("# only a comment\n")
                bcp, _ = self.run_gate(shell)
                self.assertNotIn(str(self.tmp), bcp)

    def test_gate_no_trailing_newline_and_duplicates(self):
        self.marker("1\n")
        self.jarlist("%s\n%s" % (self.j1, self.j1))
        for shell in SHELLS:
            with self.subTest(shell=shell):
                bcp, _ = self.run_gate(shell)
                self.assertEqual(bcp.count(str(self.j1)), 1, bcp)


if __name__ == "__main__":
    unittest.main()
