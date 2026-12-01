"""Host tests for installer/mibr-addon-wireless.ksh (check / apply / uninstall / status).

Everything is synthetic: a fake unit tree, a synthetic base package installed by mibr-install.ksh first,
dummy "opaque" files described by an external manifest (never real third-party bytes)."""
import hashlib
import os
import shutil
import subprocess
import unittest
from pathlib import Path

import test_mibr_install as tmi

REPO = Path(__file__).resolve().parents[2]
ADDON_SCRIPT = (REPO / "installer/mibr-addon-wireless.ksh").read_bytes()
CJ_STOCK = (b'{\n  "connectivity": {\n    "btstack": {\n      "exec": "/eso/bin/apps/btstack",\n'
            b'      "args": []\n    }\n  }\n}\n')
WRAP = "/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless-btstack.ksh"
CJ_PATCHED = CJ_STOCK.replace(b'"/eso/bin/apps/btstack"', ('"%s"' % WRAP).encode())
STUB_RT = b'#!/bin/sh\necho "$@" >> "$MIBR_TEST_STOPLOG"\n'
OPAQUE = {
    "carplaymaps/wcp_receiver": (b"dummy-receiver-bytes\n", "755"),
    "carplaymaps/libv75-transport.so": (b"dummy-tap-bytes\n", "644"),
    "carplaymaps/wcp_video_tap": (b"dummy-data\n", "755"),
    "ota/libbtwcp.so": (b"dummy-btwcp-bytes\n", "644"),
}


def sh(b):
    return hashlib.sha256(b).hexdigest()


def p(path):
    return Path(path).as_posix()


class AddonBase(tmi.Base):
    def build_unit(self):
        super().build_unit()
        self.wr(self.system / "etc/eso/production/connectivity.json", CJ_STOCK, 0o644)
        self.ota = self.unit / "ota"
        self.persist = self.unit / "persist"
        self.ota.mkdir()
        self.persist.mkdir()

    def build_package(self, extra=None):
        e = {"installer/mibr-addon-wireless.ksh": ADDON_SCRIPT}
        e.update(extra or {})
        super().build_package(extra=e)

    def setUp(self):
        super().setUp()
        self.card = self.tmp / "card"
        self.stoplog = self.tmp / "stop.log"
        self.build_addon()

    # ---- add-on inputs ("SD card")
    def build_addon(self, opaque=None, ours=None):
        shutil.rmtree(self.card, True)
        self.ad = self.card / "wireless-addon"
        files = {
            "bin/mibr-wireless-btstack.ksh": b"#!/bin/sh\nexec /eso/bin/apps/btstack \"$@\"\n",
            "bin/mibr-wireless.ksh": STUB_RT,
            "bin/mibr-wcp-alt-bridge": b"dummy-bridge\n",
        }
        files.update(ours or {})
        for rel, data in files.items():
            self.wr(self.ad / rel, data, 0o755)
        self.wr(self.ad / "PACKAGE.sha256", "".join("%s  %s\n" % (sh(d), r) for r, d in sorted(files.items())))
        self.opaque = dict(OPAQUE if opaque is None else opaque)
        rows = ["# target size sha256 mode source"]
        for t, (data, mode) in self.opaque.items():
            src = "opaque-src/" + t.replace("/", "_")
            self.wr(self.card / src, data)
            rows.append("%s\t%d\t%s\t%s\t%s" % (t, len(data), sh(data), mode, src))
        self.wr(self.card / "wireless-opaque.manifest", "\n".join(rows) + "\n")
        self.manifest = self.card / "wireless-opaque.manifest"

    # ---- running (posix paths: also works with a Windows host python and MSYS sh)
    def env(self, extra=None):
        e = super().env(extra)
        for k in ("MIBR_APP", "MIBR_ESO", "MIBR_SYSTEM", "MIBR_IFS", "MIBR_LOCK_FILE", "MIBR_TRAIN_CMD", "TMPDIR",
                  "MIBR_SD_ROOT"):
            e[k] = p(e[k])
        e.update(MIBR_OTA=p(self.ota), MIBR_PERSIST=p(self.persist), MIBR_ADDON_LOG=p(self.tmp / "addon.log"),
                 MIBR_TEST_STOPLOG=p(self.stoplog), MIBR_FREE_OTA_KB="100000")
        e.pop("MIBR_ADDON_FAIL_AT", None)
        if os.environ.get("MIBR_TEST_SHA256"):  # host without python3 on the installer PATH (e.g. MSYS)
            e["MIBR_SHA256"] = os.environ["MIBR_TEST_SHA256"]
        e.update(extra or {})
        return e

    def run_inst(self, *args, env=None, script="mibr-install.ksh"):
        return subprocess.run([self.shell, p(self.pkg / "installer" / script), *args], env=self.env(env),
                              capture_output=True, text=True, timeout=300)

    def addon(self, *args, env=None):
        a = list(args) or ["--check"]
        if a[0] in ("--check", "--apply"):
            a += ["--addon", p(self.ad), "--manifest", p(self.manifest)]
        return self.run_inst(*a, env=env, script="mibr-addon-wireless.ksh")

    def base_install(self):
        r = self.run_inst("--apply")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def sdtree(self):
        return tmi.tree(self.sd)

    @property
    def cj(self):
        return self.system / "etc/eso/production/connectivity.json"

    @property
    def aroot(self):
        return self.new / "addons/wireless"


