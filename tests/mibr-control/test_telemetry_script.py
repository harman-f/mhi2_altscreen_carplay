"""r17: mibr-telemetry.ksh against stub on/mount/mibmqtt tools (host only; the QNX behaviour needs the unit)."""
import os
from pathlib import Path
import shutil
import signal
import subprocess
import tempfile
import time
import unittest

from public_paths import RUNTIME

SCRIPT = RUNTIME / "mibr-telemetry.ksh"
WATCH = RUNTIME / "mibr-watch.ksh"
SHELL = os.environ.get("DELTA_SHELL", shutil.which("bash") or "/bin/sh")
STUB_ON = '#!/bin/sh\necho "on $*" >> "$STUB_LOG"\n[ "$1" = -d ] && shift\n[ "$1" = -f ] && shift 2\n"$@" </dev/null >/dev/null 2>&1 &\n'
STUB_MOUNT = ('#!/bin/sh\n' 'echo "mount $*" >> "$STUB_LOG"' + chr(10) +
              '[ "$1" = -uw ] && [ -n "$STUB_FIX" ] && [ -f "$STUB_FIX" ] && rm -f "$STUB_FIX" && mkdir "$STUB_FIX"' + chr(10) +
              '[ "${MOUNT_FAIL:-0}" != 1 ]' + chr(10))
# "run" loops until TERM; MIBMQTT_MODE=crash exits at once (counting runs), =deaf ignores TERM, "status" prints a line.
STUB_BIN = r'''#!/bin/sh
echo "mibmqtt $*" >> "$STUB_LOG"
case "$1" in
  status) echo "mqtt=connected"; echo "tailnet=up"; exit 0 ;;
  run)
    echo run >> "$STUB_RUNS"
    case "$MIBMQTT_MODE" in
      crash) exit 7 ;;
      deaf) trap '' TERM; while :; do sleep 1; done ;;
    esac
    trap 'exit 0' TERM
    while :; do sleep 1; done ;;
esac
'''


