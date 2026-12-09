import unittest
from pathlib import Path

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import prepare_oem_sources


ACTIVATOR = '''import org.osgi.framework.BundleContext;
public void start(BundleContext bundleContext) {
        this.bundleContext = bundleContext;
    }
    public void stop(BundleContext bundleContext) {
    }
    throw new NoClassDefFoundError().initCause(classNotFoundException);
    this.factory = new Factory(this.logger, configurationManager, this.dictionary, this.idService);
    this.factory.setScriptWidgetService(this.scriptWidgetCioService);
    this.bundleContext.addServiceListener(this, string);
        ServiceReference[] serviceReferenceArray = this.bundleContext.getServiceReferences(null, string);
    this.cioVisualizationService = (CioVisualizationService)object;
'''
WIDGET_FACTORY = '''import de.vw.mib.view.internal.treebuilder.WidgetFactory;
class WidgetFactoryImpl {
    case 55: {
                return new WidgetList();
            }
}
'''

# synthetic stand-in: only the anchor lines plus filler, no OEM code
FUEL_WARNING = '''class PoiTargetFuelWarning {
    private void filler() {
    }
    private void showFuelWarningPopup(boolean bl, boolean bl2) {
        this.traceState("showFuelWarningPopup");
        this.filler();
    }
}
'''

# synthetic stand-ins: the anchor lines plus a neighbour with the same "return null" body
BATTERY_BINDING = '''class TelephoneBindingFactoryCarPlay {
    public BAPStage createNewKeypadStage() {
        return null;
    }

    public BAPStage createNewMobileBatteryLevelStage() {
        return null;
    }

    public BAPStage createNewDataConnectionIndicationStage() {
        return null;
    }
}
'''
BATTERY_SUPPORT = '''class MobileServiceSupportCarPlay {
    void f() {
        mobileServiceSupport_Status.fctList.fctMobileBatteryLevelSupported = false;
    }
}
'''


