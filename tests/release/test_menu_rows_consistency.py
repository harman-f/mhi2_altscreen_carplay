"""Menu and configurator must carry the same row list: function-catalog.json is the single source; the two editor HTML files embed it
verbatim, MibrMenuCatalog.java (unit menu) and standard-menu.txt (shipped menu file) are generated from it."""
import json
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
EDITOR = ROOT / "tools" / "menu-editor"
JAVA = ROOT / "modules" / "menu" / "source" / "java" / "de" / "mibr" / "hmi" / "MibrMenuCatalog.java"


def embedded(html):
    text = (EDITOR / html).read_text(encoding="utf-8")
    m = re.search(r'<script type="application/json" id="catalogData">(.*?)</script>', text, re.S)
    return json.loads(m.group(1))


class MenuRowsConsistency(unittest.TestCase):
    def setUp(self):
        self.catalog = json.loads((EDITOR / "function-catalog.json").read_text(encoding="utf-8"))
        self.ids = [f["id"] for f in self.catalog["functions"]]
        self.configurator_only = {f["id"] for f in self.catalog["functions"] if f.get("configurator_only")}

    def test_one_catalog_number_and_unique_ids(self):
        self.assertEqual(self.catalog["catalog"], 11)
        self.assertEqual(len(self.ids), len(set(self.ids)))
        self.assertTrue(all(f.get("since", 0) <= self.catalog["catalog"] for f in self.catalog["functions"]))

    def test_google_earth_row(self):
        f = [x for x in self.catalog["functions"] if x["id"] == "google.earth"]
        self.assertEqual(len(f), 1)
        # catalog 11 structure: the rows live on the pages of the new menu structure
        self.assertEqual((f[0]["parent"], f[0]["kind"], f[0]["since"]), ("nav_main", "toggle", 6))

    def test_vehicle_values_row(self):
        f = [x for x in self.catalog["functions"] if x["id"] == "vehicle.values"]
        self.assertEqual(len(f), 1)
        self.assertEqual((f[0]["parent"], f[0]["kind"], f[0]["since"]), ("vehicle_page", "fixedpage", 7))
    def test_audio_upmix_row(self):
        f = [x for x in self.catalog["functions"] if x["id"] == "audio.upmix"]
        self.assertEqual(len(f), 1)
        self.assertEqual((f[0]["parent"], f[0]["kind"], f[0]["since"]), ("carplay_cp", "list", 7))

    def test_cockpit_phone_row(self):
        f = [x for x in self.catalog["functions"] if x["id"] == "cp.phone"]
        self.assertEqual(len(f), 1)
        self.assertEqual((f[0]["parent"], f[0]["kind"], f[0]["since"], f[0]["values"]), ("cp_media", "list", 8, "Fahrzeug, CarPlay"))

    def test_configurator_embeds_the_same_catalog(self):
        for html in ("mibr-menu-editor.html", "mibr-menu-editor-nav-views-mockup.html"):
            self.assertEqual(embedded(html), self.catalog, html)

    def test_wireless_and_carplay_rows_are_german_and_english(self):
        """Catalog 6 wireless/CarPlay rows: a German title, a description in both languages and, for choice rows, German values
        that equal the texts the unit shows (MibrDraftChoiceModel), as for every other MIBR page."""
        same_in_both = {"Wireless CarPlay", "Wireless CarPlay (Beta)", "Status", "Phase", "iPhone", "Alt-Screen", "Zoom",
                        "USB CarPlay"}
        rows = [f for f in self.catalog["functions"] if f["id"].startswith(("wireless", "cp.")) and not f.get("configurator_only")]
        self.assertGreaterEqual(len(rows), 30)
        model = (JAVA.parent / "MibrDraftChoiceModel.java").read_text(encoding="utf-8")
        for f in rows:
            self.assertTrue(f.get("de") and f.get("en"), f["id"])
            if f["de"] == f["en"]:
                self.assertIn(f["de"], same_in_both, f["id"])
            if f["kind"] != "hint":
                self.assertTrue(f.get("desc_de") and f.get("desc_en"), f["id"])
            if f["kind"] == "list":
                self.assertTrue(f.get("values"), f["id"] + " needs the German values")
                for v in f["values"].split(", "):
                    self.assertIn('pick("%s"' % v, model, f["id"] + ": " + v)

    def test_unit_menu_catalog_has_the_same_rows(self):
        text = JAVA.read_text(encoding="utf-8")
        block = re.search(r"IDS=\{(.*?)\};", text, re.S).group(1)
        java_ids = re.findall(r'"([^"]+)"', block)
        self.assertEqual(sorted(java_ids), sorted(i for i in self.ids if i not in self.configurator_only))
        self.assertIn("CATALOG=11", text.replace(" ", ""))

    def test_standard_menu_rows_are_catalog_rows(self):
        rows = [l.split("\t")[0] for l in (EDITOR / "standard-menu.txt").read_text(encoding="utf-8").splitlines()
                if "\t" in l]
        self.assertIn("google.earth", rows)
        self.assertTrue(set(rows) <= set(self.ids) | {r for r in rows if r.startswith(("page.", "hint."))})


if __name__ == "__main__":
    unittest.main()
