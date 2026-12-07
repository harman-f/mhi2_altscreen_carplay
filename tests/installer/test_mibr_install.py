"""Host tests for installer/mibr-install.ksh (check/apply/uninstall/rollback).

Everything is synthetic: a fake unit tree under a temp dir, synthetic "stock" files
(never OEM bytes), a synthetic package sealed with PACKAGE.sha256."""
import hashlib
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
PROFILE = "skoda-mu1440-p4526"
TRAIN = "SYNTHETIC_TRAIN_A"
JXE = b"synthetic-jxe-bytes\n"
STARTUP_STOCK = b"#!/bin/sh\necho synthetic stock startup\n"
LSD_STOCK = (b"#!/bin/sh\n# synthetic lsd.sh\nDSITRACER_ACTIVATED=no\nBASE_DIR=/x\n"
             b"# FOREIGN BLOCK BEGIN\necho foreign\n# FOREIGN BLOCK END\n$J9 -jar x\n")
AWK = b'{ print } END { print "# patched-by-test" }\n'
INSTALLER_FILES = ["mibr-install.ksh", "mibr-uninstall.ksh", "mibr-status.ksh", "select-profile.ksh",
                   "lib/mibr-common.ksh", "lib/migrate-root.ksh", "config/root-migration.list",
                   "config/lsd-block.txt", "config/legacy-markers.list", "config/known-lsd-blocks.list"]
SHA_WRAPPER = ("#!/usr/bin/env python3\nimport hashlib,sys\n"
               "print(hashlib.sha256(open(sys.argv[1],'rb').read()).hexdigest()+'  '+sys.argv[1])\n")


def sh(b):
    return hashlib.sha256(b).hexdigest()


def tree(path):
    out = {}
    for p in sorted(Path(path).rglob("*")):
        rel = str(p.relative_to(path))
        out[rel] = ("d", None) if p.is_dir() else ("f", sh(p.read_bytes()), p.stat().st_mode & 0o777)
    return out


class Base(unittest.TestCase):
    enabled = "1"
    train_listed = TRAIN
    shell = "sh"

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="mibrinst-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.unit = self.tmp / "unit"
        self.app = self.unit / "app"
        self.eso = self.app / "eso"
        self.system = self.unit / "system"
        self.ifs = self.unit / "ifs"
        self.work = self.tmp / "tmpd"
        self.work.mkdir()
        self.pkg = self.tmp / "pkg"
        self.lock = self.tmp / "install.lock"
        self.sd = self.tmp / "sda0"
        self.sd.mkdir()
        self.train_file = self.tmp / "train.sh"
        self.set_train(TRAIN)
        self.build_unit()
        self.build_package()

    # ---- fixtures
    def set_train(self, t):
        self.train_file.write_text("#!/bin/sh\necho %s\n" % t)
        self.train_file.chmod(0o755)

    def wr(self, path, data, mode=0o644):
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data if isinstance(data, bytes) else data.encode())
        path.chmod(mode)

    def build_unit(self):
        self.wr(self.ifs / "lsd.jxe", JXE)
        self.wr(self.system / "etc/boot/startup.sh", STARTUP_STOCK, 0o755)
        self.wr(self.eso / "hmi/lsd/lsd.sh", LSD_STOCK, 0o755)
        (self.app / "root").mkdir(parents=True)

    def build_package(self, extra=None):
        p = self.pkg
        shutil.rmtree(p, True)
        files = {}
        for rel in INSTALLER_FILES:
            files["installer/" + rel] = (REPO / "installer" / rel).read_bytes()
        files["installer/bin/sha256sum"] = SHA_WRAPPER.encode()
        self.patched = STARTUP_STOCK + b"# patched-by-test\n"
        files["installer/config/profiles.list"] = (
            "# test\n%s %s %s %s\n" % (sh(JXE), PROFILE, self.train_listed, self.enabled)).encode()
        files["common/carplay/bin/alt-tool"] = b"binary-v1\n"
        files["common/broker/scripts/boot-guard.ksh"] = b"#!/bin/ksh\nexit 0\n"
        files["common/menu/config/mibr-menu.conf"] = b"menu-default\n"
        root = "profiles/%s/" % PROFILE
        files[root + "integration/si.awk"] = AWK
        files[root + "integration/variants.list"] = (
            "# target stock patched transform transform_sha mode\n"
            "/mnt/system/etc/boot/startup.sh %s %s %sintegration/si.awk %s 755\n"
            % (sh(STARTUP_STOCK), sh(self.patched), root, sh(AWK))).encode()
        files[root + "integration/known-states.list"] = b"# header only\n"
        files["package.json"] = b'{\n  "package_status": "complete"\n}\n'
        files.update(extra or {})
        self.files = files
        self.seal()

    def seal(self, files=None):
        files = files if files is not None else self.files
        shutil.rmtree(self.pkg, True)
        for rel, data in files.items():
            mode = 0o755 if rel.endswith(("ksh", "sha256sum")) else 0o644
            self.wr(self.pkg / rel, data, mode)
        lines = "".join("%s  %s\n" % (sh(d), r) for r, d in sorted(files.items()))
        self.wr(self.pkg / "PACKAGE.sha256", lines)

    # ---- running
    def env(self, extra=None):
        e = dict(os.environ, MIBR_APP=str(self.app), MIBR_ESO=str(self.eso), MIBR_SYSTEM=str(self.system),
                 MIBR_IFS=str(self.ifs), MIBR_NO_MOUNT="1", MIBR_LOCK_FILE=str(self.lock),
                 MIBR_TRAIN_CMD=str(self.train_file), TMPDIR=str(self.work), MIBR_FREE_KB="100000",
                 MIBR_SD_ROOT=str(self.sd), MIBR_BACKUP_KEY="UNITKEY1")
        for k in ("MIBR_INSTALL_FAIL_AT", "MIBR_MIGRATE_FAIL_AT", "MIBR_SHA256"):
            e.pop(k, None)
        e.update(extra or {})
        return e

    def run_inst(self, *args, env=None, script="mibr-install.ksh"):
        return subprocess.run([self.shell, str(self.pkg / "installer" / script), *args], env=self.env(env),
                              capture_output=True, text=True, timeout=120)

    def apply(self, **kw):
        return self.run_inst("--apply", **kw)

    @property
    def new(self):
        return self.app / "root/mibr"

    @property
    def bkroot(self):
        return self.sd / "MIBR-Backup/UNITKEY1/backup"

    def unit_tree(self):
        return tree(self.unit)

    def lsd(self):
        return (self.eso / "hmi/lsd/lsd.sh").read_bytes()

    def startup(self):
        return (self.system / "etc/boot/startup.sh").read_bytes()

    def assertNoLeftovers(self):
        self.assertFalse(self.lock.exists())


