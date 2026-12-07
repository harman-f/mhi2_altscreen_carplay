"""Stock backups of the CarPlay patcher and the isoTX2 preload installer go to the backup SD, never to unit flash.

Host-only: the helper functions are run under a Korn shell against temporary directories; the unit scripts
themselves (mounts of /mnt/system, /mnt/app) are covered by static assertions and the QNX shell gate.
"""
import hashlib
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
COMMON = ROOT / "modules/carplay/runtime/auto-direct/common.sh"
PATCH = ROOT / "modules/carplay/runtime/auto-direct/patch_carplay.sh"
RESTORE = ROOT / "modules/carplay/runtime/auto-direct/restore_stock.sh"
INSTALL = ROOT / "modules/carplay/runtime/isotx2-gate/install_preload.sh"
RESTORE_PRELOAD = ROOT / "modules/carplay/runtime/isotx2-gate/restore_preload.sh"
SHELL = shutil.which("mksh") or shutil.which("ksh") or shutil.which("bash")


def functions(script, first, last_name):
    """Text from the line that starts with `first` through the closing brace of function `last_name`."""
    text = script.read_text()
    start = text.index(first)
    m = re.search(r"^" + last_name + r"\(\)\n?\{?.*?^\}", text[start:], re.S | re.M)
    return text[start:start + m.end()]


