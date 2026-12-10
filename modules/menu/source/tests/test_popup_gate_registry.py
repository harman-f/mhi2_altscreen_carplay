"""MibrPopupGate (HMI jar) and the popup filter registry (modules/popupfilter/menu.registry.json) must describe the same
switch files: path, magic, allowed values, default. The gate reads the files directly; the broker writes them from the registry."""
import json
import re
import unittest
from pathlib import Path

MODULE = Path(__file__).resolve().parents[1]
REPO = MODULE.parents[2]
GATE = (MODULE / "java/de/mibr/hmi/MibrPopupGate.java").read_text(encoding="utf-8")
REG = json.loads((REPO / "modules/popupfilter/menu.registry.json").read_text(encoding="utf-8"))


def str_array(name):
    m = re.search(r"static final String\[\] %s = \{(.*?)\};" % name, GATE, re.S)
    return re.findall(r'"([^"]*)"', m.group(1))


class PopupGateRegistry(unittest.TestCase):
    def test_switch_tables_equal_registry(self):
        files, magics, names = str_array("FILE"), str_array("MAGIC"), str_array("NAME")
        sws = sorted(REG["switches"], key=lambda s: s["pos"])
        self.assertEqual(len(sws), 7)
        self.assertEqual([s["basename"] for s in sws], files)
        self.assertEqual([s["magic"] for s in sws], magics)
        self.assertEqual([n if n == "sim_mode_on_carplay" else "popup_" + n for n in names], [s["id"] for s in sws])
        m = re.search(r"static final String\[\]\[\] VALUES = \{(.*)\};\n    static final String LOG", GATE, re.S)
        rows = re.findall(r"\{([^{}]*)\}", m.group(1))
        values = [re.findall(r'"([^"]*)"', r) for r in rows]
        self.assertEqual(values, [s["allowed"] for s in sws])
        for s in sws:
            self.assertEqual(s["default"], s["allowed"][0], "index 0 of every value list is the default (= stock)")
            self.assertEqual(s["dir"], "features")
        self.assertIn('static final String DIR = "/mnt/app/root/mibr/config/features/";', GATE)

    def test_rows_use_the_switches_and_stock_defaults(self):
        by_id = {s["id"]: s for s in REG["switches"]}
        for r in REG["rows"]:
            self.assertEqual(r["block"], "dropdown")
            self.assertEqual(r["store"], "cas")
            self.assertEqual(r["default"], by_id[r["switch"]]["default"])
            self.assertEqual([v["v"] for v in r["values"]], by_id[r["switch"]]["allowed"])
            self.assertEqual(r["profiles"], ["skoda-mu1440"], "event ids are verified for the Skoda P4526 build only")
        # owner decision 2026-12-10: the switches of the dropped OEM class overrides have no menu row any more and are marked deprecated
        dropped = {s["id"] for s in REG["switches"] if s.get("deprecated")}
        self.assertEqual(dropped, {"popup_internet", "popup_sim_inserted", "popup_sim_dataonly", "popup_sim_sap", "sim_mode_on_carplay"})
        self.assertEqual({r["switch"] for r in REG["rows"]}, set(by_id) - dropped)

    def test_event_ids_are_the_pinned_ones(self):
        self.assertIn("EV_SIM_INSERTED = 576;", GATE)
        self.assertIn("EV_SIM_DATAONLY = 1410020;", GATE)
        self.assertIn("EV_SIM_SAP = 1410022;", GATE)
        self.assertIn("EV_CARPLAY_START = 2910004;", GATE)
        self.assertIn("EV_A2DP_ENABLED = 485;", GATE)

    def test_anchor_guard_uses_the_gate_constants(self):
        anchors = json.loads((REPO / "modules/profiles/skoda-mu1440-p4526/hmi/oem-anchors.json").read_text(encoding="utf-8"))
        new = anchors["event_dispatcher"]["edits"][0]["new"]
        self.assertIn("MibrPopupGate.onEvent(n)", new)
        net = anchors["networking"]["edits"][0]["new"]
        self.assertIn("acceptDataRequest(100, true)", net)
        self.assertIn("acceptDataRequest(100, false)", net)


if __name__ == "__main__":
    unittest.main()