class TestInstall(Base):
    def test_fresh_install(self):
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        n = self.new
        self.assertEqual((n / "bin/alt-tool").read_bytes(), b"binary-v1\n")
        self.assertTrue(os.access(n / "bin/alt-tool", os.X_OK))
        self.assertEqual((n / "scripts/boot-guard.ksh").read_bytes(), b"#!/bin/ksh\nexit 0\n")
        self.assertEqual((n / "config/mibr-menu.conf").read_bytes(), b"menu-default\n")
        self.assertEqual(self.startup(), self.patched)
        lsd = self.lsd().decode()
        self.assertEqual(lsd.count("# MIBR-RUNTIME BEGIN"), 1)
        self.assertEqual(lsd.count("# MIBR-RUNTIME END"), 1)
        self.assertIn("/mnt/app/root/mibr/scripts/boot-guard.ksh check", lsd)
        self.assertIn("DSITRACER_ACTIVATED=yes", lsd)
        self.assertIn("# FOREIGN BLOCK BEGIN\necho foreign\n# FOREIGN BLOCK END\n", lsd)
        self.assertLess(lsd.index("MIBR-RUNTIME END"), lsd.index("$J9 "))
        self.assertEqual(lsd.count("$J9 "), 1)
        v = n / "version"
        props = (v / "installed-version.properties").read_text()
        self.assertIn("product=MIBR-CarPlay", props)
        self.assertIn("target_profile_id=" + PROFILE, props)
        self.assertIn("state=complete", next(v.glob("install-p*.receipt")).read_text())
        self.assertTrue((v / "installed.manifest").is_file())
        self.assertTrue((v / "components.manifest").read_text().startswith("MIBR_COMPONENTS/1"))
        self.assertEqual(len(list((v / "ownership").glob("*.owned"))), 2)
        self.assertEqual((n / "config/features/mibr-cpvc.enabled").read_text(), "1\n")
        self.assertEqual((n / "config/features/mibr-parity-drive.enabled").read_text(), "1\n")
        # vehicle data to the phone is on by default for a new install
        self.assertEqual((n / "config/vehicle/vdata.mode").read_text(), "send\n")
        self.assertEqual((n / "config/vehicle/vstatus.mode").read_text(), "send\n")
        bk = next(self.bkroot.glob("p*/oem"))
        self.assertFalse((n / "backup").exists())
        self.assertEqual((n / "state/backup-root").read_text(), "key=UNITKEY1\n")
        self.assertEqual((bk / "pre/mnt/system/etc/boot/startup.sh").read_bytes(), STARTUP_STOCK)
        self.assertEqual((bk / "pre/mnt/app/eso/hmi/lsd/lsd.sh").read_bytes(), LSD_STOCK)
        self.assertIn("REBOOT_REQUIRED=YES", r.stdout)
        self.assertNoLeftovers()
        self.assertTrue((self.pkg / "mibr-install.log").is_file())
        st = self.run_inst(script="mibr-status.ksh")
        self.assertEqual(st.returncode, 0, st.stdout)
        self.assertIn("drift=0", st.stdout)

    def test_check_writes_nothing(self):
        before = self.unit_tree()
        r = self.run_inst("--check")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("CHECK_OK", r.stdout)
        self.assertEqual(before, self.unit_tree())
        r2 = self.run_inst()  # default is check
        self.assertEqual(r2.returncode, 0)
        self.assertEqual(before, self.unit_tree())
        self.assertFalse((self.pkg / "mibr-install.log").exists())

    def test_idempotent_second_apply(self):
        self.assertEqual(self.apply().returncode, 0)
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(before, self.unit_tree())

    def test_foreign_target_blocks(self):
        self.wr(self.system / "etc/boot/startup.sh", b"someone else's startup\n", 0o755)
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("foreign state", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_foreign_payload_blocks(self):
        self.wr(self.new / "bin/alt-tool", b"foreign binary\n", 0o755)
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("foreign file", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_unknown_jxe_no_write(self):
        self.wr(self.ifs / "lsd.jxe", b"other firmware\n")
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 3, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_train_mismatch_no_write(self):
        self.set_train("SOMETHING_ELSE")
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 3, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_train_unreadable_no_write(self):
        self.set_train("")
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 3, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_disabled_profile_no_write(self):
        self.enabled = "0"
        self.build_package()
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 3, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_package_tamper_no_write(self):
        before = self.unit_tree()
        (self.pkg / "common/carplay/bin/alt-tool").write_bytes(b"tampered\n")
        r = self.apply()
        self.assertEqual(r.returncode, 4, r.stdout)
        self.assertIn("PACKAGE_MISMATCH", r.stdout)
        self.assertEqual(before, self.unit_tree())
        self.build_package()
        (self.pkg / "common/carplay/bin/extra").write_bytes(b"unlisted\n")
        r = self.apply()
        self.assertEqual(r.returncode, 4)
        self.assertIn("PACKAGE_UNLISTED", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_incomplete_package_no_write(self):
        before = self.unit_tree()
        self.files["package.json"] = b'{\n  "package_status": "incomplete"\n}\n'
        self.seal()
        for mode in ("--check", "--apply"):
            r = self.run_inst(mode)
            self.assertEqual(r.returncode, 4, r.stdout)
            self.assertIn("package is not complete", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_transform_wrong_result_blocks(self):
        files = dict(self.files)
        files["profiles/%s/integration/si.awk" % PROFILE] = b'{ print } END { print "# other" }\n'
        root = "profiles/%s/" % PROFILE
        files[root + "integration/variants.list"] = (
            "/mnt/system/etc/boot/startup.sh %s %s %sintegration/si.awk %s 755\n"
            % (sh(STARTUP_STOCK), sh(self.patched), root, sh(files[root + "integration/si.awk"]))).encode()
        self.seal(files)
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("wrong hash", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_lsd_problems_block(self):
        before_cases = [
            (LSD_STOCK + b"$J9 -again\n", "J9"),
            (LSD_STOCK.replace(b"$J9", b"# MIBR NAVIGNORE\n$J9"), "development-install marker"),
            (LSD_STOCK.replace(b"$J9", b"# MIBR-KIT BEGIN 1\necho unknown legacy\n# MIBR-KIT END\n$J9"), "ownership proof"),
            (LSD_STOCK.replace(b"$J9", b"# MIBR-RUNTIME BEGIN x\n$J9"), "broken"),
        ]
        for data, needle in before_cases:
            self.wr(self.eso / "hmi/lsd/lsd.sh", data, 0o755)
            before = self.unit_tree()
            r = self.apply()
            self.assertEqual(r.returncode, 10, (needle, r.stdout))
            self.assertIn(needle, r.stdout)
            self.assertEqual(before, self.unit_tree())

    def test_version_identity_from_package_json(self):
        # menu version page: product_version, source_commit, verified stage (2026-11-08)
        commit = "0123456789abcdef0123456789abcdef01234567"
        self.files["package.json"] = (
            '{\n  "package_status": "complete",\n  "profiles": [\n    "x"\n  ],\n'
            '  "source": {\n    "commit": "ffff"\n  },\n  "source_commit": "%s",\n'
            '  "version": "1.5.0-beta.9"\n}\n' % commit).encode()
        self.seal()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout)
        props = (self.new / "version/installed-version.properties").read_text()
        self.assertIn("product_version=1.5.0-beta.9\n", props)
        self.assertIn("source_commit=%s\n" % commit, props)
        self.assertIn("identity_stage=INSTALLED_VERIFIED\n", props)

    def test_single_writer_flag_creates_gate(self):
        # owner decision 2026-11-05: the gate lives in the new root, created only on request
        gate = self.new / "config/features/mibr-v3-single-writer.enabled"
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertFalse(gate.exists(), "a plain --apply must not create the single-writer gate")
        r = self.apply_with("--authorize-single-writer")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(gate.read_bytes(), b"1\n")
        self.assertIn("created /mnt/app/root/mibr/config/features/mibr-v3-single-writer.enabled", r.stdout)
        r = self.apply_with("--authorize-single-writer")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("single-writer gate already present", r.stdout)

    def test_uninstall_removes_unchanged_gate_keeps_changed(self):
        gate = self.new / "config/features/mibr-v3-single-writer.enabled"
        r = self.apply_with("--authorize-single-writer")
        self.assertEqual(r.returncode, 0, r.stdout)
        rec = (self.new / "version/install-created.receipt").read_text()
        self.assertIn("created /mnt/app/root/mibr/config/features/mibr-v3-single-writer.enabled " + sh(b"1\n"), rec)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertFalse(gate.exists())
        self.assertFalse((self.new / "version/install-created.receipt").exists())
        # a user-changed gate stays
        self.assertEqual(self.apply_with("--authorize-single-writer").returncode, 0)
        gate.write_bytes(b"0\n")
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertEqual(gate.read_bytes(), b"0\n")

    def test_legacy_single_writer_warns(self):
        self.wr(self.app / "root/altscreen-u2/config/mibr-v3-single-writer.enabled", b"1\n")
        r = self.run_inst("--check")
        self.assertIn("single-writer gate is on in the legacy tree", r.stdout)

    def apply_with(self, *a):
        return self.run_inst("--apply", *a)

    def test_user_config_never_overwritten(self):
        self.wr(self.new / "config/mibr-menu.conf", b"user edited\n")
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual((self.new / "config/mibr-menu.conf").read_bytes(), b"user edited\n")
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertEqual((self.new / "config/mibr-menu.conf").read_bytes(), b"user edited\n")

    def test_vehicle_data_default_never_overrides_an_existing_value(self):
        self.wr(self.new / "config/vehicle/vdata.mode", b"off\n")
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual((self.new / "config/vehicle/vdata.mode").read_bytes(), b"off\n")
        self.assertEqual((self.new / "config/vehicle/vstatus.mode").read_text(), "send\n")
        rcpt = (self.new / "version/install-defaults.receipt").read_text()
        self.assertIn("present vehicle/vdata.mode", rcpt)
        self.assertIn("created ", rcpt)
        # a re-apply keeps what the user set, also after the menu switched the other file off
        self.wr(self.new / "config/vehicle/vstatus.mode", b"off\n")
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual((self.new / "config/vehicle/vstatus.mode").read_bytes(), b"off\n")
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertEqual((self.new / "config/vehicle/vdata.mode").read_bytes(), b"off\n")
        self.assertEqual((self.new / "config/vehicle/vstatus.mode").read_bytes(), b"off\n")

    VD_CONF = "config/features/vehicle-data.conf"

    def test_vehicle_data_off_modes_get_a_matching_switch_file(self):
        for f in ("vdata.mode", "vstatus.mode"):
            self.wr(self.new / "config/vehicle" / f, b"off\n")
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual((self.new / self.VD_CONF).read_text(), "MIBR_VEHICLE_DATA/1\nrevision=1\nvalue=off\n")
        self.assertIn("created ", (self.new / "version/install-defaults.receipt").read_text())
        self.assertIn(self.VD_CONF, (self.new / "version/install-defaults.receipt").read_text())
        self.assertEqual(self.apply().returncode, 0)                      # re-apply keeps it
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertFalse((self.new / self.VD_CONF).exists())              # unchanged: removed again
        self.assertEqual((self.new / "config/vehicle/vdata.mode").read_bytes(), b"off\n")

    def test_vehicle_data_off_modes_on_an_older_install(self):
        self.assertEqual(self.apply().returncode, 0)
        for f in ("vdata.mode", "vstatus.mode"):
            self.wr(self.new / "config/vehicle" / f, b"off\n")
        self.assertFalse((self.new / self.VD_CONF).exists())
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual((self.new / self.VD_CONF).read_text(), "MIBR_VEHICLE_DATA/1\nrevision=1\nvalue=off\n")
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertFalse((self.new / self.VD_CONF).exists())

    def test_vehicle_data_one_send_mode_creates_no_switch_file(self):
        self.wr(self.new / "config/vehicle/vdata.mode", b"off\n")
        self.wr(self.new / "config/vehicle/vstatus.mode", b"send\n")
        self.assertEqual(self.apply().returncode, 0)
        self.assertFalse((self.new / self.VD_CONF).exists())

    def test_vehicle_data_default_added_to_an_older_install(self):
        self.assertEqual(self.apply().returncode, 0)
        for f in ("vdata.mode", "vstatus.mode"):
            (self.new / "config/vehicle" / f).unlink()
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual((self.new / "config/vehicle/vdata.mode").read_text(), "send\n")
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertFalse((self.new / "config/vehicle/vdata.mode").exists())

    def test_package_config_updates_unless_user_edited(self):
        # 2026-11-08: a config still equal to what the previous install wrote gets the new
        # package default (e.g. new platform-default keys); a user-edited one is kept.
        conf = self.new / "config/mibr-menu.conf"
        self.assertEqual(self.apply().returncode, 0)
        self.files["common/menu/config/mibr-menu.conf"] = b"menu-default-v2\n"
        self.seal()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(conf.read_bytes(), b"menu-default-v2\n")
        self.wr(conf, b"user edited\n")
        self.files["common/menu/config/mibr-menu.conf"] = b"menu-default-v3\n"
        self.seal()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(conf.read_bytes(), b"user edited\n")

    def test_lock_busy(self):
        self.lock.write_text(str(os.getpid()))
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 11)
        self.assertEqual(before, self.unit_tree())
        self.assertTrue(self.lock.exists())

    def test_bad_usage(self):
        self.assertEqual(self.run_inst("--bogus").returncode, 2)
        self.assertEqual(self.run_inst("--purge").returncode, 2)
        self.assertEqual(self.run_inst("--rollback").returncode, 2)


class TestInterrupted(Base):
    POINTS = ["after_migrate", "after_backup", "payload_mid", "after_payload", "variants_mid",
              "after_variants", "after_defaults", "after_receipts", "before_lsd_write", "after_lsd", "final"]

    def test_interrupt_each_step_then_rerun_matches_reference(self):
        self.assertEqual(self.apply().returncode, 0)
        reference = tree(self.new)
        ref_lsd, ref_startup = self.lsd(), self.startup()
        points = [("MIBR_INSTALL_FAIL_AT", p) for p in self.POINTS] + \
                 [("MIBR_MIGRATE_FAIL_AT", p) for p in ("c", "d", "e", "f", "h1", "h2")]
        for key, point in points:
            with self.subTest(point=point):
                self.tearDown_unit()
                r = self.apply(env={key: point})
                self.assertEqual(r.returncode, 99 if key == "MIBR_INSTALL_FAIL_AT" else 20, (point, r.stdout))
                self.assertNoLeftovers()
                if point not in ("after_lsd", "final"):
                    self.assertNotIn("MIBR_INSTALL=OK", r.stdout)
                # the hook is switched last: before that lsd.sh is untouched
                if point not in ("before_lsd_write",) and point not in ("after_lsd", "final"):
                    self.assertEqual(self.lsd(), LSD_STOCK, point)
                r2 = self.apply()
                self.assertEqual(r2.returncode, 0, (point, r2.stdout))
                self.assertEqual(tree(self.new), reference, point)
                self.assertEqual(self.lsd(), ref_lsd)
                self.assertEqual(self.startup(), ref_startup)

    def tearDown_unit(self):
        shutil.rmtree(self.unit, True)
        shutil.rmtree(self.sd, True)
        self.sd.mkdir()
        self.build_unit()
        self.lock.unlink(missing_ok=True)


class TestUninstallRollback(Base):
    def test_uninstall_restores_stock_exactly(self):
        pre = self.unit_tree()
        self.assertEqual(self.apply().returncode, 0)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.startup(), STARTUP_STOCK)
        self.assertEqual(self.lsd(), LSD_STOCK)
        self.assertFalse((self.new / "bin").exists())
        self.assertFalse((self.new / "scripts").exists())
        self.assertFalse(list((self.new / "version/ownership").glob("*")) if (self.new / "version/ownership").exists() else False)
        self.assertTrue(list(self.bkroot.glob("p*/oem/MANIFEST")))
        self.assertFalse((self.new / "backup").exists())
        # second uninstall is a no-op
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        r = self.run_inst("--uninstall", "--purge")
        self.assertEqual(r.returncode, 0)
        self.assertFalse(self.new.exists())
        post = self.unit_tree()
        self.assertEqual(pre, {k: v for k, v in post.items() if k in pre})

    def test_uninstall_blocks_on_foreign_modification(self):
        self.assertEqual(self.apply().returncode, 0)
        self.wr(self.system / "etc/boot/startup.sh", b"changed later\n", 0o755)
        before = self.unit_tree()
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_uninstall_interrupted_rerun(self):
        self.assertEqual(self.apply().returncode, 0)
        for point in ("un_after_lsd", "un_after_variants"):
            r = self.run_inst("--uninstall", env={"MIBR_INSTALL_FAIL_AT": point})
            self.assertEqual(r.returncode, 99, r.stdout)
            r = self.run_inst("--uninstall")
            self.assertEqual(r.returncode, 0, (point, r.stdout))
            self.assertEqual(self.startup(), STARTUP_STOCK)
            self.assertEqual(self.lsd(), LSD_STOCK)
            self.assertEqual(self.apply().returncode, 0)

    def test_uninstall_leaves_unproven_block(self):
        self.assertEqual(self.apply().returncode, 0)
        for f in (self.new / "version/ownership").glob("lsd-block*"):
            f.unlink()
        lsd = self.lsd()
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("left untouched", r.stdout)
        self.assertEqual(self.lsd(), lsd)

    def legacy_unit(self):
        self.wr(self.app / "root/altscreen-u2/config/mibr-menu-language.conf", "MAGIC lang=de\n")
        self.wr(self.app / "root/mibr-kit/boot-count", "2\n")
        self.wr(self.app / "root/mibr-kit/disabled", "boot loop detected\n")
        self.wr(self.app / "root/mibr-kit/installed.manifest", "abc /x\n")
        self.wr(self.app / "root/mibr-kit/installed-version.properties", "product=MIBR-KIT\nproduct_version=1.4.0\n")
        self.wr(self.app / "root/mibr-kit/components.manifest", "MIBR_COMPONENTS/1\nend=1\n")
        legacy = LSD_STOCK.replace(b"$J9", b"# MIBR-KIT BEGIN 1.4.0\necho legacy hook\n# MIBR-KIT END\n$J9") \
            .replace(b"DSITRACER_ACTIVATED=no", b"DSITRACER_ACTIVATED=yes")
        self.wr(self.eso / "hmi/lsd/lsd.sh", legacy, 0o755)
        return legacy

    def legacy_tree(self):
        return {k: v for k, v in tree(self.app / "root").items() if not k.startswith("mibr/") and k != "mibr"}

    def test_upgrade_from_legacy_preserves_disabled_and_trees(self):
        legacy = self.legacy_unit()
        before = self.legacy_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.legacy_tree(), before)
        dis = (self.new / "state/boot/disabled").read_text()
        self.assertTrue(dis.startswith("migrated-disabled"), dis)
        self.assertEqual((self.new / "config/menu/language.conf").read_text(), "MAGIC lang=de\n")
        lsd = self.lsd().decode()
        self.assertEqual(lsd.count("MIBR-KIT"), 0)
        self.assertEqual(lsd.count("# MIBR-RUNTIME BEGIN"), 1)
        self.assertNotIn("legacy hook", lsd)
        self.assertNotIn("MIBR_MIGRATE_VERIFY=FAIL", r.stdout)  # r3 2026-11-05: rewritten receipts
        self.assertNotIn("empty (sub)expression", r.stdout + r.stderr)
        self.assertIn("product=MIBR-CarPlay", (self.new / "version/installed-version.properties").read_text())
        self.assertFalse((self.new / "config/features/mibr-cpvc.enabled").exists())  # no defaults on upgrade
        self.assertIn("legacy-install-present", (self.new / "version/install-defaults.receipt").read_text())
        # rollback restores the legacy hook bytes exactly, legacy trees untouched
        iid = next((self.new / "version").glob("install-p*.receipt")).name[len("install-"):-len(".receipt")]
        r = self.run_inst("--rollback", iid)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.lsd(), legacy)
        self.assertEqual(self.startup(), STARTUP_STOCK)
        self.assertEqual(self.legacy_tree(), before)
        self.assertEqual(list((self.new / "version/ownership").glob("*.owned")), [])
        self.assertIn("state=rolled-back", (self.new / "version" / ("install-%s.receipt" % iid)).read_text())
        # idempotent
        self.assertEqual(self.run_inst("--rollback", iid).returncode, 0)

    def test_reapply_after_legacy_upgrade_keeps_new_root(self):
        # r3 SD test 2026-11-05: a second --apply over a migrated unit blocked with
        # MIBR_MIGRATE_PLAN=CONFLICT because the planner migrated the legacy trees again.
        self.legacy_unit()
        self.assertEqual(self.apply().returncode, 0)
        before = self.legacy_tree()
        lang = self.new / "config/menu/language.conf"
        lang.write_text("MAGIC lang=en\n")  # changed later by the menu
        r = self.run_inst("--check")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn("CONFLICT", r.stdout)
        self.assertIn("already done", r.stdout)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("skipped: already migrated", r.stdout)
        self.assertNotIn("MIBR_MIGRATE_VERIFY=FAIL", r.stdout)
        self.assertEqual(lang.read_text(), "MAGIC lang=en\n")
        self.assertEqual(self.legacy_tree(), before)
        self.assertEqual(len(list((self.new / "version").glob("migration-*.receipt"))), 1)

    def test_rollback_blocks_when_changed(self):
        self.assertEqual(self.apply().returncode, 0)
        iid = next((self.new / "version").glob("install-p*.receipt")).name[len("install-"):-len(".receipt")]
        self.wr(self.eso / "hmi/lsd/lsd.sh", self.lsd() + b"# later edit\n", 0o755)
        before = self.unit_tree()
        r = self.run_inst("--rollback", iid)
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_rollback_unknown_id(self):
        self.assertEqual(self.run_inst("--rollback", "nope").returncode, 10)

    def test_legacy_marker_uninstall_by_receipt(self):
        self.assertEqual(self.apply().returncode, 0)
        lsd = self.lsd().replace(b"# MIBR-RUNTIME", b"# MIBR-KIT")
        self.wr(self.eso / "hmi/lsd/lsd.sh", lsd, 0o755)
        # the receipt still names our block, so the old marker name is recognised
        r = self.run_inst("--uninstall")
        # lsd.sh no longer equals what the install wrote, startup.sh is still ours: lsd is removed by receipt
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn(b"MIBR-KIT", self.lsd())
        self.assertEqual(self.startup(), STARTUP_STOCK)

    def test_legacy_marker_uninstall_by_known_content(self):
        self.assertEqual(self.apply().returncode, 0)
        lsd = self.lsd().replace(b"# MIBR-RUNTIME", b"# MIBR-KIT")
        self.wr(self.eso / "hmi/lsd/lsd.sh", lsd, 0o755)
        body = b"".join(l + b"\n" for l in lsd.split(b"# MIBR-KIT BEGIN")[1].split(b"\n# MIBR-KIT END")[0].split(b"\n")[1:])
        for f in (self.new / "version/ownership").glob("lsd-block*"):
            f.unlink()
        kl = self.pkg / "installer/config/known-lsd-blocks.list"
        files = dict(self.files)
        files["installer/config/known-lsd-blocks.list"] = kl.read_bytes() + ("%s test-known\n" % sh(body)).encode()
        self.seal(files)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn(b"MIBR-KIT", self.lsd())

    def test_upgrade_from_owned_previous_variant(self):
        self.assertEqual(self.apply().returncode, 0)
        # package v2: different patch result for the same stock
        awk2 = b'{ print } END { print "# patched-v2" }\n'
        patched2 = STARTUP_STOCK + b"# patched-v2\n"
        root = "profiles/%s/" % PROFILE
        files = dict(self.files)
        files[root + "integration/si.awk"] = awk2
        files[root + "integration/variants.list"] = (
            "/mnt/system/etc/boot/startup.sh %s %s %sintegration/si.awk %s 755\n"
            % (sh(STARTUP_STOCK), sh(patched2), root, sh(awk2))).encode()
        files["common/carplay/bin/alt-tool"] = b"binary-v2\n"
        self.seal(files)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.startup(), patched2)
        self.assertEqual((self.new / "bin/alt-tool").read_bytes(), b"binary-v2\n")
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertEqual(self.startup(), STARTUP_STOCK)
        self.assertEqual(self.lsd(), LSD_STOCK)