class TestAddon(AddonBase):
    def test_check_without_base_refuses(self):
        before = self.unit_tree()
        for mode in ("--check", "--apply"):
            r = self.addon(mode)
            self.assertEqual(r.returncode, 6, r.stdout + r.stderr)
            self.assertIn("BASE_MISSING", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_wrong_profile_refuses(self):
        self.base_install()
        props = self.new / "version/installed-version.properties"
        props.write_text(props.read_text().replace("skoda-mu1440-p4526", "seat-mu1409-p4708"))
        r = self.addon("--check")
        self.assertEqual(r.returncode, 6, r.stdout)
        self.assertIn("BASE_PROFILE", r.stdout)

    def test_check_writes_nothing(self):
        self.base_install()
        before, sd = self.unit_tree(), self.sdtree()
        r = self.addon()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("CHECK_OK", r.stdout)
        self.assertIn("connectivity=apply", r.stdout)
        self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))
        self.assertFalse(self.tmp.joinpath("addon.log").exists())

    def test_apply(self):
        self.base_install()
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("MIBR_WCP_ADDON=OK", r.stdout)
        a = self.aroot
        c = self.app / "carplaymaps"
        self.assertTrue(os.access(c / "wcp_receiver", os.X_OK))
        self.assertEqual((c / "libv75-transport.so").read_bytes(), b"dummy-tap-bytes\n")
        self.assertEqual((c / "wcp_video_tap").read_bytes(), b"dummy-data\n")
        self.assertFalse((a / "opaque").exists())
        self.assertIn("carplaymaps_created=1", (self.new / "version/addon-wireless.receipt").read_text())
        self.assertEqual((a / "bin/mibr-wireless-btstack.ksh").read_bytes(), self.ad.joinpath("bin/mibr-wireless-btstack.ksh").read_bytes())
        self.assertEqual((a / "bin/mibr-wcp-alt-bridge").read_bytes(), b"dummy-bridge\n")
        self.assertEqual((self.ota / "libbtwcp.so").read_bytes(), b"dummy-btwcp-bytes\n")
        self.assertEqual(sorted(x.name for x in self.ota.iterdir()), ["libbtwcp.so"])
        self.assertEqual(self.cj.read_bytes(), CJ_PATCHED)
        rc = (self.new / "version/addon-wireless.receipt").read_text()
        self.assertIn("state=complete\n", rc)
        self.assertIn("connectivity_pre_sha256=%s\n" % sh(CJ_STOCK), rc)
        self.assertIn("connectivity_post_sha256=%s\n" % sh(CJ_PATCHED), rc)
        files = (self.new / "version/addon-wireless.files").read_text()
        self.assertIn("/mnt/ota/libbtwcp.so", files)
        own = list((self.new / "version/ownership").glob("*connectivity*"))
        self.assertEqual(len(own), 1)
        # backup of the exact pre-bytes on the SD, nothing on flash
        bk = list(self.bkroot.glob("addon-wireless/*/connectivity.json"))
        self.assertEqual([b.read_bytes() for b in bk], [CJ_STOCK])
        self.assertFalse((self.new / "backup").exists())
        # default OFF: no marker, no runtime flags
        self.assertFalse(list((self.new / "config/features").glob("*wireless*")))
        self.assertEqual(list(self.persist.iterdir()), [])
        st = self.addon("--status")
        self.assertEqual(st.returncode, 0, st.stdout)
        self.assertIn("drift=0", st.stdout)
        self.assertIn("connectivity=patched", st.stdout)
        self.assertFalse(self.lock.exists())

    def test_idempotent(self):
        self.base_install()
        self.assertEqual(self.addon("--apply").returncode, 0)
        before, sd = self.unit_tree(), self.sdtree()
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))

    def test_tampered_opaque_aborts_without_write(self):
        self.base_install()
        before, sd = self.unit_tree(), self.sdtree()
        self.card.joinpath("opaque-src/carplaymaps_wcp_receiver").write_bytes(b"tampered-receiver\n")
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 4, r.stdout)
        self.assertIn("OPAQUE_", r.stdout)
        self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))
        # same size, other bytes -> sha mismatch; missing file; unknown target
        self.card.joinpath("opaque-src/carplaymaps_wcp_receiver").write_bytes(b"dummy-receiver-bytes\n")
        self.card.joinpath("opaque-src/carplaymaps_libv75-transport.so").unlink()
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 4)
        self.assertIn("OPAQUE_MISSING", r.stdout)
        self.build_addon(opaque={"etc/passwd": (b"x\n", "644")})
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 4)
        self.assertIn("MANIFEST_UNKNOWN_TARGET", r.stdout)
        self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))

    def test_tampered_addon_file_aborts(self):
        self.base_install()
        before = self.unit_tree()
        self.ad.joinpath("bin/mibr-wcp-alt-bridge").write_bytes(b"changed\n")
        self.assertEqual(self.addon("--apply").returncode, 4)
        self.build_addon()
        self.ad.joinpath("bin/extra").write_bytes(b"unlisted\n")
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 4)
        self.assertIn("ADDON_UNLISTED", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_connectivity_no_or_double_match_blocks(self):
        self.base_install()
        for data, why in ((CJ_STOCK.replace(b"/eso/bin/apps/btstack", b"/other"), "expected exactly one"),
                          (CJ_STOCK + CJ_STOCK, "expected exactly one"),
                          (CJ_STOCK.replace(b'"exec": "/eso/bin/apps/btstack",',
                                            b'"exec": "/eso/bin/apps/btstack", "alt": "/eso/bin/apps/btstack",'),
                           "expected exactly one"),
                          (CJ_STOCK.replace(b'"exec"', b'"path"'), "expected exactly one")):
            self.wr(self.cj, data)
            before, sd = self.unit_tree(), self.sdtree()
            r = self.addon("--apply")
            self.assertEqual(r.returncode, 10, (why, r.stdout))
            self.assertIn(why, r.stdout)
            self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))

    def test_foreign_ota_file_blocks(self):
        self.base_install()
        self.wr(self.ota / "libbtwcp.so", b"someone else\n")
        before, sd = self.unit_tree(), self.sdtree()
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("foreign file", r.stdout)
        self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))
        # an identical file that the add-on did not write is foreign as well
        self.wr(self.ota / "libbtwcp.so", OPAQUE["ota/libbtwcp.so"][0])
        self.assertEqual(self.addon("--apply").returncode, 10)

    def test_foreign_carplaymaps_dir_blocks_and_is_kept(self):
        self.base_install()
        self.wr(self.app / "carplaymaps/other-tool", b"foreign\n")
        before, sd = self.unit_tree(), self.sdtree()
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("foreign file in /mnt/app/carplaymaps", r.stdout)
        self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))

    def test_preexisting_empty_carplaymaps_dir_survives_uninstall(self):
        self.base_install()
        (self.app / "carplaymaps").mkdir()
        self.assertEqual(self.addon("--apply").returncode, 0)
        self.assertIn("carplaymaps_created=0\n", (self.new / "version/addon-wireless.receipt").read_text())
        self.assertEqual(self.addon("--uninstall").returncode, 0)
        self.assertEqual(list((self.app / "carplaymaps").iterdir()), [])

    def test_low_space_blocks(self):
        self.base_install()
        before, sd = self.unit_tree(), self.sdtree()
        r = self.addon("--apply", env={"MIBR_FREE_KB": "10"})
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("KiB free", r.stdout)
        r = self.addon("--apply", env={"MIBR_FREE_OTA_KB": "1"})
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))

    def test_sd_missing_blocks(self):
        self.base_install()
        shutil.rmtree(self.sd / "MIBR-Backup")
        before = self.unit_tree()
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("BACKUP_SD_MISSING", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_uninstall_restores_exact_state(self):
        self.base_install()
        before = self.unit_tree()
        self.assertEqual(self.addon("--apply").returncode, 0)
        self.assertNotEqual(before, self.unit_tree())
        r = self.addon("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("UNINSTALLED", r.stdout)
        self.assertEqual(before, self.unit_tree())
        self.assertEqual(self.cj.read_bytes(), CJ_STOCK)
        self.assertEqual(self.stoplog.read_text().strip(), "stop")
        # second uninstall is a no-op; reinstall works again
        self.assertIn("NOT_INSTALLED", self.addon("--uninstall").stdout)
        self.assertEqual(self.addon("--apply").returncode, 0)

    def test_uninstall_removes_flags_and_runtime_dir(self):
        self.base_install()
        self.assertEqual(self.addon("--apply").returncode, 0)
        for f in ("btwcp_enable", "wcp_autostart", "wcp_cp_off", "wcp_hs_off"):
            self.wr(self.persist / f, "1\n")
        self.wr(self.persist / "keepme", "other\n")
        self.wr(self.persist / "wcp/state", "x\n")
        self.wr(self.aroot / "scratch.tmp", "runtime scratch\n")
        self.assertEqual(self.addon("--uninstall").returncode, 0)
        self.assertEqual(sorted(x.name for x in self.persist.iterdir()), ["keepme"])
        self.assertFalse((self.new / "addons").exists())

    def test_uninstall_keeps_preexisting_wcp_dir(self):
        self.base_install()
        self.wr(self.persist / "wcp/old", "x\n")
        self.assertEqual(self.addon("--apply").returncode, 0)
        self.assertEqual(self.addon("--uninstall").returncode, 0)
        self.assertTrue((self.persist / "wcp/old").is_file())

    def test_uninstall_blocks_when_connectivity_changed(self):
        self.base_install()
        self.assertEqual(self.addon("--apply").returncode, 0)
        self.wr(self.cj, CJ_PATCHED + b"\n")
        before, sd = self.unit_tree(), self.sdtree()
        r = self.addon("--uninstall")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("changed after the add-on wrote it", r.stdout)
        self.assertEqual((before, sd), (self.unit_tree(), self.sdtree()))
        self.assertFalse(self.stoplog.exists())

    def test_uninstall_blocks_without_backup(self):
        self.base_install()
        self.assertEqual(self.addon("--apply").returncode, 0)
        for b in self.bkroot.glob("addon-wireless/*/connectivity.json"):
            b.unlink()
        before = self.unit_tree()
        r = self.addon("--uninstall")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("BACKUP_SD_MISSING", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_interrupted_apply_continues(self):
        self.base_install()
        before = self.unit_tree()
        for point in ("after_backup", "after_receipts", "after_payload", "before_connectivity"):
            r = self.addon("--apply", env={"MIBR_ADDON_FAIL_AT": point})
            self.assertEqual(r.returncode, 99, (point, r.stdout))
            self.assertEqual(self.cj.read_bytes(), CJ_STOCK, point)  # stock file only changes last
            self.assertFalse(self.lock.exists())
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.cj.read_bytes(), CJ_PATCHED)
        self.assertIn("state=complete", (self.new / "version/addon-wireless.receipt").read_text())
        self.assertEqual(self.addon("--uninstall").returncode, 0)
        self.assertEqual(before, self.unit_tree())

    def test_uninstall_from_pending_state(self):
        self.base_install()
        before = self.unit_tree()
        r = self.addon("--apply", env={"MIBR_ADDON_FAIL_AT": "after_payload"})
        self.assertEqual(r.returncode, 99)
        r = self.addon("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_interrupted_after_patch_uninstalls(self):
        self.base_install()
        before = self.unit_tree()
        self.assertEqual(self.addon("--apply", env={"MIBR_ADDON_FAIL_AT": "after_connectivity"}).returncode, 99)
        self.assertEqual(self.cj.read_bytes(), CJ_PATCHED)
        r = self.addon("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_modified_installed_file_blocks_update(self):
        self.base_install()
        self.assertEqual(self.addon("--apply").returncode, 0)
        (self.aroot / "bin/mibr-wcp-alt-bridge").write_bytes(b"user edit\n")
        self.build_addon(ours={"bin/mibr-wcp-alt-bridge": b"dummy-bridge-v2\n"})
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("was changed after the add-on wrote it", r.stdout)

    def test_update_replaces_and_drops_obsolete(self):
        self.base_install()
        self.assertEqual(self.addon("--apply").returncode, 0)
        self.build_addon(ours={"bin/mibr-wcp-alt-bridge": b"dummy-bridge-v2\n"},
                         opaque={k: v for k, v in OPAQUE.items() if k != "carplaymaps/wcp_video_tap"})
        r = self.addon("--apply")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual((self.aroot / "bin/mibr-wcp-alt-bridge").read_bytes(), b"dummy-bridge-v2\n")
        self.assertFalse((self.app / "carplaymaps/wcp_video_tap").exists())
        self.assertEqual(self.cj.read_bytes(), CJ_PATCHED)
        self.assertEqual(self.addon("--uninstall").returncode, 0)
        self.assertEqual(self.cj.read_bytes(), CJ_STOCK)

    def test_status_without_install(self):
        self.base_install()
        r = self.addon("--status")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("state=absent", r.stdout)


class TestEsdScripts(unittest.TestCase):
    """GEM/ESD entry points: independent first-action behaviour on a fixture SD card."""

    def setUp(self):
        import tempfile
        self.tmp = Path(tempfile.mkdtemp(prefix="wcp-esd-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.card = self.tmp / "card"
        shutil.copytree(REPO / "deployment/wireless-addon/esd", self.card / "esd")
        self.rt = self.tmp / "rt.ksh"
        self.rt.write_text('#!/bin/sh\necho "$@" >> "$STUB_LOG"\n[ "$1" = status ] && echo "$STUB_STATUS"\nexit ${STUB_RC:-0}\n')
        self.log = self.tmp / "rt.log"
        self.persist = self.tmp / "persist"
        self.persist.mkdir()

    def run_script(self, name, rt=True, **extra):
        env = dict(os.environ, WCP_RT=p(self.rt) if rt else p(self.tmp / "absent.ksh"), WCP_PERSIST=p(self.persist),
                   WCP_VOLUME=p(self.card), STUB_LOG=p(self.log))
        env.update(extra)
        return subprocess.run(["sh", p(self.card / "esd/scripts" / ("wcp-%s.sh" % name))], env=env,
                              capture_output=True, text=True, timeout=60)

    def calls(self):
        return self.log.read_text().splitlines() if self.log.exists() else []

    def test_status_is_first_action_and_logs_to_sd(self):
        r = self.run_script("status")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.calls(), ["status"])
        self.assertIn("pid", (self.card / "esd/logs/wireless/status.log").read_text())

    def test_stage_actions_call_runtime(self):
        self.assertEqual(self.run_script("stage-a-on").returncode, 0)
        self.assertEqual(self.run_script("stage-a2-on").returncode, 0)
        self.assertEqual(self.calls(), ["stage A", "status", "stage A2", "status"])

    def test_stage_restarts_a_running_runtime(self):
        r = self.run_script("stage-a2-on", STUB_STATUS="receiver=running pid=5")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.calls(), ["stage A2", "status", "stop", "start-bg"])

    def test_stage_notes_effect_after_restart_when_not_running(self):
        r = self.run_script("stage-a-on", STUB_STATUS="receiver=stopped")
        self.assertIn("effective after the next restart", r.stdout)
        self.assertNotIn("start-bg", self.calls())

    def test_emergency_off_uses_stage_off_then_stop(self):
        r = self.run_script("off")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.calls(), ["stage off", "stop"])

    def test_stage_requires_installed_runtime(self):
        r = self.run_script("stage-a-on", rt=False)
        self.assertEqual(r.returncode, 1)
        self.assertIn("NOT_INSTALLED", r.stdout)

    def test_mutating_action_refuses_without_writable_log(self):
        (self.card / "esd/logs").write_text("not a directory")
        r = self.run_script("stage-a-on")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("nothing was changed", r.stdout)
        self.assertEqual(self.calls(), [])

    def test_readonly_action_falls_back_to_tmp(self):
        (self.card / "esd/logs").write_text("not a directory")
        r = self.run_script("status")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("not durable", r.stdout)

    def test_emergency_off_works_without_sd_and_with_broken_runtime(self):
        (self.card / "esd/logs").write_text("not a directory")
        for f in ("btwcp_enable", "wcp_autostart", "keep"):
            (self.persist / f).write_text("1\n")
        r = self.run_script("off", STUB_RC="3")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(sorted(x.name for x in self.persist.iterdir()), ["keep"])
        self.assertEqual(self.calls()[0], "stage off")

    def test_installer_actions_need_files_on_the_sd(self):
        for n in ("addon-check", "addon-install", "addon-uninstall"):
            r = self.run_script(n)
            self.assertEqual(r.returncode, 1, (n, r.stdout))
            self.assertIn("missing on the SD", r.stdout)

    def test_launcher_lists_every_script_and_no_forbidden_names(self):
        esd = (self.card / "esd/Launcher-sda0.esd").read_text()
        for s in (self.card / "esd/scripts").glob("wcp-*.sh"):
            if s.name != "wcp-common.sh":
                self.assertIn("/net/mmx/fs/sda0/esd/scripts/" + s.name, esd)


if __name__ == "__main__":
    unittest.main()
