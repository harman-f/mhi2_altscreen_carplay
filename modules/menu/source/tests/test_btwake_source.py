"""beta10: static contract of the BT wake source and the :19811 settings server (the DSI part needs the unit)."""
import pathlib
import re
import unittest

JAVA = pathlib.Path(__file__).resolve().parents[1] / "java" / "de" / "mibr" / "hmi"
SRC = pathlib.Path(__file__).resolve().parents[1]


class BtWakeSource(unittest.TestCase):
    def text(self, name):
        return (JAVA / name).read_text(encoding="utf-8")

    def test_only_notification_calls_on_the_services(self):
        src = self.text("MibrBtWakeSource.java")
        calls = set(re.findall(r"\b(?:bt|b|power|p|proxy)\.(\w+)\(", src))
        self.assertEqual(calls, {"clearNotification", "setNotification", "getService"})

    def test_subscribed_attributes(self):
        src = self.text("MibrBtWakeSource.java")
        self.assertEqual(set(re.findall(r"DSIBluetooth\.(ATTR_\w+)", src)), {"ATTR_BTSTATE", "ATTR_TRUSTEDDEVICES"})
        self.assertEqual(set(re.findall(r"DSIPowerManagement\.(ATTR_\w+)", src)), {"ATTR_POWERMANAGEMENTSTATE", "ATTR_CLAMPSIGNAL"})

    def test_adapter_has_real_and_empty_methods(self):
        src = self.text("MibrBtWakeAdapter.java")
        self.assertGreater(len(re.findall(r"public void \w+\(", src)), 40)
        stubs = re.findall(r"public void (\w+)\([^)]*\) \{ \}", src)
        for real in ("updateTrustedDevices", "updateBTState", "updatePowerManagementState", "updateClampSignal"):
            self.assertNotIn(real, stubs)

    def test_wake_file_format_and_paths(self):
        logic = self.text("MibrBtWakeLogic.java")
        self.assertIn('mac + " " + now + " " + wakeSeq', logic)
        self.assertIn('"/tmp/carplay_bt_wake"', self.text("MibrBtWakeSource.java"))
        self.assertIn("19811", self.text("MibrDaemonSettingsServer.java"))

    def test_no_second_settings_store(self):
        src = self.text("MibrDaemonSettings.java")
        for sw in ("WIRELESS", "WIRELESS_USB", "WIRELESS_INTERNET", "WIRELESS_AUTO"):
            self.assertIn("MibrDurableSwitch." + sw, src)
        self.assertNotRegex(src, r"FileOutputStream\([^)]*(conf|persist)")

    def test_gpl_and_credit_headers(self):
        for n in ("MibrBtWakeLogic", "MibrBtWakeSource", "MibrBtWakeAdapter", "MibrDaemonSettings", "MibrDaemonSettingsServer"):
            head = self.text(n + ".java")[:1500]
            self.assertIn("GPL-3.0", head)
            self.assertIn("LuKa", head)

    def test_hooked_and_built(self):
        home = self.text("MibrHomeCio.java")
        self.assertIn("MibrDaemonSettings.start()", home)
        self.assertIn("MibrBtWakeSource.start()", home)
        self.assertLess(home.index("MibrBtWakeSource.start()"), home.index("markHmiUp()"))
        build = (SRC / "toolchain" / "build_carplay_settings_home.sh").read_text(encoding="utf-8")
        for n in ("MibrBtWakeLogic", "MibrDaemonSettingsServer", "MibrDaemonSettings", "MibrBtWakeAdapter", "MibrBtWakeSource"):
            self.assertIn("/" + n + ".java", build)


if __name__ == "__main__":
    unittest.main()
