"""r17: the comfort source is read-only by construction (static check of the sources; DSI itself needs the unit)."""
import pathlib
import re
import unittest

JAVA = pathlib.Path(__file__).resolve().parents[1] / "java" / "de" / "mibr" / "hmi"


class ComfortSourceReadOnly(unittest.TestCase):
    def text(self, name):
        return (JAVA / name).read_text(encoding="utf-8")

    def test_only_notification_calls_on_the_service(self):
        src = self.text("MibrComfortSource.java")
        calls = set(re.findall(r"\b(?:comfort|c|proxy)\.(\w+)\(", src))
        self.assertEqual(calls, {"clearNotification", "setNotification", "getService"})
        self.assertNotRegex(src, r"(?:comfort|c|proxy)\.(?:set(?!Notification)|request|acknowledge)[A-Z]\w*\(")

    def test_subscribes_exactly_lock_and_window_status(self):
        src = self.text("MibrComfortSource.java")
        self.assertEqual(re.findall(r"DSICarComfort\.(ATTR_\w+)", src),
                         ["ATTR_DOORLOCKINGLOCKSTATUS", "ATTR_DOORLOCKINGWINDOWSTATUS"])

    def test_adapter_stubs_are_empty_and_complete(self):
        src = self.text("MibrComfortAdapter.java")
        methods = re.findall(r"public void (\w+)\(", src)
        self.assertEqual(len(methods), 107)  # 104 stubs + the two real methods + asyncException
        stubs = re.findall(r"public void (\w+)\([^)]*\) \{ \}", src)
        self.assertEqual(len(stubs), 105)
        self.assertNotIn("updateDoorLockingLockStatus", stubs)

    def test_started_from_the_home_activator_and_built(self):
        root = JAVA.parents[3]
        home = (JAVA / "MibrHomeCio.java").read_text(encoding="utf-8")
        self.assertIn("MibrComfortSource.start()", home)
        build = (root / "toolchain" / "build_carplay_settings_home.sh").read_text(encoding="utf-8")
        for name in ("MibrComfortState", "MibrComfortAdapter", "MibrComfortSource"):
            self.assertIn("/" + name + ".java", build)


if __name__ == "__main__":
    unittest.main()