@unittest.skipUnless(SCRIPT.is_file(), "script missing")
class TelemetryScript(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="mibr-tele-")
        self.addCleanup(self.temp.cleanup)
        t = self.t = Path(self.temp.name)
        (t / "tools").mkdir()
        for name, text in (("on", STUB_ON), ("mount", STUB_MOUNT), ("sync", "#!/bin/sh\nexit 0\n")):
            (t / "tools" / name).write_text(text)
            (t / "tools" / name).chmod(0o755)
        self.sd = t / "sd"
        (self.sd / "mib-telemetry" / "bin").mkdir(parents=True)
        self.feat = t / "mibr/config/features"
        self.feat.mkdir(parents=True)
        self.env = dict(os.environ, PATH=str(t / "tools") + os.pathsep + os.environ["PATH"],
                        STUB_LOG=str(t / "calls.log"), STUB_RUNS=str(t / "runs.log"),
                        MIBR_ROOT=str(t / "mibr"), MIBR_TELEMETRY_SD=str(self.sd),
                        MIBR_TELEMETRY_PID=str(t / "pid"), MIBR_TELEMETRY_LOCK=str(t / "lock"),
                        MIBR_TELEMETRY_LOG=str(t / "tele.log"), MIBR_TELEMETRY_STATUS=str(t / "st"),
                        MIBR_TELEMETRY_STOPFILE=str(t / "stopf"), MIBR_TELEMETRY_CHILD=str(t / "child"),
                        MIBR_TELEMETRY_STATE=str(t / "state"), MIBR_TELEMETRY_PARITY_PID=str(t / "nopar"),
                        MIBR_TELEMETRY_ON=str(t / "tools" / "on"), MIBR_TELEMETRY_SHELL=SHELL,
                        MIBR_TELEMETRY_SETTLE="0", MIBR_TELEMETRY_STOP_WAIT="3",
                        MIBR_TELEMETRY_B1="1", MIBR_TELEMETRY_B2="1", MIBR_TELEMETRY_B3="1", MIBR_TELEMETRY_B4="1",
                        MIBR_OPTIONS_ACK=str(t / "options.ack"))
        self.addCleanup(self.reap)

    def reap(self):
        for name in ("pid", "child"):
            try:
                os.kill(int((self.t / name).read_text().split()[0]), signal.SIGKILL)
            except (OSError, ValueError, IndexError):
                pass

    def run_script(self, *args, **env):
        e = dict(self.env, **env)
        done = subprocess.run([SHELL, str(SCRIPT), *args], env=e, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              text=True, timeout=90)
        self.assertEqual(done.returncode, 0, done.stderr)
        return done.stdout

    def switch(self, value, name="telemetry.conf", magic="MIBR_TELEMETRY/1"):
        (self.feat / name).write_text("%s\nrevision=1\nvalue=%s\n" % (magic, value))

    def files(self, config=True, binary=True):
        d = self.sd / "mib-telemetry"
        if binary:
            (d / "bin/mibmqtt").write_text(STUB_BIN)
            (d / "bin/mibmqtt").chmod(0o755)
        if config:
            (d / "telemetry.json").write_text("{}\n")

    def calls(self):
        p = self.t / "calls.log"
        return p.read_text().splitlines() if p.exists() else []

    def alive(self):
        try:
            os.kill(int((self.t / "pid").read_text().split()[0]), 0)
            return True
        except (OSError, ValueError, IndexError):
            return False

    def until(self, cond, seconds=15):
        end = time.time() + seconds
        while time.time() < end:
            if cond():
                return True
            time.sleep(0.2)
        return cond()

    def test_off_and_missing_files_do_nothing(self):
        self.files()
        self.assertEqual(self.run_script("start").strip(), "MIBR_TELEMETRY=DISABLED")  # no switch file = off
        self.switch("off")
        self.assertEqual(self.run_script("start").strip(), "MIBR_TELEMETRY=DISABLED")
        self.assertEqual(self.run_script("status").strip(), "MIBR_TELEMETRY=DISABLED")
        self.switch("on", magic="WRONG/1")                        # damaged file = off
        self.assertEqual(self.run_script("start").strip(), "MIBR_TELEMETRY=DISABLED")
        self.switch("on")
        (self.sd / "mib-telemetry/telemetry.json").unlink()
        self.assertEqual(self.run_script("start").strip(), "MIBR_TELEMETRY=NO_SD")
        self.assertEqual(self.run_script("status").strip(), "MIBR_TELEMETRY=NO_SD")
        self.assertEqual(self.calls(), [], "no mount, no on, no binary without switch and both files")
        self.assertIn("START_NO_FILES", (self.t / "tele.log").read_text())

    def test_start_status_stop_cycle(self):
        self.files()
        self.switch("on")
        out = self.run_script("start").strip()
        self.assertTrue(out.startswith("MIBR_TELEMETRY=RUNNING pid="), out)
        self.assertTrue(self.alive())
        calls = self.calls()
        self.assertEqual(calls[0], "mount -uw %s" % self.sd)
        self.assertTrue(any(c.startswith("on -d") for c in calls))
        self.assertTrue(any(c == "mibmqtt run -config %s" % (self.sd / "mib-telemetry/telemetry.json") for c in calls))
        self.assertFalse(any("-duration" in c for c in calls))
        self.assertEqual(list((self.sd / "mib-telemetry/logs").glob(".write-test*")), [], "write test file removed")
        self.assertEqual(self.run_script("start").strip(), out, "idempotent: same pid")
        self.assertEqual(sum(c.startswith("mount -uw") for c in self.calls()), 1, "no second remount")
        status = self.run_script("status").splitlines()
        self.assertEqual(status[0], out)
        self.assertEqual(status[1:], ["mqtt=connected", "tailnet=up"])
        pid = int((self.t / "pid").read_text())
        self.assertEqual(self.run_script("stop").strip(), "MIBR_TELEMETRY=STOPPED")
        self.assertTrue((self.t / "stopf").exists(), "stop marker set")
        self.assertTrue(self.until(lambda: not self.alive()))
        self.assertFalse((self.t / "pid").exists())
        self.assertEqual(self.calls()[-1], "mount -ur %s" % self.sd, "read-only again when nobody else writes")
        self.assertEqual(self.run_script("status").strip(), "MIBR_TELEMETRY=STOPPED")
        def gone():
            try:
                os.kill(pid, 0)
                return False
            except OSError:
                return True
        self.assertTrue(self.until(gone, 5), "supervisor process is gone")

    def test_stop_leaves_sd_writable_while_others_may_write(self):
        self.files()
        self.switch("on")
        self.run_script("start")
        self.switch("on", name="sd-log.conf", magic="MIBR_SD_LOG/1")
        self.run_script("stop")
        self.assertFalse(any(c.startswith("mount -ur") for c in self.calls()))
        self.assertIn("SD_LEFT_RW", (self.t / "tele.log").read_text())

    def test_remount_failure_reports_no_sd(self):
        self.files()
        self.switch("on")
        self.assertEqual(self.run_script("start", MOUNT_FAIL="1").strip(), "MIBR_TELEMETRY=NO_SD")
        self.assertFalse(any(c.startswith("mibmqtt") for c in self.calls()))

    def test_log_rotation_at_one_megabyte(self):
        self.files()
        self.switch("on")
        logs = self.sd / "mib-telemetry/logs"
        logs.mkdir()
        (logs / "run.log").write_bytes(b"x" * (1048576 + 10))
        self.run_script("start")
        self.assertEqual((logs / "run.log.1").stat().st_size, 1048576 + 10)
        self.assertLess((logs / "run.log").stat().st_size, 1000)
        self.run_script("stop")
        (logs / "run.log").write_bytes(b"y" * 100)
        self.run_script("start")
        self.assertFalse((logs / "run.log.1").read_bytes().startswith(b"y"), "small log is not rotated")
        self.run_script("stop")

    def test_apply_starts_or_stops_in_the_background(self):
        self.files()
        self.switch("on")
        self.assertEqual(self.run_script("apply").strip(), "MIBR_TELEMETRY_APPLY=START")
        self.assertTrue(self.until(self.alive))
        self.switch("off")
        self.assertEqual(self.run_script("apply").strip(), "MIBR_TELEMETRY_APPLY=STOP")
        self.assertTrue(self.until(lambda: not self.alive()))

    def test_supervisor_restarts_with_backoff_and_gives_up(self):
        self.files()
        self.switch("on")
        e = dict(MIBMQTT_MODE="crash", MIBR_TELEMETRY_MAX_CRASH="4", MIBR_TELEMETRY_SETTLE="0")
        self.run_script("start", **e)
        self.assertTrue(self.until(lambda: (self.t / "state").exists(), 40), "gave up")
        self.assertEqual((self.t / "state").read_text().strip(), "MIBR_TELEMETRY=FAILED")
        runs = (self.t / "runs.log").read_text().split()
        self.assertEqual(len(runs), 4)
        log = (self.t / "tele.log").read_text()
        self.assertEqual(log.count("RESTART mibmqtt"), 3)
        self.assertIn("GAVE_UP", log)
        self.assertTrue(self.until(lambda: not (self.t / "pid").exists()))
        self.assertEqual(self.run_script("status", **e).strip(), "MIBR_TELEMETRY=FAILED")

    def test_supervisor_restarts_after_a_crash_and_stop_ends_it(self):
        self.files()
        self.switch("on")
        self.run_script("start")
        child = int((self.t / "child").read_text())
        os.kill(child, signal.SIGKILL)
        self.assertTrue(self.until(lambda: (self.t / "runs.log").read_text().split().__len__() >= 2, 20), "restarted")
        self.assertIn("RESTART mibmqtt", (self.t / "tele.log").read_text())
        self.assertTrue(self.alive())
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))
        time.sleep(2.5)
        self.assertEqual(len((self.t / "runs.log").read_text().split()), 2, "no restart after stop")

    def test_options_request_is_written_to_the_sd_card_and_restarts_without_a_crash(self):
        self.files()
        self.switch("on")
        req = self.t / "options.new"
        opt = self.sd / "mibr-config" / "options.conf"
        env = dict(MIBR_TELEMETRY_OPTNEW=str(req), MIBR_TELEMETRY_OPTION_DEBOUNCE="3")
        self.env.update(env)
        self.run_script("start")
        self.assertTrue(self.until(lambda: (self.t / "runs.log").exists()))
        req.write_text("garbage\n")
        self.assertTrue(self.until(lambda: not req.exists()), "a request without the options magic is dropped")
        self.assertFalse(opt.exists())
        self.assertIn("OPTIONS_REQUEST_INVALID", (self.t / "tele.log").read_text())
        # debounce: three changes 1.2 s apart (each restarts the quiet period) lead to exactly one write and one restart
        for v in ("100", "150", "250"):
            req.write_text("MIBR_OPTIONS/1\nversion=1\ntelemetry_traffic_daily=%s\ncrc32=00000000\n" % v)
            time.sleep(1.2)
            self.assertFalse(opt.exists(), "not applied while the request keeps changing")
        self.assertTrue(self.until(lambda: opt.exists() and not req.exists()), "request copied to the SD card")
        self.assertIn("telemetry_traffic_daily=250", opt.read_text())
        self.assertTrue(opt.read_text().startswith("MIBR_OPTIONS/1\n"))
        self.assertTrue(self.until(lambda: len((self.t / "runs.log").read_text().split()) >= 2, 20), "mibmqtt started again")
        log = (self.t / "tele.log").read_text()
        self.assertIn("OPTIONS_WRITTEN", log)
        self.assertIn("OPTIONS_RELOAD", log)
        self.assertEqual(log.count("OPTIONS_RELOAD"), 1, "one restart for several changes")
        self.assertNotIn("RESTART mibmqtt", log, "a requested restart is not a crash")
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))

    def ack(self):
        p = self.t / "options.ack"
        return dict(l.split("=", 1) for l in p.read_text().splitlines()[1:] if "=" in l) if p.exists() else {}

    def test_options_request_is_validated_and_acknowledged(self):
        self.files()
        self.switch("on")
        req = self.t / "options.new"
        opt = self.sd / "mibr-config" / "options.conf"
        self.env.update(MIBR_TELEMETRY_OPTNEW=str(req), MIBR_TELEMETRY_OPTION_DEBOUNCE="2")
        self.run_script("start")
        self.assertTrue(self.until(lambda: (self.t / "runs.log").exists()))
        # a valid request: written (directory and file are created) and acknowledged with its crc
        req.write_text("MIBR_OPTIONS/1\nversion=1\ntelemetry_traffic_daily=250\ncarplay_nav=on\ncrc32=0badf00d\n")
        self.assertTrue(self.until(lambda: opt.exists() and not req.exists()))
        self.assertTrue(self.until(lambda: self.ack().get("result") == "OK"))
        a = self.ack()
        self.assertEqual((a["generation"], a["request_crc"], a["keys"]),
                         ("1", "0badf00d", "version,telemetry_traffic_daily,carplay_nav"))
        self.assertTrue((self.t / "options.ack").read_text().startswith("MIBR_OPTIONS_ACK/1\n"))
        # an unknown key, a value outside the range and a bad value reject the whole request: nothing is written
        before = opt.read_text()
        for bad, key in (("bogus_key=1\n", "bogus_key"), ("telemetry_traffic_daily=99999\n", "telemetry_traffic_daily"),
                         ("carplay_nav=maybe\n", "carplay_nav")):
            gen = int(self.ack()["generation"])
            req.write_text("MIBR_OPTIONS/1\nversion=1\n" + bad + "crc32=0badf00d\n")
            self.assertTrue(self.until(lambda: int(self.ack().get("generation", 0)) > gen and not req.exists(), 20), key)
            a = self.ack()
            self.assertEqual((a["result"], a["bad"]), ("REJECTED", key))
            self.assertEqual(opt.read_text(), before, "a rejected request never reaches options.conf")
        gen = int(self.ack()["generation"])
        req.write_text("MIBR_OPTIONS/1\nversion=1\n")
        self.assertTrue(self.until(lambda: int(self.ack().get("generation", 0)) > gen and not req.exists(), 20))
        self.assertIn("crc32-missing", self.ack()["bad"])
        self.assertIn("OPTIONS_REQUEST_REJECTED", (self.t / "tele.log").read_text())
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))

    def test_options_request_with_crlf_line_ends_is_accepted(self):
        # an options.conf saved on Windows (CRLF) must not be rejected as "header"/bad values; keys are reported without CR
        self.files()
        self.switch("on")
        req = self.t / "options.new"
        opt = self.sd / "mibr-config" / "options.conf"
        self.env.update(MIBR_TELEMETRY_OPTNEW=str(req), MIBR_TELEMETRY_OPTION_DEBOUNCE="2")
        self.run_script("start")
        self.assertTrue(self.until(lambda: (self.t / "runs.log").exists()))
        req.write_bytes(b"MIBR_OPTIONS/1\r\nversion=1\r\ntelemetry_traffic_daily=250\r\ncarplay_nav=on\r\ncrc32=0badf00d\r\n")
        self.assertTrue(self.until(lambda: opt.exists() and not req.exists()), "CRLF request copied to the SD card")
        self.assertTrue(self.until(lambda: self.ack().get("result") == "OK"))
        a = self.ack()
        self.assertEqual((a["request_crc"], a["keys"]), ("0badf00d", "version,telemetry_traffic_daily,carplay_nav"))
        self.assertNotIn("OPTIONS_REQUEST_INVALID", (self.t / "tele.log").read_text())
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))

    def test_connect_hook_runs_after_a_successful_options_write_only(self):
        self.files()
        self.switch("on")
        req = self.t / "options.new"
        hook = self.t / "connect-apply.ksh"
        hook.write_text('echo "$1" >> "%s"\n' % (self.t / "hook.log"))
        self.env.update(MIBR_TELEMETRY_OPTNEW=str(req), MIBR_TELEMETRY_OPTION_DEBOUNCE="2", MIBR_CONNECT_APPLY=str(hook))
        self.run_script("start")
        self.assertTrue(self.until(lambda: (self.t / "runs.log").exists()))
        req.write_text("MIBR_OPTIONS/1\nversion=1\nbogus_key=1\ncrc32=0badf00d\n")
        self.assertTrue(self.until(lambda: self.ack().get("result") == "REJECTED"))
        self.assertFalse((self.t / "hook.log").exists(), "a rejected request does not trigger the module hook")
        req.write_text("MIBR_OPTIONS/1\nversion=1\ncarplay_nav=on\ncrc32=0badf00d\n")
        self.assertTrue(self.until(lambda: (self.t / "hook.log").exists()))
        self.assertEqual((self.t / "hook.log").read_text().split(), ["apply"])
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))

    def test_connect_status_is_rewritten_after_boot_and_bind_is_retried(self):
        # beta10.3 (F13/F16): /tmp/mibr-connect.status is RAM and gone after a boot; error=bind is retried with "apply nowait", bounded
        self.files()
        self.switch("on")
        status = self.t / "mibr-connect.status"
        hook = self.t / "connect-apply.ksh"
        hook.write_text('echo "$@" >> "%s"\n'
                        'case "$1" in status) printf "state=ERROR\\nerror=bind\\n" > "%s" ;; '
                        'apply) printf "state=OK\\nerror=none\\n" > "%s" ;; esac\n'
                        % (self.t / "hook.log", status, status))
        self.env.update(MIBR_CONNECT_APPLY=str(hook), MIBR_CONNECT_STATUS=str(status), MIBR_CONNECT_TICK="2")
        self.run_script("start")
        self.assertTrue(self.until(lambda: (self.t / "hook.log").exists() and "apply nowait" in (self.t / "hook.log").read_text(), 40))
        calls = (self.t / "hook.log").read_text().splitlines()
        self.assertEqual(calls[0], "status", "a missing status file is rewritten first")
        self.assertTrue(self.until(lambda: "CONNECT_BIND_OK" in (self.t / "tele.log").read_text(), 20))
        n = (self.t / "hook.log").read_text().count("apply nowait")
        time.sleep(5)
        self.assertEqual((self.t / "hook.log").read_text().count("apply nowait"), n, "no retry once the status no longer says bind")
        self.assertEqual((self.t / "tele.log").read_text().count("CONNECT_BIND_RETRY"), 1, "logged only on change")
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))

    def run_logs(self):
        return "".join(p.read_text(errors="replace") for p in (self.sd / "mib-telemetry").rglob("*.log"))

    def test_flash_binary_is_preferred_and_use_sd_selects_the_sd_copy(self):
        self.files()
        self.switch("on")
        flash = self.t / "flash" / "mibmqtt"
        flash.parent.mkdir()
        flash.write_text(STUB_BIN)
        flash.chmod(0o755)
        self.env.update(MIBR_TELEMETRY_BIN_FLASH=str(flash))
        self.run_script("start")
        self.assertTrue(self.until(lambda: "bin=%s" % flash in self.run_logs()))
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))
        # rollback step 1: the marker selects the SD copy, the flash copy stays
        (self.sd / "mib-telemetry" / "bin" / "USE_SD").write_text("")
        self.run_script("start")
        self.assertTrue(self.until(lambda: "bin=%s" % (self.sd / "mib-telemetry" / "bin" / "mibmqtt") in self.run_logs()))
        self.assertTrue(flash.exists())
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))

    def test_flash_binary_missing_or_not_executable_falls_back_to_the_sd_copy(self):
        self.files()
        self.switch("on")
        flash = self.t / "flash" / "mibmqtt"
        flash.parent.mkdir()
        flash.write_text(STUB_BIN)
        flash.chmod(0o644)
        self.env.update(MIBR_TELEMETRY_BIN_FLASH=str(flash))
        self.run_script("start")
        self.assertTrue(self.until(lambda: "bin=%s" % (self.sd / "mib-telemetry" / "bin" / "mibmqtt") in self.run_logs()))
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))

    def test_three_step_rollback(self):
        self.files()
        bindir = self.sd / "mib-telemetry" / "bin"
        flashdir = self.t / "mibr" / "telemetry"
        (flashdir / "bin").mkdir(parents=True)
        (flashdir / "bin" / "mibmqtt").write_text(STUB_BIN)
        script = self.t / "mibr" / "scripts" / "mibr-telemetry.ksh"
        script.parent.mkdir(parents=True)
        script.write_text("new-script\n")
        backup = self.t / "backup"
        backup.mkdir()
        (backup / "mibr-telemetry.ksh").write_text("old-script\n")
        (bindir / "mibmqtt.prev25").write_text("prev25-bytes\n")
        env = dict(self.env, MQR_NORESTART="1", MQR_SCRIPT=str(script), MQR_FLASHDIR=str(flashdir), MQR_MOUNT=str(self.t),
                   BACKUP=str(backup))
        ROLL = SCRIPT.parent / "mibr-mqtt-rollback.ksh"

        def roll(step):
            return subprocess.run([SHELL, str(ROLL), step], env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=60)

        self.assertEqual(roll("9").returncode, 2)
        self.assertEqual(roll("1").returncode, 0)
        self.assertTrue((bindir / "USE_SD").exists() and (flashdir / "bin" / "mibmqtt").exists())
        (bindir / "USE_SD").unlink()
        self.assertEqual(roll("2").returncode, 0)
        self.assertEqual((bindir / "mibmqtt").read_text(), "prev25-bytes\n")
        self.assertTrue((bindir / "USE_SD").exists())
        self.assertEqual(roll("2").returncode, 1, "without prev25 step 2 refuses")
        self.assertEqual(roll("3").returncode, 0)
        self.assertFalse(flashdir.exists())
        self.assertEqual(script.read_text(), "old-script\n")
        self.assertIn("ROLLBACK3=OK", (bindir.parent / "flashmove.log").read_text())

    def test_without_the_options_library_the_supervisor_behaves_as_before(self):
        self.files()
        self.switch("on")
        req = self.t / "options.new"
        opt = self.sd / "mibr-config" / "options.conf"
        self.env.update(MIBR_TELEMETRY_OPTNEW=str(req), MIBR_TELEMETRY_OPTION_DEBOUNCE="2",
                        MIBR_OPTIONS_LIB=str(self.t / "missing.lib.sh"))
        self.run_script("start")
        self.assertTrue(self.until(lambda: (self.t / "runs.log").exists()))
        req.write_text("MIBR_OPTIONS/1\nunknown_key=1\ncrc32=00000000\n")
        self.assertTrue(self.until(lambda: opt.exists() and not req.exists()))
        self.assertFalse((self.t / "options.ack").exists())
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))

    def test_supervisor_remounts_the_sd_card_while_running(self):
        """Another SD user went read-only (simulated: the log dir became a file, so the write test fails)."""
        self.files()
        self.switch("on")
        logs = self.sd / "mib-telemetry/logs"
        self.run_script("start", MIBR_TELEMETRY_SD_CHECK="2", STUB_FIX=str(logs))
        shutil.rmtree(logs)
        logs.write_text("not writable")
        def logged():
            p = self.t / "tele.log"
            return p.exists() and "SD_REMOUNTED" in p.read_text()
        self.assertTrue(self.until(logged, 20))
        self.assertTrue(logs.is_dir(), "mount -uw fixed it")
        self.assertEqual(sum(c.startswith("mount -uw") for c in self.calls()), 2, "one at start, one re-assert")
        self.assertTrue(self.alive())

    def test_supervisor_checks_the_sd_card_before_a_restart(self):
        self.files()
        self.switch("on")
        self.run_script("start", MIBMQTT_MODE="crash", MIBR_TELEMETRY_MAX_CRASH="3")
        self.assertTrue(self.until(lambda: (self.t / "state").exists(), 40))
        self.assertEqual(sum(c.startswith("mount -uw") for c in self.calls()), 1, "card stayed writable: no extra remount")

    def test_stop_kills_a_deaf_service(self):
        self.files()
        self.switch("on")
        self.run_script("start", MIBMQTT_MODE="deaf")
        child = int((self.t / "child").read_text())
        self.run_script("stop")
        self.assertTrue(self.until(lambda: not self.alive()))
        def gone():
            try:
                os.kill(child, 0)
                return False
            except OSError:
                return True
        self.assertTrue(self.until(gone, 5))
        self.assertIn("STOP_KILL", (self.t / "tele.log").read_text())

    def test_switch_off_while_running_ends_supervision(self):
        self.files()
        self.switch("on")
        self.run_script("start", MIBMQTT_MODE="crash", MIBR_TELEMETRY_MAX_CRASH="50")
        self.switch("off")
        self.assertTrue(self.until(lambda: not self.alive(), 15))
        self.assertIn("WORKER_SWITCH_OFF", (self.t / "tele.log").read_text())


