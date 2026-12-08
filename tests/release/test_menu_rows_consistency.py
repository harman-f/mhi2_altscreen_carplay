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

    def test_one_catalog_number_and_unique_ids(self):
        self.assertEqual(self.catalog["catalog"], 7)
        self.assertEqual(len(self.ids), len(set(self.ids)))
        self.assertTrue(all(f.get("since", 0) <= self.catalog["catalog"] for f in self.catalog["functions"]))

    def test_google_earth_row(self):
        f = [x for x in self.catalog["functions"] if x["id"] == "google.earth"]
        self.assertEqual(len(f), 1)
        self.assertEqual((f[0]["parent"], f[0]["kind"], f[0]["since"]), ("advanced", "toggle", 6))

    def test_vehicle_values_row(self):
        f = [x for x in self.catalog["functions"] if x["id"] == "vehicle.values"]
        self.assertEqual(len(f), 1)
        self.assertEqual((f[0]["parent"], f[0]["kind"], f[0]["since"]), ("root", "fixedpage", 7))
    def test_audio_upmix_row(self):
        f = [x for x in self.catalog["functions"] if x["id"] == "audio.upmix"]
        self.assertEqual(len(f), 1)
        self.assertEqual((f[0]["parent"], f[0]["kind"], f[0]["since"]), ("root", "list", 7))

    def test_configurator_embeds_the_same_catalog(self):
        for html in ("mibr-menu-editor.html", "mibr-menu-editor-nav-views-mockup.html"):
            self.assertEqual(embedded(html), self.catalog, html)

    def test_unit_menu_catalog_has_the_same_rows(self):
        text = JAVA.read_text(encoding="utf-8")
        block = re.search(r"IDS=\{(.*?)\};", text, re.S).group(1)
        java_ids = re.findall(r'"([^"]+)"', block)
        self.assertEqual(sorted(java_ids), sorted(self.ids))
        self.assertIn("CATALOG=7", text.replace(" ", ""))

    def test_standard_menu_rows_are_catalog_rows(self):
        rows = [l.split("\t")[0] for l in (EDITOR / "standard-menu.txt").read_text(encoding="utf-8").splitlines()
                if "\t" in l]
        self.assertIn("google.earth", rows)
        self.assertTrue(set(rows) <= set(self.ids) | {r for r in rows if r.startswith(("page.", "hint."))})


if __name__ == "__main__":
    unittest.main()
