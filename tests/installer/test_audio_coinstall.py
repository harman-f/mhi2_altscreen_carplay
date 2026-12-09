"""Installer tests: Audio-UpMix hook co-install and protected user-owned paths (beta6).

Synthetic fake unit (never OEM bytes). The unit carries the Audio-UpMix hook entry in smartphone_integrator.json plus the
hook .so, the Google Earth gate JAR and mibmqtt; the installer must keep all of them."""
import shutil
import subprocess
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_mibr_install as base  # noqa: E402
from test_mibr_install import PROFILE, REPO, sh  # noqa: E402
from test_wireless_module import ROOT, WirelessBase  # noqa: E402

HOOK = "/mnt/app/eso/hooks/libmhi2_audio_hook.so"
SI_REL = "etc/eso/production/smartphone_integrator.json"
SI_AWK_REL = "integration/si-carplay.awk"
KIT_AWK = REPO / "modules/audio/runtime/upmix/awk/patch_si.awk"
SI_STOCK = (b'{\n  "children": {\n    "gal": {\n      "envs":["G=1"],\n      "exec":"gal"\n    },\n'
            b'    "carplay": {\n      "name":"carplay",\n      "envs":["A=1", "LD_PRELOAD=/eso/lib/libstock.so"],\n'
            b'      "exec":"cp"\n    }\n  }\n}\n')
GATE_JAR = b"gate-jar-v2d-bytes\n"
MQTT = b"ELF-mibmqtt-e57355d7d\n"


def kit_awk(data, mode):
    r = subprocess.run(["awk", "-v", "hook=" + HOOK, "-v", "mode=" + mode, "-v", "order=last", "-f", str(KIT_AWK)],
                       input=data, capture_output=True)
    assert r.returncode == 0, r.stderr
    return r.stdout


def run_awk(awk_file, data):
    r = subprocess.run(["awk", "-f", str(awk_file)], input=data, capture_output=True)
    assert r.returncode == 0, r.stderr
    return r.stdout