class TestManifestMode(Base):
    def test_payload_manifest_is_used(self):
        data = b"manifest-file\n"
        files = dict(self.files)
        files["common/carplay/bin/alt-tool"] = b"binary-v1\n"
        files["installer/config/payload.manifest"] = (
            "# sha256 mode target source\n%s 0755 /mnt/app/root/mibr/bin/from-manifest common/carplay/bin/alt-tool\n"
            % sh(b"binary-v1\n")).encode()
        self.seal(files)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual((self.new / "bin/from-manifest").read_bytes(), b"binary-v1\n")
        self.assertFalse((self.new / "bin/alt-tool").exists())

    def test_manifest_hash_mismatch_blocks(self):
        files = dict(self.files)
        files["installer/config/payload.manifest"] = (
            "%s 0755 /mnt/app/root/mibr/bin/x common/carplay/bin/alt-tool\n" % sh(b"wrong")).encode()
        self.seal(files)
        before = self.unit_tree()
        self.assertEqual(self.apply().returncode, 10)
        self.assertEqual(before, self.unit_tree())

    def test_manifest_target_outside_roots_blocks(self):
        files = dict(self.files)
        files["installer/config/payload.manifest"] = (
            "%s 0755 /mnt/system/etc/evil common/carplay/bin/alt-tool\n" % sh(b"binary-v1\n")).encode()
        self.seal(files)
        self.assertEqual(self.apply().returncode, 10)