class PrepareOemSourcesTest(unittest.TestCase):
    def test_patches_only_guarded_owned_hooks(self):
        patched_a = prepare_oem_sources.patch_activator(ACTIVATOR)
        patched_w = prepare_oem_sources.patch_widget_factory(WIDGET_FACTORY)
        self.assertIn("MibrHomeCio.activatorStarted()", patched_a)
        self.assertIn("MibrHomeCio.deactivate()", patched_a)
        self.assertIn("new de.mibr.hmi.MibrVisualizationService", patched_a)
        self.assertIn("catch (Exception invalidSyntaxException)", patched_a)
        self.assertNotIn("import org.osgi.framework.InvalidSyntaxException;", patched_a)
        self.assertIn("Invalid CIO service filter:", patched_a)
        self.assertIn("import de.mibr.hmi.MibrHomeList;", patched_w)
        self.assertIn("return new MibrHomeList();", patched_w)
        self.assertNotIn("return new WidgetList();", patched_w)

    def test_rejects_source_drift_and_double_patch(self):
        with self.assertRaisesRegex(ValueError, "WIDGET_FACTORY_SLOT_55_ANCHOR_COUNT=0"):
            prepare_oem_sources.patch_widget_factory("import de.vw.mib.view.internal.treebuilder.WidgetFactory;\ncase 55: { return null; }")
        patched = prepare_oem_sources.patch_widget_factory(WIDGET_FACTORY)
        with self.assertRaisesRegex(ValueError, "WIDGET_FACTORY_ALREADY_PATCHED"):
            prepare_oem_sources.patch_widget_factory(patched)
        with self.assertRaisesRegex(ValueError, "ACTIVATOR_SERVICE_FILTER_CHECKED_EXCEPTION_ANCHOR_COUNT=0"):
            prepare_oem_sources.patch_activator(ACTIVATOR.replace(
                "    this.bundleContext.addServiceListener(this, string);\n"
                "        ServiceReference[] serviceReferenceArray = this.bundleContext.getServiceReferences(null, string);\n", ""))

    def test_fuel_warning_applied_once(self):
        patched = prepare_oem_sources.patch_fuel_warning(FUEL_WARNING)
        self.assertEqual(patched.count("de.mibr.hmi.MibrFuelPopupGate.suppress()"), 1)
        self.assertIn('this.traceState("showFuelWarningPopup");\n        if (de.mibr.hmi.MibrFuelPopupGate.suppress()) {\n            return;\n        }\n        this.filler();', patched)

    def test_fuel_warning_drift_and_double_patch_fail(self):
        with self.assertRaisesRegex(ValueError, "FUEL_WARNING_POPUP_GATE_ANCHOR_COUNT=0"):
            prepare_oem_sources.patch_fuel_warning(FUEL_WARNING.replace("boolean bl2", "boolean bl3"))
        with self.assertRaisesRegex(ValueError, "FUEL_WARNING_POPUP_GATE_ANCHOR_COUNT=2"):
            prepare_oem_sources.patch_fuel_warning(FUEL_WARNING + FUEL_WARNING)
        patched = prepare_oem_sources.patch_fuel_warning(FUEL_WARNING)
        with self.assertRaisesRegex(ValueError, "FUEL_WARNING_ALREADY_PATCHED"):
            prepare_oem_sources.patch_fuel_warning(patched)

    def test_seat_profiles_have_no_fuel_warning_section(self):
        for profile in ("seat-mu1409-p4708", "seat-mu1447-p4709"):
            with self.assertRaisesRegex(ValueError, "FUEL_WARNING_NOT_DEFINED_FOR_PROFILE"):
                prepare_oem_sources.patch_fuel_warning(FUEL_WARNING, prepare_oem_sources.load_anchors(profile))

    def test_cli_fuel_warning_optional(self):
        import subprocess, tempfile
        script = str(Path(__file__).resolve().parents[1] / "prepare_oem_sources.py")
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            (t / "A.java").write_text(ACTIVATOR)
            (t / "W.java").write_text(WIDGET_FACTORY)
            (t / "F.java").write_text(FUEL_WARNING)
            base = [sys.executable, "-I", script, "--activator", str(t / "A.java"), "--widget-factory", str(t / "W.java")]
            out2 = t / "o2"
            r = subprocess.run(base + ["--out-dir", str(out2)], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertIn("inputs=2", r.stdout)
            self.assertFalse((out2 / prepare_oem_sources.FUEL_WARNING_PATH).exists())
            out3 = t / "o3"
            r = subprocess.run(base + ["--fuel-warning", str(t / "F.java"), "--out-dir", str(out3)], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertIn("inputs=3", r.stdout)
            self.assertIn("MibrFuelPopupGate.suppress()", (out3 / prepare_oem_sources.FUEL_WARNING_PATH).read_text())

    def test_phone_battery_binding_applied_once_and_idempotent(self):
        patched = prepare_oem_sources.patch_phone_battery_binding(BATTERY_BINDING)
        self.assertEqual(patched.count("de.mibr.hmi.MibrPhoneBattery.enabled()"), 1)
        self.assertIn("return de.mibr.hmi.MibrPhoneBattery.enabled() ? new de.mibr.hmi.MibrCarPlayBatteryLevelStage() : null;", patched)
        # the neighbours with the same body stay untouched
        self.assertEqual(patched.count("return null;"), 2)
        with self.assertRaisesRegex(ValueError, "PHONE_BATTERY_BINDING_STAGE_ANCHOR_COUNT=0"):
            prepare_oem_sources.patch_phone_battery_binding(BATTERY_BINDING.replace("MobileBatteryLevel", "MobileBatteryLevl"))
        with self.assertRaisesRegex(ValueError, "PHONE_BATTERY_BINDING_STAGE_ANCHOR_COUNT=2"):
            prepare_oem_sources.patch_phone_battery_binding(BATTERY_BINDING + BATTERY_BINDING)
        with self.assertRaisesRegex(ValueError, "PHONE_BATTERY_BINDING_ALREADY_PATCHED"):
            prepare_oem_sources.patch_phone_battery_binding(patched)

    def test_phone_battery_support_applied_once_and_idempotent(self):
        patched = prepare_oem_sources.patch_phone_battery_support(BATTERY_SUPPORT)
        self.assertEqual(patched.count("fctMobileBatteryLevelSupported = de.mibr.hmi.MibrPhoneBattery.enabled();"), 1)
        self.assertNotIn("fctMobileBatteryLevelSupported = false;", patched)
        with self.assertRaisesRegex(ValueError, "PHONE_BATTERY_SUPPORT_FLAG_ANCHOR_COUNT=0"):
            prepare_oem_sources.patch_phone_battery_support(BATTERY_SUPPORT.replace("= false", "= true"))
        with self.assertRaisesRegex(ValueError, "PHONE_BATTERY_SUPPORT_FLAG_ANCHOR_COUNT=2"):
            prepare_oem_sources.patch_phone_battery_support(BATTERY_SUPPORT + BATTERY_SUPPORT)
        with self.assertRaisesRegex(ValueError, "PHONE_BATTERY_SUPPORT_ALREADY_PATCHED"):
            prepare_oem_sources.patch_phone_battery_support(patched)

    def test_seat_profiles_have_no_phone_battery_sections(self):
        for profile in ("seat-mu1409-p4708", "seat-mu1447-p4709"):
            anchors = prepare_oem_sources.load_anchors(profile)
            with self.assertRaisesRegex(ValueError, "PHONE_BATTERY_NOT_DEFINED_FOR_PROFILE"):
                prepare_oem_sources.patch_phone_battery_binding(BATTERY_BINDING, anchors)
            with self.assertRaisesRegex(ValueError, "PHONE_BATTERY_NOT_DEFINED_FOR_PROFILE"):
                prepare_oem_sources.patch_phone_battery_support(BATTERY_SUPPORT, anchors)

    def test_cli_phone_battery_optional(self):
        import subprocess, tempfile
        script = str(Path(__file__).resolve().parents[1] / "prepare_oem_sources.py")
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            (t / "A.java").write_text(ACTIVATOR)
            (t / "W.java").write_text(WIDGET_FACTORY)
            (t / "B.java").write_text(BATTERY_BINDING)
            (t / "S.java").write_text(BATTERY_SUPPORT)
            base = [sys.executable, "-I", script, "--activator", str(t / "A.java"), "--widget-factory", str(t / "W.java")]
            out = t / "o"
            r = subprocess.run(base + ["--phone-battery-binding", str(t / "B.java"), "--phone-battery-support", str(t / "S.java"),
                                       "--out-dir", str(out)], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertIn("inputs=4", r.stdout)
            self.assertIn("MibrCarPlayBatteryLevelStage", (out / prepare_oem_sources.PHONE_BATTERY_BINDING_PATH).read_text())
            self.assertIn("MibrPhoneBattery.enabled()", (out / prepare_oem_sources.PHONE_BATTERY_SUPPORT_PATH).read_text())


if __name__ == "__main__":
    unittest.main()
