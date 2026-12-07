"""r17: the auxiliary-heater source is read-only by construction (static check of the sources; DSI itself needs the unit)."""
import pathlib
import re
import unittest

JAVA = pathlib.Path(__file__).resolve().parents[1] / "java" / "de" / "mibr" / "hmi"
PREFIX = "ATTR_AUXHEATERCOOLER"


class AuxHeaterSourceReadOnly(unittest.TestCase):
    def text(self, name):
        return (JAVA / name).read_text(encoding="utf-8")

    def test_only_notification_calls_on_the_service(self):
        src = self.text("MibrAuxHeaterSource.java")
        calls = set(re.findall(r"\b(?:heater|c|proxy)\.(\w+)\(", src))
        self.assertEqual(calls, {"clearNotification", "setNotification", "getService"})
        self.assertNotRegex(src, r"(?:heater|c|proxy)\.(?:set(?!Notification)|request|acknowledge)[A-Z]\w*\(")

    def test_no_setter_anywhere(self):
        for name in ("MibrAuxHeaterSource.java", "MibrAuxHeaterAdapter.java", "MibrAuxHeaterState.java"):
            src = self.text(name)
            self.assertNotIn("setAuxHeater", src, name)
            self.assertNotRegex(src, r"\b(?:set|request)AuxHeater", name)
            self.assertNotRegex(src, r"\.request[A-Z]\w*\(", name)

    def test_subscribes_exactly_the_status_attributes(self):
        src = self.text("MibrAuxHeaterSource.java")
        self.assertEqual(re.findall(r"DSICarAuxHeaterCooler\.(ATTR_\w+)", src),
                         [PREFIX + n for n in ("STATE", "ONOFF", "REMAININGTIME", "RUNNINGTIME", "ACTIVETIMER",
                                               "TIMER1", "TIMER2", "TIMER3", "DEFAULTSTARTMODE", "ERRORREASON")])

    def test_adapter_stubs_are_empty_and_complete(self):
        src = self.text("MibrAuxHeaterAdapter.java")
        methods = re.findall(r"public void (\w+)\(", src)
        # 22 interface methods of DSICarAuxHeaterCoolerListener + asyncException
        self.assertEqual(len(methods), 23)
        self.assertEqual(len(set(methods)), 23)
        stubs = re.findall(r"public void (\w+)\([^)]*\) \{ \}", src)
        self.assertEqual(len(stubs), 13)  # 12 interface stubs + asyncException
        for real in ("updateAuxHeaterCoolerState", "updateAuxHeaterCoolerOnOff", "updateAuxHeaterCoolerErrorReason",
                     "updateAuxHeaterCoolerTimer1", "updateAuxHeaterCoolerDefaultStartMode"):
            self.assertIn(real, methods)
            self.assertNotIn(real, stubs)

    def test_started_after_comfort_from_the_home_activator_and_built(self):
        root = JAVA.parents[3]
        home = (JAVA / "MibrHomeCio.java").read_text(encoding="utf-8")
        self.assertIn("MibrAuxHeaterSource.start()", home)
        self.assertLess(home.index("MibrComfortSource.start()"), home.index("MibrAuxHeaterSource.start()"))
        build = (root / "toolchain" / "build_carplay_settings_home.sh").read_text(encoding="utf-8")
        for name in ("MibrAuxHeaterState", "MibrAuxHeaterAdapter", "MibrAuxHeaterSource"):
            self.assertIn("/" + name + ".java", build)
        host = (root / "tests" / "run_view_model_test.sh").read_text(encoding="utf-8")
        self.assertIn("MibrAuxHeaterStateTest", host)


if __name__ == "__main__":
    unittest.main()