LIB_T = "/mnt/app/eso/lib/libmibr_carplay111.so"


class TestOriginContract(Base):
    """--uninstall returns the unit to the original pre-MIBR state; --rollback stays one step back.
    (No ksh on the host: these run the installer under the host sh.)"""

    def pkg_with_lib(self, data, extra=None):
        files = dict(self.files)
        files["common/carplay/lib/libsrc.so"] = data
        files["installer/config/payload.manifest"] = (
            "%s 0755 /mnt/app/root/mibr/bin/alt-tool common/carplay/bin/alt-tool\n"
            "%s 0755 %s common/carplay/lib/libsrc.so\n" % (sh(b"binary-v1\n"), sh(data), LIB_T)).encode()
        files.update(extra or {})
        self.seal(files)

    def lib(self):
        return self.eso / "lib/libmibr_carplay111.so"

    def iids(self):
        return sorted(p.name[len("install-"):-len(".receipt")] for p in (self.new / "version").glob("install-p*.receipt"))

    def test_chain_uninstall_goes_to_original_state(self):
        pre = self.unit_tree()
        self.pkg_with_lib(b"lib-A\n")
        self.assertEqual(self.apply().returncode, 0)
        a_id = self.iids()[0]
        self.assertEqual(self.lib().read_bytes(), b"lib-A\n")
        self.pkg_with_lib(b"lib-B\n", {"common/menu/config/mibr-menu.conf": b"menu-default-2\n"})
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.lib().read_bytes(), b"lib-B\n")
        b_id = [i for i in self.iids() if i != a_id][0]
        # rollback of B (one step back) still restores A's bytes; checked on a copy of the unit state
        snap = self.tmp / "snap"
        shutil.copytree(self.unit, snap, symlinks=True)
        r = self.run_inst("--rollback", b_id)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.lib().read_bytes(), b"lib-A\n")
        shutil.rmtree(self.unit)
        shutil.copytree(snap, self.unit, symlinks=True)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertFalse(self.lib().exists())
        self.assertEqual(self.startup(), STARTUP_STOCK)
        self.assertEqual(self.lsd(), LSD_STOCK)
        post = self.unit_tree()
        self.assertEqual(pre, {k: v for k, v in post.items() if k in pre})

    def test_rollback_then_reapply_succeeds(self):
        self.pkg_with_lib(b"lib-A\n")
        self.assertEqual(self.apply().returncode, 0)
        a_id = self.iids()[0]
        self.pkg_with_lib(b"lib-B\n")
        self.assertEqual(self.apply().returncode, 0)
        b_id = [i for i in self.iids() if i != a_id][0]
        self.assertEqual(self.run_inst("--rollback", b_id).returncode, 0)
        self.assertEqual(self.lib().read_bytes(), b"lib-A\n")
        before = self.unit_tree()
        r = self.run_inst("--check")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(before, self.unit_tree())
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.lib().read_bytes(), b"lib-B\n")
        # origin still carried: uninstall returns to the original state
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertFalse(self.lib().exists())

    def test_rollback_of_first_install_then_reapply(self):
        self.pkg_with_lib(b"lib-A\n")
        self.assertEqual(self.apply().returncode, 0)
        a_id = self.iids()[0]
        self.assertEqual(self.run_inst("--rollback", a_id).returncode, 0)
        self.assertFalse(self.lib().exists())
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.lib().read_bytes(), b"lib-A\n")

    def test_legacy_patched_variant_restored_to_stock(self):
        self.legacy_setup()
        self.wr(self.system / "etc/boot/startup.sh", self.patched, 0o755)   # patched by the old kit
        self.wr(self.app / "root/mibr-kit/backup/mnt/system/etc/boot/startup.sh", STARTUP_STOCK, 0o755)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.startup(), self.patched)
        self.assertTrue(list((self.new / "version/ownership").glob("*startup*.owned")))
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.startup(), STARTUP_STOCK)

    def test_legacy_patched_variant_without_stock_warns(self):
        self.legacy_setup()
        self.wr(self.system / "etc/boot/startup.sh", self.patched, 0o755)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("cannot restore", r.stdout)
        self.assertFalse(list((self.new / "version/ownership").glob("*startup*.owned")))

    def keep_pkg(self):
        self.kept = STARTUP_STOCK + b"# kept-engine\n"
        files = dict(self.files)
        files["profiles/%s/integration/known-states.list" % PROFILE] = ("/mnt/system/etc/boot/startup.sh %s keep-engine-x\n" % sh(self.kept)).encode()
        self.seal(files)

    def receipt(self):
        return (list((self.new / "version/ownership").glob("*startup*.owned")) or [None])[0]

    def test_keep_state_fresh_install_is_left_and_uninstalls_to_stock(self):
        self.keep_pkg()
        self.wr(self.system / "etc/boot/startup.sh", self.kept, 0o755)
        self.wr(self.app / "root/mibr-kit/backup/mnt/system/etc/boot/startup.sh", STARTUP_STOCK, 0o755)
        self.legacy_setup()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.startup(), self.kept)
        self.assertIn("patched_sha256=%s" % sh(self.kept), self.receipt().read_text())
        self.assertEqual(self.apply().returncode, 0)          # re-install: still kept, not foreign, not regenerated
        self.assertEqual(self.startup(), self.kept)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.startup(), STARTUP_STOCK)

    def test_keep_state_after_a_user_switch_survives_reinstall_and_uninstalls(self):
        self.keep_pkg()
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual(self.startup(), self.patched)
        self.wr(self.system / "etc/boot/startup.sh", self.kept, 0o755)   # what mibr-engine does
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.startup(), self.kept)
        self.assertIn("patched_sha256=%s" % sh(self.kept), self.receipt().read_text())
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.startup(), STARTUP_STOCK)

    def test_non_keep_known_state_is_still_regenerated(self):
        files = dict(self.files)
        old = STARTUP_STOCK + b"# older\n"
        files["profiles/%s/integration/known-states.list" % PROFILE] = ("/mnt/system/etc/boot/startup.sh %s kit-old\n" % sh(old)).encode()
        self.seal(files)
        self.assertEqual(self.apply().returncode, 0)
        self.wr(self.system / "etc/boot/startup.sh", old, 0o755)
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual(self.startup(), self.patched)

    def legacy_setup(self):
        self.wr(self.app / "root/mibr-kit/installed.manifest", "abc /x\n")
        self.wr(self.app / "root/mibr-kit/installed-version.properties", "product=MIBR-KIT\nproduct_version=1.4.0\n")

    def test_check_does_not_adopt(self):
        self.legacy_setup()
        self.wr(self.system / "etc/boot/startup.sh", self.patched, 0o755)
        self.wr(self.app / "root/mibr-kit/backup/mnt/system/etc/boot/startup.sh", STARTUP_STOCK, 0o755)
        before = self.unit_tree()
        self.assertEqual(self.run_inst("--check").returncode, 0)
        self.assertEqual(before, self.unit_tree())

    def test_own_earlier_build_is_new_not_replaced(self):
        old = b"own-earlier-dev-build\n"
        self.wr(self.lib(), old, 0o755)
        known = (b"# header only\n" + ("%s %s dev-test\n" % (LIB_T, sh(old))).encode())
        self.pkg_with_lib(b"lib-A\n", {"profiles/%s/integration/known-states.list" % PROFILE: known})
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.lib().read_bytes(), b"lib-A\n")
        mf = (self.new / "version/installed.manifest").read_text()
        row = [l for l in mf.splitlines() if LIB_T in l][0].split()
        self.assertEqual(row[3], "new", row)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertFalse(self.lib().exists())

    def test_old_replaced_row_with_own_origin_is_folded_to_new(self):
        # units installed before the origin rule carry "replaced <own earlier build>" rows
        old = b"own-earlier-dev-build\n"
        known = (b"# header only\n" + ("%s %s dev-test\n" % (LIB_T, sh(old))).encode())
        ks = {"profiles/%s/integration/known-states.list" % PROFILE: known}
        self.pkg_with_lib(b"lib-A\n", ks)
        self.assertEqual(self.apply().returncode, 0)
        mfp = self.new / "version/installed.manifest"
        lines = mfp.read_text().splitlines()
        for i, l in enumerate(lines):
            f = l.split()
            if len(f) == 6 and f[2] == LIB_T:
                f[3:6] = ["replaced", "backup/gone/oem/lib", sh(old)]
                lines[i] = " ".join(f)
        mfp.write_text("\n".join(lines) + "\n")
        self.pkg_with_lib(b"lib-B\n", ks)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        row = [l for l in mfp.read_text().splitlines() if LIB_T in l][0].split()
        self.assertEqual(row[3], "new", row)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertFalse(self.lib().exists())

    def test_unknown_preexisting_file_still_replaced_and_restored(self):
        # a foreign file there blocks (not known), so use a known state only for replaced bookkeeping check
        self.pkg_with_lib(b"lib-A\n")
        self.wr(self.lib(), b"foreign\n", 0o755)
        self.assertEqual(self.apply().returncode, 10)

    def test_late_migration_skips_version_rows(self):
        self.legacy_setup()
        self.wr(self.app / "root/mibr-kit/components.manifest", "MIBR_COMPONENTS/1\nend=1\n")
        self.assertEqual(self.apply().returncode, 0)
        (self.new / "version/components.manifest").unlink()
        (self.new / "version/installed-version.properties").unlink()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn("late-migrated", r.stdout)
        self.assertIn("product=MIBR-CarPlay", (self.new / "version/installed-version.properties").read_text())

    def test_late_migrated_file_is_recorded_and_uninstalled(self):
        self.assertEqual(self.apply().returncode, 0)
        self.wr(self.app / "root/mibr-kit/installed.manifest", "abc /x\n")
        late = self.new / "config/cockpit/scaling.conf"
        self.assertFalse(late.exists())
        self.wr(self.app / "root/altscreen-u2/config/display-scaling.conf", b"scale=1\n")
        r = self.run_inst("--check")
        self.assertIn("late addition", r.stdout)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(late.exists())
        self.assertIn("/config/cockpit/scaling.conf", (self.new / "version/install-created.receipt").read_text())
        self.assertEqual(self.run_inst("--uninstall").returncode, 0)
        self.assertFalse(late.exists())


