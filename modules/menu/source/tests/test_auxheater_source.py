"""r17: the auxiliary-heater listener is read-only by construction, the planner writes only four setters (static check of the sources; DSI itself needs the unit)."""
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

    def test_no_setter_in_the_read_part(self):
        for name in ("MibrAuxHeaterSource.java", "MibrAuxHeaterAdapter.java", "MibrAuxHeaterState.java"):
            src = self.text(name)
            self.assertNotIn("setAuxHeater", src, name)
            self.assertNotRegex(src, r"\b(?:set|request)AuxHeater", name)
            self.assertNotRegex(src, r"\.request[A-Z]\w*\(", name)

    def test_planner_uses_exactly_the_four_allowed_setters(self):
        plan = self.text("MibrAuxHeaterPlan.java")
        calls = re.findall(r"\bheater\.(\w+)\(", plan)
        self.assertEqual(sorted(set(calls)), ["setAuxHeaterCoolerActiveTimer", "setAuxHeaterCoolerDefaultStartMode",
                                              "setAuxHeaterCoolerRunningTime", "setAuxHeaterCoolerTimer1"])
        self.assertEqual(len(calls), 4)
        self.assertNotRegex(plan, r"\.(?:request|acknowledge)[A-Z]\w*\(")
        self.assertNotIn("setNotification", plan)
        # the decision logic is OEM free and only talks to the Port
        logic = self.text("MibrAuxHeaterPlanLogic.java")
        self.assertNotIn("org.dsi", logic)
        self.assertNotIn("DSICar", logic)
        self.assertNotRegex(logic, r"\bset(?:Aux|Notification)")

    def test_forbidden_setters_nowhere(self):
        for path in sorted(JAVA.glob("*.java")):
            src = path.read_text(encoding="utf-8")
            if path.name != "MibrAuxHeaterStop.java":
                self.assertNotIn("setAuxHeaterCoolerOnOff", src, path.name)
            for name in ("setAuxHeaterSetFactoryDefault", "setAuxHeaterCoolerTimer2",
                         "setAuxHeaterCoolerTimer3", "setAuxHeaterCoolerMode", "setAuxHeaterCoolerEngineHeater"):
                self.assertNotIn(name, src, path.name)
            if path.name not in ("MibrAuxHeaterPlan.java", "MibrAuxHeaterStop.java"):
                self.assertNotRegex(src, r"\bsetAuxHeater\w*\(", path.name)

    def test_planner_is_gated_and_wired(self):
        plan = self.text("MibrAuxHeaterPlan.java")
        self.assertIn("/mnt/app/root/mibr/config/features/auxheater-plan.conf", plan)
        self.assertIn("/tmp/mibr-auxheater-plan.req", plan)
        src = self.text("MibrAuxHeaterSource.java")
        self.assertIn("plan.poll(heater", src)

    def test_stop_can_only_switch_off(self):
        stop = self.text("MibrAuxHeaterStop.java")
        calls = re.findall(r"\bheater\.(\w+)\(([^)]*)\)", stop)
        self.assertEqual(calls, [("setAuxHeaterCoolerOnOff", "false")])
        self.assertNotRegex(stop, r"setAuxHeaterCoolerOnOff\(\s*(?!false\))")
        self.assertIn("public void writeOff()", stop)
        self.assertNotIn("setNotification", stop)
        self.assertNotRegex(stop, r"\.(?:request|acknowledge)[A-Z]\w*\(")
        self.assertIn("/mnt/app/root/mibr/config/features/auxheater-stop.conf", stop)
        self.assertIn("/tmp/mibr-auxheater-stop.req", stop)
        logic = self.text("MibrAuxHeaterStopLogic.java")
        self.assertNotIn("org.dsi", logic)
        self.assertNotIn("DSICar", logic)
        self.assertNotRegex(logic, r"\bset(?:Aux|Notification)")
        self.assertEqual(re.findall(r"void (write\w*)\(([^)]*)\);", logic), [("writeOff", "")])
        self.assertIn("stop.poll(heater", self.text("MibrAuxHeaterSource.java"))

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
        self.assertEqual(len(stubs), 12)  # 12 empty interface stubs; asyncException forwards code + requestId
        self.assertNotIn("asyncException", stubs)
        self.assertRegex(src, r"public void asyncException\(int code, String message, int requestId\) \{\s*try \{ sink\.asyncError\(code, requestId\)")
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
        for name in ("MibrAuxHeaterState", "MibrAuxHeaterPlanLogic", "MibrAuxHeaterStopLogic", "MibrAuxHeaterPlan", "MibrAuxHeaterStop",
                     "MibrAuxHeaterAdapter",
                     "MibrAuxHeaterSource"):
            self.assertIn("/" + name + ".java", build)
        host = (root / "tests" / "run_view_model_test.sh").read_text(encoding="utf-8")
        self.assertIn("MibrAuxHeaterStateTest", host)
        self.assertIn("MibrAuxHeaterPlanLogicTest", host)
        self.assertIn("MibrAuxHeaterStopLogicTest", host)


if __name__ == "__main__":
    unittest.main()