@unittest.skipUnless(shutil.which("awk"), "awk not available")
class AudioCoinstall(WirelessBase):
    hooked = True

    def build_unit(self):
        super().build_unit()
        self.wr(self.system / SI_REL, kit_awk(SI_STOCK, "add") if self.hooked else SI_STOCK)
        self.wr(self.eso / "hooks/libmhi2_audio_hook.so", b"hook-so-28f5823d\n", 0o755)
        self.wr(self.eso / "hmi/lsd/jars/MIBR-GoogleEarthGate.jar", GATE_JAR)
        self.wr(self.sd / "mib-telemetry/bin/mibmqtt", MQTT, 0o755)

    def build_package(self, extra=None):
        awk_path = REPO / "modules/profiles" / PROFILE / SI_AWK_REL
        self.si_patched = run_awk(awk_path, SI_STOCK)
        root = "profiles/%s/" % PROFILE
        files = {root + SI_AWK_REL: awk_path.read_bytes()}
        files.update(extra or {})
        super().build_package(files)
        # append the SI row to the variants.list the base class wrote and reseal
        vk = root + "integration/variants.list"
        row = ("/mnt/system/%s %s %s %s%s %s 644\n"
               % (SI_REL, sh(SI_STOCK), sh(self.si_patched), root, SI_AWK_REL, sh(awk_path.read_bytes())))
        self.files[vk] = self.files[vk] + row.encode()
        self.seal()

    def si(self):
        return (self.system / SI_REL).read_bytes()

    def protected(self):
        return {
            "hook": (self.eso / "hooks/libmhi2_audio_hook.so").read_bytes(),
            "jar": (self.eso / "hmi/lsd/jars/MIBR-GoogleEarthGate.jar").read_bytes(),
            "mqtt": (self.sd / "mib-telemetry/bin/mibmqtt").read_bytes(),
        }

    def test_apply_keeps_audio_hook_entry_and_protected_files(self):
        before = self.protected()
        r = self.run_inst("--check")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("Audio-UpMix hook entry found", r.stdout)
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.si(), kit_awk(self.si_patched, "add"))
        self.assertIn(HOOK.encode(), self.si())
        self.assertIn(b"libmibr_carplay111.so", self.si())
        self.assertEqual(self.protected(), before)
        st = self.run_inst(script="mibr-status.ksh")
        self.assertEqual(st.returncode, 0, st.stdout)

    def test_second_apply_is_idempotent_with_the_hook(self):
        self.assertEqual(self.apply().returncode, 0)
        tree = self.unit_tree()
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(tree, self.unit_tree())

    def test_already_patched_json_with_hook_is_left_untouched(self):
        self.wr(self.system / SI_REL, kit_awk(self.si_patched, "add"))
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.si(), kit_awk(self.si_patched, "add"))

    def test_uninstall_restores_stock_but_keeps_the_hook_entry(self):
        self.assertEqual(self.apply().returncode, 0)
        r = self.run_inst("--uninstall")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.si(), kit_awk(SI_STOCK, "add"))
        self.assertEqual(self.protected()["hook"], b"hook-so-28f5823d\n")

    def test_foreign_json_without_hook_still_blocks(self):
        self.wr(self.system / SI_REL, SI_STOCK.replace(b"A=1", b"A=2"))
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("foreign state", r.stdout)

    # ---- beta9 named change: mibmqtt ed2bf7a8 in the flash, everything else about mibmqtt stays protected ----
    MQTT_NEW = b"ELF-mibmqtt-ed2bf7a8-synthetic\n"

    def mqtt_package(self, target):
        root = "profiles/%s/" % PROFILE
        src = root + "wireless/bin/mibmqtt"
        row = "%s 0755 %s %s\n" % (sh(self.MQTT_NEW), target, src)
        self.build_package({src: self.MQTT_NEW})
        self.files[root + "payload.manifest"] += row.encode()
        # the known state row (the profile list carries the real pin; the synthetic package pins its own bytes)
        kv = root + "integration/known-states.list"
        self.files[kv] = self.files.get(kv, b"") + ("%s %s keep-mibmqtt-ed2bf7a8\n" % (target, sh(self.MQTT_NEW))).encode()
        self.seal()

    def flash_mqtt(self):
        return self.app / "root/mibr/telemetry/bin/mibmqtt"

    def test_named_change_flash_mibmqtt_is_installed_and_the_sd_copy_stays(self):
        before = self.protected()
        self.mqtt_package("/mnt/app/root/mibr/telemetry/bin/mibmqtt")
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.flash_mqtt().read_bytes(), self.MQTT_NEW)
        self.assertEqual(self.protected(), before, "the SD copy (rollback source) and the other protected files are untouched")
        tree = self.unit_tree()
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual(tree, self.unit_tree(), "second apply is idempotent")

    def test_named_change_foreign_flash_mibmqtt_blocks(self):
        self.wr(self.flash_mqtt(), b"somebody-elses-binary\n", 0o755)
        self.mqtt_package("/mnt/app/root/mibr/telemetry/bin/mibmqtt")
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertEqual(self.flash_mqtt().read_bytes(), b"somebody-elses-binary\n")

    def test_other_mibmqtt_paths_stay_protected(self):
        self.mqtt_package("/mnt/app/root/mibr/other/mibmqtt")
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("protected user-owned path", r.stdout)

    def test_payload_row_for_gate_jar_blocks(self):
        root = "profiles/%s/" % PROFILE
        src = root + "wireless/bin/MIBR-GoogleEarthGate.jar"
        row = "%s 0644 /mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar %s\n" % (sh(b"evil\n"), src)
        self.build_package({src: b"evil\n"})
        self.files[root + "payload.manifest"] += row.encode()
        self.seal()
        r = self.apply()
        self.assertEqual(r.returncode, 10, r.stdout)
        self.assertIn("protected user-owned path", r.stdout)
        self.assertEqual(self.protected()["jar"], GATE_JAR)

    def test_known_previous_wireless_script_is_replaced_not_blocked(self):
        # the live-installed LTE-thread script (989c03e) is a known previous state in the repo profile
        kl = (REPO / "modules/profiles" / PROFILE / "integration/known-states.list").read_text()
        self.assertIn("b65fc022840c4f2c57a63ae1728b01c980fde3c96fcd3f3e26f003e16d19c759", kl)
        self.assertIn("/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless.ksh", kl)
        live = b"#!/bin/ksh\n# live lte script\nexit 0\n"
        tgt = "/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless.ksh"
        self.wr(self.new / "addons/wireless/bin/mibr-wireless.ksh", live, 0o755)
        r = self.run_inst("--check")
        self.assertEqual(r.returncode, 10, r.stdout)       # unknown bytes: blocked
        root = "profiles/%s/" % PROFILE
        self.build_package({root + "integration/known-states.list":
                            ("%s %s live-test\n" % (tgt, sh(live))).encode()})
        r = self.apply()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual((self.new / "addons/wireless/bin/mibr-wireless.ksh").read_bytes(), b"#!/bin/ksh\nexit 0\n")


class AudioCoinstallNoHook(AudioCoinstall):
    hooked = False

    def test_apply_without_hook_is_the_plain_package_state(self):
        self.assertEqual(self.apply().returncode, 0)
        self.assertEqual(self.si(), self.si_patched)
        self.assertNotIn(HOOK.encode(), self.si())

    # the hook-specific tests above assume a hooked unit
    test_apply_keeps_audio_hook_entry_and_protected_files = None
    test_already_patched_json_with_hook_is_left_untouched = None
    test_uninstall_restores_stock_but_keeps_the_hook_entry = None
    test_second_apply_is_idempotent_with_the_hook = None


if __name__ == "__main__":
    unittest.main()