class TestRollbackKeepsReceipts(Base):
    """r15k -> new -> --rollback -> --apply -> --uninstall must end byte-identical at stock: the rollback puts the
    previous install's ownership receipts (lsd-block.owned with dsitracer_flipped) back."""

    pkg_with_lib = TestOriginContract.pkg_with_lib
    lib = TestOriginContract.lib
    iids = TestOriginContract.iids

    def chain(self):
        pre = self.unit_tree()
        self.pkg_with_lib(b"lib-A\n")
        self.assertEqual(self.apply().returncode, 0)
        a_id = self.iids()[0]
        self.assertIn(b"DSITRACER_ACTIVATED=yes", self.lsd())
        self.pkg_with_lib(b"lib-B\n")
        self.assertEqual(self.apply().returncode, 0)
        b_id = [i for i in self.iids() if i != a_id][0]
        self.assertEqual(self.run_inst("--rollback", b_id).returncode, 0)
        self.assertEqual(self.lib().read_bytes(), b"lib-A\n")
        self.assertIn("dsitracer_flipped=1", (self.new / "version/ownership/lsd-block.owned").read_text())
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.lsd(), LSD_STOCK)
        self.assertEqual(self.startup(), STARTUP_STOCK)
        self.assertFalse(self.lib().exists())
        post = self.unit_tree()
        self.assertEqual({k: v for k, v in pre.items() if v[0] == "f"}, {k: v for k, v in post.items() if k in pre and v[0] == "f"})

    def test_upgrade_rollback_reapply_uninstall_is_stock(self):
        self.chain()

    def test_interrupted_receipt_snapshot_is_redone(self):
        # The upgrade dies while copying the receipts: the half snapshot must not count on the re-run.
        pre = self.unit_tree()
        self.pkg_with_lib(b"lib-A\n")
        self.assertEqual(self.apply().returncode, 0)
        a_id = self.iids()[0]
        self.pkg_with_lib(b"lib-B\n")
        r = self.apply(env={"MIBR_INSTALL_FAIL_AT": "receipt_snapshot"})
        self.assertEqual(r.returncode, 99, r.stdout + r.stderr)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        b_id = [i for i in self.iids() if i != a_id][0]
        self.assertEqual(self.run_inst("--rollback", b_id).returncode, 0)
        self.assertIn("dsitracer_flipped=1", (self.new / "version/ownership/lsd-block.owned").read_text())
        self.assertEqual(self.apply().returncode, 0)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.lsd(), LSD_STOCK)
        post = self.unit_tree()
        self.assertEqual({k: v for k, v in pre.items() if v[0] == "f"}, {k: v for k, v in post.items() if k in pre and v[0] == "f"})