class WatchHook(unittest.TestCase):
    def test_watch_starts_telemetry_once_after_hmi_up(self):
        text = WATCH.read_text()
        self.assertIn('"$SHELLX" "$TELE" start >>"$TELE_LOG" 2>&1 </dev/null &', text)
        body = text.split("check_telemetry(){")[1].split("}")[0]
        self.assertIn('[ -e "$HMI_UP" ]', body)
        self.assertIn("tele_done=1", body)
        self.assertEqual(text.count("    check_telemetry\n"), 2, "initial wait loop and main loop")

    def test_watch_hook_runs_in_the_background_and_never_waits(self):
        with tempfile.TemporaryDirectory(prefix="mibr-watchtele-") as d:
            t = Path(d)
            (t / "tmp").mkdir()
            (t / "app/root/mibr/scripts").mkdir(parents=True)
            fake = t / "app/root/mibr/scripts/mibr-telemetry.ksh"
            fake.write_text('echo "$1 $$" >> %s\nsleep 30\n' % (t / "called"))
            (t / "tmp/mibr-hmi-up").write_text("")
            env = dict(os.environ, MIBR_WATCH_APP=str(t / "app"), MIBR_WATCH_TMP=str(t / "tmp"), MIBR_WATCH_SHELL=SHELL,
                       MIBR_WATCH_INITIAL="2", MIBR_WATCH_FAST="1", MIBR_WATCH_TICK="1")
            p = subprocess.Popen([SHELL, str(WATCH)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            try:
                end = time.time() + 15
                while time.time() < end and not (t / "called").exists():
                    time.sleep(0.2)
                time.sleep(3)
                lines = (t / "called").read_text().split("\n")
                self.assertEqual([l.split()[0] for l in lines if l], ["start"], "called once with start")
                self.assertTrue((t / "tmp/mibr-watch.state").exists(), "the watchdog loop kept running (not blocked)")
            finally:
                (t / "tmp/mibr-watch.stop").write_text("")
                p.wait(timeout=30)
                subprocess.run(["pkill", "-f", str(fake)], check=False)


if __name__ == "__main__":
    unittest.main()