@unittest.skipUnless(SHELL, "needs a POSIX/Korn shell")
class FlashBackupsToSd(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="bk-sd-"))
        self.root = self.tmp / "mibr"
        (self.root / "state").mkdir(parents=True)
        (self.root / "bin").mkdir()
        self.sd = self.tmp / "sda0"
        self.sd.mkdir()
        self.flash = self.tmp / "flash-backup"
        self.env = {**os.environ, "MIBR_ROOT": str(self.root), "MIBR_SD_ROOT": str(self.sd),
                    "MIBR_BACKUP_POINTER": str(self.root / "state/backup-root")}

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def sh(self, script):
        return subprocess.run([SHELL, "-c", script], env=self.env, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, text=True)

    def pointer(self, key="UNITKEY1"):
        (self.root / "state/backup-root").write_text("key=%s\n" % key)

    def common_prefix(self):
        # common.sh needs only its own variables here; hash256 uses the helper named by $SHA256
        helper = self.tmp / "sha256sum"
        helper.write_text('#!/bin/sh\nexec sha256sum "$@"\n')
        helper.chmod(0o755)
        return ('. "%s"; SHA256="%s"; CARPLAY_BACKDIR="%s"; ' % (COMMON, helper, self.flash))

    # ---- auto-direct (common.sh)
    def test_resolve_needs_a_valid_pointer(self):
        pre = self.common_prefix()
        self.assertNotEqual(self.sh(pre + "sd_backup_resolve carplay111").returncode, 0)
        for bad in ("key=\n", "key=../x\n", "key=.hidden\n", "other=1\n", "key=a b\n"):
            (self.root / "state/backup-root").write_text(bad)
            self.assertNotEqual(self.sh(pre + "sd_backup_resolve carplay111").returncode, 0, bad)
        self.pointer()
        r = self.sh(pre + 'sd_backup_resolve carplay111 && echo "$SD_BK_DIR"')
        self.assertEqual((r.returncode, r.stdout.strip()), (0, "%s/MIBR-Backup/UNITKEY1/carplay111" % self.sd), r.stderr)

    def test_locate_prefers_an_existing_flash_backup(self):
        self.flash.mkdir()
        (self.flash / "smartphone_integrator.json.stock").write_text("old flash backup\n")
        self.pointer()
        d = self.sd / "MIBR-Backup/UNITKEY1/carplay111"
        d.mkdir(parents=True)
        (d / "smartphone_integrator.json.stock").write_text("sd copy\n")
        r = self.sh(self.common_prefix() + 'backup_locate && echo "$BACKUP"')
        self.assertEqual((r.returncode, r.stdout.strip()), (0, str(self.flash / "smartphone_integrator.json.stock")), r.stderr)

    def test_locate_finds_the_sd_copy_when_flash_has_none(self):
        self.pointer()
        d = self.sd / "MIBR-Backup/UNITKEY1/carplay111"
        d.mkdir(parents=True)
        (d / "smartphone_integrator.json.stock").write_text("sd copy\n")
        r = self.sh(self.common_prefix() + 'backup_locate && echo "$BACKUP"')
        self.assertEqual((r.returncode, r.stdout.strip()), (0, str(d / "smartphone_integrator.json.stock")), r.stderr)

    def _locate_layout(self, sub):
        self.pointer()
        stock = b"stock smartphone_integrator\n"
        d = self.sd / ("MIBR-Backup/UNITKEY1/backup/p1/oem/%s/mnt/system/etc/eso/production" % sub)
        d.mkdir(parents=True)
        (d / "smartphone_integrator.json").write_bytes(b"something else\n")
        pre = self.common_prefix() + 'EXPECTED_SMARTPHONE=%s; ' % hashlib.sha256(stock).hexdigest()
        self.assertNotEqual(self.sh(pre + "backup_locate").returncode, 0)
        (d / "smartphone_integrator.json").write_bytes(stock)
        r = self.sh(pre + 'backup_locate && echo "$BACKUP"')
        self.assertEqual((r.returncode, r.stdout.strip()), (0, str(d / "smartphone_integrator.json")), r.stderr)

    def test_locate_takes_the_pre_install_copy_only_when_it_is_exact_stock(self):
        self._locate_layout("pre")

    def test_locate_takes_the_adopted_stock_copy_only_when_it_is_exact_stock(self):
        # installer layout for an already patched file: backup/<id>/oem/stock/<path>, oem/pre holds the patched file
        self._locate_layout("stock")
        pre_d = self.sd / "MIBR-Backup/UNITKEY1/backup/p1/oem/pre/mnt/system/etc/eso/production"
        pre_d.mkdir(parents=True)
        (pre_d / "smartphone_integrator.json").write_bytes(b"patched\n")
        r = self.sh(self.common_prefix() + 'EXPECTED_SMARTPHONE=%s; backup_locate && echo "$BACKUP"' % hashlib.sha256(b"stock smartphone_integrator\n").hexdigest())
        self.assertIn("/oem/stock/", r.stdout)

    def test_nothing_found_keeps_the_absent_flash_path(self):
        r = self.sh(self.common_prefix() + 'backup_locate; echo "rc=$?"; [ -r "$BACKUP" ] && echo readable || echo absent')
        self.assertIn("rc=1", r.stdout)
        self.assertIn("absent", r.stdout)

    def test_patcher_never_creates_the_flash_backup(self):
        text = PATCH.read_text()
        self.assertNotIn('mkdir -p "$CARPLAY_BACKDIR"', text)
        self.assertNotIn('cp "$TARGET" "$BACKUP"', text)
        self.assertIn("sd_backup_resolve carplay111", text)
        self.assertIn("sd_backup_writable", text)
        self.assertIn("exit 19", text)  # fail closed without a pointer
        self.assertIn("backup_locate", RESTORE.read_text())

    # ---- isoTX2 gate installer
    def test_isotx2_helpers(self):
        block = functions(INSTALL, "SD_BK_ROOT=", "locate_backup")
        script = ('BACKDIR="%s"; BACKUP_NAME=startup.sh.stock; ' % self.flash) + block + \
                 '\nlocate_backup; echo "rc=$? $BACKUP"'
        self.assertIn("rc=1 %s/startup.sh.stock" % self.flash, self.sh(script).stdout)
        self.pointer()
        d = self.sd / "MIBR-Backup/UNITKEY1/isotx2-gate"
        d.mkdir(parents=True)
        (d / "startup.sh.stock").write_text("x\n")
        self.assertIn("rc=0 %s/startup.sh.stock" % d, self.sh(script).stdout)
        self.flash.mkdir()
        (self.flash / "startup.sh.stock").write_text("flash\n")
        self.assertIn("rc=0 %s/startup.sh.stock" % self.flash, self.sh(script).stdout)

    def test_isotx2_installer_has_no_flash_backup_writer(self):
        text = INSTALL.read_text()
        self.assertNotIn('mkdir -p "$BACKDIR"', text)
        self.assertNotIn('cp -p "$TARGET" "$BACKUP"', text)
        self.assertNotIn('cp "$TARGET" "$BACKUP"', text)
        self.assertIn('cp "$TARGET" "$SD_BK_DIR/$BACKUP_NAME.new.$$"', text)
        # the SD write happens before /mnt/app is remounted read-write
        self.assertLess(text.index("sd_backup_writable ||"), text.index('mount -uw /mnt/app 2>/dev/null || { echo "FAIL cannot remount /mnt/app rw"; exit 41; }'))

    def test_isotx2_restore_still_reads_the_flash_backup_and_the_sd_copy(self):
        text = RESTORE_PRELOAD.read_text()
        self.assertIn('BACKDIR=/mnt/app/root/mibr-isotx2-gate-backup', text)
        self.assertIn('[ -r "$BACKUP" ] && return 0', text)  # flash copy first
        self.assertIn("MIBR-Backup/$SD_BK_KEY/isotx2-gate/$BACKUP_NAME", text)


if __name__ == "__main__":
    unittest.main()