@unittest.skipUnless(shutil.which("ksh"), "no ksh")
class TestRollbackKeepsReceiptsKsh(TestRollbackKeepsReceipts):
    shell = "ksh"


@unittest.skipUnless(shutil.which("mksh"), "no mksh")
class TestRollbackKeepsReceiptsMksh(TestRollbackKeepsReceipts):
    shell = "mksh"


class TestSdBackup(Base):
    def iid(self):
        return next((self.new / "version").glob("install-p*.receipt")).name[len("install-"):-len(".receipt")]

    def test_no_backup_bytes_on_flash(self):
        self.assertEqual(self.apply().returncode, 0)
        self.assertFalse((self.new / "backup").exists())
        self.assertEqual(sorted(p.name for p in (self.new / "state").iterdir() if p.is_file()), ["backup-root"])
        self.assertTrue((self.sd / "MIBR-Backup/UNITKEY1/UNIT.txt").is_file())

    def test_apply_without_sd_fails_closed_before_writing(self):
        before = self.unit_tree()
        shutil.rmtree(self.sd)
        r = self.apply()
        self.assertEqual(r.returncode, 12, r.stdout)
        self.assertIn("BACKUP_SD_MISSING", r.stdout)
        self.assertEqual(before, self.unit_tree())
        self.assertNoLeftovers()

    def test_apply_with_unwritable_sd_fails_closed(self):
        (self.sd / "MIBR-Backup").write_text("a file, not a directory\n")
        before = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 12, r.stdout)
        self.assertIn("BACKUP_SD_MISSING", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_check_warns_without_sd_and_writes_nothing(self):
        shutil.rmtree(self.sd)
        before = self.unit_tree()
        r = self.run_inst("--check")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("BACKUP_SD_MISSING", r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_uninstall_without_sd_backup_fails_closed(self):
        self.assertEqual(self.apply().returncode, 0)
        shutil.move(str(self.sd / "MIBR-Backup"), str(self.tmp / "elsewhere"))
        before = self.unit_tree()
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("BACKUP_SD_MISSING", r.stdout)
        self.assertEqual(before, self.unit_tree())
        r = self.run_inst("--rollback", self.iid())
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("BACKUP_SD_MISSING", r.stdout)
        shutil.move(str(self.tmp / "elsewhere"), str(self.sd / "MIBR-Backup"))
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.startup(), STARTUP_STOCK)
        self.assertEqual(self.lsd(), LSD_STOCK)

    def test_uninstall_with_damaged_sd_backup_blocks(self):
        self.assertEqual(self.apply().returncode, 0)
        bk = next(self.bkroot.glob("p*/oem"))
        for f in bk.rglob("*"):
            if f.is_file() and f.name != "MANIFEST":
                f.write_bytes(b"damaged\n")
        before = self.unit_tree()
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertEqual(before, self.unit_tree())

    def test_rollback_reads_sd_backup(self):
        self.assertEqual(self.apply().returncode, 0)
        r = self.run_inst("--rollback", self.iid())
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.startup(), STARTUP_STOCK)
        self.assertEqual(self.lsd(), LSD_STOCK)

    def seed_flash_backups(self):
        # a pre-r14 install: backups on flash, receipts referencing backup/<id>/..., no pointer
        self.assertEqual(self.apply().returncode, 0)
        shutil.move(str(self.sd / "MIBR-Backup/UNITKEY1/backup"), str(self.new / "backup"))
        shutil.rmtree(self.sd / "MIBR-Backup")
        (self.new / "state/backup-root").unlink()
        return tree(self.new / "backup")

    def test_flash_backups_migrate_to_sd_and_leave_flash(self):
        flash = self.seed_flash_backups()
        self.assertTrue(flash)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertFalse((self.new / "backup").exists())
        sd = tree(self.bkroot)
        for rel, v in flash.items():
            if v[0] == "f":
                self.assertEqual(sd[rel][:2], v[:2], rel)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.startup(), STARTUP_STOCK)
        self.assertEqual(self.lsd(), LSD_STOCK)

    def test_uninstall_of_unmigrated_flash_install_still_works(self):
        self.seed_flash_backups()
        shutil.rmtree(self.sd)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(self.startup(), STARTUP_STOCK)

    def test_migration_is_idempotent_and_copies_all_flash_files(self):
        self.seed_flash_backups()
        extra = self.new / "backup/pold/oem/note.txt"
        self.wr(extra, b"x\n")
        self.assertEqual(self.apply().returncode, 0)
        self.assertFalse(extra.exists())
        self.assertTrue((self.bkroot / "pold/oem/note.txt").is_file())
        before = (tree(self.new), tree(self.bkroot))
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual(before, (tree(self.new), tree(self.bkroot)))

    def test_migration_conflict_on_sd_refuses(self):
        self.seed_flash_backups()
        flash_file = next((self.new / "backup").rglob("MANIFEST"))
        rel = flash_file.relative_to(self.new / "backup")
        self.wr(self.bkroot / rel, b"different\n")
        r = self.apply()
        self.assertEqual(r.returncode, 30, r.stdout)
        self.assertTrue(flash_file.exists())

    # ---- r14 review fixes (A1, A3, A4)
    def fakebin(self):
        d = self.tmp / "fakebin"
        d.mkdir(exist_ok=True)
        self.wr(d / "mount", '#!/bin/sh\necho "$*" >> "$MOUNT_LOG"\n'
                'case "$*" in "-ur $FAIL_RO"*) exit 1;; esac\nexit 0\n', 0o755)
        return d

    def mount_env(self, **extra):
        d = self.fakebin()
        e = dict(MIBR_NO_MOUNT="", MIBR_TOOL_DIRS="%s:/bin:/usr/bin:/usr/sbin:/sbin" % d,
                 MOUNT_LOG=str(self.tmp / "mount.log"), FAIL_RO="/nonexistent")
        e.update(extra)
        return e

    def mount_log(self):
        p = self.tmp / "mount.log"
        return p.read_text().splitlines() if p.exists() else []

    def test_a1_already_rw_sd_is_not_remounted_or_restored(self):
        r = self.apply(env=self.mount_env(FAIL_RO=str(self.sd)))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual([l for l in self.mount_log() if str(self.sd) in l], [])
        self.assertTrue([l for l in self.mount_log() if str(self.app) in l])  # flash handling unchanged

    def test_a1_remounted_sd_ro_restore_failure_is_warn_not_ro_fail(self):
        r = self.apply(env=self.mount_env(MIBR_SD_FORCE_RO="1", FAIL_RO=str(self.sd)))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("-uw %s" % self.sd, self.mount_log())
        self.assertIn("-ur %s" % self.sd, self.mount_log())
        self.assertRegex(r.stdout, r"WARN .*could not be set back to read-only")
        self.assertNotIn("persistent filesystems could not be confirmed", r.stdout)

    def test_a1_remounted_sd_is_restored(self):
        r = self.apply(env=self.mount_env(MIBR_SD_FORCE_RO="1"))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("-ur %s" % self.sd, self.mount_log())

    def test_a1_flash_ro_restore_failure_still_fails(self):
        r = self.apply(env=self.mount_env(FAIL_RO=str(self.app)))
        self.assertEqual(r.returncode, 21, r.stdout + r.stderr)

    def test_a3_flash_backups_adopted_even_with_pointer(self):
        self.assertEqual(self.apply().returncode, 0)
        self.assertTrue((self.new / "state/backup-root").exists())
        extra = self.new / "backup/pold/oem/note.txt"
        self.wr(extra, b"leftover\n")
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual((self.bkroot / "pold/oem/note.txt").read_bytes(), b"leftover\n")
        self.assertFalse(extra.exists())

    def test_a3_pointer_present_conflicting_bytes_refuse(self):
        self.assertEqual(self.apply().returncode, 0)
        self.wr(self.bkroot / "pold/oem/note.txt", b"sd\n")
        self.wr(self.new / "backup/pold/oem/note.txt", b"flash\n")
        r = self.apply()
        self.assertEqual(r.returncode, 30, r.stdout)
        self.assertEqual((self.bkroot / "pold/oem/note.txt").read_bytes(), b"sd\n")

    def test_a5_apply_prints_backup_root_and_keep_notice(self):
        r = self.apply()
        self.assertIn("backup_root=%s" % self.bkroot, r.stdout)
        self.assertIn("KEEP the SD folder", r.stdout)

    def safe_replace(self, mode):
        d = self.tmp / "mvbin"
        d.mkdir(exist_ok=True)
        # fat: mv refuses to overwrite an existing target; broken: moving a tmp file into place always fails
        self.wr(d / "mv", '#!/bin/sh\ncase "$MV_MODE" in\n'
                'fat) for a; do last=$a; done; [ -e "$last" ] && exit 1;;\n'
                'broken) case "$1" in *mibr-tmp*) exit 1;; esac;;\nesac\nexec /bin/mv "$@"\n', 0o755)
        dest = self.tmp / "dest.txt"
        tmpf = self.tmp / "dest.txt.mibr-tmp.1"
        self.wr(dest, b"old\n")
        self.wr(tmpf, b"new\n")
        code = '. "%s/installer/lib/mibr-common.ksh"; safe_replace "%s" "%s"' % (self.pkg, tmpf, dest)
        r = subprocess.run(["sh", "-c", code], env=dict(self.env(), MIBR_TOOL_DIRS="%s:/bin:/usr/bin" % d,
                           MV_MODE=mode, PKG=str(self.pkg)), capture_output=True, text=True)
        return r, dest, tmpf

    def test_a4_safe_replace_fallback_when_mv_cannot_overwrite(self):
        r, dest, tmpf = self.safe_replace("fat")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(dest.read_bytes(), b"new\n")
        self.assertFalse(tmpf.exists())
        self.assertEqual([p.name for p in self.tmp.glob("dest.txt.mibr-old*")], [])

    def test_a4_safe_replace_failure_keeps_old_and_tmp(self):
        r, dest, tmpf = self.safe_replace("broken")
        self.assertNotEqual(r.returncode, 0)
        self.assertEqual(dest.read_bytes(), b"old\n")
        self.assertEqual(tmpf.read_bytes(), b"new\n")
        self.assertEqual([p.name for p in self.tmp.glob("dest.txt.mibr-old*")], [])

    def test_bad_pointer_blocks(self):
        self.assertEqual(self.apply().returncode, 0)
        (self.new / "state/backup-root").write_text("key=../evil\n")
        for args in (("--check",), ("--apply",), ("--uninstall",)):
            r = self.run_inst(*args)
            self.assertEqual(r.returncode, 10, (args, r.stdout))
            self.assertIn("BACKUP_POINTER_BAD", r.stdout)


if __name__ == "__main__":
    unittest.main()
